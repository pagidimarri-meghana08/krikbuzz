package com.krikbuzz.core;

import java.util.*;

/** In-memory Store so the rules can be unit tested without a database. */
public class MemStore implements Store {
    final Map<String, User> users = new HashMap<>();
    final List<Ball> balls = new ArrayList<>();
    final Map<String, Prediction> predictions = new HashMap<>();
    final Map<String, Integer> points = new HashMap<>();
    final List<Chat> chats = new ArrayList<>();
    final Map<String, String> settings = new HashMap<>(), summaries = new LinkedHashMap<>(), subs = new HashMap<>();

    public synchronized boolean createUser(User u) {
        if (userByEmail(u.email()) != null) return false;
        users.put(u.id(), u); return true;
    }
    public synchronized User userByEmail(String e) { return users.values().stream().filter(u -> u.email().equals(e)).findFirst().orElse(null); }
    public synchronized User userById(String id) { return users.get(id); }
    public synchronized void addBall(Ball b) { balls.add(b); }
    public synchronized void setCommentary(String m, long seq, String text, String source) {
        balls.replaceAll(b -> b.matchId().equals(m) && b.seq() == seq ? new Ball(b.matchId(), b.seq(), b.game(), b.innings(), b.over(),
                b.ball(), b.battingTeam(), b.batter(), b.nonStriker(), b.bowler(), b.runsBat(), b.extras(), b.extraType(),
                b.wicketType(), text, source, b.ts()) : b);
    }
    public synchronized List<Ball> ballsSince(String m, long since, int limit) {
        return balls.stream().filter(b -> b.matchId().equals(m) && b.seq() > since).limit(limit).toList();
    }
    public synchronized List<Ball> gameBalls(String m, int game) { return balls.stream().filter(b -> b.matchId().equals(m) && b.game() == game).toList(); }
    public synchronized Ball lastBall(String m) { return balls.stream().filter(b -> b.matchId().equals(m)).reduce((a, b) -> b).orElse(null); }
    public synchronized Ball lastWicket(String m) { return balls.stream().filter(b -> b.matchId().equals(m) && b.wicket()).reduce((a, b) -> b).orElse(null); }
    private static String key(Prediction p) { return p.userId() + "|" + p.matchId() + "|" + p.game() + "|" + p.innings() + "|" + p.over(); }
    public synchronized boolean addPrediction(Prediction p) { return predictions.putIfAbsent(key(p), p) == null; }
    public synchronized void scoreOver(String m, int game, int innings, int over, String actual, long cutoff) {
        predictions.forEach((k, p) -> {
            if (p.matchId().equals(m) && p.game() == game && p.innings() == innings && p.over() == over)
                points.putIfAbsent(k, p.createdAt() < cutoff ? MatchService.points(p.bucket(), actual) : 0);
        });
    }
    public synchronized void voidAfter(String m, int game, int innings, int lastOver) {
        predictions.forEach((k, p) -> {
            if (p.matchId().equals(m) && p.game() == game && p.innings() == innings && p.over() > lastOver) points.putIfAbsent(k, 0);
        });
    }
    public synchronized List<Standing> leaderboard(String m, int limit) {
        Map<String, int[]> totals = new HashMap<>();
        predictions.forEach((k, p) -> {
            if (!p.matchId().equals(m)) return;
            int[] t = totals.computeIfAbsent(p.userId(), x -> new int[3]);
            int pts = points.getOrDefault(k, 0);
            t[0] += pts; if (pts == 10) t[1]++; t[2]++;
        });
        return totals.entrySet().stream().map(e -> new Standing(e.getKey(), users.get(e.getKey()).name(), e.getValue()[0], e.getValue()[1], e.getValue()[2]))
                .sorted(Comparator.comparingInt((Standing s) -> -s.points())).limit(limit).toList();
    }
    public synchronized void addChat(Chat c) { chats.add(c); }
    public synchronized List<Chat> recentChat(String m, int limit) {
        List<Chat> all = chats.stream().filter(c -> c.matchId().equals(m)).toList();
        return all.subList(Math.max(0, all.size() - limit), all.size());
    }
    public synchronized void addSummary(String m, int game, int innings, String json) { summaries.put(m + "|" + game + "|" + innings, json); }
    public synchronized List<String> summaries(String m, int limit) {
        List<String> all = new ArrayList<>(summaries.entrySet().stream().filter(e -> e.getKey().startsWith(m + "|")).map(Map.Entry::getValue).toList());
        Collections.reverse(all);
        return all.subList(0, Math.min(limit, all.size()));
    }
    public synchronized void addSubscription(String m, String endpoint) { subs.put(endpoint, m); }
    public synchronized List<String> subscriptions(String m) { return subs.entrySet().stream().filter(e -> e.getValue().equals(m)).map(Map.Entry::getKey).toList(); }
    public synchronized void removeSubscription(String endpoint) { subs.remove(endpoint); }
    public synchronized String getSetting(String k) { return settings.get(k); }
    public synchronized void putSetting(String k, String v) { settings.putIfAbsent(k, v); }
}
