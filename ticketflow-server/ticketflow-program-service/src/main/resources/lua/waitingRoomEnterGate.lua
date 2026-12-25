local inflight = tonumber(redis.call('GET', KEYS[1]) or '0')
local seq = tonumber(redis.call('GET', KEYS[2]) or '0')
local cursor = tonumber(redis.call('GET', KEYS[3]) or '0')
return string.format('%d:%d:%d', inflight, seq, cursor)
