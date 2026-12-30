package com.bit.scmu_taotao.service.impl;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;

import static com.bit.scmu_taotao.util.common.KeyDescription.TIME_FORMATTER;
import static com.bit.scmu_taotao.util.common.KeyDescription.TRADE_INTENT_EXPIRE_HOURS;

/** 仅在切换窗口显式传入命令行参数时扫描。保留源键和旧消息。 */
@Slf4j
@Component
public class TradeIntentMigration implements ApplicationRunner {
    private static final String PREFIX = "trade:req:";
    @Autowired
    private RedisTemplate<String, Object> redis;
    @Autowired
    private TradeServiceImpl trades;

    record Intent(long goodsId, String buyer, String seller, BigDecimal price,
                  LocalDateTime created, LocalDateTime expires) {}

    @Override
    public void run(ApplicationArguments args) {
        List<String> modes = args.getOptionValues("trade-intent-migration");
        if (modes == null) {
            return;
        }
        if (!modes.equals(List.of("check")) && !modes.equals(List.of("apply"))) {
            throw new IllegalArgumentException("迁移模式仅支持 check 或 apply");
        }
        log.info("旧申请迁移 mode={} 统计={}", modes.get(0), migrate("apply".equals(modes.get(0)), null));
    }

    public Map<String, Integer> migrate(boolean apply, Long goodsId) {
        String pattern = goodsId == null ? PREFIX + "*" : PREFIX + goodsId + ":*";
        Map<String, Integer> counts = new TreeMap<>();
        Set<String> seen = new HashSet<>();
        try (var keys = redis.scan(ScanOptions.scanOptions().match(pattern).count(200).build())) {
            while (keys.hasNext()) {
                String key = keys.next();
                if (!seen.add(key)) {
                    continue;
                }
                String result = process(key, apply);
                counts.merge(result, 1, Integer::sum);
                log.info("旧申请核对 key={} result={}", key, result);
            }
        }
        return counts;
    }

    private String process(String key, boolean apply) {
        Object value = redis.opsForValue().get(key);
        Long ttl = redis.getExpire(key, TimeUnit.MILLISECONDS);
        if (value == null || ttl == null || ttl == -2 || ttl == 0) {
            return "expired";
        }
        if (!(value instanceof Map<?, ?> fields) || ttl < 0
                || !(fields.get("buyerId") instanceof String buyer)
                || !(fields.get("sellerId") instanceof String seller)
                || buyer.isBlank() || seller.isBlank() || buyer.equals(seller)) {
            return "invalid";
        }
        Intent intent;
        try {
            long id = Long.parseLong(String.valueOf(fields.get("goodsId")));
            BigDecimal price = new BigDecimal(String.valueOf(fields.get("unitPrice"))).setScale(2);
            LocalDateTime created = LocalDateTime.parse(String.valueOf(fields.get("requestTime")), TIME_FORMATTER);
            LocalDateTime now = LocalDateTime.now();
            if (id <= 0 || !key.equals(PREFIX + id + ":" + buyer) || price.signum() < 0
                    || price.precision() > 10 || created.isAfter(now)) {
                return "invalid";
            }
            LocalDateTime deadline = created.plusHours(TRADE_INTENT_EXPIRE_HOURS);
            LocalDateTime remaining = now.plusNanos(TimeUnit.MILLISECONDS.toNanos(ttl)).withNano(0);
            intent = new Intent(id, buyer, seller, price, created, remaining.isBefore(deadline) ? remaining : deadline);
        } catch (NumberFormatException | ArithmeticException | DateTimeParseException e) {
            return "invalid";
        }
        return trades.importIntent(intent, apply);
    }
}
