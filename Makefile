# =============================================================================
# TicketFlow 常用命令收口
#
#   make help                      查看全部目标
#   make up                        打包 + 构建镜像 + 启动整套（等价 ./docker/build.sh）
#   make images                    只打包 + 构建镜像，不启动
#   make down / ps / logs          容器停止 / 状态 / 日志（logs 需 SVC=xxx）
#   make test / itest              后端单测 / 集成测试
#
# 容器生命周期一律走 docker compose（本文件是唯一入口）；docker/build.sh 只管打包与建镜像。
#
# 注意：本地必须用 JDK 25（POM 里有 enforcer 卡版本）。多 JDK 机器：
#   export JAVA_HOME=$(/usr/libexec/java_home -v 25)
#   make ci                        本地等价 CI（单测 + 集成）
# =============================================================================
SHELL := /bin/bash
COMPOSE := docker compose -f docker/docker-compose.yml
SVC ?= program
ARGS ?= --help

.DEFAULT_GOAL := help
.PHONY: help pay-env up images down ps logs restart db-reset test itest smoke front-build checkstyle spotbugs consistency tfctl scan ci sink alert-test clean

help:
	@echo "TicketFlow make 目标："
	@echo "  pay-env        生成 docker/app/pay.env（不存在时，由 scripts/gen-pay-env.sh 生成自签密钥）"
	@echo "  up             打包 + 构建镜像 + 启动整套系统"
	@echo "  images         只打包 + 构建镜像，不启动容器（后端打包的唯一入口）"
	@echo "  down / ps      停止 / 查看容器状态"
	@echo "  db-reset       清空本地数据卷并用 sql/cloud 重新初始化（不可恢复）"
	@echo "  logs           查看服务日志，例：make logs SVC=program"
	@echo "  restart        重启某服务，例：make restart SVC=order"
	@echo "  test           后端单元测试"
	@echo "  itest          集成测试（order / program，Testcontainers）"
	@echo "  smoke          最小联调冒烟（需整套服务已启动，ALWAYS_VERIFY_CAPTCHA=0）"
	@echo "  front-build    构建前端（vue3）"
	@echo "  checkstyle     Checkstyle 静态检查（强制门禁）"
	@echo "  spotbugs       SpotBugs 缺陷扫描（Medium 阈值，强制门禁）"
	@echo "  consistency    只读一致性核对（d_seat 与 Redis 三区，例：make consistency ID=4）"
	@echo "  tfctl          效能 CLI，例：make tfctl ARGS=diag（依赖冲突用 ARGS=deps）"
	@echo "  scan           镜像漏洞扫描（Trivy，HIGH/CRITICAL 卡口）"
	@echo "  ci             本地等价 CI：verify（单测 + IT）+ checkstyle + spotbugs"
	@echo "  sink           启动本地告警接收器（scripts/alert-sink.py :8089）"
	@echo "  alert-test     向 Alertmanager 发送一条测试告警（验证告警闭环）"
	@echo "  clean          清理 Maven target 与暂存 jar"

pay-env:
	@if [ ! -f docker/app/pay.env ]; then \
		bash scripts/gen-pay-env.sh; \
	fi

up: pay-env
	./docker/build.sh

images: pay-env
	./docker/build.sh images

down:
	$(COMPOSE) down

ps:
	$(COMPOSE) ps

logs:
	$(COMPOSE) logs -f --tail=200 $(SVC)

restart:
	$(COMPOSE) restart $(SVC)

# 项目未上线，没有存量数据需要保留；这是唯一的“迁移”方式：删卷 + 用当前 DDL 重建。
db-reset:
	@echo "!! 将删除 docker compose 的全部数据卷（MySQL/Redis/Kafka），不可恢复"
	$(COMPOSE) down -v --remove-orphans
	$(COMPOSE) up -d mysql
	@echo "MySQL 正在用 sql/cloud 初始化；用 '$(COMPOSE) logs -f mysql' 查看进度"

test:
	mvn -B test

itest:
	mvn -B verify -pl ticketflow-server/ticketflow-order-service,ticketflow-server/ticketflow-program-service -am

smoke:
	bash scripts/smoke-core.sh

front-build:
	cd vue3 && pnpm install --frozen-lockfile && pnpm run build

checkstyle:
	mvn -B checkstyle:check

# SpotBugs 强制门禁（Medium 阈值）；豁免项见 config/spotbugs/exclude.xml
spotbugs:
	mvn -B -DskipTests compile spotbugs:check

# 只读核对：d_seat.sell_status/lock_order_number 与 Redis 座位状态是否一致。
# 依赖整套服务已启动（脚本直连 MySQL/Redis），ID 传节目 id。
consistency:
	PROGRAM_ID=$(ID) bash scripts/consistency-check.sh

tfctl:
	python3 tools/tfctl/tfctl.py $(ARGS)

scan:
	bash scripts/scan-images.sh

ci:
	mvn -B verify checkstyle:check spotbugs:check

sink:
	python3 -u scripts/alert-sink.py 8089

alert-test:
	@curl -s -XPOST http://localhost:9093/api/v2/alerts \
		-H 'Content-Type: application/json' \
		-d '[{"labels":{"alertname":"ManualTest","severity":"P0","programId":"9999"},"annotations":{"summary":"manual alert test"}}]' \
		&& echo " -> 测试告警已发送（接收端: make sink；Alertmanager UI: http://localhost:9093）"

clean:
	mvn -B clean
	rm -rf docker/app/jars
