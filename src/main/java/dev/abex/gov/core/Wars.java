/*
 * City wars: declare, notice period, war window, PvP-kill score, war chest, result, conquest of claims, surrender.
 *
 * Rules adapted from UnitedWar (github.com/United-Lands/UnitedWar, commit 66ef3d5c091e2eec75b4185873d4dcb12bf2a997,
 * GPL-3.0, see NOTICE): the WarResult table (strong / normal / narrow wins, draw, surrenders, with the attacker and
 * defender payout shares and which side loses claims), PVP_KILL and leader-kill scoring, the war chest both sides pay
 * into, warmup before the war, the war duration, and war immunity for the defender afterwards.
 * Modified by AbexTech 2026-11-16: rewritten on our cities (no Towny); one attacker and one defender city (no allies,
 * mercenaries, war camps or sieges); the chest is money from the city treasuries; conquest unclaims the loser's newest
 * chunks; defaults follow John's notes (24 h notice, 48 h war).
 *
 * This program is free software: you can redistribute it and/or modify it under the terms of the
 * GNU General Public License as published by the Free Software Foundation, version 3.
 * It is distributed WITHOUT ANY WARRANTY; see the GNU General Public License for details.
 */
package dev.abex.gov.core;

import java.util.*;

public final class Wars {
    public enum State { DECLARED, ACTIVE, ENDED }

    /** From UnitedWar WarResult: name, attacker share, defender share of the chest, side that loses claims. */
    public enum Outcome {
        STRONG_DEFENDER_WIN("Overwhelming defender victory", 0, 1, "attacker"),
        NORMAL_DEFENDER_WIN("Defender victory", 0, 1, "attacker"),
        NARROW_DEFENDER_WIN("Close defender victory", 0.25, 0.75, null),
        DRAW("Draw", 0.5, 0.5, null),
        PEACE("Peace treaty", 0.5, 0.5, null),
        NARROW_ATTACKER_WIN("Close attacker victory", 0.75, 0.25, null),
        NORMAL_ATTACKER_WIN("Attacker victory", 1, 0, "defender"),
        STRONG_ATTACKER_WIN("Overwhelming attacker victory", 1, 0, "defender"),
        SURRENDER_DEFENDER("Defenders surrendered", 1, 0, "defender"),
        SURRENDER_ATTACKER("Attackers surrendered", 0, 1, "attacker"),
        CORE_ATTACKER_WIN("Core taken: attacker victory", 1, 0, "defender"),
        CORE_DEFENDER_WIN("Core held: defender victory", 0, 1, "attacker");
        public final String label; public final double attackerShare, defenderShare; public final String losesClaims;
        Outcome(String label, double a, double d, String loses) { this.label = label; attackerShare = a; defenderShare = d; losesClaims = loses; }
    }

    /** How a war is won. Capture = take and hold the other side's core (home chunk); KILLS is reserved for the kill-points mode (not built: rules pending). */
    public enum WarMode { CAPTURE, KILLS }

    /** Realm-war rules, all from config (war.*): how long the core must be held, the join lock, the age a city needs (members come from Settings.minMembers). */
    public static final class Rules {
        public long coreHoldMillis = 30 * 60_000L;
        /** Occupation: a city that loses a conquest war is occupied by the winner's realm (instead of losing chunks) and pays a tax per chunk a day (at most the max). */
        public boolean occupation = false;
        public double occupationTax = 5.0; // per chunk per day
        /** A revolt is possible this long after the occupation began, and once per cooldown. */
        public long revoltDelayMillis = 72 * 3_600_000L, revoltCooldownMillis = 7 * 86_400_000L;
        /** Peace terms: money demanded per war point, points per demanded chunk, points the occupied side needs to demand freedom. */
        public double peacePayPerPoint = 0.1, peacePointsPerChunk = 2000, peaceFreePoints = 5000;
        public long joinLockMillis = 7 * 86_400_000L;
        public long minCityAgeMillis = 0;
        /** Declaration gates (0 = off): chunks and treasury the attacker needs, how many times bigger than the target it may be, wait after a failed declaration. */
        public int minChunks = 0;
        public double minTreasury = 0, maxSizeGap = 0;
        public long failCooldownMillis = 0, capitalImmunityMillis = 0;
        /** An attacker may declare on a city at most this many development levels above its own (99 = off). */
        public int maxLevelGap = 99;
        /** Battle sessions: fighting and capture happen only inside these windows (daily start times in `zone`). Empty = fighting any time (old continuous war). */
        public List<java.time.LocalTime> sessionTimes = new ArrayList<>();
        public java.time.ZoneId zone = java.time.ZoneId.of("Europe/Prague");
        public long sessionMillis = 60 * 60_000L;
        public int sessionsPerWar = 7;
        /** Capture mode: points per minute for the side in control of the core, the multiplier for the side that retakes it, the cap on the score balance. */
        public double controlPointsPerMinute = 10, reversalBonus = 3, balanceCap = 20_000;
        /** Score gap for a crushing and a decisive win when sessions run (0 = the old score bands). */
        public double crushing = 15_000, decisive = 5_000;
        /** Kill-farm guard: no points for the same victim again within killRepeatMillis, at most killsPerVictim scoring kills of one victim per war (0 = off). */
        public long killRepeatMillis = 5 * 60_000L;
        public int killsPerVictim = 3;
        /** Money the winner takes from each defending city's treasury per chunk the city holds (0 = off). */
        public double plunderPerChunk = 0;
    }
    /** Time source; tests set it. */
    public java.util.function.LongSupplier clock = System::currentTimeMillis;
    /** Players in jail score no kills for their killers. */
    public java.util.function.Predicate<UUID> jailed = u -> false;
    /** The cities with the biggest markets: a war on one needs an attacker of at least its development level. */
    public java.util.function.Predicate<Land> tradeCapital = l -> false;
    /** City development (levels), or null = every city is level 1. */
    public Development dev;
    public final Rules rules = new Rules();

    /** Counts of players on each side standing in a chunk: {attackers, defenders}. */
    public interface CorePresence { int[] count(War w, ChunkPos chunk); }

    public static final class War {
        public int id;
        public String attacker, defender;
        public State state = State.DECLARED;
        public long declaredAt, startsAt, endsAt;
        public int attackerScore, defenderScore;
        public double chest;
        public Outcome outcome;
        public boolean snapshotted;
        public List<String> lostChunks = new ArrayList<>();
        /** Blocks (world:x:y:z) that enemies placed or broke, or that blew up, in the two cities while the war was on. Only these are put back. */
        public Set<String> changed = new LinkedHashSet<>();
        /** Realm war: attacker and defender are realm names; these are the cities locked in at the declaration (null = city war). */
        public List<String> attackerCities, defenderCities;
        public boolean realm;
        /** Border-claim war: the attacker is a realm, the defender is ONE city (named in defender). */
        public boolean border;
        public WarMode mode = WarMode.CAPTURE;
        /** Tug-of-war at the defender's core: milliseconds toward the attacker (+) or the defender (-). */
        public long progress;
        public double carryA, carryD;
        /** Battle sessions that have started so far, and the start of the latest one. */
        public int sessionsRun;
        /** The core chunk of each side, fixed at declaration (chunk keys), or null. */
        public String coreA, coreD;
        /** A revolt: the occupied city (attacker) against the capital of its occupier realm (defender). */
        public boolean revolt;
        /** The pending peace offer: who made it ("attacker"/"defender"), the kind (white, pay, chunks, free) and the amount. */
        public String peaceBy, peaceKind;
        public double peaceAmount;
        /** Chunk count of every city in the war (lower-case name) at declaration: plunder and conquest are priced from it, so unclaiming mid-war saves nothing. */
        public Map<String, Integer> chunkSnap = new HashMap<>();
        public long sessionAt;
        /** Kill-farm guard: victim id -> time of their last scoring death, and number of scoring deaths. */
        public Map<String, Long> lastKill = new LinkedHashMap<>();
        public Map<String, Integer> kills = new LinkedHashMap<>();
        /** Milliseconds the attackers (resp. defenders) have held the other side's core without a break, and the best such run. */
        public long attackerHold, defenderHold, attackerBest, defenderBest, lastCore;
        public List<String> attackerSide() { return attackerCities != null ? attackerCities : List.of(attacker); }
        public List<String> defenderSide() { return defenderCities != null ? defenderCities : List.of(defender); }
        public boolean involves(String city) { return onSide(attackerSide(), city) || onSide(defenderSide(), city); }
        public List<String> cities() { List<String> all = new ArrayList<>(attackerSide()); all.addAll(defenderSide()); return all; }
    }

