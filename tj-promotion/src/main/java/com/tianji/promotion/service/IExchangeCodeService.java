package com.tianji.promotion.service;

import com.tianji.promotion.domain.po.Coupon;
import com.tianji.promotion.domain.po.ExchangeCode;
import com.baomidou.mybatisplus.extension.service.IService;

/**
 * <p>
 * 兑换码 服务类
 * </p>
 *
 * @author kdm
 * @since 2025-09-28
 */
public interface IExchangeCodeService extends IService<ExchangeCode> {

    /**
     *  异步生成兑换码
     * @param coupon
     */
    void asyncGenerateExchangeCode(Coupon coupon);

    boolean updateExchangeCodeMark(long serialNum, boolean flag);
}
