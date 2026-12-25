--- programSeatBitsetSync.lua — 主链路座位状态变更同步到 Bitset 位图
--- KEYS[1]: avail_bm, KEYS[2]: sold_bm, KEYS[3]: owner_hash, KEYS[4]: version_key
--- ARGV[1]: denseIndices JSON 数组
--- ARGV[2]: action: lock | release | sell | refund
--- ARGV[3]: orderNumber
--- 返回：受影响位数

local avail_key = KEYS[1]
local sold_key = KEYS[2]
local owner_key = KEYS[3]
local version_key = KEYS[4]

local indices = cjson.decode(ARGV[1])
local action = ARGV[2]
local order_number = ARGV[3]

-- Redis Lua 5.1 没有位运算符，按字节算术调整单 bit
local function setbit(key, idx, value)
    local byte_index = math.floor(idx / 8) + 1
    local bit_pos = 7 - (idx % 8)
    local mask = 2 ^ bit_pos
    local raw = redis.call('GET', key) or ''
    local bytes = {}
    for i = 1, byte_index do
        bytes[i] = string.byte(raw, i) or 0
    end
    local old = bytes[byte_index]
    local current = math.floor(old / mask) % 2
    if value == 1 and current == 0 then
        bytes[byte_index] = old + mask
    elseif value == 0 and current == 1 then
        bytes[byte_index] = old - mask
    end
    local out = {}
    for i = 1, byte_index do
        out[i] = string.char(bytes[i])
    end
    redis.call('SET', key, table.concat(out))
end

for _, idx in ipairs(indices) do
    if action == 'lock' then
        setbit(avail_key, idx, 0)
        redis.call('HSET', owner_key, tostring(idx), order_number)
    elseif action == 'release' then
        setbit(avail_key, idx, 1)
        setbit(sold_key, idx, 0)
        redis.call('HDEL', owner_key, tostring(idx))
    elseif action == 'sell' then
        setbit(avail_key, idx, 0)
        setbit(sold_key, idx, 1)
        redis.call('HDEL', owner_key, tostring(idx))
    elseif action == 'refund' then
        setbit(sold_key, idx, 0)
        setbit(avail_key, idx, 1)
        redis.call('HDEL', owner_key, tostring(idx))
    end
end

if version_key and version_key ~= '' then
    redis.call('INCR', version_key)
end
return #indices
