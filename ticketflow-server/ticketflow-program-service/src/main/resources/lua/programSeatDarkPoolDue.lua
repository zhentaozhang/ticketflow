--- programSeatDarkPoolDue.lua — 取出到期的暗池回流任务并移除
--- KEYS[1] : darkpool_delayed_zset
--- ARGV[1] : nowMs
--- ARGV[2] : limit
--- 返回 : JSON 数组 ["programId:categoryId", ...]

local key = KEYS[1]
local now_ms = tonumber(ARGV[1]) or 0
local limit = tonumber(ARGV[2]) or 50
-- 先取出并移除到期任务（避免多实例重复处理），再返回 JSON 数组
local due = redis.call('ZRANGEBYSCORE', key, '-inf', now_ms, 'LIMIT', 0, limit)
for _, member in ipairs(due) do
    redis.call('ZREM', key, member)
end
local out = {}
for _, member in ipairs(due) do
    table.insert(out, string.format('"%s"', member))
end
return '[' .. table.concat(out, ',') .. ']'
