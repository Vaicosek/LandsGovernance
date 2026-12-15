package dev.abex.gov.core;

import java.util.*;

public final class LandBook {
    private static final java.util.logging.Logger LOGGER = java.util.logging.Logger.getLogger(LandBook.class.getName());
    private final GovData data;
    private final RoleSet roles;
    private final ClaimSettings settings;
    private final Map<String, String> chunks = new HashMap<>();
    private final Map<String, Boolean> flagDefaults = Land.defaultFlags();
    private RealmService realms;
    public void setRealms(RealmService realms) { this.realms = realms; }
    public RealmService realms() { return realms; }
    public static final String MONEY_OFF = "The money plugin is not running; nothing was changed.";
    private EconomyPort economy;
    private boolean unpaidEstates(Land land, UUID owner) {
        return economy == null && land.estates.values().stream()
                .anyMatch(e -> e.balance > 0 && (owner == null || owner.equals(e.owner)));
    }
    public void setEconomy(EconomyPort economy) { this.economy = economy; }
    private Guard guard = Guard.NONE;

    public LandBook(GovData data, RoleSet roles, ClaimSettings settings) {
        this(data, roles, settings, Land.defaultFlags());
    }

    public LandBook(GovData data, RoleSet roles, ClaimSettings settings, Map<String, Boolean> defaults) {
        for (String flag : flagDefaults.keySet()) flagDefaults.put(flag, defaults.getOrDefault(flag, flagDefaults.get(flag)));
        this.data = data;
        this.roles = roles;
        this.settings = settings;
        for (Land land : data.lands.values()) {
            flagDefaults.forEach(land.flags::putIfAbsent);
            for (String chunk : land.chunks) chunks.put(chunk, key(land.name));
        }
    }

    private static String key(String name) { return name.toLowerCase(Locale.ROOT); }
    public RoleSet roles() { return roles; }
    public void setGuard(Guard guard) { this.guard = Objects.requireNonNull(guard); }
    public Optional<Land> land(String name) {
        if (name == null) return Optional.empty();
        Land direct = data.lands.get(key(name));
        if (direct != null) return Optional.of(direct);
        return data.lands.values().stream().filter(l -> l.displayName != null && l.displayName.equalsIgnoreCase(name.trim())).findFirst();
    }

    /** Names a display name may use: letters, digits, spaces, underscore, apostrophe, hyphen; 3-32 chars, no leading/trailing space. */
    public static boolean validDisplay(String s) { return s != null && s.matches("[A-Za-z0-9_'\\-]([A-Za-z0-9_' \\-]{1,30})[A-Za-z0-9_'\\-]"); }

    /** /c rename: the owner sets (or clears, by giving the plain name back) the display name. cost comes from the treasury. */
    public Result rename(UUID actor, String cityName, String display, long now, double cost, long cooldownMillis) {
        Land land = land(cityName).orElse(null);
        if (land == null || !actor.equals(land.owner)) return Result.no("Only the city owner can rename it.");
        if (land.ruinedAt > 0) return Result.no(land.name + " is in ruins; reclaim it first.");
        display = display == null ? null : display.trim();
        boolean clear = display != null && display.equalsIgnoreCase(land.name);
        if (!clear && !validDisplay(display)) return Result.no("Use 3-32 letters, numbers, spaces, - or ' for a name (no colours or tags).");
        if (!clear) for (Land other : data.lands.values()) {
            if (other == land) continue;
            if (other.name.equalsIgnoreCase(display) || (other.displayName != null && other.displayName.equalsIgnoreCase(display))) return Result.no("Another city already uses that name.");
        }
        if (!clear && land.displayName != null && land.displayName.equalsIgnoreCase(display)) return Result.no("That is already its name.");
        if (land.renamedAt != null && now - land.renamedAt < cooldownMillis)
            return Result.no("Renaming again is possible in " + ((cooldownMillis - (now - land.renamedAt) + 3_599_999L) / 3_600_000L) + " hours.");
        if (cost > 0) {
            if (economy == null) return Result.no(MONEY_OFF);
            if (land.balance < cost) return Result.no("The treasury needs " + Lots.money(cost) + " to rename the city.");
            Bank.record(land, now, actor, -cost, "Rename");
        }
        land.displayName = clear ? null : display;
        land.renamedAt = now;
        return Result.ok(clear ? land.name + " uses its plain name again." : Names.literal(land.name) + " is now called " + display + (cost > 0 ? " (cost " + Lots.money(cost) + ")." : "."));
    }
    public Optional<Land> landAt(ChunkPos chunk) { return Optional.ofNullable(data.lands.get(chunks.get(chunk.key()))); }
    public boolean has(Land land, UUID actor, Perm perm) {
        // a city in ruins runs nothing: no tax, spawn, claims, bank, invites... (deposit, leave and reclaim need no permission)
        return land != null && land.ruinedAt == 0 && roles.has(land.members.get(actor), perm);
    }
    private boolean outranks(Land land, UUID actor, UUID target) {
        int a = roles.rank(land.members.get(actor)), t = roles.rank(land.members.get(target));
        return a >= 0 && t > a;
    }

    // ---- realm zones: hard buffer and soft border around another realm's land (John 2026-11-17, "proxy nation") ----
    /** No claim within this many chunks of another realm's land unless its leader allows the city (0 = off). */
    public int realmBuffer;
    /** A new claim between the buffer and this many chunks gives that realm a border-claim right (0 = off). */
    public int realmBorder;
    public long borderRightMillis = 14L * 86_400_000L;
    /** True while the city is in a war: its home (the war core) can't be moved. */
    public java.util.function.Predicate<String> atWar = c -> false;

    private Map<Realm, Integer> realmDistances(Land claimer, ChunkPos chunk) {
        Map<Realm, Integer> out = new LinkedHashMap<>();
        if (realms == null || (realmBuffer <= 0 && realmBorder <= 0)) return out;
        Realm own = claimer == null ? null : realms.ofCity(claimer.name).orElse(null);
        int reach = Math.max(realmBuffer, realmBorder);
        for (Realm r : realms.list()) {
            if (r == own) continue;
            int best = Integer.MAX_VALUE;
            for (String cityKey : r.cities.keySet()) {
                Land l = data.lands.get(cityKey);
                if (l == null) continue;
                for (String k : l.chunks) {
                    ChunkPos c = ChunkPos.fromKey(k);
                    if (!c.world().equals(chunk.world())) continue;
                    best = Math.min(best, Math.max(Math.abs(c.x() - chunk.x()), Math.abs(c.z() - chunk.z())));
                }
            }
            if (best <= reach) out.put(r, best);
        }
        return out;
    }

