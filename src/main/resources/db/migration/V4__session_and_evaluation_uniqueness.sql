-- MySQL 8.0.16+，V3 后暂停相关写入，在同一连接按顺序执行，遇错即停。
-- 下列查询列出已有冲突。先核对会话消息、交易关联及评价附图，不自动删除或覆盖历史记录。
SELECT LEAST(user1_id, user2_id) AS user_low, GREATEST(user1_id, user2_id) AS user_high,
       COUNT(*) AS copies, MIN(chat_id) AS first_chat_id
FROM chat_session
GROUP BY LEAST(user1_id, user2_id), GREATEST(user1_id, user2_id) HAVING COUNT(*) > 1;

SELECT trade_id, COUNT(*) AS copies, MIN(eval_id) AS first_eval_id
FROM t_evaluate WHERE is_delete = 0 GROUP BY trade_id HAVING COUNT(*) > 1;

-- 两张表均通过检查才开始 DDL，避免第二张表有重复数据时第一张已被修改。
CREATE TEMPORARY TABLE v4_duplicate_guard (copies BIGINT NOT NULL CHECK (copies <= 1));
INSERT INTO v4_duplicate_guard
SELECT COUNT(*) FROM chat_session
GROUP BY LEAST(user1_id, user2_id), GREATEST(user1_id, user2_id) HAVING COUNT(*) > 1
UNION ALL
SELECT COUNT(*) FROM t_evaluate WHERE is_delete = 0 GROUP BY trade_id HAVING COUNT(*) > 1;
DROP TEMPORARY TABLE v4_duplicate_guard;

-- 正反方向共用一个会话，已删除会话按原逻辑恢复。
ALTER TABLE chat_session
    ADD COLUMN user_low VARCHAR(32) GENERATED ALWAYS AS (LEAST(user1_id, user2_id)) VIRTUAL,
    ADD COLUMN user_high VARCHAR(32) GENERATED ALWAYS AS (GREATEST(user1_id, user2_id)) VIRTUAL,
    ADD UNIQUE INDEX uk_session_pair (user_low, user_high);

-- 软删除的评价保留历史，最多一条有效评价。
ALTER TABLE t_evaluate
    ADD COLUMN active_trade_id BIGINT GENERATED ALWAYS AS (IF(is_delete = 0, trade_id, NULL)) VIRTUAL,
    ADD UNIQUE INDEX uk_evaluation_active_trade (active_trade_id);
