--- programSeatDarkPoolMatch.lua — 候补暗池有界窗口撮合与原子过户
--- KEYS[1] : darkpool_bm
--- KEYS[2] : avail_bm
--- KEYS[3] : owner_hash
--- KEYS[4] : waitlist_zset
--- KEYS[5] : darkpool_delayed_zset
--- ARGV[1] : releasedIndices JSON 数组（本次退票/关单释放的 denseIdx）
--- ARGV[2] : segments 描述符：totalSeats|segStart:segLen,...
--- ARGV[3] : 窗口大小（默认 20）
--- ARGV[4] : programId（写入延迟队列用）
--- ARGV[5] : ticketCategoryId（写入延迟队列用）
--- 返回 : JSON {"code":0,"matched":[{"member":"..","orderNumber":"..","indices":[..]}]}

local dark_key = KEYS[1]
local avail_key = KEYS[2]
local owner_key = KEYS[3]
local zset_key = KEYS[4]
local delayed_key = KEYS[5]

local released = cjson.decode(ARGV[1])
local descriptor = ARGV[2]
local window = tonumber(ARGV[3]) or 20

local function getbit_raw(key, idx)
    local raw = redis.call('GET', key)
    local byte_index = math.floor(idx / 8) + 1
    local bit_pos = 7 - (idx % 8)
    if not raw or #raw < byte_index then
        return 0
    end
    local b = string.byte(raw, byte_index)
    return math.floor(b / (2 ^ bit_pos)) % 2
end

local function parse_segments(desc)
    local segments = {}
    local sep = string.find(desc, '|', 1, true)
    if not sep then return segments end
    local text = string.sub(desc, sep + 1)
    for seg in string.gmatch(text, '([^,]+)') do
        local s, l = string.match(seg, '^(%d+):(%d+)$')
        if s and l then
            table.insert(segments, { startBit = tonumber(s), length = tonumber(l) })
        end
    end
    return segments
end

local function find_contiguous(count, segments)
    for _, seg in ipairs(segments) do
        local run_start = -1
        local run_len = 0
        for i = seg.startBit, seg.startBit + seg.length do
            local free = false
            if i < seg.startBit + seg.length then
                free = getbit_raw(dark_key, i) == 1
            end
            if free then
                if run_start < 0 then run_start = i end
                run_len = run_len + 1
            else
                if run_len >= count then
                    local idxs = {}
                    for j = 0, count - 1 do table.insert(idxs, run_start + j) end
                    return idxs
                end
                run_start = -1
                run_len = 0
            end
        end
    end
    return nil
end

local function find_any(count)
    local idxs = {}
    local raw = redis.call('GET', dark_key)
    if not raw then return nil end
    local total = #raw * 8
    for i = 0, total - 1 do
        if #idxs >= count then break end
        if getbit_raw(dark_key, i) == 1 then
            table.insert(idxs, i)
        end
    end
    if #idxs < count then return nil end
    return idxs
end

-- 1. 释放座位进入暗池：avail=0，darkpool=1，清 owner
for _, idx in ipairs(released) do
    redis.call('SETBIT', avail_key, idx, 0)
    redis.call('SETBIT', dark_key, idx, 1)
    redis.call('HDEL', owner_key, tostring(idx))
end

-- 2. 有界窗口探测队头最多 window 条候补（防队头阻塞）
local candidates = redis.call('ZRANGE', zset_key, 0, window - 1)
local segments = parse_segments(descriptor)
local matched = {}
local matched_members = {}

for _, member in ipairs(candidates) do
    local parts = {}
    for p in string.gmatch(member, '([^:]+)') do table.insert(parts, p) end
    if #parts >= 5 then
        local count = tonumber(parts[3])
        local require_contiguous = tonumber(parts[4])
        local pre_order = parts[5]
        local dark_count = 0
        local raw = redis.call('GET', dark_key)
        if raw then
            for bi = 1, #raw do
                local b = string.byte(raw, bi)
                for k = 0, 7 do
                    if math.floor(b / (2 ^ (7 - k))) % 2 == 1 then
                        dark_count = dark_count + 1
                    end
                end
            end
        end
        if count and dark_count >= count then
            local idxs = nil
            if require_contiguous == 1 then
                idxs = find_contiguous(count, segments)
            else
                idxs = find_any(count)
            end
            if idxs then
                for _, idx in ipairs(idxs) do
                    redis.call('SETBIT', dark_key, idx, 0)
                    redis.call('HDEL', owner_key, tostring(idx))
                    redis.call('HSET', owner_key, tostring(idx), pre_order)
                end
                local idx_json = table.concat(idxs, ',')
                table.insert(matched, string.format(
                    '{"member":"%s","orderNumber":"%s","count":%d,"indices":[%s]}',
                    member, pre_order, count, idx_json))
                table.insert(matched_members, member)
            end
        end
    end
end

for _, member in ipairs(matched_members) do
    redis.call('ZREM', zset_key, member)
end

-- 暗池仍有未匹配座位：写入延迟回流队列（5~15s 随机抖动，防整点狙击）
if delayed_key and delayed_key ~= '' then
    local remaining = 0
    local raw_dark = redis.call('GET', dark_key)
    if raw_dark then
        for bi = 1, #raw_dark do
            local b = string.byte(raw_dark, bi)
            for k = 0, 7 do
                if math.floor(b / (2 ^ (7 - k))) % 2 == 1 then
                    remaining = remaining + 1
                end
            end
        end
    end
    if remaining > 0 and ARGV[4] and ARGV[5] then
        local t = redis.call('TIME')
        local now_ms = t[1] * 1000 + math.floor(t[2] / 1000)
        local jitter = now_ms % 10000
        redis.call('ZADD', delayed_key, now_ms + 5000 + jitter, ARGV[4] .. ':' .. ARGV[5])
    end
end

return '{"code":0,"matched":[' .. table.concat(matched, ',') .. ']}'
