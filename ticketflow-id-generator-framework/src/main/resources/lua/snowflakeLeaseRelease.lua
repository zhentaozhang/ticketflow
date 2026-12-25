--- snowflakeLeaseRelease.lua — 雪花算法 workerId/datacenterId 槽位租约原子主动释放
--- KEYS[1] : 租约 Hash Key (snowflake:slots:lease)
--- ARGV[1] : slot 编号 (0 ~ 1023)
--- ARGV[2] : instanceId (当前实例唯一标识)
--- 返回 : 1 = 释放成功，0 = 释放失败（非持有者或已被删除）

local lease_key = KEYS[1]
local slot = ARGV[1]
local instance_id = ARGV[2]

if not slot or not instance_id then
    return 0
end

local val = redis.call('HGET', lease_key, tostring(slot))
if val then
    local sep = string.find(val, ":")
    if sep then
        local holder = string.sub(val, 1, sep - 1)
        if holder == instance_id then
            redis.call('HDEL', lease_key, tostring(slot))
            return 1
        end
    end
end

return 0
