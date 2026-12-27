--- waitlistZrem.lua — 候补出队（ZSet 精确移除）
---
--- KEYS[1] : 候补队列 ZSet（WAITLIST_ZSET + programId + ticketCategoryId）
--- ARGV[1] : 要移除的 ZSet 成员（调用方传入 waitlistNo）
---
--- 返回：实际移除的成员数（0 表示未命中任何成员）。
return redis.call('ZREM', KEYS[1], ARGV[1])
