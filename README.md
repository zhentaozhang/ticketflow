<div align="center">
  <h1>TicketFlow</h1>
  <p><strong>高并发在线票务交易后端平台</strong></p>

  <p>
    <a href="#项目简介">项目简介</a> |
    <a href="#系统架构">系统架构</a> |
    <a href="#核心链路">核心链路</a> |
    <a href="#快速开始">快速开始</a> |
    <a href="#构建与验证">构建与验证</a>
  </p>

  <p>
    <img src="https://img.shields.io/badge/Java-25-ED8B00?logo=openjdk&style=flat-square" alt="Java 25">
    <img src="https://img.shields.io/badge/Spring_Boot-3.5-6DB33F?logo=springboot&style=flat-square" alt="Spring Boot 3.5">
    <img src="https://img.shields.io/badge/MySQL-8.0-4479A1?logo=mysql&style=flat-square" alt="MySQL 8.0">
    <img src="https://img.shields.io/badge/Redis-7-DC382D?logo=redis&style=flat-square" alt="Redis 7">
    <img src="https://img.shields.io/badge/Kafka-3.6-231F20?logo=apachekafka&style=flat-square" alt="Kafka 3.6">
    <img src="../../actions/workflows/ci.yml/badge.svg" alt="CI">
  </p>
</div>

## 项目简介

TicketFlow 是一个面向演唱会、体育赛事等热点场景的票务交易后端平台，覆盖节目与座位管理、库存预扣、异步建单、支付与退款、候补购票、暗池回流、虚拟排队、对账补偿和运行可观测性。

系统以 Java 25、Spring Boot 3.5、Spring Cloud Alibaba 为基础，按职责拆分为网关、用户、节目、订单、支付五个服务，通过 Redis 位图与 Lua 脚本保证座位和余票的原子一致性，通过 Kafka 将建单写路径异步化，通过 ShardingSphere 完成订单、节目、用户和支付数据的基因分片。

## 系统架构

![TicketFlow 后端系统架构](assets/architecture.svg)

服务职责：

| 服务 | 默认端口 | 对外暴露 | 职责 |
|---|---:|:---:|---|
| `gateway-service` | 6085 | 是 | 唯一 HTTP 入口：路由转发、渠道与登录态校验、身份头注入/剥离、全局与路由限流、管理端与内部接口隔离、准入通行证校验、指标与链路追踪 |
| `user-service` | 6082 | 否 | 登录注册、会话与 token 签发、密码与验证码、渠道配置查询、常用观演人管理、实名认证 |
| `program-service` | 6086 | 否 | 节目/分类/演出时间/票档/座位管理、座位位图与库存、V2 下单校验与 Lua 扣减、候补暗池撮合与回流、虚拟排队室、ES 搜索索引 |
| `order-service` | 8081 | 否 | 订单受理与异步建单、分片落库、支付回调、延迟关单、退款申请与结算、候补订单、对账补偿、出票与核销 |
| `pay-service` | 6087 | 否 | 支付与退款渠道适配、账单/退款单持久化、渠道状态核对，仅由订单服务通过 Feign 调用 |

基础设施：

- **MySQL 8**：业务主存储，按服务分库分表。
- **Redis 7 + Redisson**：座位位图、库存与限购缓存、会话、幂等键、分布式锁、延迟队列、Redis Stream 缓存失效通知。
- **Kafka 3.6**：创建订单消息与库存投影事件，支持批量监听和批量提交 offset。
- **Nacos 2.4**：服务注册发现。
- **Elasticsearch**：节目搜索与列表加速，异常时回退数据库查询。
- **Prometheus / Grafana / Jaeger / Loki**：指标、看板、链路与日志。

## 核心链路

### 节目、座位与库存

