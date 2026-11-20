# 津乡厨后端镜像（微信云托管）
#
# 说明：
# 1. 构建商家后台后，先用 Maven 生成可执行 JAR。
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

# 商品图片由运行环境的持久化目录或对象存储提供。
RUN mkdir -p /app/storage

EXPOSE 18080

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar --spring.profiles.active=db,core,admin,wx,cloud --server.port=${PORT}"]
