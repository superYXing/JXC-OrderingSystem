-- V003：会员资料、共享激活码与操作审计
-- 目标库：litemall（本地隔离实例 127.0.0.1:13306）；MySQL 5.7
-- 说明：V002 预留给 C4 的媒体引用迁移，本文件按实施计划编号为 V003。
--
-- 1) jxc_member_profile：每人一条会员资料，主键即 litemall_user.id；
--    状态 NORMAL/ACTIVE/DISABLED/EXPIRED，到期由服务端按 expires_on 实时判断，不依赖定时器改状态。
-- 2) jxc_member_shared_code：固定共享激活码（默认 JXC1001），只由服务端读取，不经任何接口输出。
-- 3) jxc_member_audit：开通/停用/恢复/修改的审计与幂等键，(user_id, request_id) 唯一。
--    审计表不记录激活码明文。

CREATE TABLE IF NOT EXISTS jxc_member_profile (
  user_id INT NOT NULL COMMENT '对应 litemall_user.id',
  status VARCHAR(16) NOT NULL DEFAULT 'NORMAL' COMMENT 'NORMAL/ACTIVE/DISABLED/EXPIRED',
  source VARCHAR(16) NULL COMMENT 'CODE=共享码激活，ADMIN=后台开通',
  activated_at DATETIME NULL COMMENT '最近一次生效时间',
  expires_on DATE NULL COMMENT 'NULL=长期有效；到期当天仍有效，次日起失效',
  note VARCHAR(300) NULL COMMENT '备注',
  version INT NOT NULL DEFAULT 0 COMMENT '编辑乐观锁版本',
  created_at DATETIME NOT NULL,
  updated_at DATETIME NOT NULL,
  PRIMARY KEY (user_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '会员资料';

CREATE TABLE IF NOT EXISTS jxc_member_shared_code (
  id INT NOT NULL COMMENT '固定为 1',
  code VARCHAR(32) NOT NULL COMMENT '共享激活码，仅服务端校验',
  enabled TINYINT NOT NULL DEFAULT 1,
  updated_at DATETIME NOT NULL,
  PRIMARY KEY (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '会员共享激活码';

INSERT INTO jxc_member_shared_code (id, code, enabled, updated_at)
VALUES (1, 'JXC1001', 1, NOW())
ON DUPLICATE KEY UPDATE id = id;

CREATE TABLE IF NOT EXISTS jxc_member_audit (
  id BIGINT NOT NULL AUTO_INCREMENT,
  user_id INT NOT NULL,
  action VARCHAR(16) NOT NULL COMMENT 'ACTIVATE/DISABLE/RESTORE/UPDATE',
  source VARCHAR(16) NOT NULL COMMENT 'CODE/ADMIN',
  operator VARCHAR(64) NULL COMMENT '后台操作者',
  request_id VARCHAR(64) NOT NULL COMMENT '幂等键',
  result VARCHAR(32) NOT NULL COMMENT 'OK/IDEMPOTENT/REJECTED/INVALID_CODE/VERSION_CONFLICT',
  created_at DATETIME NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_member_request (user_id, request_id),
  KEY idx_member_user_time (user_id, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '会员操作审计';

INSERT INTO jxc_schema_migration (version, applied_at, note)
SELECT 'V003', NOW(), '会员资料、共享激活码与审计'
FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM jxc_schema_migration WHERE version = 'V003');
