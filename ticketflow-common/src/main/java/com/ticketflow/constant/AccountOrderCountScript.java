package com.ticketflow.constant;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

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
    public static final String SAFE_DECREMENT = load("/lua/accountOrderCountSafeDecr.lua");

    private AccountOrderCountScript() {
    }

    private static String load(String path) {
        try (InputStream in = AccountOrderCountScript.class.getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalStateException("Lua script not found: " + path);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to load Lua script: " + path, e);
        }
    }
}
