-- M1 地址簿地图选址：litemall_address 增加可空的地点名称、地图地址与 GCJ-02 坐标
--
-- 目的（设计稿 docs/superpowers/specs/2026-11-03-address-entry-design.md §4.4）：
--   1. 支持微信地图选址（wx.chooseLocation）保存的地点名称、地图地址与坐标；
--   2. 全部可空：历史地址与纯手填地址 4 字段为 NULL = 「未选地图点」，现有功能不受影响；
--   3. 坐标只是数据，本切片不做区县/服务范围校验（配送结算校验属 R04）。
--
-- 注意：ALTER 语句不可重复执行（MySQL 5.7 不支持 ADD COLUMN IF NOT EXISTS）。
--
-- 应用（只执行一次）：
--   docker exec -i jxc-mysql-local mysql --default-character-set=utf8mb4 \
--     -ulitemall -plitemall123456 litemall < server/litemall-db/sql/jxc/V007__address_location.sql
--
-- 回退：
--   ALTER TABLE litemall_address
--     DROP COLUMN location_name, DROP COLUMN location_address,
--     DROP COLUMN latitude, DROP COLUMN longitude;
--   （先停止会写这些列的新代码再回退。）

ALTER TABLE litemall_address
    ADD COLUMN location_name    VARCHAR(127)  NULL COMMENT '地图地点名称（POI 名）',
    ADD COLUMN location_address VARCHAR(255)  NULL COMMENT '地图返回的地址',
    ADD COLUMN latitude         DECIMAL(9, 6) NULL COMMENT 'gcj02 纬度',
    ADD COLUMN longitude        DECIMAL(9, 6) NULL COMMENT 'gcj02 经度';

INSERT IGNORE INTO jxc_schema_migration (version, applied_at, note)
VALUES ('V007', NOW(), '地址簿地图选点列：location_name/location_address/latitude/longitude');
