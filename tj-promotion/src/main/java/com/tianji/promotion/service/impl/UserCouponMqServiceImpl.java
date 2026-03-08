package com.tianji.promotion.service.impl;

import cn.hutool.core.bean.copier.CopyOptions;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.tianji.common.autoconfigure.mq.RabbitMqHelper;
import com.tianji.common.constants.MqConstants;
import com.tianji.common.exceptions.BadRequestException;
import com.tianji.common.exceptions.BizIllegalException;
import com.tianji.common.utils.BeanUtils;
import com.tianji.common.utils.CollUtils;
import com.tianji.common.utils.UserContext;
import com.tianji.promotion.constants.PromotionConstants;
import com.tianji.promotion.discount.Discount;
import com.tianji.promotion.discount.DiscountStrategy;
import com.tianji.promotion.domain.dto.CouponDiscountDTO;
import com.tianji.promotion.domain.dto.OrderCourseDTO;
import com.tianji.promotion.domain.dto.UserCouponDTO;
import com.tianji.promotion.domain.po.Coupon;
import com.tianji.promotion.domain.po.CouponScope;
import com.tianji.promotion.domain.po.ExchangeCode;
import com.tianji.promotion.domain.po.UserCoupon;
import com.tianji.promotion.enums.ExchangeCodeStatus;
import com.tianji.promotion.mapper.CouponMapper;
import com.tianji.promotion.mapper.UserCouponMapper;
import com.tianji.promotion.service.ICouponScopeService;
import com.tianji.promotion.service.IExchangeCodeService;
import com.tianji.promotion.service.IUserCouponService;
import com.tianji.promotion.utils.*;
import lombok.RequiredArgsConstructor;
import org.redisson.api.RedissonClient;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;
import java.util.stream.Collectors;

/**
 * <p>
 * 用户领取优惠券的记录，是真正使用的优惠券信息 服务实现类
 * </p>
 *
 * @author kdm
 * @since 2025-09-29
 */
@Service
@RequiredArgsConstructor
public class UserCouponMqServiceImpl extends ServiceImpl<UserCouponMapper, UserCoupon> implements IUserCouponService {

    private final CouponMapper couponMapper;
    private final StringRedisTemplate redisTemplate;
    private final IExchangeCodeService exchangeCodeService;
    private final RedissonClient redissonClient;
    private final RabbitMqHelper mqHelper;
    private final ICouponScopeService couponScopeService;
    private final Executor calculateSolutionExecutor;


    @Override
    @MyLock(name = "lock:coupon:uid:#{id}")
    public void receiveCoupon(Long id) {
        // 根据id查询优惠券信息
        if(id == null){
            throw new BadRequestException("非法参数");
        }
        // 优惠券已发放数量+1
        Coupon coupon = queryCouponByCache(id);
        if(coupon == null){
            throw new BadRequestException("优惠券不存在");
        }
        LocalDateTime now = LocalDateTime.now();
        if(now.isBefore(coupon.getIssueBeginTime()) || now.isAfter(coupon.getIssueEndTime())){
            throw new BadRequestException("该优惠券以过期或未开放");
        }
        if(coupon.getTotalNum() <= 0){
            throw new BadRequestException("该优惠券库存不足");
        }
        Long userId = UserContext.getUser();
        String key = PromotionConstants.USER_COUPON_CACHE_KEY_PREFIX + id;
        // 统计已领数量
        Long increment = redisTemplate.opsForHash().increment(key, userId.toString(), 1);  // 领取后的已领数量
        // 校验是否超过限领数量
        if(increment > coupon.getUserLimit()){
            throw new BizIllegalException("超出限领数量");
        }
        // 修改优惠券的库存
        String couponKey = PromotionConstants.COUPON_CACHE_KEY_PREFIX + id;
        redisTemplate.opsForHash().increment(couponKey,"totalNum",-1);

        UserCouponDTO msg = new UserCouponDTO();
        msg.setUserId(userId);
        msg.setCouponId(id);
        mqHelper.send(
                MqConstants.Exchange.PROMOTION_EXCHANGE,
                MqConstants.Key.COUPON_RECEIVE,
                msg);
    }

    private Coupon queryCouponByCache(Long id) {
        String key = PromotionConstants.COUPON_CACHE_KEY_PREFIX + id;
        Map<Object, Object> entries = redisTemplate.opsForHash().entries(key);
        Coupon coupon = BeanUtils.mapToBean(entries, Coupon.class, false, CopyOptions.create());
        return coupon;
    }

