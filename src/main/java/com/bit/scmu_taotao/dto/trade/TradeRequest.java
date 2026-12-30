package com.bit.scmu_taotao.dto.trade;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

public record TradeRequest(@NotNull @Min(1) Long goodsId) {
}
