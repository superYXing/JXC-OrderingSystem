-- O1 下单锁价：价格快照列 + 提交幂等表
--
-- 目的：
--   1. 订单要能留下"当时按什么价成交"的证据，商品/会员后续变化不影响已有订单；
--   2. 同一用户重复提交（网络重试、连点）只产生一张单。
--
-- 应用：
--   docker exec -i jxc-mysql-local mysql --default-character-set=utf8mb4 \
--     -ulitemall -plitemall123456 litemall < server/litemall-db/sql/jxc/V004__order_snapshot_submit.sql

-- ------------------------------------------------------------------ 订单价格快照
-- price_type：NORMAL（普通价）或 MEMBER_88（有效会员 88 折）
-- list_amount：按普通价计算的商品总额，用于对比会员省了多少
-- member_discount：会员优惠金额 = list_amount - goods_price

ALTER TABLE litemall_order
    ADD COLUMN price_type VARCHAR(16) NOT NULL DEFAULT 'NORMAL' COMMENT 'NORMAL/MEMBER_88',
    ADD COLUMN list_amount DECIMAL(10, 2) NOT NULL DEFAULT 0.00 COMMENT '普通价商品总额',
    ADD COLUMN member_discount DECIMAL(10, 2) NOT NULL DEFAULT 0.00 COMMENT '会员优惠金额';

-- ------------------------------------------------------------------ 订单商品价格快照
-- price 存成交单价；list_price 存下单时的普通价，二者之差即该行的会员优惠

ALTER TABLE litemall_order_goods
    ADD COLUMN price_type VARCHAR(16) NOT NULL DEFAULT 'NORMAL' COMMENT 'NORMAL/MEMBER_88',
    ADD COLUMN list_price DECIMAL(10, 2) NOT NULL DEFAULT 0.00 COMMENT '下单时普通价';

-- ------------------------------------------------------------------ 提交幂等
-- 同一用户 + 同一 submitKey 只允许一条；request_hash 用于识别"同键但内容不同"的误用（返回 9020）

CREATE TABLE IF NOT EXISTS jxc_order_submit
(
    id           INT AUTO_INCREMENT PRIMARY KEY,
    user_id      INT         NOT NULL,
    submit_key   VARCHAR(64) NOT NULL,
    request_hash CHAR(64)    NOT NULL,
    order_id     INT         NOT NULL,
    order_sn     VARCHAR(63) NOT NULL,
    add_time     DATETIME    NOT NULL,
    UNIQUE KEY uk_user_submit (user_id, submit_key)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='下单幂等键';

-- 登记迁移
INSERT INTO jxc_schema_migration (version, applied_at)
VALUES ('V004', NOW())
ON DUPLICATE KEY UPDATE applied_at = applied_at;
