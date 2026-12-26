#!/usr/bin/env python3
# =============================================================================
# tfctl —— TicketFlow 研发/运维效能 CLI
#
# 目标：
#   把散落在 Prometheus / Kafka / Maven 里的信息，收敛成一个命令入口，
#   输出「下单链路体检报告」，替代人工在多终端里逐个查询。
#
# 设计取舍：
#   * 仅依赖 Python 标准库（urllib/subprocess/argparse），任何环境 python3 即可运行，
#     不引入 pip 依赖，保证 CI 与本机都能零安装执行。
#   * 所有外部系统地址可用环境变量覆盖（PROM_URL / KAFKA_CONTAINER / ORDER_GROUP）。
#
# 子命令：
#   diag      下单链路体检（Prometheus：up / 建单 / 扣减 / 落库率）
#   lag       Kafka 消费积压（docker exec kafka-consumer-groups）
#   deps      Maven 依赖冲突/重复（dependency:tree -Dverbose）
#
# 用法示例：
#   python3 tools/tfctl/tfctl.py diag
#   python3 tools/tfctl/tfctl.py lag
#   python3 tools/tfctl/tfctl.py deps
# =============================================================================
import argparse
import json
import os
import subprocess
import sys
import urllib.parse
import urllib.request

PROM_URL = os.environ.get("PROM_URL", "http://localhost:9090")
KAFKA_CONTAINER = os.environ.get("KAFKA_CONTAINER", "ticketflow-kafka")
KAFKA_BOOTSTRAP = os.environ.get("KAFKA_BOOTSTRAP", "127.0.0.1:9092")
# @KafkaListener 的 idIsGroup 默认 true，消费组名就是 listener id，不是 group-id 配置
ORDER_GROUP = os.environ.get("ORDER_GROUP", "createOrderKafkaListener")
CREATE_TOPIC = os.environ.get("CREATE_TOPIC", "ticketflow-create_order")
PROJECTION_GROUP = os.environ.get("PROJECTION_GROUP", "programInventoryProjectionListener")
PROJECTION_TOPIC = os.environ.get("PROJECTION_TOPIC", "ticketflow-program_inventory_projection")


def prom_query(expr, base=PROM_URL):
    """执行一次即时查询，返回 result 列表；失败抛异常由调用方处理。"""
    url = base.rstrip("/") + "/api/v1/query?" + urllib.parse.urlencode({"query": expr})
    with urllib.request.urlopen(url, timeout=8) as resp:
        return json.load(resp)["data"]["result"]


def scalar(expr, default=None):
    try:
        result = prom_query(expr)
    except Exception:
        return default
    if not result:
        return default
    try:
        return float(result[0]["value"][1])
    except (KeyError, IndexError, ValueError):
        return default


def fmt(value, suffix="", digits=3):
    if value is None:
        return "N/A"
    return f"{value:.{digits}f}{suffix}"


def cmd_diag(args):
    print(f"TicketFlow 下单链路体检  (prom={PROM_URL})")
    print("-" * 60)

    total = scalar('count(up{job="spring-boot"})')
    alive = scalar('count(up{job="spring-boot"} == 1)')
    print(f"服务存活            : {fmt(alive, digits=0)}/{fmt(total, digits=0)}")

    created = scalar('sum(rate(ticketflow_order_created_total[5m]))')
    deduct_ok = scalar('sum(rate(ticketflow_program_stock_deduct_total{result="success"}[5m]))')
    fail = scalar('sum(rate(ticketflow_order_create_fail_total[5m]))')

    print(f"建单速率(5m)        : {fmt(created, '/s')}")
    print(f"扣减成功速率(5m)    : {fmt(deduct_ok, '/s')}")
    print(f"建单失败速率(5m)    : {fmt(fail, '/s')}")

    if created is not None and deduct_ok and deduct_ok > 0:
        print(f"端到端落库率        : {created / deduct_ok * 100:.2f}%   (created/deduct_ok)")
    else:
        print("端到端落库率        : N/A（无扣减数据，可能无流量或采集缺失）")

    if not alive:
        print("\n提示：Prometheus 无 spring-boot 目标数据，先确认服务已启动且被采集。")


