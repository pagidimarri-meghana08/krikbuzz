package com.krikbuzz.core;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.locks.ReentrantLock;

/** Match use-cases: deliver balls, predictions, chat, ask and summaries. */
public class MatchService implements Hub.History {
    /** How a frame reaches the hubs: directly, or through Redis when there are several instances. */
    public interface Bus { void publish(String matchId, Hub.Frame frame); }
    public record Info(String id, String title, boolean auto) {}

    public static final List<String> BUCKETS = List.of("0-5", "6-10", "11+");
    private static final ObjectMapper JSON = new ObjectMapper();

    public final Map<String, Info> matches = new LinkedHashMap<>();
    private final Store store;
    private final Simulator simulator;
    private final Llm llm;
    private final AskEngine askEngine;
    private final Moderator moderator;
    private final Limiter chatLimit, askLimit;
    private final int overs;
    private final Map<String, ReentrantLock> locks = new ConcurrentHashMap<>();
    private final Map<String, Scorecard> cache = new ConcurrentHashMap<>();
    private final ExecutorService background = Executors.newSingleThreadExecutor(Thread.ofVirtual().factory());

    private Bus bus;
    private Commentator commentator;
    private WebPush push;
    public Hub hub;

    public MatchService(Store store, Simulator simulator, Llm llm, Limiter chatLimit, Limiter askLimit, int overs) {
        this.store = store; this.simulator = simulator; this.llm = llm;
        this.askEngine = new AskEngine(llm); this.moderator = new Moderator(llm);
        this.chatLimit = chatLimit; this.askLimit = askLimit; this.overs = overs;
        matches.put("demo", new Info("demo", Teams.HOME.name() + " vs " + Teams.AWAY.name() + " (live demo)", true));
        matches.put("nets", new Info("nets", "Nets: admin-driven match", false));
    }

    /** Connects the hub, bus, commentator and push. A null bus means single instance. */
    public void start(Bus external, WebPush webPush) {
        hub = new Hub(this);
        bus = external != null ? external : this::onBus;
        push = webPush;
        commentator = new Commentator(llm, id -> external != null || hub.viewers(id) > 0, this::onCommentary);
    }

    public Commentator commentator() { return commentator; }

    /** Called for every frame that arrives from the bus, on every instance. */
    public void onBus(String matchId, Hub.Frame frame) {
        if (frame.seq() >= 0) cache.remove(matchId);
        hub.broadcast(matchId, frame);
    }

    private void requireMatch(String id) {
        if (!matches.containsKey(id)) throw new ApiException(404, "No such match");
    }

    private ReentrantLock lock(String id) { return locks.computeIfAbsent(id, k -> new ReentrantLock()); }

    private Scorecard load(String matchId) {
        Ball last = store.lastBall(matchId);
        Scorecard c = Scorecard.of(last == null ? List.of() : store.gameBalls(matchId, last.game()), overs);
        cache.put(matchId, c);
        return c;
    }

    public Scorecard card(String matchId) {
        requireMatch(matchId);
        Scorecard c = cache.get(matchId);
        return c != null ? c : load(matchId);
    }

    /** Bowls one ball: persist first, then publish, so a reconnect can always replay what was shown. */
    public Ball deliver(String matchId) {
        requireMatch(matchId);
        ReentrantLock lock = lock(matchId);
        lock.lock();
        try {
            Scorecard card = load(matchId);
            Ball b = simulator.next(matchId, card, card.lastSeq + 1, System.currentTimeMillis());
            store.addBall(b);
            List<Ball> game = new ArrayList<>(b.game() == card.game ? card.balls : List.of());
            game.add(b);
            Scorecard after = Scorecard.of(game, overs);
            cache.put(matchId, after);
            bus.publish(matchId, new Hub.Frame(b.seq(), ballJson(b, after.summary())));
            commentator.enqueue(b);
            settle(b, after);
            if (b.wicket() && push != null && matches.get(matchId).auto()) background.execute(() -> push.notifyAll(matchId));
            return b;
        } finally { lock.unlock(); }
    }

    private void settle(Ball b, Scorecard after) {
        Scorecard.Innings in = after.current();
        boolean ended = after.inningsOver(in);
        if ((b.legal() && in.legalBalls % 6 == 0) || ended) {
            List<Ball> over = after.balls.stream().filter(x -> x.innings() == b.innings() && x.over() == b.over()).toList();
            store.scoreOver(b.matchId(), b.game(), b.innings(), b.over(), bucket(in.overRuns.get(b.over())), over.get(0).ts());
        }
        if (ended) {
            store.voidAfter(b.matchId(), b.game(), b.innings(), b.over());
            background.execute(() -> summarise(b.matchId(), after, in));
        }
    }

    public static String bucket(int runs) { return runs <= 5 ? BUCKETS.get(0) : runs <= 10 ? BUCKETS.get(1) : BUCKETS.get(2); }

    public static int points(String predicted, String actual) {
        int d = Math.abs(BUCKETS.indexOf(predicted) - BUCKETS.indexOf(actual));
        return d == 0 ? 10 : d == 1 ? 3 : 0;
    }

