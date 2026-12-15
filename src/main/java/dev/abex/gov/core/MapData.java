package dev.abex.gov.core;

import java.util.*;
import java.util.function.Function;

/** What the web map shows (Towny gap 5): every city's chunks per world, realm, owner, lots on offer, wars, ruins. */
public final class MapData {
    /** Muted map colours; a realm's cities share one. */
    static final String[] COLOURS = {"#b9975b", "#7f9f8a", "#a67c6d", "#8a93b0", "#b0a06a", "#9a7fa3", "#6f9aa3", "#a3906f"};

    public record City(String name, String owner, String realm, String colour, int members, double balance, boolean ruined,
                       boolean atWar, List<int[]> chunks, List<int[]> outposts, List<int[]> forSale) {}

    public static String colour(String key) {
        return COLOURS[Math.floorMod(key.toLowerCase(Locale.ROOT).hashCode(), COLOURS.length)];
    }

    /** world -> cities with their chunks in that world. */
    public static Map<String, List<City>> build(GovData data, RealmService realms, Wars wars, Function<UUID, String> names) {
        Map<String, List<City>> out = new TreeMap<>();
        for (Land land : data.lands.values()) {
            Map<String, List<int[]>> byWorld = new TreeMap<>(), posts = new HashMap<>(), sale = new HashMap<>();
            for (String key : land.chunks) {
                ChunkPos c = ChunkPos.fromKey(key);
                int[] xz = {c.x(), c.z()};
                byWorld.computeIfAbsent(c.world(), w -> new ArrayList<>()).add(xz);
                if (land.outposts.contains(key)) posts.computeIfAbsent(c.world(), w -> new ArrayList<>()).add(xz);
                Lot lot = land.lots.get(key);
                if (lot != null && lot.offered() && !lot.rented) sale.computeIfAbsent(c.world(), w -> new ArrayList<>()).add(xz);
            }
            String realm = realms == null ? null : realms.ofCity(land.name).map(r -> r.shown()).orElse(null);
            boolean war = wars != null && wars.ofCity(land.name).map(w -> w.state == Wars.State.ACTIVE).orElse(false);
            for (var e : byWorld.entrySet())
                out.computeIfAbsent(e.getKey(), w -> new ArrayList<>()).add(new City(land.shown(), names.apply(land.owner), realm,
                        colour(realm != null ? realm : land.name), land.members.size(), Math.round(land.balance * 100) / 100.0,
                        land.ruinedAt > 0, war, e.getValue(), posts.getOrDefault(e.getKey(), List.of()), sale.getOrDefault(e.getKey(), List.of())));
        }
        out.values().forEach(l -> l.sort(Comparator.comparing(City::name, String.CASE_INSENSITIVE_ORDER)));
        return out;
    }
}
