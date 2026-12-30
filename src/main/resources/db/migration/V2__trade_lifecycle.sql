-- MySQL 8，暂停旧交易写入并备份后手工执行一次。既有记录均为成交记录。
-- 先用默认值回填历史行，随后取消默认值，防止遗漏状态的旧写入被认作成交。
ALTER TABLE t_trade
    ADD COLUMN trade_status TINYINT NOT NULL DEFAULT 2 COMMENT '0申请中 1交易中 2已完成 3已取消',
    ADD COLUMN expire_time DATETIME NULL,
    ADD COLUMN accept_time DATETIME NULL,
    ADD COLUMN cancel_time DATETIME NULL,
    ADD COLUMN cancel_user_id VARCHAR(32) NULL,
    ADD COLUMN cancel_type VARCHAR(32) NULL,
    ADD COLUMN cancel_reason VARCHAR(255) NULL,
    ADD COLUMN goods_name_snapshot VARCHAR(100) NULL,
    ADD COLUMN goods_note_snapshot VARCHAR(255) NULL,
    ADD COLUMN goods_image_snapshot VARCHAR(255) NULL,
    ADD COLUMN chat_id BIGINT NULL,
    ADD COLUMN active_buyer VARCHAR(32) GENERATED ALWAYS AS
        (IF(is_delete = 0 AND trade_status IN (0, 1), buyer_id, NULL)) VIRTUAL,
    ADD COLUMN reserved_goods BIGINT GENERATED ALWAYS AS
        (IF(is_delete = 0 AND trade_status = 1, goods_id, NULL)) VIRTUAL,
    ADD UNIQUE INDEX uk_goods_active_buyer (goods_id, active_buyer),
    ADD UNIQUE INDEX uk_reserved_goods (reserved_goods),
    ADD INDEX idx_trade_buyer_status (buyer_id, is_delete, trade_status, update_time, trade_id),
    ADD INDEX idx_trade_seller_status (seller_id, is_delete, trade_status, update_time, trade_id),
    ADD INDEX idx_trade_goods_status (goods_id, trade_status, is_delete, trade_id),
    ADD INDEX idx_trade_expiry (trade_status, is_delete, expire_time, trade_id);

ALTER TABLE t_trade ALTER COLUMN trade_status DROP DEFAULT;

-- 历史记录只补能从现有商品恢复的字段，保留原交易时间、价格、主键及评价关联。
UPDATE t_trade t JOIN t_goods g ON g.goods_id = t.goods_id
SET t.goods_name_snapshot = g.goods_name, t.goods_note_snapshot = g.goods_note,
    t.goods_image_snapshot = (SELECT image_url FROM t_goods_image
                              WHERE goods_id = t.goods_id ORDER BY sort, image_id LIMIT 1),
    t.update_time = t.update_time
WHERE t.trade_status = 2 AND t.goods_name_snapshot IS NULL;
