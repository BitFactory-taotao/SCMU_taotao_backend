package com.bit.scmu_taotao.entity;

import com.baomidou.mybatisplus.annotation.EnumValue;

public enum TradeStatus {
    PENDING(0), TRADING(1), COMPLETED(2), CANCELLED(3);

    @EnumValue
    private final int code;

    TradeStatus(int code) {
        this.code = code;
    }
}
