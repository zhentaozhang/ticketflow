--- waitingRoomJoinAndPoll.lua — 虚拟排队室取号 / 查询 / 通行证一次性消费
--- KEYS[1] : seq
--- KEYS[2] : user_seq hash
--- KEYS[3] : cursor
--- KEYS[4] : used_bm
--- ARGV[1] : action (enter|poll|consume)
--- ARGV[2] : userId
--- ARGV[3] : seqNo（consume 时使用）
--- 返回 : JSON {"code":0,"seq":..,"cursor":..,"admitted":true/false}

local seq_key = KEYS[1]
local user_seq_key = KEYS[2]
local cursor_key = KEYS[3]
local used_bm_key = KEYS[4]

-- 排队室数据保留 24 小时：enter/poll 持续刷新，节目结束或用户离开后自动清理，避免 hash/位图无限增长
local TTL_SECONDS = 86400

local action = ARGV[1]
local user_id = ARGV[2]
local cursor = tonumber(redis.call('GET', cursor_key) or '0')

if action == 'enter' then
    -- 已取过号则复用原序号，否则 INCR 发新号；seq <= cursor 即视为已放行
    local existing = redis.call('HGET', user_seq_key, user_id)
    local seq
    if existing then
        seq = tonumber(existing)
    else
        seq = tonumber(redis.call('INCR', seq_key))
        redis.call('HSET', user_seq_key, user_id, seq)
    end
    redis.call('EXPIRE', user_seq_key, TTL_SECONDS)
    redis.call('EXPIRE', seq_key, TTL_SECONDS)
    redis.call('EXPIRE', cursor_key, TTL_SECONDS)
    redis.call('EXPIRE', used_bm_key, TTL_SECONDS)
    if seq <= cursor then
        return string.format('{"code":0,"seq":%d,"cursor":%d,"admitted":true}', seq, cursor)
    end
    return string.format('{"code":0,"seq":%d,"cursor":%d,"admitted":false}', seq, cursor)
elseif action == 'poll' then
    -- 未取过号返回 seq=0 且未放行；已取号按当前 cursor 判断是否放行
    local existing = redis.call('HGET', user_seq_key, user_id)
    if not existing then
        return string.format('{"code":0,"seq":0,"cursor":%d,"admitted":false}', cursor)
    end
    redis.call('EXPIRE', user_seq_key, TTL_SECONDS)
    redis.call('EXPIRE', seq_key, TTL_SECONDS)
    redis.call('EXPIRE', cursor_key, TTL_SECONDS)
    redis.call('EXPIRE', used_bm_key, TTL_SECONDS)
    local seq = tonumber(existing)
    if seq <= cursor then
        return string.format('{"code":0,"seq":%d,"cursor":%d,"admitted":true}', seq, cursor)
    end
    return string.format('{"code":0,"seq":%d,"cursor":%d,"admitted":false}', seq, cursor)
elseif action == 'consume' then
    -- 一证一单：seqNo 非法或 used_bm 已置位返回 300510；否则置位并放行
    local seq = tonumber(ARGV[3])
    if not seq or seq <= 0 then
        return '{"code":300510,"seq":0,"cursor":0,"admitted":false}'
    end
    local used = redis.call('GETBIT', used_bm_key, seq)
    if used == 1 then
        return '{"code":300510,"seq":0,"cursor":0,"admitted":false}'
    end
    redis.call('SETBIT', used_bm_key, seq, 1)
    return string.format('{"code":0,"seq":%d,"cursor":%d,"admitted":true}', seq, cursor)
end

return '{"code":300510,"seq":0,"cursor":0,"admitted":false}'
