package dev.abex.gov.core;

import java.util.*;
import java.util.function.Function;

/**
 * PlaceholderAPI values (Towny gap 5): %vcities_city%, _role, _realm, _treasury, _members, _chunks, _war, _here,
 * _here_owner, _lot. Returns "" when there is nothing to show, null for an unknown name.
 */
public final class Placeholders {
    public static final List<String> NAMES = List.of("city", "role", "realm", "treasury", "members", "chunks", "war", "here", "here_owner", "lot");

    private final LandBook book;
    private final RealmService realms;
    private final Wars wars;
    private final Function<UUID, String> names;

    public Placeholders(LandBook book, RealmService realms, Wars wars, Function<UUID, String> names) {
        this.book = book; this.realms = realms; this.wars = wars; this.names = names;
    }

    /** The city a player belongs to: the one they own, else the first by name. */
    private Land cityOf(UUID player) {
        List<Land> mine = book.landsOf(player).stream().map(book::land).flatMap(Optional::stream).toList();
        return mine.stream().filter(l -> player.equals(l.owner)).findFirst().orElse(mine.isEmpty() ? null : mine.getFirst());
    }

    /** here = the chunk the player stands in, or null when offline. */
    public String value(UUID player, ChunkPos here, String name) {
        String key = name.toLowerCase(Locale.ROOT);
        if (!NAMES.contains(key)) return null;
        Land city = cityOf(player);
        Land at = here == null ? null : book.landAt(here).orElse(null);
        return switch (key) {
            case "city" -> city == null ? "" : city.shown();
            case "role" -> city == null ? "" : city.members.getOrDefault(player, "");
            case "realm" -> city == null || realms == null ? "" : realms.ofCity(city.name).map(r -> r.shown()).orElse("");
            case "treasury" -> city == null ? "" : Lots.money(city.balance);
            case "members" -> city == null ? "" : String.valueOf(city.members.size());
            case "chunks" -> city == null ? "" : String.valueOf(city.chunks.size());
            case "war" -> city == null || wars == null ? "" : wars.ofCity(city.name).map(w -> {
                String enemy = w.attackerSide().stream().anyMatch(c -> c.equalsIgnoreCase(city.name)) ? w.defender : w.attacker;
                return (w.state == Wars.State.ACTIVE ? "At war with " : "War declared: ") + enemy;
            }).orElse("");
            case "here" -> here == null ? "" : at == null ? "Wilderness" : at.ruinedAt > 0 ? "Ruins of " + at.shown() : at.shown();
            case "here_owner" -> at == null ? "" : names.apply(at.owner);
            case "lot" -> {
                if (at == null) yield "";
                Lot l = at.lots.get(here.key());
                UUID holder = at.plots.get(here.key());
                if (l != null && l.price >= 0) yield "For sale " + Lots.money(l.price);
                if (l != null && l.rent > 0 && !l.rented) yield "For rent " + Lots.money(l.rent) + "/day";
                yield holder == null ? "" : names.apply(holder);
            }
            default -> null;
        };
    }
}
