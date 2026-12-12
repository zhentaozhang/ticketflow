-- putHashMapWithExpire.lua — 批量写 Hash 并原子设置整 key 过期时间
-- KEYS[1] : Hash Key
-- ARGV[1..n-1] : field1, value1, field2, value2, ...
-- ARGV[n] : ttl 秒（> 0，由 Java 侧兜底）
-- 返回 : 1 = 成功；0 = 参数非法
--
-- 用途：批量 HSET 与 EXPIRE 必须原子。拆成两次调用时，进程在中间崩溃会留下
-- 一个写满数据却没有 TTL 的 Hash（永久残留）；而单字段版早就用 Lua 修掉了，
-- 批量版一直没跟上。
--
-- 为什么要分块：Lua 的 unpack 受 LUAI_MAXCSTACK（约 8000）限制，
-- 一次展开全部字段会让「字段数 > ~4000」的大 Hash 直接报 too many results to unpack，
-- 而真实调用点（整票档座位表、整场对账记录）恰好能到上万条。分块后仍是同一次脚本执行，
-- 原子性不变。

local key = KEYS[1]
local argc = #ARGV
if argc < 3 then
    return 0
end
local ttl = tonumber(ARGV[argc])
if not ttl or ttl <= 0 then
    return 0
end

-- 每次最多展开 400 个参数（=200 对 field/value，远低于 LUAI_MAXCSTACK 的 8000 栈上限）
local CHUNK = 400
local last = argc - 1
local i = 1
while i <= last do
    local stop = i + CHUNK - 1
    if stop > last then
        stop = last
    end
    local chunk = {}
    local n = 1
    for j = i, stop do
        chunk[n] = ARGV[j]
        n = n + 1
    end
    redis.call('HSET', key, unpack(chunk))
    i = stop + 1
end

redis.call('EXPIRE', key, ttl)
return 1