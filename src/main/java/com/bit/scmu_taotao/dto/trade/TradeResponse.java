package com.bit.scmu_taotao.dto.trade;

import com.bit.scmu_taotao.entity.TTrade;
import com.bit.scmu_taotao.entity.TradeStatus;
import com.bit.scmu_taotao.service.TradeService.Action;
import com.fasterxml.jackson.annotation.JsonFormat;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static com.bit.scmu_taotao.entity.TradeStatus.*;

public record TradeResponse(
        Long tradeId, Long goodsId, String type, String buyerId, String sellerId, String role, String counterpartName, String tradeStatus,
        String goodsName, String goodsRemark, String goodsImage, BigDecimal tradePrice, String tradePlace,
        Long chatId, List<String> availableActions,
        @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime createTime,
        @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime updateTime,
        @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime expireTime,
        @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime acceptTime,
        @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime tradeTime,
        @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime cancelTime,
        String cancelType, String cancelReason) {

    public static TradeResponse from(TTrade trade, String userId, boolean evaluated, String counterpartName) {
        boolean buyer = userId.equals(trade.getBuyerId());
        TradeStatus status = trade.getTradeStatus();
        if (!buyer && !userId.equals(trade.getSellerId())) {
            throw new IllegalArgumentException("仅交易双方可查看交易");
        }
        List<String> actions = new ArrayList<>();
        if (status == PENDING || status == TRADING) {
            actions.add("contact");
            for (Action action : Action.values()) {
                if (action.matchesStatus(trade) && action.allows(trade, userId)) {
                    actions.add(action.name().toLowerCase(Locale.ROOT));
                }
            }
        } else {
            actions.add("detail");
            if (status == COMPLETED && buyer && !evaluated) {
                actions.add("evaluate");
            }
        }
        return new TradeResponse(trade.getTradeId(), trade.getGoodsId(), trade.type(), trade.getBuyerId(), trade.getSellerId(),
                buyer ? "buyer" : "seller", counterpartName, status.name().toLowerCase(Locale.ROOT),
                trade.getGoodsNameSnapshot(), trade.getGoodsNoteSnapshot(), trade.getGoodsImageSnapshot(),
                trade.getTradePrice(), trade.getTradePlace(), trade.getChatId(), actions,
                trade.getCreateTime(), trade.getUpdateTime(), status == PENDING ? trade.getExpireTime() : null,
                trade.getAcceptTime(), trade.getTradeTime(), trade.getCancelTime(),
                trade.getCancelType(), trade.getCancelReason());
    }
}
