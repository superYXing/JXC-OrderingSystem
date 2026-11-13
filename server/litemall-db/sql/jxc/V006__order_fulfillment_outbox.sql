-- O3 商家接单/备餐/自取码：履约状态表 + 打印 outbox
--
-- 目的：
--   1. jxc_order_fulfillment 以扩展表表达餐饮履约状态（契约 §订单：201 已付但
--      履约由扩展字段表达）：接单 ACCEPTED → 备好 READY → 取餐 PICKED_UP；
--      自取码在接单时生成；version 乐观锁 + request_id 支持幂等重试；
--   2. jxc_outbox_task 记录履约触发的打印任务：业务键唯一（同一订单初始打印
--      只建一次），worker 消费由本地 Mock 打印网关处理（不产生真实打印）。
--
-- 应用：
--   docker exec -i jxc-mysql-local mysql --default-character-set=utf8mb4 \
--     -ulitemall -plitemall123456 litemall < server/litemall-db/sql/jxc/V006__order_fulfillment_outbox.sql

CREATE TABLE IF NOT EXISTS jxc_order_fulfillment
(
    id                INT AUTO_INCREMENT PRIMARY KEY,
    order_id          INT         NOT NULL,
    state             VARCHAR(16) NOT NULL COMMENT 'ACCEPTED/READY/PICKED_UP',
    pickup_code       CHAR(6)     NULL COMMENT '自取码（接单时生成）',
    accept_at         DATETIME    NULL,
    accept_actor      VARCHAR(63) NULL,
    accept_request_id VARCHAR(63) NULL,
    ready_at          DATETIME    NULL,
    ready_actor       VARCHAR(63) NULL,
    ready_request_id  VARCHAR(63) NULL,
    picked_at         DATETIME    NULL,
    picked_actor      VARCHAR(63) NULL,
    version           INT         NOT NULL DEFAULT 0,
    created_at        DATETIME    NOT NULL,
    updated_at        DATETIME    NOT NULL,
    UNIQUE KEY uk_order (order_id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT = '订单履约状态（自取）';

CREATE TABLE IF NOT EXISTS jxc_outbox_task
(
    id           INT AUTO_INCREMENT PRIMARY KEY,
    business_key VARCHAR(127)  NOT NULL COMMENT '业务键：ORDER:{id}:PRINT:INITIAL',
    task_type    VARCHAR(31)   NOT NULL COMMENT 'PRINT:INITIAL 等',
    order_id     INT           NOT NULL,
    payload      VARCHAR(1023) NULL,
    status       VARCHAR(15)   NOT NULL COMMENT 'PENDING/PROCESSING/DONE/FAILED',
    leased_at    DATETIME      NULL,
    attempts     INT           NOT NULL DEFAULT 0,
    result_note  VARCHAR(255)  NULL,
    created_at   DATETIME      NOT NULL,
    updated_at   DATETIME      NOT NULL,
    UNIQUE KEY uk_business_key (business_key),
    KEY idx_status (status)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT = '履约 outbox 任务（本地 Mock 打印）';

INSERT INTO jxc_schema_migration (version, applied_at)
VALUES ('V006', NOW())
ON DUPLICATE KEY UPDATE applied_at = applied_at;
