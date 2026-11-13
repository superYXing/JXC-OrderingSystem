-- V008：R04 配送报价 + O4 取消/退款/转自取
--
-- 目的：
--   1. jxc_delivery_quote 承载配送有效报价（R04）：绑定用户、地址指纹、购物车指纹、
--      有效期与渠道环境；提交时重校验并转 USED，杜绝固定 6.80 运费直接建单；
--   2. jxc_delivery_task 承载配送单状态（O4 转自取需确认无有效配送单；O5 配送状态展示）；
--   3. jxc_payment 增加退款预算列（O4）：paid_fen/refund_reserved_fen/refunded_fen
--      逐笔记账，保证并发部分退 + 全退不超实收；UNKNOWN 退款保留预算；
--   4. jxc_refund_record 独立退款流水（差额退款不走旧整单退款入口）；
--   5. jxc_topup_request 补款请求（每笔独立支付，成功不重触发首次打印/接单）；
--   6. jxc_cancel_confirmation 取消费确认（费用变化使旧确认失效）。
--
-- 历史数据兼容：全部新列为可空或带默认值；历史 fulfillment 行视为 PICKUP；
-- 历史 payment 行预算列按 status 回填（SUCCESS 时 paid_fen = amount_fen）。
--
-- 应用：
--   docker exec -i jxc-mysql-local mysql --default-character-set=utf8mb4 \
--     -ulitemall -plitemall123456 litemall < server/litemall-db/sql/jxc/V008__delivery_quote_refund_budget.sql

ALTER TABLE jxc_order_fulfillment
    ADD COLUMN mode     VARCHAR(16) NULL DEFAULT 'PICKUP' COMMENT 'PICKUP/DELIVERY',
    ADD COLUMN stock_state VARCHAR(16) NULL COMMENT 'RESERVED/CONSUMED/RELEASED',
    ADD COLUMN request_fingerprint CHAR(64) NULL COMMENT '取消/接单请求指纹';

-- 下单模式随幂等认领行记录（接单时读回，决定创建自取履约还是配送任务）
ALTER TABLE jxc_order_submit
    ADD COLUMN mode VARCHAR(16) NULL DEFAULT 'PICKUP' COMMENT 'PICKUP/DELIVERY';