def _group_lag(group, topic):
    # 容器是 bitnami/kafka，CLI 在 /opt/bitnami/kafka/bin 且不在 docker exec 的 PATH 里：
    # 先试裸命令，失败再试绝对路径。
    last_exc = None
    out = None
    for exe in ("kafka-consumer-groups.sh", "/opt/bitnami/kafka/bin/kafka-consumer-groups.sh"):
        cmd = [
            "docker", "exec", KAFKA_CONTAINER, exe,
            "--bootstrap-server", KAFKA_BOOTSTRAP,
            "--describe", "--group", group,
        ]
        try:
            out = subprocess.check_output(cmd, text=True, timeout=25, stderr=subprocess.STDOUT)
            if "does not exist" in out:
                out = None
                continue
            break
        except Exception as exc:  # noqa: BLE001
            last_exc = exc
            continue
    if out is None:
        return 0, 0, last_exc

    # 列顺序：GROUP TOPIC PARTITION CURRENT-OFFSET LOG-END-OFFSET LAG CONSUMER-ID HOST CLIENT-ID
    # 先按表头里的 LAG 列定位；找不到表头时回退到第 6 列（0-based 5）。
    lag_idx = 5
    total = 0
    rows = 0
    for line in out.splitlines():
        parts = line.split()
        if not parts:
            continue
        if "LAG" in parts:
            lag_idx = parts.index("LAG")
            continue
        if len(parts) > lag_idx and len(parts) >= 2 and parts[1] == topic:
            try:
                lag = int(parts[lag_idx])
            except ValueError:
                continue
            total += max(lag, 0)
            rows += 1
    return rows, total, None


def cmd_lag(args):
    total_lag = 0
    last_exc = None
    for group, topic in ((ORDER_GROUP, CREATE_TOPIC), (PROJECTION_GROUP, PROJECTION_TOPIC)):
        rows, lag, exc = _group_lag(group, topic)
        last_exc = exc
        total_lag += lag
        print(f"group={group} topic={topic} partitions={rows} lag={lag}")
        if rows == 0:
            print("（未找到该 topic 的消费记录，可能服务未启动或 group 名不同）")
    if last_exc is not None:
        print(f"无法获取 Kafka lag: {last_exc}")
        print(f"提示：确认容器 {KAFKA_CONTAINER} 在运行，或设置 KAFKA_CONTAINER/ORDER_GROUP/PROJECTION_GROUP。")
    print(f"total_lag={total_lag}")


def cmd_deps(args):
    print("运行 mvn dependency:tree -Dverbose（可能需要数十秒）...")
    proc = subprocess.run(
        ["mvn", "-B", "dependency:tree", "-Dverbose"],
        capture_output=True, text=True, cwd=args.repo_root,
    )
    conflicts = [
        line.strip() for line in proc.stdout.splitlines()
        if "omitted for conflict" in line or "omitted for duplicate" in line
    ]
    print(f"依赖冲突/重复条目: {len(conflicts)}")
    for line in conflicts[: args.limit]:
        print("  " + line)
    if len(conflicts) > args.limit:
        print(f"  ...（仅显示前 {args.limit} 条）")




def _mysql_query(sql):
    container = os.environ.get("MYSQL_CONTAINER", "ticketflow-mysql")
    user = os.environ.get("MYSQL_USER", "root")
    password = os.environ.get("MYSQL_ROOT_PASSWORD", "root")
    cmd = ["docker", "exec", container, "mysql", f"-u{user}", f"-p{password}",
           "-N", "-B", "--default-character-set=utf8mb4", "-e", sql]
    out = subprocess.run(cmd, capture_output=True, text=True, timeout=30)
    if out.returncode != 0:
        raise RuntimeError(out.stderr.strip() or "mysql query failed")
    return [line.split("\t") for line in out.stdout.strip().splitlines() if line.strip()]


def _redis_cmd(*args):
    container = os.environ.get("REDIS_CONTAINER", "ticketflow-redis")
    password = os.environ.get("REDIS_PASSWORD", "ticketflow")
    cmd = ["docker", "exec", container, "redis-cli", "-a", password,
           "--no-auth-warning", "--raw"] + [str(a) for a in args]
    out = subprocess.run(cmd, capture_output=True, text=True, timeout=15)
    if out.returncode != 0:
        raise RuntimeError(out.stderr.strip() or "redis command failed")
    return out.stdout.strip()