    static boolean onSide(List<String> side, String city) { return side.stream().anyMatch(c -> c.equalsIgnoreCase(city)); }

    public record Settings(double declareCost, long noticeMillis, long lengthMillis, double chestShare, int killScore,
                           double leaderKillMultiplier, double claimsLostShare, long immunityMillis,
                           long cooldownMillis, int minMembers, double costPerChunk) {
        /** The rules without the anti-abuse limits (cooldown, member minimum, per-chunk cost); config.yml sets those. */
        public Settings(double declareCost, long noticeMillis, long lengthMillis, double chestShare, int killScore,
                        double leaderKillMultiplier, double claimsLostShare, long immunityMillis) {
            this(declareCost, noticeMillis, lengthMillis, chestShare, killScore, leaderKillMultiplier, claimsLostShare, immunityMillis, 0, 0, 0);
        }
        public static Settings defaults() {
            return new Settings(1000, 24 * 3_600_000L, 48 * 3_600_000L, 0.1, 10, 1.5, 0.2, 72 * 3_600_000L);
        }
    }

    /** What changed on a tick, for the plugin to announce and to snapshot / restore chunks. */
    public record Change(War war, State to) {}

    private final GovData data;
    private final LandBook book;
    private Settings settings;

    public Wars(GovData data, LandBook book, Settings settings) { this.data = data; this.book = book; this.settings = settings; }

    public Settings settings() { return settings; }

    public List<War> open() { return data.wars.stream().filter(w -> w.state != State.ENDED).toList(); }

    public Optional<War> ofCity(String city) {
        return open().stream().filter(w -> w.involves(city)).findFirst();
    }

    /** The city a player acts for: their own city first, else one where they hold SETTINGS, else any of theirs. */
    private Optional<Land> cityOf(UUID player) {
        List<Land> mine = book.landsOf(player).stream().map(book::land).flatMap(Optional::stream).toList();
        return mine.stream().filter(l -> player.equals(l.owner) && l.ruinedAt == 0).findFirst()
                .or(() -> mine.stream().filter(l -> book.has(l, player, Perm.SETTINGS)).findFirst())
                .or(() -> mine.stream().findFirst());
    }

    /** What declaring on a city costs: the base cost plus a price per chunk the defender holds. */
    public double cost(Land target) { return settings.declareCost + settings.costPerChunk * target.chunks.size(); }

    /** The attacker of a war that ended can't go neutral for 7 days (stops hit-and-hide). */
    private void noNeutral(War w, long now) { book.land(w.attacker).ifPresent(l -> l.noNeutralUntil = now + 7 * 86_400_000L); }

    public boolean windows() { return !rules.sessionTimes.isEmpty(); }

    /** Start (millis) of the battle session that contains `now`, or 0 when none is on. */
    public long sessionStart(long now) {
        if (!windows()) return 0;
        java.time.LocalDate day = java.time.Instant.ofEpochMilli(now).atZone(rules.zone).toLocalDate();
        for (int back = 1; back >= 0; back--)
            for (java.time.LocalTime t : rules.sessionTimes) {
                long start = day.minusDays(back).atTime(t).atZone(rules.zone).toInstant().toEpochMilli();
                if (start <= now && now < start + rules.sessionMillis) return start;
            }
        return 0;
    }

    /** The next session start after `now`. */
    public long nextSession(long now) {
        if (!windows()) return 0;
        java.time.LocalDate day = java.time.Instant.ofEpochMilli(now).atZone(rules.zone).toLocalDate();
        long best = Long.MAX_VALUE;
        for (int fwd = 0; fwd <= 1; fwd++)
            for (java.time.LocalTime t : rules.sessionTimes) {
                long start = day.plusDays(fwd).atTime(t).atZone(rules.zone).toInstant().toEpochMilli();
                if (start > now) best = Math.min(best, start);
            }
        return best;
    }

    /** True when the war is active and, with battle sessions on, a session is running: fighting, building and capture only count then. */
    public boolean live(War w) { return w.state == State.ACTIVE && (!windows() || sessionStart(clock.getAsLong()) > 0); }

    private long lengthMillis() {
        if (!windows()) return settings.lengthMillis;
        int perDay = Math.max(1, rules.sessionTimes.size());
        return ((rules.sessionsPerWar + perDay - 1) / perDay + 1) * 86_400_000L;
    }

    private void advanceSession(War w, long now) {
        long s = sessionStart(now);
        if (w.state == State.ACTIVE && s > 0 && s != w.sessionAt && w.sessionsRun < rules.sessionsPerWar) { w.sessionAt = s; w.sessionsRun++; }
    }

    private boolean timeUp(War w, long now) {
        if (now >= w.endsAt) return true;
        return windows() && w.sessionsRun >= rules.sessionsPerWar && now >= w.sessionAt + rules.sessionMillis;
    }

    /** Outcome from the score balance (capped): crushing, decisive or close; a dead heat falls to who was ahead at the core. */
    public Outcome scoreOutcome(War w) {
        double cap = rules.balanceCap > 0 ? rules.balanceCap : Double.MAX_VALUE;
        double d = Math.max(-cap, Math.min(cap, w.attackerScore - w.defenderScore));
        if (d == 0) return w.progress > 0 ? Outcome.NARROW_ATTACKER_WIN : w.progress < 0 ? Outcome.NARROW_DEFENDER_WIN : Outcome.DRAW;
        boolean att = d > 0; double m = Math.abs(d);
        if (m >= rules.crushing) return att ? Outcome.STRONG_ATTACKER_WIN : Outcome.STRONG_DEFENDER_WIN;
        if (m >= rules.decisive) return att ? Outcome.NORMAL_ATTACKER_WIN : Outcome.NORMAL_DEFENDER_WIN;
        return att ? Outcome.NARROW_ATTACKER_WIN : Outcome.NARROW_DEFENDER_WIN;
    }

    public boolean isCapital(Land l) {
        RealmService rs = book.realms();
        return rs != null && rs.ofCity(l.name).map(x -> x.capital != null && x.capital.equalsIgnoreCase(l.name)).orElse(false);
    }

    public int levelOf(Land l, long now) { return dev == null ? 1 : dev.level(l, now); }

    /** The gates that depend on the target: capital only against a capital, size gap, development level. border = a border-claim war (exempt from size and level). */
    public Result mayDeclareOn(Land own, Land target, long now, boolean border) {
        if (isCapital(target) && !isCapital(own)) return Result.no("Only a capital can declare war on a capital.");
        if (border) return Result.ok("");
        if (rules.maxSizeGap > 0 && own.chunks.size() > rules.maxSizeGap * Math.max(1, target.chunks.size()))
            return Result.no(own.name + " holds " + own.chunks.size() + " chunks, more than " + (rules.maxSizeGap == Math.floor(rules.maxSizeGap) ? String.valueOf((long) rules.maxSizeGap) : String.valueOf(rules.maxSizeGap)) + " times the " + target.chunks.size() + " of " + target.name + ". Pick a target closer to your size.");
        int mine = levelOf(own, now), theirs = levelOf(target, now);
        if (tradeCapital.test(target) && mine < theirs)
            return Result.no(target.name + " has the biggest market on the server (a trade capital): your city is development level " + mine + "; it is level " + theirs + ". You must be at least its level. Build up first.");
        if (theirs > mine + rules.maxLevelGap) return Result.no("Your city is development level " + mine + "; " + target.name + " is level " + theirs + ". Build up first.");
        return Result.ok("");
    }

    /** The gates on the declaring city itself: members, age, chunks, treasury, and the wait after a failed declaration. */
    public Result cityReady(Land own, long now) {
        Result base = cityMayDeclare(own, now);
        if (!base.ok()) return base;
        if (own.chunks.size() < rules.minChunks) return Result.no(own.name + " needs at least " + rules.minChunks + " chunks to declare a war; it has " + own.chunks.size() + ".");
        if (own.balance < rules.minTreasury) return Result.no(own.name + " needs at least " + money(rules.minTreasury) + " in the treasury to declare a war.");
        Long wait = data.warCooldown.get("fail|" + own.name.toLowerCase(Locale.ROOT));
        if (wait != null && wait > now) return Result.no(own.name + " can't declare again for " + hours(wait - now) + " hours after its last failed or abandoned war.");
        return Result.ok("");
    }

