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
local masks = {128, 64, 32, 16, 8, 4, 2, 1}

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

local function pick_run(run_start, run_len, count)
    if run_len < count then return nil end
    local idxs = {}
    for j = 0, count - 1 do
        idxs[j + 1] = run_start + j
    end
    return idxs
end

local function find_contiguous(dark_free, count, segments)
    for _, seg in ipairs(segments) do
        local run_start = -1
        local run_len = 0
        local seg_end = seg.startBit + seg.length
        for i = seg.startBit, seg_end - 1 do
            if dark_free[i] then
                if run_start < 0 then run_start = i end
                run_len = run_len + 1
            else
                local idxs = pick_run(run_start, run_len, count)
                if idxs then return idxs end
                run_start = -1
                run_len = 0
            end
        end
        local idxs = pick_run(run_start, run_len, count)
        if idxs then return idxs end
    end
    return nil
end

local function find_any(dark_free, total_bits, count)
    local idxs = {}
    for i = 0, total_bits - 1 do
        if #idxs >= count then break end
        if dark_free[i] then
            table.insert(idxs, i)
        end
    end
    if #idxs < count then return nil end
    return idxs
end

-- 1. 释放座位进入暗池：仅当座位仍在公海且无归属时才置暗池
--    释放 Lua 与暗池撮合是两次 Redis 操作，中间可能被新订单抢走（avail=0 或 owner 非空），
--    此时必须跳过，避免把新订单刚锁定的座位抢进暗池造成超卖/丢座
for _, idx in ipairs(released) do
    local owner = redis.call('HGET', owner_key, tostring(idx))
    local avail = redis.call('GETBIT', avail_key, idx)
    if avail == 1 and (not owner or owner == false or owner == '') then
        redis.call('SETBIT', avail_key, idx, 0)
        redis.call('SETBIT', dark_key, idx, 1)
        redis.call('HDEL', owner_key, tostring(idx))
    end
end

-- 2. 一次性读取暗池位图到内存表，后续候选匹配不再逐 bit 访问 Redis
local raw = redis.call('GET', dark_key) or ''
local raw_len = #raw
local total_bits = raw_len * 8
local dark_free = {}
local dark_count = 0
for bi = 1, raw_len do
    local b = string.byte(raw, bi)
    local base = (bi - 1) * 8
    for k = 0, 7 do
        local mask = masks[k + 1]
        if b % (mask + mask) >= mask then
            dark_free[base + k] = true
            dark_count = dark_count + 1
        end
    end
end

-- 3. 有界窗口探测队头最多 window 条候补（防队头阻塞）
local candidates = redis.call('ZRANGE', zset_key, 0, window - 1)
local segments = parse_segments(descriptor)
local matched = {}
local matched_members = {}

-- 4. 窗口内逐条尝试撮合：member 格式为
--    waitlistNo:userId:count:requireContiguous:preGeneratedOrderNumber；
--    连座需求在物理连续段内找连续 count 位，否则任意取 count 位；命中即从暗池移除并把
--    owner 写成预生成订单号（原子过户），匹配成功的 member 统一从 ZSet 出队
for _, member in ipairs(candidates) do
    local parts = {}
    for p in string.gmatch(member, '([^:]+)') do table.insert(parts, p) end
    if #parts >= 5 then
        local count = tonumber(parts[3])
        local require_contiguous = tonumber(parts[4])
        local pre_order = parts[5]
        if count and dark_count >= count then
            local idxs = nil
            if require_contiguous == 1 then
                idxs = find_contiguous(dark_free, count, segments)
            else
                idxs = find_any(dark_free, total_bits, count)
            end
            if idxs then
                for _, idx in ipairs(idxs) do
                    dark_free[idx] = nil
                    dark_count = dark_count - 1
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
if delayed_key and delayed_key ~= '' and dark_count > 0 and ARGV[4] and ARGV[5] then
    local t = redis.call('TIME')
    local now_ms = t[1] * 1000 + math.floor(t[2] / 1000)
    local jitter = now_ms % 10000
    redis.call('ZADD', delayed_key, now_ms + 5000 + jitter, ARGV[4] .. ':' .. ARGV[5])
end

return '{"code":0,"matched":[' .. table.concat(matched, ',') .. ']}'
