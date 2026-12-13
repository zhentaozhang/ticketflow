<div align="center">
  <img src="vue3/src/assets/login/logo.webp" width="200" alt="TicketFlow Logo">
  <h1>TicketFlow</h1>
  <p><strong>高并发在线票务交易平台</strong></p>

  <p>
    <a href="#功能概览">功能概览</a> |
    <a href="#架构">架构</a> |
    <a href="#压测基准">压测基准</a> |
    <a href="#快速开始">快速开始</a> |
    <a href="#构建与验证">构建与验证</a>
  </p>

  <p>
    <img src="https://img.shields.io/badge/Java-25-ED8B00?logo=openjdk&style=flat-square" alt="Java 25">
    <img src="https://img.shields.io/badge/Spring_Boot-3.5-6DB33F?logo=springboot&style=flat-square" alt="Spring Boot 3.5">
    <img src="https://img.shields.io/badge/Vue-3.5-4FC08D?logo=vue.js&style=flat-square" alt="Vue 3.5">
    <img src="https://img.shields.io/badge/MySQL-8.0-4479A1?logo=mysql&style=flat-square" alt="MySQL 8.0">
    <!-- 相对路径：fork / 改名后徽章不会指向原作者仓库 -->
    <img src="../../actions/workflows/ci.yml/badge.svg" alt="CI">
  </p>
</div>

## 项目简介

TicketFlow 是一个面向演唱会、体育赛事等热点场景的票务交易平台。
后端以 Spring Boot 3.5、Spring Cloud Alibaba 和 Java 25 为基础拆分为网关、节目、订单、用户、基础数据、消息和支付七个服务；前端使用 Vue 3。

项目围绕开票瞬间的库存一致性、突发流量削峰、分库分表和运行可观测性展开，服务按职责拆分并保持独立部署能力。

## 功能概览

- **购票主链路**：节目和座位查询、库存预扣、异步落单、延迟关单、支付回调、库存回补。
- **V1 / V2 下单策略**：V1 在分布式锁内同步落库；V2 使用 Lua 原子扣减库存后由 Kafka 异步落库。V2 是前端默认策略。
- **分库分表**：订单库按基因分片，降低单表和单库容量压力。`user_id` 和 `order_number` 两个常用查询维度可直接路由到同一分片。
- **缓存**：Caffeine 本地缓存、Redis 共享缓存、MySQL 数据源三层配合。Redis Stream 同步失效，SingleFlight 合并并发请求，布隆过滤器拦截明显不存在的查询。
- **搜索降级**：Elasticsearch 用于检索加速；ES 未启用或访问异常时自动回退到数据库查询。
- **限流和背压**：网关同时使用 Redis 全局令牌桶和单实例 Semaphore，并发超过配额时在入口侧触发限流，减少下游资源被持续压满的风险。
- **分布式锁**：统一封装可重入锁、公平锁和读写锁，并保证加锁先于事务、解锁晚于事务提交。
- **支付与对账**：支付服务只接受订单服务的内部调用；支付宝回调进入订单服务，再由支付回调和定时对账任务处理。
- **可观测性**：Prometheus 指标、Grafana 看板、Jaeger 链路、Loki 日志、告警规则和 `tfctl` 运维子命令。

### 已实现、暂未接入前端

- 管理端节目维护：`/program/admin/**`，受 `TICKETFLOW_ADMIN_TOKEN` 保护；没有管理端页面，令牌为空时网关返回 404。
- 退票申请与审核：`/order/refund/**`，后端状态机已就绪，前端暂无入口。
- 电子票查询与核销：`/order/ticket/**`，后端已就绪，前端票夹暂无入口。

## 架构

```text
Vue 3
  └─ Nginx ── Gateway :6085
               ├─ Program :6086   节目、票档、座位、缓存、Lua 扣减、搜索
               ├─ Order :8081     下单消费、分片、关单、支付回调、对账
               ├─ User :6082      登录、会话、观演人、验证码
               ├─ Base Data :6083 行政区划、渠道配置
               ├─ Customize :6084  消息记录、重投、对账
               └─ Pay :6087       支付、退款（仅内部调用）

中间件：
MySQL 8 · Redis 7 + Redisson · Kafka 3.6 · Elasticsearch 8.11 · Nacos 2.4
```

