# 津乡厨后端镜像（微信云托管）
#
# 说明：
# 1. 本镜像只负责运行，不在这里跑 Maven 构建——本机对 Docker Hub 拉取大镜像不稳定，
#    统一用 scripts/deploy/Build-BackendImage.ps1 先在本地打好 jar 再构建镜像。
# 2. 云托管侧监听端口取环境变量 PORT（默认 18080），必须绑定 0.0.0.0。
# 3. 启动 profile 为 db,core,admin,wx,cloud，数据库连接全部来自环境变量，
#    不要把口令写进镜像或仓库。
FROM eclipse-temurin:25-jre

ENV TZ=Asia/Shanghai \
    LANG=C.UTF-8 \
    PORT=18080 \
    LITEMALL_WX_APIHOSTURL=https://api2.weixin.qq.com \
    JAVA_OPTS="-XX:MaxRAMPercentage=70 -Djava.awt.headless=true -Dfile.encoding=UTF-8"

WORKDIR /app

# 只拷贝可执行 jar，运行时不带源码与构建产物
COPY litemall-all/target/litemall-all-0.1.0-exec.jar /app/app.jar

# 商品图片：litemall.storage.local.storagePath=storage 相对 WORKDIR，落到 /app/storage。
# 容器无状态，运行期新上传的图片发版即丢；正式运营前需切对象存储。
COPY storage /app/storage

EXPOSE 18080

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar --spring.profiles.active=db,core,admin,wx,cloud --server.port=${PORT}"]