    private void failed(War w, long now) {
        if (rules.failCooldownMillis > 0 && w.outcome != null && w.outcome.attackerShare < 0.5)
            data.warCooldown.put("fail|" + w.attacker.toLowerCase(Locale.ROOT), now + rules.failCooldownMillis);
    }

    /** Protection after a war: the settings value, longer for a capital. */
    private long immunity(Land l) {
        return isCapital(l) && rules.capitalImmunityMillis > 0 ? rules.capitalImmunityMillis : settings.immunityMillis;
    }

    public Result declare(UUID actor, String targetName, long now) { return declare(actor, targetName, now, WarMode.CAPTURE); }

    public Result declare(UUID actor, String targetName, long now, WarMode mode) {
        Land own = cityOf(actor).orElse(null);
        if (own == null) return Result.no("You need a city to declare war.");
        if (!book.has(own, actor, Perm.SETTINGS)) return Result.no("Only members with the SETTINGS permission can declare war for " + own.name + ".");
        Land target = book.land(targetName).orElse(null);
        if (target == null) return Result.no("No city called " + targetName + ".");
        if (target == own) return Result.no("A city can't declare war on itself.");
        if (target.ruinedAt > 0) return Result.no(target.name + " is in ruins.");
        if (own.ruinedAt > 0) return Result.no(own.name + " is in ruins.");
        if (own.neutral) return Result.no(own.name + " is neutral. Turn neutrality off first (/c neutral off).");
        if (target.neutral) return Result.no(target.name + " is neutral and can't be declared on.");
        if (ofCity(own.name).isPresent()) return Result.no(own.name + " is already in a war.");
        if (ofCity(target.name).isPresent()) return Result.no(target.name + " is already in a war.");
        Long immune = data.warImmunity.get(target.name.toLowerCase(Locale.ROOT));
        if (immune != null && immune > now) return Result.no(target.name + " is protected after its last war for " + hours(immune - now) + " more hours.");
        Result ready = cityReady(own, now);
        if (!ready.ok()) return ready;
        Result on = mayDeclareOn(own, target, now, false);
        if (!on.ok()) return on;
        String pair = own.name.toLowerCase(Locale.ROOT) + "|" + target.name.toLowerCase(Locale.ROOT);
        Long wait = data.warCooldown.get(pair);
        if (wait != null && wait > now) return Result.no(own.name + " can't declare on " + target.name + " again for " + hours(wait - now) + " hours.");
        Governments g = book.governments();
        double cost = cost(target) * (g == null ? 1 : g.warCostMult(own));
        if (own.balance < cost) return Result.no("Declaring war on " + target.name + " costs " + money(cost) + " from the city treasury; " + own.name + " has " + money(own.balance) + ".");
        Result gate = book.govGate(own, actor, "war on " + target.name, now);
        if (!gate.ok()) return gate;
        Bank.record(own, now, actor, -cost, "War declared on " + target.name);
        long cooldown = (long) (settings.cooldownMillis * (g == null ? 1 : g.warCooldownMult(own)));
        long notice = (long) (settings.noticeMillis * (g == null ? 1 : g.warNoticeMult(own)));
        if (cooldown > 0) data.warCooldown.put(pair, now + cooldown);
        War w = new War();
        w.id = data.nextWarId++;
        w.attacker = own.name; w.defender = target.name; w.mode = mode;
        w.declaredAt = now; w.startsAt = now + notice; w.endsAt = w.startsAt + lengthMillis();
        w.chest = cost;
        snapshotCores(w);
        data.wars.add(w);
        return Result.ok(own.name + " declared war on " + target.name + ". It starts in " + hours(w.startsAt - now) + " hours and lasts " + hours(settings.lengthMillis) + " hours.");
    }

    /** Which side a player fights for in a war, or null. */
    public String side(War w, UUID player) {
        for (String c : w.attackerSide()) if (book.land(c).map(l -> l.members.containsKey(player)).orElse(false)) return "attacker";
        for (String c : w.defenderSide()) if (book.land(c).map(l -> l.members.containsKey(player)).orElse(false)) return "defender";
        return null;
    }

    /** The city of this war that the player belongs to on the given side, or null. */
    private Land sideCity(War w, UUID player, String side) {
        for (String c : "attacker".equals(side) ? w.attackerSide() : w.defenderSide()) {
            Land l = book.land(c).orElse(null);
            if (l != null && l.members.containsKey(player)) return l;
        }
        return null;
    }

    private Optional<War> activeBetween(UUID a, UUID b) {
        return open().stream().filter(this::live).filter(w -> {
            String sa = side(w, a), sb = side(w, b);
            return sa != null && sb != null && !sa.equals(sb);
        }).findFirst();
    }

    private boolean inWarArea(War w, ChunkPos chunk) {
        return book.landAt(chunk).map(l -> w.involves(l.name)).orElse(false);
    }

    /** True when the two players are on opposite sides of an active war and both stand in either side's claims. */
    public boolean pvp(UUID a, UUID b, ChunkPos atA, ChunkPos atB) {
        return activeBetween(a, b).map(w -> inWarArea(w, atA) && inWarArea(w, atB)).orElse(false);
    }

    /** The active war in which this chunk is enemy ground for the player (the one warBuild is true for), or empty. */
    public Optional<War> warBuildWar(UUID player, ChunkPos chunk) {
        Land at = book.landAt(chunk).orElse(null);
        if (at == null) return Optional.empty();
        for (War w : open()) {
            if (!live(w)) continue;
            String s = side(w, player);
            if ("attacker".equals(s) && onSide(w.defenderSide(), at.name)) return Optional.of(w);
            if ("defender".equals(s) && onSide(w.attackerSide(), at.name)) return Optional.of(w);
        }
        return Optional.empty();
    }

    /** The active war that covers this chunk (it belongs to either side), or empty. */
    public Optional<War> activeWarAt(ChunkPos chunk) {
        return open().stream().filter(w -> live(w) && inWarArea(w, chunk)).findFirst();
    }

    /** True when this player may not arrive (spawn, respawn, teleport) at the chunk: a battle is live there and the player is no member of the city holding it. */
    public boolean spawnBlocked(UUID player, ChunkPos chunk) {
        if (activeWarAt(chunk).isEmpty()) return false;
        return book.landAt(chunk).map(l -> !l.members.containsKey(player)).orElse(true);
    }

    /** Remember a block that changed in a war so the restore puts back only that. */
    public static void log(War w, String world, int x, int y, int z) {
        if (w.changed.size() < 500_000) w.changed.add(world + ":" + x + ":" + y + ":" + z);
    }

    /** True when the player may build or break in this chunk because it belongs to the enemy in an active war. */
    public boolean warBuild(UUID player, ChunkPos chunk) {
        Land at = book.landAt(chunk).orElse(null);
        if (at == null) return false;
        for (War w : open()) {
            if (!live(w)) continue;
            String s = side(w, player);
            if ("attacker".equals(s) && onSide(w.defenderSide(), at.name)) return true;
            if ("defender".equals(s) && onSide(w.attackerSide(), at.name)) return true;
        }
        return false;
    }

    /** A PvP kill between enemies in an active war scores for the killer's side; returns the points or 0. */
    public int kill(UUID killer, UUID victim) { return kill(killer, victim, null); }

    /** As kill(UUID, UUID), but with where the victim died: only a death inside either side's land scores. */
    public int kill(UUID killer, UUID victim, ChunkPos where) {
        War w = activeBetween(killer, victim).orElse(null);
        if (w == null) return 0;
        if (where != null && !inWarArea(w, where)) return 0;
        if (jailed.test(victim)) return 0;
        long now = clock.getAsLong();
        String vk = victim.toString();
        if (rules.killRepeatMillis > 0 && now - w.lastKill.getOrDefault(vk, -rules.killRepeatMillis - 1L) < rules.killRepeatMillis) return 0;
        if (rules.killsPerVictim > 0 && w.kills.getOrDefault(vk, 0) >= rules.killsPerVictim) return 0;
        Land victimCity = sideCity(w, victim, side(w, victim));
        int points = settings.killScore;
        if (victimCity != null && victim.equals(victimCity.owner)) points = (int) Math.round(points * settings.leaderKillMultiplier);
        Land killerCity = sideCity(w, killer, side(w, killer));
        if (book.governments() != null) points *= book.governments().killScoreMult(killerCity);
        w.lastKill.put(vk, now); w.kills.merge(vk, 1, Integer::sum);
        if ("attacker".equals(side(w, killer))) w.attackerScore += points; else w.defenderScore += points;
        return points;
    }

