package com.krikbuzz.app;

import io.lettuce.core.RedisClient;
import io.lettuce.core.SetArgs;
import io.lettuce.core.api.sync.RedisCommands;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/** A lease: whoever holds it runs the simulator. If that instance dies, another takes over within 6 s. */
public class RedisLeader implements BooleanSupplier {
    private static final String KEY = "kb:leader";
    private final RedisCommands<String, String> redis;
    private final String me = UUID.randomUUID().toString();

    public RedisLeader(RedisClient client) { redis = client.connect().sync(); }

    @Override
    public boolean getAsBoolean() {
        if ("OK".equals(redis.set(KEY, me, SetArgs.Builder.nx().px(6000)))) return true;
        if (!me.equals(redis.get(KEY))) return false;
        redis.pexpire(KEY, 6000);
        return true;
    }
}
