--- programSeatDarkPoolRequeue.lua — 暗池回流失败时把票档重新写回延迟队列
--- KEYS[1] : darkpool_delayed_zset
--- ARGV[1] : member (programId:ticketCategoryId)
--- ARGV[2] : dueMs
--- 返回 : 1（写入成功）
redis.call('ZADD', KEYS[1], ARGV[2], ARGV[1])
return 1
