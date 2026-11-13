-- V001：分类/商品目录切片的基础增量
-- 目标库：litemall（本地隔离实例 127.0.0.1:13306）；MySQL 5.7
-- 内容：
--   1) jxc_catalog_guard：单店目录写操作串行锁行（固定 id=1）
--   2) litemall_goods.jxc_version：商品聚合版本，仅由 JxcCatalogMapper 读写
--   3) jxc_schema_migration：本项目增量迁移登记表
-- 说明：不改生成的实体与 Mapper；本文件可重复执行（已存在时跳过 ALTER）。
-- 回退：见同目录 README.md，不在旧代码运行期间删除列或表。

CREATE TABLE IF NOT EXISTS jxc_schema_migration (
  version VARCHAR(64) NOT NULL COMMENT '迁移版本号，例如 V001',
  applied_at DATETIME NOT NULL COMMENT '应用时间',
  note VARCHAR(255) NULL COMMENT '本次迁移说明',
  PRIMARY KEY (version)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '本项目增量迁移登记';

CREATE TABLE IF NOT EXISTS jxc_catalog_guard (
  id INT NOT NULL COMMENT '固定为 1：单店目录写操作串行化行',
  PRIMARY KEY (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '目录写操作串行锁';

INSERT INTO jxc_catalog_guard (id) VALUES (1)
ON DUPLICATE KEY UPDATE id = id;

SET @has_jxc_version := (
  SELECT COUNT(*) FROM information_schema.columns
  WHERE table_schema = DATABASE() AND table_name = 'litemall_goods' AND column_name = 'jxc_version'
);
SET @ddl := IF(@has_jxc_version = 0,
  'ALTER TABLE litemall_goods ADD COLUMN jxc_version INT NOT NULL DEFAULT 0 COMMENT ''商品聚合版本，仅自定义 mapper 读写''',
  'SELECT ''jxc_version already exists'' AS skipped');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

INSERT INTO jxc_schema_migration (version, applied_at, note)
SELECT 'V001', NOW(), '分类目录 guard 锁与商品聚合版本列'
FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM jxc_schema_migration WHERE version = 'V001');
