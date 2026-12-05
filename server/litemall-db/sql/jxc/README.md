# 增量迁移说明（jxc）

本目录存放本项目对上游 litemall 的**增量**迁移，上游 `litemall-db/sql/litemall_table.sql` 与 `litemall_data.sql` 保持原样不动。迁移不由程序自动执行，需按下文手动应用，并记录到 `jxc_schema_migration`。

## V001__catalog_guard_version.sql

| 对象 | 用途 |
| --- | --- |
| `jxc_schema_migration` | 增量迁移登记表，本次登记 `V001` |
| `jxc_catalog_guard` | 目录写操作串行锁，固定一行 `id=1`，分类新增/改名/删除与商品分类绑定都先 `SELECT ... FOR UPDATE` |
| `litemall_goods.jxc_version` | 商品聚合版本列，仅由 `JxcCatalogMapper` 读写，生成的实体与 Mapper 不感知此列 |

为什么用 guard 行锁：分类是逻辑删除，`(name, deleted)` 唯一键在同名分类第二次删除时会冲突，因此不加数据库唯一键，改用单行锁把分类写操作串行化（见商品契约 v0.2 第 2.2、5 节）。不同应用实例共用同一数据库行锁，不依赖 JVM 内锁。

应用方式（本地隔离库，仅在 `127.0.0.1:13306`）：

```bash
docker exec -i jxc-mysql-local mysql -ulitemall -plitemall123456 litemall < server/litemall-db/sql/jxc/V001__catalog_guard_version.sql
```

验证：

```bash
docker exec jxc-mysql-local mysql -ulitemall -plitemall123456 litemall -e \
  "show tables like 'jxc%'; select * from jxc_schema_migration; show columns from litemall_goods like 'jxc_version';"
```

本文件可重复执行：建表带 `IF NOT EXISTS`，`jxc_version` 通过 `information_schema` 判断后再 `ALTER`。

## V003__member_profile.sql

| 对象 | 用途 |
| --- | --- |
| `jxc_member_profile` | 会员资料，主键即 `litemall_user.id`；状态 NORMAL/ACTIVE/DISABLED/EXPIRED |
| `jxc_member_shared_code` | 固定共享激活码（默认 `JXC1001`），只由服务端读取，不经接口输出 |
| `jxc_member_audit` | 开通/停用/恢复/修改审计，`(user_id, request_id)` 唯一用于幂等；不记录激活码明文 |

V002 预留给 C4 的媒体引用迁移（`V002__media_reference.sql`），先做 C5 时编号不连续属预期。

应用方式同上：`docker exec -i jxc-mysql-local mysql --default-character-set=utf8mb4 -ulitemall -plitemall123456 litemall < server/litemall-db/sql/jxc/V003__member_profile.sql`。

## 回退顺序

1. 先停止会写这些对象的新代码（回滚到未使用 guard/版本的提交），确认没有实例仍在运行。
2. 再评估是否去掉对象：`DROP TABLE jxc_catalog_guard;`、`ALTER TABLE litemall_goods DROP COLUMN jxc_version;`。
3. 不要在旧代码仍在运行时删除列；也不要为了通过校验脚本而重导入上游源码。

## 口径差异（已记录）

- 商品契约第 2.1 节写“`sortOrder` 0～999”，但上游 `litemall_category.sort_order` 实际是 `tinyint(3)` 有符号列（上限 127），且生成实体字段为 `Byte`。本切片按 `0～127` 校验、默认 100，不手改生成实体；若以后确需 0～999，需先把列改为 `SMALLINT` 并同步实体与 DTO，属独立迁移，不在 V001 内偷偷放宽。
- 本迁移不新增 `member_price` 列：会员价按普通价 ×0.88 只读派生，旧 v0.1 的手填会员价与 `member_price` 迁移已作废。


## V010__wechat_pay_refund.sql

支付流水记录通道及微信交易号，订单保存自动退款截止与待审核标志，退款记录保存可见原因。部署时先核对 `jxc_schema_migration`，仅对未应用 V010 的库执行一次。已有模拟流水自动归类 `MOCK`。云端凭据与联调流程见 [微信支付](../../../../docs/setup/integrations/wxpay-adapter.md)。

## V011__feie_print_tracking.sql

在 jxc_outbox_task 保存飞鹅平台订单号，增加出单查询索引。部署前查 jxc_schema_migration，未应用 V011 的目标库执行一次。历史模拟任务保留已有结果。

## V012__wx_customer_session.sql

新增顾客登录会话表，登记会话 ID、用户 ID 和过期时间。先查迁移版本，对缺少 V012 的目标库执行一次。登录会话有效期两小时，顾客退出后即删除当前会话。多实例共享该表和同一环境的签名密钥，详见[部署说明](../../../../docs/deploy/runbook-cloudrun.md#4-云托管环境变量只在首次或变更时配)。

## V013__daily_pickup_code.sql

新增自取订单号码和门店日流水，以北京时间日期作为流水主键。每个自然日使用 0001 至 9999，号码前两位取当月日号。旧履约的原号码继续用于查看和补打，当天旧号码与新号冲突时跳过已占号码。先在目标库应用 V013，再启用新版后端。订单和小票均以已保存的号码为准。

## V017__receipt_template.sql

按 pickup 和 delivery 保存 58 mm 飞鹅小票模板。V017 可重复执行，应先迁移再发版。未保存模板时使用后端默认票面。
