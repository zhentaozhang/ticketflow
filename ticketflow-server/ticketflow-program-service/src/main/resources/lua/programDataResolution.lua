--- programDataResolution.lua — 下单失败/丢弃订单的位图回滚（Bitset 权威）
---
--- ARGV[1] : 座位图版本号 key 模板
--- ARGV[2] : programId
--- ARGV[3] : orderNumber
--- ARGV[4] : 分组 JSON [{ownerCatKey, availKey, soldKey, remainKey, ticketCategoryId, indices:[...]}]
---
--- 仅当 owner_cat[denseIdx] == orderNumber 时释放：
--- avail=1, sold=0, 清 owner；按实际释放数回补余票；回滚成功返回总迁移座位数。

local version_template = ARGV[1]
local program_id = ARGV[2]
local order_number = ARGV[3]
local groups = cjson.decode(ARGV[4])

-- 无订单号直接返回 0：避免误释放无主座位
if not order_number or order_number == '' or order_number == 'null' then
    return 0
end

local cache_expire_seconds = 1800
local total = 0

local function apply_expire_if_absent(key)
    if redis.call('ttl', key) < 0 then
        redis.call('expire', key, cache_expire_seconds)
    end
end

-- 只释放 owner_cat 归属本单的座位：avail=1、sold=0、清 owner；
-- 按票档累计实际释放数回补余票并递增版本号，避免把已被新订单锁定的座位误释放。
for _, group in ipairs(groups) do
    local released = 0
    for _, idx in ipairs(group.indices or {}) do
        local owner = redis.call('HGET', group.ownerCatKey, tostring(idx))
        if owner == order_number then
            redis.call('SETBIT', group.availKey, idx, 1)
            redis.call('SETBIT', group.soldKey, idx, 0)
            redis.call('HDEL', group.ownerCatKey, tostring(idx))
            released = released + 1
        end
    end
    if released > 0 then
        redis.call('HINCRBY', group.remainKey, tostring(group.ticketCategoryId), released)
        apply_expire_if_absent(group.remainKey)
        if version_template and version_template ~= '' then
            local all_key = string.format(version_template, program_id, 'all')
            redis.call('INCR', all_key)
            apply_expire_if_absent(all_key)
            local cat_key = string.format(version_template, program_id, group.ticketCategoryId)
            redis.call('INCR', cat_key)
            apply_expire_if_absent(cat_key)
        end
        total = total + released
    end
end

return total
