CREATE TABLE IF NOT EXISTS jxc_receipt_template (
  mode VARCHAR(8) NOT NULL PRIMARY KEY,
  template TEXT NOT NULL,
  update_time TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

INSERT IGNORE INTO jxc_schema_migration (version, applied_at, note)
VALUES ('V017', NOW(), 'Merchant receipt templates');
