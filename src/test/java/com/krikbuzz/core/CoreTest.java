package com.krikbuzz.core;

import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CoreTest {
    static final Llm NO_AI = (s, u, t) -> null;

    static Ball ball(long seq, int over, int ballNo, int runs, int extras, String extraType, String wicket) {
        return new Ball("demo", seq, 1, 1, over, ballNo, Teams.HOME.name(), "Aarav Rane", "Kabir Sethi", "Imran Shaikh",
                runs, extras, extraType, wicket, null, null, seq);
    }

    static MatchService service(MemStore store) {
        MatchService s = new MatchService(store, new Simulator(new Random(7)), NO_AI,
                Limiter.memory(5, 10_000, System::currentTimeMillis), Limiter.memory(100, 60_000, System::currentTimeMillis), 2);
        s.start(null, null);
        return s;
    }

    static Store.User fan(MemStore store, String name) {
        Store.User u = new Store.User(name, name + "@x.io", name, "-", "fan");
        store.createUser(u);
        return u;
    }

    @Test
    void widesAndNoBallsAddRunsButNotBalls() {
        Scorecard c = Scorecard.of(List.of(ball(1, 1, 1, 0, 1, "wide", null), ball(2, 1, 1, 4, 1, "noball", null),
                ball(3, 1, 1, 2, 0, null, null)), 5);
        assertEquals(8, c.current().runs);
        assertEquals(1, c.current().legalBalls);
        assertEquals(48.0, c.current().runRate());
    }

    @Test
    void strikeRotatesOnOddRunsAndAtTheEndOfAnOver() {
        assertEquals("Kabir Sethi", Scorecard.of(List.of(ball(1, 1, 1, 1, 0, null, null)), 5).current().striker());
        Simulator sim = new Simulator(new Random(1));
        List<Ball> balls = new ArrayList<>();
        for (int i = 1; i <= 400; i++) balls.add(sim.next("demo", Scorecard.of(gameOf(balls), 2), i, i));
        Map<Integer, List<Ball>> games = new TreeMap<>();
        balls.forEach(b -> games.computeIfAbsent(b.game(), g -> new ArrayList<>()).add(b));
        assertTrue(games.size() > 3, "the match loops");
        for (List<Ball> game : games.values()) {
            Scorecard c = Scorecard.of(game, 2);
            for (Scorecard.Innings in : c.innings) {
                assertTrue(in.legalBalls <= 12 && in.wickets <= 10);
                assertEquals(in.runs, game.stream().filter(b -> b.innings() == in.number).mapToInt(Ball::total).sum());
                assertEquals(in.runs - in.extras, in.batting.values().stream().mapToInt(b -> b.runs).sum());
            }
        }
    }

    private static List<Ball> gameOf(List<Ball> all) {
        if (all.isEmpty()) return all;
        int g = all.get(all.size() - 1).game();
        return all.stream().filter(b -> b.game() == g).toList();
    }

    @Test
    void predictionsLockAndAreScoredOnce() throws Exception {
        MemStore store = new MemStore();
        MatchService s = service(store);
        Store.User u = fan(store, "meg");
        s.predict(u, "nets", 1, 1, "6-10");
        assertEquals(409, assertThrows(ApiException.class, () -> s.predict(u, "nets", 1, 1, "11+")).status);
        Thread.sleep(5);
        s.deliver("nets");
        assertEquals(409, assertThrows(ApiException.class, () -> s.predict(fan(store, "late"), "nets", 1, 1, "0-5")).status);
        while (s.card("nets").current().legalBalls < 6) s.deliver("nets");
        int runs = s.card("nets").current().overRuns.get(1);
        assertEquals(MatchService.points("6-10", MatchService.bucket(runs)), store.leaderboard("nets", 10).get(0).points());
    }

    @Test
    void pointsAndBuckets() {
        assertEquals("0-5", MatchService.bucket(5));
        assertEquals("6-10", MatchService.bucket(6));
        assertEquals("11+", MatchService.bucket(11));
        assertEquals(10, MatchService.points("11+", "11+"));
        assertEquals(3, MatchService.points("0-5", "6-10"));
        assertEquals(0, MatchService.points("0-5", "11+"));
    }

    @Test
    void chatIsRateLimitedAndModerated() {
        MemStore store = new MemStore();
        MatchService s = service(store);
        Store.User a = fan(store, "a"), b = fan(store, "b");
        for (String bad : List.of("you idiot", "IDIOOOT!", "i d i o t", "1d10t", "go die"))
            assertEquals(422, assertThrows(ApiException.class, () -> s.chat(fan(store, "x" + bad.hashCode()), "demo", bad)).status, bad);
        for (int i = 0; i < 5; i++) s.chat(a, "demo", "what a class shot, great assist " + i);
        assertEquals(429, assertThrows(ApiException.class, () -> s.chat(a, "demo", "one more")).status);
        s.chat(b, "demo", "my turn");
        assertEquals(6, store.recentChat("demo", 50).size());
    }

    @Test
    void askUsesOnlyStoredDataAndRefusesTheRest() {
        AskEngine ask = new AskEngine(NO_AI);
        Scorecard c = Scorecard.of(List.of(ball(1, 1, 1, 6, 0, null, null), ball(2, 1, 2, 4, 0, null, null)), 5);
        var top = ask.ask("Who is the top scorer?", c);
        assertTrue(top.answer().contains("Aarav Rane") && top.answer().contains("10"), top.answer());
        assertEquals(List.of(1L, 2L), top.evidence());
        for (String q : List.of("Who will win?", "How is the pitch?", "What is Kohli's career average?",
                "How many runs did Kohli score?", "Who hit the most sixes?", "Tell me a joke"))
            assertEquals(AskEngine.Intent.UNSUPPORTED, ask.ask(q, c).intent(), q);
        assertEquals(AskEngine.Intent.SCORE, ask.ask("what is the score?", c).intent());
    }

    @Test
    void aModelCannotSmuggleInNumbersThroughAsk() {
        AskEngine liar = new AskEngine((s, u, t) -> "The top scorer made 99");
        var answer = liar.ask("who's been the standout?", Scorecard.of(List.of(ball(1, 1, 1, 1, 0, null, null)), 5));
        assertEquals(AskEngine.Intent.UNSUPPORTED, answer.intent());
    }

    @Test
    void commentaryThatDisagreesWithTheBallIsReplaced() {
        Ball dot = ball(1, 1, 1, 0, 0, null, null);
        assertFalse(Commentator.grounded("A massive six over long on!", dot));
        assertFalse(Commentator.grounded("Dot ball, he now has 47", dot));
        assertFalse(Commentator.grounded("Gone! What a wicket", dot));
        assertTrue(Commentator.grounded("Tight line, no run this time.", dot));
    }

    @Test
    void aiLinesAreUsedOnlyWhenTheyMatchTheBall() {
        List<Commentator.Line> out = new ArrayList<>();
        Llm model = (s, u, t) -> "{\"1\":\"Crisp strike to the boundary!\",\"2\":\"Huge six, he has 50 now!\"}";
        Commentator c = new Commentator(model, id -> true, out::add);
        c.enqueue(ball(1, 1, 1, 4, 0, null, null));
        c.enqueue(ball(2, 1, 2, 1, 0, null, null));
        c.drain();
        assertEquals("ai", out.get(0).source());
        assertEquals("auto", out.get(1).source());
    }

    @Test
    void reconnectGetsEveryMissedBallInOrderBeforeLiveOnes() throws Exception {
        List<Hub.Frame> db = new CopyOnWriteArrayList<>();
        Hub hub = new Hub(new Hub.History() {
            public List<Hub.Frame> since(String m, long since, int limit) { return db.stream().filter(f -> f.seq() > since).limit(limit).toList(); }
            public long latest(String m) { return db.size(); }
        });
        for (int i = 1; i <= 1200; i++) db.add(new Hub.Frame(i, "" + i));
        List<String> got = new CopyOnWriteArrayList<>();
        Thread producer = new Thread(() -> {
            for (int i = 1201; i <= 1500; i++) { var f = new Hub.Frame(i, "" + i); db.add(f); hub.broadcast("demo", f); }
        });
        producer.start();
        hub.connect("demo", 100L, sink(got));
        producer.join();
        for (int i = 0; i < 300 && got.size() < 1401; i++) Thread.sleep(10);
        got.removeIf(s -> s.startsWith("{"));
        assertEquals(java.util.stream.IntStream.rangeClosed(101, 1500).mapToObj(String::valueOf).toList(), got);
    }

    static Hub.Sink sink(List<String> into) {
        return new Hub.Sink() {
            public void send(String s) { into.add(s); }
            public void close() {}
        };
    }

    @Test
    void passwordsAndTokens() {
        MemStore store = new MemStore();
        Auth auth = new Auth(store, "0123456789012345678901234567890123", k -> true);
        Map<String, Object> res = auth.signup("A@x.io", "secret1", "A");
        String header = "Bearer " + res.get("token");
        assertEquals("fan", auth.require(header).role());
        assertNotEquals("secret1", store.userByEmail("a@x.io").passwordHash());
        assertEquals(403, assertThrows(ApiException.class, () -> auth.requireAdmin(header)).status);
        assertEquals(401, assertThrows(ApiException.class, () -> auth.require(header + "x")).status);
        assertEquals(401, assertThrows(ApiException.class, () -> auth.require("Bearer " + auth.token("nobody", 1))).status);
        assertEquals(401, assertThrows(ApiException.class, () -> auth.login("a@x.io", "wrong-pass")).status);
        assertEquals(409, assertThrows(ApiException.class, () -> auth.signup("a@x.io", "secret1", "B")).status);
    }

    @Test
    void pushEndpointsAreRestrictedAndTheKeyIsAnUncompressedPoint() {
        WebPush push = new WebPush(new MemStore(), "mailto:a@b.c");
        assertEquals(87, push.publicKey().length());
        assertThrows(ApiException.class, () -> push.subscribe("demo", "https://169.254.169.254/latest"));
        assertEquals(3, push.jwt("https://fcm.googleapis.com").split("\\.").length);
    }
}
