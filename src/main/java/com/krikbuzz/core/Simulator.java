package com.krikbuzz.core;

import java.util.Random;

/** Stateless ball generator: everything it needs comes from the scorecard, so restarts and failover are free. */
public final class Simulator {
    private final Random random;
    public Simulator(Random random) { this.random = random; }

    public Ball next(String matchId, Scorecard card, long seq, long now) {
        Scorecard.Slot s = card.next();
        int roll = random.nextInt(100), runs = 0, extras = 0;
        String extraType = null, wicket = null;
        if (roll < 30) runs = 0;
        else if (roll < 58) runs = 1;
        else if (roll < 67) runs = 2;
        else if (roll < 68) runs = 3;
        else if (roll < 80) runs = 4;
        else if (roll < 87) runs = 6;
        else if (roll < 92) wicket = new String[]{"bowled", "caught", "caught", "lbw", "stumped"}[random.nextInt(5)];
        else if (roll < 96) { extras = 1; extraType = "wide"; }
        else if (roll < 97) { extras = 1; extraType = "noball"; runs = random.nextInt(3); }
        else { extras = 1; extraType = "legbye"; }
        return new Ball(matchId, seq, s.game(), s.innings(), s.over(), s.ball(), s.battingTeam(),
                s.batter(), s.nonStriker(), s.bowler(), runs, extras, extraType, wicket, null, null, now);
    }
}
