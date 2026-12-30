package com.bit.scmu_taotao.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.bit.scmu_taotao.entity.TBlacklist;
import com.bit.scmu_taotao.entity.TGoods;
import com.bit.scmu_taotao.entity.TGoodsCategory;
import com.bit.scmu_taotao.entity.TGoodsImage;
import com.bit.scmu_taotao.service.TGoodsImageService;
import com.bit.scmu_taotao.entity.TUser;
import com.bit.scmu_taotao.service.TBlacklistService;
import com.bit.scmu_taotao.service.impl.TGoodsCategoryServiceImpl;
import com.bit.scmu_taotao.service.TGoodsService;
import com.bit.scmu_taotao.service.TUserService;
import com.bit.scmu_taotao.util.TokenUtil;
import com.bit.scmu_taotao.util.common.Result;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class HomeModuleIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private TGoodsService tGoodsService;

    @Autowired
    private TGoodsImageService images;

    @Autowired
    private TGoodsCategoryServiceImpl tGoodsCategoryService;

    @Autowired
    private TUserService tUserService;

    @Autowired
    private TBlacklistService tBlacklistService;

    @Autowired
    private TokenUtil tokenUtil;

    private String uniqueToken;
    private String testUserId;
    private String authToken;
    private Long categoryGoodsId;
    private Long preOrderGoodsId;
    private String blockedUserId;
    private Long blockedGoodsId;
    private Long blockedPreOrderGoodsId;

    @BeforeEach
    void setUp() {
        uniqueToken = UUID.randomUUID().toString().replace("-", "").substring(0, 6);
        testUserId = "u" + uniqueToken;

        ensureUser(testUserId, "首页测试用户");
        authToken = tokenUtil.generateToken(testUserId);

        Integer dormitoryCategoryId = ensureCategory("宿舍用品");
        createGoods(testUserId, dormitoryCategoryId, "首页搜索商品_" + uniqueToken,
                "描述_" + uniqueToken, "备注_" + uniqueToken, 1);
        categoryGoodsId = createGoods(testUserId, dormitoryCategoryId, "首页分类商品_" + uniqueToken,
                "分类描述", "分类备注", 1);
        preOrderGoodsId = createGoods(testUserId, dormitoryCategoryId, "首页预售商品_" + uniqueToken,
                "预售描述", "预售备注", 2);

        blockedUserId = "b" + uniqueToken;
        ensureUser(blockedUserId, "被拉黑卖家");
        blockedGoodsId = createGoods(blockedUserId, dormitoryCategoryId, "黑名单商品_" + uniqueToken,
                "黑名单描述", "黑名单备注", 1);
        blockedPreOrderGoodsId = createGoods(blockedUserId, dormitoryCategoryId, "黑名单预售商品_" + uniqueToken,
                "黑名单预售描述", "黑名单预售备注", 2);
        TGoods blockedGoods = tGoodsService.getById(blockedGoodsId);
        blockedGoods.setViewCount(99999);
        tGoodsService.updateById(blockedGoods);

        TBlacklist blacklist = new TBlacklist();
        blacklist.setUserId(testUserId);
        blacklist.setBlackUserId(blockedUserId);
        blacklist.setIsDelete(0);
        tBlacklistService.save(blacklist);
    }

    @AfterEach
    void tearDown() {
        tGoodsService.remove(new LambdaQueryWrapper<TGoods>()
                .eq(TGoods::getUserId, testUserId));
        if (blockedUserId != null) {
            tGoodsService.remove(new LambdaQueryWrapper<TGoods>()
                    .eq(TGoods::getUserId, blockedUserId));
        }
        tBlacklistService.remove(new LambdaQueryWrapper<TBlacklist>()
                .eq(TBlacklist::getUserId, testUserId));
        tUserService.remove(new LambdaQueryWrapper<TUser>()
                .eq(TUser::getUserId, testUserId));
        if (blockedUserId != null) {
            tUserService.remove(new LambdaQueryWrapper<TUser>()
                    .eq(TUser::getUserId, blockedUserId));
        }
    }

    @Test
    @DisplayName("首页搜索: 关键字命中商品并返回标准分页结构")
    void testSearchSuccess() throws Exception {
        Result result = callApi("/goods/search", Map.of(
                "keyword", uniqueToken,
                "page", "1",
                "size", "10"
        ));

        Map<String, Object> data = assertOkAndGetData(result);
        assertTrue(data.containsKey("total"));
        assertTrue(data.containsKey("pages"));
        assertTrue(data.containsKey("list"));

        List<Map<String, Object>> list = getList(data);
        assertFalse(list.isEmpty());
        assertTrue(list.stream().anyMatch(item -> asLong(item.get("id")) > 0));
        assertTrue(list.stream().noneMatch(item -> asLong(item.get("id")) == blockedGoodsId));
    }

    @Test
    @DisplayName("首页搜索: keyword为空白时返回400业务码")
    void testSearchKeywordBlank() throws Exception {
        Result result = callApi("/goods/search", Map.of(
                "keyword", "   "
        ));

        assertEquals(400, result.getCode());
        assertNotNull(result.getMsg());
        assertTrue(result.getMsg().contains("keyword不能为空"));
    }

    @Test
    @DisplayName("首页推荐: tab=recommend 返回成功与标准结构")
    void testHomeRecommendTab() throws Exception {
        Result result = callApi("/goods", Map.of(
                "tab", "recommend",
                "page", "1",
                "size", "50"
        ));

        Map<String, Object> data = assertOkAndGetData(result);
        assertTrue(data.containsKey("total"));
        assertTrue(data.containsKey("pages"));
        assertTrue(data.containsKey("list"));

        List<Map<String, Object>> list = getList(data);
        assertTrue(list.stream().noneMatch(item -> asLong(item.get("id")) == blockedGoodsId));
    }

    @Test
    @DisplayName("首页分类展示: tab=dormitory 仅返回宿舍用品分类且包含测试商品")
    void testHomeDormitoryTab() throws Exception {
        Result result = callApi("/goods", Map.of(
                "tab", "dormitory",
                "page", "1",
                "size", "50"
        ));

        Map<String, Object> data = assertOkAndGetData(result);
        List<Map<String, Object>> list = getList(data);
        assertFalse(list.isEmpty());
        assertTrue(list.stream().anyMatch(item -> asLong(item.get("id")) == categoryGoodsId));
        assertTrue(list.stream().noneMatch(item -> asLong(item.get("id")) == blockedGoodsId));
    }

    @Test
    @DisplayName("首页预售展示: tab=pre-order 包含普通预售且过滤黑名单预售")
    void testHomePreOrderTab() throws Exception {
        Result result = callApi("/goods", Map.of(
                "tab", "pre-order",
                "page", "1",
                "size", "50"
        ));

        Map<String, Object> data = assertOkAndGetData(result);
        List<Map<String, Object>> list = getList(data);
        assertFalse(list.isEmpty());
        assertTrue(list.stream().anyMatch(item -> asLong(item.get("id")) == preOrderGoodsId));
        assertTrue(list.stream().noneMatch(item -> asLong(item.get("id")) == blockedPreOrderGoodsId));
    }

    @Test
    @DisplayName("首页兼容参数: tab为空时按category=dormitory返回分类数据")
    void testHomeCategoryFallbackParam() throws Exception {
        Result result = callApi("/goods", Map.of(
                "category", "dormitory",
                "page", "1",
                "size", "50"
        ));

        Map<String, Object> data = assertOkAndGetData(result);
        List<Map<String, Object>> list = getList(data);
        assertFalse(list.isEmpty());
        assertTrue(list.stream().anyMatch(item -> asLong(item.get("id")) == categoryGoodsId));
        assertTrue(list.stream().noneMatch(item -> asLong(item.get("id")) == blockedGoodsId));
    }

    @Test
    @DisplayName("首页分类展示: 非法tab返回400业务码")
    void testHomeInvalidTab() throws Exception {
        Result result = callApi("/goods", Map.of(
                "tab", "unknown"
        ));

        assertEquals(400, result.getCode());
        assertTrue(result.getMsg().contains("tab参数非法"));
    }

    @Test
    @Transactional
    @DisplayName("匿名和登录获取相同的完整分类，按权重和 ID 排序，首页标记不影响发布")
    void categoriesAndPublish() throws Exception {
        Integer first = ensureCategory("常用" + uniqueToken);
        Integer second = ensureCategory("更多" + uniqueToken);
        Integer priority = ensureCategory("优先" + uniqueToken);
        tGoodsCategoryService.lambdaUpdate().eq(TGoodsCategory::getCategoryId, second)
                .set(TGoodsCategory::getIsShow, 1).update();
        tGoodsCategoryService.lambdaUpdate().eq(TGoodsCategory::getCategoryId, priority)
                .set(TGoodsCategory::getSort, 0).update();

        String prefix = "/api/v1/campus-taotao";
        byte[] body = mockMvc.perform(get(prefix + "/goods/categories").servletPath(prefix))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200))
                .andReturn().getResponse().getContentAsByteArray();
        JsonNode categories = objectMapper.readTree(body).get("data");
        assertEquals(categories, objectMapper.valueToTree(callApi("/goods/categories", Map.of()).getData()));
        List<JsonNode> own = categories.findValues("categoryId");
        List<Integer> ids = own.stream().map(JsonNode::asInt).toList();
        assertTrue(ids.containsAll(List.of(first, second, priority)));
        assertTrue(ids.indexOf(priority) < ids.indexOf(first));
        assertTrue(ids.indexOf(first) < ids.indexOf(second));
        assertTrue(categories.get(ids.indexOf(first)).get("showOnHome").booleanValue());
        JsonNode more = categories.get(ids.indexOf(second));
        assertEquals(3, more.size());
        assertEquals(objectMapper.valueToTree(false), more.get("showOnHome"));
        assertEquals("更多" + uniqueToken, more.get("categoryName").asText());

        Map<String, Object> request = Map.of("name", "分类发布" + uniqueToken, "price", 10,
                "type", "sell", "category", more.get("categoryName").asText(), "exchangeAddr", "教学楼");
        byte[] published = mockMvc.perform(post("/goods").header("Authorization", authToken)
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsBytes(request)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200))
                .andReturn().getResponse().getContentAsByteArray();
        long id = objectMapper.readTree(published).at("/data/goodsId").asLong();
        assertEquals(second, tGoodsService.getById(id).getCategoryId());
        mockMvc.perform(get("/goods/draft")).andExpect(status().isUnauthorized());
    }

    @Test
    @Transactional
    @DisplayName("分类优先于旧标签，默认出售，悬赏列表和搜索均排除下架、软删除和黑名单商品")
    void filterGoodsByChannelAndCategory() throws Exception {
        Integer category = ensureCategory("筛选" + uniqueToken);
        String id = category.toString();
        Long sell = createGoods(testUserId, category, "出售" + uniqueToken, "", "", 1);
        Long buy = createGoods(testUserId, category, "求购", "", uniqueToken, 2);
        Long blocked = createGoods(blockedUserId, category, "屏蔽" + uniqueToken, "", "", 2);
        Long offline = createGoods(testUserId, category, "下架" + uniqueToken, "", "", 2);
        Long deleted = createGoods(testUserId, category, "删除" + uniqueToken, "", "", 2);
        tGoodsService.lambdaUpdate().eq(TGoods::getGoodsId, offline).set(TGoods::getGoodsStatus, 2).update();
        tGoodsService.lambdaUpdate().eq(TGoods::getGoodsId, deleted).set(TGoods::getIsDelete, 1).update();

        assertSingleGoods("/goods", Map.of("categoryId", id, "tab", "pre-order", "size", "80"), sell);
        assertSingleGoods("/goods", Map.of("categoryId", id, "type", "buy", "category", "unknown"), buy);
        assertSingleGoods("/goods/search", Map.of("categoryId", id, "keyword", uniqueToken), sell);
        assertSingleGoods("/goods/search", Map.of("type", "buy", "categoryId", id,
                "keyword", " " + uniqueToken + " "), buy);
        mockMvc.perform(get("/goods/search").param("type", "buy").param("categoryId", id)
                        .param("keyword", uniqueToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(2))
                .andExpect(jsonPath("$.data.list[*].id", org.hamcrest.Matchers.containsInAnyOrder(
                        buy.intValue(), blocked.intValue())));
        Map<String, Object> empty = assertOkAndGetData(callApi("/goods/search",
                Map.of("keyword", "无结果" + uniqueToken, "categoryId", id)));
        assertEquals(0, asLong(empty.get("total")));
        assertEquals(0, asLong(empty.get("pages")));
        assertTrue(getList(empty).isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"type=rent", "categoryId=0", "categoryId=-1", "categoryId=abc",
            "categoryId=2147483648"})
    @DisplayName("列表和搜索均拒绝非法频道或分类")
    void rejectInvalidFilters(String query) throws Exception {
        for (String path : List.of("/goods?", "/goods/search?keyword=book&")) {
            mockMvc.perform(get(path + query)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(400));
        }
    }

    @Test
    @DisplayName("不存在的分类和越界搜索分页返回业务 400")
    void rejectMissingCategoryAndInvalidPagination() throws Exception {
        String missing = String.valueOf(Integer.MAX_VALUE);
        assertEquals(400, callApi("/goods", Map.of("categoryId", missing)).getCode());
        assertEquals(400, callApi("/goods/search", Map.of("categoryId", missing, "keyword", uniqueToken)).getCode());
        assertEquals(400, callApi("/goods/search", Map.of("page", "0", "keyword", uniqueToken)).getCode());
        assertEquals(400, callApi("/goods/search", Map.of("size", "51", "keyword", uniqueToken)).getCode());
    }

    @Test
    @DisplayName("旧参数优先级为 tab、category、默认推荐，新参数覆盖两种旧参数")
    void homeParameterPriority() throws Exception {
        Map<String, Object> recommended = assertOkAndGetData(callApi("/goods", Map.of()));
        assertTrue(recommended.containsKey("list"));
        Map<String, Object> legacy = assertOkAndGetData(callApi("/goods",
                Map.of("tab", " pre-order ", "category", "dormitory", "size", "50")));
        assertTrue(getList(legacy).stream().anyMatch(row -> asLong(row.get("id")) == preOrderGoodsId));
        assertTrue(getList(legacy).stream().noneMatch(row -> asLong(row.get("id")) == categoryGoodsId));
        Map<String, Object> filtered = assertOkAndGetData(callApi("/goods",
                Map.of("tab", "bad", "category", "bad", "type", "sell", "size", "50")));
        assertTrue(getList(filtered).stream().anyMatch(row -> asLong(row.get("id")) == categoryGoodsId));
        assertTrue(getList(filtered).stream().noneMatch(row -> asLong(row.get("id")) == preOrderGoodsId));
        assertTrue(getList(filtered).stream().noneMatch(row -> asLong(row.get("id")) == blockedGoodsId));
    }

    @Test
    @Transactional
    @DisplayName("首页分页越界回退或封顶，搜索分页严格校验")
    void homePaginationFallbackAndCap() throws Exception {
        Integer category = ensureCategory("分页" + uniqueToken);
        for (int n = 0; n < 51; n++) {
            createGoods(testUserId, category, "分页" + uniqueToken + n, "", "", 1);
        }
        String id = category.toString();
        Map<String, Object> first = assertOkAndGetData(callApi("/goods",
                Map.of("categoryId", id, "page", "-1", "size", "0")));
        assertEquals(10, getList(first).size());
        assertEquals(6, asLong(first.get("pages")));
        Map<String, Object> capped = assertOkAndGetData(callApi("/goods",
                Map.of("categoryId", id, "size", "51")));
        assertEquals(50, getList(capped).size());
        assertEquals(2, asLong(capped.get("pages")));
        Map<String, Object> last = assertOkAndGetData(callApi("/goods/search", Map.of(
                "keyword", uniqueToken, "categoryId", id, "page", "2", "size", "50")));
        assertEquals(1, getList(last).size());
        assertEquals(51, asLong(last.get("total")));
        assertEquals(400, callApi("/goods/search", Map.of("keyword", uniqueToken, "size", "0")).getCode());
        assertEquals(400, callApi("/goods/search", Map.of()).getCode());
        assertEquals(400, callApi("/goods", Map.of("page", "abc")).getCode());
    }

    @Test
    @Transactional
    void batchImagesSelectLowestSortAndUseEmptyStringWhenMissing() throws Exception {
        Integer category = ensureCategory("主图" + uniqueToken);
        Long withImage = createGoods(testUserId, category, "有图" + uniqueToken, "", "", 1);
        Long noImage = createGoods(testUserId, category, "无图" + uniqueToken, "", "", 1);
        for (int sort : List.of(3, 1, 2)) {
            TGoodsImage image = new TGoodsImage();
            image.setGoodsId(withImage);
            image.setSort(sort);
            image.setImageUrl("https://example.com/" + sort);
            assertTrue(images.save(image));
        }
        for (String path : List.of("/goods", "/goods/search")) {
            var data = assertOkAndGetData(callApi(path, Map.of("categoryId", category.toString(),
                    "keyword", uniqueToken)));
            var rows = getList(data);
            assertEquals(2, rows.size());
            for (var row : rows) {
                long id = asLong(row.get("id"));
                assertTrue(id == withImage || id == noImage);
                assertEquals(id == withImage ? "https://example.com/1" : "", row.get("imgUrl"));
                assertEquals("首页测试用户", row.get("publisherName"));
            }
        }
    }

    private void assertSingleGoods(String path, Map<String, String> params, Long expectedId) throws Exception {
        Map<String, Object> data = assertOkAndGetData(callApi(path, params));
        assertEquals(1, asLong(data.get("total")));
        assertEquals(1, asLong(data.get("pages")));
        assertEquals(1, getList(data).size());
        assertEquals(expectedId.longValue(), asLong(getList(data).get(0).get("id")));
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

    private Long createGoods(String userId, Integer categoryId, String goodsName,
                             String goodsDesc, String goodsNote, Integer goodsType) {
        TGoods goods = new TGoods();
        goods.setUserId(userId);
        goods.setCategoryId(categoryId);
        goods.setGoodsType(goodsType);
        goods.setGoodsName(goodsName);
        goods.setGoodsDesc(goodsDesc);
        goods.setGoodsNote(goodsNote);
        goods.setPrice(new BigDecimal("9.90"));
        goods.setUseScene("测试场景");
        goods.setExchangePlace("测试地点");
        goods.setGoodsStatus(0);
        goods.setIsDelete(0);
        tGoodsService.save(goods);
        return goods.getGoodsId();
    }

    private Result callApi(String path, Map<String, String> params) throws Exception {
        var requestBuilder = get(path);
        for (Map.Entry<String, String> entry : params.entrySet()) {
            requestBuilder.param(entry.getKey(), entry.getValue());
        }
        requestBuilder.header("Authorization", "Bearer " + authToken);

        MvcResult mvcResult = mockMvc.perform(requestBuilder)
                .andExpect(status().isOk())
                .andReturn();

        String content = mvcResult.getResponse().getContentAsString();
        return objectMapper.readValue(content, Result.class);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> assertOkAndGetData(Result result) {
        assertNotNull(result);
        assertEquals(200, result.getCode());
        assertNotNull(result.getData());
        return objectMapper.convertValue(result.getData(), Map.class);
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> getList(Map<String, Object> data) {
        Object list = data.get("list");
        return list == null ? List.of() : (List<Map<String, Object>>) list;
    }

    private long asLong(Object value) {
        return ((Number) value).longValue();
    }

}
