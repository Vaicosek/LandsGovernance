package dev.abex.gov.core;

import java.util.*;
import java.util.function.Predicate;

/**
 * Special buildings (John 2026-11-17): a scanned box inside a city's claims that holds the blocks its type needs. Valid buildings give
 * development points (a repeat of the same type gives half, then a quarter), some give a fee bonus, a Town Hall unlocks level 3+.
 * Our own code and config; Civs-style region requirements are the idea only.
 */
public final class Buildings {
    /** One building type from config (buildings.types.<id>). */
    public static final class Type {
        public String id, name;
        public boolean enabled = true;
        public double points = 10;
        /** Alternatives: the building is valid when ALL entries of ANY one map are met. A key is a material, "A|B" for either, "*_BED" for a suffix. "$NAME" keys are measured by the scanner. */
        public List<Map<String, Integer>> require = new ArrayList<>();
        /** true = the scan is the enclosed, roofed room around the player; false = a box of `radius` around the player. */
        public boolean room = true;
        public int radius = 12;
        /** Multiplier on the city's shop sale fee while a valid one stands (1 = none). */
        public double shopFeeMult = 1;
        /** Multiplier on the depot fee (1 = none). */
        public double depotFeeMult = 1;
        /** Counts as a market for the trade capital, and lists on the web page as the city's market. */
        public boolean market;
        public boolean citizenMarket;
        public boolean needsWater;
        public int minHeight;
    }

    public static final class Rules {
        public Map<String, Type> types = new LinkedHashMap<>();
        public int maxVolume = 6000;
        /** Points factor for the 1st, 2nd, 3rd+ valid building of the same type. */
        public double[] repeat = {1, 0.5, 0.25};
        /** Level 3 and up need one valid building of this type (null = none needed). */
        public String levelThreeNeeds = "town_hall";
    }

    public final Rules rules;
    private final GovData data;
    private final LandBook book;
    /** Whether the city is in an open war (no registering or moving then). */
    public Predicate<Land> inWar = l -> false;

    public Buildings(GovData data, LandBook book, Rules rules) { this.data = data; this.book = book; this.rules = rules; }

    // ----- requirements -----

    static boolean matches(String token, String material) {
        for (String alt : token.split("\\|")) {
            alt = alt.trim();
            if (alt.startsWith("*") ? material.endsWith(alt.substring(1)) : alt.equalsIgnoreCase(material)) return true;
        }
        return false;
    }

    static int count(String token, Map<String, Integer> counts) {
        if (token.startsWith("$")) return counts.getOrDefault(token, 0);
        int n = 0;
        for (var e : counts.entrySet()) if (matches(token, e.getKey())) n += e.getValue();
        return n;
    }

    /** null when the counts satisfy the type; else what is missing from the closest alternative. */
    public static String missing(Type t, Map<String, Integer> counts, int height) {
        if (t.minHeight > 0 && height < t.minHeight) return "it must be at least " + t.minHeight + " blocks tall (it is " + height + ")";
        if (t.require.isEmpty()) return null;
        String best = null; int bestCount = Integer.MAX_VALUE;
        for (Map<String, Integer> alt : t.require) {
            List<String> lacks = new ArrayList<>();
            for (var e : alt.entrySet()) {
                int have = count(e.getKey(), counts);
                if (have < e.getValue()) lacks.add(e.getValue() - have + " more " + pretty(e.getKey()));
            }
            if (lacks.isEmpty()) return null;
            if (lacks.size() < bestCount) { bestCount = lacks.size(); best = String.join(", ", lacks); }
        }
        return "it needs " + best;
    }

    public static String pretty(String token) {
        return token.replace("$", "").replace("*_", "").replace('_', ' ').replace("|", " or ").toLowerCase(Locale.ROOT);
    }

    // ----- registry -----

    public List<Building> list(Land city) { return city.buildings; }

    public Type type(String id) { return id == null ? null : rules.types.get(id.toLowerCase(Locale.ROOT)); }

    private int sequence = 0;

    /** Registers the scanned box as a building of this type. counts = materials (and "$" measures) found in it by the scanner. */
    public Result register(Land city, UUID owner, String typeId, Building box, Map<String, Integer> counts, int height, long now) {
        Type t = type(typeId);
        if (t == null || !t.enabled) return Result.no("There is no building type called " + typeId + ". Types: " + enabledTypes() + ".");
        if (inWar.test(city)) return Result.no(city.name + " is at war: buildings can't be registered or moved until it ends.");
        if (city.ruinedAt > 0) return Result.no(city.name + " is in ruins.");
        for (Building o : city.buildings)
            if (o.overlaps(box)) return Result.no("This overlaps your " + nameOf(o) + ". Buildings can't overlap.");
        for (Land other : book.list())
            if (other != city) for (Building o : other.buildings) if (o.overlaps(box)) return Result.no("This overlaps a building of " + other.name + ".");
        String lack = missing(t, withShops(box, counts), height);
        if (lack != null) return Result.no(t.name + ": " + lack + ".");
        box.id = "b" + (data.nextBuildingId++);
        box.type = t.id; box.owner = owner; box.created = now; box.broken = false; box.missing = null;
        city.buildings.add(box);
        return Result.ok(t.name + " registered: " + Math.round(pointsOf(city, box)) + " development points.");
    }

