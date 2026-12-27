--- programSeatDarkPoolRollback.lua — 暗池撮合后建单失败/候补无效时回滚座位归属
--- KEYS[1] : avail_bm
--- KEYS[2] : owner_hash
--- ARGV[1] : releasedIndices JSON 数组（denseIdx）
--- ARGV[2] : orderNumber（预生成订单号）
--- 返回 : 实际回滚的座位数（仅 owner 仍等于该预生成订单号的座位会被回滚）
local avail_key = KEYS[1]
local owner_key = KEYS[2]
local released = cjson.decode(ARGV[1])
local order_number = ARGV[2]
local count = 0
-- 只回滚 owner 仍等于该预生成订单号的座位，避免误释放已被新订单占用的座位
for _, idx in ipairs(released) do
    local owner = redis.call('HGET', owner_key, tostring(idx))
    if owner and owner == order_number then
        redis.call('SETBIT', avail_key, idx, 1)
        redis.call('HDEL', owner_key, tostring(idx))
        count = count + 1
    end
end
return count