    @Override
    @Transactional
    public void exchangeCoupon(String code) {
        Long userId = UserContext.getUser();
        // 校验code是否未空
        if(code == null){
            throw new BadRequestException("非法参数");
        }
        // 解析兑换码得到自增id
        long serialNum = CodeUtil.parseCode(code);
        // 判断兑换码是否以兑换
        boolean result = exchangeCodeService.updateExchangeCodeMark(serialNum,true);
        if(result){
            // 说明兑换码已经被兑换
            throw new BizIllegalException("兑换码已经被兑换");
        }
        try{
            // 判断兑换是否存在 根据自增id查询 主键查询
            ExchangeCode exchangeCode = exchangeCodeService.getById(serialNum);
            if(exchangeCode == null){
                throw new BizIllegalException("兑换码不存在");
            }
            // 判断是否过期
            LocalDateTime now = LocalDateTime.now();
            LocalDateTime expiredTime = exchangeCode.getExpiredTime();
            if(now.isAfter(expiredTime)){
                throw new BizIllegalException("兑换码以过期");
            }
            // 判断是否超出限领的数量
            Coupon coupon = couponMapper.selectById(exchangeCode.getExchangeTargetId());
            if(coupon == null){
                throw new BizIllegalException("优惠券不存在");
            }
            checkAndCreateUserCoupon(userId,coupon,serialNum);
        }catch (Exception e){
            // 兑换码状态重置
            exchangeCodeService.updateExchangeCodeMark(serialNum,false);
            throw e;
        }

    }

    // 使用serialNum字段来选择是手动领取还是兑换码
    // 这里存在三次数据库操作所以要有事务和锁
    @Transactional
    @MyLock(name = "lock:coupon:uid:#{userId}",lockType = MyLockType.RE_ENTRANT_LOCK,lockStrategy = MyLockStrategy.FAIL_AFTER_RETRY_TIMEOUT)
    public void checkAndCreateUserCoupon(Long userId, Coupon coupon,Long serialNum) {
        // intern 强制从string的常量池中取字符串
        //synchronized (userId.toString().intern()){
            Integer count = lambdaQuery()
                    .eq(UserCoupon::getUserId, userId)
                    .eq(UserCoupon::getCouponId, coupon.getId())
                    .count();
            if(count != null && count > coupon.getUserLimit()){
                throw new BadRequestException("已达到领取上限");
            }
            // 优惠券的已发数量+1
            couponMapper.incrIssueNum(coupon.getId());

            // 生成用户券
            saveUserCoupon(userId, coupon);
            // 更新兑换码
            if(serialNum != null){
                //
                boolean update = exchangeCodeService.lambdaUpdate()
                        .set(ExchangeCode::getStatus, ExchangeCodeStatus.USED)
                        .set(ExchangeCode::getUserId, userId)
                        .eq(ExchangeCode::getId, serialNum)
                        .update();

            }
        //}
    }

    @Override
    @Transactional
    public void checkAndCreateUserCouponNew(UserCouponDTO msg) {
        Coupon coupon = couponMapper.selectById(msg.getCouponId());
        if(coupon == null){
            return;
        }
        // 优惠券的已发数量+1
        int num = couponMapper.incrIssueNum(coupon.getId());
        if(num == 0){
            return;
        }
        // 生成用户券
        saveUserCoupon(msg.getUserId(), coupon);
    }

