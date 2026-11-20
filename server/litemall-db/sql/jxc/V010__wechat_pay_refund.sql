ALTER TABLE jxc_payment
    ADD COLUMN provider VARCHAR(12) NOT NULL DEFAULT 'MOCK',
    ADD COLUMN transaction_id VARCHAR(64) NULL,
    ADD COLUMN payer_open_id VARCHAR(128) NULL,
    ADD UNIQUE KEY uk_jxc_wechat_transaction (transaction_id);

ALTER TABLE litemall_order
    ADD COLUMN auto_refund_until DATETIME NULL,
    ADD COLUMN jxc_refund_review BOOLEAN NOT NULL DEFAULT FALSE;

ALTER TABLE jxc_refund_record
    ADD COLUMN reason VARCHAR(80) NULL,
    ADD INDEX idx_jxc_refund_reconcile (status, updated_at);

INSERT INTO jxc_schema_migration (version, applied_at)
VALUES ('V010', NOW())
ON DUPLICATE KEY UPDATE applied_at = applied_at;