    /** Refuses a claim inside another realm's hard buffer; fills border with the realms whose soft border it falls in. */
    private Result zoneCheck(String name, Land claimer, ChunkPos chunk, List<Realm> border) {
        for (var e : realmDistances(claimer, chunk).entrySet()) {
            Realm r = e.getKey();
            if (e.getValue() <= realmBuffer) {
                if (!data.realmAllow.contains(key(r.name) + "|" + key(name)))
                    return Result.no("Too close to the realm " + r.shown() + ": no claims within " + realmBuffer + " chunks of another realm's land unless its leader allows " + name + " (/c realm allow " + name + ").");
            } else if (e.getValue() <= realmBorder) border.add(r);
        }
        return null;
    }

    /** Records the border-claim rights for a new claim and returns the warning to show the claimer ("" when none). */
    private String borderRights(Land land, ChunkPos chunk, List<Realm> border, long now) {
        StringBuilder warn = new StringBuilder();
        for (Realm r : border) {
            if (!hasBorderRight(r.name, land.name, now)) {
                GovData.BorderRight b = new GovData.BorderRight();
                b.realm = key(r.name); b.city = key(land.name); b.chunk = chunk.key(); b.at = now;
                data.borderRights.add(b);
            }
            warn.append(" Warning: this claim is within ").append(realmBorder).append(" chunks of ").append(r.shown()).append(". Realm ").append(r.shown()).append(" can now declare war on you.");
        }
        return warn.toString();
    }

    /** True while this realm may declare war on the city because of a claim made near the realm (it lasts while the claim exists, at most borderRightMillis). */
    public boolean hasBorderRight(String realm, String city, long now) {
        return data.borderRights.stream().anyMatch(b -> b.realm.equals(key(realm)) && b.city.equals(key(city)) && now < b.at + borderRightMillis
                && landAt(ChunkPos.fromKey(b.chunk)).map(l -> key(l.name).equals(b.city)).orElse(false));
    }

    /** City names the realm holds a live border-claim right against. */
    public List<String> borderTargets(String realm, long now) {
        List<String> out = new ArrayList<>();
        for (GovData.BorderRight b : data.borderRights) {
            Land l = data.lands.get(b.city);
            if (l != null && b.realm.equals(key(realm)) && !out.contains(l.name) && hasBorderRight(realm, l.name, now)) out.add(l.name);
        }
        return out;
    }

    /** Blocks that two city centres (the spawn, else the middle of the first chunk) must be apart in the same world; 0 = off. */
    public double centreDistance;

    /** The first chunk that is not an outpost (the city's home), else just the first. */
    private static String home(Land l) {
        for (String k : l.chunks) if (!l.outposts.contains(k)) return k;
        return l.chunks.iterator().next();
    }

    private static boolean spawnAtHome(Land l) { return l.spawn != null && !l.outposts.contains(l.spawn.chunk().key()); }

    private static double[] centreOf(Land l) {
        if (spawnAtHome(l)) return new double[]{l.spawn.x(), l.spawn.z()};
        ChunkPos c = ChunkPos.fromKey(home(l));
        return new double[]{c.x() * 16 + 8, c.z() * 16 + 8};
    }

    private static String worldOf(Land l) { return spawnAtHome(l) ? l.spawn.world() : ChunkPos.fromKey(home(l)).world(); }

    private Result centreCheck(String world, double x, double z) { return centreCheck(world, x, z, null); }

    private Result centreCheck(String world, double x, double z, Land self) {
        if (centreDistance <= 0) return null;
        for (Land other : data.lands.values()) {
            if (other == self || other.chunks.isEmpty() || other.ruinedAt > 0 || !worldOf(other).equals(world)) continue;
            double[] c = centreOf(other);
            double d = Math.hypot(c[0] - x, c[1] - z);
            if (d < centreDistance) return Result.no("Too close to " + other.name + ": city centres must be at least " + (long) centreDistance + " blocks apart (this is " + (long) d + ").");
        }
        return null;
    }

    /** Ok when a centre of the given city (null = a new one) at this spot keeps the centre distance to every other city. */
    public Result centreFree(Land self, ChunkPos where, Spot spot) {
        return centreCheck(where.world(), spot != null ? spot.x() : where.x() * 16 + 8, spot != null ? spot.z() : where.z() * 16 + 8, self) == null ? Result.ok("") : centreCheck(where.world(), spot != null ? spot.x() : where.x() * 16 + 8, spot != null ? spot.z() : where.z() * 16 + 8, self);
    }

    public Result create(UUID actor, String name, ChunkPos chunk, long now) { return create(actor, name, chunk, null, now); }

    private Result create(UUID actor, String name, ChunkPos chunk, Spot centre, long now) {
        if (name == null || !name.matches("[A-Za-z0-9_]{3,24}")) return Result.no("Use 3-24 letters, numbers or underscores.");
        if (land(name).isPresent() || estate(name).isPresent()) return Result.no("That city name is taken.");
        if (landAt(chunk).isPresent()) return Result.no("This chunk is already claimed.");
        if (data.lands.values().stream().anyMatch(l -> actor.equals(l.owner))) return Result.no("You already own a city.");
        Land near = near(null, chunk);
        if (near != null) return Result.no("Too close to " + near.name + ": keep " + settings.minDistance() + " free chunks between cities.");
        Result far = centre != null ? centreCheck(chunk.world(), centre.x(), centre.z()) : centreCheck(chunk.world(), chunk.x() * 16 + 8, chunk.z() * 16 + 8);
        if (far != null) return far;
        List<Realm> border = new ArrayList<>();
        Result zone = zoneCheck(name, null, chunk, border);
        if (zone != null) return zone;
        Land land = new Land();
        land.name = name;
        land.owner = actor;
        land.created = now;
        land.flags.putAll(flagDefaults);
        land.members.put(actor, roles.top());
        land.chunks.add(chunk.key());
        data.lands.put(key(name), land);
        chunks.put(chunk.key(), key(name));
        return Result.ok("Created " + name + "." + borderRights(land, chunk, border, now));
    }

    public Result claim(UUID actor, ChunkPos chunk) {
        if (landAt(chunk).isPresent()) return Result.no("This chunk is already claimed.");
        int[][] offsets = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        String full = null;
        for (int[] offset : offsets) {
            Land land = landAt(new ChunkPos(chunk.world(), chunk.x() + offset[0], chunk.z() + offset[1])).orElse(null);
            if (!has(land, actor, Perm.CLAIM)) continue;
            if (land.chunks.size() >= limit(land)) { if (full == null) full = fullMessage(land); continue; }
            if (land.ruinedAt > 0) continue;
            if (land.balance < 0) return Result.no(land.name + " is in debt; pay it off with /c deposit before claiming.");
            Land near = near(land, chunk);
            if (near != null) return Result.no("Too close to " + near.name + ": keep " + settings.minDistance() + " free chunks between cities.");
            List<Realm> border = new ArrayList<>();
            Result zone = zoneCheck(land.name, land, chunk, border);
            if (zone != null) return zone;
            Result gate = govGate(land, actor, "claim " + chunk.key(), System.currentTimeMillis());
            if (!gate.ok()) return gate;
            land.chunks.add(chunk.key());
            chunks.put(chunk.key(), key(land.name));
            return Result.ok("Claimed for " + land.name + "." + borderRights(land, chunk, border, System.currentTimeMillis()));
        }
        return Result.no(full != null ? full : "Touch a city where you can claim and have chunks available.");
    }

