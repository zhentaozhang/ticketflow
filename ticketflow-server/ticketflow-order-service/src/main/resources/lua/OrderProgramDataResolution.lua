--- OrderProgramDataResolution.lua — 支付/取消后的座位与余票收敛
---
--- KEYS[1]: operate_order_status (2=未支付取消, 3=支付, 4=已支付退款)
--- KEYS[2]: 节目 id
--- KEYS[3]: 节目操作流水 hash key 模板
--- KEYS[4]: 流水标识（identifierId_userId）
--- KEYS[5]: 流水类型
--- KEYS[6]: 锁座归属 hash key 模板
--- ARGV[1]: 解除锁定座位列表 JSON（保留兼容，实际以 ARGV[2] 的 lockHashKey 为准）
--- ARGV[2]: 新增/迁移座位 JSON [{seatHashKeyAdd, lockHashKey, seatDataList}]
--- ARGV[3]: 票档数据 JSON [{programTicketRemainNumberHashKey, ticketCategoryId, count}]
--- ARGV[4]: 座位-购票人映射 JSON [{seatId, ticketUserId}]
--- ARGV[5]: 座位/余票 hash 有效期（秒）
--- ARGV[6]: 流水 hash 有效期（秒）
--- ARGV[7]: orderNumber（锁座归属）
--- ARGV[8]: 座位图版本号 key 模板（含 %s/%s，分别填 programId/ticketCategoryId，可空）
---
--- 关键约束：
--- 1) 支付/未支付取消必须校验 owner hash，只有仍归属当前 orderNumber 的座位才允许迁移；
--- 2) 退款没有 LOCK owner（支付时已清理），改为校验 SOLD 源区仍有该座位；
--- 3) 取消/退款时余票只按“真正迁移的座位数”回补；
--- 4) 重复支付/取消/退款、旧消息重放、座位已被新订单占用时，脚本跳过而不是释放别人的座位。

local operate_status = tonumber(KEYS[1])
local program_id = KEYS[2]
local record_hash_key = KEYS[3]
local identifier_id = KEYS[4]
local record_type = KEYS[5]
local owner_key_template = KEYS[6]

local add_seat_data_json_array = cjson.decode(ARGV[2])
local ticket_category_list = cjson.decode(ARGV[3])
local seat_id_and_ticket_user_id_domain_list = cjson.decode(ARGV[4])
local cache_expire_seconds = tonumber(ARGV[5]) or 1800
local record_expire_seconds = tonumber(ARGV[6]) or 604800
local order_number = ARGV[7]
local seat_version_key_template = ARGV[8]
-- 位图权威座位状态：avail_bm / sold_bm / 票档 owner 归属 key 模板
local avail_bm_template = ARGV[9]
local sold_bm_template = ARGV[10]
local owner_cat_template = ARGV[11]
local bitset_enabled = avail_bm_template ~= nil and avail_bm_template ~= ''
    and sold_bm_template ~= nil and sold_bm_template ~= '' and avail_bm_template ~= 'null'


if cache_expire_seconds <= 0 then
    cache_expire_seconds = 1800
end
if record_expire_seconds <= 0 then
    record_expire_seconds = 604800
end
if not order_number or order_number == '' or order_number == 'null' then
    return 0
end

local function apply_expire_if_absent(hash_key, expire_seconds)
    if (redis.call('ttl', hash_key) < 0) then
        redis.call('expire', hash_key, expire_seconds)
    end
end

-- 座位图版本号自增：支付/取消/退款都会让座位在三区之间迁移，
-- 不 bump 的话选座页的 If-None-Match 会一直 304，用户看到的是旧座位图。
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

local owner_key = string.format(owner_key_template, program_id)
--- 退款源区是 SOLD，其余支付/取消的源区都是 LOCK。
-- source_sell_status 记录「移出前这些座位所在的区」对应的 SellStatus 编号（2锁定 / 3已售卖），
-- 只用于写流水里的 beforeStatus；与 d_order_lock_record.lock_status（11/12/13）无关。
local source_is_sold = operate_status == 4
local source_sell_status = source_is_sold and 3 or 2
local released_count_by_category = {}
local seat_records_by_category = {}
local moved_category_keys = {}
local ticket_user_by_seat = {}
for _, item in ipairs(seat_id_and_ticket_user_id_domain_list or {}) do
    if item.seatId ~= nil then
        ticket_user_by_seat[tostring(item.seatId)] = item.ticketUserId
    end
end