- 节目、分类、演出时间、票档、座位等元数据落 MySQL，并通过 Caffeine 与 Redis 两级缓存加速访问；Redis Stream 推送缓存失效事件，避免本地缓存与共享缓存长期不一致。
- 座位状态以 Redis 位图为权威：`seat_avail_bm`（可售）、`seat_sold_bm`（已售）、`seat_topo`（静态拓扑描述）和 `seat_dense_index`（座位 ID 到密集下标映射），配合座位版本号支持增量刷新。
- 下单锁座、自动配座、支付/取消/退款回写、暗池撮合均通过 Lua 脚本原子执行，保证同一座位不会被并发重复占用，余票与座位状态保持守恒。
- 座位拓扑与票档余票由 `InventoryService`、`InventoryBatchProjector` 异步投影回 MySQL；`OrderLockRecord` 记录每笔订单的锁座状态迁移，重复事件按状态机幂等处理。
- 节目搜索由 Elasticsearch 提供，`SearchIndexService` 在管理端写操作后同步索引，失败进入 `SearchIndexRetryTask` 重试；ES 不可用时自动走数据库查询。

### V2 异步下单

![TicketFlow V2 下单流程图](assets/order-flow.svg)

- 订单号由雪花 ID 生成器按用户维度生成，订单号与用户 ID 共享基因位，订单详情、列表和对账查询可直接路由到目标分片。
- 建单失败、超时或反向恢复由 `OrderCompensationService`、`ProgramCacheReverseService` 与对账任务共同收敛；支付、取消、退款通过 `OrderProgramDataResolution.lua` 完成 Redis 位图与库存回写。
- 未支付订单在延迟时间到达后由 Redisson 延迟队列触发关单，`UnpaidOrderCancelTask` 定时补扫漏单和异常路径。
- `ProgramSyncService` 管理库存投影 outbox 的重试、死信与补发；`OrderReconciliationService` 按游标扫描待对账记录并补偿 Redis 与数据库差异。
- 订单状态机集中在 `StateMachine`，支付回调、取消、退款申请、退款完成和出票核销都按显式状态迁移约束执行。

### 虚拟排队室与流量治理

- 网关同时执行单机 Semaphore 并发控制和 Redis 全局/路由令牌桶限流，限流优先于验签与渠道查询；内部服务端口不对外发布，`InternalAccessFilter` 对内部路径统一拦截并注入 `internalToken`。
- 虚拟排队室由节目服务的 `WaitingRoomService` 与 `WaitingRoomPaceScheduler` 实现：`/program/waiting-room/enter` 取号或直通放行，`/program/waiting-room/poll` 查询放行结果，Lua 脚本保证发号、放行与通行证消费的原子性。
- 放行采用 AIMD 节奏控制，根据已受理与已落库的水位差动态调整放行速率，避免受理量超出下游消费能力。
- 开启排队室后，网关 `AdmissionPassFilter` 在下单接口入口校验无状态 HMAC 准入通行证，节目服务在下单时消费通行证（一证一单）；网关与节目服务通过共享 `WAITING_ROOM_PASS_SECRET` 完成签发/验签。
- 订单消费端具备背压控制与批量监听能力，支持按消费压力暂停/恢复拉取。

### 候补订单与暗池

- 候补订单存储于 `d_waitlist_order` 分片表，状态覆盖候补中、已兑现、已过期退回和主动取消；候补队列存放在 Redis ZSet，支持按时间排序。
- 订单取消、退票释放座位时，节目服务通过内部接口把可释放座位写入暗池位图并按延迟队列回流；`DarkPoolService` 使用 `programSeatDarkPoolMatch.lua` 等在窗口内撮合候补订单并原子完成座位归属过户。
- 撮合建单失败或候补失效时，通过 `programSeatDarkPoolRollback.lua`、`programSeatDarkPoolRequeue.lua` 回滚座位或重新入队；`DarkPoolFlushTask` 周期处理到期回流。
- 候补兑现复用订单与支付账单链路，`WaitlistExpireTask` 负责过期候补收敛。

### 支付、退款与对账