    public Result surrender(UUID actor, long now) {
        Land own = cityOf(actor).orElse(null);
        if (own == null) return Result.no("You are not in a city.");
        War w = ofCity(own.name).orElse(null);
        if (w == null) return Result.no(own.name + " is not at war.");
        if (w.realm && !(w.border && own.name.equalsIgnoreCase(w.defender))) return Result.no(own.name + " is in a realm war: the realm leader surrenders it with /c realm war surrender.");
        if (w.realm) {
            if (!book.has(own, actor, Perm.SETTINGS)) return Result.no("Only members with the SETTINGS permission can surrender.");
            w.outcome = Outcome.SURRENDER_DEFENDER; boolean fought = w.state == State.ACTIVE;
            w.state = State.ENDED; w.endsAt = now;
            if (fought) noNeutralRealm(w, now);
            settleRealm(w, now, fought);
            return Result.ok(own.name + " surrendered. " + w.outcome.label + ".");
        }
        if (!book.has(own, actor, Perm.SETTINGS)) return Result.no("Only members with the SETTINGS permission can surrender.");
        if (w.state == State.DECLARED) { // before the fighting starts, surrender is only a cancel: no land changes hands
            w.state = State.ENDED; w.endsAt = now;
            boolean attacker = own.name.equalsIgnoreCase(w.attacker);
            w.outcome = attacker ? Outcome.SURRENDER_ATTACKER : Outcome.SURRENDER_DEFENDER;
            settle(w, now, false);
            return Result.ok(own.name + " ended the war before it began. The declaration cost goes to " + (attacker ? w.defender : w.attacker) + ".");
        }
        w.outcome = own.name.equalsIgnoreCase(w.attacker) ? Outcome.SURRENDER_ATTACKER : Outcome.SURRENDER_DEFENDER;
        w.state = State.ENDED; w.endsAt = now;
        noNeutral(w, now);
        settle(w, now);
        return Result.ok(own.name + " surrendered. " + w.outcome.label + ".");
    }

    /** From UnitedWar's result rule: the score share decides the outcome band. */
    public static Outcome outcome(int attacker, int defender) {
        int total = attacker + defender;
        if (total == 0) return Outcome.DRAW;
        double r = (attacker - defender) / (double) total;
        if (r >= 0.6) return Outcome.STRONG_ATTACKER_WIN;
        if (r >= 0.3) return Outcome.NORMAL_ATTACKER_WIN;
        if (r > 0.1) return Outcome.NARROW_ATTACKER_WIN;
        if (r <= -0.6) return Outcome.STRONG_DEFENDER_WIN;
        if (r <= -0.3) return Outcome.NORMAL_DEFENDER_WIN;
        if (r < -0.1) return Outcome.NARROW_DEFENDER_WIN;
        return Outcome.DRAW;
    }

    /** Moves wars along: DECLARED -> ACTIVE at startsAt (both sides pay chest-share of their treasury), ACTIVE -> ENDED. */
    public List<Change> tick(long now) {
        List<Change> out = new ArrayList<>();
        for (War w : open()) {
            if (w.realm) { tickRealm(w, now, out); continue; }
            boolean aGone = book.land(w.attacker).map(l -> l.ruinedAt > 0).orElse(true), dGone = book.land(w.defender).map(l -> l.ruinedAt > 0).orElse(true);
            if (aGone || dGone) {
                w.state = State.ENDED; w.outcome = aGone ? Outcome.SURRENDER_ATTACKER : Outcome.SURRENDER_DEFENDER;
                noNeutral(w, now);
                settle(w, now); out.add(new Change(w, State.ENDED)); continue;
            }
            advanceSession(w, now);
            if (w.state == State.DECLARED && now >= w.startsAt) {
                w.state = State.ACTIVE; w.lastCore = now;
                for (String c : List.of(w.attacker, w.defender)) book.land(c).ifPresent(l -> {
                    double pay = Math.floor(Math.max(0, l.balance) * settings.chestShare * 100) / 100;
                    if (pay > 0) { Bank.record(l, now, null, -pay, "War chest"); w.chest += pay; }
                });
                out.add(new Change(w, State.ACTIVE));
            }
            if (w.state == State.ACTIVE && timeUp(w, now)) {
                w.state = State.ENDED; w.outcome = windows() ? scoreOutcome(w) : outcome(w.attackerScore, w.defenderScore);
                noNeutral(w, now);
                settle(w, now); out.add(new Change(w, State.ENDED));
            }
        }
        return out;
    }

    private void settle(War w, long now) { settle(w, now, true); }

    /** fought = false when the war never became active: no land is lost and no immunity is earned. */
    private void settle(War w, long now, boolean fought) {
        double chest = w.chest;
        Land a = book.land(w.attacker).orElse(null), d = book.land(w.defender).orElse(null);
        double toA = Math.floor(chest * w.outcome.attackerShare * 100) / 100, toD = Math.floor((chest - toA) * 100) / 100;
        if (w.outcome.defenderShare == 0) { toA = chest; toD = 0; }
        if (!fought) { boolean aQuit = w.outcome == Outcome.SURRENDER_ATTACKER; toA = aQuit ? 0 : chest; toD = aQuit ? chest : 0; }
        if (a != null && toA > 0) Bank.record(a, now, null, toA, "War chest: " + w.outcome.label);
        else if (a == null && d != null) toD = chest;
        if (d != null && toD > 0) Bank.record(d, now, null, toD, "War chest: " + w.outcome.label);
        w.chest = 0;
        Land loser = "attacker".equals(w.outcome.losesClaims) ? a : "defender".equals(w.outcome.losesClaims) ? d : null;
        if (loser != null && fought) plunder(w, loser, loser == a ? d : a, now);
        Realm occupier = a == null || book.realms() == null ? null : book.realms().ofCity(a.name).orElse(null);
        if (w.revolt && fought && "defender".equals(w.outcome.losesClaims) && a != null) free(a, now);
        else if (loser != null && fought && !isCapital(loser) && rules.occupation && loser == d && occupier != null) occupy(loser, occupier.name, now);
        else if (loser != null && fought && !isCapital(loser)) {
            int n = (int) Math.floor(chunksFor(w, loser) * settings.claimsLostShare);
            for (int i = 0; i < n; i++) book.unclaimNewest(loser).ifPresent(c -> w.lostChunks.add(c.key()));
        }
        if (loser != null && fought && book.settlements() != null) book.settlements().warLoss(loser, loser == a ? d : a, now);
        if (d != null && fought) data.warImmunity.put(d.name.toLowerCase(Locale.ROOT), now + immunity(d));
        failed(w, now);
    }

    /** The winner takes plunderPerChunk per chunk of the loser from its treasury (what is there, if short). */
    private void plunder(War w, Land loser, Land winner, long now) {
        if (loser == null || winner == null || rules.plunderPerChunk <= 0) return;
        double loot = Math.floor(Math.min(Math.max(0, loser.balance), rules.plunderPerChunk * chunksFor(w, loser)) * 100) / 100;
        if (loot <= 0) return;
        Bank.record(loser, now, null, -loot, "Plundered by " + winner.name);
        Bank.record(winner, now, null, loot, "Plunder from " + loser.name);
    }

    /** Whether this city may declare a war now: enough members and old enough. */
    public Result cityMayDeclare(Land own, long now) {
        if (own.occupiedBy != null) return Result.no(own.name + " is occupied by " + own.occupiedBy + " and can't declare war. It can revolt with /c war revolt " + hours(rules.revoltDelayMillis) + " hours after the occupation began.");
        Long wait = data.warCooldown.get("fail|" + own.name.toLowerCase(Locale.ROOT));
        if (wait != null && wait > now) return Result.no(own.name + " can't declare again for " + hours(wait - now) + " hours after its last failed or abandoned war.");
        if (own.chunks.size() < rules.minChunks) return Result.no(own.name + " needs at least " + rules.minChunks + " chunks to declare a war; it has " + own.chunks.size() + ".");
        if (own.members.size() < settings.minMembers) return Result.no("A city needs at least " + settings.minMembers + " members to declare war; " + own.name + " has " + own.members.size() + ".");
        return cityAge(own, now);
    }

