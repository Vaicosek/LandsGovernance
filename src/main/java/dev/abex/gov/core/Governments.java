package dev.abex.gov.core;

import java.util.*;
import java.util.function.ToLongFunction;

/**
 * Government types of a city (2026-11-17, John: "kingdom, republic, oligarchy, dictatorship, horde"). Our own code; the
 * ideas (a tier of governments that trade rights against costs) follow Civs' government types and the Towns and Nations
 * town-level upgrades, see NOTICE. Every number is in config.yml under "gov:".
 * <p>
 * Kingdom is today's default (no charter, a fixed owner) plus an heir; Republic is the elected-owner charter as before;
 * Oligarchy, Dictatorship and Horde are stored in {@link Land#gov}.
 */
public final class Governments {
    public enum Type {
        KINGDOM, REPUBLIC, OLIGARCHY, DICTATORSHIP, HORDE;
        public String label() { return name().toLowerCase(Locale.ROOT); }
        public static Type parse(String s) {
            if (s == null) return null;
            for (Type t : values()) if (t.label().equals(s.trim().toLowerCase(Locale.ROOT))) return t;
            return null;
        }
    }

    /** All the numbers. Mult = factor on the normal value. */
    public record Settings(double changeCost, long changeCooldownMillis, long heirInactiveMillis,
                           double oligarchyUpkeepMult, double oligarchyTaxCapMult, int oligarchsMin, int oligarchsMax, long voteExpiryMillis,
                           double dictatorTaxCapMult, double dictatorWarCostMult, double dictatorNoticeMult,
                           double revoltShare, int revoltMinMembers, long revoltWindowMillis,
                           int hordeMaxChunks, double hordeWarCostMult, double hordeCooldownMult, int hordeScoreMult, double hordeMoveCost) {
        public static Settings defaults() {
            long day = 86_400_000L;
            return new Settings(1000, 7 * day, 21 * day, 0.7, 1.5, 3, 5, day, 0.5, 0.5, 0.5, 0.6, 3, 7 * day, 4, 0.5, 0.5, 2, 100);
        }
    }

    /** A pending oligarchy decision: each oligarch confirms by running the same command; a majority carries it out. */
    public static final class Proposal {
        public Set<UUID> approvals = new LinkedHashSet<>();
        public long expires;
        /** The "/c ..." arguments that make the same decision again (what Approve runs); null if unknown. */
        public String command;
    }

    /** The /c arguments being run right now, so a proposal remembers how to approve it. Set by the command handler. */
    public static final ThreadLocal<String> COMMAND = new ThreadLocal<>();

    /** An oligarch asked for a decision; the others should hear about it. */
    public record Ask(Land land, UUID asker, String decision, String command, Set<UUID> others) {}
    public java.util.function.Consumer<Ask> asked = a -> { };
    public static String describeDecision(String decision) {
        String[] w = decision.split(" ", 2);
        return switch (w[0]) { case "withdraw" -> "withdraw " + w[1]; case "tax" -> "set the tax to " + w[1]; case "claim" -> "claim a chunk"; case "war" -> "declare " + decision; default -> decision; };
    }

    private final GovData data;
    private final LandBook book;
    private Settings s;

    public Governments(GovData data, LandBook book, Settings settings) { this.data = data; this.book = book; this.s = settings; }

    public Settings settings() { return s; }
    public void settings(Settings settings) { this.s = settings; }

    public Type typeOf(Land land) {
        Type t = Type.parse(land.gov);
        if (t != null) return t;
        return data.charters.getOrDefault(land.name, new Charter()).mode == Charter.Mode.REPUBLIC ? Type.REPUBLIC : Type.KINGDOM;
    }

    // ----- numbers the rest of the plugin reads -----

    public double upkeepMult(Land land) { return switch (typeOf(land)) { case OLIGARCHY -> s.oligarchyUpkeepMult(); case HORDE -> 0; default -> 1; }; }
    public double taxCapMult(Land land) { return switch (typeOf(land)) { case OLIGARCHY -> s.oligarchyTaxCapMult(); case DICTATORSHIP -> s.dictatorTaxCapMult(); default -> 1; }; }
    public double warCostMult(Land land) { return switch (typeOf(land)) { case DICTATORSHIP -> s.dictatorWarCostMult(); case HORDE -> s.hordeWarCostMult(); default -> 1; }; }
    public double warNoticeMult(Land land) { return typeOf(land) == Type.DICTATORSHIP ? s.dictatorNoticeMult() : 1; }
    public double warCooldownMult(Land land) { return typeOf(land) == Type.HORDE ? s.hordeCooldownMult() : 1; }
    public int killScoreMult(Land land) { return land != null && typeOf(land) == Type.HORDE ? s.hordeScoreMult() : 1; }
    /** Hard cap on claimed chunks (Integer.MAX_VALUE = none). */
    public long chunkCap(Land land) { return typeOf(land) == Type.HORDE ? s.hordeMaxChunks() : Long.MAX_VALUE; }
    /** Lots, estates and depots exist only where people settle. */
    public boolean settled(Land land) { return typeOf(land) != Type.HORDE; }