    @Override
    public List<CouponDiscountDTO> findDiscountSolution(List<OrderCourseDTO> courses) {
        // 查询当前用户可用的优惠券  查询两优惠券表和用户券表
        List<Coupon> coupons = getBaseMapper().queryMyCoupons(UserContext.getUser());
        if(CollUtils.isEmpty(coupons)){
            return CollUtils.emptyList();
        }
        // 初筛
        int totalAmount = courses.stream().mapToInt(OrderCourseDTO::getPrice).sum();
        List<Coupon> availableCoupons = coupons.stream().filter(new Predicate<Coupon>() {
            public boolean test(Coupon coupon) {
                return DiscountStrategy.getDiscount(coupon.getDiscountType()).canUse(totalAmount, coupon);
            }
        }).collect(Collectors.toList());
        if(CollUtils.isEmpty(availableCoupons)){
            return CollUtils.emptyList();
        }
        // 细筛
        Map<Coupon,List<OrderCourseDTO>> avaMap = findAvailableCoupons(availableCoupons,courses);  // 优惠券可使用的课程
        if(CollUtils.isEmpty(avaMap)){
            return CollUtils.emptyList();
        }
        availableCoupons = new ArrayList<>(avaMap.keySet());  //可用优惠券集合

        // 计算每一种组合的优惠明细，使用多线程计算
        List<List<Coupon>> solutions = PermuteUtil.permute(availableCoupons);
        for (Coupon availableCoupon : availableCoupons) {
            solutions.add(List.of(availableCoupon));
        }
//        单线程代码
//        List<CouponDiscountDTO> dtos = new ArrayList<>();
//        for (List<Coupon> solution : solutions) {
//            CouponDiscountDTO dto = calculateSolutionDiscount(avaMap,courses,solution);
//            dtos.add(dto);
//        }
        List<CouponDiscountDTO> dtos = Collections.synchronizedList(new ArrayList<>(solutions.size()));
        CountDownLatch latch = new CountDownLatch(solutions.size());
        for (List<Coupon> solution : solutions) {
            CompletableFuture.supplyAsync(new Supplier<CouponDiscountDTO>() {
                public CouponDiscountDTO get() {
                    CouponDiscountDTO dto = calculateSolutionDiscount(avaMap,courses,solution);
                    return dto;
                }
            }, calculateSolutionExecutor).thenAccept(new Consumer<CouponDiscountDTO>() {
                public void accept(CouponDiscountDTO dto) {
                    dtos.add(dto);
                    latch.countDown();
                }
            });
        }
        try {
            latch.await(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            log.error("计算出现错误");
        }

        // 筛选省钱最优解

        return findBestSolution(dtos);
    }

    /**
     * 筛选最优解
     * @param solutions
     * @return
     */
    private List<CouponDiscountDTO> findBestSolution(List<CouponDiscountDTO> solutions) {

        // 1.准备Map记录最优解
        Map<String, CouponDiscountDTO> moreDiscountMap = new HashMap<>();   // 券相同优惠最多
        Map<Integer, CouponDiscountDTO> lessCouponMap = new HashMap<>();   // 相同金额优惠券最少
        // 2.遍历，筛选最优解
        for (CouponDiscountDTO solution : solutions) {
            // 2.1.计算当前方案的id组合
            String ids = solution.getIds().stream()
                    .sorted(Long::compare).map(String::valueOf)
                    .collect(Collectors.joining(","));
            // 2.2.比较用券相同时，优惠金额是否最大
            CouponDiscountDTO best = moreDiscountMap.get(ids);
            if (best != null && best.getDiscountAmount() >= solution.getDiscountAmount()) {
                // 当前方案优惠金额少，跳过
                continue;
            }
            // 2.3.比较金额相同时，用券数量是否最少
            best = lessCouponMap.get(solution.getDiscountAmount());
            int size = solution.getIds().size();
            if (size > 1 && best != null && best.getIds().size() <= size) {
                // 当前方案用券更多，放弃
                continue;
            }
            // 2.4.更新最优解
            moreDiscountMap.put(ids, solution);
            lessCouponMap.put(solution.getDiscountAmount(), solution);
        }
        // 3.求交集
        Collection<CouponDiscountDTO> bestSolutions = CollUtils
                .intersection(moreDiscountMap.values(), lessCouponMap.values());
        // 4.排序，按优惠金额降序
        return bestSolutions.stream()
                .sorted(Comparator.comparingInt(CouponDiscountDTO::getDiscountAmount).reversed())
                .collect(Collectors.toList());
    }

    /**
     * 优惠信息
     * @param avaMap 优惠券和可用课程映射集合
     * @param courses 订单中所有的课程
     * @param solution 方案
     * @return
     */
    private CouponDiscountDTO calculateSolutionDiscount(Map<Coupon, List<OrderCourseDTO>> avaMap,
                                                        List<OrderCourseDTO> courses,
                                                        List<Coupon> solution) {
        // 创建dto结果对象
        CouponDiscountDTO dto = new CouponDiscountDTO();
        // 初始化商品id和和商品折扣明细的映射，始终折扣明细全部设置为0
        Map<Long, Integer> detailMap = courses.stream().collect(Collectors.toMap(OrderCourseDTO::getId, orderCourseDTO -> 0));
        // 计算该方案的折扣明细
        for (Coupon coupon : solution) {
            List<OrderCourseDTO> availableCourses = avaMap.get(coupon);
            int totalAmount = availableCourses.stream().mapToInt(new ToIntFunction<OrderCourseDTO>() {
                @Override
                public int applyAsInt(OrderCourseDTO value) {
                    return value.getPrice() - detailMap.get(value.getId());
                }
            }).sum();
            Discount discount = DiscountStrategy.getDiscount(coupon.getDiscountType());
            if(!discount.canUse(totalAmount, coupon)){
                continue;
            }
            int discountAmount = discount.calculateDiscount(totalAmount, coupon);
            calculateDetailDiscount(detailMap,availableCourses,totalAmount,discountAmount);
            dto.getIds().add(coupon.getId());
            dto.getRules().add(discount.getRule(coupon));
            dto.setDiscountAmount(discountAmount + dto.getDiscountAmount()); // 不能覆盖，应该是所有生效的优惠券累加的结果
        }
        return dto;
    }

    /**
     * 计算商品折扣明细
     * @param detailMap 商品的id和商品优惠明细
     * @param availableCourses 当前优惠券可用的课程集合
     * @param totalAmount 可用的课程的总金额
     * @param discountAmount 当前能优惠的金额
     */
    private void calculateDetailDiscount(Map<Long, Integer> detailMap,
                                         List<OrderCourseDTO> availableCourses,
                                         int totalAmount,
                                         int discountAmount) {
        int times = 0;
        int remainDiscount = discountAmount;
        for (OrderCourseDTO c : availableCourses) {
            times++;
            int discount = 0;
            if(times == availableCourses.size()){
                // 说明是最后一个课程
                discount = remainDiscount;
            }else{
                // 是前面的课程 按比例
                discount = c.getPrice() * discountAmount / totalAmount;  // 此处先乘 在除
                remainDiscount -= discount;
            }
            // 将商品的折扣明细添加到 detailMap
            detailMap.put(c.getId(), discount + detailMap.get(c.getId()));
        }
    }

    /**
     *
     * @param coupons 待筛选的优惠券
     * @param orderCourses 课程
     * @return
     */
    private Map<Coupon, List<OrderCourseDTO>> findAvailableCoupons(List<Coupon> coupons, List<OrderCourseDTO> orderCourses) {

        Map<Coupon, List<OrderCourseDTO>> map = new HashMap<>();
        // 循环遍历初筛后的优惠券集合
        for (Coupon coupon : coupons) {
            List<OrderCourseDTO> availableCourse = orderCourses;
            // 找出每一个优惠券的可用课程
            if(coupon.getSpecific()){
                // 查询限定范围
                List<CouponScope> scopeList = couponScopeService.lambdaQuery().eq(CouponScope::getCouponId, coupon.getId()).list();
                // 得到限定范围的id集合
                List<Long> scopeIds = scopeList.stream().map(CouponScope::getBizId).collect(Collectors.toList());
                // 筛选该范围内的课程
                availableCourse = orderCourses.stream()
                        .filter(orderCourseDTO -> scopeIds.contains(orderCourseDTO.getCateId()))
                        .collect(Collectors.toList());
            }
            if(CollUtils.isEmpty(availableCourse)){
                continue;  // 该券不可用，忽略该券，进行下一个优惠券的处理
            }
            // 计算该优惠券可用课程的总金额
            int totalAmount = availableCourse.stream().mapToInt(OrderCourseDTO::getPrice).sum();
            // 判断该优惠券是否可用，可用添加到map中
            Discount discount = DiscountStrategy.getDiscount(coupon.getDiscountType());
            if(discount.canUse(totalAmount,coupon)){
                map.put(coupon,availableCourse);
            }
        }
        return map;
    }

    // 保存用户券
    private void saveUserCoupon(Long userId, Coupon coupon) {
        UserCoupon userCoupon = new UserCoupon();
        userCoupon.setUserId(userId);
        userCoupon.setCouponId(coupon.getId());
        LocalDateTime termBeginTime = coupon.getTermBeginTime(); // 优惠券使用开始时间
        LocalDateTime termEndTime = coupon.getTermEndTime(); // 优惠券使用截止时间
        if(termBeginTime == null && termEndTime == null){
            termBeginTime = LocalDateTime.now();
            termEndTime = termBeginTime.plusDays(coupon.getTermDays());
        }
        userCoupon.setTermBeginTime(termBeginTime);
        userCoupon.setTermEndTime(termEndTime);
        save(userCoupon);
    }
}
