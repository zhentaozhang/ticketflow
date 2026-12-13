#!/usr/bin/env python3
"""把 k6 summary-export 的 JSON 汇总成一张表（压测结果分析用）。"""
import glob
import json
import os
import sys


def load(path):
    with open(path, encoding="utf-8") as f:
        return json.load(f)


def trend(m, name, key="p(95)"):
    v = m.get(name, {})
    if not isinstance(v, dict):
        return None
    if key in v:
        return v[key]
    vals = v.get("values", {})
    return vals.get(key)


def rate(m, name):
    v = m.get(name, {})
    if not isinstance(v, dict):
        return None
    if "value" in v:
        return v["value"]
    if "rate" in v:
        return v["rate"]
    return None


def count(m, name):
    v = m.get(name, {})
    if isinstance(v, dict):
        if "count" in v:
            return v["count"]
        vals = v.get("values", {})
        return vals.get("count")
    return None


def row(path):
    d = load(path)
    m = d.get("metrics", {})
    state = d.get("state", {})
    return {
        "file": os.path.basename(path),
        "reps": count(m, "iterations") or count(m, "http_reqs"),
        # 用 iterations.rate：http_reqs 含 setup 登录请求，会把速率稀释
        "rps": rate(m, "iterations") or rate(m, "http_reqs"),
        "p50": trend(m, "http_req_duration", "med"),
        "p95": trend(m, "http_req_duration", "p(95)"),
        "p99": trend(m, "http_req_duration", "p(99)"),
        "create_p95": trend(m, "order_create_ms", "p(95)"),
        "create_p99": trend(m, "order_create_ms", "p(99)"),
        "biz_ok": rate(m, "biz_success"),
        "dropped": count(m, "dropped_iterations"),
        "landed_p95": trend(m, "order_landed_ms", "p(95)"),
        "state": state.get("testRunDurationMs"),
    }


def fmt(v, digits=1):
    if v is None:
        return "-"
    if isinstance(v, float):
        return f"{v:.{digits}f}"
    return str(v)


def main():
    pattern = sys.argv[1] if len(sys.argv) > 1 else "loadtest/results/*/*.json"
    files = sorted(glob.glob(pattern))
    if not files:
        print(f"没有匹配的文件: {pattern}")
        return
    hdr = ["场景", "请求数", "实际rps", "p50", "p95", "p99", "下单p95", "下单p99", "业务成功", "丢弃", "落单p95"]
    print("| " + " | ".join(hdr) + " |")
    print("|" + "|".join(["---"] * len(hdr)) + "|")
    for f in files:
        r = row(f)
        biz = r["biz_ok"]
        print(
            "| {} | {} | {} | {} | {} | {} | {} | {} | {} | {} | {} |".format(
                r["file"].replace(".json", ""),
                fmt(r["reps"]),
                fmt(r["rps"]),
                fmt(r["p50"]),
                fmt(r["p95"]),
                fmt(r["p99"]),
                fmt(r["create_p95"]),
                fmt(r["create_p99"]),
                f"{biz*100:.2f}%" if isinstance(biz, (int, float)) else "-",
                fmt(r["dropped"]),
                fmt(r["landed_p95"]),
            )
        )


if __name__ == "__main__":
    main()
