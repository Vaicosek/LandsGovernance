package dev.abex.gov.core;

import java.util.*;
import java.util.function.BiConsumer;

/**
 * Lots for sale and for rent, and lot types (Towny gap 2, 2026-11-16).
 * Our own code; the commands and types follow Towny's /plot forsale, /plot claim, /plot set (shop, farm, arena, embassy).
 */
public final class Lots {
    private final GovData data;
    private final LandBook book;
    private EconomyPort economy;
    private int rentGrace = 1; // an unpaid rent day ends the rental at once: one day's rent no longer buys days of use

    public Lots(GovData data, LandBook book, EconomyPort economy) { this.data = data; this.book = book; this.economy = economy; }

    public void setEconomy(EconomyPort economy) { this.economy = economy; }
    public void setRentGrace(int days) { this.rentGrace = Math.max(1, days); }

    public static Optional<Lot> at(Land land, ChunkPos chunk) { return Optional.ofNullable(land.lots.get(chunk.key())); }

    private static Lot lot(Land land, ChunkPos chunk) { return land.lots.computeIfAbsent(chunk.key(), k -> new Lot()); }

    private static void tidy(Land land, ChunkPos chunk) {
        Lot l = land.lots.get(chunk.key());
        if (l != null && l.plain()) land.lots.remove(chunk.key());
    }

    private Result check(Land land, ChunkPos chunk) {
        if (land == null) return Result.no("Stand inside a city.");
        if (book.estateAt(chunk).isPresent()) return Result.no("This chunk belongs to an estate; use /c estate commands.");
        if (land.ruinedAt > 0) return Result.no(land.name + " is in ruins.");
        if (!book.lotsAllowed(land)) return Result.no(land.name + " is a " + (book.settlements() != null && book.governments() != null && book.governments().settled(land) ? book.settlements().typeOf(land).label() : "horde") + ": no lots. /c upgrade shows how to grow.");
        return null;
    }

    /** /c lot sell <price>: the holder sells their own lot, or a lot manager sells a lot the city holds. */
    public Result sell(UUID actor, ChunkPos chunk, double price) {
        Land land = book.landAt(chunk).orElse(null);
        Result bad = check(land, chunk); if (bad != null) return bad;
        if (!MoneyAmounts.optional(price)) return Result.no(MoneyAmounts.HELP);
        UUID holder = land.plots.get(chunk.key());
        Lot l = land.lots.get(chunk.key());
        if (holder != null) {
            if (!holder.equals(actor)) return Result.no("Only the lot holder can sell this lot.");
            if (l != null && l.rented) return Result.no("You rent this lot; give it back with /c lot revoke instead.");
        } else if (!book.has(land, actor, Perm.PLOTS)) return Result.no("You need the PLOTS permission to sell city lots.");
        l = lot(land, chunk);
        l.price = price; l.rent = -1;
        return Result.ok("Lot for sale for " + money(price) + ". Players buy it with /c lot buy while standing here.");
    }

    /** /c lot rent <per day>: a lot manager rents out a lot the city holds. */
    public Result rent(UUID actor, ChunkPos chunk, double perDay) {
        Land land = book.landAt(chunk).orElse(null);
        Result bad = check(land, chunk); if (bad != null) return bad;
        if (!book.has(land, actor, Perm.PLOTS)) return Result.no("You need the PLOTS permission to rent out city lots.");
        if (land.plots.containsKey(chunk.key())) return Result.no("Someone holds this lot; only lots the city holds can be rented out.");
        if (!MoneyAmounts.positive(perDay)) return Result.no(MoneyAmounts.HELP);
        Lot l = lot(land, chunk);
        l.rent = perDay; l.price = -1;
        return Result.ok("Lot for rent at " + money(perDay) + " a day. Players rent it with /c lot buy while standing here.");
    }

    /** /c lot unsell: takes the lot off the market. */
    public Result unsell(UUID actor, ChunkPos chunk) {
        Land land = book.landAt(chunk).orElse(null);
        if (land == null) return Result.no("Stand inside a city.");
        Lot l = land.lots.get(chunk.key());
        if (l == null || !l.offered()) return Result.no("This lot is not on offer.");
        UUID holder = land.plots.get(chunk.key());
        if (holder != null ? !holder.equals(actor) : !book.has(land, actor, Perm.PLOTS)) return Result.no("You can't change this offer.");
        l.price = -1; l.rent = -1;
        tidy(land, chunk);
        return Result.ok("The lot is no longer on offer.");
    }

