package com.bit.scmu_taotao.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.bit.scmu_taotao.entity.ChatMessage;
import com.bit.scmu_taotao.entity.ChatSession;
import com.bit.scmu_taotao.entity.TEvaluate;
import com.bit.scmu_taotao.entity.TGoods;
import com.bit.scmu_taotao.entity.TGoodsCategory;
import com.bit.scmu_taotao.entity.TTrade;
import com.bit.scmu_taotao.entity.TUser;
import com.bit.scmu_taotao.entity.TradeStatus;
import com.bit.scmu_taotao.mapper.ChatMessageMapper;
import com.bit.scmu_taotao.mapper.TEvaluateMapper;
import com.bit.scmu_taotao.service.ChatSessionService;
import com.bit.scmu_taotao.service.TGoodsService;
import com.bit.scmu_taotao.service.TUserService;
import com.bit.scmu_taotao.service.impl.TGoodsCategoryServiceImpl;
import com.bit.scmu_taotao.service.impl.TTradeServiceImpl;
import com.bit.scmu_taotao.service.impl.TradeExpiryJob;
import com.bit.scmu_taotao.service.impl.TradeIntentMigration;
import com.bit.scmu_taotao.service.impl.RecommendationServiceImpl;
import com.bit.scmu_taotao.service.RedisService;
import com.bit.scmu_taotao.mapper.TGoodsMapper;
import com.bit.scmu_taotao.mapper.UserGoodsBrowseMapper;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.bit.scmu_taotao.util.TokenUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;