    /** G2: three highlights computed from data, plus an optional AI paragraph that must pass the number guard. */
    void summarise(String matchId, Scorecard card, Scorecard.Innings in) {
        var bat = in.batting.values().stream().max(Comparator.comparingInt(x -> x.runs)).orElseThrow();
        var bowl = in.bowling.values().stream()
                .max(Comparator.<Scorecard.Bowler>comparingInt(x -> x.wickets).thenComparingInt(x -> -x.runs)).orElseThrow();
        var over = in.overRuns.entrySet().stream().max(Map.Entry.comparingByValue()).orElseThrow();
        List<String> highlights = List.of(
                bat.name + " top scored with " + bat.runs + " from " + bat.balls + " balls",
                bowl.name + " finished with " + bowl.wickets + "/" + bowl.runs,
                "Over " + over.getKey() + " was the biggest, with " + over.getValue() + " runs");
        String headline = in.team + " " + in.runs + "/" + in.wickets + " in " + Scorecard.overs(in.legalBalls) + " overs";
        String facts = headline + ". " + String.join(". ", highlights) + ".";
        String text = llm.complete("Summarise this cricket innings in two sentences using only these facts and numbers.", facts, 8000);
        Set<String> allowed = new HashSet<>();
        var m = java.util.regex.Pattern.compile("\\d+(?:\\.\\d+)?").matcher(facts);
        while (m.find()) allowed.add(m.group());
        boolean ai = text != null && NumberGuard.onlyUses(text, allowed);
        String json = write(Map.of("type", "summary", "game", card.game, "innings", in.number, "headline", headline,
                "highlights", highlights, "text", ai ? text : facts, "source", ai ? "ai" : "auto"));
        store.addSummary(matchId, card.game, in.number, json);
        bus.publish(matchId, new Hub.Frame(-1, json));
    }

    private void onCommentary(Commentator.Line line) {
        Ball b = line.ball();
        store.setCommentary(b.matchId(), b.seq(), line.text(), line.source());
        cache.remove(b.matchId());
        bus.publish(b.matchId(), new Hub.Frame(-1, write(Map.of("type", "commentary", "seq", b.seq(),
                "text", line.text(), "source", line.source()))));
    }

    public Map<String, Object> openOver(String matchId) {
        Map<String, Object> m = new LinkedHashMap<>(card(matchId).open());
        m.put("buckets", BUCKETS);
        return m;
    }

    public Map<String, Object> predict(Store.User user, String matchId, Integer innings, Integer over, String bucket) {
        requireMatch(matchId);
        if (innings == null || over == null || bucket == null || !BUCKETS.contains(bucket))
            throw new ApiException(400, "Send innings, over and bucket (0-5, 6-10 or 11+)");
        ReentrantLock lock = lock(matchId); // no ball can be bowled while we check and insert
        lock.lock();
        try {
            cache.remove(matchId);
            Map<String, Object> open = openOver(matchId);
            if (!open.get("innings").equals(innings) || !open.get("over").equals(over))
                throw new ApiException(409, "Locked: only innings " + open.get("innings") + " over " + open.get("over") + " is open");
            int game = (Integer) open.get("game");
            if (!store.addPrediction(new Store.Prediction(user.id(), matchId, game, innings, over, bucket, System.currentTimeMillis())))
                throw new ApiException(409, "You already predicted this over");
            return Map.of("ok", true, "game", game, "innings", innings, "over", over, "bucket", bucket);
        } finally { lock.unlock(); }
    }

    public Store.Chat chat(Store.User user, String matchId, String text) {
        requireMatch(matchId);
        text = text == null ? "" : text.strip();
        if (text.isEmpty() || text.length() > 280) throw new ApiException(400, "Message must be 1-280 characters");
        if (!chatLimit.allow("chat:" + user.id())) throw new ApiException(429, "Slow down: 5 messages per 10 seconds");
        if (moderator.isAbusive(text)) throw new ApiException(422, "Message blocked by moderation");
        Store.Chat c = new Store.Chat(UUID.randomUUID().toString(), matchId, user.id(), user.name(), text, System.currentTimeMillis());
        store.addChat(c);
        bus.publish(matchId, new Hub.Frame(-1, write(Map.of("type", "chat", "id", c.id(), "name", c.name(), "text", c.text(), "ts", c.ts()))));
        return c;
    }

    public AskEngine.Answer ask(String caller, String matchId, String question) {
        if (question == null || question.isBlank() || question.length() > 200) throw new ApiException(400, "Ask a question under 200 characters");
        Scorecard card = card(matchId);
        if (!askLimit.allow("ask:" + caller)) throw new ApiException(429, "Too many questions, wait a minute");
        return askEngine.ask(question, card);
    }

    @Override
    public List<Hub.Frame> since(String matchId, long since, int limit) {
        return store.ballsSince(matchId, since, limit).stream().map(b -> new Hub.Frame(b.seq(), ballJson(b, null))).toList();
    }

    @Override
    public long latest(String matchId) {
        Ball b = store.lastBall(matchId);
        return b == null ? 0 : b.seq();
    }

    /** The wire format of a ball, used by REST, WebSocket replay and live messages alike. */
    public static Map<String, Object> ballMap(Ball b) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", "ball");
        m.putAll(JSON.convertValue(b, new TypeReference<LinkedHashMap<String, Object>>() {}));
        m.put("wicket", b.wicket());
        m.put("legal", b.legal());
        m.put("runs", b.total());
        return m;
    }

    private static String ballJson(Ball b, Map<String, Object> score) {
        Map<String, Object> m = ballMap(b);
        if (score != null) m.put("score", score);
        return write(m);
    }

    static String write(Object o) {
        try { return JSON.writeValueAsString(o); } catch (Exception e) { throw new IllegalStateException(e); }
    }
}
