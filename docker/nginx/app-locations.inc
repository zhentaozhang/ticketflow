# 80/443 两个 server 共用的站点路由（nginx.conf 里 include 两次）
# 注意：这个文件被 include 在 server 块内，只能放 location / add_header 这类 server 级指令。

# 基础安全响应头。未启用 TLS 时不要加 HSTS（否则会把 http 访问锁死，见 nginx.conf）
add_header X-Content-Type-Options nosniff always;
add_header X-Frame-Options SAMEORIGIN always;
add_header Referrer-Policy no-referrer-when-downgrade always;

# 前端构建产物带 hash，可长缓存；index.html 必须每次回源校验
location /assets/ {
    expires 30d;
    add_header Cache-Control "public, immutable";
    try_files $uri =404;
}

# 网关反向代理：前端 axios baseURL=/api，这里剥掉前缀再转发（与 vite dev 的 rewrite 一致）
location /api/ {
    proxy_pass         http://ticketflow_gateway/;
    proxy_http_version 1.1;
    proxy_set_header   Host              $host;
    proxy_set_header   X-Real-IP         $remote_addr;
    proxy_set_header   X-Forwarded-For   $proxy_add_x_forwarded_for;
    proxy_set_header   X-Forwarded-Proto $scheme;
    proxy_set_header   Connection        "";
    # 网关侧限流/排队会拉长响应，超时给足；但仍需有上限避免连接堆积
    proxy_connect_timeout 5s;
    proxy_send_timeout    60s;
    proxy_read_timeout    60s;
    proxy_buffering       on;
}

# 支付渠道回调直连网关（不经过 /api 前缀重写，Alipay/微信配的是完整路径）
location /ticketflow/ {
    proxy_pass         http://ticketflow_gateway;
    proxy_http_version 1.1;
    proxy_set_header   Host              $host;
    proxy_set_header   X-Real-IP         $remote_addr;
    proxy_set_header   X-Forwarded-For   $proxy_add_x_forwarded_for;
    proxy_set_header   X-Forwarded-Proto $scheme;
    proxy_set_header   Connection        "";
    proxy_read_timeout 60s;
}

# SPA 前端路由：找不到文件回落到 index.html
location / {
    try_files $uri $uri/ /index.html;
}