    /** A city must be old enough (war.min-city-age-days) to declare a war; no throwaway proxies. */
    public Result cityAge(Land city, long now) {
        if (rules.minCityAgeMillis > 0 && now - city.created < rules.minCityAgeMillis)
            return Result.no(city.name + " must be " + (rules.minCityAgeMillis / 86_400_000L) + " days old to declare a war; it is " + ((now - city.created) / 86_400_000L) + ".");
        return Result.ok("");
    }

    /** Everything the declaring realm must satisfy: its capital is old enough and big enough, and no city joined it recently. */
    public Result realmMayDeclare(Realm own, long now) {
        Land cap = book.land(own.capital).orElse(null);
        if (cap == null) return Result.no(own.shown() + " has no capital.");
        if (cap.members.size() < settings.minMembers) return Result.no("The capital " + cap.name + " needs at least " + settings.minMembers + " members to declare a realm war; it has " + cap.members.size() + ".");
        Result age = cityAge(cap, now);
        if (!age.ok()) return age;
        for (var e : own.cities.entrySet())
            if (rules.joinLockMillis > 0 && now - e.getValue() < rules.joinLockMillis)
                return Result.no(own.shown() + " can't declare a war for " + hours(rules.joinLockMillis - (now - e.getValue())) + " more hours: " + e.getKey() + " joined it recently.");
        return Result.ok("");
    }

    /** The core of one side: the realm capital's home chunk (a city's own home chunk in a border war), or null. */
    public ChunkPos core(War w, boolean defender) {
        RealmService rs = book.realms();
        Land l;
        if (!w.realm) l = book.land(defender ? w.defender : w.attacker).orElse(null);
        else if (defender && w.border) l = book.land(w.defender).orElse(null);
        else {
            Realm r = rs == null ? null : rs.realm(defender ? w.defender : w.attacker).orElse(null);
            l = r == null ? null : book.land(r.capital).orElse(null);
        }
        if (l == null || l.ruinedAt > 0) return null;
        String snap = defender ? w.coreD : w.coreA; // fixed at declaration: moving a capital or home mid-war changes nothing
        if (snap != null) return ChunkPos.fromKey(snap);
        if (l.spawn != null) return l.spawn.chunk();
        return l.chunks.isEmpty() ? null : ChunkPos.fromKey(l.chunks.iterator().next());
    }

    private void addScore(War w, boolean attacker, double pts) {
        if (attacker) { w.carryA += pts; int whole = (int) w.carryA; w.attackerScore += whole; w.carryA -= whole; }
        else { w.carryD += pts; int whole = (int) w.carryD; w.defenderScore += whole; w.carryD -= whole; }
    }

    private void endCapture(War w, long now, Outcome o, List<Change> out) {
        w.state = State.ENDED; w.outcome = o; w.endsAt = now;
        if (w.realm) { noNeutralRealm(w, now); settleRealm(w, now, true); } else { noNeutral(w, now); settle(w, now); }
        out.add(new Change(w, State.ENDED));
    }

    /**
     * Capture mode, a tug-of-war at the defender's core (its home chunk): while a session is on, the side with MORE players there
     * pulls the rope (progress) and scores control points; the side that retakes control pulls and scores at the reversal multiple until
     * the rope is back past the middle. The rope reaching the hold time ends the war at once. Kills mode ignores the core.
     */
    public List<Change> coreTick(long now, CorePresence presence) {
        List<Change> out = new ArrayList<>();
        for (War w : open()) {
            if (w.state != State.ACTIVE) continue;
            long dt = w.lastCore == 0 ? 0 : Math.min(now - w.lastCore, 60_000L);
            w.lastCore = now;
            if (w.mode != WarMode.CAPTURE || !live(w)) continue;
            ChunkPos core = core(w, true);
            if (core == null) continue;
            int[] c = presence.count(w, core);
            int control = Integer.compare(c[0], c[1]);
            if (control != 0 && dt > 0) {
                boolean reversal = (control > 0 && w.progress < 0) || (control < 0 && w.progress > 0);
                double mult = reversal ? rules.reversalBonus : 1;
                w.progress += control * Math.round(dt * mult);
                addScore(w, control > 0, rules.controlPointsPerMinute * dt / 60_000.0 * mult);
            }
            w.attackerHold = Math.max(0, w.progress); w.defenderHold = Math.max(0, -w.progress);
            w.attackerBest = Math.max(w.attackerBest, w.attackerHold); w.defenderBest = Math.max(w.defenderBest, w.defenderHold);
            if (w.progress >= rules.coreHoldMillis) endCapture(w, now, Outcome.CORE_ATTACKER_WIN, out);
            else if (w.progress <= -rules.coreHoldMillis) endCapture(w, now, Outcome.CORE_DEFENDER_WIN, out);
        }
        return out;
    }

    // ----- realm wars: every city of both realms, locked in at the declaration, is at war -----

    /** Cities of a realm that would fight: not in ruins, not neutral, not already in a war. */
    public List<Land> warCities(Realm r) {
        List<Land> out = new ArrayList<>();
        for (String c : r.cities.keySet()) {
            Land l = book.land(c).orElse(null);
            if (l == null || l.ruinedAt > 0 || l.neutral || ofCity(l.name).isPresent()) continue;
            out.add(l);
        }
        return out;
    }

    /** What a realm war on this realm costs: the city war cost for every city that would fight on its side. */
    public double realmCost(Realm target) { return warCities(target).stream().mapToDouble(this::cost).sum(); }

    public Optional<War> realmWarOf(String realm) {
        return open().stream().filter(w -> w.realm && (w.attacker.equalsIgnoreCase(realm) || (!w.border && w.defender.equalsIgnoreCase(realm)))).findFirst();
    }

    /** The realm this player leads (owns the capital of), if any. */
    public Optional<Realm> ledBy(UUID actor) {
        RealmService rs = book.realms();
        if (rs == null) return Optional.empty();
        return rs.list().stream().filter(r -> actor.equals(rs.ruler(r))).findFirst();
    }

    public Result declareRealm(UUID actor, String targetName, long now) { return declareRealm(actor, targetName, now, WarMode.CAPTURE); }

    public Result declareRealm(UUID actor, String targetName, long now, WarMode mode) {
        RealmService rs = book.realms();
        if (rs == null) return Result.no("Realms are off.");
        Realm own = ledBy(actor).orElse(null);
        if (own == null) return Result.no("Only a realm leader (the owner of the capital) can declare a realm war.");
        Realm target = rs.realm(targetName).orElse(null);
        if (target == null) return declareBorder(own, actor, targetName, now, mode);
        if (target == own) return Result.no("A realm can't declare war on itself.");
        if (realmWarOf(own.name).isPresent()) return Result.no(own.shown() + " is already in a realm war.");
        if (realmWarOf(target.name).isPresent()) return Result.no(target.shown() + " is already in a realm war.");
        if (rs.relation(own, target, now).equals("ally")) return Result.no(target.shown() + " is allied with " + own.shown() + ". End the alliance first.");
        Result may = realmMayDeclare(own, now);
        if (!may.ok()) return may;
        Land ac = book.land(own.capital).orElse(null), tc = book.land(target.capital).orElse(null);
        if (ac != null && tc != null) { Result on = mayDeclareOn(ac, tc, now, false); if (!on.ok()) return on; }
        List<Land> attackers = warCities(own), defenders = warCities(target);
        if (attackers.isEmpty()) return Result.no(own.shown() + " has no city that can fight (ruined, neutral or already at war).");
        if (defenders.isEmpty()) return Result.no(target.shown() + " has no city that can be attacked (ruined, neutral or already at war).");
        defenders = defenders.stream().filter(d -> { Long im = data.warImmunity.get(d.name.toLowerCase(Locale.ROOT)); return im == null || im <= now; }).toList();
        if (defenders.isEmpty()) return Result.no("Every fighting city of " + target.shown() + " is protected after its last war.");
        String pair = "realm:" + own.name.toLowerCase(Locale.ROOT) + "|" + target.name.toLowerCase(Locale.ROOT);
        Long wait = data.warCooldown.get(pair);
        if (wait != null && wait > now) return Result.no(own.shown() + " can't declare on " + target.shown() + " again for " + hours(wait - now) + " hours.");
        double cost = defenders.stream().mapToDouble(this::cost).sum();
        if (own.balance < cost) return Result.no("A realm war on " + target.shown() + " costs " + money(cost) + " (" + defenders.size() + " cities) from the realm treasury; " + own.shown() + " has " + money(own.balance) + ".");
        Bank.record(own, now, actor, -cost, "Realm war declared on " + target.shown());
        if (settings.cooldownMillis > 0) data.warCooldown.put(pair, now + settings.cooldownMillis);
        War w = new War();
        w.id = data.nextWarId++; w.realm = true; w.mode = mode;
        w.attacker = own.name; w.defender = target.name;
        w.attackerCities = attackers.stream().map(l -> l.name).toList();
        w.defenderCities = defenders.stream().map(l -> l.name).toList();
        w.declaredAt = now; w.startsAt = now + settings.noticeMillis; w.endsAt = w.startsAt + lengthMillis();
        w.chest = cost;
        snapshotCores(w);
        data.wars.add(w);
        return Result.ok(own.shown() + " declared war on " + target.shown() + ": " + attackers.size() + " cities against " + defenders.size() + ". It starts in " + hours(w.startsAt - now) + " hours and lasts " + hours(settings.lengthMillis) + " hours.");
    }

