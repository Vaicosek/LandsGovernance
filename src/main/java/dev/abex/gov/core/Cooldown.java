package dev.abex.gov.core;

import java.util.*;

/** Per-player minimum gap between two actions (chat lines, clicks). */
public final class Cooldown {
    private final Map<UUID, Long> last = new HashMap<>();

    /** True and starts the gap when the player may act now; false while the gap runs. gapMillis 0 = no limit. */
    public boolean ready(UUID who, long now, long gapMillis) {
        if (gapMillis <= 0) return true;
        Long before = last.get(who);
        if (before != null && now - before < gapMillis) return false;
        last.put(who, now);
        return true;
    }

    public void forget(UUID who) { last.remove(who); }
}