    /** Why a land at its chunk cap cannot claim more: the settlement type's cap says how to grow. */
    private String fullMessage(Land land) {
        long cap = limit(land);
        if (settlements != null && settlements.chunkCap(land) != Long.MAX_VALUE && cap >= settlements.chunkCap(land)) {
            var type = settlements.typeOf(land);
            String next = type == Settlements.Type.CAMP ? "a village" : type == Settlements.Type.VILLAGE ? "a city" : null;
            if (next != null) return "A " + type.label() + " holds " + cap + " chunks. Upgrade to " + next + " (/c upgrade) for more.";
        }
        return land.name + " has no chunks left (" + cap + ").";
    }

    private int unclaimCap, foundingIpDays;
    /** Unclaims per day for members below owner (0 = no limit); days one IP may wait between founding cities (0 = no limit). */
    public void abuseLimits(int unclaimsPerDay, int cityPerIpDays) { unclaimCap = Math.max(0, unclaimsPerDay); foundingIpDays = Math.max(0, cityPerIpDays); }

    /** One city per IP per N days: ipHash is the hashed address, or null when unknown. */
    public Result foundingAllowed(String ipHash, long now) {
        if (foundingIpDays == 0 || ipHash == null) return Result.ok("");
        Long last = data.cityFoundedByIp.get(ipHash);
        if (last != null && now - last < foundingIpDays * 86_400_000L)
            return Result.no("A city was already founded from your connection recently. Wait " + ((foundingIpDays * 86_400_000L - (now - last) + 86_399_999L) / 86_400_000L) + " more days.");
        return Result.ok("");
    }
    public void foundedFrom(String ipHash, long now) { if (ipHash != null) data.cityFoundedByIp.put(ipHash, now); }

    public Result unclaim(UUID actor, ChunkPos chunk) { return unclaim(actor, chunk, System.currentTimeMillis()); }

    public Result unclaim(UUID actor, ChunkPos chunk, long now) {
        Land land = landAt(chunk).orElse(null);
        if (!has(land, actor, Perm.CLAIM)) return Result.no("You can't unclaim here.");
        if (unclaimCap > 0 && !actor.equals(land.owner)) {
            land.unclaims.removeIf(t -> now - t >= 86_400_000L);
            if (land.unclaims.size() >= unclaimCap) return Result.no("Members below owner may unclaim " + unclaimCap + " chunks per day; ask the owner.");
        }
        if (lockedPlot(land, chunk, actor)) return Result.no("You can't revoke this lot.");
        if (land.occupiedBy != null) return Result.no("An occupied city can't unclaim land. Free it with a revolt (/c war revolt).");
        if (atWar.test(land.name)) return Result.no("Not during a war.");
        if (estateAt(chunk).isPresent()) return Result.no("Remove this chunk from its estate first.");
        if ((land.spawn != null && land.spawn.chunk().equals(chunk)) || (realms != null && realms.spawnChunk(chunk))) return Result.no("Move the spawn before unclaiming this chunk.");
        if (land.chunks.size() == 1) return Result.no("Keep the last chunk, or delete the city.");
        if (unclaimCap > 0 && !actor.equals(land.owner)) land.unclaims.add(now);
        refundLot(land, chunk.key(), now);
        land.chunks.remove(chunk.key());
        land.plots.remove(chunk.key());
        land.paid.remove(chunk.key());
        land.lots.remove(chunk.key());
        land.outposts.remove(chunk.key());
        chunks.remove(chunk.key());
        return Result.ok("Chunk unclaimed.");
    }

    /** The city takes a bought lot back: the holder gets the price they paid, from the treasury (as much as it holds). */
    public void refundLot(Land land, String key, long now) {
        Double paid = land.paid.remove(key);
        UUID holder = land.plots.get(key);
        if (paid == null || holder == null || economy == null) return;
        double pay = Math.floor(Math.min(paid, Math.max(0, land.balance)) * 100) / 100;
        if (pay <= 0) return;
        try { economy.deposit(holder, pay); } catch (RuntimeException e) { return; }
        Bank.record(land, now, holder, -pay, "Lot refund");
    }

    private MoneyJournal journal;
    public void setJournal(MoneyJournal j) { journal = j; }
    public MoneyJournal journal() { return journal; }
    private volatile boolean moneyReady = true;
    /** False from enable until the money journal has been reconciled against the economy; deposits and withdrawals wait. */
    public boolean moneyReady() { return moneyReady; }
    public void moneyReady(boolean ready) { moneyReady = ready; }
    /** Write-ahead entry before an economy call; null when no journal is set. delta is the player's balance change. */
    public String opBegin(UUID player, double delta, String kind, String name, double playerBalance, long now) {
        return journal == null ? null : journal.begin(player, delta, kind, name, playerBalance, now);
    }
    /** The treasury change for this operation is now in memory (and goes to disk with the next save). */
    public void opApplied(String id) { if (id != null) data.markApplied(id); }
    /** The economy refused: nothing changed anywhere, drop the entry. */
    public void opAbort(String id) { if (id != null && journal != null) journal.commit(List.of(id)); }

    private Governments governments;
    public void setGovernments(Governments g) { governments = g; }
    public Governments governments() { return governments; }
    private Settlements settlements;
    public void setSettlements(Settlements s) { settlements = s; }
    public Settlements settlements() { return settlements; }
    public boolean lotsAllowed(Land land) { return (governments == null || governments.settled(land)) && (settlements == null || settlements.lots(land)); }
    public boolean depotAllowed(Land land) { return (governments == null || governments.settled(land)) && (settlements == null || settlements.depot(land)); }
    public int outpostCap(Land land) { return settlements == null ? settings.maxOutposts() : settlements.outpostCap(land); }

    /** Drops one chunk of the city whatever it is (outposts shrunk by a downgrade). */
    public void releaseChunk(Land land, String key) {
        land.chunks.remove(key); land.plots.remove(key); land.paid.remove(key); land.lots.remove(key); land.outposts.remove(key); land.friends.remove(key);
        chunks.remove(key);
    }
    /** Oligarchy gate (always ok elsewhere). */
    Result govGate(Land land, UUID actor, String decision, long now) { return governments == null ? Result.ok("") : governments.gate(land, actor, decision, now); }

    public long limit(Land land) {
        long bonus = realms == null ? 0 : realms.bonusChunks(land);
        long cap = settings.baseChunks() + (long) settings.chunksPerMember() * land.members.size() + bonus;
        if (settlements != null) cap = Math.min(cap + settlements.chunkBonus(land), settlements.chunkCap(land) == Long.MAX_VALUE ? Long.MAX_VALUE : settlements.chunkCap(land));
        return governments == null ? cap : Math.min(cap, governments.chunkCap(land));
    }

