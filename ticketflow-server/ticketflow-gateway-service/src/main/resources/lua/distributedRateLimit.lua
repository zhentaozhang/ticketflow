--- distributedRateLimit.lua — 网关分布式限流：一个 Redis Hash 内维护全局桶与多个路由桶。
---
--- KEYS[1] : 共享 Hash key（所有网关副本一致，单 slot，兼容 Redis Cluster）
--- ARGV[1] : nowMs
--- ARGV[2] : requested
--- ARGV[3..] : bucketName, replenishRate, burstCapacity 三元组
---
--- 所有桶先统一判定，全部满足才扣减；任意一个拒绝时不消耗其它桶的令牌。
--- 返回 : 1=放行，0=拒绝，-1=参数非法（调用方 fail-open）

local nowMs = tonumber(ARGV[1])
local requested = tonumber(ARGV[2])
if not nowMs or nowMs <= 0 or not requested or requested <= 0 then
    return -1
end

local bucketCount = math.floor((#ARGV - 2) / 3)
if bucketCount < 1 then
    return -1
end

-- 第一阶段：逐桶按时间差补令牌并判定，只计算不写回；任一桶不足立即返回 0，不消耗任何桶的令牌
local buckets = {}
local maxTtl = 1
for i = 1, bucketCount do
    local base = 3 + (i - 1) * 3
    local name = ARGV[base]
    local replenish = tonumber(ARGV[base + 1])
    local capacity = tonumber(ARGV[base + 2])
    if not name or name == '' or not replenish or replenish <= 0
            or not capacity or capacity <= 0 then
        return -1
    end

    local tokensField = 'tokens:' .. name
    local tsField = 'ts:' .. name
    local state = redis.call('HMGET', KEYS[1], tokensField, tsField)
    local tokens = tonumber(state[1]) or capacity
    local lastMs = tonumber(state[2]) or nowMs
    local deltaSeconds = math.max(0, nowMs - lastMs) / 1000.0
    tokens = math.min(capacity, tokens + deltaSeconds * replenish)
    if tokens < requested then
        return 0
    end

    buckets[i] = {
        tokensField = tokensField,
        tsField = tsField,
        tokens = tokens - requested,
        replenish = replenish,
        capacity = capacity,
    }
    local ttl = math.ceil(capacity / replenish * 2)
    if ttl > maxTtl then
        maxTtl = ttl
    end
end

-- 第二阶段：所有桶都满足才统一写回剩余令牌与时间戳，并刷新整个 Hash 的 TTL（容量/速率*2，至少 1 秒）
for i = 1, bucketCount do
    local bucket = buckets[i]
    redis.call('HSET', KEYS[1], bucket.tokensField, bucket.tokens, bucket.tsField, nowMs)
end
redis.call('EXPIRE', KEYS[1], maxTtl)
return 1
