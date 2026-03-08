package com.tianji.promotion.service.impl;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.tianji.common.domain.dto.PageDTO;
import com.tianji.common.exceptions.BadRequestException;
import com.tianji.common.exceptions.BizIllegalException;
import com.tianji.common.utils.*;
import com.tianji.promotion.constants.PromotionConstants;
import com.tianji.promotion.domain.dto.CouponFormDTO;
import com.tianji.promotion.domain.dto.CouponIssueFormDTO;
import com.tianji.promotion.domain.po.Coupon;
import com.tianji.promotion.domain.po.CouponScope;
import com.tianji.promotion.domain.po.UserCoupon;
import com.tianji.promotion.domain.query.CouponQuery;
import com.tianji.promotion.domain.vo.CouponPageVO;
import com.tianji.promotion.domain.vo.CouponVO;
import com.tianji.promotion.enums.CouponStatus;
import com.tianji.promotion.enums.ObtainType;
import com.tianji.promotion.enums.UserCouponStatus;
import com.tianji.promotion.mapper.CouponMapper;
import com.tianji.promotion.service.ICouponScopeService;
import com.tianji.promotion.service.ICouponService;
import com.tianji.promotion.service.IExchangeCodeService;
import com.tianji.promotion.service.IUserCouponService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * <p>
 * 优惠券的规则信息 服务实现类
 * </p>
 *
 * @author kdm
 * @since 2025-09-28
 */
@Service
@RequiredArgsConstructor
public class CouponServiceImpl extends ServiceImpl<CouponMapper, Coupon> implements ICouponService {

    private final ICouponScopeService couponScopeService;
    private final IExchangeCodeService exchangeCodeService;
    private final IUserCouponService userCouponService;
    private final StringRedisTemplate redisTemplate;

    @Override
    @Transactional
    public void saveCoupon(CouponFormDTO dto) {
        // dto 转 po 保存到优惠券表
        Coupon coupon = BeanUtils.copyBean(dto, Coupon.class);
        save(coupon);
        // 判断是否限定了范围
        if(!dto.getSpecific()){
            return; // 没限定优惠券的使用范围
        }
        // 如果dto.specific 为true
        List<Long> scopes = dto.getScopes();  // 优惠券有哪些使用范围
        if(CollUtils.isEmpty(dto.getScopes())){
            throw new BadRequestException("分类id不能为空");
        }
        // 保存优惠券的限定访问
        List<CouponScope> csList = scopes
                .stream()
                .map(aLong -> new CouponScope().setCouponId(coupon.getId()).setBizId(aLong).setType(1))
                .collect(Collectors.toList());

        couponScopeService.saveBatch(csList);
    }

    @Override
    public PageDTO<CouponPageVO> queryCouponPage(CouponQuery query) {
        Page<Coupon> page = lambdaQuery()
                .eq(query.getType() != null, Coupon::getDiscountType, query.getType())
                .eq(query.getStatus() != null, Coupon::getStatus, query.getStatus())
                .like(StringUtils.isNotBlank(query.getName()), Coupon::getName, query.getName())
                .page(query.toMpPageDefaultSortByCreateTimeDesc());
        List<Coupon> records = page.getRecords();
        if(CollUtils.isEmpty(records)){
            return PageDTO.empty(page);
        }
        List<CouponPageVO> voList = BeanUtils.copyList(records, CouponPageVO.class);
        return PageDTO.of(page,voList);
    }