    /** A horde packs up: every chunk is released and the camp settles on one new chunk. */
    public void relocate(Land land, ChunkPos where, Spot spot) {
        for (String k : land.chunks) chunks.remove(k);
        land.chunks.clear(); land.plots.clear(); land.paid.clear(); land.lots.clear(); land.outposts.clear(); land.friends.clear();
        land.chunks.add(where.key());
        chunks.put(where.key(), key(land.name));
        land.spawn = spot;
    }

    public Result setBoard(UUID actor, String name, String text) {
        Land land = land(name).orElse(null);
        if (!has(land, actor, Perm.SETTINGS)) return Result.no("You can't set the board here.");
        if (text != null && text.length() > 200) return Result.no("The board holds at most 200 characters.");
        land.board = text == null || text.isBlank() ? null : text.trim();
        return Result.ok(land.board == null ? "Board cleared." : "Board set.");
    }

    /** A flip of neutrality is locked for a day so a city can't dodge a war by flipping at the last moment. */
    public Result setNeutral(UUID actor, String name, boolean on, long now) {
        Land land = land(name).orElse(null);
        if (!has(land, actor, Perm.SETTINGS)) return Result.no("You can't change neutrality here.");
        if (land.neutral == on) return Result.ok(land.name + " is already " + (on ? "neutral." : "not neutral."));
        if (on && realms != null && realms.ofCity(land.name).isPresent()) return Result.no("There are no neutral cities in a realm: " + land.name + " belongs to " + realms.ofCity(land.name).get().shown() + " and fights with it.");
        if (on && land.noNeutralUntil > now) return Result.no("A city that has just fought a war can be neutral again in " + ((land.noNeutralUntil - now + 3_599_999L) / 3_600_000L) + " hours.");
        if (land.neutralLock > now) return Result.no("Neutrality can change again in " + ((land.neutralLock - now + 3_599_999L) / 3_600_000L) + " hours.");
        land.neutral = on; land.neutralLock = now + 86_400_000L;
        return Result.ok(on ? land.name + " is neutral: it can't declare war or be declared on." : land.name + " is no longer neutral.");
    }
    public ClaimSettings claimSettings() { return settings; }

    /** Release chunks above the city's own cap, newest first (a realm bonus went away). Returns how many went. */
    public int trimToLimit(Land land) {
        int released = 0;
        while (land.chunks.size() > limit(land)) {
            if (unclaimNewest(land).isEmpty()) break;
            released++;
        }
        return released;
    }


    /** Another city with a chunk within minDistance of this chunk, or null. */
    public Land near(Land self, ChunkPos chunk) {
        int d = settings.minDistance();
        for (int dx = -d; dx <= d; dx++) for (int dz = -d; dz <= d; dz++) {
            Land other = landAt(new ChunkPos(chunk.world(), chunk.x() + dx, chunk.z() + dz)).orElse(null);
            if (other != null && other != self) return other;
        }
        return null;
    }

    /** /c outpost: claims this chunk for the city although it does not touch it (Towny outposts). */
    public Result outpost(UUID actor, String name, ChunkPos chunk, long now) {
        Land land = land(name).orElse(null);
        if (!has(land, actor, Perm.CLAIM)) return Result.no("You need the CLAIM permission for outposts.");
        if (land.ruinedAt > 0) return Result.no(land.name + " is in ruins.");
        if (landAt(chunk).isPresent()) return Result.no("This chunk is already claimed.");
        if (touchesLand(chunk, land)) return Result.no("This chunk touches " + land.name + "; use /c claim.");
        if (land.outposts.size() >= outpostCap(land)) return Result.no(land.name + " may have " + outpostCap(land) + " outposts as a " + (settlements == null ? "city" : settlements.typeOf(land).label()) + "; " + land.outposts.size() + " now.");
        if (land.chunks.size() >= limit(land)) return Result.no(land.name + " has no chunks left (" + limit(land) + ").");
        Land near = near(land, chunk);
        if (near != null) return Result.no("Too close to " + near.name + ": keep " + settings.minDistance() + " free chunks between cities.");
        List<Realm> border = new ArrayList<>();
        Result zone = zoneCheck(land.name, land, chunk, border);
        if (zone != null) return zone;
        if (land.balance < settings.outpostCost()) return Result.no("An outpost costs " + String.format(Locale.ROOT, "%.2f", settings.outpostCost())
                + " from the city treasury; " + land.name + " has " + String.format(Locale.ROOT, "%.2f", land.balance) + ".");
        if (settings.outpostCost() > 0) Bank.record(land, now, actor, -settings.outpostCost(), "Outpost");
        land.chunks.add(chunk.key());
        land.outposts.add(chunk.key());
        chunks.put(chunk.key(), key(land.name));
        return Result.ok("Outpost claimed for " + land.name + " (" + land.outposts.size() + " of " + outpostCap(land) + "). Claim around it with /c claim." + borderRights(land, chunk, border, now));
    }