import static com.bit.scmu_taotao.util.common.KeyDescription.TIME_FORMATTER;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class MessagesTradeIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private TUserService tUserService;

    @Autowired
    private TGoodsService tGoodsService;

    @Autowired
    private TGoodsCategoryServiceImpl tGoodsCategoryService;

    @Autowired
    private ChatSessionService chatSessionService;

    private String otherId;
    private String otherToken;

    @Autowired
    private TokenUtil tokenUtil;

    @Autowired
    private TTradeServiceImpl tTradeService;

    private String buyerId;
    private String sellerId;
    private String buyerToken;
    private String sellerToken;
    private Long goodsId;

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        buyerId = "trade_buyer_" + suffix;
        sellerId = "trade_seller_" + suffix;

        otherId = "trade_other_" + suffix;
        ensureUser(otherId, "其他买家");
        otherToken = tokenUtil.generateToken(otherId);
        ensureUser(buyerId, "测试买家");
        ensureUser(sellerId, "测试卖家");

        Integer categoryId = ensureCategory("交易测试分类");
        goodsId = createGoods(sellerId, categoryId);
        buyerToken = tokenUtil.generateToken(buyerId);
        sellerToken = tokenUtil.generateToken(sellerId);
    }

    @Autowired private ChatMessageMapper messages;
    @Autowired private TEvaluateMapper evaluations;
    @Autowired private TradeExpiryJob expiryJob;

    @Autowired private TradeIntentMigration migration;
    @Autowired private RedisTemplate<String, Object> redis;
    @Autowired private TGoodsMapper goodsMapper;

    @AfterEach
    void tearDown() {
        List<String> participants = List.of(buyerId, sellerId, otherId);
        if (goodsId != null) {
            messages.delete(new LambdaQueryWrapper<ChatMessage>()
                    .in(ChatMessage::getSendId, participants).or().in(ChatMessage::getReceiveId, participants));
            evaluations.delete(new LambdaQueryWrapper<TEvaluate>().eq(TEvaluate::getGoodsId, goodsId));
            tTradeService.remove(new LambdaQueryWrapper<TTrade>().eq(TTrade::getGoodsId, goodsId));
            tGoodsService.removeById(goodsId);
        }
        chatSessionService.remove(new LambdaQueryWrapper<ChatSession>()
                .in(ChatSession::getUser1Id, participants).or().in(ChatSession::getUser2Id, participants));
        for (String token : List.of(buyerToken, sellerToken, otherToken)) {
            tokenUtil.invalidateToken(token);
        }
        tUserService.removeByIds(participants);
    }

    private JsonNode read(String path, String token) throws Exception {
        var request = get(path);
        if (token != null) {
            request.header("Authorization", token);
        }
        return objectMapper.readTree(mockMvc.perform(request).andReturn().getResponse().getContentAsByteArray());
    }

    @Test
    void contactAloneCreatesNoTradeAndOldMessagesNeedNoTradeId() throws Exception {
        long chat = read("/goods/" + goodsId + "/trade", buyerToken).get("data").get("chatId").asLong();
        mockMvc.perform(post("/messages/goods/{id}/contact", goodsId).header("Authorization", buyerToken))
                .andExpect(jsonPath("$.data.chatId").value(chat));
        JsonNode history = read("/messages/" + chat, buyerToken).get("data").get("list");
        assertFalse(history.isEmpty());
        history.forEach(item -> assertFalse(item.has("tradeId")));
        assertEquals(0, read("/trade", buyerToken).get("data").get("total").asInt());
    }

    @Test
    void historicalSaleNeedsNoChatAndSharesListWithNewSellRole() throws Exception {
        TTrade history = new TTrade();
        history.setTradeStatus(TradeStatus.COMPLETED);
        history.setGoodsId(goodsId);
        history.setGoodsTypeSnapshot(1);
        history.setGoodsNameSnapshot("旧成交");
        history.setBuyerId(buyerId);
        history.setSellerId(sellerId);
        LocalDateTime completedAt = LocalDateTime.now().minusYears(1).withNano(0);
        history.setCreateTime(completedAt.minusHours(1));
        history.setUpdateTime(completedAt);
        history.setTradeTime(completedAt);
        history.setTradePrice(BigDecimal.TEN);
        history.setIsDelete(0);
        assertTrue(tTradeService.save(history));
        JsonNode old = read("/trade/" + history.getTradeId(), buyerToken).get("data");
        assertEquals("completed", old.get("tradeStatus").asText());
        assertFalse(old.has("chatId"));
        assertEquals("sell", old.get("type").asText());
        assertEquals(List.of("detail", "evaluate"), actions(old));
        assertTrue(tGoodsService.lambdaUpdate().eq(TGoods::getGoodsId, goodsId)
                .set(TGoods::getUserId, buyerId).update());
        apply(otherToken);
        JsonNode records = read("/trade?size=100", buyerToken).at("/data/list");
        assertEquals(2, records.size());
        assertEquals("seller", records.get(0).get("role").asText());
        assertEquals("buyer", records.get(1).get("role").asText());
    }

    @Test
    void tradeCenterIsPrivateAndPagedByStatus() throws Exception {
        mockMvc.perform(get("/trade")).andExpect(status().isUnauthorized());
        for (String query : List.of("?tab=completed", "?size=0", "?page=-1", "?size=oops", "/0")) {
            assertEquals(400, read("/trade" + query, buyerToken).path("code").asInt(), query);
        }
        assertEquals(404, read("/trade/" + Long.MAX_VALUE, buyerToken).path("code").asInt());
        JsonNode first = apply(buyerToken);
        long id = first.get("tradeId").asLong();
        assertEquals(403, read("/trade/" + id, otherToken).path("code").asInt());
        assertEquals(0, read("/trade", otherToken).get("data").get("total").asInt());
        JsonNode detail = read("/trade/" + id, sellerToken).get("data");
        assertEquals("测试买家", detail.get("counterpartName").asText());
        assertEquals(List.of("contact", "accept", "reject"), actions(detail));
        assertEquals(id, read("/messages/" + first.get("chatId"), buyerToken).at("/data/list/0/tradeId").asLong());
        long second = apply(otherToken).get("tradeId").asLong();
        JsonNode page = read("/trade?tab=pending&size=1", sellerToken).get("data");
        assertEquals(2, page.get("total").asInt());
        assertEquals(2, page.get("pages").asInt());
        assertEquals(second, page.at("/list/0/tradeId").asLong());
        assertEquals(id, read("/trade?page=2&size=1", sellerToken).at("/data/list/0/tradeId").asLong());
        assertEquals(200, code(id, "accept", sellerToken));
        assertEquals(id, read("/trade?tab=trading", buyerToken).at("/data/list/0/tradeId").asLong());
        assertEquals(second, read("/trade?tab=ended", sellerToken).at("/data/list/0/tradeId").asLong());
        assertEquals(0, read("/trade?tab=ended", buyerToken).get("data").get("total").asInt());
        assertEquals(200, code(id, "cancel", buyerToken));
        assertTrue(tGoodsService.lambdaUpdate().eq(TGoods::getGoodsId, goodsId)
                .set(TGoods::getGoodsStatus, 2).set(TGoods::getGoodsName, "新名称").update());
        assertEquals("交易测试商品", read("/trade/" + id, buyerToken).at("/data/goodsName").asText());
    }

    @Test
    void buyPostLinksOnlyMyActiveTrade() throws Exception {
        useBuyPost();
        long id = apply(sellerToken).get("tradeId").asLong();
        String path = "/goods/" + goodsId;
        assertEquals("online", read(path, null).at("/data/goodsStatus").asText());
        assertEquals(id, read(path, sellerToken).at("/data/activeTradeId").asLong());
        assertFalse(read(path, otherToken).get("data").has("activeTradeId"));
        assertEquals("seller", read("/trade", sellerToken).at("/data/list/0/role").asText());
        assertEquals("buy", read("/trade/" + id, buyerToken).at("/data/type").asText());
        assertEquals(200, code(id, "accept", buyerToken));
        assertEquals("trading", read(path, null).at("/data/goodsStatus").asText());
        assertFalse(read(path, null).get("data").has("activeTradeId"));
        assertEquals(id, read(path, buyerToken).at("/data/activeTradeId").asLong());
        assertEquals(200, code(id, "complete", buyerToken));
        assertEquals("sold", read(path, buyerToken).at("/data/goodsStatus").asText());
        assertFalse(read(path, sellerToken).get("data").has("activeTradeId"));
        assertEquals(List.of("detail", "evaluate"), actions(read("/trade/" + id, buyerToken).get("data")));
        assertEquals(200, evaluate());
        assertEquals(List.of("detail"), actions(read("/trade/" + id, buyerToken).get("data")));
    }

    @Test
    void expiredBeforeSweepHasNoActionsOrActiveLink() throws Exception {
        long id = apply(buyerToken).get("tradeId").asLong();
        expire(id);
        assertEquals(0, read("/trade?tab=pending", buyerToken).get("data").get("total").asInt());
        assertEquals("request_expired", read("/trade?tab=ended", buyerToken).at("/data/list/0/cancelType").asText());
        assertEquals(List.of("detail"), actions(read("/trade/" + id, sellerToken).get("data")));
        assertFalse(read("/goods/" + goodsId, buyerToken).get("data").has("activeTradeId"));
        assertEquals(TradeStatus.PENDING, tTradeService.getById(id).getTradeStatus());
    }

    @Test
    void cachedRecommendationsTrackReservationAndCancellation() throws Exception {
        var cache = mock(RedisService.class);
        var service = new RecommendationServiceImpl();
        ReflectionTestUtils.setField(service, "redisService", cache);
        ReflectionTestUtils.setField(service, "tGoodsMapper", goodsMapper);
        ReflectionTestUtils.setField(service, "userGoodsBrowseMapper", mock(UserGoodsBrowseMapper.class));
        when(cache.get("recommendation:hot_goods_cache")).thenReturn(List.of(
                Map.of("goods_id", Long.MAX_VALUE), Map.of("goods_id", goodsId, "category_id", 1, "view_count", 0,
                        "price", BigDecimal.ONE, "credit_star", 5, "credit_score", 100, "is_favorited", false)));
        assertEquals(goodsId, service.getRecommendations(null, 1, 1).getList().get(0).getGoodsId());
        long id = apply(buyerToken).get("tradeId").asLong();
        assertEquals(200, code(id, "accept", sellerToken));
        assertEquals(0L, service.getRecommendations(null, 1, 1).getTotal());
        assertEquals(200, code(id, "cancel", sellerToken));
        assertEquals(1L, service.getRecommendations(null, 1, 1).getTotal());
    }

    @Test
    void migrateExistingRequestsOnceWithoutRenewal() throws Exception {
        String key = "trade:req:" + goodsId + ":" + buyerId;
        LocalDateTime created = LocalDateTime.now().minusHours(5).withNano(0);
        var snapshot = new java.util.HashMap<String, Object>();
        snapshot.put("goodsId", goodsId);
        snapshot.put("buyerId", buyerId);
        snapshot.put("sellerId", sellerId);
        snapshot.put("unitPrice", new BigDecimal("6.10"));
        snapshot.put("requestTime", created.format(TIME_FORMATTER));
        try {
            redis.opsForValue().set(key, snapshot, 2, TimeUnit.HOURS);
            assertEquals(Map.of("eligible", 1), migration.migrate(false, goodsId));
            assertEquals(0, read("/trade", buyerToken).get("data").get("total").asInt());
            assertEquals(Map.of("imported", 1), migration.migrate(true, goodsId));
            assertEquals(Map.of("existing", 1), migration.migrate(true, goodsId));
            JsonNode migrated = read("/trade", buyerToken).at("/data/list/0");
            assertEquals(created, time(migrated, "createTime"));
            assertTrue(time(migrated, "expireTime").isBefore(LocalDateTime.now().plusHours(2)));
            assertTrue(time(migrated, "expireTime").isAfter(LocalDateTime.now().plusMinutes(119)));
            assertEquals(6.10, migrated.get("tradePrice").asDouble());
            assertTrue(migrated.has("chatId"));
            assertEquals(200, code(migrated.get("tradeId").asLong(), "withdraw", buyerToken));
            assertEquals(Map.of("existing", 1), migration.migrate(true, goodsId));
            assertTrue(redis.hasKey(key));
            snapshot.put("requestTime", created.minusDays(3).format(TIME_FORMATTER));
            redis.opsForValue().set(key, snapshot, 1, TimeUnit.HOURS);
            assertEquals(Map.of("expired", 1), migration.migrate(true, goodsId));
            snapshot.put("requestTime", created.format(TIME_FORMATTER));
            redis.opsForValue().set(key, snapshot, 1, TimeUnit.HOURS);
            assertTrue(tGoodsService.lambdaUpdate().eq(TGoods::getGoodsId, goodsId)
                    .set(TGoods::getGoodsStatus, 2).update());
            assertEquals(Map.of("unavailable", 1), migration.migrate(true, goodsId));
            useBuyPost();
            assertEquals(Map.of("buy", 1), migration.migrate(true, goodsId));
            snapshot.put("unitPrice", "bad-price");
            redis.opsForValue().set(key, snapshot, 1, TimeUnit.HOURS);
            assertEquals(Map.of("invalid", 1), migration.migrate(true, goodsId));
        } finally {
            redis.delete(key);
        }
    }

    @Test
    void requestUsesSnapshotsAndDoesNotRenew() throws Exception {
        JsonNode first = apply(buyerToken);
        long id = first.get("tradeId").asLong();
        assertEquals("pending", first.get("tradeStatus").asText());
        assertEquals("sell", first.get("type").asText());
        assertEquals("buyer", first.get("role").asText());
        assertEquals("交易测试商品", first.get("goodsName").asText());
        assertEquals(List.of("contact", "withdraw"), actions(first));
        assertEquals(time(first, "createTime").plusHours(48), time(first, "expireTime"));
        assertFalse(first.has("tradeTime"));
        assertTrue(tGoodsService.lambdaUpdate().eq(TGoods::getGoodsId, goodsId)
                .set(TGoods::getPrice, BigDecimal.TEN).update());
        assertEquals(first, apply(buyerToken));
        assertEquals(1, eventCount(id));
        assertEquals(0, goodsStatus());
        assertBought(0);
        assertEquals(404, evaluate());
    }

    @Test
    void onlyBuyerCanCompleteAndEvaluateAfterAcceptance() throws Exception {
        long id = apply(buyerToken).get("tradeId").asLong();
        assertEquals(403, code(id, "accept", buyerToken));
        assertEquals(403, code(id, "withdraw", sellerToken));
        assertEquals(409, code(id, "complete", buyerToken));
        JsonNode accepted = change(id, "accept", sellerToken).get("data");
        assertEquals("trading", accepted.get("tradeStatus").asText());
        assertEquals("seller", accepted.get("role").asText());
        assertEquals(List.of("contact", "cancel"), actions(accepted));
        assertTrue(accepted.has("acceptTime"));
        assertFalse(accepted.has("tradeTime"));
        assertFalse(accepted.has("expireTime"));
        assertEquals(4, goodsStatus());
        assertEquals(List.of("contact", "complete", "cancel"), actions(apply(buyerToken)));
        assertEquals(403, code(id, "complete", sellerToken));
        assertEquals(403, code(id, "cancel", otherToken));
        assertEquals(409, code(id, "withdraw", buyerToken));
        assertEquals(409, code(id, "reject", sellerToken));
        assertBought(0);
        assertEquals(404, evaluate());
        JsonNode completed = change(id, "complete", buyerToken).get("data");
        assertEquals("completed", completed.get("tradeStatus").asText());
        assertEquals(List.of("detail", "evaluate"), actions(completed));
        assertTrue(completed.has("tradeTime"));
        assertEquals(1, goodsStatus());
        assertEquals(409, code(id, "cancel", sellerToken));
        assertEquals(409, code(id, "complete", buyerToken));
        assertEquals(3, eventCount(id));
        assertBought(1);
        assertEquals(200, evaluate());
        assertEquals(id, evaluations.selectOne(new LambdaQueryWrapper<TEvaluate>()
                .eq(TEvaluate::getGoodsId, goodsId)).getTradeId().longValue());
    }

    @Test
    void withdrawRejectAndCancelKeepHistory() throws Exception {
        long id = apply(buyerToken).get("tradeId").asLong();
        assertCancelled(change(id, "withdraw", buyerToken), "buyer_withdraw");
        long next = apply(buyerToken).get("tradeId").asLong();
        assertNotEquals(id, next);
        assertEquals(409, code(id, "accept", sellerToken));
        assertCancelled(change(next, "reject", sellerToken), "seller_reject");
        for (boolean buyer : List.of(true, false)) {
            long current = apply(buyerToken).get("tradeId").asLong();
            assertEquals(200, code(current, "accept", sellerToken));
            assertCancelled(change(current, "cancel", buyer ? buyerToken : sellerToken),
                    buyer ? "buyer_cancel" : "seller_cancel");
            assertEquals(buyer ? buyerId : sellerId, tTradeService.getById(current).getCancelUserId());
            assertEquals(0, goodsStatus());
            assertEquals(409, code(current, "complete", buyerToken));
        }
        assertBought(0);
        assertEquals(404, evaluate());
    }

    @Test
    void timeoutIsCheckedBothOnWriteAndInBatch() throws Exception {
        long first = apply(buyerToken).get("tradeId").asLong();
        expire(first);
        assertEquals(409, code(first, "accept", sellerToken));
        assertEquals("request_expired", tTradeService.getById(first).getCancelType());
        long second = apply(buyerToken).get("tradeId").asLong();
        assertNotEquals(first, second);
        expire(second);
        expiryJob.expireBatch();
        expiryJob.expireBatch();
        assertEquals("request_expired", tTradeService.getById(second).getCancelType());
        assertEquals(2, eventCount(second));
        long third = apply(buyerToken).get("tradeId").asLong();
        assertEquals(200, code(third, "accept", sellerToken));
        expire(third);
        expiryJob.expireBatch();
        assertEquals(TradeStatus.TRADING, tTradeService.getById(third).getTradeStatus());
    }

    @Test
    void concurrentApplicationsAndAcceptanceReserveExactlyOne() throws Exception {
        List<Long> ids = race(() -> apply(buyerToken).get("tradeId").asLong(),
                () -> apply(otherToken).get("tradeId").asLong());
        assertNotEquals(ids.get(0), ids.get(1));
        assertRace(race(() -> code(ids.get(0), "accept", sellerToken),
                () -> code(ids.get(1), "accept", sellerToken)));
        TTrade first = tTradeService.getById(ids.get(0));
        TTrade second = tTradeService.getById(ids.get(1));
        TTrade winner = first.getTradeStatus() == TradeStatus.TRADING ? first : second;
        TTrade loser = winner == first ? second : first;
        assertEquals(TradeStatus.TRADING, winner.getTradeStatus());
        assertEquals(TradeStatus.CANCELLED, loser.getTradeStatus());
        assertEquals("goods_reserved", loser.getCancelType());
        assertEquals(4, goodsStatus());
        assertEquals(200, code(winner.getTradeId(), "cancel", sellerToken));
        assertEquals(0, goodsStatus());
        assertEquals(TradeStatus.CANCELLED, tTradeService.getById(loser.getTradeId()).getTradeStatus());
    }

    @Test
    void concurrentRetriesAndCompletionAreAtomic() throws Exception {
        List<Long> ids = race(() -> apply(buyerToken).get("tradeId").asLong(),
                () -> apply(buyerToken).get("tradeId").asLong());
        assertEquals(ids.get(0), ids.get(1));
        long id = ids.get(0);
        assertEquals(1, eventCount(id));
        assertEquals(200, code(id, "accept", sellerToken));
        assertRace(race(() -> code(id, "complete", buyerToken), () -> code(id, "cancel", sellerToken)));
        TTrade result = tTradeService.getById(id);
        assertTrue(List.of(TradeStatus.COMPLETED, TradeStatus.CANCELLED).contains(result.getTradeStatus()));
        assertEquals(result.getTradeStatus() == TradeStatus.COMPLETED ? 1 : 0, goodsStatus());
        assertEquals(3, eventCount(id));
    }

    @Test
    void messageFailureRollsBackGoodsAndTrade() throws Exception {
        long id = apply(buyerToken).get("tradeId").asLong();
        // 模拟会话记录丢失，交易消息或会话摘要写入应失败，整笔操作回滚。
        assertTrue(tTradeService.lambdaUpdate().eq(TTrade::getTradeId, id).set(TTrade::getChatId, -1L).update());
        assertEquals(500, code(id, "accept", sellerToken));
        assertEquals(0, goodsStatus());
        assertEquals(TradeStatus.PENDING, tTradeService.getById(id).getTradeStatus());
        assertEquals(1, eventCount(id));
    }

    @Test
    void reservedGoodsRejectManualChangesAndRemainReservedOnApproval() throws Exception {
        long id = apply(buyerToken).get("tradeId").asLong();
        assertEquals(200, code(id, "accept", sellerToken));
        mockMvc.perform(put("/user/goods/{goodsId}", goodsId).header("Authorization", sellerToken)
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsBytes(
                                Map.of("name", "修改", "desc", "描述", "price", 20, "type", "buy"))))
                .andExpect(jsonPath("$.code").value(409));
        mockMvc.perform(put("/user/goods/{goodsId}/offline", goodsId).header("Authorization", sellerToken))
                .andExpect(jsonPath("$.code").value(409));
        mockMvc.perform(delete("/user/goods/{goodsId}", goodsId).header("Authorization", sellerToken))
                .andExpect(jsonPath("$.code").value(409));
        assertEquals(200, tGoodsService.approveAuditGoods(List.of(goodsId)).getCode());
        assertEquals(4, goodsStatus());
        assertEquals(200, code(id, "cancel", buyerToken));
        long next = apply(buyerToken).get("tradeId").asLong();
        mockMvc.perform(put("/user/goods/{goodsId}/offline", goodsId).header("Authorization", sellerToken))
                .andExpect(jsonPath("$.code").value(200));
        assertEquals("goods_unavailable", tTradeService.getById(next).getCancelType());
        assertEquals(2, goodsStatus());
    }

    @Test
    void typeChangeClosesOldApplicationAndKeepsOriginalRoles() throws Exception {
        long id = apply(buyerToken).get("tradeId").asLong();
        assertTrue(tGoodsService.lambdaUpdate().eq(TGoods::getGoodsId, goodsId).set(TGoods::getGoodsType, 2).update());
        assertEquals(409, code(id, "accept", sellerToken));
        TTrade old = tTradeService.getById(id);
        assertEquals("sell", old.type());
        assertEquals(buyerId, old.applicantId());
        assertEquals(TradeStatus.CANCELLED, old.getTradeStatus());
        mockMvc.perform(post("/messages/goods/{goodsId}/contact", goodsId).header("Authorization", buyerToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.chatId").isNumber())
                .andExpect(jsonPath("$.data.sellerId").value(sellerId));
        JsonNode fresh = apply(buyerToken);
        assertEquals("buy", fresh.get("type").asText());
        assertEquals("seller", fresh.get("role").asText());
        assertNotEquals(id, fresh.get("tradeId").asLong());
        assertEquals(0, goodsStatus());
    }

    private void useBuyPost() {
        assertTrue(tGoodsService.lambdaUpdate().eq(TGoods::getGoodsId, goodsId)
                .set(TGoods::getGoodsType, 2).set(TGoods::getUserId, buyerId).update());
    }

    @Test
    void sellerAppliesAndOnlyActualBuyerCanApproveReceiveAndEvaluate() throws Exception {
        useBuyPost();
        mockMvc.perform(post("/trade").header("Authorization", buyerToken)
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsBytes(Map.of("goodsId", goodsId))))
                .andExpect(jsonPath("$.code").value(400));
        JsonNode first = apply(sellerToken);
        long id = first.get("tradeId").asLong();
        assertEquals("buy", first.get("type").asText());
        assertEquals("seller", first.get("role").asText());
        assertEquals(buyerId, first.get("buyerId").asText());
        assertEquals(sellerId, first.get("sellerId").asText());
        assertEquals(List.of("contact", "withdraw"), actions(first));
        assertEquals(List.of("contact", "accept", "reject"), actions(
                read("/trade/" + id, buyerToken).get("data")));
        assertEquals(time(first, "createTime").plusHours(48), time(first, "expireTime"));
        assertEquals(9.90, first.get("tradePrice").asDouble());
        assertEquals(first, apply(sellerToken));
        assertEquals(1, eventCount(id));
        assertEvent(id, sellerId, buyerId, "出售申请");
        assertEquals(403, code(id, "withdraw", buyerToken));
        assertEquals(403, code(id, "accept", sellerToken));
        assertEquals(403, code(id, "reject", sellerToken));
        assertEquals(403, code(id, "accept", otherToken));
        assertEquals(403, code(id, "withdraw", otherToken));
        JsonNode accepted = change(id, "accept", buyerToken).get("data");
        assertEquals("buyer", accepted.get("role").asText());
        assertEquals(List.of("contact", "complete", "cancel"), actions(accepted));
        assertEquals(List.of("contact", "cancel"), actions(apply(sellerToken)));
        assertEvent(id, buyerId, sellerId, "同意");
        assertEquals(4, goodsStatus());
        assertEquals(403, code(id, "complete", sellerToken));
        assertEquals(403, code(id, "cancel", otherToken));
        assertEquals(404, evaluate());
        assertBought(0);
        assertEquals(200, code(id, "complete", buyerToken));
        assertEquals(1, goodsStatus());
        assertEvent(id, buyerId, sellerId, "确认收货");
        mockMvc.perform(post("/evaluate/trade").header("Authorization", sellerToken)
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsBytes(Map.of(
                                "goodsId", goodsId, "sellerId", buyerId, "goodsDescScore", 5,
                                "communicateScore", 5, "totalScore", 5, "isAnonymous", false))))
                .andExpect(jsonPath("$.code").value(404));
        assertBought(1);
        assertEquals(200, evaluate());
        TEvaluate review = evaluations.selectOne(new LambdaQueryWrapper<TEvaluate>().eq(TEvaluate::getTradeId, id));
        assertEquals(buyerId, review.getBuyerId());
        assertEquals(sellerId, review.getSellerId());
        mockMvc.perform(get("/user/goods/bought").header("Authorization", buyerToken))
                .andExpect(jsonPath("$.data.list[0].sellerId").value(sellerId))
                .andExpect(jsonPath("$.data.list[0].isEvaluated").value(true))
                .andExpect(jsonPath("$.data.list[0].type").value("buy"));
        mockMvc.perform(get("/user/goods/sell").param("goodsStatus", "sold").header("Authorization", sellerToken))
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.list[0].publisherId").value(buyerId))
                .andExpect(jsonPath("$.data.list[0].type").value("buy"));
        mockMvc.perform(get("/user/goods/sell").param("goodsStatus", "sold").header("Authorization", buyerToken))
                .andExpect(jsonPath("$.data.total").value(0));
        mockMvc.perform(get("/user/{id}/home", sellerId))
                .andExpect(jsonPath("$.data.goods.sellSold[0].id").value(goodsId.intValue()))
                .andExpect(jsonPath("$.data.goods.sellSold[0].type").value("buy"));
        mockMvc.perform(get("/user/goods/buy").param("status", "sold").header("Authorization", buyerToken))
                .andExpect(jsonPath("$.data.total").value(1));
        mockMvc.perform(post("/trade").header("Authorization", otherToken)
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsBytes(Map.of("goodsId", goodsId))))
                .andExpect(jsonPath("$.code").value(409));
    }

    private void assertEvent(long id, String sender, String receiver, String text) {
        ChatMessage event = messages.selectOne(new LambdaQueryWrapper<ChatMessage>()
                .eq(ChatMessage::getTradeId, id).orderByDesc(ChatMessage::getMsgId).last("LIMIT 1"));
        assertEquals(sender, event.getSendId());
        assertEquals(receiver, event.getReceiveId());
        assertTrue(event.getMsgContent().contains(text));
    }

    @Test
    void buyPostWithdrawRejectCancelAndExpire() throws Exception {
        useBuyPost();
        long first = apply(sellerToken).get("tradeId").asLong();
        assertCancelled(change(first, "withdraw", sellerToken), "seller_withdraw");
        assertEvent(first, sellerId, buyerId, "撤回");
        long second = apply(sellerToken).get("tradeId").asLong();
        assertCancelled(change(second, "reject", buyerToken), "buyer_reject");
        assertEvent(second, buyerId, sellerId, "拒绝");
        for (boolean buyer : List.of(false, true)) {
            long id = apply(sellerToken).get("tradeId").asLong();
            assertEquals(200, code(id, "accept", buyerToken));
            assertCancelled(change(id, "cancel", buyer ? buyerToken : sellerToken),
                    buyer ? "buyer_cancel" : "seller_cancel");
            assertEquals(0, goodsStatus());
        }
        long id = apply(sellerToken).get("tradeId").asLong();
        expire(id);
        expiryJob.expireBatch();
        assertEquals("request_expired", tTradeService.getById(id).getCancelType());
        assertEvent(id, buyerId, sellerId, "超时");
        assertEquals(0, goodsStatus());
    }

    @Test
    void multipleSellersCanApplyButOnlyOneCanBeAccepted() throws Exception {
        useBuyPost();
        List<Long> ids = race(() -> apply(sellerToken).get("tradeId").asLong(),
                () -> apply(otherToken).get("tradeId").asLong());
        assertNotEquals(ids.get(0), ids.get(1));
        assertEquals(ids.get(0).longValue(), apply(sellerToken).get("tradeId").asLong());
        assertRace(race(() -> code(ids.get(0), "accept", buyerToken),
                () -> code(ids.get(1), "accept", buyerToken)));
        TTrade a = tTradeService.getById(ids.get(0));
        TTrade b = tTradeService.getById(ids.get(1));
        TTrade winner = a.getTradeStatus() == TradeStatus.TRADING ? a : b;
        TTrade loser = winner == a ? b : a;
        assertEquals(TradeStatus.TRADING, winner.getTradeStatus());
        assertEquals("goods_reserved", loser.getCancelType());
        assertEvent(loser.getTradeId(), buyerId, loser.getSellerId(), "其他卖家");
        assertEquals(4, goodsStatus());
        assertEquals(200, code(winner.getTradeId(), "cancel", buyerToken));
        assertEquals(0, goodsStatus());
        assertEquals(TradeStatus.CANCELLED, tTradeService.getById(loser.getTradeId()).getTradeStatus());
    }

    @Test
    void databaseEnforcesOneActiveApplicationPerSellerAndOneReservationPerPost() throws Exception {
        useBuyPost();
        long id = apply(sellerToken).get("tradeId").asLong();
        TTrade duplicate = tTradeService.getById(id);
        duplicate.setTradeId(null);
        assertThrows(DuplicateKeyException.class, () -> tTradeService.save(duplicate));
        assertEquals(200, code(id, "accept", buyerToken));
        TTrade competing = tTradeService.getById(id);
        competing.setTradeId(null);
        competing.setSellerId(otherId);
        assertThrows(DuplicateKeyException.class, () -> tTradeService.save(competing));
    }

    @Test
    void validateIdentityAndIds() throws Exception {
        mockMvc.perform(post("/trade")).andExpect(status().isUnauthorized());
        for (String body : List.of("{}", "{\"goodsId\":0}")) {
            mockMvc.perform(post("/trade").header("Authorization", buyerToken)
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(jsonPath("$.code").value(400));
        }
        mockMvc.perform(post("/trade").header("Authorization", buyerToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"goodsId\":9223372036854775807}"))
                .andExpect(jsonPath("$.code").value(404));
        assertEquals(400, code(0L, "cancel", buyerToken));
        assertEquals(404, code(Long.MAX_VALUE, "accept", sellerToken));
    }

    @Test
    void legacyWritesCannotBypassReceiptConfirmation() throws Exception {
        long id = apply(buyerToken).get("tradeId").asLong();
        for (var request : List.of(post("/messages/{id}/trade", goodsId).header("Authorization", buyerToken),
                delete("/trade/request/{id}", goodsId).header("Authorization", buyerToken),
                post("/trade/reject/{id}/{buyer}", goodsId, buyerId).header("Authorization", sellerToken),
                post("/trade/confirm/{id}/{buyer}", goodsId, buyerId).header("Authorization", sellerToken))) {
            var result = mockMvc.perform(request).andReturn();
            assertFalse(result.getHandler() instanceof org.springframework.web.method.HandlerMethod);
            assertEquals(TradeStatus.PENDING, tTradeService.getById(id).getTradeStatus());
            assertEquals(0, goodsStatus());
        }
        assertEquals(1, eventCount(id));
        mockMvc.perform(get("/goods/{id}/trade", goodsId).header("Authorization", buyerToken))
                .andExpect(jsonPath("$.code").value(200));
    }

    @Test
    void auditRejectionCancelsTradeWithoutRelisting() throws Exception {
        long id = apply(buyerToken).get("tradeId").asLong();
        assertEquals(200, code(id, "accept", sellerToken));
        assertEquals(200, tGoodsService.rejectAuditGoods(List.of(goodsId), "测试驳回").getCode());
        assertEquals("goods_unavailable", tTradeService.getById(id).getCancelType());
        assertEquals(409, code(id, "complete", buyerToken));
        assertEquals(409, code(id, "cancel", sellerToken));
        assertEquals(2, goodsStatus());
        assertBought(0);
    }

    @Test
    void reapplyAfterExpirationWithoutWaitingForScheduler() throws Exception {
        long old = apply(buyerToken).get("tradeId").asLong();
        expire(old);
        long fresh = apply(buyerToken).get("tradeId").asLong();
        assertNotEquals(old, fresh);
        assertEquals("request_expired", tTradeService.getById(old).getCancelType());
        assertEquals(TradeStatus.PENDING, tTradeService.getById(fresh).getTradeStatus());
        assertEquals(409, code(old, "accept", sellerToken));
    }

    @RepeatedTest(3)
    void oppositeDirectionsCreateOneSessionAndRestoreItsId() throws Exception {
        var opened = race(() -> chatSessionService.openSession(buyerId, sellerId),
                () -> chatSessionService.openSession(sellerId, buyerId));
        Long chatId = opened.get(0).chatId();
        assertEquals(chatId, opened.get(1).chatId());
        assertNotEquals(opened.get(0).created(), opened.get(1).created());
        assertTrue(chatSessionService.lambdaUpdate().eq(ChatSession::getChatId, chatId)
                .set(ChatSession::getStatus, 3).update());
        assertEquals(chatId, chatSessionService.openSession(sellerId, buyerId).chatId());
        assertEquals(1, chatSessionService.getById(chatId).getStatus());
        ChatSession duplicate = new ChatSession();
        duplicate.setUser1Id(sellerId);
        duplicate.setUser2Id(buyerId);
        duplicate.setStatus(1);
        duplicate.setLastTime(new java.util.Date());
        assertThrows(DuplicateKeyException.class, () -> chatSessionService.save(duplicate));
    }

    @RepeatedTest(3)
    void concurrentContactAndTradeShareChat() throws Exception {
        List<Long> ids = race(() -> apply(buyerToken).get("chatId").asLong(), () -> {
            byte[] bytes = mockMvc.perform(post("/messages/goods/{id}/contact", goodsId)
                            .header("Authorization", buyerToken))
                    .andExpect(jsonPath("$.code").value(200)).andReturn().getResponse().getContentAsByteArray();
            return objectMapper.readTree(bytes).at("/data/chatId").asLong();
        });
        assertEquals(ids.get(0), ids.get(1));
        assertEquals(ids.get(0), chatSessionService.findSessionByUsers(buyerId, sellerId).getChatId());
    }

    @RepeatedTest(8)
    void concurrentTradesOnDifferentGoodsShareChat() throws Exception {
        Long second = createGoods(sellerId, tGoodsService.getById(goodsId).getCategoryId());
        try {
            var data = race(() -> apply(buyerToken), () -> apply(buyerToken, second));
            assertNotEquals(data.get(0).get("tradeId"), data.get(1).get("tradeId"));
            assertEquals(data.get(0).get("chatId"), data.get(1).get("chatId"));
            assertNotNull(chatSessionService.findSessionByUsers(buyerId, sellerId));
        } finally {
            tTradeService.remove(new LambdaQueryWrapper<TTrade>().eq(TTrade::getGoodsId, second));
            tGoodsService.removeById(second);
        }
    }

    @Test
    void repeatedAndConcurrentReviewsKeepOnlyTheFirstActiveEvaluation() throws Exception {
        long id = apply(buyerToken).get("tradeId").asLong();
        assertEquals(200, code(id, "accept", sellerToken));
        assertEquals(200, code(id, "complete", buyerToken));
        assertEquals(List.of(200, 200), race(this::evaluate, this::evaluate));
        var active = new LambdaQueryWrapper<TEvaluate>().eq(TEvaluate::getTradeId, id)
                .eq(TEvaluate::getIsDelete, 0);
        TEvaluate original = evaluations.selectOne(active);
        assertEquals(5, original.getTotalScore());
        var body = Map.of("goodsId", goodsId, "sellerId", sellerId, "goodsDescScore", 2,
                "communicateScore", 2, "totalScore", 2, "isAnonymous", false);
        mockMvc.perform(post("/evaluate/trade").header("Authorization", buyerToken)
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsBytes(body)))
                .andExpect(jsonPath("$.code").value(200));
        assertEquals(original.getEvalId(), evaluations.selectOne(active).getEvalId());
        assertEquals(5, evaluations.selectOne(active).getTotalScore());
        TEvaluate duplicate = evaluations.selectOne(active);
        duplicate.setEvalId(null);
        assertThrows(DuplicateKeyException.class, () -> evaluations.insert(duplicate));
        original.setIsDelete(1);
        assertEquals(1, evaluations.updateById(original));
        assertEquals(200, evaluate());
        assertNotEquals(original.getEvalId(), evaluations.selectOne(active).getEvalId());
    }

    private JsonNode apply(String token) throws Exception {
        return apply(token, goodsId);
    }

    private JsonNode apply(String token, Long postId) throws Exception {
        byte[] bytes = mockMvc.perform(post("/trade").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsBytes(Map.of("goodsId", postId))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200))
                .andReturn().getResponse().getContentAsByteArray();
        return objectMapper.readTree(bytes).get("data");
    }

    private JsonNode change(long id, String action, String token) throws Exception {
        return objectMapper.readTree(mockMvc.perform(post("/trade/{id}/{action}", id, action)
                        .header("Authorization", token)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray());
    }

    private int code(long id, String action, String token) throws Exception {
        return change(id, action, token).get("code").asInt();
    }

    private List<?> actions(JsonNode data) {
        return objectMapper.convertValue(data.get("availableActions"), List.class);
    }

    private LocalDateTime time(JsonNode data, String field) {
        return LocalDateTime.parse(data.get(field).asText(), TIME_FORMATTER);
    }

    private int goodsStatus() {
        return tGoodsService.getById(goodsId).getGoodsStatus();
    }

    private long eventCount(long id) {
        return messages.selectCount(new LambdaQueryWrapper<ChatMessage>()
                .eq(ChatMessage::getTradeId, id).eq(ChatMessage::getContentType, "TRADE_EVENT"));
    }

    private void expire(long id) {
        assertTrue(tTradeService.lambdaUpdate().eq(TTrade::getTradeId, id)
                .set(TTrade::getExpireTime, LocalDateTime.now().minusSeconds(1)).update());
    }

    private void assertCancelled(JsonNode response, String type) {
        assertEquals(200, response.get("code").asInt());
        JsonNode data = response.get("data");
        assertEquals("cancelled", data.get("tradeStatus").asText());
        assertEquals(type, data.get("cancelType").asText());
        assertTrue(data.has("cancelTime") && data.has("cancelReason"));
        assertEquals(List.of("detail"), actions(data));
    }

    private void assertBought(int count) throws Exception {
        mockMvc.perform(get("/user/goods/bought").header("Authorization", buyerToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.total").value(count));
    }

    private int evaluate() throws Exception {
        var body = Map.of("goodsId", goodsId, "sellerId", sellerId, "goodsDescScore", 5,
                "communicateScore", 5, "totalScore", 5, "isAnonymous", false);
        return objectMapper.readTree(mockMvc.perform(post("/evaluate/trade").header("Authorization", buyerToken)
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsBytes(body)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray()).get("code").asInt();
    }

    private <T> List<T> race(Callable<T> first, Callable<T> second) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CyclicBarrier start = new CyclicBarrier(2);
        try {
            Future<T> a = pool.submit(() -> { start.await(10, TimeUnit.SECONDS); return first.call(); });
            Future<T> b = pool.submit(() -> { start.await(10, TimeUnit.SECONDS); return second.call(); });
            return List.of(a.get(20, TimeUnit.SECONDS), b.get(20, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
    }

    private void assertRace(List<Integer> codes) {
        assertEquals(List.of(200, 409), codes.stream().sorted().toList());
    }

    private Integer ensureCategory(String categoryName) {
        TGoodsCategory category = tGoodsCategoryService.getOne(new LambdaQueryWrapper<TGoodsCategory>()
                .eq(TGoodsCategory::getCategoryName, categoryName)
                .last("LIMIT 1"));
        if (category != null) {
            return category.getCategoryId();
        }

        TGoodsCategory newCategory = new TGoodsCategory();
        newCategory.setCategoryName(categoryName);
        newCategory.setSort(1);
        newCategory.setIsShow(0);
        tGoodsCategoryService.save(newCategory);
        return newCategory.getCategoryId();
    }

    private void ensureUser(String userId, String userName) {
        if (tUserService.getById(userId) != null) {
            return;
        }
        TUser user = new TUser();
        user.setUserId(userId);
        user.setUserName(userName);
        user.setCreditScore(100);
        user.setCreditStar(new BigDecimal("5.0"));
        user.setIsDelete(0);
        tUserService.save(user);
    }

    private Long createGoods(String ownerId, Integer categoryId) {
        TGoods goods = new TGoods();
        goods.setUserId(ownerId);
        goods.setCategoryId(categoryId);
        goods.setGoodsType(1);
        goods.setGoodsName("交易测试商品");
        goods.setGoodsDesc("交易测试描述");
        goods.setGoodsNote("交易测试备注");
        goods.setPrice(new BigDecimal("9.90"));
        goods.setUseScene("测试场景");
        goods.setExchangePlace("测试地点");
        goods.setGoodsStatus(0);
        goods.setIsDelete(0);
        tGoodsService.save(goods);
        return goods.getGoodsId();
    }

}
