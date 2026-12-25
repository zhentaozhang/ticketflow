--- putHashWithExpire.lua — Hash 单字段写入并原子设置整 key 过期时间
--- KEYS[1] : Hash Key
--- ARGV[1] : field
--- ARGV[2] : value
--- ARGV[3] : ttl 秒（> 0；由 Java 侧兜底 FALLBACK_TTL_SECONDS）
--- 返回 : 1 = HSET 成功
---
--- 用途：HSET 与 EXPIRE 必须在同一 Lua 脚本内原子执行，不能拆成两次调用 ——
--- 两步之间进程崩溃/网络中断会让 key 写入后没有 TTL，永久残留。

local key = KEYS[1]
local field = ARGV[1]
local value = ARGV[2]
local ttl = tonumber(ARGV[3])

if not key or not field or not ttl or ttl <= 0 then
    return 0
end

redis.call('HSET', key, field, value)
redis.call('EXPIRE', key, ttl)
return 1
