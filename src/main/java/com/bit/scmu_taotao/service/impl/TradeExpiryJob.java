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

    // 分批轮转。失败记录下一轮重试，避免异常数据长期挡住后续申请。
    private long lastId;

    /** 每次最多处理 100 条，每笔申请独立提交并在锁内复核。 */
    @Scheduled(fixedDelay = 60000, initialDelay = 60000)
    public void expireBatch() {
        var batch = trades.selectList(new LambdaQueryWrapper<TTrade>()
                .select(TTrade::getTradeId)
                .eq(TTrade::getTradeStatus, TradeStatus.PENDING)
                .eq(TTrade::getIsDelete, 0)
                .le(TTrade::getExpireTime, LocalDateTime.now())
                .gt(TTrade::getTradeId, lastId).orderByAsc(TTrade::getTradeId)
                .last("LIMIT 100"));
        lastId = batch.size() < 100 ? 0 : batch.get(batch.size() - 1).getTradeId();
        for (TTrade trade : batch) {
            try {
                tradeService.expireRequest(trade.getTradeId());
            } catch (RuntimeException e) {
                log.error("关闭超时申请失败: tradeId={}", trade.getTradeId(), e);
            }
        }
    }
}
