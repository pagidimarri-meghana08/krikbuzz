package com.krikbuzz.core;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/** "At most N per window" for a key. */
public interface Limiter {
    boolean allow(String key);

    /** Sliding-window log kept in memory. The Redis version does the same across instances. */
    static Limiter memory(int max, long windowMs, LongSupplier clock) {
        Map<String, Deque<Long>> hits = new ConcurrentHashMap<>();
        return key -> {
            long now = clock.getAsLong();
            if (hits.size() > 10_000) hits.values().removeIf(q -> { synchronized (q) { return q.isEmpty() || q.peekLast() <= now - windowMs; } });
            Deque<Long> q = hits.computeIfAbsent(key, k -> new ArrayDeque<>());
            synchronized (q) {
                while (!q.isEmpty() && q.peekFirst() <= now - windowMs) q.pollFirst();
                if (q.size() >= max) return false;
                q.addLast(now);
                return true;
            }
        };
    }
}
