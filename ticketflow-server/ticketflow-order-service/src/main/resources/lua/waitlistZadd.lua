--- waitlistZadd.lua — 候补入队（ZSet）
---
--- KEYS[1] : 候补队列 ZSet（WAITLIST_ZSET + programId + ticketCategoryId）
--- ARGV[1] : score（入队时间的微秒时间戳，保证同毫秒内也按入队顺序排序）
--- ARGV[2] : member（waitlistNo:userId:count:requireContiguous:preGeneratedOrderNumber）
---
--- 返回：1（写入成功）。
redis.call('ZADD', KEYS[1], ARGV[1], ARGV[2])
return 1
