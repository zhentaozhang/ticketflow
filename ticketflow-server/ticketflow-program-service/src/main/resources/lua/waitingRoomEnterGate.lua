--- waitingRoomEnterGate.lua — 排队室直通判定读取（按节目维度在途量）
--- KEYS[1] : 订单已受理水位 ORDER_ACCEPTED_SEQ{programId}
--- KEYS[2] : 订单已落库水位 ORDER_PERSISTED_SEQ{programId}
--- KEYS[3] : 发号器 seq
--- KEYS[4] : 放行水位 cursor
--- 返回 : "inflight:seq:cursor"
local accepted = tonumber(redis.call('GET', KEYS[1]) or '0')
local persisted = tonumber(redis.call('GET', KEYS[2]) or '0')
local seq = tonumber(redis.call('GET', KEYS[3]) or '0')
local cursor = tonumber(redis.call('GET', KEYS[4]) or '0')
local inflight = math.max(0, accepted - persisted)
return string.format('%d:%d:%d', inflight, seq, cursor)
