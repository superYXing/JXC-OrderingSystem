ALTER TABLE jxc_outbox_task
    ADD COLUMN provider_order_id VARCHAR(128) NULL,
    ADD INDEX idx_jxc_outbox_print_status (status, updated_at);

INSERT INTO jxc_schema_migration (version, applied_at) VALUES ('V011', NOW());
