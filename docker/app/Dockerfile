# =============================================================================
# TicketFlow 应用服务统一运行镜像
#
# 所有后端服务共用本 Dockerfile，通过 build args 区分：
#   SVC   —— 服务名（决定拷贝 docker/app/jars/<SVC>/app.jar）
#   PORT  —— 容器内暴露端口（仅文档用途；端口映射由 compose ports 决定）
#
# 构建方式：宿主机先 `mvn package`，由 docker/build.sh 暂存 fat-jar，
#           并在暂存阶段把 ShardingSphere 配置 127.0.0.1:3306 -> mysql:3306。
#
# 基础镜像：官方 temurin JRE（Debian jammy）。如需离线/受限网络环境，
#           可用 --build-arg BASE_IMAGE=<本地已有镜像> 覆盖。
# =============================================================================
ARG BASE_IMAGE=eclipse-temurin:25-jre-jammy
FROM ${BASE_IMAGE}

ARG SVC
ARG PORT
# 镜像可追溯：构建时由 docker/build.sh 传入当前 commit（--build-arg GIT_SHA）
ARG GIT_SHA=unknown
# 仓库地址不在 Dockerfile 里写死：CI 传入 github.server_url/github.repository，
# 本地构建可省略（镜像就只带 revision，不指向某个具体 Git 托管地址）
ARG SOURCE_URL=

LABEL org.opencontainers.image.revision=${GIT_SHA} \
      org.opencontainers.image.title="ticketflow-${SVC}" \
      org.opencontainers.image.source=${SOURCE_URL}

# curl：供 compose healthcheck 使用；同时创建非 root 运行用户。
# apt-get upgrade：基础镜像 eclipse-temurin:<ver>-jre-jammy 自带的 OS 包会落后于安全更新
# （v0.9.0 的镜像扫描命中 glibc CVE-2026-136270），升级一次即可消掉这一档，不需要换基础镜像。
RUN apt-get -o Acquire::Retries=3 update \
    && apt-get -o Acquire::Retries=3 upgrade -y \
    && apt-get -o Acquire::Retries=3 install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd -g 1000 app \
    && useradd -m -u 1000 -g app app

ENV TZ=Asia/Shanghai \
    APP_PORT=${PORT} \
    JAVA_OPTS="-Xms192m -Xmx384m" \
    NACOS_DISCOVERY_IP=""

WORKDIR /app
COPY docker/app/jars/${SVC}/app.jar /app/app.jar
COPY docker/app/entrypoint.sh /usr/local/bin/entrypoint.sh
RUN chmod +x /usr/local/bin/entrypoint.sh \
    && mkdir -p /app/logs \
    && chown -R app:app /app

USER app
EXPOSE ${APP_PORT}
ENTRYPOINT ["/usr/local/bin/entrypoint.sh"]
