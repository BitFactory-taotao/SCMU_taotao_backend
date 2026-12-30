-- MySQL 8，在 V2 之后、暂停交易写入时手工执行一次。
-- V2 及更早的记录按当时发布者为卖家的规则保留，不能用当前商品类型猜测历史角色。
ALTER TABLE t_trade
    ADD COLUMN goods_type_snapshot TINYINT NOT NULL DEFAULT 1 COMMENT '1 出售标价，2 求购参考预算',
    ADD CONSTRAINT chk_trade_goods_type CHECK (goods_type_snapshot IN (1, 2)),
    ADD COLUMN active_applicant VARCHAR(32) GENERATED ALWAYS AS
        (CASE WHEN is_delete = 0 AND trade_status IN (0, 1)
              THEN IF(goods_type_snapshot = 2, seller_id, buyer_id) END) VIRTUAL,
    ADD UNIQUE INDEX uk_goods_active_applicant (goods_id, active_applicant),
    DROP INDEX uk_goods_active_buyer,
    DROP COLUMN active_buyer;

-- 保留 V2 的 uk_reserved_goods。按标价汇总时限定 trade_status=2 AND goods_type_snapshot=1。
