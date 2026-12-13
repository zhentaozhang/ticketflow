#!/usr/bin/env bash
# =============================================================================
# MySQL 逻辑备份（单机部署的最小可用备份手段）
#
# 用法：
#   scripts/backup-mysql.sh                 # 备份到 backups/，保留 7 天
#   scripts/backup-mysql.sh --keep 14       # 保留 14 天
#   scripts/backup-mysql.sh --out /data/bk  # 指定目录
#
# 建议加入 crontab（每天 03:20）：
#   20 3 * * * cd /opt/ticketflow && scripts/backup-mysql.sh >> logs/backup.log 2>&1
#
# 备份内容：10 个业务库全量（含建表与数据），单文件 gzip。
# 恢复方式：
#   gunzip -c backups/ticketflow-YYYYmmdd-HHMMSS.sql.gz | \
#     docker exec -i ticketflow-mysql mysql -uroot -p"$MYSQL_ROOT_PASSWORD"
#
# 注意：mysqldump 用 --single-transaction，对 InnoDB 是快照读，不会锁表；
# 但备份期间仍有额外 IO，生产建议放在低峰期。
# =============================================================================
set -euo pipefail

CONTAINER="${MYSQL_CONTAINER:-ticketflow-mysql}"
KEEP_DAYS=7
OUT_DIR="backups"
PRUNE=0
while [ $# -gt 0 ]; do
  case "$1" in
    --keep) KEEP_DAYS="${2:?--keep 需要天数}"; shift 2 ;;
    --prune) PRUNE=1; shift ;;
    --out) OUT_DIR="${2:?--out 需要目录}"; shift 2 ;;
    --container) CONTAINER="${2:?--container 需要名称}"; shift 2 ;;
    -h|--help) sed -n '2,22p' "$0"; exit 0 ;;
    *) echo "未知参数: $1" >&2; exit 2 ;;
  esac
done

if ! docker inspect "$CONTAINER" >/dev/null 2>&1; then
  echo "[backup] 找不到容器 ${CONTAINER}（用 --container 指定，或先启动 compose）" >&2
  exit 1
fi

# 口令优先取环境变量，其次读 docker/.env，避免把口令写进命令行历史
if [ -z "${MYSQL_ROOT_PASSWORD:-}" ] && [ -f docker/.env ]; then
  # shellcheck disable=SC1091
  MYSQL_ROOT_PASSWORD="$(grep -E '^MYSQL_ROOT_PASSWORD=' docker/.env | tail -1 | cut -d= -f2-)"
fi
MYSQL_ROOT_PASSWORD="${MYSQL_ROOT_PASSWORD:-root}"

mkdir -p "$OUT_DIR"
STAMP="$(date '+%Y%m%d-%H%M%S')"
TARGET="$OUT_DIR/ticketflow-$STAMP.sql.gz"

echo "[backup] dumping all databases from $CONTAINER -> $TARGET"
# --set-gtid-purged=OFF：避免恢复时因 GTID 冲突失败
# --routines --triggers --events：把存储过程/触发器/事件一并带上
docker exec -e MYSQL_PWD="$MYSQL_ROOT_PASSWORD" "$CONTAINER" \
  mysqldump -uroot \
  --single-transaction --quick --routines --triggers --events \
  --set-gtid-purged=OFF --default-character-set=utf8mb4 \
  --databases $(docker exec -e MYSQL_PWD="$MYSQL_ROOT_PASSWORD" "$CONTAINER" \
      mysql -uroot -N -e "SELECT GROUP_CONCAT(schema_name SEPARATOR ' ') FROM information_schema.schemata \
        WHERE schema_name LIKE 'ticketflow\\_%'") \
  | gzip > "$TARGET"

SIZE="$(du -h "$TARGET" | cut -f1)"
echo "[backup] done $TARGET ($SIZE)"

# 保留策略：默认只列出过期备份、不动文件；加 --prune 才真正删除。
# 删除范围被限制在 "$OUT_DIR" 下的 ticketflow-*.sql.gz，逐个校验绝对路径前缀。
OUT_ABS="$(cd "$OUT_DIR" && pwd)"
STALE="$(find "$OUT_ABS" -maxdepth 1 -name 'ticketflow-*.sql.gz' -type f -mtime "+${KEEP_DAYS}" 2>/dev/null || true)"
if [ -z "$STALE" ]; then
  echo "[backup] 无需清理（${KEEP_DAYS} 天内没有过期备份）"
elif [ "$PRUNE" -ne 1 ]; then
  echo "[backup] 以下备份已超过 ${KEEP_DAYS} 天（默认不删除，加 --prune 才清理）："
  printf '  %s\n' "$STALE"
else
  while IFS= read -r f; do
    case "$f" in
      "$OUT_ABS"/ticketflow-*.sql.gz) rm -f -- "$f" && echo "[backup] removed $f" ;;
      *) echo "[backup][SKIP] 非预期路径，未删除: $f" >&2 ;;
    esac
  done <<< "$STALE"
fi

echo "[backup] 完成。恢复示例见脚本头部注释。"