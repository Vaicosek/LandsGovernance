package dev.abex.gov.core;

import java.util.*;
import java.util.function.ToLongFunction;

/**
 * Settlement types (2026-11-17, John): Camp, Village, City, Capital. Our own code; the idea of a ladder of town levels with
 * requirements follows Towns and Nations' upgrades.yml and Civs' town types (configs only, see NOTICE). Every number is in
 * config.yml under "settlement:".
 * <p>
 * Stored in {@link Land#settlement} as "camp", "village" or "city"; null = a city that existed before this feature (full features).
 * Capital is derived: a city that is the capital of its realm. A horde is always a camp.
 */
public final class Settlements {
    public enum Type {
        CAMP, VILLAGE, CITY, CAPITAL;
        public String label() { return name().toLowerCase(Locale.ROOT); }
        public static Type parse(String s) {
            if (s == null) return null;
            for (Type t : values()) if (t.label().equals(s.trim().toLowerCase(Locale.ROOT))) return t;
            return null;
        }
    }

    public record Settings(String start, int campMaxChunks, long campDecayMillis, int villageMaxChunks, int villageMinMembers, double villageUpkeepMult,
                           double villageTaxCapMult, double toVillageCost, int cityMinMembers, int cityMinChunks, double toCityCost,
                           int capitalBonusChunks, double capitalWarLossShare, int campOutposts, int villageOutposts, int cityOutposts, int capitalOutposts) {
        public Settings withStart(String start) { return new Settings(start, campMaxChunks, campDecayMillis, villageMaxChunks, villageMinMembers, villageUpkeepMult, villageTaxCapMult, toVillageCost, cityMinMembers, cityMinChunks, toCityCost, capitalBonusChunks, capitalWarLossShare, campOutposts, villageOutposts, cityOutposts, capitalOutposts); }
        public static Settings defaults() {
            return new Settings("camp", 4, 7 * 86_400_000L, 12, 3, 0.5, 0.5, 500, 6, 8, 3000, 8, 0.1, 0, 1, 2, 3);
        }
    }

    private final GovData data;
    private final LandBook book;
    private Settings s;

    public Settlements(GovData data, LandBook book, Settings settings) { this.data = data; this.book = book; this.s = settings; }

    public Settings settings() { return s; }
    public void settings(Settings settings) { this.s = settings; }

    /** A freshly founded city starts at the configured type. */
    public void founded(Land land) { Type t = Type.parse(s.start()); land.settlement = (t == null || t == Type.CAPITAL) ? "camp" : t.label(); }

    public boolean isCapital(Land land) {
        RealmService r = book.realms();
        return r != null && r.ofCity(land.name).map(x -> x.capital != null && x.capital.equalsIgnoreCase(land.name)).orElse(false);
    }

    private Type stored(Land land) {
        Governments g = book.governments();
        if (g != null && g.typeOf(land) == Governments.Type.HORDE) return Type.CAMP;
        Type t = Type.parse(land.settlement);
        return t == null || t == Type.CAPITAL ? Type.CITY : t;
    }

    public Type typeOf(Land land) {
        Type t = stored(land);
        return t == Type.CITY && isCapital(land) ? Type.CAPITAL : t;
    }

    // ----- numbers the rest of the plugin reads -----

    public long chunkCap(Land land) {
        return switch (typeOf(land)) { case CAMP -> s.campMaxChunks(); case VILLAGE -> s.villageMaxChunks(); default -> Long.MAX_VALUE; };
    }
    public long chunkBonus(Land land) { return typeOf(land) == Type.CAPITAL ? s.capitalBonusChunks() : 0; }
    public double upkeepMult(Land land) { return switch (typeOf(land)) { case CAMP -> 0; case VILLAGE -> s.villageUpkeepMult(); default -> 1; }; }
    public double taxCapMult(Land land) { return typeOf(land) == Type.VILLAGE ? s.villageTaxCapMult() : 1; }
    public boolean lots(Land land) { Type t = typeOf(land); return t != Type.CAMP; }
    public boolean depot(Land land) { Type t = typeOf(land); return t == Type.CITY || t == Type.CAPITAL; }
    public int outpostCap(Land land) {
        return switch (typeOf(land)) { case CAMP -> s.campOutposts(); case VILLAGE -> s.villageOutposts(); case CITY -> s.cityOutposts(); case CAPITAL -> s.capitalOutposts(); };
    }