    /** Re-checks one building against fresh counts: marks it broken or valid again. Returns a message when its state changed. */
    public Optional<String> recheck(Land city, Building b, Map<String, Integer> counts, int height) {
        Type t = type(b.type);
        if (t == null) return Optional.empty();
        String lack = missing(t, withShops(b, counts), height);
        boolean was = b.broken;
        b.broken = lack != null; b.missing = lack;
        if (b.broken && !was) return Optional.of("Your " + t.name + " in " + city.name + " is broken: " + lack + ". Its points stop until you fix it and run /c building check.");
        if (!b.broken && was) return Optional.of("Your " + t.name + " in " + city.name + " works again.");
        return Optional.empty();
    }

    public Result remove(Land city, String id) {
        if (inWar.test(city)) return Result.no(city.name + " is at war: buildings can't be changed until it ends.");
        boolean gone = city.buildings.removeIf(b -> b.id.equalsIgnoreCase(id));
        return gone ? Result.ok("Building removed.") : Result.no("No building with that id.");
    }

    /** Adds "$CITIZEN_SHOPS": shop owners with a V Cities shop inside the box (a citizen market needs 4 different ones). */
    private Map<String, Integer> withShops(Building box, Map<String, Integer> counts) {
        Map<String, Integer> out = new HashMap<>(counts);
        out.put("$CITIZEN_SHOPS", citizenShops(box).size());
        return out;
    }

    public Set<UUID> citizenShops(Building box) {
        Set<UUID> owners = new HashSet<>();
        for (Shop s : data.shops.values()) {
            if (s.owner == null || s.key == null) continue;
            String[] p = s.key.split(":");
            if (p.length < 4) continue;
            try { if (box.contains(p[0], Integer.parseInt(p[1]), Integer.parseInt(p[2]), Integer.parseInt(p[3]))) owners.add(s.owner); }
            catch (NumberFormatException ignored) { }
        }
        return owners;
    }

    public String enabledTypes() {
        List<String> names = new ArrayList<>();
        for (Type t : rules.types.values()) if (t.enabled) names.add(t.id);
        return String.join(", ", names);
    }

    public String summary(Land city) {
        long broken = city.buildings.stream().filter(b -> b.broken).count();
        return city.buildings.size() + " buildings, " + Math.round(points(city)) + " development points" + (broken > 0 ? ", " + broken + " broken" : "") + ".";
    }

    public String nameOf(Building b) { Type t = type(b.type); return t == null ? b.type : t.name; }

    // ----- points and bonuses -----

    /** Position of a building among the valid buildings of its type (0 = first), oldest first. */
    private int rank(Land city, Building b) {
        int n = 0;
        for (Building o : city.buildings) {
            if (o == b) return n;
            if (!o.broken && o.type.equals(b.type)) n++;
        }
        return n;
    }

    public double pointsOf(Land city, Building b) {
        Type t = type(b.type);
        if (t == null || b.broken || !t.enabled) return 0;
        int r = rank(city, b);
        return t.points * rules.repeat[Math.min(r, rules.repeat.length - 1)];
    }

    public double points(Land city) {
        double sum = 0;
        for (Building b : city.buildings) sum += pointsOf(city, b);
        return sum;
    }

    public boolean has(Land city, String typeId) {
        return city.buildings.stream().anyMatch(b -> !b.broken && b.type.equals(typeId));
    }

    /** Highest development level the buildings allow: 5, or 2 without the Town Hall. */
    public int levelCap(Land city) {
        return rules.levelThreeNeeds == null || has(city, rules.levelThreeNeeds) ? 5 : 2;
    }

    /** The lowest shop-sale-fee multiplier among the city's valid buildings (1 = no bonus). */
    public double shopFeeMult(Land city) {
        double m = 1;
        for (Building b : city.buildings) { Type t = type(b.type); if (t != null && !b.broken) m = Math.min(m, t.shopFeeMult); }
        return m;
    }

    public double depotFeeMult(Land city) {
        double m = 1;
        for (Building b : city.buildings) { Type t = type(b.type); if (t != null && !b.broken) m = Math.min(m, t.depotFeeMult); }
        return m;
    }

    public Optional<Building> citizenMarketOf(Land city) {
        return city.buildings.stream().filter(b -> { Type t = type(b.type); return t != null && t.citizenMarket && !b.broken; }).findFirst();
    }

    /** The building (of any city) whose box contains this block, or empty. */
    public Optional<Map.Entry<Land, Building>> at(String world, int x, int y, int z) {
        for (Land l : book.list()) for (Building b : l.buildings) if (b.contains(world, x, y, z)) return Optional.of(Map.entry(l, b));
        return Optional.empty();
    }

