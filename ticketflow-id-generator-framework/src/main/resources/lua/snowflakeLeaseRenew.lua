--- snowflakeLeaseRenew.lua — 雪花算法 workerId/datacenterId 槽位租约原子续约
--- KEYS[1] : 租约 Hash Key (snowflake:slots:lease)
--- ARGV[1] : slot 编号 (0 ~ 1023)
--- ARGV[2] : instanceId (当前实例唯一标识)
--- ARGV[3] : nowMs (当前时间戳毫秒)
--- ARGV[4] : ttlMs (续期毫秒)
--- 返回 : 1 = 续租成功，0 = 续租失败（槽位已丢失或被抢占）

local lease_key = KEYS[1]
local slot = ARGV[1]
local instance_id = ARGV[2]
local now_ms = tonumber(ARGV[3])
local ttl_ms = tonumber(ARGV[4])

if not slot or not instance_id or not now_ms or not ttl_ms then
    return 0
end

local val = redis.call('HGET', lease_key, tostring(slot))
if val then
    local sep = string.find(val, ":")
    if sep then
        local holder = string.sub(val, 1, sep - 1)
        if holder == instance_id then
            redis.call('HSET', lease_key, tostring(slot), instance_id .. ":" .. tostring(now_ms + ttl_ms))
            return 1
        end
    end
end

return 0
