CREATE TABLE jxc_wx_session (
    session_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    user_id INT NOT NULL,
    expires_at BIGINT NOT NULL,
    PRIMARY KEY (session_id),
    INDEX idx_jxc_wx_session_expiry (expires_at)
) ENGINE=InnoDB;

INSERT INTO jxc_schema_migration (version, applied_at) VALUES ('V012', NOW());