def _union(table, cols, where=""):
    stmts = []
    for db in ("ticketflow_program_0", "ticketflow_program_1", "ticketflow_order_0",
               "ticketflow_order_1", "ticketflow_pay_0", "ticketflow_pay_1"):
        pass
    return ""


def _union_tables(db_prefix, count, table_prefix, select, where=""):
    parts = []
    for db in (0, 1):
        for t in range(count):
            parts.append(f"SELECT {select} FROM {db_prefix}_{db}.{table_prefix}_{t} {where}")
    return " UNION ALL ".join(parts)


def cmd_invariants(args):
    pid = args.program_id
    failures = []

    # Invariant 1/2: 座位位图与 DB 三态守恒 + 票档余票守恒
    cat_rows = _mysql_query(
        _union_tables("ticketflow_program", 2, "d_ticket_category",
                      "id, program_id, total_number, remain_number",
                      f"WHERE program_id = {pid} AND status = 1"))
    if not cat_rows:
        print(f"[FAIL] program_id={pid} 未找到票档数据")
        return 1
    seat_rows = _mysql_query(
        _union_tables("ticketflow_program", 2, "d_seat",
                      "ticket_category_id, sell_status, COUNT(*)",
                      f"WHERE program_id = {pid} GROUP BY ticket_category_id, sell_status"))
    db_counts = {}
    for row in seat_rows:
        try:
            cid, status, cnt = int(row[0]), int(row[1]), int(row[2])
        except ValueError:
            continue
        db_counts.setdefault(cid, {})[status] = db_counts.setdefault(cid, {}).get(status, 0) + cnt
    total_ok = True
    for row in cat_rows:
        try:
            cid, total, remain = int(row[0]), int(row[2]), int(row[3])
        except ValueError:
            continue
        counts = db_counts.get(cid, {})
        no_sold = counts.get(1, 0)
        lock = counts.get(2, 0)
        sold = counts.get(3, 0)
        prefix = os.environ.get("REDIS_PREFIX", "ticketflow")
        avail_key = f"{prefix}-d_mai_program_{{{pid}}}_seat_avail_bm_{cid}"
        sold_key = f"{prefix}-d_mai_program_{{{pid}}}_seat_sold_bm_{cid}"
        if _redis_cmd("EXISTS", avail_key) == "0":
            print(f"[FAIL] Invariant1 category={cid} 缺少位图 key {avail_key}")
            failures.append(f"invariant1:{cid}:missing_bitmap")
            total_ok = False
        else:
            redis_avail = int(_redis_cmd("BITCOUNT", avail_key) or 0)
            redis_sold = int(_redis_cmd("BITCOUNT", sold_key) or 0)
            if redis_avail != no_sold or redis_sold != sold:
                print(f"[FAIL] Invariant1 category={cid} DB(no_sold={no_sold},sold={sold}) != Redis(avail={redis_avail},sold={redis_sold})")
                failures.append(f"invariant1:{cid}:bitmap_mismatch")
                total_ok = False
        if remain != total - (lock + sold):
            print(f"[FAIL] Invariant2 category={cid} remain={remain} != total-{lock}-{sold}")
            failures.append(f"invariant2:{cid}:remain_mismatch")
    if total_ok and not any(f.startswith("invariant1") for f in failures):
        print("[OK] Invariant1 座位位图与 DB 三态守恒 discrepancy=0")
    if not any(f.startswith("invariant2") for f in failures):
        print("[OK] Invariant2 票档余票守恒 discrepancy=0")

    # Invariant 3: 锁座归属无孤儿（DB LOCK 座位归属订单存在）
    # 批量取一次有效未支付订单号集合，避免逐个订单号查 MySQL（15 万单会跑成 O(N) 次查询）。
    lock_rows = _mysql_query(
        _union_tables("ticketflow_program", 2, "d_seat",
                      "lock_order_number, COUNT(*)",
                      f"WHERE program_id = {pid} AND sell_status = 2 GROUP BY lock_order_number"))
    valid_orders = set()
    if lock_rows:
        order_rows = _mysql_query(
            _union_tables("ticketflow_order", 8, "d_order", "order_number",
                          f"WHERE program_id = {pid} AND order_status = 1 AND status = 1"))
        valid_orders = {row[0] for row in order_rows if row}
    orphan = 0
    for row in lock_rows:
        if len(row) < 2 or row[0] in ("NULL", ""):
            orphan += int(row[1])
            continue
        if row[0] not in valid_orders:
            orphan += int(row[1])
    if orphan:
        print(f"[FAIL] Invariant3 锁座归属无孤儿 discrepancy={orphan}")
        failures.append("invariant3")
    else:
        print("[OK] Invariant3 锁座归属无孤儿 discrepancy=0")

    # Invariant 4: 资金账单与订单闭环
    try:
        paid_bill = int(_mysql_query(
            _union_tables("ticketflow_pay", 2, "d_pay_bill", "COUNT(*)", "WHERE pay_bill_status = 13"))[0][0])
        refunded = int(_mysql_query(
            _union_tables("ticketflow_pay", 2, "d_refund_bill", "COUNT(*)", "WHERE refund_status = 2"))[0][0])
        paid_order = int(_mysql_query(
            _union_tables("ticketflow_order", 8, "d_order", "COUNT(*)", "WHERE order_status = 3 AND status = 1"))[0][0])
        if paid_bill - refunded != paid_order:
            print(f"[FAIL] Invariant4 PAID({paid_bill}) - REFUND({refunded}) != PAID_ORDER({paid_order})")
            failures.append("invariant4")
        else:
            print(f"[OK] Invariant4 资金账单与订单闭环 discrepancy=0 (paid={paid_bill}, refund={refunded}, orders={paid_order})")
    except Exception as e:
        print(f"[FAIL] Invariant4 查询失败: {e}")
        failures.append("invariant4:error")

    # Invariant 5: 待兑现候补单必须在暗池 ZSet 队列中（防止 DB 有、Redis 无导致永不兑现）
    try:
        prefix = os.environ.get("REDIS_PREFIX", "ticketflow")
        pending_waitlist = _mysql_query(
            _union_tables("ticketflow_order", 8, "d_waitlist_order",
                          "waitlist_no, program_id, ticket_category_id",
                          "WHERE waitlist_status = 1 AND expire_time > NOW()"))
        missing = 0
        for row in pending_waitlist:
            if len(row) < 3:
                continue
            wl_no, prog, cat = row[0], row[1], row[2]
            zset_key = f"{prefix}-d_mai_program_{{{prog}}}_waitlist_zset_{cat}"
            score = _redis_cmd("ZSCORE", zset_key, wl_no)
            if score in ("", "None", "nil"):
                missing += 1
        if missing:
            print(f"[FAIL] Invariant5 待兑现候补不在暗池队列 discrepancy={missing}")
            failures.append("invariant5")
        else:
            print(f"[OK] Invariant5 候补队列一致 discrepancy=0 (pending={len(pending_waitlist)})")
    except Exception as e:
        print(f"[FAIL] Invariant5 查询失败: {e}")
        failures.append("invariant5:error")

    print(f"== invariants program_id={pid} failures={len(failures)} ==")
    return 1 if failures else 0


def build_parser():
    parser = argparse.ArgumentParser(prog="tfctl", description="TicketFlow 效能 CLI")
    parser.add_argument(
        "--repo-root", default=os.getcwd(),
        help="仓库根目录（默认当前目录），供 deps 使用",
    )
    sub = parser.add_subparsers(dest="command", required=True)

    p_diag = sub.add_parser("diag", help="下单链路体检（Prometheus）")
    p_diag.set_defaults(func=cmd_diag)

    p_lag = sub.add_parser("lag", help="Kafka 消费积压")
    p_lag.set_defaults(func=cmd_lag)

    p_deps = sub.add_parser("deps", help="依赖冲突/重复检查")
    p_deps.add_argument("--limit", type=int, default=50)
    p_deps.set_defaults(func=cmd_deps)

    p_inv = sub.add_parser("invariants", help="四大账实守恒机检")
    p_inv.add_argument("--program-id", type=int, required=True)
    p_inv.set_defaults(func=cmd_invariants)

    return parser


def main(argv=None):
    args = build_parser().parse_args(argv)
    return args.func(args) or 0


if __name__ == "__main__":
    sys.exit(main())
