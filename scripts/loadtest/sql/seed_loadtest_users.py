#!/usr/bin/env python3
"""生成压测用户池 SQL（300 个用户 + 手机映射 + 观演人）。

与 scripts/loadtest/lib/common.js 的 userOf(i) 保持一致：
  userId       = 800000000000000000 + 4*i
  mobile       = 19900000000 + 4*i
  ticketUserId = 820000000000000000 + 4*i
密码统一为 Loadtest123!（BCrypt 哈希）。
按当前 ShardingSphere 基因位规则直接落到对应物理库表：
  d_user / d_ticket_user 按 id / user_id 分片；
  d_user_mobile 按 mobile 的 Java String.hashCode 分片。
输出到 stdout，供 run.sh seed 直接管道给 mysql。
"""
import sys

USERS = 300
USER_ID_BASE = 800000000000000000
MOBILE_BASE = 19900000000
TICKET_USER_ID_BASE = 820000000000000000
MOBILE_ID_BASE = 810000000000000000
PASSWORD_HASH = "$2b$10$54F.ZBZA7.4qbg3hiQloXuqrYyv6lXb2P84ewhaLRr7K.tQwroCD."


def java_hash(value: str) -> int:
    h = 0
    for ch in value:
        h = (31 * h + ord(ch)) & 0xFFFFFFFF
    if h >= 2 ** 31:
        h -= 2 ** 32
    return h & 0x7FFFFFFF


def shard_of(value: int) -> tuple[int, int]:
    # 2 库 × 2 表：低 1 位分表，紧接着 1 位分库
    return (value >> 1) & 1, value & 1


def main() -> None:
    users: dict[tuple[int, int], list[str]] = {}
    mobiles: dict[tuple[int, int], list[str]] = {}
    ticket_users: dict[tuple[int, int], list[str]] = {}

    for i in range(USERS):
        user_id = USER_ID_BASE + 4 * i
        mobile = str(MOBILE_BASE + 4 * i)
        ticket_user_id = TICKET_USER_ID_BASE + 4 * i
        mobile_id = MOBILE_ID_BASE + 4 * i
        users.setdefault(shard_of(user_id), []).append(
            f"({user_id},'loadtest{i}',NULL,'{mobile}',1,'{PASSWORD_HASH}',0,NULL,0,NULL,NULL,NOW(),NOW(),1)"
        )
        # mobile 分片键用 Java String.hashCode（与 ComplexGeneRoute.hashOf 一致）
        mobiles.setdefault(shard_of(java_hash(mobile)), []).append(
            f"({mobile_id},{user_id},'{mobile}',NOW(),NOW(),1)"
        )
        ticket_users.setdefault(shard_of(user_id), []).append(
            f"({ticket_user_id},{user_id},'观演人{i}',1,'11010119900101{i:04d}',NOW(),NOW(),1)"
        )

    out = sys.stdout
    out.write("SET NAMES utf8mb4;\n")
    for (db, table), rows in sorted(users.items()):
        out.write(
            f"INSERT INTO ticketflow_user_{db}.d_user_{table} "
            "(id,name,rel_name,mobile,gender,password,email_status,email,"
            "rel_authentication_status,id_number,address,create_time,edit_time,status) VALUES\n"
        )
        out.write(",\n".join(rows) + "\nON DUPLICATE KEY UPDATE password=VALUES(password),mobile=VALUES(mobile),status=1;\n")
    for (db, table), rows in sorted(mobiles.items()):
        out.write(
            f"INSERT INTO ticketflow_user_{db}.d_user_mobile_{table} "
            "(id,user_id,mobile,create_time,edit_time,status) VALUES\n"
        )
        out.write(",\n".join(rows) + "\nON DUPLICATE KEY UPDATE user_id=VALUES(user_id),status=1;\n")
    for (db, table), rows in sorted(ticket_users.items()):
        out.write(
            f"INSERT INTO ticketflow_user_{db}.d_ticket_user_{table} "
            "(id,user_id,rel_name,id_type,id_number,create_time,edit_time,status) VALUES\n"
        )
        out.write(",\n".join(rows) + "\nON DUPLICATE KEY UPDATE user_id=VALUES(user_id),status=1;\n")


if __name__ == "__main__":
    main()
