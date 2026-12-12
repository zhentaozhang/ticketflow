--- programDataResolution.lua — 下单后失败回滚（座位 + 余票）
---
--- KEYS[1]: 订单目标状态（1=锁定，2=取消）
--- KEYS[2]: 锁座归属 hash key 模板（含 {programId}）
--- KEYS[3]: programId
--- ARGV[1]: 票档增量列表 [{programTicketRemainNumberHashKey, ticketCategoryId, count}]
--- ARGV[2]: 需删除座位列表 [{seatHashKeyDel, seatIdList}]
--- ARGV[3]: 需新增/更新座位列表 [{seatHashKeyAdd, lockHashKey, seatDataList}]
--- ARGV[4]: 座位/余票 hash 的有效期（秒）
--- ARGV[5]: orderNumber
--- ARGV[6]: 座位图版本号 key 模板（含 %s/%s，分别填 programId/ticketCategoryId，可空）
---
--- 取消回滚只有在 owner hash 中仍记录当前 orderNumber 时才允许执行。
--- 这样即使同一个 DISCARD/PENDING 记录被消费两次，或者座位已经被新订单锁定，
--- 也不会把别人的锁释放掉。owner 已经不存在时视为“已释放/历史数据”，直接跳过。

local operate_status = tonumber(KEYS[1])
local owner_key_template = KEYS[2]
local program_id = KEYS[3]
local ticket_category_list = cjson.decode(ARGV[1])
local del_seat_list = cjson.decode(ARGV[2])
local add_seat_data_list = cjson.decode(ARGV[3])
local cache_expire_seconds = ARGV[4] and tonumber(ARGV[4]) or 1800
local order_number = ARGV[5]
local seat_version_key_template = ARGV[6]

if not cache_expire_seconds or cache_expire_seconds <= 0 then
    cache_expire_seconds = 1800
end

local function apply_expire_if_absent(hash_key, expire_seconds)
    if (redis.call('ttl', hash_key) < 0) then
        redis.call('expire', hash_key, expire_seconds)
    end
end

-- 座位图版本号自增：座位一旦在三个区之间迁移，版本就要变，
-- 否则选座页带 If-None-Match 的增量拉取会一直拿到 304，看到的是过期座位图。
local function bump_seat_version(ticket_category_id)
    if not seat_version_key_template or seat_version_key_template == '' then
        return
    end
    -- 节目级版本（选座页 ETag）与票档级版本一起自增。
    local program_version_key = string.format(seat_version_key_template, program_id, 'all')
    redis.call('incr', program_version_key)
    apply_expire_if_absent(program_version_key, cache_expire_seconds)
    local version_key = string.format(seat_version_key_template, program_id, ticket_category_id)
    redis.call('incr', version_key)
    apply_expire_if_absent(version_key, cache_expire_seconds)
end

if operate_status == 1 then
    -- 兼容旧的“锁定”语义。当前下单锁座已经走 programDataCreateOrderResolution.lua，
    -- 这里只保留给历史调用/测试，不承担新链路的归属校验。
    for _, increase_data in ipairs(ticket_category_list) do
        redis.call('HINCRBY', increase_data.programTicketRemainNumberHashKey,
                increase_data.ticketCategoryId, increase_data.count)
        apply_expire_if_absent(increase_data.programTicketRemainNumberHashKey, cache_expire_seconds)
    end
    for _, seat in pairs(del_seat_list) do
        if seat.seatIdList and #seat.seatIdList > 0 then
            redis.call('HDEL', seat.seatHashKeyDel, unpack(seat.seatIdList))
        end
    end
    for _, seat in pairs(add_seat_data_list) do
        if seat.seatDataList and #seat.seatDataList > 0 then
            redis.call('HMSET', seat.seatHashKeyAdd, unpack(seat.seatDataList))
            apply_expire_if_absent(seat.seatHashKeyAdd, cache_expire_seconds)
        end
    end
    for _, increase_data in ipairs(ticket_category_list) do
        bump_seat_version(increase_data.ticketCategoryId)
    end
    return 1
end

if operate_status ~= 2 then
    return 0
end

if not order_number or order_number == '' or order_number == 'null' then
    return 0
end

local owner_key = string.format(owner_key_template, program_id)
-- 实际迁移的座位总数：0 表示「一个都没动」（例如座位已不属于本单），
-- 调用方据此区分「回滚完成」与「回滚被跳过」，而不是把两种情形都当成功。
local migrated_seat_count = 0
local released_count_by_category = {}

-- 逐个座位做 owner 校验；只有仍属于当前订单的座位才允许 LOCK -> NO_SOLD。
for _, add_seat_data in ipairs(add_seat_data_list) do
    local lock_hash_key = add_seat_data.lockHashKey
    local target_hash_key = add_seat_data.seatHashKeyAdd
    local filtered_seat_data = {}
    local seat_data_list = add_seat_data.seatDataList or {}
    for i = 1, #seat_data_list, 2 do
        local seat_id = seat_data_list[i]
        local seat_json = seat_data_list[i + 1]
        local owner = redis.call('HGET', owner_key, seat_id)
        if owner == order_number then
            -- 写回的座位 JSON 优先取锁定区的原始值：调用方可能只传了 id/票档（例如孤儿回收），
            -- 用它覆盖 NO_SOLD 区会把 price/rowCode/colCode 抹成 null，座位回到可售池后
            -- 选座页 NPE、下次下单 Lua 读到 seat_vo.price=nil 直接报错。这是一次不可逆的数据污染。
            local existing_seat_json = redis.call('HGET', lock_hash_key, seat_id)
            if existing_seat_json then
                seat_json = existing_seat_json
            end
            redis.call('HDEL', lock_hash_key, seat_id)
            redis.call('HDEL', owner_key, seat_id)
            local already_in_target = redis.call('HEXISTS', target_hash_key, seat_id)
            if already_in_target == 0 then
                table.insert(filtered_seat_data, seat_id)
                table.insert(filtered_seat_data, seat_json)
                local seat_object = cjson.decode(seat_json)
                local category_key = tostring(seat_object.ticketCategoryId)
                migrated_seat_count = migrated_seat_count + 1
                released_count_by_category[category_key] =
                    (released_count_by_category[category_key] or 0) + 1
            end
        end
    end
    if #filtered_seat_data > 0 then
        redis.call('HMSET', target_hash_key, unpack(filtered_seat_data))
        apply_expire_if_absent(target_hash_key, cache_expire_seconds)
    end
end

-- 回补数量只按真正迁移的座位数计算，绝不使用请求里的 count。
for _, increase_data in ipairs(ticket_category_list) do
    local category_key = tostring(increase_data.ticketCategoryId)
    local count = released_count_by_category[category_key] or 0
    if count > 0 then
        redis.call('HINCRBY', increase_data.programTicketRemainNumberHashKey,
                increase_data.ticketCategoryId, count)
        apply_expire_if_absent(increase_data.programTicketRemainNumberHashKey, cache_expire_seconds)
        bump_seat_version(increase_data.ticketCategoryId)
    end
end

return migrated_seat_count