- 支付服务不配置网关路由，所有支付、查单、退款、退款状态查询由订单服务通过 Feign 调用；支付宝渠道由 `AlipayStrategyHandler` 适配，账单与退款单按订单号分片存储。
- 支付回调进入订单服务，校验渠道数据后更新订单与账单；退款申请、审核、退款执行、到账确认分别由 `RefundService`、`RefundSettleService`、`RefundCheckTask` 与 `RefundApplyConfirmTask` 处理。
- 支付账单对账 `PayBillReconcileTask`、退款对账 `RefundCheckTask`、支付对账 `PaymentReconciliationTask` 定时核对渠道状态与本地账单，异常状态通过指标与告警暴露。
- 订单对账 `ReconciliationTask` / `OrderReconciliationService` 按物理库与分片表扫描待补偿记录，结合 `OrderProgramRecordHandler`、`SeatHandler`、`TicketRemainNumberHandler` 恢复座位、余票和流水状态；`RecordOrphanScanner` 处理孤儿锁座记录。
- 电子票由 `TicketService` 生成签名票面并支持核销验真，`TicketIssueReconcileTask` 补发漏出票订单。

## 数据与分片设计

- **订单域**：2 库 × 8 表，`d_order`、`d_order_ticket_user`、`d_order_ticket_user_record`、`d_order_refund_apply`、`d_ticket`、`d_waitlist_order` 按 `order_number` / `user_id` / `waitlist_no` 基因分片；`d_order_program`、`d_order_program_sync` 为 2 库 × 2 表。
- **节目域**：2 库 × 2 表，`d_program`、`d_program_group`、`d_program_show_time`、`d_seat`、`d_ticket_category`、`d_program_record_task`、`d_order_lock_record` 按 `id` 或 `program_id` 分片。
- **用户域**：2 库 × 2 表，`d_user`、`d_ticket_user` 按 `id` / `user_id` 分片，`d_user_mobile`、`d_user_email` 按手机号/邮箱哈希分片。
- **支付域**：2 库 × 2 表，`d_pay_bill`、`d_refund_bill` 按 `out_order_no` 分片。
- 分库分表通过 `DatabaseGeneArithmetic` / `TableGeneArithmetic` 按分片键低位比特计算：低位分表，紧邻中位分库；订单号与用户 ID 携带相同基因，保证订单相关查询落到同一物理分片。

## 模块与目录

```text
ticketflow/
├── ticketflow-server/
│   ├── ticketflow-gateway-service/     网关与过滤器链
│   ├── ticketflow-user-service/        用户、会话、观演人
│   ├── ticketflow-program-service/     节目、座位位图、库存、排队室、暗池
│   ├── ticketflow-order-service/       订单、退款、候补、对账、出票
│   ├── ticketflow-pay-service/         支付与退款渠道
│   └── ticketflow-service-parent/      服务公共父 POM
├── ticketflow-contract/                Feign 客户端、DTO、VO、领域契约
├── ticketflow-common/                  常量、枚举、异常、线程上下文、会话/签名工具
├── ticketflow-platform-framework/      网关过滤、Feign、MyBatis-Plus、分片算法、组合校验、指标
├── ticketflow-redis-framework/         Redis 客户端、Stream、Key 管理
├── ticketflow-redisson-framework/      分布式锁、限流、延迟队列、布隆过滤器
├── ticketflow-elasticsearch-framework/ ES 客户端与配置
├── ticketflow-id-generator-framework/  雪花 ID 生成
├── ticketflow-captcha-framework/       图形验证码
├── ticketflow-thread-pool-framework/   上下文透传线程池
├── sql/cloud/                          分库建表 DDL 与最小字典 seed
├── docker/                             Compose、镜像构建与基础设施配置
├── scripts/                            构建、部署、迁移、备份、压测与安全扫描脚本
├── tools/tfctl/                        运维诊断 CLI
└── config/                             Checkstyle / SpotBugs 配置
```

## 技术栈

| 类别 | 选型 |
|---|---|
| 语言与框架 | Java 25、Spring Boot 3.5、Spring Cloud 2025、Spring Cloud Alibaba 2025 |
| 持久化 | MySQL 8、MyBatis-Plus、ShardingSphere-JDBC 5.3 |
| 缓存与协调 | Redis 7、Redisson、Caffeine、Lua、Redis Stream |
| 消息 | Kafka 3.6、Spring Kafka（批量消费、批量提交） |
| 搜索 | Elasticsearch 8.11 |
| 注册与配置 | Nacos 2.4 |
| 网关 | Spring Cloud Gateway（WebFlux） |
| 支付 | 支付宝 SDK |
| 观测 | Micrometer、Prometheus、Grafana、Jaeger、Loki、OpenTelemetry Java Agent（可选） |
| 测试与门禁 | JUnit 5、Mockito、Testcontainers、Checkstyle、SpotBugs、JaCoCo |

