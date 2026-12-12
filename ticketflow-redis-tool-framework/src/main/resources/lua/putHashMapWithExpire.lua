-- putHashMapWithExpire.lua — 批量写 Hash 并原子设置整 key 过期时间
-- KEYS[1] : Hash Key
-- ARGV[1..n-1] : field1, value1, field2, value2, ...
-- ARGV[n] : ttl 秒（> 0，由 Java 侧兜底）
-- 返回 : 1 = 成功
--
-- 用途：批量 HSET 与 EXPIRE 必须原子。拆成两次调用时，进程在中间崩溃会留下
-- 一个写满数据却没有 TTL 的 Hash（永久残留）；而单字段版早就用 Lua 修掉了，
-- 批量版一直没跟上。

local key = KEYS[1]
local argc = #ARGV
if argc < 3 then
    return 0
end
local ttl = tonumber(ARGV[argc])
if not ttl or ttl <= 0 then
    return 0
end

local kvs = {}
for i = 1, argc - 1 do
    kvs[i] = ARGV[i]
end
redis.call('HSET', key, unpack(kvs))
redis.call('EXPIRE', key, ttl)
return 1