    private static boolean touchesLand(ChunkPos chunk, Land land) {
        for (int[] o : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}})
            if (land.chunks.contains(new ChunkPos(chunk.world(), chunk.x() + o[0], chunk.z() + o[1]).key())) return true;
        return false;
    }

    private boolean lockedPlot(Land land, ChunkPos chunk, UUID actor) {
        UUID holder = land.plots.get(chunk.key());
        return holder != null && !holder.equals(actor) && guard.plotsLocked(land.name);
    }

    public Result invite(UUID actor, String name, UUID target, long now) {
        Land land = land(name).orElse(null);
        if (!has(land, actor, Perm.INVITE)) return Result.no("You can't invite members here.");
        if (land.ruinedAt > 0) return Result.no(land.name + " is in ruins; nobody can be invited until it is reclaimed.");
        if (land.banned.contains(target)) return Result.no("Unban that player first.");
        if (land.members.containsKey(target)) return Result.no("That player is already a member.");
        data.invites.put(key(name) + "|" + target, now + 86_400_000L);
        return Result.ok("Invited for 24 hours.");
    }

    public Result join(UUID actor, String name, long now) {
        Land land = land(name).orElse(null);
        String invite = key(name) + "|" + actor;
        if (land == null || data.invites.getOrDefault(invite, Long.MIN_VALUE) <= now) return Result.no("You need a valid invite.");
        if (land.ruinedAt > 0) return Result.no(land.name + " is in ruins.");
        if (land.banned.contains(actor)) return Result.no("You are banned from this city.");
        if (land.members.containsKey(actor)) return Result.no("You are already a member.");
        land.members.put(actor, roles.lowest());
        data.invites.remove(invite);
        return Result.ok("Joined " + land.name + ".");
    }

    public Result kick(UUID actor, String name, UUID target, long now) {
        Land land = land(name).orElse(null);
        if (!has(land, actor, Perm.KICK) || !outranks(land, actor, target)) return Result.no("You must have KICK and outrank that member.");
        if (guard.blockKick(land.name, target, now)) return Result.no("That member is protected during the election.");
        if (unpaidEstates(land, target)) return Result.no(MONEY_OFF);
        if (!removeMember(land, target, now)) return Result.no("Estate payout failed; membership retained.");
        return Result.ok("Member removed.");
    }

    public Result setRole(UUID actor, String name, UUID target, String role) {
        Land land = land(name).orElse(null);
        String canonical = roles.exists(role);
        if (!has(land, actor, Perm.SET_ROLES) || !outranks(land, actor, target)) return Result.no("You must have SET_ROLES and outrank that member.");
        if (canonical == null || roles.rank(canonical) <= roles.rank(land.members.get(actor))) return Result.no("Choose an existing role below yours.");
        land.members.put(target, canonical);
        return Result.ok("Role set to " + canonical + ".");
    }

    public Result givePlot(UUID actor, ChunkPos chunk, UUID target) {
        Land land = landAt(chunk).orElse(null);
        if (!has(land, actor, Perm.PLOTS)) return Result.no("You can't give lots here.");
        if (!land.members.containsKey(target)) return Result.no("The lot owner must be a member.");
        if (estateAt(chunk).isPresent()) return Result.no("Use estate commands here.");
        UUID previous = land.plots.get(chunk.key());
        if (previous != null && !previous.equals(target) && guard.plotsLocked(land.name)) return Result.no("The lot owner must give up this lot first.");
        if (previous != null && !previous.equals(target)) refundLot(land, chunk.key(), System.currentTimeMillis());
        land.plots.put(chunk.key(), target);
        land.paid.remove(chunk.key());
        Lot lot = land.lots.get(chunk.key());
        if (lot != null) { lot.price = -1; lot.rent = -1; Lots.released(land, chunk.key()); }
        return Result.ok("Lot assigned.");
    }

    public Result revokePlot(UUID actor, ChunkPos chunk) {
        Land land = landAt(chunk).orElse(null);
        if (land == null || !land.plots.containsKey(chunk.key())) return Result.no("There is no lot here.");
        if (estateAt(chunk).isPresent()) return Result.no("Use estate commands here.");
        boolean owner = actor.equals(land.plots.get(chunk.key()));
        if (!owner && (!has(land, actor, Perm.PLOTS) || guard.plotsLocked(land.name))) return Result.no("You can't revoke this lot.");
        Double owed = land.paid.get(chunk.key());
        if (!owner && owed != null && economy != null && land.balance + 0.0001 < owed) return Result.no("The treasury holds " + Lots.money(Math.max(0, land.balance)) + " but owes the holder " + Lots.money(owed) + " for this lot. Deposit first, then revoke.");
        if (!owner) refundLot(land, chunk.key(), System.currentTimeMillis()); // the city took it back
        land.plots.remove(chunk.key());
        Lots.released(land, chunk.key());
        return Result.ok("Lot revoked.");
    }

    /** The holder of a lot adds or removes a friend who may build and open containers there (max 10, valid while they hold the lot). */
    public Result lotFriend(UUID actor, ChunkPos chunk, UUID friend, boolean add) {
        Land land = landAt(chunk).orElse(null);
        if (land == null || !actor.equals(land.plots.get(chunk.key()))) return Result.no("Only the holder of a lot can manage its friends: stand on your lot.");
        Land.LotFriends f = land.friends.get(chunk.key());
        if (f == null || !actor.equals(f.holder)) { f = new Land.LotFriends(); f.holder = actor; land.friends.put(chunk.key(), f); }
        if (friend.equals(actor)) return Result.no("You hold the lot already.");
        if (!add) return f.ids.remove(friend) ? Result.ok("Friend removed.") : Result.no("That player is not a friend of this lot.");
        if (f.ids.size() >= 10 && !f.ids.contains(friend)) return Result.no("A lot can have at most 10 friends.");
        f.ids.add(friend);
        return Result.ok("Friend added: they can build and open containers on this lot.");
    }

    private boolean lotFriendOf(Land land, String key, UUID player) {
        Land.LotFriends f = land.friends.get(key);
        return f != null && f.ids.contains(player) && Objects.equals(f.holder, land.plots.get(key));
    }

    public long plotsOf(String name, UUID player) {
        return land(name).map(l -> l.plots.values().stream().filter(player::equals).count()).orElse(0L);
    }

    public boolean can(UUID player, ChunkPos chunk, Perm perm) {
        Land land = landAt(chunk).orElse(null);
        if (land == null) return true;
        if (land.ruinedAt > 0) return true; // ruins are open to everyone
        if (land.banned.contains(player)) return false;
        Estate estate = estateAt(chunk).orElse(null);
        if (estate != null && (perm == Perm.BUILD || perm == Perm.CONTAINERS))
            return estate.owner.equals(player) || estate.trusted.contains(player);
        UUID plot = land.plots.get(chunk.key());
        if (plot != null && (perm == Perm.BUILD || perm == Perm.CONTAINERS)) return plot.equals(player) || lotFriendOf(land, chunk.key(), player);
        if (plot != null && perm == Perm.INTERACT && (plot.equals(player) || lotFriendOf(land, chunk.key(), player))) return true;
        Lot lot = land.lots.get(chunk.key());
        if (lot != null && perm == Perm.INTERACT && "shop".equals(lot.type)) return true;
        if (realms != null && realms.allyPermission(player, land, perm, System.currentTimeMillis())) return true;
        if (!land.members.containsKey(player)) {
            if (perm == Perm.INTERACT) return can(chunk, "visitor-interact");
            if (perm == Perm.CONTAINERS) return can(chunk, "visitor-containers");
        }
        return has(land, player, perm);
    }

    public boolean sameClaim(ChunkPos a, ChunkPos b) {
        if (!Objects.equals(chunks.get(a.key()), chunks.get(b.key()))) return false;
        Land land = landAt(a).orElse(null);
        return land == null || (Objects.equals(estateAt(a).orElse(null), estateAt(b).orElse(null))
                && Objects.equals(land.plots.get(a.key()), land.plots.get(b.key())));
    }

    private boolean removeMember(Land land, UUID player, long now) {
        for (Estate estate : new ArrayList<>(land.estates.values()))
            if (estate.owner.equals(player) && !dissolve(land, estate, now)) return false;
        land.members.remove(player);
        land.taxStrikes.remove(player);
        releaseLots(land, player);
        data.votingSince.keySet().removeIf(k -> k.equalsIgnoreCase(GovData.key(land.name, player)));
        return true;
    }

    private static void releaseLots(Land land, UUID player) {
        for (String key : new ArrayList<>(land.plots.keySet()))
            if (player.equals(land.plots.get(key))) { land.plots.remove(key); Lots.released(land, key); }
    }

    public Result leave(UUID actor, String name) {
        return leave(actor, name, System.currentTimeMillis());
    }

    public Result leave(UUID actor, String name, long now) {
        Land land = land(name).orElse(null);
        if (land == null || !land.members.containsKey(actor)) return Result.no("You aren't a member here.");
        if (actor.equals(land.owner)) return Result.no("Hand over ownership or delete the city first.");
        if (unpaidEstates(land, actor)) return Result.no(MONEY_OFF);
        if (!removeMember(land, actor, now)) return Result.no("Estate payout failed; membership retained.");
        return Result.ok("Left " + land.name + ".");
    }

    public Result delete(UUID actor, String name, long now) {
        Land land = land(name).orElse(null);
        if (land == null || !actor.equals(land.owner)) return Result.no("Only the owner can delete this city.");
        if (guard.blockDelete(land.name)) return Result.no("You can't delete during an election.");
        return removeLand(land, false, now);
    }

    private Result removeLand(Land land, boolean admin, long now) {
        if (!admin && ((economy == null && land.balance > 0) || unpaidEstates(land, null)))
            return Result.no(MONEY_OFF);
        if (realms != null) {
            Result check = realms.checkDeletingCity(land, now, admin);
            if (!check.ok()) return check;
        }
        for (Estate estate : new ArrayList<>(land.estates.values()))
            if (!payEstate(land, estate, now)) return Result.no("Estate payout failed; city retained.");
        // Retain all claims and estates until every payout succeeds. Successful payments
        // are recorded immediately, so a later failure and retry cannot pay twice.
        double returned = 0;
        if (land.balance > 0) {
            double amount = MoneyAmounts.cents(land.balance);
            if (!MoneyAmounts.optional(amount)) return Result.no("Treasury payout failed; city retained.");
            if (economy == null) {
                LOGGER.warning("Dropped city treasury balance " + land.balance + " for " + land.name + ": no economy provider.");
                Bank.record(land, now, land.owner, -land.balance, "Balance dropped: no economy provider");
            } else {
                try { if (amount > 0) economy.deposit(land.owner, amount); }
                catch (RuntimeException failure) { return Result.no("Treasury payout failed; city retained."); }
                Bank.record(land, now, land.owner, -land.balance, "Owner payout");
                returned = amount;
            }
        }
        if (realms != null) {
            Result realmResult = realms.deletingCity(land, now, admin);
            if (!realmResult.ok()) return realmResult;
        }
        for (Estate estate : new ArrayList<>(land.estates.values())) dissolve(land, estate, now);
        String name = land.name;
        land.chunks.forEach(chunks::remove);
        data.lands.remove(key(name));
        String prefix = key(name) + "|";
        data.invites.keySet().removeIf(k -> k.startsWith(prefix));
        data.votingSince.keySet().removeIf(k -> key(k).startsWith(prefix));
        data.offices.keySet().removeIf(k -> key(k).startsWith(prefix));
        data.charters.keySet().removeIf(k -> k.equalsIgnoreCase(name));
        for (var it = data.depots.values().iterator(); it.hasNext();) {
            Depot d = it.next();
            if (!name.equalsIgnoreCase(d.city)) continue;
            for (Depot.Entry e : d.entries) data.depotNotices.put(e.supplier(), name + " was deleted, so its depot is closed. Your items stay in the chest at " + d.key + "; take them back from there.");
            it.remove();
        }
        if (!admin) data.elections.values().removeIf(e -> e.land.equalsIgnoreCase(name));
        return Result.ok("Deleted " + land.name + "." + (returned > 0 ? " " + String.format(Locale.ROOT, "%.2f", returned) + " returned to the owner." : ""));
    }

    public Result transfer(UUID actor, String name, UUID target, long now) {
        Land land = land(name).orElse(null);
        if (land == null || !actor.equals(land.owner)) return Result.no("Only the owner can hand over this city.");
        if (!land.members.containsKey(target)) return Result.no("The new owner must be a member.");
        if (guard.blockTransfer(land.name)) return Result.no("Ownership can't change during an election.");
        if (data.lands.values().stream().anyMatch(l -> l != land && target.equals(l.owner))) return Result.no("That player already owns a city.");
        changeOwner(land, target);
        return Result.ok("Ownership transferred.");
    }

    public void changeOwner(Land land, UUID target) {
        if (target.equals(land.owner)) return;
        land.members.put(land.owner, roles.belowTop());
        land.owner = target;
        land.members.put(target, roles.top());
    }

    public Result create(UUID actor, String name, Spot spot, long now) {
        Result result = create(actor, name, spot.chunk(), spot, now);
        if (result.ok()) land(name).orElseThrow().spawn = spot;
        return result;
    }

    public Result setSpawn(UUID actor, String name, Spot spot) {
        Land land = land(name).orElse(null);
        if (!has(land, actor, Perm.SETTINGS)) return Result.no("You can't set the spawn here.");
        if (landAt(spot.chunk()).orElse(null) != land) return Result.no("Stand inside this city.");
        if (atWar.test(land.name)) return Result.no("Not during a war.");
        if (land.outposts.contains(spot.chunk().key())) return Result.no("The spawn can't be in an outpost; set it at home.");
        Result far = centreCheck(spot.world(), spot.x(), spot.z(), land);
        if (far != null) return far;
        land.spawn = spot;
        return Result.ok("Spawn set.");
    }

    public Result spawn(UUID actor, String name) {
        Estate estate = estate(name).orElse(null);
        Land land = placeCity(name);
        if (land != null && realms != null && realms.ofCity(land.name).map(r -> realms.enemy(actor, r, System.currentTimeMillis())).orElse(false))
            return Result.no("Enemies cannot use this spawn.");
        boolean friendly = land != null && realms != null && realms.ofCity(land.name).map(r -> realms.friendly(actor, r, System.currentTimeMillis())).orElse(false);
        if (estate != null) {
            if (land.banned.contains(actor)) return Result.no("You are banned from this city.");
            return estate.spawn != null && (friendly || land.members.containsKey(actor) || land.flags.getOrDefault("public", false) || estate.flags.getOrDefault("public", false))
                    ? Result.ok("Travelling to " + estate.name + ".") : Result.no("This spawn is for members.");
        }
        if (land == null || land.spawn == null) return Result.no("This city has no spawn yet.");
        if (land.banned.contains(actor)) return Result.no("You are banned from this city.");
        if (!friendly && !land.members.containsKey(actor) && !land.flags.getOrDefault("public", false)) return Result.no("This spawn is for members.");
        return Result.ok("Travelling to " + land.name + ".");
    }

    public boolean can(ChunkPos chunk, String flag) {
        if (!flagDefaults.containsKey(flag)) return false;
        Land land = landAt(chunk).orElse(null);
        if (land != null && flag.equals("pvp") && lotType(chunk).equals("arena")) return true;
        if (land != null && land.ruinedAt > 0) return !flag.equals("public");
        return land == null || land.flags.getOrDefault(flag, flagDefaults.get(flag));
    }

    public Result flag(UUID actor, String name, String flag, boolean enabled) {
        Land land = land(name).orElse(null);
        if (!has(land, actor, Perm.SETTINGS)) return Result.no("You can't change flags here.");
        if (!flagDefaults.containsKey(flag)) return Result.no("Unknown flag.");
        land.flags.put(flag, enabled);
        return Result.ok(flag + " is " + (enabled ? "on." : "off."));
    }

    /** The lot type at a chunk ("default" outside lots with a type). */
    public String lotType(ChunkPos chunk) {
        Land land = landAt(chunk).orElse(null);
        Lot lot = land == null ? null : land.lots.get(chunk.key());
        return lot == null ? "default" : lot.type;
    }

    public boolean touches(UUID actor, ChunkPos chunk) {
        int[][] offsets = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        for (int[] offset : offsets) {
            Land land = landAt(new ChunkPos(chunk.world(), chunk.x() + offset[0], chunk.z() + offset[1])).orElse(null);
            if (has(land, actor, Perm.CLAIM)) return true;
        }
        return false;
    }

    public Result claimAt(UUID actor, ChunkPos from, ChunkPos target) {
        if (!from.world().equals(target.world()) || Math.abs((long) from.x() - target.x()) > 8
                || Math.abs((long) from.z() - target.z()) > 8) return Result.no("Move within 8 chunks first.");
        return claim(actor, target);
    }

    public Result tax(UUID actor, String name, double amount, double maximum) {
        Land land = land(name).orElse(null);
        if (!has(land, actor, Perm.SETTINGS)) return Result.no("You can't set taxes here.");
        if (governments != null) maximum *= governments.taxCapMult(land);
        if (settlements != null) maximum *= settlements.taxCapMult(land);
        if (!MoneyAmounts.optional(amount) || amount > maximum) return Result.no(MoneyAmounts.HELP + " Use 0 to disable tax; maximum " + maximum + ".");
        Result gate = govGate(land, actor, "tax " + amount, System.currentTimeMillis());
        if (!gate.ok()) return gate;
        land.tax = amount;
        if (amount == 0) land.taxStrikes.clear();
        return Result.ok("Daily member tax set to " + amount + ".");
    }

    public Result ban(UUID actor, String name, UUID target, long now) {
        Land land = land(name).orElse(null);
        if (!has(land, actor, Perm.BAN)) return Result.no("You can't ban players here.");
        if (target.equals(land.owner)) return Result.no("The owner can't be banned.");
        if (land.members.containsKey(target)) {
            if (!outranks(land, actor, target)) return Result.no("You must outrank that member.");
            if (guard.blockKick(land.name, target, now)) return Result.no("That member is protected during the election.");
            if (unpaidEstates(land, target)) return Result.no(MONEY_OFF);
            if (!removeMember(land, target, now)) return Result.no("Estate payout failed; membership retained.");
        }
        land.banned.add(target);
        releaseLots(land, target);
        land.estates.values().forEach(estate -> estate.trusted.remove(target));
        data.invites.remove(key(name) + "|" + target);
        return Result.ok("Player banned.");
    }

    public Result unban(UUID actor, String name, UUID target) {
        Land land = land(name).orElse(null);
        if (!has(land, actor, Perm.BAN)) return Result.no("You can't unban players here.");
        land.banned.remove(target);
        return Result.ok("Player unbanned.");
    }

    public Result adminDelete(String name) {
        return adminDelete(name, System.currentTimeMillis());
    }

    public Result adminDelete(String name, long now) {
        Land land = land(name).orElse(null);
        if (land == null) return Result.no("No such city.");
        Result result = removeLand(land, true, now);
        if (result.ok()) for (Election election : data.openElections(land.name)) election.state = Election.State.VOIDED;
        return result;
    }

    public List<Land> list() {
        return data.lands.values().stream().sorted(Comparator.<Land>comparingInt(l -> l.members.size()).reversed()
                .thenComparing(l -> l.name, String.CASE_INSENSITIVE_ORDER)).toList();
    }

    public Optional<ChunkPos> unclaimNewest(Land land) {
        if (land.chunks.size() <= 1) return Optional.empty();
        List<String> newest = new ArrayList<>(land.chunks);
        Collections.reverse(newest);
        for (String key : newest) {
            ChunkPos chunk = ChunkPos.fromKey(key);
            if (estateAt(chunk).isPresent() || lockedPlot(land, chunk, null) || land.plots.containsKey(key)) /* a lot someone holds (bought) is never conquered */ continue;
            if ((land.spawn != null && land.spawn.chunk().equals(chunk)) || (realms != null && realms.spawnChunk(chunk))) continue;
            refundLot(land, key, System.currentTimeMillis());
            land.chunks.remove(key);
            land.plots.remove(key);
            land.paid.remove(key);
            land.lots.remove(key);
            land.outposts.remove(key);
            chunks.remove(key);
            return Optional.of(chunk);
        }
        return Optional.empty();
    }

    public List<String> landsOf(UUID player) {
        return data.lands.values().stream().filter(l -> l.members.containsKey(player)).map(l -> l.name)
                .sorted(String.CASE_INSENSITIVE_ORDER).toList();
    }

    public Optional<Estate> estate(String name) {
        if (name == null) return Optional.empty();
        return data.lands.values().stream().map(l -> l.estates.get(key(name))).filter(Objects::nonNull).findFirst();
    }
    public Optional<Estate> estateAt(ChunkPos chunk) {
        return landAt(chunk).stream().flatMap(l -> l.estates.values().stream()).filter(e -> e.chunks.contains(chunk.key())).findFirst();
    }
    public Land placeCity(String name) {
        Land city = land(name).orElse(null);
        if (city != null) return city;
        return data.lands.values().stream().filter(l -> l.estates.containsKey(key(name))).findFirst().orElse(null);
    }
    public Spot placeSpawn(String name) {
        Estate estate = estate(name).orElse(null);
        Land city = placeCity(name);
        return estate != null ? estate.spawn : city == null ? null : city.spawn;
    }
    public double placeFee(String name) {
        Estate estate = estate(name).orElse(null);
        Land city = placeCity(name);
        return estate != null ? estate.spawnFee : city == null ? 0 : city.spawnFee;
    }
    public Result createEstate(UUID actor, String name, UUID owner, Spot spot, long now) {
        Land city = landAt(spot.chunk()).orElse(null);
        if (!has(city, actor, Perm.PLOTS) || !has(city, actor, Perm.SETTINGS)) return Result.no("You need lot-management and settings permission here.");
        if (!lotsAllowed(city)) return Result.no(city.name + " is too small (or a horde): no estates.");
        if (name == null || !name.matches("[A-Za-z0-9_]{3,24}")) return Result.no("Use 3-24 letters, numbers or underscores.");
        if (land(name).isPresent() || estate(name).isPresent()) return Result.no("That place name is taken.");
        if (!city.members.containsKey(owner)) return Result.no("The estate owner must be a city member.");
        if (city.plots.containsKey(spot.chunk().key()) || estateAt(spot.chunk()).isPresent()) return Result.no("This chunk already has a lot or estate.");
        Estate estate = new Estate();
        estate.name = name; estate.owner = owner; estate.spawn = spot; estate.created = now;
        estate.chunks.add(spot.chunk().key()); estate.flags.put("public", false);
        city.estates.put(key(name), estate); city.plots.put(spot.chunk().key(), owner);
        return Result.ok("Created estate " + name + ".");
    }
    private boolean estateManager(UUID actor, Land city, Estate estate) {
        return estate != null && (estate.owner.equals(actor) || has(city, actor, Perm.PLOTS));
    }
    private boolean estateOwner(UUID actor, Estate estate) { return estate != null && estate.owner.equals(actor); }
    public Result claimEstate(UUID actor, String name, ChunkPos chunk) {
        Estate estate = estate(name).orElse(null); Land city = placeCity(name);
        if (!estateManager(actor, city, estate)) return Result.no("Only the estate owner or city lot managers can claim.");
        if (landAt(chunk).orElse(null) != city) return Result.no("Claim inside the parent city.");
        if (city.plots.containsKey(chunk.key()) || estateAt(chunk).isPresent()) return Result.no("This chunk already has a lot or estate.");
        boolean touches = false;
        for (int[] d : new int[][]{{1,0},{-1,0},{0,1},{0,-1}})
            if (estate.chunks.contains(new ChunkPos(chunk.world(), chunk.x()+d[0], chunk.z()+d[1]).key())) touches = true;
        if (!touches) return Result.no("Touch the estate first.");
        estate.chunks.add(chunk.key()); city.plots.put(chunk.key(), estate.owner);
        return Result.ok("Estate chunk added.");
    }
    public Result unclaimEstate(UUID actor, String name, ChunkPos chunk) {
        Estate estate = estate(name).orElse(null); Land city = placeCity(name);
        if (!estateManager(actor, city, estate) || (!estateOwner(actor, estate) && guard.plotsLocked(city.name)))
            return Result.no("Only the estate owner can give up chunks under a charter.");
        if (!estate.chunks.contains(chunk.key())) return Result.no("Stand inside this estate.");
        if (estate.chunks.size() == 1) return Result.no("Keep the last chunk, or delete the estate.");
        if (estate.spawn != null && estate.spawn.chunk().equals(chunk)) return Result.no("Move the estate spawn first.");
        if (lockedPlot(city, chunk, actor)) return Result.no("You can't revoke this lot.");
        estate.chunks.remove(chunk.key()); city.plots.remove(chunk.key());
        return Result.ok("Estate chunk returned to the city.");
    }
    public Result deleteEstate(UUID actor, String name) {
        return deleteEstate(actor, name, System.currentTimeMillis());
    }

    public Result deleteEstate(UUID actor, String name, long now) {
        Estate estate = estate(name).orElse(null); Land city = placeCity(name);
        if (!estateManager(actor, city, estate) || (!estateOwner(actor, estate) && guard.plotsLocked(city.name)))
            return Result.no("You cannot delete this estate.");
        if (economy == null && estate.balance > 0) return Result.no(MONEY_OFF);
        return dissolve(city, estate, now) ? Result.ok("Estate returned to the city.") : Result.no("Estate payout failed; estate retained.");
    }
    private boolean dissolve(Land city, Estate estate, long now) {
        if (!payEstate(city, estate, now)) return false;
        estate.chunks.forEach(city.plots::remove); city.estates.remove(key(estate.name));
        return true;
    }

    private boolean payEstate(Land city, Estate estate, long now) {
        if (estate.balance > 0) {
            if (economy == null) {
                LOGGER.warning("Dropped estate treasury balance " + estate.balance + " for " + estate.name
                        + " in city " + city.name + ": no economy provider.");
                Bank.record(estate, now, estate.owner, -estate.balance, "Balance dropped: no economy provider");
            } else {
                double amount = MoneyAmounts.cents(estate.balance);
                if (!MoneyAmounts.optional(amount)) return false;
                try { if (amount > 0) economy.deposit(estate.owner, amount); }
                catch (RuntimeException failure) { return false; }
                Bank.record(estate, now, estate.owner, -estate.balance, "Owner payout");
            }
        }
        return true;
    }
    public Result giveEstate(UUID actor, String name, UUID target) {
        Estate estate = estate(name).orElse(null); Land city = placeCity(name);
        if (!estateOwner(actor, estate)) return Result.no("Only the estate owner can transfer it.");
        if (!city.members.containsKey(target)) return Result.no("The new owner must be a city member.");
        estate.owner = target; estate.chunks.forEach(c -> city.plots.put(c, target));
        return Result.ok("Estate transferred.");
    }
    public Result trustEstate(UUID actor, String name, UUID target, boolean trusted) {
        Estate estate = estate(name).orElse(null);
        if (!estateOwner(actor, estate)) return Result.no("Only the estate owner can change trust.");
        if (trusted) estate.trusted.add(target); else estate.trusted.remove(target);
        return Result.ok(trusted ? "Player trusted." : "Trust removed.");
    }
    public Result publicEstate(UUID actor, String name, boolean enabled) {
        Estate estate = estate(name).orElse(null);
        if (!estateOwner(actor, estate)) return Result.no("Only the estate owner can change flags.");
        estate.flags.put("public", enabled); return Result.ok("Public spawn " + (enabled ? "on." : "off."));
    }
    public Result setEstateSpawn(UUID actor, String name, Spot spot) {
        Estate estate = estate(name).orElse(null);
        if (!estateOwner(actor, estate)) return Result.no("Only the estate owner can set its spawn.");
        if (!estate.chunks.contains(spot.chunk().key())) return Result.no("Stand inside the estate.");
        estate.spawn = spot; return Result.ok("Estate spawn set.");
    }
    public Result fee(UUID actor, String name, double amount, double maximum) {
        Estate estate = estate(name).orElse(null); Land city = placeCity(name);
        if (estate != null ? !estateOwner(actor, estate) : !has(city, actor, Perm.SETTINGS)) return Result.no("You cannot set this fee.");
        if (!MoneyAmounts.optional(amount) || !Double.isFinite(maximum) || amount > maximum) return Result.no(MoneyAmounts.HELP + " Use 0 to disable fee; maximum " + maximum + ".");
        if (estate != null) estate.spawnFee = amount; else city.spawnFee = amount;
        return Result.ok("Spawn fee set to " + amount + ".");
    }
    /** Run once at the end of warm-up on the server thread. Failed teleports refund the reservation. */
    public Result arrive(UUID actor, String name, long now, java.util.function.BooleanSupplier teleport) {
        Result access = spawn(actor, name); if (!access.ok()) return access;
        Land city = placeCity(name); Estate estate = estate(name).orElse(null);
        boolean friendly = realms != null && realms.ofCity(city.name).map(r -> realms.friendly(actor, r, now)).orElse(false);
        double fee = economy == null || city.members.containsKey(actor) || friendly ? 0 : placeFee(name);
        double balance = estate == null ? city.balance : estate.balance;
        return Arrival.transfer(economy, actor, fee, balance, teleport, amount -> {
            if (estate == null) Bank.record(city, now, actor, amount, "Spawn fee");
            else Bank.record(estate, now, actor, amount, "Spawn fee");
        }, amount -> data.pendingRefunds.merge(actor, amount, Double::sum));
    }
}
