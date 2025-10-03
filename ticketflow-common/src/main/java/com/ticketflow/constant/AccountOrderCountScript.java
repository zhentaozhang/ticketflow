package com.ticketflow.constant;

/**
 * 单账号限购计数（{@code ACCOUNT_ORDER_COUNT}）的 Redis 脚本。
 * <p>
 * 下单成功后由 program-service 的 Lua 原子累加；建单失败/取消需要回退时，
 * 两个服务必须使用同一套「减到 0 为止且保留 TTL」的语义，避免一边原子、一边读改写。
 */
public final class AccountOrderCountScript {

    /**
     * 原子回退：{@code max(0, current - decrement)}，并保留原 TTL（无 TTL 时补 30 分钟）。
     * KEYS[1] = 计数器 key，ARGV[1] = 需要回退的数量。
     */
    public static final String SAFE_DECREMENT = "local key = KEYS[1]\n"
            + "local decrement = tonumber(ARGV[1])\n"
            + "local current = redis.call('get', key)\n"
            + "if current then\n"
            + "    local newVal = math.max(0, tonumber(current) - decrement)\n"
            + "    local ttl = redis.call('ttl', key)\n"
            + "    if ttl > 0 then\n"
            + "        redis.call('setex', key, ttl, newVal)\n"
            + "    else\n"
            + "        redis.call('setex', key, 1800, newVal)\n"
            + "    end\n"
            + "    return newVal\n"
            + "end\n"
            + "return -1";

    private AccountOrderCountScript() {
    }
}