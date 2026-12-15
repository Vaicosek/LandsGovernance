package dev.abex.gov.core;

import java.util.*;

/** Jail (Towny parity): a city sets a jail spot; officers with KICK jail a player for a few minutes; bail pays the city. */
public final class Jails {
    /** maxMinutes: longest sentence; bail: price paid to the jailing city to walk free (0 = no bail). */
    public record Settings(int maxMinutes, double bail) {}

    /** Who is jailed where, and until when (millis). */
    public static final class Sentence {
        public String city;
        public long until;
    }

    private final GovData data;
    private final LandBook book;
    private final Settings settings;

    public Jails(GovData data, LandBook book, Settings settings) { this.data = data; this.book = book; this.settings = settings; }

    public Settings settings() { return settings; }

    public Result setJail(UUID actor, String name, Spot spot) {
        Land land = book.land(name).orElse(null);
        if (!book.has(land, actor, Perm.SETTINGS)) return Result.no("You can't set the jail here.");
        if (book.landAt(spot.chunk()).orElse(null) != land) return Result.no("Stand inside " + land.name + " to set its jail.");
        land.jail = spot;
        return Result.ok("Jail set.");
    }

    public Result jail(UUID actor, String cityName, UUID target, int minutes, long now) {
        Land land = book.land(cityName).orElse(null);
        if (!book.has(land, actor, Perm.KICK)) return Result.no("You can't jail anyone here.");
        if (land.jail == null) return Result.no(land.name + " has no jail yet. Set one with /c jail set.");
        if (target.equals(land.owner)) return Result.no("The owner can't be jailed.");
        if (target.equals(actor)) return Result.no("You can't jail yourself.");
        if (minutes < 1) return Result.no("Jail for at least 1 minute.");
        isJailed(target, now);
        if (data.jailed.containsKey(target)) return Result.no("That player is already jailed.");
        Sentence s = new Sentence();
        s.city = land.name;
        int served = Math.min(minutes, settings.maxMinutes());
        s.until = now + served * 60_000L;
        data.jailed.put(target, s);
        return Result.ok("Jailed for " + served + " minutes.");
    }

    /** True while the sentence runs; an ended sentence is dropped here. */
    public boolean isJailed(UUID who, long now) {
        Sentence s = data.jailed.get(who);
        if (s == null) return false;
        if (now >= s.until) { data.jailed.remove(who); return false; }
        return true;
    }

    public Sentence sentence(UUID who) { return data.jailed.get(who); }

    public Result release(UUID actor, UUID target, long now) {
        if (!isJailed(target, now)) return Result.no("That player is not jailed.");
        Land land = book.land(data.jailed.get(target).city).orElse(null);
        if (land == null || !book.has(land, actor, Perm.KICK)) return Result.no("Only officers of the jailing city can release.");
        data.jailed.remove(target);
        return Result.ok("Released.");
    }

    /** The player pays the jailing city to walk free. */
    public Result bail(UUID who, EconomyPort economy, long now) {
        if (!isJailed(who, now)) return Result.no("You are not jailed.");
        if (settings.bail() <= 0 || economy == null) return Result.no("Bail is not allowed here; wait out the sentence.");
        Land land = book.land(data.jailed.get(who).city).orElse(null);
        if (!economy.withdraw(who, settings.bail())) return Result.no("Bail costs " + Lots.money(settings.bail()) + ".");
        if (land != null) Bank.record(land, now, who, settings.bail(), "Bail");
        data.jailed.remove(who);
        return Result.ok("Bail paid: " + Lots.money(settings.bail()) + ". You are free.");
    }
}
