--- OrderProgramDataResolution.lua — 支付/取消/退款后的位图座位与余票收敛（Bitset 权威）
---
--- KEYS[1] : operate_order_status (2=未支付取消, 3=支付, 4=已支付退款)
--- KEYS[2] : 节目 id
--- KEYS[3] : 节目操作流水 hash key 模板
--- KEYS[4] : 流水标识（identifierId_userId）
--- KEYS[5] : 流水类型
--- ARGV[1] : 未使用（固定占位，保持 ARGV 下标对齐）
--- ARGV[2] : 座位数据 JSON [{seatDataList: [seatId, seatJson, ...]}]
--- ARGV[3] : 票档数据 JSON [{programTicketRemainNumberHashKey, ticketCategoryId, count}]
--- ARGV[4] : 座位-购票人映射 JSON [{seatId, ticketUserId}]
--- ARGV[5] : 座位缓存有效秒
--- ARGV[6] : 流水 hash 有效期（秒）
--- ARGV[7] : orderNumber
--- ARGV[8] : 座位图版本号 key 模板
--- ARGV[9] : avail_bm key 模板
--- ARGV[10] : sold_bm key 模板
--- ARGV[11] : 票档 owner_cat key 模板
---
--- 权威座位状态：
--- 支付(3)：owner_cat == orderNumber → avail=0, sold=1, 清 owner；
--- 取消(2)：owner_cat == orderNumber → sold=0, avail=1, 清 owner；
--- 退款(4)：sold_bm==1 且 owner 为空或本单 → sold=0, avail=1, 清 owner。
--- 余票只按真正迁移的座位数回补（取消/退款）。
--- 返回：1 = 已处理；0 = 订单号缺失（未执行任何变更）。

local operate_status = tonumber(KEYS[1])
local program_id = KEYS[2]
local record_hash_key = KEYS[3]
local identifier_id = KEYS[4]
local record_type = KEYS[5]

local add_seat_data_json_array = cjson.decode(ARGV[2])
local ticket_category_list = cjson.decode(ARGV[3])
local seat_id_and_ticket_user_id_domain_list = cjson.decode(ARGV[4])
local cache_expire_seconds = tonumber(ARGV[5]) or 1800
local record_expire_seconds = tonumber(ARGV[6]) or 604800
local order_number = ARGV[7]
local seat_version_key_template = ARGV[8]
local avail_bm_template = ARGV[9]
local sold_bm_template = ARGV[10]
local owner_cat_template = ARGV[11]

if cache_expire_seconds <= 0 then cache_expire_seconds = 1800 end
if record_expire_seconds <= 0 then record_expire_seconds = 604800 end
if not order_number or order_number == '' or order_number == 'null' then
    return 0
end

local function apply_expire_if_absent(hash_key, expire_seconds)
    if (redis.call('ttl', hash_key) < 0) then
        redis.call('expire', hash_key, expire_seconds)
    end
end

local function bump_seat_version(ticket_category_id)
    if not seat_version_key_template or seat_version_key_template == '' then
        return
    end
    local program_version_key = string.format(seat_version_key_template, program_id, 'all')
    redis.call('incr', program_version_key)
    apply_expire_if_absent(program_version_key, cache_expire_seconds)
    local version_key = string.format(seat_version_key_template, program_id, ticket_category_id)
    redis.call('incr', version_key)
    apply_expire_if_absent(version_key, cache_expire_seconds)
end

local source_is_sold = operate_status == 4
local source_sell_status = source_is_sold and 3 or 2
-- 退款(4) 以「sold 位=1 且 owner 为空或本单」判定归属；取消(2) 以 owner 归属本单判定；
-- 支付(3) 同样要求 owner 归属本单。实际迁移的座位数按票档累计，用于回补余票与写流水。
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
    local seat_data_list = add_seat_data.seatDataList or {}
    for i = 1, #seat_data_list, 2 do
        local seat_id_str = seat_data_list[i]
        local seat_json = seat_data_list[i + 1]
        local seat_object = cjson.decode(seat_json)
        local dense_idx = seat_object.denseIdx
        local category_id = seat_object.ticketCategoryId
        if dense_idx ~= nil and category_id ~= nil then
            local avail_bm_key = string.format(avail_bm_template, program_id, category_id)
            local sold_bm_key = string.format(sold_bm_template, program_id, category_id)
            local owner_cat_key = string.format(owner_cat_template, program_id, category_id)
            local owner_bm = redis.call('HGET', owner_cat_key, tostring(dense_idx))
            local allowed = false
            if source_is_sold then
                allowed = redis.call('GETBIT', sold_bm_key, dense_idx) == 1
                    and ((not owner_bm) or owner_bm == order_number)
            else
                allowed = owner_bm == order_number
            end
            if allowed then
                if operate_status == 3 then
                    redis.call('SETBIT', avail_bm_key, dense_idx, 0)
                    redis.call('SETBIT', sold_bm_key, dense_idx, 1)
                else
                    redis.call('SETBIT', sold_bm_key, dense_idx, 0)
                    redis.call('SETBIT', avail_bm_key, dense_idx, 1)
                end
                redis.call('HDEL', owner_cat_key, tostring(dense_idx))

                local category_key = tostring(category_id)
                moved_category_keys[category_key] = category_id
                if operate_status == 2 or source_is_sold then
                    released_count_by_category[category_key] =
                        (released_count_by_category[category_key] or 0) + 1
                end
                local seat_record = {
                    ticketCategoryId = category_id,
                    seatId = seat_object.id or seat_id_str,
                    beforeStatus = source_sell_status,
                    afterStatus = operate_status == 3 and 3 or 1,
                    ticketUserId = ticket_user_by_seat[seat_id_str]
                }
                if not seat_records_by_category[category_key] then
                    seat_records_by_category[category_key] = {}
                end
                table.insert(seat_records_by_category[category_key], seat_record)
            end
        end
    end
end

-- 先记录变更前余票，再按实际迁移座位数回补（仅取消/退款）；支付不增加余票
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

-- 只有发生座位迁移的票档才递增版本号（all 与票档维度）
for _, ticket_category_id in pairs(moved_category_keys) do
    bump_seat_version(ticket_category_id)
end

-- 写节目操作流水（含票档余票前后值与座位明细），默认保留 7 天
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
