--- programSeatDarkPoolFlush.lua — 暗池座位全量回流公海并清 owner
--- KEYS[1] : darkpool_bm
--- KEYS[2] : avail_bm
--- KEYS[3] : owner_hash
--- 返回 : JSON {"code":0,"indices":[...]}

local dark_key = KEYS[1]
local avail_key = KEYS[2]
local owner_key = KEYS[3]

-- 遍历暗池位图，把 bit=1 的座位迁回可售位图并清 owner（全量回流，供兜底任务使用）
local raw = redis.call('GET', dark_key)
local indices = {}
if raw and #raw > 0 then
    for bi = 1, #raw do
        local b = string.byte(raw, bi)
        for k = 0, 7 do
            if math.floor(b / (2 ^ (7 - k))) % 2 == 1 then
                local idx = (bi - 1) * 8 + k
                redis.call('SETBIT', dark_key, idx, 0)
                redis.call('SETBIT', avail_key, idx, 1)
                redis.call('HDEL', owner_key, tostring(idx))
                table.insert(indices, idx)
            end
        end
    end
end
return '{"code":0,"indices":[' .. table.concat(indices, ',') .. ']}'
