#!/bin/bash
# =============================================================================
# TicketFlow MySQL 首次启动初始化脚本（仅当数据卷为空时由 mysql 官方镜像执行）
#
# 按顺序执行 sql/cloud 下的建库与建表脚本：
#   1) 1_ticketflow_cloud_create_database.sql   建 10 个业务库
#   2) ticketflow_*.sql                         各库建表（只有 DDL，无数据）
#   3) seed/*.sql                               最小字典数据（分类等），唯一允许入库的数据
# 注意：这里只执行"原始 DDL"。项目未上线，没有存量库需要升级，因此不存在增量/迁移脚本；
# 改表结构直接改 sql/cloud 下的建表语句。
#
# 演示用的演出/座位样本属于本地数据，不随仓库分发；需要时自行放到 sql/local/ 再导入。
# =============================================================================
set -e

MYSQL=(mysql --protocol=socket -uroot -p"${MYSQL_ROOT_PASSWORD}" --default-character-set=utf8mb4)

echo "[mysql-init] create databases ..."
"${MYSQL[@]}" < /sql/1_ticketflow_cloud_create_database.sql

echo "[mysql-init] create tables ..."
for f in /sql/ticketflow_*.sql; do
  echo "[mysql-init] executing $(basename "$f")"
  "${MYSQL[@]}" < "$f"
done

echo "[mysql-init] load minimal seed data ..."
for f in /sql/seed/*.sql; do
  [ -e "$f" ] || continue
  echo "[mysql-init] executing seed $(basename "$f")"
  "${MYSQL[@]}" < "$f"
done

echo "[mysql-init] done."