    // ----- changing the government -----

    public Result set(UUID actor, Land land, Type type, long now) {
        if (land == null || !actor.equals(land.owner)) return Result.no("Only the owner can change the government.");
        if (land.ruinedAt > 0) return Result.no(land.name + " is in ruins; reclaim it first.");
        Type now_ = typeOf(land);
        if (now_ == type) return Result.ok(land.name + " is a " + type.label() + " already.");
        if (land.govChangedAt != null && now - land.govChangedAt < s.changeCooldownMillis())
            return Result.no("The government can change again in " + ((s.changeCooldownMillis() - (now - land.govChangedAt) + 3_599_999L) / 3_600_000L) + " hours.");
        if (data.elections.values().stream().anyMatch(e -> e.land.equalsIgnoreCase(land.name) && e.state == Election.State.OPEN))
            return Result.no("Finish or cancel the open election first.");
        if (type == Type.OLIGARCHY) {
            Set<UUID> o = oligarchsOf(land);
            if (o.size() < s.oligarchsMin()) return Result.no("An oligarchy needs " + s.oligarchsMin() + "-" + s.oligarchsMax() + " named oligarchs (now " + o.size() + "): /c oligarch add <member>.");
        }
        if (type == Type.HORDE && land.chunks.size() > s.hordeMaxChunks())
            return Result.no("A horde holds at most " + s.hordeMaxChunks() + " chunks; unclaim down to that first (" + land.chunks.size() + " now).");
        if (type == Type.HORDE && (!land.lots.isEmpty() || !land.estates.isEmpty() || !land.plots.isEmpty()))
            return Result.no("A horde has no lots or estates: sell or dissolve them first.");
        double cost = s.changeCost();
        if (cost > 0) {
            if (land.balance < cost) return Result.no("Changing the government costs " + Lots.money(cost) + " from the treasury.");
            Bank.record(land, now, actor, -cost, "Government changed to " + type.label());
        }
        land.govChangedAt = now;
        land.revolts.clear();
        land.proposals.clear();
        if (type == Type.REPUBLIC) { data.charters.put(land.name, new Charter(Charter.Mode.REPUBLIC, now)); land.gov = null; }
        else if (type == Type.KINGDOM) { data.charters.put(land.name, new Charter(Charter.Mode.NONE, now)); land.gov = null; }
        else { if (data.charters.getOrDefault(land.name, new Charter()).mode == Charter.Mode.REPUBLIC) data.charters.put(land.name, new Charter(Charter.Mode.NONE, now)); land.gov = type.label(); }
        return Result.ok(land.name + " is now " + (type == Type.OLIGARCHY ? "an " : "a ") + type.label() + (cost > 0 ? " (cost " + Lots.money(cost) + ")." : "."));
    }

    // ----- kingdom: the heir -----

    public Result setHeir(UUID actor, Land land, UUID heir) {
        if (land == null || !actor.equals(land.owner)) return Result.no("Only the ruler names an heir.");
        if (typeOf(land) != Type.KINGDOM) return Result.no("Only a kingdom has an heir (it is a " + typeOf(land).label() + ").");
        if (heir != null && (!land.members.containsKey(heir) || heir.equals(actor))) return Result.no("The heir must be another member of the city.");
        land.heir = heir;
        return Result.ok(heir == null ? "No heir named." : "Heir named. They take over if you leave or stay away for " + s.heirInactiveMillis() / 86_400_000L + " days.");
    }

    /** The heir takes the crown when the ruler left or has been away too long. Returns true if the crown moved. */
    public boolean heirTakeover(Land land, ToLongFunction<UUID> lastSeen, long now) {
        if (land.heir == null || land.ruinedAt > 0 || typeOf(land) != Type.KINGDOM || s.heirInactiveMillis() <= 0) return false;
        if (!land.members.containsKey(land.heir)) { land.heir = null; return false; }
        if (now - lastSeen.applyAsLong(land.owner) < s.heirInactiveMillis()) return false;
        crown(land);
        return true;
    }

    /** The owner steps down: the heir becomes owner. */
    public Result abdicate(UUID actor, Land land) {
        if (land == null || !actor.equals(land.owner)) return Result.no("Only the ruler can step down.");
        if (typeOf(land) != Type.KINGDOM || land.heir == null || !land.members.containsKey(land.heir)) return Result.no("Name an heir first (/c heir <member>); only a kingdom can pass the crown.");
        crown(land);
        return Result.ok("The crown passed to the heir. You are a member now.");
    }

    private void crown(Land land) {
        book.changeOwner(land, land.heir);
        land.heir = null;
    }

    // ----- oligarchy: a named few decide together -----

    public Set<UUID> oligarchsOf(Land land) {
        Set<UUID> out = new LinkedHashSet<>();
        out.add(land.owner);
        for (UUID u : land.oligarchs) if (land.members.containsKey(u)) out.add(u);
        return out;
    }

