#!/bin/sh
# TLS 启动引导：保证证书一定存在，再决定 http 是否强制跳转。
#
# 为什么需要它：nginx 在配置里引用了 ssl_certificate，只要文件缺失就直接启动失败，
# 于是「没有证书」会变成「整站打不开」。这里在 nginx 启动前补一张自签证书兜底，
# 并把「用自签」这件事显式打出来，避免部署到线上还以为是真证书。
#
# 正式环境：把 fullchain.pem / privkey.pem 放进 docker/nginx/certs/ 挂载进来即可，
# 本脚本检测到可用证书就不会覆盖。
set -eu

CERT_DIR="${CERT_DIR:-/etc/nginx/certs}"
CERT_FILE="${CERT_DIR}/fullchain.pem"
KEY_FILE="${CERT_DIR}/privkey.pem"
COMMON_NAME="${TLS_COMMON_NAME:-localhost}"
TLS_PORT="${TLS_PORT:-443}"
TLS_FORCE_REDIRECT="${TLS_FORCE_REDIRECT:-false}"
BODY_CONF="/etc/nginx/conf.d/http-body.inc"

mkdir -p "${CERT_DIR}"

cert_usable() {
    [ -s "${CERT_FILE}" ] && [ -s "${KEY_FILE}" ] || return 1
    openssl x509 -in "${CERT_FILE}" -noout >/dev/null 2>&1 || return 1
    openssl rsa -in "${KEY_FILE}" -check -noout >/dev/null 2>&1 || \
        openssl pkey -in "${KEY_FILE}" -noout >/dev/null 2>&1 || return 1
    return 0
}

if cert_usable; then
    SUBJECT="$(openssl x509 -in "${CERT_FILE}" -noout -subject 2>/dev/null | sed 's/^subject=//')"
    echo "[tls] 使用挂载证书：${CERT_FILE}（${SUBJECT}）"
else
    echo "[tls] 警告：${CERT_DIR} 下没有可用的证书，生成自签证书兜底。"
    echo "[tls] 警告：自签证书只适合内网自测，浏览器会告警，支付回调也会校验失败。"
    echo "[tls] 警告：正式部署请挂载 fullchain.pem + privkey.pem 到 ${CERT_DIR}。"
    openssl req -x509 -nodes -newkey rsa:2048 -days 365 \
        -keyout "${KEY_FILE}" -out "${CERT_FILE}" \
        -subj "/CN=${COMMON_NAME}" \
        -addext "subjectAltName=DNS:${COMMON_NAME},DNS:localhost,IP:127.0.0.1" >/dev/null 2>&1
    chmod 600 "${KEY_FILE}"
fi

# 生成 80 端口的路由片段。注意不能写成 server 级 return——那会在 location 匹配前
# 就短路，把 /healthz 一起 301 掉，compose healthcheck 会一直失败。
if [ "${TLS_FORCE_REDIRECT}" = "true" ]; then
    if [ "${TLS_PORT}" = "443" ]; then
        echo 'location / { return 301 https://$host$request_uri; }' > "${BODY_CONF}"
    else
        echo "location / { return 301 https://\$host:${TLS_PORT}\$request_uri; }" > "${BODY_CONF}"
    fi
    echo "[tls] http 已开启强制跳转 -> https://<host>:${TLS_PORT}（/healthz 仍直连）"
else
    echo "include /etc/nginx/conf.d/app-locations.inc;" > "${BODY_CONF}"
    echo "[tls] http 保持直连（TLS_FORCE_REDIRECT=false），https 在 ${TLS_PORT} 端口可用"
fi