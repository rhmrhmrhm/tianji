//package com.tianji.promotion.service.impl;
//
//import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
//import com.tianji.common.exceptions.BadRequestException;
//import com.tianji.common.exceptions.BizIllegalException;
//import com.tianji.common.utils.UserContext;
//import com.tianji.promotion.domain.po.Coupon;
//import com.tianji.promotion.domain.po.ExchangeCode;
//import com.tianji.promotion.domain.po.UserCoupon;
//import com.tianji.promotion.enums.CouponStatus;
//import com.tianji.promotion.enums.ExchangeCodeStatus;
//import com.tianji.promotion.mapper.CouponMapper;
//import com.tianji.promotion.mapper.UserCouponMapper;
//import com.tianji.promotion.service.IExchangeCodeService;
//import com.tianji.promotion.service.IUserCouponService;
//import com.tianji.promotion.utils.CodeUtil;
//import com.tianji.promotion.utils.MyLock;
//import com.tianji.promotion.utils.MyLockStrategy;
//import com.tianji.promotion.utils.MyLockType;
//import lombok.RequiredArgsConstructor;
//import org.redisson.api.RedissonClient;
//import org.springframework.aop.framework.AopContext;
//import org.springframework.data.redis.core.StringRedisTemplate;
//import org.springframework.stereotype.Service;
//import org.springframework.transaction.annotation.Transactional;
//
//import java.time.LocalDateTime;
//
///**
// * <p>
// * 用户领取优惠券的记录，是真正使用的优惠券信息 服务实现类
// * </p>
// *
// * @author kdm
// * @since 2025-09-29
// */
//@Service
//@RequiredArgsConstructor
//public class UserCouponRedissonCustomeServiceImpl extends ServiceImpl<UserCouponMapper, UserCoupon> implements IUserCouponService {
//
//    private final CouponMapper couponMapper;
//    private final StringRedisTemplate redisTemplate;
//    private final IExchangeCodeService exchangeCodeService;
//    private final RedissonClient redissonClient;
//
//    @Override
//    // @Transactional
//    public void receiveCoupon(Long id) {
//        // 根据id查询优惠券信息
//        if(id == null){
//            throw new BadRequestException("非法参数");
//        }
//        // 优惠券已发放数量+1
//        Coupon coupon = couponMapper.selectById(id);
//        if(coupon == null){
//            throw new BadRequestException("优惠券不存在");
//        }
//        if(coupon.getStatus() != CouponStatus.ISSUING){
//            throw new BadRequestException("该优惠券状态不是在发放");
//        }
//        LocalDateTime now = LocalDateTime.now();
//        if(now.isBefore(coupon.getIssueBeginTime()) || now.isAfter(coupon.getIssueEndTime())){
//            throw new BadRequestException("该优惠券以过期或未开放");
//        }
//        if(coupon.getTotalNum() <= 0 || coupon.getIssueNum() >= coupon.getTotalNum()){
//            throw new BadRequestException("该优惠券库存不足");
//        }
//        Long userId = UserContext.getUser();
////        // 获取当前用户 对该优惠券已领数量
////        Integer count = lambdaQuery()
////                .eq(UserCoupon::getUserId, userId)
////                .eq(UserCoupon::getCouponId, id)
////                .count();
////        if(count != null && count > coupon.getUserLimit()){
////            throw new BadRequestException("已达到领取上限");
////        }
////        // 优惠券的已发数量+1
//////        coupon.setIssueNum(coupon.getIssueNum() + 1);
//////        couponMapper.updateById(coupon);
////        couponMapper.incrIssueNum(id);
////
////        // 生成用户券
////        saveUserCoupon(userId, coupon);
//        //checkAndCreateUserCoupon(userId,coupon,null);
//
////        String key = "lock:coupon:uid:" + userId;
////        RLock lock = redissonClient.getLock(key);
////        try {
////            boolean isLock = lock.tryLock();
////            if(!isLock){
////                throw new BizIllegalException("操作太频繁了");
////            }
////            IUserCouponService userCouponService = (IUserCouponService) AopContext.currentProxy();
////            userCouponService.checkAndCreateUserCoupon(userId, coupon, null);  // 调用代理对象
////        }finally {
////            lock.unlock();
////        }
//
//        String key = "lock:coupon:uid:" + userId;
//        IUserCouponService userCouponService = (IUserCouponService) AopContext.currentProxy();
//        userCouponService.checkAndCreateUserCoupon(userId, coupon, null);  // 调用代理对象
//    }
//
//    @Override
//    @Transactional
//    public void exchangeCoupon(String code) {
//        Long userId = UserContext.getUser();
//        // 校验code是否未空
//        if(code == null){
//            throw new BadRequestException("非法参数");
//        }
//        // 解析兑换码得到自增id
//        long serialNum = CodeUtil.parseCode(code);
//        // 判断兑换码是否以兑换
//        boolean result = exchangeCodeService.updateExchangeCodeMark(serialNum,true);
//        if(result){
//            // 说明兑换码已经被兑换
//            throw new BizIllegalException("兑换码已经被兑换");
//        }
//        try{
//            // 判断兑换是否存在 根据自增id查询 主键查询
//            ExchangeCode exchangeCode = exchangeCodeService.getById(serialNum);
//            if(exchangeCode == null){
//                throw new BizIllegalException("兑换码不存在");
//            }
//            // 判断是否过期
//            LocalDateTime now = LocalDateTime.now();
//            LocalDateTime expiredTime = exchangeCode.getExpiredTime();
//            if(now.isAfter(expiredTime)){
//                throw new BizIllegalException("兑换码以过期");
//            }
//            // 判断是否超出限领的数量
//            Coupon coupon = couponMapper.selectById(exchangeCode.getExchangeTargetId());
//            if(coupon == null){
//                throw new BizIllegalException("优惠券不存在");
//            }
//            checkAndCreateUserCoupon(userId,coupon,serialNum);
//        }catch (Exception e){
//            // 兑换码状态重置
//            exchangeCodeService.updateExchangeCodeMark(serialNum,false);
//            throw e;
//        }
//
//    }
//
//    // 使用serialNum字段来选择是手动领取还是兑换码
//    // 这里存在三次数据库操作所以要有事务和锁
//    @Transactional
//    @MyLock(name = "lock:coupon:uid:#{userId}",lockType = MyLockType.RE_ENTRANT_LOCK,lockStrategy = MyLockStrategy.FAIL_AFTER_RETRY_TIMEOUT)
//    public void checkAndCreateUserCoupon(Long userId, Coupon coupon,Long serialNum) {
//        // intern 强制从string的常量池中取字符串
//        //synchronized (userId.toString().intern()){
//            Integer count = lambdaQuery()
//                    .eq(UserCoupon::getUserId, userId)
//                    .eq(UserCoupon::getCouponId, coupon.getId())
//                    .count();
//            if(count != null && count > coupon.getUserLimit()){
//                throw new BadRequestException("已达到领取上限");
//            }
//            // 优惠券的已发数量+1
//            couponMapper.incrIssueNum(coupon.getId());
//
//            // 生成用户券
//            saveUserCoupon(userId, coupon);
//            // 更新兑换码
//            if(serialNum != null){
//                //
//                boolean update = exchangeCodeService.lambdaUpdate()
//                        .set(ExchangeCode::getStatus, ExchangeCodeStatus.USED)
//                        .set(ExchangeCode::getUserId, userId)
//                        .eq(ExchangeCode::getId, serialNum)
//                        .update();
//
//            }
//        //}
//    }
//
//    // 保存用户券
//    private void saveUserCoupon(Long userId, Coupon coupon) {
//        UserCoupon userCoupon = new UserCoupon();
//        userCoupon.setUserId(userId);
//        userCoupon.setCouponId(coupon.getId());
//        LocalDateTime termBeginTime = coupon.getTermBeginTime(); // 优惠券使用开始时间
//        LocalDateTime termEndTime = coupon.getTermEndTime(); // 优惠券使用截止时间
//        if(termBeginTime == null && termEndTime == null){
//            termBeginTime = LocalDateTime.now();
//            termEndTime = termBeginTime.plusDays(coupon.getTermDays());
//        }
//        userCoupon.setTermBeginTime(termBeginTime);
//        userCoupon.setTermEndTime(termEndTime);
//        save(userCoupon);
//    }
//}