    public Result oligarch(UUID actor, Land land, UUID target, boolean add) {
        if (land == null || !actor.equals(land.owner)) return Result.no("Only the owner names the oligarchs.");
        if (target.equals(land.owner)) return Result.no("The owner is an oligarch already.");
        if (add) {
            if (!land.members.containsKey(target)) return Result.no("Oligarchs must be members of the city.");
            if (oligarchsOf(land).size() >= s.oligarchsMax()) return Result.no("An oligarchy has at most " + s.oligarchsMax() + " oligarchs.");
            land.oligarchs.add(target);
            if (book.roles().rank(land.members.get(target)) > book.roles().rank(book.roles().belowTop())) land.members.put(target, book.roles().belowTop()); // oligarchs need the rights to act
            return Result.ok("Oligarch added (" + oligarchsOf(land).size() + ").");
        }
        if (typeOf(land) == Type.OLIGARCHY && oligarchsOf(land).size() <= s.oligarchsMin()) return Result.no("An oligarchy needs at least " + s.oligarchsMin() + " oligarchs.");
        return land.oligarchs.remove(target) ? Result.ok("Oligarch removed.") : Result.no("That member is not an oligarch.");
    }

    /**
     * Gate for decisions an oligarchy takes together (withdraw, war, tax, claims). Outside an oligarchy: always ok.
     * Inside: only oligarchs may act; the first asks, the others confirm by running the same command with the same
     * numbers, and the one that makes a majority gets ok (and the decision is carried out by that command).
     */
    public Result gate(Land land, UUID actor, String decision, long now) {
        if (land == null || typeOf(land) != Type.OLIGARCHY) return Result.ok("");
        Set<UUID> council = oligarchsOf(land);
        if (!council.contains(actor)) return Result.no(land.name + " is an oligarchy: only its oligarchs decide this.");
        land.proposals.values().removeIf(p -> p.expires <= now);
        Proposal p = land.proposals.computeIfAbsent(decision, k -> { Proposal n = new Proposal(); n.expires = now + s.voteExpiryMillis(); return n; });
        if (p.command == null) p.command = COMMAND.get();
        p.approvals.add(actor);
        p.approvals.retainAll(council);
        int need = council.size() / 2 + 1;
        if (p.approvals.size() >= need) { land.proposals.remove(decision); return Result.ok(""); }
        Set<UUID> others = new LinkedHashSet<>(council); others.removeAll(p.approvals);
        asked.accept(new Ask(land, actor, decision, p.command, others));
        return Result.no("Oligarchy: " + p.approvals.size() + " of " + need + " approvals for \"" + decision + "\". Another oligarch approves in the Government page" + (p.command == null ? "" : " or with /c " + p.command) + ".");
    }

    // ----- dictatorship: the people can rise -----

    public Result revolt(UUID actor, Land land, long now) {
        if (land == null || !land.members.containsKey(actor)) return Result.no("Only members can revolt.");
        if (typeOf(land) != Type.DICTATORSHIP) return Result.no(land.name + " is a " + typeOf(land).label() + ", not a dictatorship.");
        if (actor.equals(land.owner)) return Result.no("The dictator does not revolt against themself.");
        land.revolts.values().removeIf(t -> now - t >= s.revoltWindowMillis());
        land.revolts.put(actor, now);
        int people = land.members.size() - 1;
        int need = (int) Math.max(1, Math.ceil(people * s.revoltShare()));
        if (land.members.size() < s.revoltMinMembers()) { land.revolts.remove(actor); return Result.no("A revolt needs a city of at least " + s.revoltMinMembers() + " members."); }
        if (land.revolts.size() >= need) {
            land.revolts.clear();
            land.gov = null;
            data.charters.put(land.name, new Charter(Charter.Mode.REPUBLIC, now));
            land.govChangedAt = now;
            return Result.ok("The revolt succeeded: " + land.name + " is a republic now.");
        }
        return Result.ok("You joined the revolt: " + land.revolts.size() + " of " + need + " members needed within " + s.revoltWindowMillis() / 86_400_000L + " days.");
    }

    // ----- horde: the camp moves -----

    /** /c camp: the horde packs up and settles on the chunk the leader stands in (one chunk, a fee from the treasury). */
    public Result moveCamp(UUID actor, Land land, ChunkPos where, Spot spot, long now) {
        if (land == null || !actor.equals(land.owner)) return Result.no("Only the horde's leader moves the camp.");
        if (typeOf(land) != Type.HORDE) return Result.no("Only a horde can move its camp.");
        if (book.landAt(where).isPresent()) return Result.no("Move the camp onto free land.");
        if (book.near(land, where) != null) return Result.no("Too close to another city.");
        Result far = book.centreFree(land, where, spot);
        if (!far.ok()) return far;
        double cost = s.hordeMoveCost();
        if (cost > 0 && land.balance < cost) return Result.no("Moving the camp costs " + Lots.money(cost) + " from the treasury.");
        if (cost > 0) Bank.record(land, now, actor, -cost, "Camp moved");
        book.relocate(land, where, spot);
        return Result.ok("The horde settled here" + (cost > 0 ? " (cost " + Lots.money(cost) + ")." : "."));
    }
}
