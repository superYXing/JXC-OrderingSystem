ALTER TABLE jxc_order_submit
  ADD COLUMN store_code VARCHAR(24) NOT NULL DEFAULT 'zhengyuan' AFTER mode;

INSERT IGNORE INTO jxc_schema_migration (version, applied_at, note)
VALUES ('V018', NOW(), 'Order store assignment');
