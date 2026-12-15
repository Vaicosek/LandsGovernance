package dev.abex.gov.core;

import java.util.*;

/** Wilderness protection: containers and beds a player places outside any claim are theirs for a while; marked road and rail chunks can't be broken (John 2026-11-17, from the stack survey). */
public final class WildGuard {
    public static final class Rules {
        public boolean enabled = true;
        public long protectMillis = 14L * 86_400_000L;
        public long inactiveMillis = 7L * 86_400_000L;
        public int maxTags = 20000;
    }

    private final GovData data;
    public final Rules rules = new Rules();

    public WildGuard(GovData data) { this.data = data; }

    public static String key(String world, int x, int y, int z) { return world + ":" + x + ":" + y + ":" + z; }

    public void tag(String key, UUID owner, long now) {
        if (!rules.enabled || data.wildTags.size() >= rules.maxTags) return;
        data.wildTags.put(key, owner + "|" + now);
    }

    public void untag(String key) { data.wildTags.remove(key); }

    public UUID ownerOf(String key) {
        String v = data.wildTags.get(key);
        if (v == null) return null;
        try { return UUID.fromString(v.substring(0, v.indexOf('|'))); } catch (RuntimeException e) { return null; }
    }

    private long placedAt(String key) {
        String v = data.wildTags.get(key);
        try { return Long.parseLong(v.substring(v.indexOf('|') + 1)); } catch (RuntimeException e) { return 0; }
    }

    /** The owner's UUID when this block is protected from the actor now, else null. ownerLastSeen is millis (a player online now passes now). */
    public UUID blockedFor(String key, UUID actor, long now, long ownerLastSeen, boolean atWar) {
        if (!rules.enabled || atWar) return null;
        UUID owner = ownerOf(key);
        if (owner == null || owner.equals(actor)) return null;
        if (now - placedAt(key) >= rules.protectMillis) return null;
        if (now - ownerLastSeen >= rules.inactiveMillis) return null;
        return owner;
    }

    /** Drops tags older than the protection time; returns how many. */
    public int prune(long now) {
        int before = data.wildTags.size();
        data.wildTags.keySet().removeIf(k -> now - placedAt(k) >= rules.protectMillis);
        return before - data.wildTags.size();
    }

    public boolean toggleRoad(String chunkKey) { return data.roadChunks.add(chunkKey) || !data.roadChunks.remove(chunkKey); }

    public int roadCount() { return data.roadChunks.size(); }

    public boolean isRoad(String chunkKey) { return data.roadChunks.contains(chunkKey); }
}
