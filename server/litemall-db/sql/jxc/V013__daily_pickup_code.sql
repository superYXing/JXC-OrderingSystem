CREATE TABLE jxc_pickup_day_sequence (
    pickup_date DATE NOT NULL PRIMARY KEY,
    last_number SMALLINT UNSIGNED NOT NULL
) ENGINE=InnoDB;

CREATE TABLE jxc_order_pickup_code (
    order_id INT NOT NULL PRIMARY KEY,
    pickup_date DATE NOT NULL,
    pickup_code CHAR(6) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    UNIQUE KEY uk_pickup_date_code (pickup_date, pickup_code),
    CONSTRAINT fk_jxc_pickup_code_order FOREIGN KEY (order_id) REFERENCES litemall_order(id) ON DELETE CASCADE
) ENGINE=InnoDB;

ALTER TABLE jxc_order_fulfillment ADD INDEX idx_jxc_legacy_pickup_code (pickup_code, accept_at);

INSERT INTO jxc_schema_migration (version, applied_at) VALUES ('V013', NOW());