### V2 下单链路

```text
请求
  → 网关校验、限流、注入内部令牌
  → Program 组合校验和缓存预热
  → Lua 原子扣减座位和余票
  → 发 Kafka 创建订单消息
  → Order Consumer 生成雪花订单号并落分片库
  → Redisson 延迟队列到期关单
  → 未关订单兜底任务回补座位和余票
```

这里刻意把 Redis 原子扣减、消息投递和数据库落库拆开：

- 锁内只执行一次 Lua，数据库查询和下游 RPC 都放到锁外。
- Kafka 消费并发配置为 48；订单服务 Hikari 最大连接数为 50，供 48 个消费线程覆盖并处理连接池余量。
- 正常关单走两分钟延迟队列，兜底任务处理进程重启、消息丢失等异常路径。
- 请求返回受理状态后，数据库落单仍可能处于异步阶段；消费者幂等、待处理列表和对账任务共同负责收敛状态。

### 分片与支付边界

订单号低位携带用户 ID 基因。用户查询和订单详情查询会落到相同分片，避免跨库广播。
物理库为 2 个，订单主表、购票人关联表和关联记录表共同参与分片，多个相关表仍可在同一物理库内完成本地事务。

支付服务不对网关暴露路由。支付宝回调和退款能力通过订单服务内部调用，网关只保留票务业务入口。

## 压测基准

压测脚本位于 `loadtest/k6/`，使用 k6 constant-arrival-rate 场景。
以下结果来自本地单机环境，压测机和被测服务运行在同一台机器上，可用于观察相对趋势；线上容量需结合部署拓扑和硬件重新验证。

### 稳态基准

| 场景 | 到达率 | 请求数 | 成功率 | HTTP p95 |
|:---|---:|---:|---:|---:|
| 详情 + 下单基准，缓存预热后 | 约 17 次/秒 | 1,340 次 | 100% | 21.24 ms |
| 详情 + 下单基准，缓存预热后 | 约 17 次/秒 | 1,311 次 | 654/655 下单成功 | 37.71 ms |
| steady，20 并发，10 分钟 | 约 20 次/秒 | 11,784 次 | 10,457 业务成功 | 45.17 ms |

`steady` 的历史运行包含长时间扣减、落库和消费延迟叠加过程，单次成功率不能直接作为稳定性 SLO。

### 容量与突发

| 场景 | 设置 | 业务成功率 |
|:---|:---|---:|
| Capacity | 500 次/秒，30 秒 | 14,832/14,832 |
| Capacity | 1,000 次/秒，30 秒 | 22,850/22,850 |
| Capacity | 1,000 次/秒，重复运行 | 26,179/27,443 |
| Capacity | 2,000 次/秒，30 秒 | 21,933/21,933 |
| Capacity | 3,000 次/秒，30 秒 | 21,789/22,004 |
| Big pulse | 2,000 个 VU | 1,969/2,005 |
| Big pulse | 3,000 个 VU | 2,842/3,005 |
| Big pulse | 5,000 个 VU | 3,008/5,005 |

本地环境的主要瓶颈会随机器负载、Docker 资源、虚拟线程、连接数和消费延迟变化。运行脚本时应先重置库存和数据库状态，再对比相同配置；不建议直接将上述数字理解为固定吞吐上限。

复现实例：

```bash
# 容量压测：固定到达率
RATE=1000 DURATION=30s RUN_TAG=1000 k6 run loadtest/k6/capacity.js

# 大突发：逐步释放 TCP 连接
VUS=3000 RUN_TAG=3000 k6 run loadtest/k6/pulse_big.js

# 10 分钟稳态
k6 run loadtest/k6/steady.js

# 查看环境和结果的辅助脚本
python3 loadtest/run/analyze_metrics.py 1000
```

压测脚本、用户池、容器编排和结果分析脚本均保留在仓库中。

## 快速开始

### 环境

| 工具 | 推荐版本 |
|:---|:---|
| JDK | 25 |
| Maven | 3.8+ |
| Node.js | 20 |
| pnpm | 10 |
| Docker Compose | 最新稳定版 |

