/*
 * /c war declare|surrender|info, /c admin war start|end, war kills, war announcements and the after-war restore.
 *
 * Rules adapted from UnitedWar (github.com/United-Lands/UnitedWar, commit 66ef3d5c091e2eec75b4185873d4dcb12bf2a997,
 * GPL-3.0, see NOTICE); see core/Wars.java. Modified by AbexTech 2026-11-16: our commands, chat and tips; war damage
 * is undone with the chunk snapshots ported from UnitedRestoration (saved when the war starts, restored when it ends).
 *
 * This program is free software: you can redistribute it and/or modify it under the terms of the
 * GNU General Public License as published by the Free Software Foundation, version 3.
 * It is distributed WITHOUT ANY WARRANTY; see the GNU General Public License for details.
 */
package dev.abex.gov.bukkit;

import dev.abex.gov.core.*;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;

import java.util.*;

final class WarCommands implements Listener {
    private final GovPlugin plugin;
    private final GovData data;
    private final LandBook book;
    final Wars wars;
    final Development dev;
    final Buildings buildings;
    Blueprints blueprints;

    WarCommands(GovPlugin plugin, GovData data, LandBook book) {
        this.plugin = plugin; this.data = data; this.book = book;
        this.wars = new Wars(data, book, settings(plugin.getConfig()));
        var c = plugin.getConfig();
        wars.rules.coreHoldMillis = (long) (Math.max(0.01, c.getDouble("war.core-hold-minutes", 30)) * 60_000L);
        wars.rules.joinLockMillis = (long) (Math.max(0, c.getDouble("war.join-lock-days", 7)) * 86_400_000L);
        wars.rules.minCityAgeMillis = (long) (Math.max(0, c.getDouble("war.min-city-age-days", 21)) * 86_400_000L);
        wars.rules.minChunks = Math.max(0, c.getInt("war.min-chunks", 8));
        wars.rules.minTreasury = Math.max(0, c.getDouble("war.min-treasury", 500));
        wars.rules.maxSizeGap = Math.max(0, c.getDouble("war.max-size-gap", 3));
        wars.rules.failCooldownMillis = (long) (Math.max(0, c.getDouble("war.fail-cooldown-hours", 12)) * 3_600_000L);
        wars.rules.capitalImmunityMillis = (long) (Math.max(0, c.getDouble("war.capital-immunity-hours", 336)) * 3_600_000L);
        wars.rules.maxLevelGap = Math.max(0, c.getInt("war.max-level-gap", 1));
        dev = new Development(data, book, developmentRules(c));
        dev.lastSeen = u -> Bukkit.getPlayer(u) != null ? System.currentTimeMillis() : Bukkit.getOfflinePlayer(u).getLastSeen();
        wars.dev = dev;
        buildings = new Buildings(data, book, BuildingCommands.rules(c));
        buildings.inWar = l -> wars.ofCity(l.name).isPresent();
        buildings.tradeCapitalTop = Math.max(0, c.getInt("buildings.trade-capital-top", 1));
        buildings.sampleDays = Math.max(1, c.getInt("buildings.trade-sample-days", 7));
        buildings.perOwnerCap = Math.max(1, c.getInt("buildings.trade-owner-cap", 3));
        wars.tradeCapital = buildings::isTradeCapital;
        buildings.shopOwnerOk = u -> !plugin.getConfig().getBoolean("buildings.trade-owner-min-vetted", true) || plugin.gov().isVetted(u);
        dev.buildings = buildings::points;
        blueprints = new Blueprints(book, wars, Blueprints.defaults());
        blueprints.windowMillis = (long) (Math.max(1, c.getDouble("war.blueprints.window-seconds", 30)) * 1000);
        blueprints.share = Math.max(0, Math.min(1, c.getDouble("economy.withdraw-daily-share", 0.2)));
        dev.levelCap = buildings::levelCap;
        wars.jailed = u -> data.jailed.containsKey(u);
        List<java.time.LocalTime> times = new ArrayList<>();
        for (String t : c.getStringList("war.session-times")) { try { times.add(java.time.LocalTime.parse(t.trim())); } catch (RuntimeException ignored) { } }
        wars.rules.sessionTimes = times;
        try { wars.rules.zone = java.time.ZoneId.of(c.getString("war.session-zone", "Europe/Prague")); } catch (RuntimeException ignored) { }
        wars.rules.sessionMillis = (long) (Math.max(1, c.getDouble("war.session-minutes", 60)) * 60_000L);
        wars.rules.sessionsPerWar = Math.max(1, c.getInt("war.sessions-per-war", 7));
        wars.rules.controlPointsPerMinute = Math.max(0, c.getDouble("war.control-points-per-minute", 10));
        wars.rules.reversalBonus = Math.max(1, c.getDouble("war.reversal-bonus", 3));
        wars.rules.balanceCap = Math.max(0, c.getDouble("war.balance-cap", 20000));
        wars.rules.crushing = Math.max(0, c.getDouble("war.crushing-gap", 15000));
        wars.rules.decisive = Math.max(0, c.getDouble("war.decisive-gap", 5000));
        wars.rules.killRepeatMillis = (long) (Math.max(0, c.getDouble("war.kill-repeat-minutes", 5)) * 60_000L);
        wars.rules.killsPerVictim = Math.max(0, c.getInt("war.kills-per-victim", 3));
        wars.rules.plunderPerChunk = Math.max(0, c.getDouble("war.plunder-per-chunk", 40));
        wars.rules.occupation = c.getBoolean("war.occupation", true);
        wars.rules.occupationTax = Math.max(0, c.getDouble("war.occupation-tax-per-chunk", 5));
        wars.rules.revoltDelayMillis = (long) (Math.max(0, c.getDouble("war.revolt-delay-hours", 72)) * 3_600_000L);
        wars.rules.revoltCooldownMillis = (long) (Math.max(0, c.getDouble("war.revolt-cooldown-days", 7)) * 86_400_000L);
        wars.rules.peacePayPerPoint = Math.max(0, c.getDouble("war.peace-pay-per-point", 0.1));
        wars.rules.peacePointsPerChunk = Math.max(1, c.getDouble("war.peace-points-per-chunk", 2000));
        wars.rules.peaceFreePoints = Math.max(0, c.getDouble("war.peace-free-points", 5000));
    }

