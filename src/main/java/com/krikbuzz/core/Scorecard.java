package com.krikbuzz.core;

import java.util.*;

/**
 * The scoreboard is never stored: it is a pure fold over the balls of the current game.
 * That keeps it correct to the ball and lets any server instance rebuild it from the database.
 */
public final class Scorecard {
    public static final class Batter {
        public final String name; public int runs, balls, fours, sixes; public String out;
        Batter(String n) { name = n; }
        public String getName() { return name; } public int getRuns() { return runs; } public int getBalls() { return balls; }
        public int getFours() { return fours; } public int getSixes() { return sixes; } public String getOut() { return out; }
    }
    public static final class Bowler {
        public final String name; public int legalBalls, runs, wickets;
        Bowler(String n) { name = n; }
        public String getName() { return name; } public String getOvers() { return overs(legalBalls); }
        public int getRuns() { return runs; } public int getWickets() { return wickets; }
    }
    public static final class Innings {
        public final int number; public final String team;
        public int runs, wickets, legalBalls, extras, partnershipRuns, partnershipBalls;
        public final Map<String, Batter> batting = new LinkedHashMap<>();
        public final Map<String, Bowler> bowling = new LinkedHashMap<>();
        public final Map<Integer, Integer> overRuns = new TreeMap<>();
        String striker, nonStriker; int nextIn = 2;
        Innings(int n) {
            number = n; team = Teams.batting(n).name();
            striker = Teams.batting(n).players().get(0);
            nonStriker = Teams.batting(n).players().get(1);
        }
        public double runRate() { return legalBalls == 0 ? 0 : round(runs * 6.0 / legalBalls); }
        public String striker() { return striker; }
        public String nonStriker() { return nonStriker; }
    }

    /** Where the next delivery will be bowled. */
    public record Slot(int game, int innings, int over, int ball, String battingTeam,
                       String batter, String nonStriker, String bowler) {}

    public final int oversPerInnings;
    public int game = 1;
    public long lastSeq;
    public final List<Innings> innings = new ArrayList<>();
    public final List<Ball> balls = new ArrayList<>();

    private Scorecard(int overs) { oversPerInnings = overs; }

    /** @param gameBalls balls of a single game, ordered by seq */
    public static Scorecard of(List<Ball> gameBalls, int oversPerInnings) {
        Scorecard s = new Scorecard(oversPerInnings);
        for (Ball b : gameBalls) s.apply(b);
        return s;
    }

    private void apply(Ball b) {
        game = b.game(); lastSeq = b.seq(); balls.add(b);
        while (innings.size() < b.innings()) innings.add(new Innings(innings.size() + 1));
        Innings in = innings.get(b.innings() - 1);
        Batter bat = in.batting.computeIfAbsent(b.batter(), Batter::new);
        in.batting.computeIfAbsent(b.nonStriker(), Batter::new);
        Bowler bowl = in.bowling.computeIfAbsent(b.bowler(), Bowler::new);

        in.runs += b.total(); in.extras += b.extras();
        in.partnershipRuns += b.total();
        in.overRuns.merge(b.over(), b.total(), Integer::sum);
        bat.runs += b.runsBat();
        if (!"wide".equals(b.extraType())) bat.balls++;
        if (b.runsBat() == 4) bat.fours++;
        if (b.runsBat() == 6) bat.sixes++;
        // byes and leg byes are not charged to the bowler
        bowl.runs += b.runsBat() + ("wide".equals(b.extraType()) || "noball".equals(b.extraType()) ? b.extras() : 0);
        if (b.legal()) { in.legalBalls++; bowl.legalBalls++; in.partnershipBalls++; }

        in.striker = b.batter(); in.nonStriker = b.nonStriker();
        // runs the batters physically ran decide who is on strike (the 1-run wide/no-ball penalty is not run)
        int ran = b.legal() ? b.total() : b.runsBat();
        if (ran % 2 == 1) swap(in);
        if (b.wicket()) {
            in.wickets++; bat.out = b.wicketType() + " b " + b.bowler(); bowl.wickets++;
            in.partnershipRuns = 0; in.partnershipBalls = 0;
            List<String> order = Teams.batting(b.innings()).players();
            if (in.nextIn < order.size()) {
                String next = order.get(in.nextIn++);
                if (b.batter().equals(in.striker)) in.striker = next; else in.nonStriker = next;
            }
        }
        if (b.legal() && in.legalBalls % 6 == 0) swap(in);
    }