    /** A realm declares on one city it holds a border-claim right against: no target limits, base cost only. */
    /** Fix both cores at declaration so moving a capital or home mid-war can't reset the hold. */
    private void snapshotCores(War w) {
        ChunkPos a = core(w, false), d = core(w, true);
        w.coreA = a == null ? null : a.key(); w.coreD = d == null ? null : d.key();
        for (List<String> side : List.of(w.attackerSide(), w.defenderSide()))
            for (String c : side) book.land(c).ifPresent(l -> w.chunkSnap.put(c.toLowerCase(Locale.ROOT), l.chunks.size()));
    }

    private void occupy(Land l, String realmName, long now) {
        l.occupiedBy = realmName; l.occupiedAt = now;
    }

    /** An occupied city is free again (revolt won, treaty, or the occupier is gone) and is protected for the revolt delay. */
    private void free(Land l, long now) {
        l.occupiedBy = null; l.occupiedAt = 0;
        data.warImmunity.put(l.name.toLowerCase(Locale.ROOT), now + rules.revoltDelayMillis);
    }

    /** Once a day: every occupied city pays the occupier realm its occupation tax per chunk, as far as its treasury goes; the rest is added to its debt. A city whose occupier is gone is freed. */
    public boolean occupationTick(long now) {
        long day = Math.floorDiv(now, 86_400_000L);
        if (day == data.occupationDay) return false;
        data.occupationDay = day;
        RealmService rs = book.realms();
        double rate = Math.max(0, rules.occupationTax);
        for (Land l : book.list()) {
            if (l.occupiedBy == null) continue;
            Realm r = rs == null ? null : rs.realm(l.occupiedBy).orElse(null);
            if (r == null || l.ruinedAt > 0) { l.occupiedBy = null; l.occupiedAt = 0; continue; }
            double due = Math.floor(rate * l.chunks.size() * 100) / 100;
            double amt = Math.floor(Math.min(Math.max(0, l.balance), due) * 100) / 100;
            if (amt > 0) { Bank.record(l, now, null, -amt, "Occupation tax to " + r.shown()); Bank.record(r, now, null, amt, "Occupation tax from " + l.name); }
            // what the treasury could not pay becomes debt, on top of any upkeep debt: the usual ruin rule applies
            double unpaid = Math.floor((due - amt) * 100) / 100;
            if (unpaid > 0) Bank.record(l, now, null, -unpaid, "Occupation tax unpaid (debt)");
        }
        return true;
    }

    /** The menu's view of a revolt: the first reason it is not possible right now, or ok. */
    public Result canRevolt(Land own, long now) {
        if (own.occupiedBy == null) return Result.no(own.name + " is not occupied.");
        if (now - own.occupiedAt < rules.revoltDelayMillis) return Result.no("A revolt is possible " + hours(rules.revoltDelayMillis) + " hours after the occupation began; " + hours(own.occupiedAt + rules.revoltDelayMillis - now) + " hours to go.");
        Long wait = data.warCooldown.get("revolt|" + own.name.toLowerCase(Locale.ROOT));
        if (wait != null && wait > now) return Result.no(own.name + " can't revolt again for " + hours(wait - now) + " hours.");
        if (ofCity(own.name).isPresent()) return Result.no(own.name + " is already in a war.");
        return Result.ok("");
    }

    /** An occupied city declares a revolt war on the capital of its occupier realm: after the revolt delay, once per cooldown, no other gate. Winning frees the city. */
    public Result declareRevolt(UUID actor, long now, WarMode mode) {
        Land own = cityOf(actor).orElse(null);
        if (own == null) return Result.no("You are not in a city.");
        if (own.occupiedBy == null) return Result.no(own.name + " is not occupied.");
        if (!book.has(own, actor, Perm.SETTINGS)) return Result.no("Only members with the SETTINGS permission can declare a revolt for " + own.name + ".");
        if (now - own.occupiedAt < rules.revoltDelayMillis)
            return Result.no("A revolt is possible " + hours(rules.revoltDelayMillis) + " hours after the occupation began; " + hours(own.occupiedAt + rules.revoltDelayMillis - now) + " hours to go.");
        String key = "revolt|" + own.name.toLowerCase(Locale.ROOT);
        Long wait = data.warCooldown.get(key);
        if (wait != null && wait > now) return Result.no(own.name + " can't revolt again for " + hours(wait - now) + " hours (one revolt per " + (rules.revoltCooldownMillis / 86_400_000L) + " days).");
        if (ofCity(own.name).isPresent()) return Result.no(own.name + " is already in a war.");
        RealmService rs = book.realms();
        Realm occ = rs == null ? null : rs.realm(own.occupiedBy).orElse(null);
        Land cap = occ == null ? null : book.land(occ.capital).orElse(null);
        if (cap == null) return Result.no("The occupier has no capital to revolt against.");
        if (ofCity(cap.name).isPresent()) return Result.no(cap.name + " is already in a war.");
        double cost = settings.declareCost();
        if (own.balance < cost) return Result.no("A revolt costs " + money(cost) + " from the city treasury; " + own.name + " has " + money(own.balance) + ".");
        Bank.record(own, now, actor, -cost, "Revolt declared on " + cap.name);
        data.warCooldown.put(key, now + rules.revoltCooldownMillis);
        War w = new War();
        w.id = data.nextWarId++; w.revolt = true; w.mode = mode;
        w.attacker = own.name; w.defender = cap.name;
        w.declaredAt = now; w.startsAt = now + settings.noticeMillis; w.endsAt = w.startsAt + lengthMillis();
        w.chest = cost;
        snapshotCores(w);
        data.wars.add(w);
        return Result.ok(own.name + " declared a revolt against " + cap.name + ". It starts in " + hours(w.startsAt - now) + " hours; winning frees " + own.name + ".");
    }

    // ----- peace treaties -----

    private record Party(War w, String side) {}

    private Party party(UUID actor) {
        Land own = cityOf(actor).orElse(null);
        if (own != null) {
            War w = ofCity(own.name).orElse(null);
            if (w != null && (!w.realm || (w.border && own.name.equalsIgnoreCase(w.defender))) && book.has(own, actor, Perm.SETTINGS))
                return new Party(w, own.name.equalsIgnoreCase(w.attacker) ? "attacker" : "defender");
        }
        Realm r = ledBy(actor).orElse(null);
        if (r != null) {
            War w = realmWarOf(r.name).orElse(null);
            if (w != null) return new Party(w, r.name.equalsIgnoreCase(w.attacker) ? "attacker" : "defender");
        }
        return null;
    }

    private static String other(String side) { return "attacker".equals(side) ? "defender" : "attacker"; }

    /** The Land or Realm that stands for a side of the war when money moves. */
    private Object entity(War w, String side) {
        String name = "attacker".equals(side) ? w.attacker : w.defender;
        if (w.realm && !(w.border && "defender".equals(side))) return book.realms() == null ? null : book.realms().realm(name).orElse(null);
        return book.land(name).orElse(null);
    }

    private double balanceOf(Object e) { return e instanceof Land l ? l.balance : e instanceof Realm r ? r.balance : 0; }

    private void move(Object from, Object to, double amt, long now, String why) {
        if (from instanceof Land l) Bank.record(l, now, null, -amt, why); else if (from instanceof Realm r) Bank.record(r, now, null, -amt, why);
        if (to instanceof Land l) Bank.record(l, now, null, amt, why); else if (to instanceof Realm r) Bank.record(r, now, null, amt, why);
    }