具体版本以根 `pom.xml` 与各模块 POM 为准。

## 快速开始

### 环境要求

| 工具 | 版本 |
|---|---|
| JDK | 25 |
| Maven | 3.8+ |
| Docker / Docker Compose | 最新稳定版 |

多 JDK 环境请先设置：

```bash
export JAVA_HOME=$(/usr/libexec/java_home -v 25)
```

### 生成配置并启动

```bash
# 生成 docker/.env（首次使用；包含数据库/Redis/内部令牌/会话/票面/排队室等密钥）
scripts/gen-env.sh

# 打包后端、构建应用镜像并启动整套服务
make up

# 查看服务状态与日志
make ps
make logs SVC=program

# 停止容器（保留数据卷）
make down

# 清空本地数据卷并按 sql/cloud 当前 DDL 重建（项目未上线时使用）
make db-reset
```

默认端口：

| 组件 | 地址 |
|---|---|
| API 网关 | `http://localhost:6085` |
| MySQL | `127.0.0.1:3306` |
| Redis | `127.0.0.1:6379` |
| Kafka（外部监听） | `127.0.0.1:19092` |
| Nacos | `127.0.0.1:8848` |

本地开发可直接在 IDE 启动各服务 `*Application`，默认连接本机中间件；Docker 环境下由 Compose 环境变量覆盖为服务名地址。

可观测组件通过 Compose 的 ops profile 启动，包含 Elasticsearch、Prometheus、Grafana、Jaeger、Loki、Promtail 和 Alertmanager；各服务暴露 `/actuator/health`、`/actuator/info`、`/actuator/prometheus`。

### 外部部署

```bash
scripts/gen-env.sh
vi docker/.env
scripts/deploy-one-server.sh
scripts/backup-mysql.sh
```

部署时请通过环境变量提供真实密钥（至少包括 `INTERNAL_TOKEN`、`SESSION_SIGN_SECRET`、`TICKETFLOW_TICKET_HMAC_SECRET`、`WAITING_ROOM_PASS_SECRET`、`TICKETFLOW_ADMIN_TOKEN`、`MYSQL_PASSWORD`、`REDIS_PASSWORD`）与对外地址。管理端令牌为空时 `/program/admin/**` 与 `/order/refund/audit` 返回 404；接口文档默认关闭，可通过 `API_DOCS_ENABLED` 显式开启。

## 构建与验证

```bash
# 单元测试
make test

# Order / Program 集成测试（Testcontainers，需要 Docker）
make itest

# 本地等价 CI：单测 + 集成测试 + Checkstyle + SpotBugs
make ci

# 静态门禁
make checkstyle
make spotbugs

# 最小联调冒烟（需整套服务已启动，且 ALWAYS_VERIFY_CAPTCHA=0）
make smoke
```

说明：

- `mvn -B verify` 会执行单元测试与 Failsafe 集成测试，Lua 脚本测试走真实 Redis 容器；`make itest` 仅运行订单与节目服务集成测试。
- `BaseCodeContractTest`、`PersistedEnumContractTest`、`LockNameConsistencyTest` 等契约测试约束错误码、落库枚举、Redis key 与锁名一致性。
- `scripts/loadtest/` 提供压测资产（seed/reset/verify SQL、容量探针、落地率探针、资源采样），依赖本地数据库与 Docker 环境。
- `make scan` 使用 Trivy 扫描应用镜像；脚本与扫描配置位于 `scripts/`、`.trivyignore`。

## 运维与一致性检查

