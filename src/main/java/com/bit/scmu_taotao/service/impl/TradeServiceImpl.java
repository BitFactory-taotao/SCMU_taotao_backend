package com.bit.scmu_taotao.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.bit.scmu_taotao.dto.trade.TradeResponse;
import com.bit.scmu_taotao.entity.*;
import com.bit.scmu_taotao.mapper.ChatMessageMapper;
import com.bit.scmu_taotao.mapper.TGoodsMapper;
import com.bit.scmu_taotao.mapper.TTradeMapper;
import com.bit.scmu_taotao.service.ChatSessionService;
import com.bit.scmu_taotao.service.TGoodsImageService;
import com.bit.scmu_taotao.service.TradeService;
import com.bit.scmu_taotao.util.common.Result;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Date;
import java.util.Locale;

import static com.bit.scmu_taotao.entity.TradeStatus.*;
import static com.bit.scmu_taotao.util.common.KeyDescription.*;

@Slf4j
@Service
public class TradeServiceImpl implements TradeService {
    @Autowired
    private TGoodsMapper goodsMapper;
    @Autowired
    private TTradeMapper trades;
    @Autowired
    private TGoodsImageService images;
    @Autowired
    private ChatSessionService sessions;
    @Autowired
    private ChatMessageMapper messages;

    private enum Cancellation {
        BUYER_WITHDRAW("买家已撤回购买申请"), SELLER_REJECT("卖家已拒绝购买申请"),
        SELLER_WITHDRAW("卖家已撤回出售申请"), BUYER_REJECT("求购者已拒绝出售申请"),
        BUYER_CANCEL("买家已取消交易"), SELLER_CANCEL("卖家已取消交易"),
        REQUEST_EXPIRED("交易申请已超时"), GOODS_RESERVED("商品已被其他买家预订"),
        GOODS_UNAVAILABLE("商品已不可交易");

        final String reason;
        Cancellation(String reason) {
            this.reason = reason;
        }
    }