    /** The occupied city of a war: the defender in a conquest, the attacker in a revolt. */
    private Land occupiedCity(War w) {
        if (w.realm && !w.border) return null;
        Land l = book.land(w.revolt ? w.attacker : w.defender).orElse(null);
        return l != null && l.occupiedBy != null ? l : null;
    }

    private double scoreOf(War w, String side) { return "attacker".equals(side) ? w.attackerScore : w.defenderScore; }

    /** Offer terms to end an active war: white (nothing), pay <amount>, chunks <n>, free (the occupation ends). Demands are capped by the points the proposer earned. */
    public Result proposePeace(UUID actor, String kind, double amount, long now) {
        Party p = party(actor);
        if (p == null) return Result.no("Your city is not in a war you can negotiate (a realm's leader negotiates a realm war).");
        War w = p.w();
        if (w.state != State.ACTIVE) return Result.no("Peace can only be offered while the war is on.");
        if (w.peaceKind != null && !p.side().equals(w.peaceBy)) return Result.no("The other side made an offer: accept or decline it first.");
        double score = scoreOf(w, p.side());
        String k = kind == null ? "" : kind.toLowerCase(Locale.ROOT);
        switch (k) {
            case "white" -> amount = 0;
            case "pay" -> {
                double max = Math.floor(score * rules.peacePayPerPoint * 100) / 100;
                if (amount <= 0) return Result.no("Name an amount: /c war peace pay <amount>. Your " + (long) score + " points allow demanding at most " + money(max) + ".");
                if (amount > max) return Result.no("Your " + (long) score + " war points allow demanding at most " + money(max) + ".");
            }
            case "chunks" -> {
                if (w.realm && !w.border) return Result.no("A realm war can't end with chunks; ask for money or white peace.");
                int n = (int) amount, max = rules.peacePointsPerChunk <= 0 ? 0 : (int) Math.floor(score / rules.peacePointsPerChunk);
                if (n < 1) return Result.no("Name how many chunks: /c war peace chunks <n>.");
                if (n > max) return Result.no("Your " + (long) score + " war points buy at most " + max + " chunks (" + (long) rules.peacePointsPerChunk + " points each).");
                amount = n;
            }
            case "free" -> {
                Land occ = occupiedCity(w);
                if (occ == null) return Result.no("Nobody is occupied in this war.");
                boolean occupiedSide = (w.revolt ? "attacker" : "defender").equals(p.side());
                if (occupiedSide && score < rules.peaceFreePoints) return Result.no("To demand freedom you need " + (long) rules.peaceFreePoints + " war points; you have " + (long) score + ".");
                amount = 0;
            }
            default -> { return Result.no("Terms: white, pay <amount>, chunks <n> or free."); }
        }
        w.peaceBy = p.side(); w.peaceKind = k; w.peaceAmount = amount;
        return Result.ok("Offer made: " + peaceText(w) + " The other side can accept with /c war peace accept.");
    }

    public String peaceText(War w) {
        if (w.peaceKind == null) return "no offer";
        String from = "attacker".equals(w.peaceBy) ? w.attacker : w.defender;
        return switch (w.peaceKind) {
            case "white" -> from + " offers white peace: the war ends, nothing changes hands.";
            case "pay" -> from + " asks " + money(w.peaceAmount) + " to end the war.";
            case "chunks" -> from + " asks " + (int) w.peaceAmount + " border chunks to end the war.";
            default -> from + " proposes that the occupation ends.";
        };
    }

    /** Take back (own offer) or turn down (the other side's offer) the pending proposal. */
    public Result declinePeace(UUID actor, long now) {
        Party p = party(actor);
        if (p == null || p.w().peaceKind == null) return Result.no("There is no peace offer.");
        War w = p.w(); w.peaceBy = null; w.peaceKind = null; w.peaceAmount = 0;
        return Result.ok("The offer is off the table.");
    }

    /** The side that did not make the offer accepts: the terms are applied and the war ends as a peace treaty. */
    public Result acceptPeace(UUID actor, long now) {
        Party p = party(actor);
        if (p == null || p.w().peaceKind == null) return Result.no("There is no peace offer.");
        War w = p.w();
        if (p.side().equals(w.peaceBy)) return Result.no("You can't accept your own offer; the other side has to.");
        Object payer = entity(w, p.side()), payee = entity(w, w.peaceBy);
        switch (w.peaceKind) {
            case "pay" -> {
                if (payer == null || payee == null || balanceOf(payer) < w.peaceAmount) return Result.no("The treasury can't pay " + money(w.peaceAmount) + ".");
                move(payer, payee, w.peaceAmount, now, "Peace terms");
            }
            case "chunks" -> {
                if (!(payer instanceof Land l)) return Result.no("Nothing to give up.");
                for (int i = 0; i < (int) w.peaceAmount; i++) book.unclaimNewest(l).ifPresent(c -> w.lostChunks.add(c.key()));
            }
            case "free" -> { Land occ = occupiedCity(w); if (occ != null) free(occ, now); }
            default -> { }
        }
        w.outcome = Outcome.PEACE; w.state = State.ENDED; w.endsAt = now;
        if (w.realm) settleRealm(w, now, true); else settle(w, now, true);
        return Result.ok("Peace: " + describe(w, now));
    }

    /** Cities whose members read the war chat: both sides and every city of their realms. */
    public Set<String> chatAudience(War w) {
        Set<String> out = new LinkedHashSet<>();
        RealmService rs = book.realms();
        for (List<String> side : List.of(w.attackerSide(), w.defenderSide()))
            for (String c : side) {
                book.land(c).ifPresent(l -> out.add(l.name));
                if (rs != null) rs.ofCity(c).ifPresent(r -> { for (String k : r.cities.keySet()) book.land(k).ifPresent(l -> out.add(l.name)); });
            }
        return out;
    }

    /** The chunk count a loss or plunder is priced from: the one at declaration (the live one for a war from before this existed). */
    private int chunksFor(War w, Land l) { return w.chunkSnap.getOrDefault(l.name.toLowerCase(Locale.ROOT), l.chunks.size()); }

    private Result declareBorder(Realm own, UUID actor, String cityName, long now, WarMode mode) {
        Land city = book.land(cityName).orElse(null);
        if (city == null) return Result.no("No realm or city called " + cityName + ".");
        if (!book.hasBorderRight(own.name, city.name, now)) return Result.no(own.shown() + " has no border-claim right against " + city.name + " and there is no realm of that name.");
        if (realmWarOf(own.name).isPresent()) return Result.no(own.shown() + " is already in a realm war.");
        if (ofCity(city.name).isPresent()) return Result.no(city.name + " is already in a war.");
        Long im = data.warImmunity.get(city.name.toLowerCase(Locale.ROOT));
        if (im != null && im > now) return Result.no(city.name + " is protected after its last war for " + hours(im - now) + " more hours.");
        Long wait = data.warCooldown.get("realm:" + own.name.toLowerCase(Locale.ROOT) + "|" + city.name.toLowerCase(Locale.ROOT));
        if (wait != null && wait > now) return Result.no(own.shown() + " can't declare on " + city.name + " again for " + hours(wait - now) + " hours.");
        Result may = realmMayDeclare(own, now);
        if (!may.ok()) return may;
        List<Land> attackers = warCities(own);
        if (attackers.isEmpty()) return Result.no(own.shown() + " has no city that can fight (ruined, neutral or already at war).");
        double cost = settings.declareCost();
        if (own.balance < cost) return Result.no("A border war on " + city.name + " costs " + money(cost) + " from the realm treasury; " + own.shown() + " has " + money(own.balance) + ".");
        Bank.record(own, now, actor, -cost, "Border war declared on " + city.name);
        War w = new War();
        w.id = data.nextWarId++; w.realm = true; w.border = true; w.mode = mode;
        w.attacker = own.name; w.defender = city.name;
        w.attackerCities = attackers.stream().map(l -> l.name).toList();
        w.defenderCities = List.of(city.name);
        w.declaredAt = now; w.startsAt = now + settings.noticeMillis; w.endsAt = w.startsAt + lengthMillis();
        w.chest = cost;
        snapshotCores(w);
        data.wars.add(w);
        data.borderRights.removeIf(b -> b.realm.equals(own.name.toLowerCase(Locale.ROOT)) && b.city.equals(city.name.toLowerCase(Locale.ROOT)));
        if (settings.cooldownMillis > 0) data.warCooldown.put("realm:" + own.name.toLowerCase(Locale.ROOT) + "|" + city.name.toLowerCase(Locale.ROOT), now + settings.cooldownMillis);
        return Result.ok(own.shown() + " declared a border war on " + city.name + " (it claimed land near " + own.shown() + "). It starts in " + hours(w.startsAt - now) + " hours and lasts " + hours(settings.lengthMillis) + " hours.");
    }