```bash
# 链路体检（Prometheus 指标）
make tfctl ARGS=diag

# Kafka 消费积压（建单消费组 + 库存投影消费组）
make tfctl ARGS=lag

# 账实守恒机检（座位位图/DB、余票、锁座归属、支付闭环、候补队列）
make tfctl ARGS="invariants --program-id 4"

# 依赖冲突检查
make tfctl ARGS=deps

# 座位与 Redis 三态一致性只读核对
make consistency ID=4
```

`tfctl` 只依赖 Python 标准库，可通过 `PROM_URL`、`KAFKA_CONTAINER`、`ORDER_GROUP`、`PROJECTION_GROUP`、`MYSQL_CONTAINER`、`REDIS_CONTAINER` 等环境变量覆盖默认连接地址。

## 配置与接口约定

### 主要环境变量

| 变量 | 用途 |
|---|---|
| `MYSQL_HOST` / `MYSQL_PORT` / `MYSQL_USER` / `MYSQL_PASSWORD` | MySQL 连接 |
| `REDIS_HOST` / `REDIS_PORT` / `SPRING_DATA_REDIS_PASSWORD` / `REDIS_MAXMEMORY` | Redis 连接与内存上限 |
| `KAFKA_BOOTSTRAP_SERVERS` | Kafka 地址 |
| `NACOS_SERVER_ADDR` / `NACOS_USERNAME` / `NACOS_PASSWORD` | Nacos 注册中心 |
| `INTERNAL_TOKEN` | 服务间 Feign 调用与网关下游转发的内部令牌，缺失/占位符会 fail-fast |
| `SESSION_SIGN_SECRET` | 登录会话外层 HMAC 签名密钥（网关与用户服务一致） |
| `TICKETFLOW_TICKET_HMAC_SECRET` / `TICKETFLOW_TICKET_SIGNING_KEYS` / `TICKETFLOW_TICKET_ACTIVE_KEY_ID` | 电子票签名与密钥轮换 |
| `WAITING_ROOM_PASS_SECRET` / `TICKETFLOW_WAITING_ROOM_ENABLED` | 排队室通行证签名密钥与开关（默认关闭） |
| `TICKETFLOW_ADMIN_TOKEN` | 管理端接口令牌（`X-Admin-Token`） |
| `TICKETFLOW_ORDER_CANCEL_DELAY_MINUTES` | 未支付订单取消延迟（默认 2 分钟） |
| `ALWAYS_VERIFY_CAPTCHA` | 登录/注册验证码强制开关 |
| `API_DOCS_ENABLED` / `KNIFE4J_PRODUCTION` | 接口文档与 knife4j 暴露控制 |
| `ES_ADDR` / `ES_USERNAME` / `ES_PASSWORD` | Elasticsearch 连接（`elasticsearch.es-switch` 控制开关） |
| `TICKETFLOW_BACKPRESSURE_ENABLED` | Kafka 消费背压开关 |

完整默认值见各服务 `src/main/resources/application.yml` 与 `ticketflow-common/src/main/resources/ticketflow-common-defaults.yml`。

### 网关接口约定

- 网关对外前缀为 `/ticketflow/{service}/...`，通过 `StripPrefix=2` 转发到下游服务，例如 `/ticketflow/program/program/detail` → 节目服务 `/program/detail`。
- 登录成功后请求携带 `token` 请求头；网关校验渠道与登录态后剥离客户端传入的 `userId`，重新注入受信任的 `userId`。
- 管理端请求携带 `X-Admin-Token`；排队室开启时下单请求携带 `X-Admission-Pass`；请求链路支持 `X-Trace-Id` 与 W3C `traceparent`。
- 统一响应体为 `ApiResponse<T>`：`code`、`message`、`data`、`reason`、`category`、`success`、`failure`；`code = 0` 表示成功，业务错误码采用六位结构 `MMCCNN`（模块 / 类别 / 序号），`reason` 为稳定字符串标识，`category` 用于客户端区分重试、登录、参数或依赖类错误。
- 服务间契约统一放在 `ticketflow-contract`，包含 Feign 客户端、请求/响应 DTO、VO 与领域对象；内部接口受 `InternalTokenFilter` 保护，仅服务间调用可达。
