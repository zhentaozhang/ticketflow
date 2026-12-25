--- registerMobileLimit.lua — 手机号维度的注册频控（单日窗口）
--- KEYS[1] : 计数 key（按手机号维度）
--- ARGV[1] : 单日上限
--- ARGV[2] : key 过期秒数（首次创建时设置）
--- 返回 : 1 = 允许；0 = 超限
---
--- 语义：同一手机号在 TTL 窗口内的注册尝试次数。
--- 这里必须是"按手机号"的 Redis 计数：JVM 内的每秒计数器既不分维度、也不跨副本，
--- 拿它当「同一手机号单日注册量」用等于没有频控（每副本各放行一遍）。

local key = KEYS[1]
local limit = tonumber(ARGV[1])
local ttl = tonumber(ARGV[2])

if not key or not limit or limit <= 0 or not ttl or ttl <= 0 then
    return 0
end

local current = redis.call('INCR', key)
if current == 1 then
    redis.call('EXPIRE', key, ttl)
end
if current > limit then
    return 0
end
return 1
