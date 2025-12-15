-- 网关全局分布式限流：单 key 令牌桶（只用一个 key，兼容 Redis Cluster 的 slot 限制）。
--
-- KEYS[1] : 全局共享的桶 key（所有网关副本指向同一个 key，阈值不随副本数放大）
-- ARGV[1] : replenishRate，每秒补充的令牌数（稳态 QPS 上限）
-- ARGV[2] : burstCapacity，桶容量（瞬时突发上限）
-- ARGV[3] : nowMs，调用方传入的毫秒时间戳（避免脚本内 TIME 在旧版 Redis 复制模式下的限制）
-- ARGV[4] : requested，本次消耗的令牌数（默认 1）
--
-- 返回：1 = 放行，0 = 拒绝，-1 = 参数非法（调用方按 fail-open 处理并告警）

local replenish = tonumber(ARGV[1])
local capacity = tonumber(ARGV[2])
local nowMs = tonumber(ARGV[3])
local requested = tonumber(ARGV[4])

if not replenish or replenish <= 0 or not capacity or capacity <= 0
        or not nowMs or nowMs <= 0 or not requested or requested <= 0 then
    return -1
end

local state = redis.call('HMGET', KEYS[1], 'tokens', 'ts')
local tokens = tonumber(state[1]) or capacity
local lastMs = tonumber(state[2]) or nowMs

-- 应用侧时钟可能存在小幅回拨；delta 夹到 0，避免回拨把桶「倒扣」成负值。
local deltaSeconds = math.max(0, nowMs - lastMs) / 1000.0
tokens = math.min(capacity, tokens + deltaSeconds * replenish)

local allowed = 0
if tokens >= requested then
    allowed = 1
    tokens = tokens - requested
end

redis.call('HSET', KEYS[1], 'tokens', tokens, 'ts', nowMs)
-- 桶装满所需时间的 2 倍作为空闲过期，避免限流 key 永久占用内存。
local ttl = math.ceil(capacity / replenish * 2)
if ttl < 1 then
    ttl = 1
end
redis.call('EXPIRE', KEYS[1], ttl)
return allowed