    /** /c lot type <type>: lot managers set what the lot is for. */
    public Result type(UUID actor, ChunkPos chunk, String raw) {
        Land land = book.landAt(chunk).orElse(null);
        Result bad = check(land, chunk); if (bad != null) return bad;
        if (!book.has(land, actor, Perm.PLOTS)) return Result.no("You need the PLOTS permission to set lot types.");
        String t = Lot.type(raw);
        if (t == null) return Result.no("Lot types: " + String.join(", ", new TreeSet<>(Lot.TYPES)) + ".");
        lot(land, chunk).type = t;
        tidy(land, chunk);
        return Result.ok("Lot type: " + t + ". " + explain(t));
    }

    public static String explain(String type) {
        return switch (type) {
            case "shop" -> "Visitors may open doors and use buttons here.";
            case "farm" -> "Every city member may plant and harvest crops and breed animals here.";
            case "arena" -> "PvP is always on here.";
            case "embassy" -> "Players from outside the city may buy or rent it.";
            default -> "A normal lot.";
        };
    }

    /** /c lot buy: buys or rents the offered lot you stand on. */
    public Result buy(UUID actor, ChunkPos chunk, long now) {
        if (economy == null) return Result.no("No economy plugin installed.");
        Land land = book.landAt(chunk).orElse(null);
        Result bad = check(land, chunk); if (bad != null) return bad;
        Lot l = land.lots.get(chunk.key());
        if (l == null || !l.offered()) return Result.no("This lot is not for sale or rent.");
        UUID holder = land.plots.get(chunk.key());
        if (actor.equals(holder)) return Result.no("You already hold this lot.");
        if (land.banned.contains(actor)) return Result.no("You are banned from this city.");
        if (!land.members.containsKey(actor) && !"embassy".equals(l.type)) return Result.no("Only members of " + land.name + " can buy this lot (embassy lots are open to everyone).");
        boolean renting = l.price < 0;
        double cost = renting ? l.rent : l.price;
        if (cost > 0 && (economy.balance(actor) < cost || !economy.withdraw(actor, cost))) return Result.no("You need " + money(cost) + ".");
        if (holder == null) {
            if (cost > 0) Bank.record(land, now, actor, cost, renting ? "Lot rent" : "Lot sold");
        } else {
            try { if (cost > 0) economy.deposit(holder, cost); }
            catch (RuntimeException e) { economy.deposit(actor, cost); return Result.no("The seller could not be paid; nothing changed."); }
        }
        land.plots.put(chunk.key(), actor);
        if (!renting && cost > 0) land.paid.put(chunk.key(), cost); else land.paid.remove(chunk.key());
        l.rented = renting; l.rentStrikes = 0;
        if (!renting) { l.price = -1; l.rent = -1; }
        tidy(land, chunk);
        return Result.ok(renting ? "You rent this lot for " + money(cost) + " a day, paid each day from your balance. /c lot revoke gives it back."
                : "You bought this lot for " + money(cost) + ".");
    }

    /** The holder gave up or lost the lot: a rented lot goes back on offer at its rent. */
    public static void released(Land land, String chunkKey) {
        land.paid.remove(chunkKey);
        Lot l = land.lots.get(chunkKey);
        if (l == null) return;
        l.rented = false; l.rentStrikes = 0;
        if (l.plain()) land.lots.remove(chunkKey);
    }

    /** Daily rent: the renter pays the city; after rentGrace unpaid days the lot goes back to the city. */
    public void rentDay(long now, BiConsumer<String, String> announce) {
        if (economy == null) return;
        for (Land land : data.lands.values()) {
            if (land.ruinedAt > 0) continue;
            for (Map.Entry<String, Lot> e : new ArrayList<>(land.lots.entrySet())) {
                Lot l = e.getValue();
                if (!l.rented) continue;
                UUID renter = land.plots.get(e.getKey());
                if (renter == null) { released(land, e.getKey()); continue; }
                if (economy.balance(renter) >= l.rent && economy.withdraw(renter, l.rent)) {
                    Bank.record(land, now, renter, l.rent, "Lot rent");
                    l.rentStrikes = 0;
                } else if (++l.rentStrikes >= rentGrace) {
                    land.plots.remove(e.getKey());
                    released(land, e.getKey());
                    announce.accept(land.name, "A rented lot went back to the city after " + rentGrace + " unpaid days.");
                }
            }
        }
    }

    /** Offers in a city, for /c lot list. */
    public List<Map.Entry<String, Lot>> offers(Land land) {
        return land.lots.entrySet().stream().filter(e -> e.getValue().offered()).toList();
    }

    public static String money(double v) { return String.format(Locale.ROOT, "%.2f", v); }
}