    // ----- upgrade -----

    private Type next(Type t) { return t == Type.CAMP ? Type.VILLAGE : t == Type.VILLAGE ? Type.CITY : null; }

    /** What is still missing for the next upgrade (empty = ready); the menu shows these lines. */
    public List<String> requirements(Land land) {
        List<String> out = new ArrayList<>();
        Type now = stored(land);
        Type to = next(now);
        if (to == null) { out.add(typeOf(land) == Type.CAPITAL ? "A capital is the top settlement." : "A city is the top settlement; make it a realm capital for more."); return out; }
        int members = land.members.size(), chunks = land.chunks.size();
        if (to == Type.VILLAGE) {
            if (members < s.villageMinMembers()) out.add("Members: " + members + " of " + s.villageMinMembers());
            if (land.balance < s.toVillageCost()) out.add("Treasury: " + Lots.money(land.balance) + " of " + Lots.money(s.toVillageCost()));
        } else {
            if (members < s.cityMinMembers()) out.add("Members: " + members + " of " + s.cityMinMembers());
            if (chunks < s.cityMinChunks()) out.add("Chunks: " + chunks + " of " + s.cityMinChunks());
            if (land.balance < s.toCityCost()) out.add("Treasury: " + Lots.money(land.balance) + " of " + Lots.money(s.toCityCost()));
        }
        return out;
    }

    public Result upgrade(UUID actor, Land land, long now) {
        if (land == null || !actor.equals(land.owner)) return Result.no("Only the owner upgrades the settlement.");
        if (land.ruinedAt > 0) return Result.no(land.name + " is in ruins.");
        Governments g = book.governments();
        if (g != null && g.typeOf(land) == Governments.Type.HORDE) return Result.no("A horde stays a camp; change the government to settle.");
        Type now_ = stored(land);
        Type to = next(now_);
        if (to == null) return Result.no(requirements(land).getFirst());
        List<String> missing = requirements(land);
        if (!missing.isEmpty()) return Result.no("Upgrade to " + to.label() + " needs: " + String.join("; ", missing) + ".");
        double cost = to == Type.VILLAGE ? s.toVillageCost() : s.toCityCost();
        if (cost > 0) Bank.record(land, now, actor, -cost, "Upgrade to " + to.label());
        land.settlement = to.label();
        return Result.ok(land.name + " is a " + to.label() + " now" + (cost > 0 ? " (cost " + Lots.money(cost) + ")." : "."));
    }

    // ----- downgrade -----

    private Type prev(Type t) { return t == Type.CITY ? Type.VILLAGE : t == Type.VILLAGE ? Type.CAMP : null; }

    /** What a downgrade would cost the city; shown before /c downgrade confirm. */
    public String downgradeWarning(Land land) {
        Type to = prev(stored(land));
        if (to == null) return "";
        List<String> loses = new ArrayList<>();
        long cap = to == Type.CAMP ? s.campMaxChunks() : s.villageMaxChunks();
        if (land.chunks.size() > cap) loses.add((land.chunks.size() - cap) + " chunks (newest first, estate land kept)");
        int outs = to == Type.CAMP ? s.campOutposts() : s.villageOutposts();
        if (land.outposts.size() > outs) loses.add((land.outposts.size() - outs) + " outposts");
        if (to == Type.CAMP && (!land.lots.isEmpty() || !land.plots.isEmpty())) loses.add("all lots (holders are refunded)");
        if (!depotsOf(land).isEmpty() && to != Type.CITY) loses.add("the depot");
        String features = to == Type.CAMP ? "lots, the depot" : "the depot";
        return "Downgrading " + land.name + " to a " + to.label() + ". You lose: " + features + (loses.isEmpty() ? "" : ". Right now that removes: " + String.join(", ", loses))
                + (to == Type.CAMP ? ". A camp with nobody online for " + s.campDecayMillis() / 86_400_000L + " days turns back into free land." : ".");
    }

