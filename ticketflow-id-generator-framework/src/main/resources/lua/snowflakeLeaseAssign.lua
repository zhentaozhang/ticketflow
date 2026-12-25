--- snowflakeLeaseAssign.lua — 雪花算法 workerId/datacenterId 槽位租约原子申请
--- KEYS[1] : 租约 Hash Key (snowflake:slots:lease)
--- ARGV[1] : instanceId (当前实例唯一标识，如 UUID)
--- ARGV[2] : nowMs (当前时间戳毫秒)
--- ARGV[3] : ttlMs (租约有效期毫秒)
--- ARGV[4] : maxSlots (总槽位数，通常为 1024 = 32 * 32)
--- 返回 : 成功返回 slot 编号 (0 ~ maxSlots-1)；失败返回 -1
---
--- 性能约束：重入检查与空闲槽查找必须在内存里做，不能各写一遍 O(maxSlots) 的
--- HGET 循环（最坏 2*maxSlots 次内部调用，maxSlots=1024 时是 2048 次）。
--- 这里用一次 HGETALL 全量读入内存，两件事都走内存表：
--- 命令数 = O(1) 读 + O(maxSlots) 内存遍历。

local lease_key = KEYS[1]
local instance_id = ARGV[1]
local now_ms = tonumber(ARGV[2])
local ttl_ms = tonumber(ARGV[3])
local max_slots = tonumber(ARGV[4])

if not instance_id or not now_ms or not ttl_ms or not max_slots then
    return -1
end

local new_expire = instance_id .. ":" .. tostring(now_ms + ttl_ms)

-- 一次性读取全部槽位（最多 1024 个 field），避免逐槽 HGET
local all = redis.call('HGETALL', lease_key)

-- 构建 field -> value 的内存映射，同时做重入检查
local holders = {}
for i = 1, #all, 2 do
    local field = all[i]
    local val = all[i + 1]
    holders[field] = val
    local sep = string.find(val, ":")
    if sep then
        local holder = string.sub(val, 1, sep - 1)
        if holder == instance_id then
            -- 重入：当前实例已持有有效 slot，续约并返回
            redis.call('HSET', lease_key, field, new_expire)
            return tonumber(field)
        end
    end
end

-- 查找空闲或租约已过期的 slot（按 slot 顺序遍历内存表）
local candidate = -1
for slot = 0, max_slots - 1 do
    local val = holders[tostring(slot)]
    if not val then
        candidate = slot
        break
    else
        local sep = string.find(val, ":")
        if sep then
            local expire_ms = tonumber(string.sub(val, sep + 1))
            if not expire_ms or expire_ms < now_ms then
                candidate = slot
                break
            end
        else
            -- 格式异常视为可用
            candidate = slot
            break
        end
    end
end

if candidate >= 0 then
    redis.call('HSET', lease_key, tostring(candidate), new_expire)
    return candidate
end

-- 槽位耗尽
return -1
