package com.krikbuzz.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * One line per ball, off the live path. Balls are queued and written in small batches by a single
 * background thread, which keeps free LLM rate limits happy. Each line is checked against its ball;
 * anything suspicious is replaced by a template.
 */
public class Commentator {
    public record Line(Ball ball, String text, String source) {}
    private static final ObjectMapper JSON = new ObjectMapper();
    private final BlockingQueue<Ball> queue = new LinkedBlockingQueue<>(500);
    private final Llm llm;
    private final Predicate<String> watched;
    private final Consumer<Line> out;

    public Commentator(Llm llm, Predicate<String> watched, Consumer<Line> out) { this.llm = llm; this.watched = watched; this.out = out; }

    /** Never blocks the caller. */
    public void enqueue(Ball b) {
        if (!queue.offer(b)) out.accept(new Line(b, template(b), "auto"));
    }

    /** Writes commentary for whatever is waiting (up to 6 balls). */
    public void drain() {
        List<Ball> batch = new ArrayList<>();
        queue.drainTo(batch, 6);
        if (batch.isEmpty()) return;
        // do not spend model quota on a match nobody is watching
        JsonNode lines = batch.stream().anyMatch(b -> watched.test(b.matchId())) ? generate(batch) : null;
        for (Ball b : batch) {
            String text = lines == null ? "" : lines.path(String.valueOf(b.seq())).asText("").trim();
            if (grounded(text, b)) out.accept(new Line(b, text, "ai"));
            else out.accept(new Line(b, template(b), "auto"));
        }
    }

    private JsonNode generate(List<Ball> batch) {
        StringBuilder facts = new StringBuilder();
        for (Ball b : batch) facts.append(facts(b)).append('\n');
        String raw = llm.complete("You are a lively cricket commentator. For each delivery write ONE line under 20 words. "
                + "Use only the facts of that delivery: no scores, statistics, shot directions, fielders or numbers that are not listed. "
                + "Reply with only a JSON object mapping seq to line.", facts.toString(), 5000);
        if (raw == null) return null;
        try {
            return JSON.readTree(raw.substring(raw.indexOf('{'), raw.lastIndexOf('}') + 1));
        } catch (Exception e) { return null; }
    }

    static String facts(Ball b) {
        return "seq=" + b.seq() + " over=" + b.over() + " ball=" + b.ball() + " batter=" + b.batter() + " bowler=" + b.bowler()
                + " runsOffBat=" + b.runsBat() + " extra=" + (b.extraType() == null ? "none" : b.extraType() + " " + b.extras())
                + " wicket=" + (b.wicket() ? b.wicketType() : "no");
    }

    static boolean grounded(String text, Ball b) {
        if (text.isEmpty() || text.length() > 200) return false;
        String t = text.toLowerCase();
        if (!b.wicket() && t.matches(".*\\b(wicket|dismissed|bowled him|gone|is out|caught)\\b.*")) return false;
        if (b.runsBat() != 6 && t.matches(".*\\b(six|sixer|maximum)\\b.*")) return false;
        if (b.runsBat() != 4 && t.matches(".*\\b(four|boundary)\\b.*")) return false;
        Set<String> allowed = new HashSet<>();
        for (int n : new int[]{b.runsBat(), b.extras(), b.total(), b.over(), b.ball()}) allowed.add(String.valueOf(n));
        return NumberGuard.onlyUses(text, allowed);
    }

    static String template(Ball b) {
        String who = b.bowler() + " to " + b.batter() + ": ";
        if (b.wicket()) return who + "OUT! " + b.batter() + " is " + b.wicketType() + ".";
        if ("wide".equals(b.extraType())) return who + "wide, one extra and the ball will be bowled again.";
        if ("noball".equals(b.extraType())) return who + "no-ball!" + (b.runsBat() > 0 ? " Plus " + b.runsBat() + " off the bat." : "");
        if ("legbye".equals(b.extraType())) return who + "off the pads, a leg bye.";
        return who + switch (b.runsBat()) {
            case 0 -> "dot ball, good pressure.";
            case 1 -> "nudged away for a single.";
            case 4 -> "FOUR! Races to the rope.";
            case 6 -> "SIX! That is huge.";
            default -> "they run " + b.runsBat() + ".";
        };
    }
}