    private boolean depot(Type t) { return t == Type.CITY || t == Type.CAPITAL; }

    private List<Depot> depotsOf(Land land) { return data.depots.values().stream().filter(d -> land.name.equalsIgnoreCase(d.city)).toList(); }

    public Result downgrade(UUID actor, Land land, boolean confirmed) {
        if (land == null || !actor.equals(land.owner)) return Result.no("Only the owner downgrades the settlement.");
        if (typeOf(land) == Type.CAPITAL) return Result.no("A capital cannot be downgraded; move the realm capital first.");
        Type to = prev(stored(land));
        if (to == null) return Result.no(land.name + " is a " + stored(land).label() + ": nothing below it.");
        if (to == Type.CAMP && !land.estates.isEmpty()) return Result.no("Dissolve your estates first: a camp has no estates.");
        if (!depot(to) && depotsOf(land).stream().anyMatch(d -> !d.entries.isEmpty()))
            return Result.no("The depot still holds suppliers' goods. Empty it first (suppliers take their items back, or /c shop depot remove once it is empty), then downgrade.");
        if (!confirmed) return Result.no(downgradeWarning(land) + " Run /c downgrade confirm to do it.");
        land.settlement = to.label();
        long now = System.currentTimeMillis();
        book.trimToLimit(land);
        int outs = outpostCap(land);
        while (land.outposts.size() > outs) book.releaseChunk(land, land.outposts.iterator().next());
        if (to == Type.CAMP) {
            for (String k : new ArrayList<>(land.lots.keySet())) book.refundLot(land, k, now);
            for (String k : new ArrayList<>(land.plots.keySet())) book.refundLot(land, k, now);
            land.lots.clear(); land.plots.clear(); land.paid.clear(); land.friends.clear();
        }
        if (!depot(land)) for (var it = data.depots.values().iterator(); it.hasNext();) {
            Depot d = it.next();
            if (!land.name.equalsIgnoreCase(d.city)) continue;
            for (Depot.Entry e : d.entries) data.depotNotices.put(e.supplier(), land.name + " is no longer big enough for a depot, so it is closed. Your items stay in the chest at " + d.key + "; take them back from there.");
            it.remove();
        }
        return Result.ok(land.name + " is a " + to.label() + " now.");
    }

    // ----- camp decay -----

    /** A camp (and a horde) with no member online for campDecayMillis turns back into free land. Returns the names removed. */
    public List<String> decay(long now, ToLongFunction<UUID> lastSeen) {
        List<String> out = new ArrayList<>();
        if (s.campDecayMillis() <= 0) return out;
        for (Land land : new ArrayList<>(data.lands.values())) {
            if (land.ruinedAt > 0 || stored(land) != Type.CAMP || isCapital(land)) continue;
            long last = Math.max(land.created, 0);
            for (UUID m : land.members.keySet()) last = Math.max(last, lastSeen.applyAsLong(m));
            if (now - last < s.campDecayMillis()) continue;
            String name = land.name;
            if (book.adminDelete(name, now).ok()) out.add(name);
        }
        return out;
    }

    /** A capital that loses a war pays a share of its treasury to the winner. Returns the amount moved. */
    public double warLoss(Land loser, Land winner, long now) {
        if (loser == null || winner == null || typeOf(loser) != Type.CAPITAL || s.capitalWarLossShare() <= 0) return 0;
        double pay = Math.floor(Math.max(0, loser.balance) * s.capitalWarLossShare() * 100) / 100;
        if (pay <= 0) return 0;
        Bank.record(loser, now, null, -pay, "Capital lost a war");
        Bank.record(winner, now, null, pay, "War loot from the capital " + loser.name);
        return pay;
    }
}