for _, add_seat_data in ipairs(add_seat_data_json_array) do
    local target_hash_key = add_seat_data.seatHashKeyAdd
    local lock_hash_key = add_seat_data.lockHashKey
    local filtered_seat_data = {}
    local seat_data_list = add_seat_data.seatDataList or {}

    for i = 1, #seat_data_list, 2 do
        local seat_id_str = seat_data_list[i]
        local seat_json = seat_data_list[i + 1]
        local seat_object_for_status = cjson.decode(seat_json)
        local dense_idx = seat_object_for_status.denseIdx
        local category_id = seat_object_for_status.ticketCategoryId
        local avail_bm_key = nil
        local sold_bm_key = nil
        local owner_cat_key = nil
        if bitset_enabled and dense_idx ~= nil and category_id ~= nil then
            avail_bm_key = string.format(avail_bm_template, program_id, category_id)
            sold_bm_key = string.format(sold_bm_template, program_id, category_id)
            if owner_cat_template and owner_cat_template ~= '' and owner_cat_template ~= 'null' then
                owner_cat_key = string.format(owner_cat_template, program_id, category_id)
            end
        end
        local owner = redis.call('HGET', owner_key, seat_id_str)
        local owner_bm = owner_cat_key and redis.call('HGET', owner_cat_key, tostring(dense_idx)) or nil
        local source_exists = redis.call('HEXISTS', lock_hash_key, seat_id_str)
        local allowed = false
        if bitset_enabled and dense_idx ~= nil then
            if source_is_sold then
                -- 退款：位图 SOLD 位必须仍为 1，且 owner 无残留或仍归本单
                allowed = redis.call('GETBIT', sold_bm_key, dense_idx) == 1
                    and ((not owner_bm) or owner_bm == order_number)
            else
                -- 支付/未支付取消：位图 owner 必须仍归本单
                allowed = owner_bm == order_number
            end
        elseif source_is_sold then
            -- 退款：以 SOLD 源区仍存在该座位作为“这张票确实由本单卖出”的凭据。
            -- 若 owner 仍残留，则必须属于当前订单；正常支付路径已经清掉 owner。
            allowed = source_exists == 1 and ((not owner) or owner == order_number)
        else
            -- 支付/未支付取消：必须仍是当前订单锁定的座位。
            allowed = owner == order_number
        end
        if allowed then
            if bitset_enabled and dense_idx ~= nil then
                if operate_status == 3 then
                    redis.call('SETBIT', avail_bm_key, dense_idx, 0)
                    redis.call('SETBIT', sold_bm_key, dense_idx, 1)
                else
                    redis.call('SETBIT', sold_bm_key, dense_idx, 0)
                    redis.call('SETBIT', avail_bm_key, dense_idx, 1)
                end
                if owner_cat_key then
                    redis.call('HDEL', owner_cat_key, tostring(dense_idx))
                end
            end
            redis.call('HDEL', lock_hash_key, seat_id_str)
            if owner == order_number then
                redis.call('HDEL', owner_key, seat_id_str)
            end
            local already_in_target = redis.call('HEXISTS', target_hash_key, seat_id_str)
            if already_in_target == 0 then
                table.insert(filtered_seat_data, seat_id_str)
                table.insert(filtered_seat_data, seat_json)
            end

            local seat_object = cjson.decode(seat_json)
            local category_key = tostring(seat_object.ticketCategoryId)
            if (operate_status == 2 or source_is_sold) and already_in_target == 0 then
                released_count_by_category[category_key] =
                    (released_count_by_category[category_key] or 0) + 1
            end
            -- 只要座位真的发生了迁移（无论迁到哪一区），版本号就要变。
            moved_category_keys[category_key] = seat_object.ticketCategoryId

            if already_in_target == 0 then
                local seat_record = {
                    ticketCategoryId = seat_object.ticketCategoryId,
                    seatId = seat_object.id,
                    beforeStatus = source_sell_status,
                    afterStatus = seat_object.sellStatus,
                    ticketUserId = ticket_user_by_seat[seat_id_str]
                }
                if not seat_records_by_category[category_key] then
                    seat_records_by_category[category_key] = {}
                end
                table.insert(seat_records_by_category[category_key], seat_record)
            end
        end
    end

    if #filtered_seat_data > 0 then
        redis.call('HMSET', target_hash_key, unpack(filtered_seat_data))
        apply_expire_if_absent(target_hash_key, cache_expire_seconds)
    end
end

local remain_before_by_category = {}
for _, increase_data in ipairs(ticket_category_list) do
    local category_key = tostring(increase_data.ticketCategoryId)
    remain_before_by_category[category_key] = tonumber(redis.call('HGET',
            increase_data.programTicketRemainNumberHashKey, category_key))
end

if operate_status == 2 or source_is_sold then
    for _, increase_data in ipairs(ticket_category_list) do
        local category_key = tostring(increase_data.ticketCategoryId)
        local refund_count = released_count_by_category[category_key] or 0
        if refund_count > 0 then
            redis.call('HINCRBY', increase_data.programTicketRemainNumberHashKey,
                    increase_data.ticketCategoryId, refund_count)
            apply_expire_if_absent(increase_data.programTicketRemainNumberHashKey, cache_expire_seconds)
        end
    end
end

-- 每个票档只生成一条流水，避免跨票档订单出现 N×N 重复记录。
local ticket_category_record_list = {}
for _, ticket_category in ipairs(ticket_category_list) do
    local category_key = tostring(ticket_category.ticketCategoryId)
    local remain_number = remain_before_by_category[category_key]
    local change_amount = 0
    if operate_status == 2 or source_is_sold then
        change_amount = released_count_by_category[category_key] or 0
    end
    ticket_category_record_list[#ticket_category_record_list + 1] = {
        ticketCategoryId = ticket_category.ticketCategoryId,
        beforeAmount = remain_number,
        afterAmount = remain_number and (remain_number + change_amount) or nil,
        changeAmount = change_amount,
        seatRecordList = seat_records_by_category[category_key] or {}
    }
end

for _, ticket_category_id in pairs(moved_category_keys) do
    bump_seat_version(ticket_category_id)
end

local time = redis.call('time')
local current_time_millis = (time[1] * 1000) + math.floor(time[2] / 1000)
local program_record_hash_key = string.format(record_hash_key, program_id)
redis.call('HSET', program_record_hash_key, identifier_id, cjson.encode({
    recordType = record_type,
    timestamp = current_time_millis,
    ticketCategoryRecordList = ticket_category_record_list
}))
apply_expire_if_absent(program_record_hash_key, record_expire_seconds)

return 1