    public Result surrenderRealm(UUID actor, long now) {
        Realm own = ledBy(actor).orElse(null);
        if (own == null) return Result.no("Only a realm leader can surrender a realm war.");
        War w = realmWarOf(own.name).orElse(null);
        if (w == null) return Result.no(own.shown() + " is not in a realm war.");
        w.outcome = own.name.equalsIgnoreCase(w.attacker) ? Outcome.SURRENDER_ATTACKER : Outcome.SURRENDER_DEFENDER;
        boolean fought = w.state == State.ACTIVE;
        w.state = State.ENDED; w.endsAt = now;
        if (fought) noNeutralRealm(w, now);
        settleRealm(w, now, fought);
        return Result.ok(own.shown() + " surrendered. " + w.outcome.label + ".");
    }

    private void noNeutralRealm(War w, long now) { for (String c : w.attackerSide()) book.land(c).ifPresent(l -> l.noNeutralUntil = now + 7 * 86_400_000L); }

    private int held(List<String> side) {
        int n = 0;
        for (String c : side) n += book.land(c).filter(l -> l.ruinedAt == 0).map(l -> l.chunks.size()).orElse(0);
        return n;
    }

    /** Time ran out without a core taken: the longest core hold decides narrowly; equal holds are broken by held chunks (the only use of chunk counts), else a draw. */
    public static Outcome realmOutcome(long bestA, long bestD, int heldA, int heldD) {
        if (bestA != bestD) return bestA > bestD ? Outcome.NARROW_ATTACKER_WIN : Outcome.NARROW_DEFENDER_WIN;
        if (heldA != heldD) return heldA > heldD ? Outcome.NARROW_ATTACKER_WIN : Outcome.NARROW_DEFENDER_WIN;
        return Outcome.DRAW;
    }

    private void tickRealm(War w, long now, List<Change> out) {
        boolean aGone = w.attackerSide().stream().allMatch(c -> book.land(c).map(l -> l.ruinedAt > 0).orElse(true));
        boolean dGone = w.defenderSide().stream().allMatch(c -> book.land(c).map(l -> l.ruinedAt > 0).orElse(true));
        if (aGone || dGone) {
            w.state = State.ENDED; w.outcome = aGone ? Outcome.SURRENDER_ATTACKER : Outcome.SURRENDER_DEFENDER;
            noNeutralRealm(w, now); settleRealm(w, now, true); out.add(new Change(w, State.ENDED)); return;
        }
        RealmService rs = book.realms();
        advanceSession(w, now);
        if (w.state == State.DECLARED && now >= w.startsAt) {
            w.state = State.ACTIVE; w.lastCore = now;
            for (String rn : List.of(w.attacker, w.defender)) {
                if (w.border && rn.equals(w.defender)) {
                    Land dc = book.land(rn).orElse(null);
                    double pay = dc == null ? 0 : Math.floor(Math.max(0, dc.balance) * settings.chestShare * 100) / 100;
                    if (pay > 0) { Bank.record(dc, now, null, -pay, "War chest"); w.chest += pay; }
                    continue;
                }
                Realm r = rs == null ? null : rs.realm(rn).orElse(null);
                if (r == null) continue;
                double pay = Math.floor(Math.max(0, r.balance) * settings.chestShare * 100) / 100;
                if (pay > 0) { Bank.record(r, now, null, -pay, "War chest"); w.chest += pay; }
            }
            out.add(new Change(w, State.ACTIVE));
        }
        if (w.state == State.ACTIVE && timeUp(w, now)) {
            w.state = State.ENDED; w.outcome = windows() ? scoreOutcome(w) : realmOutcome(w.attackerBest, w.defenderBest, held(w.attackerSide()), held(w.defenderSide()));
            noNeutralRealm(w, now); settleRealm(w, now, true); out.add(new Change(w, State.ENDED));
        }
    }

    /** Chest to the winning realm's treasury (shares as in a city war); each city of the losing side loses its newest chunks. */
    private void settleRealm(War w, long now, boolean fought) {
        RealmService rs = book.realms();
        Realm a = rs == null ? null : rs.realm(w.attacker).orElse(null), d = rs == null || w.border ? null : rs.realm(w.defender).orElse(null);
        Land dCity = w.border ? book.land(w.defender).orElse(null) : null;
        double chest = w.chest, toA = Math.floor(chest * w.outcome.attackerShare * 100) / 100, toD = Math.floor((chest - toA) * 100) / 100;
        if (w.outcome.defenderShare == 0) { toA = chest; toD = 0; }
        if (!fought) { boolean aQuit = w.outcome == Outcome.SURRENDER_ATTACKER; toA = aQuit ? 0 : chest; toD = aQuit ? chest : 0; }
        if (a != null && toA > 0) Bank.record(a, now, null, toA, "War chest: " + w.outcome.label);
        else if (a == null && d != null) toD = chest;
        if (d != null && toD > 0) Bank.record(d, now, null, toD, "War chest: " + w.outcome.label);
        else if (dCity != null && toD > 0) Bank.record(dCity, now, null, toD, "War chest: " + w.outcome.label);
        w.chest = 0;
        if (!fought) return;
        List<String> losers = "attacker".equals(w.outcome.losesClaims) ? w.attackerSide() : "defender".equals(w.outcome.losesClaims) ? w.defenderSide() : List.of();
        for (String name : losers) {
            Land l = book.land(name).orElse(null);
            if (l == null) continue;
            if (rs != null && "defender".equals(w.outcome.losesClaims) && a != null) {
                double loot = Math.min(Math.max(0, l.balance), rules.plunderPerChunk * chunksFor(w, l));
                loot = Math.floor(loot * 100) / 100;
                if (loot > 0) { Bank.record(l, now, null, -loot, "Plundered by " + a.shown()); Bank.record(a, now, null, loot, "Plunder from " + l.name); }
            }
            if (isCapital(l)) continue; // capitals can't be conquered: no chunks change hands
            if (rules.occupation && a != null && "defender".equals(w.outcome.losesClaims)) { occupy(l, a.name, now); continue; }
            int n = (int) Math.floor(chunksFor(w, l) * settings.claimsLostShare);
            for (int i = 0; i < n; i++) book.unclaimNewest(l).ifPresent(c -> w.lostChunks.add(c.key()));
        }
        for (String name : w.defenderSide()) data.warImmunity.put(name.toLowerCase(Locale.ROOT), now + book.land(name).map(this::immunity).orElse(settings.immunityMillis));
        failed(w, now);
    }

    public String describe(War w, long now) {
        String base = w.realm ? "Realm war " + w.attacker + " (" + w.attackerSide().size() + " cities) vs " + w.defender + " (" + w.defenderSide().size() + " cities): " : w.attacker + " vs " + w.defender + ": ";
        return switch (w.state) {
            case DECLARED -> base + "starts in " + hours(w.startsAt - now) + " h, then lasts " + hours(w.endsAt - w.startsAt) + " h. War chest " + money(w.chest) + ".";
            case ACTIVE -> base + (windows() ? "at war (" + (w.mode == WarMode.KILLS ? "kills" : "capture") + "), session " + w.sessionsRun + " of " + rules.sessionsPerWar
                    + (live(w) ? ", a battle is on now" : ", next battle in " + hours(nextSession(now) - now) + " h")
                    : "at war, " + hours(w.endsAt - now) + " h left")
                    + ". Score " + w.attackerScore + " : " + w.defenderScore + ". War chest " + money(w.chest) + ".";
            case ENDED -> base + w.outcome.label + ", score " + w.attackerScore + " : " + w.defenderScore
                    + (w.lostChunks.isEmpty() ? "." : ", " + w.lostChunks.size() + " chunks lost.");
        };
    }

    public static long hours(long millis) { return Math.max(0, (millis + 3_599_999) / 3_600_000); }
    static String money(double v) { return String.format(Locale.ROOT, "%.2f", v); }
}