    static Development.Rules developmentRules(FileConfiguration c) {
        Development.Rules r = new Development.Rules();
        r.blockPoints = Math.max(0, c.getDouble("development.block-points", r.blockPoints));
        r.chunkCap = Math.max(0, c.getDouble("development.chunk-cap", r.chunkCap));
        r.blockMax = Math.max(0, c.getDouble("development.block-points-max", 100));
        r.activePoints = Math.max(0, c.getDouble("development.active-member-points", r.activePoints));
        r.activeMillis = (long) (Math.max(1, c.getDouble("development.active-days", 14)) * 86_400_000L);
        r.activeMax = Math.max(0, c.getInt("development.active-members-max", r.activeMax));
        r.agePointsPerDay = Math.max(0, c.getDouble("development.age-points-per-day", r.agePointsPerDay));
        r.ageCap = Math.max(0, c.getDouble("development.age-cap", r.ageCap));
        for (String t : List.of("camp", "village", "city", "capital")) r.typePoints.put(t, c.getDouble("development.type-points." + t, r.typePoints.get(t)));
        List<Double> th = c.getDoubleList("development.thresholds");
        if (th.size() == 4) r.thresholds = th.stream().mapToDouble(Double::doubleValue).toArray();
        return r;
    }

    /** Blocks a member places or breaks inside their own city's claim feed its development points. */
    @org.bukkit.event.EventHandler(priority = org.bukkit.event.EventPriority.MONITOR, ignoreCancelled = true)
    public void devPlace(org.bukkit.event.block.BlockPlaceEvent e) { devBlock(e.getPlayer(), e.getBlock().getLocation(), 1); }

    @org.bukkit.event.EventHandler(priority = org.bukkit.event.EventPriority.MONITOR, ignoreCancelled = true)
    public void devBreak(org.bukkit.event.block.BlockBreakEvent e) { devBlock(e.getPlayer(), e.getBlock().getLocation(), -1); }

    private long lastDevSave;

    private void devBlock(Player p, org.bukkit.Location at, int delta) {
        ChunkPos chunk = ProtectListener.chunk(at);
        book.landAt(chunk).filter(l -> l.members.containsKey(p.getUniqueId())).ifPresent(l -> {
            dev.placed(l, chunk.key(), delta);
            long t = System.currentTimeMillis();
            if (t - lastDevSave > 5_000L) { lastDevSave = t; plugin.saveSoon(); } // counters reach data.json soon, at most every 5 s while building
        });
    }

