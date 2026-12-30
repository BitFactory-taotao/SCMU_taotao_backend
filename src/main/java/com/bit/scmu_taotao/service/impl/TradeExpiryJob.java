package com.bit.scmu_taotao.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.bit.scmu_taotao.entity.TTrade;
import com.bit.scmu_taotao.entity.TradeStatus;
import com.bit.scmu_taotao.mapper.TTradeMapper;
import com.bit.scmu_taotao.service.TradeService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

@Slf4j
@Component
public class TradeExpiryJob {
    @Autowired
    private TTradeMapper trades;
    @Autowired
    private TradeService tradeService;

    /** 每次最多处理 100 条，每笔申请独立提交并在锁内复核。 */
    @Scheduled(fixedDelay = 60000, initialDelay = 60000)
    public void expireBatch() {
        for (TTrade trade : trades.selectList(new LambdaQueryWrapper<TTrade>()
                .select(TTrade::getTradeId)
                .eq(TTrade::getTradeStatus, TradeStatus.PENDING)
                .eq(TTrade::getIsDelete, 0)
                .le(TTrade::getExpireTime, LocalDateTime.now())
                .orderByAsc(TTrade::getExpireTime).orderByAsc(TTrade::getTradeId)
                .last("LIMIT 100"))) {
            try {
                tradeService.expireRequest(trade.getTradeId());
            } catch (RuntimeException e) {
                log.error("关闭超时申请失败: tradeId={}", trade.getTradeId(), e);
            }
        }
    }
}
