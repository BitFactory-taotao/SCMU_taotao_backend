package com.bit.scmu_taotao.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.bit.scmu_taotao.client.thread.WebVpnLoginThread;
import com.bit.scmu_taotao.dto.GoodsEditRequest;
import com.bit.scmu_taotao.dto.goods.PublisherDTO;
import com.bit.scmu_taotao.entity.*;
import com.bit.scmu_taotao.mapper.TUserMapper;
import com.bit.scmu_taotao.service.*;
import com.bit.scmu_taotao.service.impl.TEvaluateImageServiceImpl;
import com.bit.scmu_taotao.service.impl.TTradeServiceImpl;
import com.bit.scmu_taotao.service.impl.TFavoriteServiceImpl;
import com.bit.scmu_taotao.util.TokenUtil;
import com.bit.scmu_taotao.util.UserContext;
import com.bit.scmu_taotao.util.common.GoodsListItemAssembler;
import com.bit.scmu_taotao.util.common.Result;
import lombok.extern.slf4j.Slf4j;
import org.apache.http.client.CookieStore;
import org.apache.http.impl.client.BasicCookieStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;

import java.math.BigDecimal;
import java.util.*;
import java.util.stream.Collectors;

import static com.bit.scmu_taotao.util.common.KeyDescription.DEFAULT_AVATAR;
import static com.bit.scmu_taotao.util.common.KeyDescription.GOODS_STATUS_TRADING;

/**
 * @author 35314
 * @description 针对表【t_user(用户基础信息表)】的数据库操作 Service 实现
 * @createDate 2026-03-12 18:35:11
 */
