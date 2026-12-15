package dev.abex.gov.core;

import java.util.*;
import java.util.function.*;

/**
 * Siege blueprints (Pactoria idea): a city buys tiers from its treasury, in order. In a live war the best tier owned by the
 * enemy side sets how many blocks one explosion may break in the war zone, on top of what the explosions flag already allows.
 */
public final class Blueprints {
    public record Tier(String id, String label, double cost, int cap) { }

    public static List<Tier> defaults() {
        return List.of(new Tier("ram", "Ram", 2000, 8), new Tier("cannon", "Cannon", 5000, 24), new Tier("trebuchet", "Trebuchet", 12000, 64));
    }

    private final LandBook book;
    private final Wars wars;
    private final List<Tier> tiers;
    /** Share of the treasury a member below owner may spend per day on blueprints, counted together with withdrawals (1 = no cap). */
    public double share = 1;

    public Blueprints(LandBook book, Wars wars, List<Tier> tiers) { this.book = book; this.wars = wars; this.tiers = List.copyOf(tiers); }

    public List<Tier> tiers() { return tiers; }

    /** Explosions in one war zone share one budget per window (stacked TNT can't beat the tier). */
    public long windowMillis = 30_000;
    private final Map<String, long[]> windows = new HashMap<>(); // defending city -> {window start, blocks used}

    public String zoneKey(ChunkPos chunk) { return book.landAt(chunk).map(l -> l.name.toLowerCase(Locale.ROOT)).orElse(null); }

    /** Blocks that may still be broken in this chunk's war zone in the current window. */
    public int allowance(ChunkPos chunk, long now) {
        int cap = blastCap(chunk);
        String key = zoneKey(chunk);
        if (cap <= 0 || key == null) return 0;
        long[] w = windows.get(key);
        if (w == null || now - w[0] >= windowMillis) return cap;
        return (int) Math.max(0, cap - w[1]);
    }

    public void spend(ChunkPos chunk, int blocks, long now) {
        String key = zoneKey(chunk);
        if (key == null || blocks <= 0) return;
        long[] w = windows.get(key);
        if (w == null || now - w[0] >= windowMillis) { w = new long[]{now, 0}; windows.put(key, w); }
        w[1] += blocks;
    }

    public Result buy(UUID actor, String city, String tierId, long now) {
        Land land = book.land(city).orElse(null);
        if (land == null) return Result.no("No city called " + city + ".");
        if (!book.has(land, actor, Perm.SETTINGS)) return Result.no("Only members with the SETTINGS permission can buy blueprints for " + land.name + ".");
        if (land.ruinedAt > 0) return Result.no(land.name + " is in ruins.");
        int at = -1;
        for (int i = 0; i < tiers.size(); i++) if (tiers.get(i).id().equalsIgnoreCase(tierId)) at = i;
        if (at < 0) return Result.no("Unknown blueprint. Tiers: " + String.join(", ", tiers.stream().map(Tier::id).toList()) + ".");
        Tier t = tiers.get(at);
        if (land.blueprints.contains(t.id())) return Result.no(land.name + " already owns the " + t.label() + " blueprint.");
        if (at > 0 && !land.blueprints.contains(tiers.get(at - 1).id())) return Result.no("Buy the " + tiers.get(at - 1).label() + " blueprint first.");
        if (wars.ofCity(land.name).isPresent()) return Result.no(land.name + " is in a war: the treasury is locked until it is over.");
        double room = Bank.roomToday(land, actor, now, share);
        if (t.cost() > room + 0.0001) return Result.no("Members below owner may take out at most " + Math.round(share * 100) + "% of the treasury per day (withdrawals, city-shop payouts and blueprints together): you can spend " + Lots.money(room) + " more today.");
        if (land.balance < t.cost()) return Result.no("The " + t.label() + " blueprint costs " + (long) t.cost() + " from the treasury; " + land.name + " has " + (long) land.balance + ".");
        Bank.record(land, now, actor, -t.cost(), "Siege blueprint: " + t.label());
        land.blueprints.add(t.id());
        return Result.ok(land.name + " bought the " + t.label() + " blueprint: explosions in a war zone may break up to " + t.cap() + " blocks each.");
    }

    /** The most blocks one explosion may break for this city, from its best blueprint (0 = none). */
    public int cap(Land land) {
        int best = 0;
        for (Tier t : tiers) if (land.blueprints.contains(t.id())) best = Math.max(best, t.cap());
        return best;
    }

    /** Blocks an explosion may break in this chunk because of a live war: the best blueprint of the side opposing the chunk's city, else 0. */
    public int blastCap(ChunkPos chunk) {
        Optional<Wars.War> w = wars.activeWarAt(chunk);
        Land at = book.landAt(chunk).orElse(null);
        if (w.isEmpty() || at == null) return 0;
        boolean defending = w.get().defenderSide().stream().anyMatch(c -> c.equalsIgnoreCase(at.name));
        int best = 0;
        for (String c : defending ? w.get().attackerSide() : w.get().defenderSide()) best = Math.max(best, book.land(c).map(this::cap).orElse(0));
        return best;
    }

    /**
     * Blocks that stay in the explosion: those the flag allows, plus at most cap of the rest that lie in a war zone, nearest first.
     */
    public static <B> List<B> blast(List<B> blocks, Predicate<B> flagAllows, Predicate<B> inWarZone, int cap, ToDoubleFunction<B> distance) {
        List<B> out = new ArrayList<>();
        List<B> rest = new ArrayList<>();
        for (B b : blocks) { if (flagAllows.test(b)) out.add(b); else if (cap > 0 && inWarZone.test(b)) rest.add(b); }
        rest.sort(Comparator.comparingDouble(distance));
        out.addAll(rest.subList(0, Math.min(cap, rest.size())));
        return out;
    }
}
