#!/bin/bash
# 本地隔离库初始化：上游三份 SQL 需按 建库 -> 建表 -> 灌数据 顺序执行，
# 且 table/data 两份没有 USE 语句，必须显式指定数据库。
set -e

SRC=/sql-source
PW="$MYSQL_ROOT_PASSWORD"

echo "[init] 01 schema（建库、建账号）"
mysql -uroot -p"$PW" --default-character-set=utf8mb4 < "$SRC/litemall_schema.sql"

echo "[init] 02 table（建表）"
mysql -uroot -p"$PW" --default-character-set=utf8mb4 litemall < "$SRC/litemall_table.sql"

echo "[init] 03 data（演示数据）"
mysql -uroot -p"$PW" --default-character-set=utf8mb4 litemall < "$SRC/litemall_data.sql"

echo "[init] done"
