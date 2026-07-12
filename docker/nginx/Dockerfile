# 前端静态站点镜像：把 vue3 构建产物打进 nginx，配置见同目录 nginx.conf
# 构建前置：仓库根执行 scripts/build-web.sh —— 它会导出 vue3/dist 到本目录 dist/
FROM nginx:1.27-alpine

# tzdata 对齐后端日志；openssl 用于 TLS 启动引导（缺证书时自签兜底）
RUN apk add --no-cache tzdata openssl && \
    cp /usr/share/zoneinfo/Asia/Shanghai /etc/localtime && \
    echo "Asia/Shanghai" > /etc/timezone

COPY nginx.conf /etc/nginx/nginx.conf
COPY app-locations.inc /etc/nginx/conf.d/app-locations.inc

# 默认占位：http-body.inc 由 10-tls-bootstrap.sh 在每次启动时重写；
# 这里先建好，保证镜像内手工执行 nginx -t 不会因 include 缺失而报错。
RUN echo "include /etc/nginx/conf.d/app-locations.inc;" > /etc/nginx/conf.d/http-body.inc

COPY docker-entrypoint.d/10-tls-bootstrap.sh /docker-entrypoint.d/10-tls-bootstrap.sh
RUN chmod +x /docker-entrypoint.d/10-tls-bootstrap.sh

COPY dist /usr/share/nginx/html

EXPOSE 80 443