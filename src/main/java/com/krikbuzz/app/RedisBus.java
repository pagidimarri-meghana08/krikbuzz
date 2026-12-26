package com.krikbuzz.app;

import com.krikbuzz.core.Hub;
import com.krikbuzz.core.MatchService;
import io.lettuce.core.RedisClient;
import io.lettuce.core.api.sync.RedisCommands;
import io.lettuce.core.pubsub.RedisPubSubAdapter;
import io.lettuce.core.pubsub.StatefulRedisPubSubConnection;
import java.util.function.BiConsumer;

/** G1: every instance subscribes, so a ball bowled on one reaches fans connected to any of them. */
public class RedisBus implements MatchService.Bus {
    private final RedisCommands<String, String> publisher;

    public RedisBus(RedisClient client, BiConsumer<String, Hub.Frame> local) {
        publisher = client.connect().sync();
        StatefulRedisPubSubConnection<String, String> sub = client.connectPubSub();
        sub.addListener(new RedisPubSubAdapter<String, String>() {
            @Override
            public void message(String pattern, String channel, String message) {
                int bar = message.indexOf('|');
                local.accept(channel.substring("kb:match:".length()),
                        new Hub.Frame(Long.parseLong(message.substring(0, bar)), message.substring(bar + 1)));
            }
        });
        sub.sync().psubscribe("kb:match:*");
    }

    @Override
    public void publish(String matchId, Hub.Frame frame) {
        publisher.publish("kb:match:" + matchId, frame.seq() + "|" + frame.json());
    }
}
