--- accountOrderCountSafeDecr.lua — 单账号限购计数安全递减（下限 0）
---
--- KEYS[1] : 账户订单计数 key（ACCOUNT_ORDER_COUNT + userId + programId）
--- ARGV[1] : 递减数量
---
--- 递减后最小为 0；保留原有 TTL，key 无 TTL 时补 1800 秒；
--- key 不存在返回 -1（调用方视为无需回退）。
local key = KEYS[1]
local decrement = tonumber(ARGV[1])
local current = redis.call('get', key)
if current then
    local newVal = math.max(0, tonumber(current) - decrement)
    local ttl = redis.call('ttl', key)
    if ttl > 0 then
        redis.call('setex', key, ttl, newVal)
    else
        redis.call('setex', key, 1800, newVal)
    end
    return newVal
end
return -1