@Slf4j
@Service
public class TUserServiceImpl extends ServiceImpl<TUserMapper, TUser>
        implements TUserService {

    @Autowired
    private TokenUtil tokenUtil;

    @Autowired
    private TFavoriteServiceImpl favoriteService;

    @Autowired
    private TGoodsService goodsService;

    @Autowired
    private SensitiveWordService sensitiveWordService;

    @Autowired
    private TGoodsImageService goodsImageService;
    @Autowired
    private TTradeServiceImpl tradeService;
    @Autowired
    private TradeService tradeWorkflow;
    @Autowired
    private TEvaluateService evaluateService;
    @Autowired
    private TEvaluateImageServiceImpl evaluateImageService;
    @Value("${app.auth.demo-mode:false}")
    private boolean demoMode;

    // WebVPN 地址（默认值，正式环境可通过配置覆盖）
    @Value("${webvpn.url:https://webvpn.scuec.edu.cn/}")
    private String webVpnUrl;

    private static final Map<String, Integer> STATUS_STR_TO_INT = Map.of(
            "online", 0, "sold", 1, "offline", 2, "audit", 3, "trading", GOODS_STATUS_TRADING
    );
    private static final Map<Integer, String> STATUS_INT_TO_STR = Map.of(
            0, "online", 1, "sold", 2, "offline", 3, "audit", GOODS_STATUS_TRADING, "trading"
    );

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Result login(String userId, String password) {
        try {
            log.info("用户登录：userId={}", userId);

            if (demoMode) {
                log.info("演示模式登录：userId={}", userId);

                TUser user = this.getById(userId);
                if (user == null) {
                    user = new TUser();
                    user.setUserId(userId);
                    user.setUserName("演示用户");
                    user.setAvatar(DEFAULT_AVATAR);
                    user.setCreditScore(100);
                    user.setCreditStar(new BigDecimal("5.0"));
                    user.setCreateTime(java.time.LocalDateTime.now());
                    user.setUpdateTime(java.time.LocalDateTime.now());
                    user.setIsDelete(0);
                    this.save(user);
                }

                String token = tokenUtil.generateToken(userId);

                Map<String, Object> userInfo = new HashMap<>();
                userInfo.put("userId", user.getUserId());
                userInfo.put("name", user.getUserName());
                userInfo.put("avatar", user.getAvatar() != null ? user.getAvatar() : DEFAULT_AVATAR);

                Map<String, Object> responseData = new HashMap<>();
                responseData.put("token", token);
                responseData.put("userInfo", userInfo);

                return Result.ok("登录成功", responseData);
            }
            // 1. 通过 WebVPN 进行身份验证
            CookieStore cookieStore = new BasicCookieStore();
            WebVpnLoginThread loginThread = new WebVpnLoginThread(
                    userId, password, cookieStore, webVpnUrl
            );

            // 执行同步登录
            Result vpnLoginResult = loginThread.syncLogin();
            if (vpnLoginResult.getCode() != 200) {
                return Result.fail("登录失败");
            }

            // 2. 登录成功后，获取真实用户名
            String realUserName = (String) vpnLoginResult.getData();
            log.info("webvpn 登录成功，真实用户名：{}", realUserName);
            // 3. 查询或创建用户记录
            TUser user = this.getById(userId);
            if (user == null) {
                // 首次登录，创建新用户
                user = new TUser();
                user.setUserId(userId);
                user.setUserName(realUserName != null ? realUserName : userId);
                user.setAvatar(DEFAULT_AVATAR);
                user.setCreditScore(100); // 初始信誉分 100
                user.setCreditStar(new BigDecimal("5.0")); // 初始信誉星级 5.0
                user.setCreateTime(java.time.LocalDateTime.now()); // 设置创建时间
                user.setUpdateTime(java.time.LocalDateTime.now()); // 设置更新时间
                user.setIsDelete(0); // 未删除
                this.save(user);
                log.info("新用户注册：userId={}, userName={}", userId, user.getUserName());
            } else {
                if (user.getAvatar() == null) {
                    user.setAvatar(DEFAULT_AVATAR);
                }
                // 更新用户名（如果发生变化）
                if (realUserName != null && !realUserName.equals(user.getUserName())) {
                    user.setUserName(realUserName);
                    user.setUpdateTime(java.time.LocalDateTime.now()); // 更新更新时间
                    this.updateById(user);
                }
            }

            // 4. 生成 Token
            String token = tokenUtil.generateToken(userId);

            // 5. 构建符合接口文档的返回数据
            Map<String, Object> userInfo = new HashMap<>();
            userInfo.put("userId", user.getUserId());
            userInfo.put("name", user.getUserName());
            userInfo.put("avatar", user.getAvatar() != null ? user.getAvatar() : DEFAULT_AVATAR);

            Map<String, Object> responseData = new HashMap<>();
            responseData.put("token", token);
            responseData.put("userInfo", userInfo);

            log.info("登录成功：userId={}, token={}", userId, token);
            return Result.ok("登录成功", responseData);

        } catch (Exception e) {
            String errorMsg = e.getMessage();
            // 判断是否是登录异常
            if (errorMsg != null) {
                if (errorMsg.contains("IP_BLOCK") || errorMsg.contains("ip 被冻结")) {
                    log.error("登录失败：IP 被冻结");
                    return Result.fail("IP 被冻结，请稍后重试");
                } else if (errorMsg.contains("LOGIN_FAILURE") || errorMsg.contains("用户名或密码错误")) {
                    log.error("登录失败：用户名或密码错误");
                    return Result.fail("用户名或密码错误");
                }
            }
            log.error("登录异常：{}", e.getMessage(), e);
            return Result.fail("登录失败，请稍后重试");
        }
    }

    @Override
    public Result logout(String token) {
        try {
            // 验证 Token
            String userId = tokenUtil.validateToken(token);
            if (userId == null) {
                return Result.fail("Token 无效或已过期");
            }

            // 使 Token 失效
            tokenUtil.invalidateToken(token);

            log.info("用户登出：userId={}", userId);
            return Result.ok();
        } catch (Exception e) {
            log.error("登出失败：{}", e.getMessage(), e);
            return Result.fail("登出失败，请稍后重试");
        }
    }

    @Override
    public Result getUserInfoByToken(String token) {
        try {
            // 验证 Token
            String userId = tokenUtil.validateToken(token);
            if (userId == null) {
                return Result.fail("Token 无效或已过期");
            }

            // 查询用户信息
            TUser user = this.getById(userId);
            if (user == null) {
                return Result.fail("用户不存在");
            }

            // 返回用户信息（排除敏感字段）
            Map<String, Object> userInfo = new HashMap<>();
            userInfo.put("userId", user.getUserId());
            userInfo.put("userName", user.getUserName());
            userInfo.put("avatar", user.getAvatar());
            userInfo.put("creditScore", user.getCreditScore());
            userInfo.put("creditStar", user.getCreditStar());

            return Result.ok(userInfo);
        } catch (Exception e) {
            log.error("获取用户信息失败：{}", e.getMessage(), e);
            return Result.fail("获取用户信息失败，请稍后重试");
        }
    }

    @Override
    public Result getUserInfo() {
        try {
            String userId = UserContext.getUserId();
            log.info("get user info：{}", userId);
            // 查询用户信息
            TUser user = this.getById(userId);
            if (user == null) {
                return Result.fail("用户不存在");
            }

            // 构建返回数据
            Map<String, Object> data = new HashMap<>();
            data.put("name", user.getUserName());
            data.put("avatar", user.getAvatar() != null ? user.getAvatar() : DEFAULT_AVATAR);
            data.put("studentId", user.getUserId());
            data.put("creditScore", user.getCreditScore() != null ? user.getCreditScore() : 100);
            data.put("creditStar", user.getCreditStar() != null ? user.getCreditStar() : new BigDecimal("5.0"));

            log.info("获取用户信息成功：userId={}, name={}", userId, user.getUserName());
            return Result.ok("请求成功", data);
        } catch (Exception e) {
            log.error("获取用户信息失败：{}", e.getMessage(), e);
            return Result.fail("获取用户信息失败，请稍后重试");
        }
    }

    @Override
    public Result getFavorites(Integer page, Integer size) {
        try {
            // 1. 获取当前用户 ID
            String userId = UserContext.getUserId();
            log.info("获取收藏列表：userId={}, page={}, size={}", userId, page, size);

            // 2. 分页查询收藏记录
            LambdaQueryWrapper<TFavorite> queryWrapper = new LambdaQueryWrapper<>();
            queryWrapper.eq(TFavorite::getUserId, userId)
                    .eq(TFavorite::getIsDelete, 0)
                    .orderByDesc(TFavorite::getCreateTime);

            Page<TFavorite> resultPage = favoriteService.page(new Page<>(page, size), queryWrapper);
            List<TFavorite> favorites = resultPage.getRecords();

            if (favorites.isEmpty()) {
                return Result.ok("查询成功", Map.of("total", 0, "pages", 0, "list", List.of()));
            }

            // 3. 批量提取 ID
            List<Long> goodsIds = favorites.stream().map(TFavorite::getGoodsId).collect(Collectors.toList());

            // 4. 批量查询商品信息 (转换成 Map)
            List<TGoods> goodsList = goodsService.list(new LambdaQueryWrapper<TGoods>()
                    .in(TGoods::getGoodsId, goodsIds)
                    .eq(TGoods::getIsDelete, 0));
            Map<Long, TGoods> goodsMap = goodsList.stream()
                    .collect(Collectors.toMap(TGoods::getGoodsId, g -> g));

            // 5. 批量查询图片 (转换成 Map)
            Map<Long, String> imageMap = mainImages(goodsIds);
            // 6. 批量查询发布者 (转换成 Map)
            List<String> publisherIds = goodsList.stream()
                    .map(TGoods::getUserId).distinct().collect(Collectors.toList());
            Map<String, TUser> userMap = new HashMap<>();
            if (!publisherIds.isEmpty()) {
                userMap = this.listByIds(publisherIds).stream()
                        .collect(Collectors.toMap(TUser::getUserId, u -> u));
            }

            // 7. 组装结果
            List<Map<String, Object>> list = new ArrayList<>();
            for (TFavorite favorite : favorites) {
                TGoods goods = goodsMap.get(favorite.getGoodsId());
                if (goods == null) continue; // 商品可能被删了
                TUser publisher = userMap.get(goods.getUserId());
                Map<String, Object> item = GoodsListItemAssembler.buildGoodsRow(
                        goods.getGoodsId(), goods.getGoodsName(),
                        goods.getGoodsNote() != null ? goods.getGoodsNote() : "",
                        goods.getPrice(),
                        imageMap.getOrDefault(goods.getGoodsId(), ""),
                        goods.getCreateTime(),
                        publisher != null ? publisher.getUserName() : "未知",
                        goods.getUserId());
                list.add(item);
            }

            Map<String, Object> data = new HashMap<>();
            data.put("total", resultPage.getTotal());
            data.put("pages", resultPage.getPages());
            data.put("list", list);

            return Result.ok("请求成功", data);

        } catch (Exception e) {
            log.error("获取收藏列表失败", e);
            return Result.fail("获取收藏列表失败");
        }
    }

    @Override
    public Result getSellGoods(Integer page, Integer size, String goodsStatus) {
        try {
            if (goodsStatus == null) {
                return Result.fail("参数错误：goodsStatus不能为空");
            }
            Integer goodsStatusInt = STATUS_STR_TO_INT.get(goodsStatus);
            if (goodsStatusInt == null) {
                return Result.fail("参数错误");
            }
            // 获取当前登录用户 ID
            String userId = UserContext.getUserId();
            log.info("获取出售的商品列表：userId={}, page={}, size={}, goodsStatus={}", userId, page, size, goodsStatus);

            if (goodsStatusInt == 1 || goodsStatusInt == GOODS_STATUS_TRADING) {
                TradeStatus state = goodsStatusInt == 1 ? TradeStatus.COMPLETED : TradeStatus.TRADING;
                Page<TTrade> sales = tradeService.page(new Page<>(page, size), sellerTrades(userId, state));
                return Result.ok("请求成功", Map.of("total", sales.getTotal(), "pages", sales.getPages(),
                        "list", tradeRows(sales.getRecords(), false)));
            }

            // 当前用户即商品发布者，查询真实姓名
            TUser currentUser = this.getById(userId);
            String currentUserName = currentUser != null && currentUser.getUserName() != null ? currentUser.getUserName() : "未知";

            // 查询用户发布的商品列表
            LambdaQueryWrapper<TGoods> queryWrapper = new LambdaQueryWrapper<>();
            queryWrapper.eq(TGoods::getUserId, userId)
                    .eq(TGoods::getIsDelete, 0)
                    .eq(TGoods::getGoodsStatus, goodsStatusInt)
                    .eq(TGoods::getGoodsType, 1)
                    .orderByDesc(TGoods::getCreateTime);

            Page<TGoods> goodsPage = new Page<>(page, size);
            Page<TGoods> resultPage = goodsService.page(goodsPage, queryWrapper);
            List<TGoods> goodsList = resultPage.getRecords();

            Map<Long, String> imageMap = mainImages(goodsList.stream().map(TGoods::getGoodsId).toList());
            List<Map<String, Object>> list = new ArrayList<>();
            for (TGoods goods : goodsList) {
                String mainImg = imageMap.get(goods.getGoodsId());
                Map<String, Object> item = GoodsListItemAssembler.buildGoodsRow(
                        goods.getGoodsId(), goods.getGoodsName(),
                        goods.getGoodsNote() != null ? goods.getGoodsNote() : "",
                        goods.getPrice(),
                        mainImg != null ? mainImg : "",
                        goods.getCreateTime() != null ? goods.getCreateTime() : "",
                        currentUserName,
                        goods.getUserId());
                item.put("goodsStatus", STATUS_INT_TO_STR.getOrDefault(goods.getGoodsStatus(), "未知"));
                list.add(item);
            }
            // 计算总页数
            long total = resultPage.getTotal();
            long pages = resultPage.getPages();

            // 构建返回数据
            Map<String, Object> data = new HashMap<>();
            data.put("total", total);
            data.put("pages", pages);
            data.put("list", list);

            log.info("获取出售的商品列表成功：userId={}, total={}, pages={}", userId, total, pages);
            return Result.ok("请求成功", data);

        } catch (Exception e) {
            log.error("获取出售的商品列表失败：{}", e.getMessage(), e);
            return Result.fail("获取出售的商品列表失败，请稍后重试");
        }
    }

    /** 求购成交时发布者是买家，已售和交易中的归属按实际卖家查询。 */
    private LambdaQueryWrapper<TTrade> sellerTrades(String userId, TradeStatus state) {
        return new LambdaQueryWrapper<TTrade>().eq(TTrade::getSellerId, userId)
                .eq(TTrade::getIsDelete, 0).eq(TTrade::getTradeStatus, state)
                .orderByDesc(TTrade::getTradeTime).orderByDesc(TTrade::getTradeId);
    }

    /** 已购和已售共用交易快照，仅缺失快照的历史记录回查原帖。 */
    private List<Map<String, Object>> tradeRows(List<TTrade> trades, boolean bought) {
        if (trades.isEmpty()) {
            return List.of();
        }
        List<Long> postIds = trades.stream()
                .filter(t -> !bought || t.getGoodsNameSnapshot() == null || t.getTradePrice() == null)
                .map(TTrade::getGoodsId).distinct().toList();
        Map<Long, TGoods> posts = postIds.isEmpty() ? Map.of() : goodsService.listByIds(postIds)
                .stream().collect(Collectors.toMap(TGoods::getGoodsId, g -> g));
        Map<Long, String> missingImages = mainImages(trades.stream().filter(t -> t.getGoodsImageSnapshot() == null)
                .map(TTrade::getGoodsId).distinct().toList());
        Map<String, String> names = new HashMap<>();
        List<String> users = trades.stream().map(t -> bought ? t.getSellerId() : t.publisherId()).distinct().toList();
        for (TUser user : listByIds(users)) {
            names.put(user.getUserId(), user.getUserName());
        }
        Set<Long> evaluated = bought ? evaluateService.list(new LambdaQueryWrapper<TEvaluate>()
                .select(TEvaluate::getTradeId).eq(TEvaluate::getIsDelete, 0)
                .in(TEvaluate::getTradeId, trades.stream().map(TTrade::getTradeId).toList()))
                .stream().map(TEvaluate::getTradeId).collect(Collectors.toSet()) : Set.of();

        return trades.stream().map(trade -> {
            Long id = trade.getGoodsId();
            TGoods post = posts.get(id);
            boolean usePost = trade.getGoodsNameSnapshot() == null && post != null;
            Map<String, Object> row = new HashMap<>();
            row.put("id", id);
            row.put("type", trade.type());
            row.put("name", usePost ? post.getGoodsName() : trade.getGoodsNameSnapshot());
            row.put("remark", Objects.toString(usePost ? post.getGoodsNote() : trade.getGoodsNoteSnapshot(), ""));
            row.put("price", trade.getTradePrice() == null && post != null ? post.getPrice() : trade.getTradePrice());
            row.put("imgUrl", Objects.toString(trade.getGoodsImageSnapshot(), missingImages.getOrDefault(id, "")));
            if (bought) {
                row.put("tradeTime", trade.getTradeTime() == null ? "" : trade.getTradeTime());
                row.put("sellerId", trade.getSellerId());
                row.put("sellerName", names.getOrDefault(trade.getSellerId(), "未知"));
                row.put("isEvaluated", evaluated.contains(trade.getTradeId()));
            } else {
                row.put("publishTime", post == null ? null : post.getCreateTime());
                row.put("publisherId", trade.publisherId());
                row.put("publisherName", names.getOrDefault(trade.publisherId(), "未知"));
                row.put("goodsStatus", trade.getTradeStatus() == TradeStatus.COMPLETED ? "sold" : "trading");
            }
            return row;
        }).toList();
    }

    private Map<Long, String> mainImages(List<Long> goodsIds) {
        try {
            return goodsImageService.getMainImageUrls(goodsIds);
        } catch (Exception e) {
            log.error("批量获取商品图片失败，商品数: {}", goodsIds.size(), e);
            return Map.of();
        }
    }

    @Override
    public Result getBoughtGoods(Integer page, Integer size) {
        try {
            // 1. 获取当前登录用户 ID
            String userId = UserContext.getUserId();
            log.info("获取买到的商品列表：userId={}, page={}, size={}", userId, page, size);

            // 2. 查询用户作为买家的交易记录
            LambdaQueryWrapper<TTrade> tradeQuery = new LambdaQueryWrapper<>();
            tradeQuery.eq(TTrade::getBuyerId, userId)
                    .eq(TTrade::getIsDelete, 0)
                    .eq(TTrade::getTradeStatus, TradeStatus.COMPLETED)
                    .orderByDesc(TTrade::getTradeTime);

            Page<TTrade> tradePage = new Page<>(page, size);
            Page<TTrade> resultPage = tradeService.page(tradePage, tradeQuery);
            List<Map<String, Object>> list = tradeRows(resultPage.getRecords(), true);

            Map<String, Object> data = new HashMap<>();
            data.put("total", resultPage.getTotal());
            data.put("pages", resultPage.getPages());
            data.put("list", list);

            log.info("获取买到的商品列表成功：userId={}, total={}, pages={}", userId, resultPage.getTotal(), resultPage.getPages());
            return Result.ok("请求成功", data);

        } catch (Exception e) {
            log.error("获取买到的商品列表失败：{}", e.getMessage(), e);
            return Result.fail("获取买到的商品列表失败，请稍后重试");
        }
    }

    @Override
    public Result getBuyGoods(Integer page, Integer size, String status) {
        try {
            if (status == null) {
                return Result.fail("参数错误：status不能为空");
            }
            Integer goodsStatusInt = STATUS_STR_TO_INT.get(status);
            if (goodsStatusInt == null || goodsStatusInt == 3) {
                return Result.fail("参数错误：status只能为online、offline、trading或sold");
            }

            // 获取当前登录用户 ID
            String userId = UserContext.getUserId();
            if (userId == null) {
                return Result.fail("用户未登录或会话已过期");
            }
            // 验证分页参数
            if (page == null || page < 1) {
                page = 1;
            }
            if (size == null || size < 1 || size > 100) {
                size = 10; // 默认每页10条，最大100条
            }
            log.info("获取预购商品列表：userId={}, page={}, size={}, status={}", userId, page, size, status);

            // 当前用户即发布者，查询真实姓名
            TUser currentUser = this.getById(userId);
            String currentUserName = currentUser != null && currentUser.getUserName() != null ? currentUser.getUserName() : "未知";
            // 查询用户发布的预购商品列表
            LambdaQueryWrapper<TGoods> queryWrapper = new LambdaQueryWrapper<>();
            queryWrapper.eq(TGoods::getUserId, userId)
                    .eq(TGoods::getIsDelete, 0)
                    .eq(TGoods::getGoodsStatus, goodsStatusInt)
                    .eq(TGoods::getGoodsType, 2)
                    .orderByDesc(TGoods::getCreateTime);

            Page<TGoods> goodsPage = new Page<>(page, size);
            Page<TGoods> resultPage = goodsService.page(goodsPage, queryWrapper);
            List<TGoods> goodsList = resultPage.getRecords();

            Map<Long, String> imageMap = mainImages(goodsList.stream().map(TGoods::getGoodsId).toList());

            // 组装结果
            List<Map<String, Object>> list = new ArrayList<>();
            for (TGoods goods : goodsList) {
                Map<String, Object> item = GoodsListItemAssembler.buildGoodsRow(
                        goods.getGoodsId(), goods.getGoodsName(),
                        goods.getGoodsNote() != null ? goods.getGoodsNote() : "",
                        goods.getPrice(),
                        imageMap.getOrDefault(goods.getGoodsId(), ""),
                        goods.getCreateTime() != null ? goods.getCreateTime() : "",
                        currentUserName,
                        goods.getUserId());
                item.put("status", STATUS_INT_TO_STR.getOrDefault(goods.getGoodsStatus(), "未知"));
                list.add(item);
            }

            // 计算总页数
            long total = resultPage.getTotal();
            long pages = resultPage.getPages();

            // 构建返回数据
            Map<String, Object> data = new HashMap<>();
            data.put("total", total);
            data.put("pages", pages);
            data.put("list", list);

            log.info("获取预购商品列表成功：userId={}, total={}, pages={}", userId, total, pages);
            return Result.ok("请求成功", data);

        } catch (IllegalArgumentException e) {
            log.error("获取预购商品列表参数错误：{}", e.getMessage(), e);
            return Result.fail("参数错误：" + e.getMessage());
        } catch (Exception e) {
            log.error("获取预购商品列表失败：{}", e.getMessage(), e);
            return Result.fail("获取预购商品列表失败，请稍后重试");
        }
    }

    /**
     * 编辑我的商品/预购需求
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public Result editGoods(Long goodsId, GoodsEditRequest request) {
        try {
            log.info("开始编辑商品，goodsId: {}, 请求参数: {}", goodsId, request);

            // 1. 验证商品是否存在
            TGoods goods = goodsService.getOne(new LambdaQueryWrapper<TGoods>()
                    .eq(TGoods::getGoodsId, goodsId).last("FOR UPDATE"));
            if (goods == null) {
                log.warn("商品不存在，goodsId: {}", goodsId);
                return Result.fail("商品不存在");
            }

            // 2. 验证当前用户是否有权限编辑
            String currentUserId = UserContext.getUserId();
            if (currentUserId == null) {
                log.warn("用户未登录");
                return Result.fail("用户未登录");
            }

            if (!currentUserId.equals(goods.getUserId())) {
                log.warn("用户无权限编辑该商品，当前用户: {}, 商品所有者: {}", currentUserId, goods.getUserId());
                return Result.fail("无权限编辑该商品");
            }
            if (Integer.valueOf(GOODS_STATUS_TRADING).equals(goods.getGoodsStatus())) {
                return Result.fail(409, "商品交易中，请先取消交易");
            }

            // 3. 验证商品状态是否允许编辑（已售出或已下架的商品不允许编辑）
            if (goods.getGoodsStatus() == 1 || goods.getGoodsStatus() == 2) {
                log.warn("商品状态不允许编辑，goodsId: {}, 状态: {}", goodsId, goods.getGoodsStatus());
                return Result.fail("该商品状态不允许编辑");
            }
            sensitiveWordService.validateGoods(
                    request.getName(), request.getDesc(),
                    request.getRemark(), request.getPurpose(),
                    request.getExchangeAddr()
            );
            // 4. 更新商品基本信息
            goods.setGoodsName(request.getName());
            goods.setGoodsDesc(request.getDesc());
            goods.setGoodsNote(request.getRemark());
            goods.setPrice(request.getPrice());
            goods.setUseScene(request.getPurpose());
            goods.setExchangePlace(request.getExchangeAddr());

            // 转换商品类型：sell->1, buy->2
            Integer goodsType = "sell".equals(request.getType()) ? 1 : 2;
            boolean typeChanged = !goodsType.equals(goods.getGoodsType());
            goods.setGoodsType(goodsType);

            goods.setIsAudited(0);
            goods.setRejectReason(null);

            boolean updateResult = goodsService.updateById(goods);
            if (!updateResult) {
                log.error("更新商品信息失败，goodsId: {}", goodsId);
                return Result.fail("更新商品信息失败");
            }

            if (typeChanged) {
                tradeWorkflow.closeUnavailableGoods(goodsId);
            }

            // 5. 处理商品图片
            if (request.getImgUrls() != null && !request.getImgUrls().isEmpty()) {
                // 删除旧的商品图片
                LambdaQueryWrapper<TGoodsImage> deleteWrapper = new LambdaQueryWrapper<>();
                deleteWrapper.eq(TGoodsImage::getGoodsId, goodsId);
                goodsImageService.remove(deleteWrapper);

                // 添加新的商品图片
                List<TGoodsImage> newImages = new ArrayList<>();
                for (int i = 0; i < request.getImgUrls().size(); i++) {
                    TGoodsImage image = new TGoodsImage();
                    image.setGoodsId(goodsId);
                    image.setImageUrl(request.getImgUrls().get(i));
                    image.setSort(i);
                    newImages.add(image);
                }
                if (!newImages.isEmpty()) {
                    goodsImageService.saveBatch(newImages);
                }
            }

            log.info("商品编辑成功，goodsId: {}", goodsId);
            return Result.ok("编辑成功", null);

        } catch (Exception e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            log.error("编辑商品异常，goodsId: {}", goodsId, e);
            return Result.fail("编辑失败，系统异常");
        }
    }

    /**
     * 下架我的商品/预购需求
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public Result offlineGoods(Long goodsId) {
        try {
            log.info("开始下架商品，goodsId: {}", goodsId);

            // 1. 验证商品是否存在
            TGoods goods = goodsService.getOne(new LambdaQueryWrapper<TGoods>()
                    .eq(TGoods::getGoodsId, goodsId).last("FOR UPDATE"));
            if (goods == null) {
                log.warn("商品不存在，goodsId: {}", goodsId);
                return Result.fail("商品不存在");
            }

            // 2. 验证当前用户是否有权限下架
            String currentUserId = UserContext.getUserId();
            if (currentUserId == null) {
                log.warn("用户未登录");
                return Result.fail("用户未登录");
            }

            if (!currentUserId.equals(goods.getUserId())) {
                log.warn("用户无权限下架该商品，当前用户: {}, 商品所有者: {}", currentUserId, goods.getUserId());
                return Result.fail("无权限下架该商品");
            }
            if (Integer.valueOf(GOODS_STATUS_TRADING).equals(goods.getGoodsStatus())) {
                return Result.fail(409, "商品交易中，请先取消交易");
            }

            // 3. 验证商品状态是否允许下架
            // 已售出(1)或已下架(2)的商品不能重复下架
            if (goods.getGoodsStatus() == 1) {
                log.warn("已售出的商品不能下架，goodsId: {}", goodsId);
                return Result.fail("已售出的商品不能下架");
            }

            if (goods.getGoodsStatus() == 2) {
                log.warn("商品已下架，无需重复操作，goodsId: {}", goodsId);
                return Result.fail("商品已下架");
            }

            // 4. 更新商品状态为下架(2)
            LambdaUpdateWrapper<TGoods> updateWrapper = new LambdaUpdateWrapper<>();
            updateWrapper.eq(TGoods::getGoodsId, goodsId)
                    .set(TGoods::getGoodsStatus, 2); // offline状态

            boolean updateResult = goodsService.update(updateWrapper);
            if (!updateResult) {
                log.error("下架商品失败，goodsId: {}", goodsId);
                return Result.fail("下架失败");
            }

            tradeWorkflow.closeUnavailableGoods(goodsId);
            log.info("商品下架成功，goodsId: {}", goodsId);
            return Result.ok("下架成功", null);

        } catch (Exception e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            log.error("下架商品异常，goodsId: {}", goodsId, e);
            return Result.fail("下架失败，系统异常");
        }
    }

    /**
     * 删除我的商品/预购需求（软删除）
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public Result deleteGoods(Long goodsId) {
        try {
            log.info("开始删除商品，goodsId: {}", goodsId);

            // 1. 验证商品是否存在
            TGoods goods = goodsService.getOne(new LambdaQueryWrapper<TGoods>()
                    .eq(TGoods::getGoodsId, goodsId).last("FOR UPDATE"));
            if (goods == null) {
                log.warn("商品不存在，goodsId: {}", goodsId);
                return Result.fail("商品不存在");
            }

            // 2. 验证当前用户是否有权限删除
            String currentUserId = UserContext.getUserId();
            if (currentUserId == null) {
                log.warn("用户未登录");
                return Result.fail("用户未登录");
            }

            if (!currentUserId.equals(goods.getUserId())) {
                log.warn("用户无权限删除该商品，当前用户: {}, 商品所有者: {}", currentUserId, goods.getUserId());
                return Result.fail("无权限删除该商品");
            }
            if (Integer.valueOf(GOODS_STATUS_TRADING).equals(goods.getGoodsStatus())) {
                return Result.fail(409, "商品交易中，请先取消交易");
            }

            // 3. 验证商品状态是否允许删除
            // 已售出的商品不允许删除
            if (goods.getGoodsStatus() == 1) {
                log.warn("已售出的商品不能删除，goodsId: {}", goodsId);
                return Result.fail("已售出的商品不能删除");
            }

            // 4. 软删除商品（更新isDelete字段）
            LambdaUpdateWrapper<TGoods> updateWrapper = new LambdaUpdateWrapper<>();
            updateWrapper.eq(TGoods::getGoodsId, goodsId)
                    .set(TGoods::getIsDelete, 1); // 1表示已删除

            boolean updateResult = goodsService.update(updateWrapper);
            if (!updateResult) {
                log.error("删除商品失败，goodsId: {}", goodsId);
                return Result.fail("删除失败");
            }

            tradeWorkflow.closeUnavailableGoods(goodsId);
            // 5. 删除商品相关的图片记录
            LambdaQueryWrapper<TGoodsImage> imageWrapper = new LambdaQueryWrapper<>();
            imageWrapper.eq(TGoodsImage::getGoodsId, goodsId);
            goodsImageService.remove(imageWrapper);

            log.info("商品删除成功，goodsId: {}", goodsId);
            return Result.ok("删除成功", null);

        } catch (Exception e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            log.error("删除商品异常，goodsId: {}", goodsId, e);
            return Result.fail("删除失败，系统异常");
        }
    }

    @Override
    public Result getUserHomeInfo(String userId) {
        try {
            if (userId == null || userId.trim().isEmpty()) {
                return Result.fail(400, "用户ID参数错误");
            }

            log.info("获取用户主页信息：userId={}", userId);

            // 1. 查询目标用户信息
            TUser targetUser = this.getById(userId);
            if (targetUser == null || targetUser.getIsDelete() == 1) {
                log.warn("用户不存在或已删除：userId={}", userId);
                return Result.fail(404, "用户不存在");
            }

            // 2. 构建用户基本信息
            Map<String, Object> userInfo = new HashMap<>();
            userInfo.put("id", targetUser.getUserId());
            userInfo.put("name", targetUser.getUserName());
            userInfo.put("avatar", targetUser.getAvatar() != null ? targetUser.getAvatar() : DEFAULT_AVATAR);
            userInfo.put("creditScore", targetUser.getCreditScore() != null ? targetUser.getCreditScore() : 100);
            userInfo.put("creditStar", targetUser.getCreditStar() != null ? targetUser.getCreditStar() : new BigDecimal("5.0"));

            // 主页已售记录由交易快照提供，原帖只查在线出售和求购。
            List<TGoods> online = goodsService.list(new LambdaQueryWrapper<TGoods>()
                    .eq(TGoods::getUserId, userId).eq(TGoods::getIsDelete, 0)
                    .eq(TGoods::getGoodsStatus, 0).in(TGoods::getGoodsType, 1, 2)
                    .orderByDesc(TGoods::getCreateTime));
            List<TGoods> sellOnline = online.stream().filter(g -> g.getGoodsType() == 1).toList();
            List<TGoods> buyOnline = online.stream().filter(g -> g.getGoodsType() == 2).toList();
            Map<Long, String> imageMap = mainImages(online.stream().map(TGoods::getGoodsId).toList());

            // 5. 组装商品数据
            List<Map<String, Object>> sellOnlineList = buildGoodsList(sellOnline, imageMap);
            List<Map<String, Object>> sellSoldList = tradeRows(tradeService.list(sellerTrades(userId, TradeStatus.COMPLETED)), false);
            List<Map<String, Object>> buyOnlineList = buildGoodsList(buyOnline, imageMap);

            // 6. 查询用户的评价（被评价）
            LambdaQueryWrapper<TEvaluate> evalWrapper = new LambdaQueryWrapper<>();
            evalWrapper.eq(TEvaluate::getSellerId, userId)
                    .eq(TEvaluate::getIsDelete, 0)
                    .orderByDesc(TEvaluate::getCreateTime);
            List<TEvaluate> evaluates = evaluateService.list(evalWrapper);

            // 6.1 批量查询评价图片
            List<Long> evalIds = evaluates.stream()
                    .map(TEvaluate::getEvalId)
                    .filter(Objects::nonNull)
                    .collect(Collectors.toList());
            Map<Long, List<String>> evalImageMap = new HashMap<>();
            if (!evalIds.isEmpty()) {
                List<TEvaluateImage> evaluateImages = evaluateImageService.list(
                        new LambdaQueryWrapper<TEvaluateImage>()
                                .in(TEvaluateImage::getEvalId, evalIds)
                                .orderByAsc(TEvaluateImage::getEvalImgId)
                );
                evalImageMap = evaluateImages.stream()
                        .collect(Collectors.groupingBy(
                                TEvaluateImage::getEvalId,
                                Collectors.mapping(TEvaluateImage::getImgUrl, Collectors.toList())
                        ));
            }

            // 7. 查询评价者信息（批量）
            Set<String> evaluatorIds = new HashSet<>();
            for (TEvaluate eval : evaluates) {
                if (eval.getSellerId().equals(userId)) {
                    evaluatorIds.add(eval.getBuyerId());
                }
            }
            Map<String, TUser> evaluatorMap = new HashMap<>();
            if (!evaluatorIds.isEmpty()) {
                evaluatorMap = this.listByIds(new ArrayList<>(evaluatorIds)).stream()
                        .collect(Collectors.toMap(TUser::getUserId, u -> u));
            }

            // 8. 构建评价列表
            List<Map<String, Object>> evaluateList = new ArrayList<>();
            double totalScore = 0;
            for (TEvaluate eval : evaluates) {
                // 确定评价者（对匿名评价特殊处理）
                String evaluatorId = eval.getBuyerId();
                String evaluatorName = "匿名用户";
                if (eval.getIsAnonymous() == 0) {  // 非匿名
                    TUser evaluator = evaluatorMap.get(evaluatorId);
                    evaluatorName = evaluator != null ? evaluator.getUserName() : "未知用户";
                }

                Map<String, Object> evalItem = new HashMap<>();
                evalItem.put("evalId", eval.getEvalId());
                evalItem.put("totalScore", eval.getTotalScore() != null ? eval.getTotalScore() : 0);
                evalItem.put("descScore", eval.getDescScore() != null ? eval.getDescScore() : 0);
                evalItem.put("commScore", eval.getCommScore() != null ? eval.getCommScore() : 0);
                evalItem.put("evalContent", eval.getEvalContent() != null ? eval.getEvalContent() : "");
                evalItem.put("createTime", eval.getCreateTime());
                evalItem.put("buyerName", evaluatorName);
                evalItem.put("imgUrls", evalImageMap.getOrDefault(eval.getEvalId(), List.of()));

                evaluateList.add(evalItem);
                totalScore += (eval.getTotalScore() != null ? eval.getTotalScore() : 0);
            }

            // 9. 计算评价统计
            int evaluateCount = evaluates.size();
            BigDecimal avgScore = BigDecimal.ZERO;
            if (evaluateCount > 0) {
                avgScore = BigDecimal.valueOf(totalScore / evaluateCount).setScale(2, java.math.RoundingMode.HALF_UP);
            }

            // 10. 构建完整返回数据
            Map<String, Object> goodsMap = new HashMap<>();
            goodsMap.put("sellOnline", sellOnlineList);
            goodsMap.put("sellSold", sellSoldList);
            goodsMap.put("buyOnline", buyOnlineList);

            Map<String, Object> responseData = new HashMap<>();
            responseData.put("userInfo", userInfo);
            responseData.put("goods", goodsMap);
            responseData.put("evaluates", evaluateList);
            responseData.put("evaluateCount", evaluateCount);
            responseData.put("avgScore", avgScore);

            log.info("获取用户主页信息成功：userId={}, evaluateCount={}, avgScore={}", userId, evaluateCount, avgScore);
            return Result.ok("请求成功", responseData);

        } catch (Exception e) {
            log.error("获取用户主页信息失败：userId={}, error={}", userId, e.getMessage(), e);
            return Result.fail("获取用户主页信息失败，请稍后重试");
        }
    }

    /**
     * 辅助方法：构建商品列表
     */
    private List<Map<String, Object>> buildGoodsList(List<TGoods> goods, Map<Long, String> imageMap) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (TGoods g : goods) {
            Map<String, Object> item = GoodsListItemAssembler.buildGoodsRow(
                    g.getGoodsId(), g.getGoodsName(),
                    g.getGoodsNote() != null ? g.getGoodsNote() : "",
                    g.getPrice(),
                    imageMap.getOrDefault(g.getGoodsId(), ""),
                    g.getCreateTime(),
                    "",  // 主页中所有商品都是该用户的，所以直接放空
                    g.getUserId());
            result.add(item);
        }
        return result;
    }

    @Override
    public PublisherDTO getPublisherInfo(String userId) {
        // 查询用户信息
        TUser user = this.getById(userId);
        if (user == null) {
            return null;
        }

        // 构建发布者信息DTO
        PublisherDTO publisher = new PublisherDTO();
        publisher.setId(user.getUserId());
        publisher.setName(user.getUserName());
        publisher.setAvatar(user.getAvatar() != null ? user.getAvatar() : DEFAULT_AVATAR);
        publisher.setCreditScore(user.getCreditScore());
        // 将 BigDecimal 转换为 Double
        if (user.getCreditStar() != null) {
            publisher.setCreditStar(user.getCreditStar().doubleValue());
        }

        return publisher;
    }
}
