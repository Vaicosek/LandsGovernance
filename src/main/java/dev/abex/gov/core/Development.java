package dev.abex.gov.core;

import java.util.*;
import java.util.function.ToDoubleFunction;

/**
 * City development (John 2026-11-17: "empty claims can't war big ones"). Points come from blocks players placed in the city's
 * claims (net, capped per chunk), members seen lately, the city's age and its settlement type; level 1-5 by config thresholds.
 * Our own rules; every number is in config (development.*).
 */
public final class Development {
    public static final long DAY = 86_400_000L;

    public static final class Rules {
        /** Points per net placed block, and the most one chunk can give (a tower can't farm it). */
        public double blockPoints = 0.05, chunkCap = 40;
        /** The most block points a whole city can have (0 = no total cap), so fake building across many chunks can't carry a level alone. */
        public double blockMax = 0;
        /** Points per member seen within activeMillis (at most activeMax members count). */
        public double activePoints = 5;
        public long activeMillis = 14 * DAY;
        public int activeMax = 20;
        public double agePointsPerDay = 0.5, ageCap = 30;
        public Map<String, Double> typePoints = new HashMap<>(Map.of("camp", 0.0, "village", 20.0, "city", 50.0, "capital", 80.0));
        /** Points needed for level 2, 3, 4, 5. */
        public double[] thresholds = {40, 120, 260, 500};
    }

    public final Rules rules;
    private final GovData data;
    private final LandBook book;
    /** Extra points from registered buildings (set by the building registry). */
    public ToDoubleFunction<Land> buildings = l -> 0;
    /** A member's last play time in millis (now if online); the plugin sets it from the server. */
    public java.util.function.ToLongFunction<UUID> lastSeen = u -> 0;
    /** Extra requirement per level, e.g. a Town Hall for level 3+: returns the highest level the city may have. */
    public java.util.function.ToIntFunction<Land> levelCap = l -> 5;

    public Development(GovData data, LandBook book, Rules rules) { this.data = data; this.book = book; this.rules = rules; }

    /** A player placed (+1) or broke (-1) a block inside the city's claim at this chunk. Breaking never goes below zero. */
    public void placed(Land land, String chunk, int delta) {
        if (land == null || chunk == null) return;
        land.devBlocks.merge(chunk, delta, (a, b) -> Math.max(0, a + b));
        if (land.devBlocks.getOrDefault(chunk, 0) <= 0) land.devBlocks.remove(chunk);
    }

    public double blockPoints(Land l) {
        double sum = 0;
        for (var e : l.devBlocks.entrySet()) {
            if (!l.chunks.contains(e.getKey())) continue; // blocks in chunks the city no longer holds don't count
            sum += Math.min(rules.chunkCap, Math.max(0, e.getValue()) * rules.blockPoints);
        }
        return rules.blockMax > 0 ? Math.min(sum, rules.blockMax) : sum;
    }

    public int activeMembers(Land l, long now) {
        int n = 0;
        for (UUID u : l.members.keySet()) {
            long seen = lastSeen.applyAsLong(u);
            if (seen > 0 && now - seen <= rules.activeMillis) n++;
        }
        return Math.min(n, rules.activeMax);
    }

    public double memberPoints(Land l, long now) { return activeMembers(l, now) * rules.activePoints; }

    public double agePoints(Land l, long now) {
        if (l.created <= 0 && now <= 0) return 0;
        return Math.min(rules.ageCap, Math.max(0, (now - l.created) / (double) DAY) * rules.agePointsPerDay);
    }

    public String typeOf(Land l) {
        Settlements s = book.settlements();
        return s == null ? "camp" : s.typeOf(l).label();
    }

    public double typePoints(Land l) { return rules.typePoints.getOrDefault(typeOf(l), 0.0); }

    public double points(Land l, long now) {
        return blockPoints(l) + memberPoints(l, now) + agePoints(l, now) + typePoints(l) + buildings.applyAsDouble(l);
    }

    /** 1-5 from the thresholds, limited by levelCap (a Town Hall for level 3+). */
    public int level(Land l, long now) {
        double p = points(l, now);
        int level = 1;
        for (double t : rules.thresholds) if (p >= t) level++;
        return Math.max(1, Math.min(Math.min(5, level), levelCap.applyAsInt(l)));
    }

    public String summary(Land l, long now) {
        return "Development level " + level(l, now) + " (" + Math.round(points(l, now)) + " points: building "
                + Math.round(blockPoints(l)) + ", members " + Math.round(memberPoints(l, now)) + ", age " + Math.round(agePoints(l, now))
                + ", type " + Math.round(typePoints(l)) + ", buildings " + Math.round(buildings.applyAsDouble(l)) + ")";
    }
}
