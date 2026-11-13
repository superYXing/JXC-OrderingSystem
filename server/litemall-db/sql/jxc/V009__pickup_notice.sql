-- V009：可以取餐一次性订阅提醒（登记表）。
-- 设计：docs/superpowers/specs/2026-11-03-pickup-ready-subscription-design.md
-- 一个自取订单只有一条登记（uk_order）；重复登记返回原结果。
-- open_id / template_id 由服务端从用户记录与受信配置取得，客户端不提交。
-- 模板未配置时登记仍可完成（意向），正式发送在 outbox 消费处保持关闭。
CREATE TABLE IF NOT EXISTS jxc_pickup_notice
(
    id         INT AUTO_INCREMENT PRIMARY KEY,
    order_id   INT         NOT NULL COMMENT '自取订单',
    user_id    INT         NOT NULL COMMENT '登记用户（须为订单本人）',
    open_id    VARCHAR(63) NULL COMMENT '发送目标：用户记录/受信配置取得',
    template_id VARCHAR(63) NULL COMMENT '订阅模板ID；空=正式发送关闭',
    request_id VARCHAR(63) NOT NULL COMMENT '登记请求标识',
    created_at DATETIME    NOT NULL,
    updated_at DATETIME    NOT NULL,
    UNIQUE KEY uk_order (order_id),
    KEY idx_user (user_id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT = '可以取餐订阅登记（本人已付款自取订单）';

INSERT INTO jxc_schema_migration (version, applied_at)
VALUES ('V009', NOW())
ON DUPLICATE KEY UPDATE applied_at = applied_at;