    /** 所有写操作先锁商品，再锁交易。重复申请返回原记录，保留原价和到期时间。 */
    @Override
    // 商品行锁负责串行化同一商品，避免空申请查询持有相邻商品的间隙锁。
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public Result initiateTrade(Long goodsId, String applicantId) {
        if (applicantId == null) {
            return Result.fail(401, "用户未登录");
        }
        TGoods goods = lockGoods(goodsId);
        if (goods == null || !Integer.valueOf(0).equals(goods.getIsDelete())) {
            return Result.fail(404, "商品不存在");
        }
        if (applicantId.equals(goods.getUserId())) {
            return Result.fail(400, "不能与自己发起交易");
        }
        boolean buy = Integer.valueOf(2).equals(goods.getGoodsType());
        if (!buy && !Integer.valueOf(1).equals(goods.getGoodsType())) {
            return Result.fail(400, "商品类型无效");
        }

        TTrade existing = trades.selectOne(activeFor(goodsId)
                .apply("active_applicant = {0}", applicantId).last("FOR UPDATE"));
        LocalDateTime now = now();
        if (existing != null) {
            if (expired(existing, now)) {
                cancel(existing, Cancellation.REQUEST_EXPIRED, null, now);
            } else if (matchesGoods(goods, existing)) {
                return success(existing, applicantId);
            } else {
                cancel(existing, Cancellation.GOODS_UNAVAILABLE, null, now);
            }
        }
        if (!available(goods, GOODS_STATUS_ONLINE)) {
            return Result.fail(409, "商品当前不可交易");
        }

        TTrade trade = new TTrade();
        trade.setGoodsId(goodsId);
        trade.setGoodsTypeSnapshot(goods.getGoodsType());
        trade.setBuyerId(buy ? goods.getUserId() : applicantId);
        trade.setSellerId(buy ? applicantId : goods.getUserId());
        trade.setTradeStatus(PENDING);
        trade.setTradePrice(goods.getPrice());
        trade.setTradePlace(goods.getExchangePlace());
        trade.setGoodsNameSnapshot(goods.getGoodsName());
        trade.setGoodsNoteSnapshot(goods.getGoodsNote());
        trade.setGoodsImageSnapshot(images.getMainImageUrl(goodsId));
        trade.setCreateTime(now);
        trade.setUpdateTime(now);
        trade.setExpireTime(now.plusHours(TRADE_INTENT_EXPIRE_HOURS));
        trade.setIsDelete(0);
        trade.setChatId(sessions.openSession(applicantId, goods.getUserId()).chatId());
        if (trades.insert(trade) != 1 || trade.getTradeId() == null) {
            throw new IllegalStateException("交易申请保存失败");
        }
        notifyTrade(trade, applicantId, buy ? "卖家已发起出售申请，求购预算仅供参考" : "买家已发起购买申请");
        return success(trade, applicantId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Result changeTrade(Long tradeId, Action action, String userId) {
        if (userId == null) {
            return Result.fail(401, "用户未登录");
        }
        Long goodsId = trades.findGoodsId(tradeId);
        if (goodsId == null) {
            return Result.fail(404, "交易不存在");
        }
        TGoods goods = lockGoods(goodsId);
        TTrade trade = lockTrade(tradeId, goodsId);
        if (trade == null) {
            return Result.fail(404, "交易不存在");
        }
        if (!action.allows(trade, userId)) {
            return Result.fail(403, "无权执行该交易操作");
        }
        if (!action.matchesStatus(trade)) {
            return Result.fail(409, "交易状态已变化，请刷新后重试");
        }
        LocalDateTime now = now();
        if (expired(trade, now)) {
            cancel(trade, Cancellation.REQUEST_EXPIRED, null, now);
            return Result.fail(409, "交易申请已超时");
        }
        if (!matchesGoods(goods, trade)) {
            cancel(trade, Cancellation.GOODS_UNAVAILABLE, null, now);
            return Result.fail(409, "商品当前不可交易");
        }
        switch (action) {
            case WITHDRAW -> cancel(trade, trade.buyRequest() ? Cancellation.SELLER_WITHDRAW
                    : Cancellation.BUYER_WITHDRAW, userId, now);
            case REJECT -> cancel(trade, trade.buyRequest() ? Cancellation.BUYER_REJECT
                    : Cancellation.SELLER_REJECT, userId, now);
            case ACCEPT -> {
                moveGoods(goodsId, GOODS_STATUS_ONLINE, GOODS_STATUS_TRADING);
                trade.setAcceptTime(now);
                transition(trade, TRADING, now);
                notifyTrade(trade, userId, trade.buyRequest() ? "求购者已同意出售申请，请协商价格并线下交付"
                        : "卖家已同意申请，请线下交付后由买家确认收货");
                for (TTrade other : trades.selectList(activeFor(goodsId)
                        .eq(TTrade::getTradeStatus, PENDING).orderByAsc(TTrade::getTradeId).last("FOR UPDATE"))) {
                    cancel(other, expired(other, now) ? Cancellation.REQUEST_EXPIRED : Cancellation.GOODS_RESERVED,
                            null, now);
                }
            }
            case CANCEL -> {
                moveGoods(goodsId, GOODS_STATUS_TRADING, GOODS_STATUS_ONLINE);
                cancel(trade, userId.equals(trade.getBuyerId()) ? Cancellation.BUYER_CANCEL : Cancellation.SELLER_CANCEL, userId, now);
            }
            case COMPLETE -> {
                moveGoods(goodsId, GOODS_STATUS_TRADING, GOODS_STATUS_SOLD);
                trade.setTradeTime(now);
                transition(trade, COMPLETED, now);
                notifyTrade(trade, userId, "买家已确认收货，交易完成");
            }
        }
        return success(trade, userId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void expireRequest(Long tradeId) {
        Long goodsId = trades.findGoodsId(tradeId);
        if (goodsId == null) {
            return;
        }
        lockGoods(goodsId);
        TTrade trade = lockTrade(tradeId, goodsId);
        LocalDateTime now = now();
        if (trade != null && expired(trade, now)) {
            cancel(trade, Cancellation.REQUEST_EXPIRED, null, now);
        }
    }

    /** 下架、删除、切换类型或巡检驳回时，在商品变更事务内关闭有效交易。 */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void closeUnavailableGoods(Long goodsId) {
        lockGoods(goodsId);
        LocalDateTime now = now();
        for (TTrade trade : trades.selectList(activeFor(goodsId).orderByAsc(TTrade::getTradeId).last("FOR UPDATE"))) {
            cancel(trade, expired(trade, now) ? Cancellation.REQUEST_EXPIRED : Cancellation.GOODS_UNAVAILABLE,
                    null, now);
        }
    }

    private TGoods lockGoods(Long goodsId) {
        return goodsMapper.selectOne(new LambdaQueryWrapper<TGoods>()
                .eq(TGoods::getGoodsId, goodsId).last("FOR UPDATE"));
    }

    private TTrade lockTrade(Long tradeId, Long goodsId) {
        return trades.selectOne(new LambdaQueryWrapper<TTrade>()
                .eq(TTrade::getTradeId, tradeId).eq(TTrade::getGoodsId, goodsId)
                .eq(TTrade::getIsDelete, 0).last("FOR UPDATE"));
    }

    private LambdaQueryWrapper<TTrade> activeFor(Long goodsId) {
        return new LambdaQueryWrapper<TTrade>().eq(TTrade::getGoodsId, goodsId)
                .eq(TTrade::getIsDelete, 0).in(TTrade::getTradeStatus, PENDING, TRADING);
    }

    private boolean matchesGoods(TGoods goods, TTrade trade) {
        return available(goods, trade.getTradeStatus() == TRADING ? GOODS_STATUS_TRADING : GOODS_STATUS_ONLINE)
                && trade.getGoodsTypeSnapshot().equals(goods.getGoodsType())
                && trade.publisherId().equals(goods.getUserId());
    }

    private boolean available(TGoods goods, int expected) {
        return goods != null && Integer.valueOf(0).equals(goods.getIsDelete())
                && !Integer.valueOf(2).equals(goods.getIsAudited())
                && Integer.valueOf(expected).equals(goods.getGoodsStatus());
    }

    private LocalDateTime now() {
        return LocalDateTime.now().withNano(0);
    }

    private boolean expired(TTrade trade, LocalDateTime now) {
        return trade.getTradeStatus() == PENDING && !trade.getExpireTime().isAfter(now);
    }

    private void moveGoods(Long goodsId, int before, int after) {
        int changed = goodsMapper.update(null, new LambdaUpdateWrapper<TGoods>()
                .eq(TGoods::getGoodsId, goodsId).eq(TGoods::getGoodsStatus, before)
                .eq(TGoods::getIsDelete, 0).set(TGoods::getGoodsStatus, after));
        if (changed != 1) {
            throw new OptimisticLockingFailureException("商品状态已变化");
        }
    }

    private void cancel(TTrade trade, Cancellation type, String actor, LocalDateTime now) {
        trade.setCancelTime(now);
        trade.setCancelUserId(actor);
        trade.setCancelType(type.name().toLowerCase(Locale.ROOT));
        trade.setCancelReason(type == Cancellation.GOODS_RESERVED && trade.buyRequest()
                ? "求购者已选择其他卖家" : type.reason);
        transition(trade, CANCELLED, now);
        notifyTrade(trade, actor == null ? trade.publisherId() : actor, trade.getCancelReason());
    }

    private void transition(TTrade trade, TradeStatus next, LocalDateTime now) {
        TradeStatus before = trade.getTradeStatus();
        trade.setTradeStatus(next);
        trade.setUpdateTime(now);
        if (trades.update(trade, new LambdaUpdateWrapper<TTrade>()
                .eq(TTrade::getTradeId, trade.getTradeId())
                .eq(TTrade::getIsDelete, 0).eq(TTrade::getTradeStatus, before)) != 1) {
            throw new OptimisticLockingFailureException("交易状态已变化");
        }
        log.info("交易状态更新: tradeId={}, goodsId={}, {} -> {}", trade.getTradeId(), trade.getGoodsId(), before, next);
    }

    private void notifyTrade(TTrade trade, String sender, String content) {
        ChatMessage message = new ChatMessage();
        message.setChatId(trade.getChatId());
        message.setTradeId(trade.getTradeId());
        message.setSendId(sender);
        message.setReceiveId(sender.equals(trade.getBuyerId()) ? trade.getSellerId() : trade.getBuyerId());
        message.setMsgType(1);
        message.setContentType("TRADE_EVENT");
        message.setMsgContent(content);
        message.setIsRead(0);
        message.setIsDelete(0);
        ChatSession update = new ChatSession();
        update.setChatId(trade.getChatId());
        update.setLastMsg(content);
        update.setLastTime(new Date());
        if (messages.insert(message) != 1 || !sessions.updateById(update)) {
            throw new IllegalStateException("交易消息保存失败");
        }
    }

    private Result success(TTrade trade, String userId) {
        return Result.ok("操作成功", TradeResponse.from(trade, userId, false));
    }
}
