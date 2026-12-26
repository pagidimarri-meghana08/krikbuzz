package com.krikbuzz.app;

import com.krikbuzz.core.Limiter;
import io.lettuce.core.RedisClient;
import io.lettuce.core.ScriptOutputType;
import io.lettuce.core.api.sync.RedisCommands;
import java.util.UUID;

/** The same sliding window as the in-memory limiter, shared by all instances. Atomic via Lua. */
public class RedisLimiter implements Limiter {
    private static final String SCRIPT = """
            redis.call('ZREMRANGEBYSCORE', KEYS[1], 0, ARGV[1] - ARGV[2])
            if redis.call('ZCARD', KEYS[1]) >= tonumber(ARGV[3]) then return 0 end
            redis.call('ZADD', KEYS[1], ARGV[1], ARGV[4])
            redis.call('PEXPIRE', KEYS[1], ARGV[2])
            return 1
            """;
    private final RedisCommands<String, String> redis;
    private final String prefix;
    private final int max;
    private final long windowMs;

    public RedisLimiter(RedisClient client, String name, int max, long windowMs) {
        this.redis = client.connect().sync(); this.prefix = "kb:limit:" + name + ":"; this.max = max; this.windowMs = windowMs;
    }

    @Override
    public boolean allow(String key) {
        Long ok = redis.eval(SCRIPT, ScriptOutputType.INTEGER, new String[]{prefix + key},
                String.valueOf(System.currentTimeMillis()), String.valueOf(windowMs), String.valueOf(max), UUID.randomUUID().toString());
        return ok == 1;
    }
}
