package com.krikbuzz.core;

/** One delivery. Immutable except commentary, which is filled in later by the commentator. */
public record Ball(String matchId, long seq, int game, int innings, int over, int ball,
                   String battingTeam, String batter, String nonStriker, String bowler,
                   int runsBat, int extras, String extraType, String wicketType,
                   String commentary, String commentarySource, long ts) {
    /** Wides and no-balls are re-bowled, so they never advance the over. */
    public boolean legal() { return !"wide".equals(extraType) && !"noball".equals(extraType); }
    public int total() { return runsBat + extras; }
    public boolean wicket() { return wicketType != null; }
}
