package com.tianji.promotion.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.tianji.promotion.constants.PromotionConstants;
import com.tianji.promotion.domain.po.Coupon;
import com.tianji.promotion.domain.po.ExchangeCode;
import com.tianji.promotion.mapper.ExchangeCodeMapper;
import com.tianji.promotion.service.IExchangeCodeService;
import com.tianji.promotion.utils.CodeUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

import static com.tianji.promotion.constants.PromotionConstants.COUPON_RANGE_KEY;

/**
 * <p>
 * 兑换码 服务实现类
 * </p>
 *
 * @author kdm
 * @since 2025-09-28
 */
@Service
@RequiredArgsConstructor
public class ExchangeCodeServiceImpl extends ServiceImpl<ExchangeCodeMapper, ExchangeCode> implements IExchangeCodeService {

    private final StringRedisTemplate redisTemplate;

    @Override
    @Async("generateExchangeCodeExecutor")  // 使用线程池中的线程异步执行这个方法
    public void asyncGenerateExchangeCode(Coupon coupon) {
        Integer totalNum = coupon.getTotalNum();
        // 1. 生成自增id
        Long increment = redisTemplate.opsForValue().increment(PromotionConstants.COUPON_CODE_SERIAL_KEY, totalNum);
        if (increment == null) {
            return;
        }
        int maxSerialNum = increment.intValue();
        int begin = maxSerialNum - totalNum + 1;
        // 2. 循环生成兑换码 调用工具类生成兑换码
        List<ExchangeCode> list = new ArrayList<>();  // 生成的兑换码
        for(int serialNum = begin; serialNum <= maxSerialNum; serialNum++){
            String code = CodeUtil.generateCode(serialNum,coupon.getId()); // 参数一为自增id值，参数二为优惠券id（内部会计算出0~15之间的数字，找到对应的密钥）
            ExchangeCode exchangeCode = new ExchangeCode();
            exchangeCode.setCode(code);
            exchangeCode.setId(serialNum); // 兑换码id
            exchangeCode.setExchangeTargetId(coupon.getId()); // 优惠券id
            exchangeCode.setExpiredTime(coupon.getIssueEndTime()); // 兑换码兑换优惠券的截止时间
            list.add(exchangeCode);
        }
        // 3. 将兑换码批量保存到db
        saveBatch(list);

        // 4.写入Redis缓存，member：couponId，score：兑换码的最大序列号
         redisTemplate.opsForZSet().add(COUPON_RANGE_KEY, coupon.getId().toString(), maxSerialNum);
    }

    @Override
    public boolean updateExchangeCodeMark(long serialNum, boolean flag) {
        String key = PromotionConstants.COUPON_CODE_MAP_KEY;
        Boolean b = redisTemplate.opsForValue().setBit(key, serialNum, flag);
        return b != null && b;
    }

}