    // ----- trade capital: the biggest market on the server -----

    /** How many days of samples the average uses, how many cities are trade capitals, and how many shops of one owner count. */
    public int sampleDays = 7, tradeCapitalTop = 1, perOwnerCap = 3;
    /** Whether a shop owner counts for the market size (set from vetting: enough playtime, so fresh alt accounts don't prop a market up). */
    public java.util.function.Predicate<UUID> shopOwnerOk = u -> true;
    public long activeMillis = 7 * 86_400_000L;

    /** Active shops (stocked in the last 7 days) of the city's members, or of the city, standing inside its working Market and Citizen market buildings; at most perOwnerCap per owner. */
    public int activeShops(Land city, long now) {
        Set<String> seen = new HashSet<>();
        Map<String, Integer> perOwner = new HashMap<>();
        for (Building b : city.buildings) {
            Type t = type(b.type);
            if (t == null || !t.market || b.broken || !t.enabled) continue;
            for (Shop s : data.shops.values()) {
                if (s.key == null || s.item == null || now - s.stockedAt > activeMillis || s.stockedAt <= 0) continue;
                boolean cityShop = s.city != null && s.city.equalsIgnoreCase(city.name);
                if (!cityShop && (s.owner == null || !city.members.containsKey(s.owner) || !shopOwnerOk.test(s.owner))) continue;
                String[] p = s.key.split(":");
                if (p.length < 4) continue;
                try { if (!b.contains(p[0], Integer.parseInt(p[1]), Integer.parseInt(p[2]), Integer.parseInt(p[3]))) continue; } catch (NumberFormatException e) { continue; }
                if (!seen.add(s.key)) continue;
                String who = cityShop ? "city:" + city.name : s.owner.toString();
                if (perOwner.merge(who, 1, Integer::sum) > perOwnerCap) { seen.remove(s.key); }
            }
        }
        return seen.size();
    }

    /** Once a day: adds today's active-shop count for every city, keeps the last sampleDays, and recomputes the trade capitals from the averages. */
    public boolean sampleDaily(long now) {
        long day = Math.floorDiv(now, 86_400_000L);
        if (day == data.marketSampledDay) return false;
        data.marketSampledDay = day;
        for (Land l : book.list()) {
            List<Integer> list = data.marketSamples.computeIfAbsent(l.name.toLowerCase(Locale.ROOT), k -> new ArrayList<>());
            list.add(activeShops(l, now));
            while (list.size() > sampleDays) list.remove(0);
        }
        data.marketSamples.keySet().removeIf(k -> book.land(k).isEmpty());
        recomputeTradeCapitals();
        return true;
    }

    public double marketAverage(Land city) {
        List<Integer> l = data.marketSamples.get(city.name.toLowerCase(Locale.ROOT));
        if (l == null || l.isEmpty()) return 0;
        return l.stream().mapToInt(Integer::intValue).sum() / (double) l.size();
    }

    private void recomputeTradeCapitals() {
        List<Land> ranked = new ArrayList<>(book.list());
        ranked.removeIf(l -> marketAverage(l) <= 0 || l.ruinedAt > 0);
        ranked.sort(Comparator.comparingDouble((Land l) -> -marketAverage(l)).thenComparing(l -> l.name.toLowerCase(Locale.ROOT)));
        data.tradeCapitals.clear();
        for (int i = 0; i < Math.min(tradeCapitalTop, ranked.size()); i++) data.tradeCapitals.add(ranked.get(i).name.toLowerCase(Locale.ROOT));
    }

    public boolean isTradeCapital(Land city) { return data.tradeCapitals.contains(city.name.toLowerCase(Locale.ROOT)); }

    /** Material names any enabled type could need, for a quick filter on block breaks. */
    public boolean relevant(String material) {
        for (Type t : rules.types.values()) {
            if (!t.enabled) continue;
            for (Map<String, Integer> alt : t.require) for (String token : alt.keySet()) if (!token.startsWith("$") && matches(token, material)) return true;
        }
        return false;
    }

    /** Harbor boats: seconds a player must wait before asking for another one (0 = ready). */
    public static long boatWaitSeconds(long lastMillis, long nowMillis, long cooldownMillis) {
        long left = lastMillis + cooldownMillis - nowMillis;
        return left <= 0 ? 0 : (left + 999) / 1000;
    }

    /** Harbor boats: drops requests older than an hour from the list and says whether this harbor is at its hourly limit (0 = no limit). */
    public static boolean harborLimited(List<Long> times, long now, int perHour) {
        times.removeIf(t -> now - t >= 3_600_000L);
        return perHour > 0 && times.size() >= perHour;
    }

    /** Harbor boats: true when this many boats already float near the harbor spawn. */
    public static boolean boatCapReached(int nearby, int cap) { return cap > 0 && nearby >= cap; }
}
