package com.krikbuzz.core;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * WebSocket fan-out. Every connection has its own bounded queue and its own writer (a virtual thread),
 * so one slow phone never delays the others.
 *
 * Reconnect guarantee: a client is registered for live frames BEFORE its replay is read from the database.
 * The writer sends the replay first, then drains the queue and drops anything already replayed.
 * A jump in seq (for example a lost Redis message) is filled from the database.
 */
public class Hub {
    public interface Sink { void send(String text) throws Exception; void close(); }
    /** seq is the ball sequence number, or -1 for chat, commentary and other frames. */
    public record Frame(long seq, String json) {}
    public interface History {
        List<Frame> since(String matchId, long since, int limit);
        long latest(String matchId);
    }

    private static final int PAGE = 500, QUEUE = 2000;
    private final History history;
    private final Map<String, Set<Client>> rooms = new ConcurrentHashMap<>();

    public Hub(History history) { this.history = history; }

    public class Client {
        private final String matchId;
        private final Sink sink;
        private final BlockingQueue<Frame> queue = new ArrayBlockingQueue<>(QUEUE);
        private Thread writer;
        private Long since;
        private long last = -1;

        private Client(String matchId, Long since, Sink sink) { this.matchId = matchId; this.since = since; this.sink = sink; }

        public void offer(Frame f) {
            // a client that cannot keep up is cut off; it reconnects with its last seq and loses nothing
            if (!queue.offer(f)) close();
        }

        public void close() {
            Set<Client> room = rooms.get(matchId);
            if (room != null && room.remove(this)) { writer.interrupt(); sink.close(); }
        }

        private void run() {
            try {
                if (since != null) {
                    last = Math.max(0, Math.min(since, history.latest(matchId)));
                    int sent = fill(Long.MAX_VALUE);
                    sink.send("{\"type\":\"sync\",\"replayed\":" + sent + ",\"seq\":" + last + "}");
                }
                while (!Thread.currentThread().isInterrupted()) {
                    Frame f = queue.take();
                    if (f.seq() >= 0) {
                        if (last >= 0 && f.seq() <= last) continue;
                        if (last >= 0 && f.seq() > last + 1) fill(f.seq() - 1);
                        last = f.seq();
                    }
                    sink.send(f.json());
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                close();
            }
        }

        private int fill(long upTo) throws Exception {
            int sent = 0;
            List<Frame> page;
            do {
                page = history.since(matchId, last, PAGE);
                for (Frame f : page) {
                    if (f.seq() > upTo) return sent;
                    sink.send(f.json()); last = f.seq(); sent++;
                }
            } while (page.size() == PAGE);
            return sent;
        }
    }

    public Client connect(String matchId, Long since, Sink sink) {
        Client c = new Client(matchId, since, sink);
        c.writer = Thread.ofVirtual().unstarted(c::run);
        rooms.computeIfAbsent(matchId, k -> ConcurrentHashMap.newKeySet()).add(c);
        c.writer.start();
        return c;
    }

    public void broadcast(String matchId, Frame frame) {
        for (Client c : rooms.getOrDefault(matchId, Set.of())) c.offer(frame);
    }

    public int viewers(String matchId) { return rooms.getOrDefault(matchId, Set.of()).size(); }
}