    static Wars.Settings settings(FileConfiguration c) {
        Wars.Settings d = Wars.Settings.defaults();
        return new Wars.Settings(Math.max(0, c.getDouble("war.declare-cost", d.declareCost())),
                (long) (Math.max(0, c.getDouble("war.notice-hours", 24)) * 3_600_000L),
                (long) (Math.max(0.01, c.getDouble("war.length-hours", 48)) * 3_600_000L),
                Math.max(0, Math.min(1, c.getDouble("war.chest-share", d.chestShare()))),
                Math.max(0, c.getInt("war.kill-score", 150)),
                Math.max(1, c.getDouble("war.leader-kill-multiplier", d.leaderKillMultiplier())),
                Math.max(0, Math.min(0.9, c.getDouble("war.claims-lost-share", d.claimsLostShare()))),
                (long) (Math.max(0, c.getDouble("war.immunity-hours", 168)) * 3_600_000L),
                (long) (Math.max(0, c.getDouble("war.cooldown-days", 7)) * 86_400_000L),
                Math.max(0, c.getInt("war.min-members", 10)),
                Math.max(0, c.getDouble("war.cost-per-chunk", 20)));
    }

    void start() { Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 100L, 100L); }

    private void tellCity(String city, String text, String tipKey, String tip) {
        book.land(city).ifPresent(l -> l.members.keySet().forEach(u -> {
            Player p = Bukkit.getPlayer(u);
            if (p == null) return;
            Msg.send(p, Msg.info(text));
            if (tipKey != null) plugin.shopCommands.tip(p, tipKey, tip);
        }));
    }

    private void tellBoth(Wars.War w, String text, String tipKey, String tip) {
        for (String c : w.cities()) tellCity(c, text, tipKey, tip);
        plugin.getLogger().info("[war " + w.id + "] " + text);
    }

    private static final String TIP_DECLARED = "War: after the notice, there are 7 battle sessions of 60 minutes (daily 19:00 and 21:00 Prague time); only inside a session can members of the two cities fight and enemies build or break there (not chests). Capture mode: stand in the defender's home chunk with more players than the defenders to pull the rope; holding it long enough wins at once. Kills mode: only kills score. Kills of the same player within 5 minutes, more than 3 of one victim, or of jailed players don't count. In a battle nobody outside the warring cities can teleport in, and fighters can't teleport, fly or glide. The winner takes the war chest and plunder; a capital keeps its land. /c war abandon (attacker) or /c war surrender (defender) ends it.";
    static final String TIP_OCCUPIED = "Occupation: a city that loses a conquest war is occupied by the winner's realm instead of losing land. It pays the occupier a small tax per chunk every day, can't unclaim, declare war or leave its realm. The city page says Occupied by. After 72 hours the occupied city can fight a revolt war (/c war revolt); winning it frees the city.";
    static final String TIP_PEACE = "Peace: during a war either leader can offer terms with /c war peace white, pay <amount>, chunks <n> or free (end the occupation). The other side accepts with /c war peace accept (or in the War menu) or declines with /c war peace decline. What you can demand is capped by the points your side earned.";
    static final String TIP_WARCHAT = "War chat: /c war chat <message> reaches only the two cities at war and the cities of their realms.";
    private static final String TIP_ACTIVE = "The war is on. Kill enemy players inside either city to score (the enemy owner counts extra). The losing side may lose land; surrendering with /c war surrender ends it at once.";

    private List<ChunkPos> chunks(Wars.War w) {
        List<ChunkPos> out = new ArrayList<>();
        for (String c : w.cities()) book.land(c).ifPresent(l -> l.chunks.forEach(k -> out.add(ChunkPos.fromKey(k))));
        for (String k : w.lostChunks) out.add(ChunkPos.fromKey(k)); // chunks lost in the war are put back too
        return out;
    }

    private long lastPrune;

    void tick() {
        long now = System.currentTimeMillis();
        List<Wars.Change> changes = new ArrayList<>(wars.tick(now));
        changes.addAll(wars.coreTick(now, this::presence));
        announceHolds(now);
        announceSessions();
        for (Wars.Change ch : changes) handle(ch.war(), ch.to());
        boolean taxed = wars.occupationTick(now);
        if (now - lastPrune > 3_600_000L && plugin.wilderness != null) { lastPrune = now; plugin.wilderness.guard.prune(now); }
        if (!changes.isEmpty() || taxed) plugin.save();
    }

    /** Players of each side standing in a core chunk: {attackers, defenders}. Spectators and creative players don't count. */
    private int[] presence(Wars.War w, ChunkPos chunk) {
        int a = 0, d = 0;
        for (Player p : Bukkit.getOnlinePlayers()) {
            var mode = p.getGameMode();
            if (mode == org.bukkit.GameMode.SPECTATOR || mode == org.bukkit.GameMode.CREATIVE || p.isDead()) continue;
            if (!p.getWorld().getName().equals(chunk.world()) || !ProtectListener.chunk(p.getLocation()).equals(chunk)) continue;
            String side = wars.side(w, p.getUniqueId());
            if ("attacker".equals(side)) a++; else if ("defender".equals(side)) d++;
        }
        return new int[]{a, d};
    }

    private final Map<Integer, Long> announced = new HashMap<>();
    private final Map<Integer, Integer> sessionSeen = new HashMap<>();
    private final Set<Integer> sessionLive = new HashSet<>();

    /** Tell both sides when a battle session opens or closes. */
    private void announceSessions() {
        if (!wars.windows()) return;
        for (Wars.War w : wars.open()) {
            if (w.state != Wars.State.ACTIVE) continue;
            boolean live = wars.live(w);
            if (live && w.sessionsRun != sessionSeen.getOrDefault(w.id, 0)) {
                sessionSeen.put(w.id, w.sessionsRun); sessionLive.add(w.id);
                tellBoth(w, "Battle session " + w.sessionsRun + " of " + wars.rules.sessionsPerWar + " has begun: fighting and capture count for " + (wars.rules.sessionMillis / 60_000L) + " minutes.", null, null);
            } else if (!live && sessionLive.remove(w.id)) {
                tellBoth(w, "The battle session is over. Score " + w.attackerScore + " : " + w.defenderScore + ". Next: " + wars.describe(w, System.currentTimeMillis()).replaceFirst(".*?(next battle in)", "$1"), null, null);
            }
        }
    }

    private boolean fighterIn(Player p, ChunkPos chunk) {
        return wars.activeWarAt(chunk).map(w -> wars.side(w, p.getUniqueId()) != null).orElse(false);
    }

    /** During a battle: only members of a warring city can teleport into it, and fighters can't teleport out of the zone. */
    @EventHandler(priority = org.bukkit.event.EventPriority.HIGH, ignoreCancelled = true)
    public void warTeleport(org.bukkit.event.player.PlayerTeleportEvent e) {
        Player p = e.getPlayer();
        if (p.hasPermission("cities.admin") || e.getTo() == null) return;
        ChunkPos to = ProtectListener.chunk(e.getTo());
        var toWar = wars.activeWarAt(to);
        if (toWar.isPresent() && !book.landAt(to).map(l -> l.members.containsKey(p.getUniqueId())).orElse(false)) {
            e.setCancelled(true); Msg.send(p, Msg.info("A city in a battle can't be entered by teleport or spawn; walk in.")); return;
        }
        if (fighterIn(p, ProtectListener.chunk(e.getFrom()))) { e.setCancelled(true); Msg.send(p, Msg.info("Fighters can't teleport during a battle.")); }
    }

    /** A bed or anchor inside a warring city doesn't pull a stranger in during a battle: they respawn at the world spawn instead. */
    @EventHandler(priority = org.bukkit.event.EventPriority.HIGH)
    public void warRespawn(org.bukkit.event.player.PlayerRespawnEvent e) {
        Player p = e.getPlayer();
        if (p.hasPermission("cities.admin")) return;
        if (wars.spawnBlocked(p.getUniqueId(), ProtectListener.chunk(e.getRespawnLocation()))) {
            e.setRespawnLocation(e.getRespawnLocation().getWorld().getSpawnLocation());
            Msg.send(p, Msg.info("That city is in a battle; you respawn at the world spawn instead."));
        }
    }

    @EventHandler(priority = org.bukkit.event.EventPriority.HIGH, ignoreCancelled = true)
    public void warFly(org.bukkit.event.player.PlayerToggleFlightEvent e) {
        Player p = e.getPlayer();
        if (e.isFlying() && !p.hasPermission("cities.admin") && fighterIn(p, ProtectListener.chunk(p.getLocation()))) { e.setCancelled(true); Msg.send(p, Msg.info("No flying in a battle.")); }
    }

    @EventHandler(priority = org.bukkit.event.EventPriority.HIGH, ignoreCancelled = true)
    public void warGlide(org.bukkit.event.entity.EntityToggleGlideEvent e) {
        if (e.isGliding() && e.getEntity() instanceof Player p && !p.hasPermission("cities.admin") && fighterIn(p, ProtectListener.chunk(p.getLocation()))) { e.setCancelled(true); Msg.send(p, Msg.info("No elytra in a battle.")); }
    }

    /** Tell both sides when a core hold passes 5 minute marks, so the defenders know to run there. */
    private void announceHolds(long now) {
        for (Wars.War w : wars.open()) {
            if (!w.realm || w.state != Wars.State.ACTIVE) continue;
            long best = Math.max(w.attackerHold, w.defenderHold), mark = best / 300_000L;
            if (mark > 0 && mark != announced.getOrDefault(w.id, 0L)) {
                boolean att = w.attackerHold >= w.defenderHold;
                tellBoth(w, (att ? w.attacker : w.defender) + " is holding the core of " + (att ? w.defender : w.attacker) + ": " + (best / 60_000L) + " of " + (wars.rules.coreHoldMillis / 60_000L) + " minutes. Contest it by standing in the core chunk.", null, null);
            }
            announced.put(w.id, mark);
        }
    }

    private void handle(Wars.War w, Wars.State to) {
        long now = System.currentTimeMillis();
        if (to == Wars.State.ACTIVE) {
            if (plugin.getConfig().getBoolean("war.restore-after", true) && !w.snapshotted) {
                w.snapshotted = true;
                plugin.snapshots.saveAll(chunks(w));
            }
            tellBoth(w, "The war " + w.attacker + " vs " + w.defender + " has begun! " + wars.describe(w, now), "war-active", TIP_ACTIVE);
        } else if (to == Wars.State.ENDED) {
            tellBoth(w, "The war is over: " + wars.describe(w, now), null, null);
            for (String cn : w.cities()) book.land(cn).ifPresent(l -> {
                if (l.occupiedBy != null && l.occupiedAt >= w.startsAt) tellBoth(w, l.name + " is now occupied by " + l.occupiedBy + ": it pays a daily tax per chunk, can't unclaim, declare war or leave its realm. After 72 hours it can revolt with /c war revolt.", "occupied", TIP_OCCUPIED);
            });
            if (w.snapshotted && plugin.getConfig().getBoolean("war.restore-after", true)) {
                // put back only what the war changed: whole chunks that were lost, and the logged blocks elsewhere
                Map<ChunkPos, Set<String>> only = new HashMap<>();
                List<ChunkPos> todo = new ArrayList<>();
                final int loggedBlocks = w.changed.size();
                for (String key : w.changed) {
                    String[] p = key.split(":");
                    ChunkPos c = new ChunkPos(p[0], Math.floorDiv(Integer.parseInt(p[1]), 16), Math.floorDiv(Integer.parseInt(p[3]), 16));
                    if (only.computeIfAbsent(c, k -> new HashSet<>()).add(key) && only.get(c).size() == 1) todo.add(c);
                }
                for (String k : w.lostChunks) { ChunkPos c = ChunkPos.fromKey(k); only.remove(c); todo.remove(c); todo.add(c); }
                plugin.snapshots.restoreAll(todo, only).thenAccept(n -> plugin.getLogger().info("[war " + w.id + "] restored " + n + " chunks (" + loggedBlocks + " logged blocks)"));
                w.changed.clear();
            }
        }
    }

    /** Enemy builders: log the block so the restore puts back only that; a broken block drops nothing (the restore would duplicate it). */
    @EventHandler(priority = org.bukkit.event.EventPriority.MONITOR, ignoreCancelled = true)
    public void warBreak(org.bukkit.event.block.BlockBreakEvent e) {
        var l = e.getBlock().getLocation();
        wars.warBuildWar(e.getPlayer().getUniqueId(), ProtectListener.chunk(l)).ifPresent(w -> {
            Wars.log(w, l.getWorld().getName(), l.getBlockX(), l.getBlockY(), l.getBlockZ());
            e.setDropItems(false); e.setExpToDrop(0);
        });
    }

    @EventHandler(priority = org.bukkit.event.EventPriority.MONITOR, ignoreCancelled = true)
    public void warPlace(org.bukkit.event.block.BlockPlaceEvent e) {
        var l = e.getBlock().getLocation();
        wars.warBuildWar(e.getPlayer().getUniqueId(), ProtectListener.chunk(l))
                .ifPresent(w -> Wars.log(w, l.getWorld().getName(), l.getBlockX(), l.getBlockY(), l.getBlockZ()));
    }

    @EventHandler(priority = org.bukkit.event.EventPriority.MONITOR, ignoreCancelled = true)
    public void warExplosion(org.bukkit.event.entity.EntityExplodeEvent e) {
        for (var b : e.blockList()) {
            var l = b.getLocation();
            wars.activeWarAt(ProtectListener.chunk(l)).ifPresent(w -> {
                String wn = l.getWorld().getName();
                int x = l.getBlockX(), y = l.getBlockY(), z = l.getBlockZ();
                Wars.log(w, wn, x, y, z);
                // blocks that hang on a blown block (torches, signs, doors, gravity blocks above) fall by physics, not in blockList
                Wars.log(w, wn, x + 1, y, z); Wars.log(w, wn, x - 1, y, z); Wars.log(w, wn, x, y + 1, z);
                Wars.log(w, wn, x, y - 1, z); Wars.log(w, wn, x, y, z + 1); Wars.log(w, wn, x, y, z - 1);
            });
        }
    }

    @EventHandler
    public void death(PlayerDeathEvent e) {
        Player victim = e.getEntity(), killer = victim.getKiller();
        if (killer == null || killer == victim) return;
        int points = wars.kill(killer.getUniqueId(), victim.getUniqueId(), ProtectListener.chunk(victim.getLocation()));
        if (points > 0) {
            Msg.send(killer, Msg.info("War kill: +" + points + " for your side."));
            plugin.save();
        }
    }

    /** /c war [declare <city> | surrender | info] */
    void command(Player p, String[] args) {
        long now = System.currentTimeMillis();
        String action = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "info";
        switch (action) {
            case "declare" -> {
                if (args.length < 3) { Msg.send(p, Msg.info("/c war declare <city> (costs " + (long) wars.settings().declareCost() + " plus " + (long) wars.settings().costPerChunk() + " per chunk of the target, from your treasury)")); return; }
                Wars.WarMode mode = args.length > 3 && args[3].equalsIgnoreCase("kills") ? Wars.WarMode.KILLS : Wars.WarMode.CAPTURE;
                Result r = wars.declare(p.getUniqueId(), args[2], now, mode);
                Msg.send(p, Msg.of(r));
                if (r.ok()) {
                    Wars.War w = data.wars.get(data.wars.size() - 1);
                    tellBoth(w, w.attacker + " has declared war on " + w.defender + ". " + wars.describe(w, now), "war", TIP_DECLARED);
                    plugin.save();
                }
            }
            case "surrender", "abandon" -> {
                if (action.equals("abandon") && book.landsOf(p.getUniqueId()).stream().map(wars::ofCity).flatMap(Optional::stream).noneMatch(x -> book.landsOf(p.getUniqueId()).stream().anyMatch(c -> c.equalsIgnoreCase(x.attacker)))) {
                    Msg.send(p, Msg.info("/c war abandon is for the attacker; the defender uses /c war surrender.")); return;
                }
                Optional<Wars.War> w = book.landsOf(p.getUniqueId()).stream().map(wars::ofCity).flatMap(Optional::stream).findFirst();
                Result r = wars.surrender(p.getUniqueId(), now);
                Msg.send(p, Msg.of(r));
                if (r.ok() && w.isPresent()) { handle(w.get(), Wars.State.ENDED); plugin.save(); }
            }
            case "revolt" -> {
                plugin.shopCommands.tip(p, "occupied", TIP_OCCUPIED);
                Wars.WarMode mode = args.length > 2 && args[2].equalsIgnoreCase("kills") ? Wars.WarMode.KILLS : Wars.WarMode.CAPTURE;
                Result r = wars.declareRevolt(p.getUniqueId(), now, mode);
                Msg.send(p, Msg.of(r));
                if (r.ok()) {
                    Wars.War w = data.wars.get(data.wars.size() - 1);
                    tellBoth(w, w.attacker + " revolts against its occupier: war on " + w.defender + ". " + wars.describe(w, now), "war", TIP_DECLARED);
                    plugin.save();
                }
            }
            case "peace" -> peace(p, args, now);
            case "blueprint", "blueprints" -> {
                var mine = book.landsOf(p.getUniqueId());
                Land land = mine.size() == 1 ? book.land(mine.getFirst()).orElse(null) : book.landAt(ProtectListener.chunk(p.getLocation())).filter(l -> l.members.containsKey(p.getUniqueId())).orElse(null);
                if (land == null) { Msg.send(p, Msg.info("Stand in your city, or be in just one.")); return; }
                plugin.shopCommands.tip(p, "blueprint", "Siege blueprints: in a live war, explosions normally break nothing. Each blueprint your city buys (Ram, then Cannon, then Trebuchet) lets one explosion break that many blocks in the enemy's war zone. Buy with /c war blueprint buy <tier>; it costs treasury money.");
                if (args.length >= 4 && args[2].equalsIgnoreCase("buy")) {
                    Result r = blueprints.buy(p.getUniqueId(), land.name, args[3], now);
                    Msg.send(p, Msg.of(r));
                    if (r.ok()) plugin.save();
                } else {
                    StringBuilder sb = new StringBuilder("Siege blueprints for " + land.name + " (bigger blasts in a war zone, bought from the treasury): ");
                    for (var t : blueprints.tiers()) sb.append(t.label()).append(land.blueprints.contains(t.id()) ? " [owned]" : " " + (long) t.cost()).append(" (").append(t.cap()).append(" blocks), ");
                    Msg.send(p, Msg.info(sb.substring(0, sb.length() - 2) + ". Buy: /c war blueprint buy <ram|cannon|trebuchet>"));
                }
            }
            case "chat" -> {
                if (args.length < 3) { Msg.send(p, Msg.info("/c war chat <message>: only the two sides of your war and their realms read it.")); return; }
                plugin.shopCommands.tip(p, "war-chat", TIP_WARCHAT);
                String mine = book.landsOf(p.getUniqueId()).stream().findFirst().orElse(null);
                Wars.War w = mine == null ? null : wars.open().stream().filter(x -> wars.chatAudience(x).stream().anyMatch(mine::equalsIgnoreCase)).findFirst().orElse(null);
                if (w == null) { Msg.send(p, Msg.info("Neither your city nor your realm is in a war.")); return; }
                String text = String.join(" ", Arrays.copyOfRange(args, 2, args.length));
                for (String cn : wars.chatAudience(w)) book.land(cn).ifPresent(l -> l.members.keySet().forEach(u -> {
                    Player to = Bukkit.getPlayer(u);
                    if (to != null) Msg.send(to, Msg.info("[war " + w.attacker + " vs " + w.defender + "] " + p.getName() + ": " + text));
                }));
            }
            default -> {
                List<String> mine = book.landsOf(p.getUniqueId());
                List<Wars.War> open = wars.open();
                if (open.isEmpty()) { Msg.send(p, Msg.info("No wars right now. /c war declare <city> starts one.")); return; }
                for (Wars.War w : open) {
                    boolean ours = mine.stream().anyMatch(w::involves);
                    Msg.send(p, Msg.info((ours ? "Your war: " : "") + wars.describe(w, now)));
                }
            }
        }
    }

    /** /c war peace propose|white|pay|chunks|free|accept|decline|cancel */
    private void peace(Player p, String[] args, long now) {
        plugin.shopCommands.tip(p, "peace", TIP_PEACE);
        String sub = args.length > 2 ? args[2].toLowerCase(Locale.ROOT) : "";
        if (sub.equals("propose") && args.length > 3) {
            String[] shifted = new String[args.length - 1];
            shifted[0] = args[0]; shifted[1] = args[1];
            System.arraycopy(args, 3, shifted, 2, args.length - 3);
            args = shifted; sub = args[2].toLowerCase(Locale.ROOT);
        }
        Optional<Wars.War> w = warOf(p);
        switch (sub) {
            case "accept" -> {
                Result r = wars.acceptPeace(p.getUniqueId(), now);
                Msg.send(p, Msg.of(r));
                if (r.ok() && w.isPresent()) { handle(w.get(), Wars.State.ENDED); plugin.save(); }
            }
            case "decline", "cancel" -> {
                Result r = wars.declinePeace(p.getUniqueId(), now);
                Msg.send(p, Msg.of(r));
                if (r.ok()) plugin.save();
            }
            case "white", "pay", "chunks", "free" -> {
                double amount = 0;
                if (args.length > 3) { try { amount = Double.parseDouble(args[3]); } catch (NumberFormatException e) { Msg.send(p, Msg.info("The amount must be a number.")); return; } }
                Result r = wars.proposePeace(p.getUniqueId(), sub, amount, now);
                Msg.send(p, Msg.of(r));
                if (r.ok() && w.isPresent()) { tellBoth(w.get(), wars.peaceText(w.get()) + " Accept with /c war peace accept or in the War menu.", "peace", TIP_PEACE); plugin.save(); }
            }
            default -> Msg.send(p, Msg.info(w.isPresent() && w.get().peaceKind != null ? wars.peaceText(w.get()) + " /c war peace accept or decline."
                    : "/c war peace white | pay <amount> | chunks <n> | free, then the other side: accept or decline."));
        }
    }

    /** The war the player's city (or its realm) is a party to, if any. */
    Optional<Wars.War> warOf(Player p) {
        return book.landsOf(p.getUniqueId()).stream().map(wars::ofCity).flatMap(Optional::stream).findFirst()
                .or(() -> wars.open().stream().filter(x -> book.landsOf(p.getUniqueId()).stream().anyMatch(c -> x.involves(c))).findFirst());
    }

    private static final String TIP_REALM = "Realm war: every city of both realms, as listed when it was declared, is at war. When the notice time is over, members can fight each other in all those cities and enemies can build and break there (not chests). Stand in the other realm's core (the capital's home chunk) with no enemy there for the hold time to win at once; at the end, the longest hold decides, then held chunks. A city joining or leaving a realm now changes nothing for this war. /c war shows time and score.";

    /** /c realm war declare|surrender|info: only the realm leader (the capital's owner) can declare or surrender; the realm treasury pays. */
    void realmWar(Player p, String[] args) {
        long now = System.currentTimeMillis();
        String action = args.length > 2 ? args[2].toLowerCase(Locale.ROOT) : "info";
        switch (action) {
            case "declare" -> {
                if (args.length < 4) { Msg.send(p, Msg.info("/c realm war declare <realm>: costs the city war cost for every city that would fight on the other side, from the realm treasury.")); return; }
                Wars.WarMode mode = args.length > 4 && args[4].equalsIgnoreCase("kills") ? Wars.WarMode.KILLS : Wars.WarMode.CAPTURE;
                Result r = wars.declareRealm(p.getUniqueId(), args[3], now, mode);
                Msg.send(p, Msg.of(r));
                if (r.ok()) {
                    Wars.War w = data.wars.get(data.wars.size() - 1);
                    tellBoth(w, "Realm war: " + w.attacker + " has declared war on " + w.defender + ". " + wars.describe(w, now), "war-realm", TIP_REALM);
                    plugin.save();
                }
            }
            case "surrender" -> {
                Optional<Wars.War> w = wars.ledBy(p.getUniqueId()).flatMap(r -> wars.realmWarOf(r.name));
                Result r = wars.surrenderRealm(p.getUniqueId(), now);
                Msg.send(p, Msg.of(r));
                if (r.ok() && w.isPresent()) { handle(w.get(), Wars.State.ENDED); plugin.save(); }
            }
            default -> {
                List<Wars.War> list = wars.open().stream().filter(w -> w.realm).toList();
                if (list.isEmpty()) { Msg.send(p, Msg.info("No realm wars right now. The realm leader starts one with /c realm war declare <realm>.")); return; }
                for (Wars.War w : list) Msg.send(p, Msg.info(wars.describe(w, now)));
            }
        }
    }

    /** /c admin war start|end <city>: moves a war's clock (staff and tests). */
    void admin(CommandSender s, String[] args) {
        if (args.length < 4) { Msg.send(s, Msg.info("/c admin war start|end <city>")); return; }
        Wars.War w = wars.ofCity(args[3]).orElse(null);
        if (w == null) { Msg.send(s, Msg.info(args[3] + " is not in a war.")); return; }
        long now = System.currentTimeMillis();
        if (args[2].equalsIgnoreCase("start")) { w.startsAt = Math.min(w.startsAt, now); w.endsAt = Math.max(w.endsAt, now + 60_000); }
        else if (args[2].equalsIgnoreCase("end")) { w.startsAt = Math.min(w.startsAt, now); w.endsAt = now; }
        else { Msg.send(s, Msg.info("/c admin war start|end <city>")); return; }
        tick();
        if (args[2].equalsIgnoreCase("end") && w.state != Wars.State.ENDED) tick();
        Msg.send(s, Msg.info(wars.describe(w, now)));
        plugin.save();
    }
}
