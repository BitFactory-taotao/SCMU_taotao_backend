package com.bit.scmu_taotao.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.bit.scmu_taotao.dto.trade.TradeResponse;
import com.bit.scmu_taotao.entity.*;
import com.bit.scmu_taotao.mapper.ChatMessageMapper;
import com.bit.scmu_taotao.mapper.TEvaluateMapper;
import com.bit.scmu_taotao.mapper.TGoodsMapper;
import com.bit.scmu_taotao.mapper.TTradeMapper;
import com.bit.scmu_taotao.mapper.TUserMapper;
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

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Date;
import java.util.Locale;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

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
    @Autowired
    private TUserMapper users;
    @Autowired
    private TEvaluateMapper evaluations;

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

    @Override
    public Result listTrades(String userId, String tab, int page, int size) {
        LocalDateTime now = now();
        var query = new LambdaQueryWrapper<TTrade>().eq(TTrade::getIsDelete, 0)
                .and(q -> q.eq(TTrade::getBuyerId, userId).or().eq(TTrade::getSellerId, userId));
        switch (tab) {
            case "all" -> { }
            case "pending" -> query.eq(TTrade::getTradeStatus, PENDING).gt(TTrade::getExpireTime, now);
            case "trading" -> query.eq(TTrade::getTradeStatus, TRADING);
            case "ended" -> query.and(q -> q.in(TTrade::getTradeStatus, COMPLETED, CANCELLED)
                    .or(w -> w.eq(TTrade::getTradeStatus, PENDING).le(TTrade::getExpireTime, now)));
            default -> { return Result.fail(400, "交易标签无效"); }
        }
        Page<TTrade> result = trades.selectPage(new Page<>(page, size),
                query.orderByDesc(TTrade::getUpdateTime).orderByDesc(TTrade::getTradeId));
        return Result.ok("查询成功", Map.of("total", result.getTotal(), "pages", result.getPages(),
                "list", responses(result.getRecords(), userId, now)));
    }

    @Override
    public Result tradeDetail(String userId, Long tradeId) {
        TTrade trade = trades.selectById(tradeId);
        if (trade == null || !Integer.valueOf(0).equals(trade.getIsDelete())) {
            return Result.fail(404, "交易不存在");
        }
        if (!userId.equals(trade.getBuyerId()) && !userId.equals(trade.getSellerId())) {
            return Result.fail(403, "仅交易双方可查看交易");
        }
        return Result.ok("查询成功", responses(List.of(trade), userId, now()).get(0));
    }

    @Override
    public Long activeTradeId(Long goodsId, String userId) {
        if (userId == null) {
            return null;
        }
        // 发布者可收到多份申请，仅在选定交易对象后提供唯一入口。
        TTrade trade = trades.selectOne(activeFor(goodsId).select(TTrade::getTradeId)
                .and(q -> q.eq(TTrade::getBuyerId, userId).or().eq(TTrade::getSellerId, userId))
                .and(q -> q.eq(TTrade::getTradeStatus, TRADING)
                        .or(p -> p.gt(TTrade::getExpireTime, now()).apply("active_applicant = {0}", userId))));
        return trade == null ? null : trade.getTradeId();
    }

    private String counterpart(TTrade trade, String userId) {
        return userId.equals(trade.getBuyerId()) ? trade.getSellerId() : trade.getBuyerId();
    }

    /** 批量补齐昵称和评价状态。定时任务尚未处理的超时申请只调整展示，不在查询中写库。 */
    private List<TradeResponse> responses(List<TTrade> rows, String userId, LocalDateTime now) {
        if (rows.isEmpty()) {
            return List.of();
        }
        Map<String, String> names = new HashMap<>();
        users.selectByIds(rows.stream().map(t -> counterpart(t, userId)).distinct().toList())
                .forEach(u -> names.put(u.getUserId(), u.getUserName()));
        List<Long> completed = rows.stream().filter(t -> t.getTradeStatus() == COMPLETED && userId.equals(t.getBuyerId()))
                .map(TTrade::getTradeId).toList();
        Set<Long> evaluated = completed.isEmpty() ? Set.of() : evaluations.selectList(new LambdaQueryWrapper<TEvaluate>()
                .select(TEvaluate::getTradeId).in(TEvaluate::getTradeId, completed).eq(TEvaluate::getIsDelete, 0))
                .stream().map(TEvaluate::getTradeId).collect(Collectors.toSet());
        return rows.stream().map(t -> {
            if (expired(t, now)) {
                t.setTradeStatus(CANCELLED);
                t.setCancelTime(t.getExpireTime());
                t.setCancelType("request_expired");
                t.setCancelReason(Cancellation.REQUEST_EXPIRED.reason);
            }
            return TradeResponse.from(t, userId, evaluated.contains(t.getTradeId()), names.get(counterpart(t, userId)));
        }).toList();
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

        TTrade trade = createPending(goods, applicantId, goods.getPrice(), now, now.plusHours(TRADE_INTENT_EXPIRE_HOURS));
        notifyTrade(trade, applicantId, buy ? "卖家已发起出售申请，求购预算仅供参考" : "买家已发起购买申请");
        return success(trade, applicantId);
    }

    /** 旧申请按商品串行导入，不重发聊天事件，也不复活已处理过的申请。 */
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public String importIntent(TradeIntentMigration.Intent intent, boolean apply) {
        TGoods goods = apply ? lockGoods(intent.goodsId()) : goodsMapper.selectById(intent.goodsId());
        if (!intent.expires().isAfter(now())) {
            return "expired";
        }
        if (goods != null && Integer.valueOf(2).equals(goods.getGoodsType())) {
            return "buy";
        }
        if (!available(goods, GOODS_STATUS_ONLINE) || !Integer.valueOf(1).equals(goods.getGoodsType())
                || !intent.seller().equals(goods.getUserId())) {
            return "unavailable";
        }
        if (users.selectCount(new LambdaQueryWrapper<TUser>().in(TUser::getUserId, intent.buyer(), intent.seller())
                .eq(TUser::getIsDelete, 0)) != 2) {
            return "invalid";
        }
        if (trades.exists(new LambdaQueryWrapper<TTrade>().eq(TTrade::getGoodsId, intent.goodsId())
                .and(q -> q.apply("active_applicant = {0}", intent.buyer())
                        .or().eq(TTrade::getTradeStatus, TRADING)
                        .or(w -> w.eq(TTrade::getBuyerId, intent.buyer()).ge(TTrade::getCreateTime, intent.created()))))) {
            return "existing";
        }
        if (!apply) {
            return "eligible";
        }
        createPending(goods, intent.buyer(), intent.price(), intent.created(), intent.expires());
        return "imported";
    }

    private TTrade createPending(TGoods goods, String applicantId, BigDecimal price,
                                 LocalDateTime now, LocalDateTime expires) {
        Long goodsId = goods.getGoodsId();
        boolean buy = goods.getGoodsType() == 2;
        TTrade trade = new TTrade();
        trade.setGoodsId(goodsId);
        trade.setGoodsTypeSnapshot(goods.getGoodsType());
        trade.setBuyerId(buy ? goods.getUserId() : applicantId);
        trade.setSellerId(buy ? applicantId : goods.getUserId());
        trade.setTradeStatus(PENDING);
        trade.setTradePrice(price);
        trade.setTradePlace(goods.getExchangePlace());
        trade.setGoodsNameSnapshot(goods.getGoodsName());
        trade.setGoodsNoteSnapshot(goods.getGoodsNote());
        trade.setGoodsImageSnapshot(images.getMainImageUrl(goodsId));
        trade.setCreateTime(now);
        trade.setUpdateTime(now);
        trade.setExpireTime(expires);
        trade.setIsDelete(0);
        trade.setChatId(sessions.openSession(applicantId, goods.getUserId()).chatId());
        if (trades.insert(trade) != 1 || trade.getTradeId() == null) {
            throw new IllegalStateException("交易申请保存失败");
        }
        return trade;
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
        if (!sessions.updateById(update) || messages.insert(message) != 1) {
            throw new IllegalStateException("交易消息保存失败");
        }
    }

    private Result success(TTrade trade, String userId) {
        return Result.ok("操作成功", TradeResponse.from(trade, userId, false, null));
    }
}
