#!/usr/bin/env bash
# =============================================================================
# 压测期间的资源采样：每 5 秒记录一次容器 CPU/内存，输出 CSV
#
# 用法：
#   scripts/loadtest/monitor.sh start   # 后台开始采样
#   scripts/loadtest/monitor.sh stop    # 停止
#   scripts/loadtest/monitor.sh report  # 打印峰值
#
# 为什么需要：只看 k6 的 p95 无法说明"拐点是哪一层"。
# 这份 CSV 用来回答「CPU 打满 / 内存逼近上限 / 某个服务空转」这类问题。
# =============================================================================
set -euo pipefail
cd "$(dirname "$0")/../.."

OUT="${MONITOR_OUT:-loadtest/results/monitor.csv}"
PID_FILE="/tmp/tf-monitor.pid"

case "${1:-report}" in
  start)
    mkdir -p "$(dirname "$OUT")"
    echo "ts,service,cpu_pct,mem_used,mem_limit" > "$OUT"
    (
      while :; do
        docker stats --no-stream --format '{{.Name}},{{.CPUPerc}},{{.MemUsage}}' 2>/dev/null \
          | while IFS=, read -r name cpu mem; do
              used="${mem%% *}"; limit="${mem##* / }"
              echo "$(date +%s),$name,${cpu%\%},$used,$limit" >> "$OUT"
            done
        sleep 5
      done
    ) >/dev/null 2>&1 &
    echo $! > "$PID_FILE"
    echo "monitor started -> $OUT"
    ;;

  stop)
    if [ -f "$PID_FILE" ]; then
      kill "$(cat "$PID_FILE")" 2>/dev/null || true
      rm -f "$PID_FILE"
      echo "monitor stopped"
    else
      echo "monitor 未在运行"
    fi
    ;;

  report)
    [ -f "$OUT" ] || { echo "没有采样文件: $OUT"; exit 0; }
    python3 - "$OUT" <<'PY'
import csv, sys
from collections import defaultdict

def to_mb(s):
    s = s.strip()
    if s.endswith('GiB'): return float(s[:-3]) * 1024
    if s.endswith('MiB'): return float(s[:-3])
    if s.endswith('KiB'): return float(s[:-3]) / 1024
    if s.endswith('B'):   return float(s[:-1]) / 1048576
    try: return float(s)
    except ValueError: return 0.0

peak_cpu, peak_mem = defaultdict(float), defaultdict(float)
rows = 0
with open(sys.argv[1]) as f:
    for r in csv.DictReader(f):
        rows += 1
        svc = r['service']
        try: cpu = float(r['cpu_pct'])
        except ValueError: cpu = 0.0
        peak_cpu[svc] = max(peak_cpu[svc], cpu)
        peak_mem[svc] = max(peak_mem[svc], to_mb(r['mem_used']))

print(f"采样行数: {rows}")
print("| 服务 | CPU 峰值% | 内存峰值 MB |")
print("|---|---:|---:|")
for svc in sorted(peak_cpu, key=lambda s: -peak_cpu[s]):
    print(f"| {svc} | {peak_cpu[svc]:.0f} | {peak_mem[svc]:.0f} |")
PY
    ;;

  *)
    sed -n '2,12p' "$0"
    ;;
esac
