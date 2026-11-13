-- O2 本地支付与超时关单：付款截止时间固化 + 支付意图/回执表
--
-- 目的：
--   1. 订单创建时按当时的未付款有效期固化截止时间（pay_deadline），
--      之后改门店配置只影响新订单；原键重试、列表、详情读取同一截止时间；
--   2. jxc_payment 记录本地模拟支付意图与回执：同一 paySn 只确认一次，
--      关单与付款确认竞争时以订单状态 CAS 为准。
--
-- 历史订单兼容：仅对仍处于未付款（101）的订单按 add_time + 15 分钟回填截止时间。
-- 已关闭/已付款订单不回填（截止时间只约束未付款单的关单与付款）。
-- 经核对本地库，历史未付款单为 0 笔（id=1 已是 103），本回填当前影响 0 行，
-- 保留语句以防其他环境存在未付款历史单；超时关单对这类单只会关一次、释放一次库存。
--
-- 应用：
--   docker exec -i jxc-mysql-local mysql --default-character-set=utf8mb4 \
--     -ulitemall -plitemall123456 litemall < server/litemall-db/sql/jxc/V005__order_pay_deadline_payment.sql

ALTER TABLE litemall_order
    ADD COLUMN pay_deadline DATETIME NULL COMMENT '付款截止时间（下单时按当时政策固化）';

UPDATE litemall_order
    SET pay_deadline = date_add(add_time, interval 15 minute)
    WHERE order_status = 101 AND pay_deadline IS NULL;

-- 支付意图与回执：金额用整数分（契约 §资金），pay_sn 为不透明业务号
CREATE TABLE IF NOT EXISTS jxc_payment
(
    id           INT AUTO_INCREMENT PRIMARY KEY,
    pay_sn       VARCHAR(63)  NOT NULL COMMENT '支付业务号（不透明字符串）',
    order_id     INT          NOT NULL,
    user_id      INT          NOT NULL,
    amount_fen   INT          NOT NULL COMMENT '应付金额（分），取订单快照',
    status       VARCHAR(16)  NOT NULL COMMENT 'WAIT_PAY/SUCCESS/CLOSED',
    request_id   VARCHAR(63)  NULL COMMENT '确认请求号（幂等依据之一）',
    created_at   DATETIME     NOT NULL,
    confirmed_at DATETIME     NULL,
    updated_at   DATETIME     NOT NULL,
    UNIQUE KEY uk_pay_sn (pay_sn),
    KEY idx_order (order_id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT = '支付意图与回执（本地模拟）';

INSERT INTO jxc_schema_migration (version, applied_at)
VALUES ('V005', NOW())
ON DUPLICATE KEY UPDATE applied_at = applied_at;