    private static void swap(Innings in) { String t = in.striker; in.striker = in.nonStriker; in.nonStriker = t; }

    public Innings current() { return innings.isEmpty() ? null : innings.get(innings.size() - 1); }

    public boolean inningsOver(Innings in) {
        return in.wickets >= 10 || in.legalBalls >= oversPerInnings * 6
                || (in.number == 2 && in.runs > innings.get(0).runs);
    }

    public boolean gameOver() { return innings.size() == 2 && inningsOver(current()); }

    public Integer target() { return innings.size() == 2 ? innings.get(0).runs + 1 : null; }

    public String result() {
        if (!gameOver()) return null;
        int a = innings.get(0).runs, b = innings.get(1).runs;
        if (b > a) return Teams.AWAY.name() + " won by " + (10 - innings.get(1).wickets) + " wickets";
        if (a > b) return Teams.HOME.name() + " won by " + (a - b) + " runs";
        return "Match tied";
    }

    public Slot next() {
        Innings in = current();
        int g = game, n;
        if (in == null) n = 1;
        else if (!inningsOver(in)) n = in.number;
        else if (in.number == 1) n = 2;
        else { g++; n = 1; }
        boolean fresh = in == null || in.number != n || g != game;
        Innings live = fresh ? new Innings(n) : in;
        int over = live.legalBalls / 6 + 1;
        List<String> fielders = Teams.bowling(n).players();
        String bowler = fielders.get(6 + (over - 1) % 5);
        return new Slot(g, n, over, live.legalBalls % 6 + 1, live.team, live.striker, live.nonStriker, bowler);
    }

    /** The one over fans can predict right now: the first over that has not started. */
    public Map<String, Object> open() {
        Slot n = next();
        int g = n.game(), i = n.innings(), o = n.over();
        boolean started = balls.stream().anyMatch(b -> b.game() == n.game() && b.innings() == n.innings() && b.over() == n.over());
        if (started) {
            if (o < oversPerInnings) o++;
            else if (i == 1) { i = 2; o = 1; }
            else { g++; i = 1; o = 1; }
        }
        return Map.of("game", g, "innings", i, "over", o);
    }

    /** The view sent to clients. */
    public Map<String, Object> view() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("game", game); m.put("lastSeq", lastSeq); m.put("oversPerInnings", oversPerInnings);
        m.put("target", target()); m.put("result", result());
        List<Object> list = new ArrayList<>();
        for (Innings in : innings) {
            Map<String, Object> i = new LinkedHashMap<>();
            i.put("innings", in.number); i.put("team", in.team); i.put("runs", in.runs);
            i.put("wickets", in.wickets); i.put("overs", overs(in.legalBalls)); i.put("runRate", in.runRate());
            i.put("extras", in.extras);
            i.put("batting", in.batting.values()); i.put("bowling", in.bowling.values());
            list.add(i);
        }
        m.put("innings", list);
        m.put("summary", summary());
        m.put("open", open());
        return m;
    }

    /** Compact header that rides along with every ball message. */
    public Map<String, Object> summary() {
        Innings in = current();
        Map<String, Object> m = new LinkedHashMap<>();
        if (in == null) return m;
        m.put("innings", in.number); m.put("team", in.team); m.put("runs", in.runs); m.put("wickets", in.wickets);
        m.put("overs", overs(in.legalBalls)); m.put("runRate", in.runRate()); m.put("target", target());
        m.put("result", result());
        if (in.number == 2 && !gameOver()) {
            int need = target() - in.runs, left = oversPerInnings * 6 - in.legalBalls;
            m.put("need", need); m.put("ballsLeft", left); m.put("requiredRate", left == 0 ? 0 : round(need * 6.0 / left));
        }
        m.put("striker", line(in, in.striker)); m.put("nonStriker", line(in, in.nonStriker));
        m.put("bowler", balls.get(balls.size() - 1).bowler());
        m.put("open", open());
        return m;
    }

    private static String line(Innings in, String name) {
        Batter b = in.batting.get(name);
        return name + (b == null ? " 0 (0)" : " " + b.runs + " (" + b.balls + ")");
    }

    public static String overs(int legal) { return legal / 6 + "." + legal % 6; }
    static double round(double v) { return Math.round(v * 100) / 100.0; }
}
