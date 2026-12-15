package dev.abex.gov.core;

import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.ToLongFunction;

/**
 * Ruined cities, inactivity cleanup and reclaiming (Towny gap 4, 2026-11-16). Our own code; the rules follow Towny's
 * ruins (a fallen town stays as an open ruin for some days, its mayor can reclaim it for a price, then it is deleted).
 */
public final class Ruins {
    public record Settings(long inactiveMillis, long ruinMillis, double reclaimCost) {
        public static Settings defaults() { return new Settings(30 * 86_400_000L, 7 * 86_400_000L, 500); }
    }

    private final GovData data;
    private final LandBook book;
    private final Settings settings;
    private EconomyPort economy;

    public Ruins(GovData data, LandBook book, EconomyPort economy, Settings settings) {
        this.data = data; this.book = book; this.economy = economy; this.settings = settings;
    }

    public Settings settings() { return settings; }

    /** The city falls: open to everyone, debt gone (a positive treasury is kept and goes back on reclaim), deleted after ruinMillis unless reclaimed. */
    public void ruin(Land land, long now, String why) {
        if (land.ruinedAt > 0) return;
        land.ruinedAt = Math.max(1, now);
        land.ruinedOwner = land.owner;
        if (land.balance < 0) Bank.record(land, now, null, -land.balance, "City fell into ruin: debt cleared (" + why + ")"); // a positive treasury stays for the reclaim
        land.upkeepStrikes = 0;
        land.taxStrikes.clear();
        for (Lot l : land.lots.values()) { l.price = -1; l.rent = -1; }
        land.lots.values().removeIf(Lot::plain);
    }

    /**
     * Inactive cities fall into ruin; old ruins are deleted. lastSeen gives a member's last play time (now if online).
     * Returns the names that changed, with "ruined:" or "deleted:" in front.
     */
    public List<String> tick(long now, ToLongFunction<UUID> lastSeen, BiConsumer<String, String> announce) {
        if (data.ruinsSince == 0) data.ruinsSince = Math.max(1, now);
        List<String> out = new ArrayList<>();
        for (Land land : new ArrayList<>(data.lands.values())) {
            if (land.ruinedAt > 0) {
                if (now - land.ruinedAt >= settings.ruinMillis()) {
                    String name = land.name;
                    if (book.adminDelete(name, now).ok()) out.add("deleted:" + name);
                }
                continue;
            }
            if (settings.inactiveMillis() <= 0) continue;
            long last = data.ruinsSince; // nobody counts as inactive from before this feature started
            for (UUID m : land.members.keySet()) last = Math.max(last, lastSeen.applyAsLong(m));
            if (now - last >= settings.inactiveMillis()) {
                ruin(land, now, "nobody played for " + settings.inactiveMillis() / 86_400_000L + " days");
                announce.accept(land.name, land.name + " fell into ruin: nobody played there for " + settings.inactiveMillis() / 86_400_000L + " days.");
                out.add("ruined:" + land.name);
            }
        }
        return out;
    }

    /** /c reclaim: a former member pays reclaimCost and becomes the owner of the ruin. */
    public Result reclaim(UUID actor, String name, long now) {
        Land land = book.land(name).orElse(null);
        if (land == null || land.ruinedAt == 0) return Result.no("There is no ruin called " + name + ".");
        if (!land.members.containsKey(actor)) return Result.no("Only former members of " + land.name + " can reclaim it.");
        // the former owner has first call for 24 hours
        if (land.ruinedOwner != null && !actor.equals(land.ruinedOwner) && now - land.ruinedAt < 86_400_000L)
            return Result.no("The former owner has 24 hours to reclaim " + land.name + " first.");
        if (data.lands.values().stream().anyMatch(l -> l != land && actor.equals(l.owner))) return Result.no("You already own a city.");
        double cost = settings.reclaimCost();
        if (cost > 0) {
            if (economy == null) return Result.no("No economy plugin installed.");
            if (economy.balance(actor) < cost || !economy.withdraw(actor, cost)) return Result.no("Reclaiming costs " + Lots.money(cost) + ".");
        }
        land.ruinedAt = 0;
        land.ruinedOwner = null;
        book.changeOwner(land, actor);
        double kept = land.balance > 0 ? MoneyAmounts.cents(land.balance) : 0;
        String back = "";
        if (kept > 0 && economy != null) {
            economy.deposit(actor, kept);
            Bank.record(land, now, actor, -land.balance, "Ruin treasury returned on reclaim");
            back = " The ruin's treasury of " + Lots.money(kept) + " was paid back to you.";
        }
        return Result.ok("You reclaimed " + land.name + " for " + Lots.money(cost) + ". It is protected again and you are its owner." + back);
    }

    public long daysLeft(Land land, long now) {
        return Math.max(0, (land.ruinedAt + settings.ruinMillis() - now + 86_399_999L) / 86_400_000L);
    }
}