启动前端、后端和中间件：

```bash
# 一键启动完整环境
make up
make ps

# 查看指定服务日志
make logs SVC=program

# 停止容器并保留数据卷
make down

# 项目未上线：删掉本地数据卷，按 sql/cloud 当前 DDL 重新初始化
make db-reset
```

只启动中间件时：

```bash
docker compose -f docker/docker-compose.yml up -d mysql redis kafka nacos
```

开发时可直接在 IDE 中启动各个 `*Application`。本地配置默认连接 `127.0.0.1`；容器启动时由环境变量覆盖为 Compose 服务名。

前端：

```bash
cd vue3
pnpm install --frozen-lockfile
pnpm dev
```

前端默认地址 `http://localhost:5173`，网关地址 `http://localhost:6085`。

整套服务启动后可跑一次最小联调冒烟（需先以 `ALWAYS_VERIFY_CAPTCHA=0` 启动 user-service）：

```bash
make smoke
```

### 外部部署

本地 Compose 使用方便的默认口令，不适合直接暴露到公网。

```bash
scripts/gen-env.sh
vi docker/.env
scripts/deploy-one-server.sh --with-web
```

部署脚本会生成随机内部令牌、会话密钥和数据库口令。上线前至少需要：

- 把真实域名或公网 IP 写入 `PUBLIC_BASE_URL` 和 `PUBLIC_WEB_URL`。
- 使用强 Redis 和 MySQL 密码。
- 放置正式 TLS 证书到 `docker/nginx/certs/`。
- 把网关收敛到内网，只对外保留前端和支付回调需要的入口。
- 定期运行 `scripts/backup-mysql.sh`。

接口文档默认关闭。只有排查需要时再设置 `API_DOCS_ENABLED=true`。

## 主要目录

```text
ticketflow/
├── ticketflow-server/                 七个后端服务
├── ticketflow-server-client/          Feign 客户端、DTO、VO 和服务契约
├── ticketflow-common/                 常量、异常、工具和公共模型
├── ticketflow-*framework/             Redis、Redisson、ES、分片、验证码等基础能力
├── vue3/                              Vue 3 前端
├── docker/                            Compose、应用镜像和基础设施配置
├── sql/cloud/                         建库、建表（DDL）与最小字典数据 seed/
├── scripts/                           构建、部署、备份和安全扫描
├── tools/tfctl/                       diag、lag、deps 运维命令
├── loadtest/k6/                       k6 压测脚本（本地工具，默认不入库）
└── config/                            Checkstyle 和 SpotBugs 规则
```

## 技术栈

| 层 | 选型 |
|:---|:---|
| 后端 | Java 25、Spring Boot 3.5、Spring Cloud 2025、Spring Cloud Alibaba 2025 |
| 数据 | MySQL 8、MyBatis-Plus、ShardingSphere-JDBC |
| 缓存和消息 | Redis 7、Redisson、Caffeine、Kafka 3.6、Redis Stream |
| 搜索和可观测 | Elasticsearch 8.11、Prometheus、Grafana、Jaeger、Loki |
| 支付 | 支付宝 SDK |
| 前端 | Vue 3.5、TypeScript、Vite 6、Pinia、Element Plus |
| 测试和门禁 | JUnit 5、Mockito、Testcontainers、Checkstyle、SpotBugs、JaCoCo |

具体版本以根 `pom.xml`、各模块 POM 和 `vue3/package.json` 为准。

## 构建与验证

```bash
# 后端打包
mvn -B -DskipTests -T 4 package

# 单元测试和静态门禁
mvn -B test
mvn -B checkstyle:check
mvn -B -DskipTests compile spotbugs:check

# Order / Program 集成测试，需要 Docker
mvn -B verify \
  -pl ticketflow-server/ticketflow-order-service,ticketflow-server/ticketflow-program-service \
  -am

# 前端
cd vue3
pnpm install --frozen-lockfile
pnpm run typecheck
pnpm run build
```

CI 包含后端门禁、Order 和 Program 的 Testcontainers 集成测试、Docker 镜像构建以及前端类型检查和构建。
