# 津乡厨微信点单

- `miniprogram/` 包含顾客下单小程序。进入目录运行 `npm ci`，在微信开发者工具打开该目录并执行「构建 npm」。从仓库根目录运行 `node --test miniprogram/tests/*.test.cjs` 和 `node scripts/dev/check-miniprogram.js`。
- `server/litemall-admin/` 包含商家后台。运行 `npm ci` 后使用 `npm run dev` 或 `npm run build`。
- `server/` 包含 Java 25 后端、数据库脚本和容器入口。先构建商家前端，再从仓库根目录运行 `mvn -f server/pom.xml -pl litemall-all -am package`。可执行 JAR 位于 `server/litemall-all/target/`。

本地数据库可在 `infra/local/` 配置 `MYSQL_ROOT_PASSWORD` 后通过 Docker Compose 启动。基础库初始化完成后，按版本顺序应用 `server/litemall-db/sql/jxc/` 的迁移。运行后端时指定 `db,core,admin,wx,local` profiles。微信用户登录后默认享受会员价。

正式环境使用独立数据库凭据和 `JXC_WX_JWT_SECRET`（至少 32 字节随机数据经 Base64 编码）。用 `LITEMALL_WX_APP_SECRET` 注入微信应用密钥。商品图在部署环境通过持久化目录或对象存储提供。

双门店上线前应用 V018。通过 JXC_PRINT_FEIE_HAIBIN_SN 配置海滨店打印机，完成打印验证后使用 JXC_STORE_HAIBIN_ENABLED 开启接单。两店按收货地址的地图选点判断配送范围，覆盖宝平、钰华和海滨街道。
