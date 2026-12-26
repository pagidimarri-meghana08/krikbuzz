package com.krikbuzz.core;

import java.util.*;
import java.util.regex.*;

/** Anti-hallucination check: every number a model writes must already exist in the data we gave it. */
public final class NumberGuard {
    private static final List<String> WORDS = List.of("zero", "one", "two", "three", "four", "five", "six",
            "seven", "eight", "nine", "ten", "eleven", "twelve");
    private static final Pattern TOKEN = Pattern.compile("\\d+(?:\\.\\d+)?|[a-z]+");

    public static boolean onlyUses(String text, Collection<String> allowed) {
        Matcher m = TOKEN.matcher(text.toLowerCase());
        while (m.find()) {
            String t = m.group();
            if (Character.isDigit(t.charAt(0))) { if (!allowed.contains(t)) return false; }
            else if (WORDS.indexOf(t) >= 2 && !allowed.contains(String.valueOf(WORDS.indexOf(t)))) return false;
            else if (t.equals("hundred") || t.equals("fifty") || t.equals("century") || t.equals("hattrick")) return false;
        }
        return true;
    }
}
