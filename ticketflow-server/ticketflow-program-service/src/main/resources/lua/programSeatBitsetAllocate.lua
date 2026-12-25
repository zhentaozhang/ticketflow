--- programSeatBitsetAllocate.lua — Bitset 紧凑座位分配（显式选座 + 自动防孤座连座）
---
--- KEYS[1]: avail_bm（bit=1 可售 NO_SOLD）
--- KEYS[2]: sold_bm（bit=1 已售 SOLD）
--- KEYS[3]: owner_hash（denseIdx -> orderNumber，按票档拆分）
--- KEYS[4]: remain_hash（field=ticketCategoryId, value=余票）
--- KEYS[5]: seat_version_key（可空）
--- ARGV[1]: mode: explicit | auto
--- ARGV[2]: ticketCategoryId
--- ARGV[3]: orderNumber
--- ARGV[4]: needCount（需分配座位数）
--- ARGV[5]: explicitIndices JSON 数组（explicit 模式）
--- ARGV[6]: segments 描述符：totalSeats|segStart:segLen,segStart:segLen,...
--- 返回：{"code":0,"denseIndices":[...]} 或 {"code":错误码}

local avail_key = KEYS[1]
local sold_key = KEYS[2]
local owner_key = KEYS[3]
local remain_key = KEYS[4]
local version_key = KEYS[5]

local mode = ARGV[1]
local category_id = ARGV[2]
local order_number = ARGV[3]
local need_count = tonumber(ARGV[4])
local explicit_json = ARGV[5]
local descriptor = ARGV[6]

local function result(code, indices)
    local body = '{"code":' .. tostring(code)
    if indices then
        body = body .. ',"denseIndices":['
        for i, v in ipairs(indices) do
            if i > 1 then body = body .. ',' end
            body = body .. tostring(v)
        end
        body = body .. ']'
    end
    return body .. '}'
end

local function getbit_keystring(key, idx)
    local byte_index = math.floor(idx / 8) + 1
    local bit_pos = 7 - (idx % 8)
    local raw = redis.call('GET', key)
    if not raw or #raw < byte_index then
        return 0
    end
    local b = string.byte(raw, byte_index)
    if not b then
        return 0
    end
    return math.floor(b / (2 ^ bit_pos)) % 2
end

local function getbit_from_raw(raw, idx)
    local byte_index = math.floor(idx / 8) + 1
    local bit_pos = 7 - (idx % 8)
    if #raw < byte_index then
        return 0
    end
    local b = string.byte(raw, byte_index)
    return math.floor(b / (2 ^ bit_pos)) % 2
end

local function commit_indices(indices)
    for _, idx in ipairs(indices) do
        redis.call('SETBIT', avail_key, idx, 0)
        redis.call('HSET', owner_key, tostring(idx), order_number)
    end
    redis.call('HINCRBY', remain_key, category_id, -#indices)
    if version_key and version_key ~= '' then
        redis.call('INCR', version_key)
    end
end

local remain = tonumber(redis.call('HGET', remain_key, category_id))
if not remain or remain < need_count then
    return result(300307)
end

if mode == 'explicit' then
    local indices = cjson.decode(explicit_json)
    local seen = {}
    if #indices ~= need_count then
        return result(300101)
    end
    for _, idx in ipairs(indices) do
        if seen[idx] then
            return result(300308)
        end
        seen[idx] = true
        if getbit_keystring(avail_key, idx) == 0 then
            if getbit_keystring(sold_key, idx) == 1 then
                return result(300302)
            end
            return result(300301)
        end
    end
    commit_indices(indices)
    return result(0, indices)
elseif mode == 'auto' then
    local raw = redis.call('GET', avail_key)
    if not raw or #raw == 0 then
        return result(300602)
    end
    local segments = {}
    local sep = string.find(descriptor, '|', 1, true)
    if not sep then
        return result(300101)
    end
    local seg_text = string.sub(descriptor, sep + 1)
    for seg in string.gmatch(seg_text, '([^,]+)') do
        local start_str, len_str = string.match(seg, '^(%d+):(%d+)$')
        if start_str and len_str then
            table.insert(segments, { startBit = tonumber(start_str), length = tonumber(len_str) })
        end
    end
    if #segments == 0 then
        return result(300301)
    end

    local tail = tonumber(string.sub(order_number, -6)) or 0
    local start_seg = (tail % #segments) + 1
    local tier0 = nil
    local tier1 = nil
    local tier2 = nil

    for offset = 0, #segments - 1 do
        local seg = segments[((start_seg - 1 + offset) % #segments) + 1]
        local run_start = -1
        local run_len = 0
        for i = seg.startBit, seg.startBit + seg.length do
            local is_free = false
            if i < seg.startBit + seg.length then
                is_free = getbit_from_raw(raw, i) == 1
            end
            if is_free then
                if run_start < 0 then run_start = i end
                run_len = run_len + 1
            else
                if run_len >= need_count then
                    if run_len == need_count and not tier0 then
                        tier0 = { startIdx = run_start, count = need_count }
                    elseif run_len >= need_count + 2 and not tier1 then
                        tier1 = { startIdx = run_start, count = need_count }
                    elseif run_len == need_count + 1 and not tier2 then
                        tier2 = { startIdx = run_start, count = need_count }
                    end
                end
                run_start = -1
                run_len = 0
            end
        end
        if tier0 then
            break
        end
    end

    local chosen = tier0 or tier1 or tier2
    if not chosen then
        return result(300301)
    end
    local indices = {}
    for i = 0, need_count - 1 do
        table.insert(indices, chosen.startIdx + i)
    end
    commit_indices(indices)
    return result(0, indices)
end

return result(300101)