-- 报价：渠道唯一（达达/京东秒送直连）；金额整数分；绑定用户 + 地址指纹 + 购物车指纹
CREATE TABLE IF NOT EXISTS jxc_delivery_quote
(
    id                VARCHAR(64)  NOT NULL PRIMARY KEY,
    user_id           INT          NOT NULL,
    address_id        INT          NOT NULL,
    address_fingerprint CHAR(64)   NOT NULL,
    cart_fingerprint  CHAR(64)     NOT NULL,
    amount_fen        INT          NOT NULL,
    provider          VARCHAR(24)  NOT NULL DEFAULT 'DADA',
    environment       VARCHAR(16)  NOT NULL COMMENT 'LOCAL/PRODUCTION',
    status            VARCHAR(16)  NOT NULL COMMENT 'VALID/EXPIRED/USED/REJECTED',
    request_id        VARCHAR(64)  NULL,
    expires_at        DATETIME     NOT NULL,
    created_at        DATETIME     NOT NULL,
    updated_at        DATETIME     NOT NULL,
    KEY idx_user_status (user_id, status),
    KEY idx_fingerprint (address_fingerprint, cart_fingerprint)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT = '配送有效报价（R04）';

-- 配送任务：接单后才创建（人工接单后才叫骑手）；UNKNOWN 仍占有效槽位
CREATE TABLE IF NOT EXISTS jxc_delivery_task
(
    id               INT AUTO_INCREMENT PRIMARY KEY,
    order_id         INT          NOT NULL,
    quote_id         VARCHAR(64)  NULL,
    business_key     VARCHAR(127) NOT NULL,
    external_order_no VARCHAR(128) NULL,
    status           VARCHAR(24)  NOT NULL COMMENT 'CREATED/SUBMITTING/UNKNOWN/WAIT_RIDER/CANCELLED/FAILED',
    quoted_fen       INT          NULL,
    actual_fen       INT          NULL,
    cancel_fee_fen   INT          NULL,
    version          INT          NOT NULL DEFAULT 0,
    created_at       DATETIME     NOT NULL,
    updated_at       DATETIME     NOT NULL,
    UNIQUE KEY uk_business_key (business_key),
    UNIQUE KEY uk_order_active (order_id, status),
    KEY idx_order (order_id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT = '配送任务（本地 Mock）';

-- 退款预算列：逐笔 payment 行记账；历史 SUCCESS 行按实收回填
ALTER TABLE jxc_payment
    ADD COLUMN purpose             VARCHAR(16) NOT NULL DEFAULT 'ORDER' COMMENT 'ORDER/TOPUP',
    ADD COLUMN paid_fen            INT         NOT NULL DEFAULT 0 COMMENT '实际收款项下可用余额基数',
    ADD COLUMN refund_reserved_fen INT         NOT NULL DEFAULT 0,
    ADD COLUMN refunded_fen        INT         NOT NULL DEFAULT 0,
    ADD COLUMN version             INT         NOT NULL DEFAULT 0;

UPDATE jxc_payment SET paid_fen = amount_fen WHERE paid_fen = 0 AND status = 'SUCCESS';

-- 独立退款流水：out_refund_no / request_id 唯一，幂等与乱序回执防重
CREATE TABLE IF NOT EXISTS jxc_refund_record
(
    id            VARCHAR(64)  NOT NULL PRIMARY KEY,
    payment_id    INT          NOT NULL,
    order_id      INT          NOT NULL,
    purpose       VARCHAR(24)  NOT NULL COMMENT 'CANCEL/FREIGHT_DIFFERENCE/CLOSE_COMPENSATE',
    amount_fen    INT          NOT NULL,
    out_refund_no VARCHAR(63)  NOT NULL,
    status        VARCHAR(16)  NOT NULL COMMENT 'PENDING/UNKNOWN/PROCESSING/SUCCESS/FAILED',
    request_id    VARCHAR(64)  NOT NULL,
    actor         VARCHAR(63)  NULL,
    created_at    DATETIME     NOT NULL,
    updated_at    DATETIME     NOT NULL,
    UNIQUE KEY uk_out_refund_no (out_refund_no),
    UNIQUE KEY uk_request (request_id),
    KEY idx_order (order_id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT = '退款流水（独立预算记账）';

-- 补款请求：每笔独立支付；成功不重触发首次打印/接单
CREATE TABLE IF NOT EXISTS jxc_topup_request
(
    id         VARCHAR(64) NOT NULL PRIMARY KEY,
    order_id   INT         NOT NULL,
    reason     VARCHAR(255) NULL,
    amount_fen INT         NOT NULL,
    status     VARCHAR(16) NOT NULL COMMENT 'WAIT_PAY/PAID/EXPIRED/CANCELLED',
    payment_id INT         NULL,
    expires_at DATETIME    NOT NULL,
    version    INT         NOT NULL DEFAULT 0,
    created_at DATETIME    NOT NULL,
    updated_at DATETIME    NOT NULL,
    KEY idx_order (order_id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT = '补款请求（O4）';

-- 取消费确认：费用或任务变化后旧确认失效（STALE）
CREATE TABLE IF NOT EXISTS jxc_cancel_confirmation
(
    id                INT AUTO_INCREMENT PRIMARY KEY,
    order_id          INT         NOT NULL,
    cancel_fee_fen    INT         NOT NULL,
    refundable_fen    INT         NOT NULL,
    quote_fingerprint CHAR(64)    NULL,
    status            VARCHAR(16) NOT NULL COMMENT 'WAIT_CUSTOMER/CONFIRMED/STALE/EXPIRED',
    expires_at        DATETIME    NOT NULL,
    confirmed_at      DATETIME    NULL,
    version           INT         NOT NULL DEFAULT 0,
    created_at        DATETIME    NOT NULL,
    updated_at        DATETIME    NOT NULL,
    KEY idx_order (order_id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT = '取消实际费确认（O4）';

INSERT INTO jxc_schema_migration (version, applied_at)
VALUES ('V008', NOW())
ON DUPLICATE KEY UPDATE applied_at = applied_at;
