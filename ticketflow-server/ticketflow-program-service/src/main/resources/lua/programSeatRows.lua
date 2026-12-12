--- programSeatRows.lua — 按排读取座位（只取可视区域，替代整张座位图 HVALS）
---
--- 背景：programSeat.lua 对未售/锁定/已售三个 Hash 各做一次 HVALS，把整场座位全量返回。
--- 8000 座 5 票档的演出，一次选座页加载 = 15 次 HVALS ≈ 8000 × 600B ≈ 5MB 穿过 Redis +
--- JVM 反序列化，其中 95% 是「已售」这种只用来画灰格子的数据。秒杀期间选座页 QPS 一上来，
--- Redis 出口带宽和 JVM CPU 同时打满。
---
--- 本脚本按排读取：先用排级座位 id 索引（PROGRAM_SEAT_ROW_SEAT_IDS）拿到该排的座位 id，
--- 再逐个到三个区里取值。复杂度从 O(总座位数) 降到 O(可视座位数)。
---
--- KEYS[1]: 未售座位 hash key
--- KEYS[2]: 锁定座位 hash key
--- KEYS[3]: 已售座位 hash key
--- KEYS[4]: 排级座位 id 索引 hash key（field=排号，value=该排座位 id 的 JSON 数组）
--- ARGV[1]: 排号 JSON 数组
---
--- 返回：座位 JSON 字符串数组（不区分状态）；索引缺失时返回空数组，由调用方回退全量读。

local seat_no_sold_hash_key = KEYS[1]
local seat_lock_hash_key = KEYS[2]
local seat_sold_hash_key = KEYS[3]
local row_seat_ids_hash_key = KEYS[4]

local row_codes = cjson.decode(ARGV[1])
local seat_list = {}

if not row_codes or #row_codes == 0 then
    return seat_list
end

-- 索引整段缺失时直接返回空：调用方据此回退到全量 HVALS，
-- 而不是误判成「这些排没有座位」给前端画一张空图。
if redis.call('exists', row_seat_ids_hash_key) == 0 then
    return seat_list
end

for _, row_code in ipairs(row_codes) do
    local ids_json = redis.call('hget', row_seat_ids_hash_key, tostring(row_code))
    if ids_json then
        local seat_ids = cjson.decode(ids_json)
        for _, seat_id in ipairs(seat_ids) do
            local seat_vo_str = redis.call('hget', seat_no_sold_hash_key, seat_id)
            if not seat_vo_str then
                seat_vo_str = redis.call('hget', seat_lock_hash_key, seat_id)
            end
            if not seat_vo_str then
                seat_vo_str = redis.call('hget', seat_sold_hash_key, seat_id)
            end
            if seat_vo_str then
                table.insert(seat_list, seat_vo_str)
            end
        end
    end
end

return seat_list
