local key = KEYS[1]
local decrement = tonumber(ARGV[1])
local current = redis.call('get', key)
if current then
    local newVal = math.max(0, tonumber(current) - decrement)
    local ttl = redis.call('ttl', key)
    if ttl > 0 then
        redis.call('setex', key, ttl, newVal)
    else
        redis.call('setex', key, 1800, newVal)
    end
    return newVal
end
return -1