    @Override
    public void issueCoupon(Long id,CouponIssueFormDTO dto) {
        // 校验
        if(id == null || !id.equals(dto.getId())){
            throw new BadRequestException("非法参数");
        }
        // 校验优惠券id是否存在
        Coupon coupon = getById(id);
        if(coupon == null){
            throw new BadRequestException("优惠券不存在");
        }
        // 校验优惠券状态
        if(coupon.getStatus() != CouponStatus.DRAFT && coupon.getStatus() != CouponStatus.PAUSE){
            throw new BizIllegalException("只有待发放和暂停的优惠券才能发放");
        }

        LocalDateTime now = LocalDateTime.now();
        // 优惠券是否立刻发放
        boolean isBeginIssue = dto.getIssueBeginTime() == null || !dto.getIssueBeginTime().isAfter(now);
        // 修改优惠券的状态和相关信息
        if(isBeginIssue){
            coupon.setIssueBeginTime(dto.getIssueBeginTime() == null ? now : dto.getIssueBeginTime()); ;
            coupon.setIssueEndTime(dto.getIssueEndTime());
            coupon.setStatus(CouponStatus.ISSUING);
            coupon.setTermDays(dto.getTermDays());
            coupon.setTermBeginTime(dto.getTermBeginTime());
            coupon.setTermEndTime(dto.getTermEndTime());
        }else{
            coupon.setIssueBeginTime(dto.getIssueBeginTime()); ;
            coupon.setIssueEndTime(dto.getIssueEndTime());
            coupon.setStatus(CouponStatus.UN_ISSUE);
            coupon.setTermDays(dto.getTermDays());
            coupon.setTermBeginTime(dto.getTermBeginTime());
            coupon.setTermEndTime(dto.getTermEndTime());
        }
        updateById(coupon);

        // 把立刻发放的优惠券信息保存到redis
        if(isBeginIssue){
            String key = PromotionConstants.COUPON_CACHE_KEY_PREFIX + id;

            redisTemplate.opsForHash().put(key,"issueBeginTime", String.valueOf(DateUtils.toEpochMilli(now)));
            redisTemplate.opsForHash().put(key,"issueEndTime",String.valueOf(DateUtils.toEpochMilli(dto.getIssueEndTime())));
            redisTemplate.opsForHash().put(key,"totalNum",String.valueOf(coupon.getTotalNum()));
            redisTemplate.opsForHash().put(key,"userLimit",String.valueOf(coupon.getUserLimit()));

        }

        // 如果优惠券的领取方式为指定发放，需要生成兑换码
        if(coupon.getObtainWay() == ObtainType.ISSUE && coupon.getStatus() == CouponStatus.DRAFT){
            coupon.setIssueEndTime(coupon.getIssueEndTime()); // 兑换码的截止时间是优惠券的领取的结束时间
            exchangeCodeService.asyncGenerateExchangeCode(coupon);
        }
    }

    @Override
    public List<CouponVO> queryIssuingCoupons() {
        // 查询db
        List<Coupon> couponList = lambdaQuery()
                .eq(Coupon::getStatus, CouponStatus.ISSUING)
                .eq(Coupon::getObtainWay, ObtainType.PUBLIC)
                .list();
        if(CollUtils.isEmpty(couponList)){
            return CollUtils.emptyList();
        }
        // 查询用户券表
        Set<Long> couponIds = couponList.stream().map(Coupon::getId).collect(Collectors.toSet());  // 正在发放中的优惠券id集合
        // 当前用户，针对正在发放中的优惠券领取记录
        List<UserCoupon> list = userCouponService.lambdaQuery()
                .eq(UserCoupon::getUserId, UserContext.getUser())
                .in(UserCoupon::getCouponId, couponIds)
                .list();
        // 统计当前用户 针对每一个券的已经领取数量
        Map<Long, Long> issueMap = list.stream()
                .collect(Collectors.groupingBy(UserCoupon::getCouponId, Collectors.counting()));
        // 统计当前用户 针对每一个券的已领取未使用的数量
        Map<Long, Long> unuseMap = list.stream()
                .filter(c -> c.getStatus() == UserCouponStatus.UNUSED)
                .collect(Collectors.groupingBy(UserCoupon::getCouponId, Collectors.counting()));
        // po 转 vo 返回
        List<CouponVO> voList = new ArrayList<>();
        for (Coupon coupon : couponList) {
            CouponVO vo = BeanUtils.copyBean(coupon, CouponVO.class);
            // 优惠券是否可以领取 已发行数量 < 优惠券总数量 && 以领取数量 < 限制用户领取的数量
            Long issNum = issueMap.getOrDefault(coupon.getId(), 0L);
            boolean available = coupon.getIssueNum() < coupon.getTotalNum() && issNum < coupon.getTotalNum();
            vo.setAvailable(available);  // 是否可以领取
            // 当前优惠券是否拥有一个且可以使用
            boolean received = unuseMap.getOrDefault(coupon.getId() , 0L) > 0;
            vo.setReceived(received);  // 是否可以使用
            voList.add(vo);
        }
        return voList;
    }
}
