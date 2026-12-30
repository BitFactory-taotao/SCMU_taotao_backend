package com.bit.scmu_taotao.service;

import com.bit.scmu_taotao.entity.TTrade;
import com.bit.scmu_taotao.entity.TradeStatus;
import com.bit.scmu_taotao.util.common.Result;

public interface TradeService {
    /** 操作权限和前端按钮共用同一组规则。 */
    enum Action {
        WITHDRAW(TradeStatus.PENDING), ACCEPT(TradeStatus.PENDING), REJECT(TradeStatus.PENDING),
        COMPLETE(TradeStatus.TRADING), CANCEL(TradeStatus.TRADING);

        private final TradeStatus requiredStatus;

        Action(TradeStatus requiredStatus) {
            this.requiredStatus = requiredStatus;
        }

        public boolean matchesStatus(TTrade trade) {
            return trade.getTradeStatus() == requiredStatus;
        }

        public boolean allows(TTrade trade, String userId) {
            return switch (this) {
                case ACCEPT, REJECT -> userId.equals(trade.publisherId());
                case WITHDRAW -> userId.equals(trade.applicantId());
                case COMPLETE -> userId.equals(trade.getBuyerId());
                case CANCEL -> userId.equals(trade.getBuyerId()) || userId.equals(trade.getSellerId());
            };
        }
    }

    Result listTrades(String userId, String tab, int page, int size);

    Result tradeDetail(String userId, Long tradeId);

    Long activeTradeId(Long goodsId, String userId);

    Result initiateTrade(Long goodsId, String applicantId);

    Result changeTrade(Long tradeId, Action action, String userId);

    void expireRequest(Long tradeId);

    void closeUnavailableGoods(Long goodsId);
}
