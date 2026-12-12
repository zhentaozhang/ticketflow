#!/usr/bin/env bash
set -euo pipefail

# TicketFlow MySQL migration runner.
#
# Why not run migrations on application startup:
#   - the services use ShardingSphere over multiple physical schemas;
#   - a failed partial migration must not take every service down;
#   - this runner keeps a single auditable history and can be run as a one-shot job.
#
# Required:
#   MYSQL_HOST, MYSQL_PORT, MYSQL_USER, MYSQL_PASSWORD
# Optional:
#   MYSQL_MIGRATION_SCHEMA (default: ticketflow_migration)
#   MYSQL_MIGRATION_DIR   (default: ./sql/migration)

MYSQL_HOST="${MYSQL_HOST:-127.0.0.1}"
MYSQL_PORT="${MYSQL_PORT:-3306}"
MYSQL_USER="${MYSQL_USER:-root}"
MYSQL_PASSWORD="${MYSQL_PASSWORD:-}"
MYSQL_MIGRATION_SCHEMA="${MYSQL_MIGRATION_SCHEMA:-ticketflow_migration}"
MYSQL_MIGRATION_DIR="${MYSQL_MIGRATION_DIR:-./sql/migration}"

if ! command -v mysql >/dev/null 2>&1; then
  echo "mysql client not found in PATH" >&2
  exit 2
fi

if [[ ! -d "${MYSQL_MIGRATION_DIR}" ]]; then
  echo "migration directory not found: ${MYSQL_MIGRATION_DIR}" >&2
  exit 2
fi

export MYSQL_PWD="${MYSQL_PASSWORD}"
mysql_args=(
  --protocol=TCP
  --host="${MYSQL_HOST}"
  --port="${MYSQL_PORT}"
  --user="${MYSQL_USER}"
  --default-character-set=utf8mb4
)

mysql "${mysql_args[@]}" -e "CREATE DATABASE IF NOT EXISTS \`${MYSQL_MIGRATION_SCHEMA}\`"
mysql "${mysql_args[@]}" "${MYSQL_MIGRATION_SCHEMA}" <<'SQL'
CREATE TABLE IF NOT EXISTS schema_history (
    version VARCHAR(191) NOT NULL,
    checksum CHAR(64) NOT NULL,
    applied_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (version)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
SQL

migrations=()
while IFS= read -r migration; do
  migrations+=("${migration}")
done < <(find "${MYSQL_MIGRATION_DIR}" -maxdepth 1 -type f -name '*.sql' -print | sort)

if [[ ${#migrations[@]} -eq 0 ]]; then
  echo "no migrations found in ${MYSQL_MIGRATION_DIR}"
  exit 0
fi

for migration in "${migrations[@]}"; do
  version="$(basename "${migration}")"
  if command -v shasum >/dev/null 2>&1; then
    checksum="$(shasum -a 256 "${migration}" | awk '{print $1}')"
  else
    checksum="$(sha256sum "${migration}" | awk '{print $1}')"
  fi
  applied_checksum="$(
    mysql "${mysql_args[@]}" --batch --skip-column-names "${MYSQL_MIGRATION_SCHEMA}" \
      -e "SELECT checksum FROM schema_history WHERE version='${version}'"
  )"

  if [[ -n "${applied_checksum}" ]]; then
    if [[ "${applied_checksum}" != "${checksum}" ]]; then
      echo "checksum mismatch for applied migration: ${version}" >&2
      exit 3
    fi
    echo "skip ${version}"
    continue
  fi

  echo "apply ${version}"
  mysql "${mysql_args[@]}" --binary-mode < "${migration}"
  mysql "${mysql_args[@]}" "${MYSQL_MIGRATION_SCHEMA}" \
    -e "INSERT INTO schema_history(version, checksum) VALUES('${version}', '${checksum}')"
done

echo "migration complete"
