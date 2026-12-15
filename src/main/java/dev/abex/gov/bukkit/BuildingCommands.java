package dev.abex.gov.bukkit;

import dev.abex.gov.core.*;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.*;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.EntityExplodeEvent;

import java.util.*;

/**
 * /c building create|check|list|types|remove|boat: special buildings in a city's claims (see core Buildings).
 * The scan reads the room around the player (flood fill through air, inside the city's claims, roofed, at most max-volume blocks)
 * or, for open types, a box around the player, and counts the blocks and entities in it.
 */
final class BuildingCommands implements Listener {
    static final String TIP = "Special buildings: stand inside a finished room (or on the plot, for a farm or harbor) in your city and run /c building create <type>. "
            + "The plugin scans the space, checks the blocks the type needs and registers it; it gives development points (a second building of the same type gives half, a third a quarter) and sometimes a fee discount. "
            + "Take a required block away and it breaks (the owner is told); /c building check scans again. A Town Hall is needed for level 3 and up. Buildings can't overlap and can't be registered or moved while the city is at war.";

    private final GovPlugin plugin;
    private final GovData data;
    private final LandBook book;
    final Buildings buildings;

    BuildingCommands(GovPlugin plugin, GovData data, LandBook book, Buildings buildings) {
        this.plugin = plugin; this.data = data; this.book = book; this.buildings = buildings;
    }

    void start() {
        Bukkit.getScheduler().runTaskTimer(plugin, this::sweep, 20L * 600, 20L * 600);
    }

    // ----- config -----

    static Buildings.Rules rules(FileConfiguration c) {
        Buildings.Rules r = new Buildings.Rules();
        r.maxVolume = Math.max(50, c.getInt("buildings.max-volume", 6000));
        List<Double> rep = c.getDoubleList("buildings.repeat");
        if (!rep.isEmpty()) r.repeat = rep.stream().mapToDouble(Double::doubleValue).toArray();
        String needs = c.getString("buildings.level-three-needs", "town_hall");
        r.levelThreeNeeds = needs == null || needs.isBlank() || needs.equalsIgnoreCase("none") ? null : needs;
        ConfigurationSection types = c.getConfigurationSection("buildings.types");
        if (types == null) return r;
        for (String id : types.getKeys(false)) {
            ConfigurationSection s = types.getConfigurationSection(id);
            if (s == null) continue;
            Buildings.Type t = new Buildings.Type();
            t.id = id.toLowerCase(Locale.ROOT); t.name = s.getString("name", id);
            t.enabled = s.getBoolean("enabled", true);
            t.points = Math.max(0, s.getDouble("points", 10));
            t.room = s.getBoolean("room", true);
            t.radius = Math.max(2, s.getInt("radius", 12));
            t.shopFeeMult = Math.max(0, Math.min(1, s.getDouble("shop-fee-mult", 1)));
            t.depotFeeMult = Math.max(0, Math.min(1, s.getDouble("depot-fee-mult", 1)));
            t.market = s.getBoolean("market", false);
            t.citizenMarket = s.getBoolean("citizen-market", false);
            t.needsWater = s.getBoolean("needs-water", false);
            t.minHeight = Math.max(0, s.getInt("min-height", 0));
            Object req = s.get("require");
            if (req instanceof ConfigurationSection cs) t.require.add(counts(cs));
            else if (req instanceof List<?> list) for (Object o : list) {
                if (o instanceof ConfigurationSection cs) t.require.add(counts(cs));
                else if (o instanceof Map<?, ?> m) { Map<String, Integer> alt = new LinkedHashMap<>(); m.forEach((k, v) -> alt.put(String.valueOf(k), v instanceof Number n ? n.intValue() : 1)); t.require.add(alt); }
            }
            r.types.put(t.id, t);
        }
        return r;
    }

    private static Map<String, Integer> counts(ConfigurationSection cs) {
        Map<String, Integer> m = new LinkedHashMap<>();
        for (String k : cs.getKeys(false)) m.put(k, cs.getInt(k, 1));
        return m;
    }

    // ----- scanning -----

    private static boolean solidWall(Block b) { return !b.isPassable() || b.getType().isSolid(); }

    /** Flood fill of the room around the player: null + reason when it leaks, is roofless, leaves the claims or is too big. */
    private Object[] fillRoom(Location at, Land city) {
        World w = at.getWorld();
        Block start = at.getBlock();
        if (solidWall(start)) start = start.getRelative(0, 1, 0);
        Deque<Block> queue = new ArrayDeque<>();
        Set<Long> seen = new HashSet<>();
        queue.add(start); seen.add(key(start));
        int minX = start.getX(), maxX = minX, minY = start.getY(), maxY = minY, minZ = start.getZ(), maxZ = minZ, volume = 0;
        int[][] dirs = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
        while (!queue.isEmpty()) {
            Block b = queue.poll();
            volume++;
            if (volume > buildings.rules.maxVolume) return new Object[]{null, "The space is bigger than " + buildings.rules.maxVolume + " blocks or not closed: build walls and a roof around it."};
            ChunkPos cp = new ChunkPos(w.getName(), b.getX() >> 4, b.getZ() >> 4);
            if (!book.landAt(cp).map(l -> l == city).orElse(false)) return new Object[]{null, "The space is not closed or reaches outside your city's claims."};
            if (w.getHighestBlockYAt(b.getX(), b.getZ(), org.bukkit.HeightMap.MOTION_BLOCKING) < b.getY())
                return new Object[]{null, "The space has no roof: it is open to the sky."};
            minX = Math.min(minX, b.getX()); maxX = Math.max(maxX, b.getX()); minY = Math.min(minY, b.getY()); maxY = Math.max(maxY, b.getY()); minZ = Math.min(minZ, b.getZ()); maxZ = Math.max(maxZ, b.getZ());
            for (int[] d : dirs) {
                Block n = b.getRelative(d[0], d[1], d[2]);
                if (solidWall(n) || !seen.add(key(n))) continue;
                queue.add(n);
            }
        }
        return new Object[]{new int[]{minX - 1, minY - 1, minZ - 1, maxX + 1, maxY + 1, maxZ + 1}, null};
    }

    private static long key(Block b) { return ((long) (b.getX() & 0x3FFFFFF) << 38) | ((long) (b.getZ() & 0x3FFFFFF) << 12) | (b.getY() & 0xFFF); }

    /** Counts the blocks, and the "$" measures, inside a box. */
    private Map<String, Integer> scan(World w, int x0, int y0, int z0, int x1, int y1, int z1, Buildings.Type t) {
        Map<String, Integer> counts = new HashMap<>();
        int dock = 0;
        for (int x = x0; x <= x1; x++) for (int z = z0; z <= z1; z++) for (int y = Math.max(y0, w.getMinHeight()); y <= Math.min(y1, w.getMaxHeight() - 1); y++) {
            Block b = w.getBlockAt(x, y, z);
            Material m = b.getType();
            if (m.isAir()) continue;
            counts.merge(m.name(), 1, Integer::sum);
            String n = m.name();
            if ((n.endsWith("_PLANKS") || n.endsWith("_SLAB")) && !n.contains("STONE") && !n.contains("BRICK") && !n.contains("DEEPSLATE") && !n.contains("TUFF") && !n.contains("SANDSTONE") && !n.contains("QUARTZ") && !n.contains("PURPUR") && !n.contains("PRISMARINE") && !n.contains("BLACKSTONE") && !n.contains("COPPER") && !n.contains("MUD") && !n.contains("NETHER") && !n.contains("END") && !n.contains("RESIN") && !n.contains("COBBLE") && !n.contains("GRANITE") && !n.contains("DIORITE") && !n.contains("ANDESITE") && !n.contains("CUT"))
                if (w.getBlockAt(x, y - 1, z).getType() == Material.WATER) dock++;
        }
        counts.put("$DOCK", dock);
        if (t != null && t.needsWater) {
            int water = 0, r = 3;
            for (int x = x0 - r; x <= x1 + r; x++) for (int z = z0 - r; z <= z1 + r; z++) for (int y = y0 - 2; y <= y1; y++) {
                Block b = w.getBlockAt(x, y, z);
                if (b.getType() == Material.WATER && b.getBlockData() instanceof org.bukkit.block.data.Levelled lv && lv.getLevel() == 0) water++;
            }
            counts.put("$WATER_SOURCE", water);
        }
        int boats = 0, display = 0, animals = 0, stands = 0;
        for (Entity e : w.getNearbyEntities(new org.bukkit.util.BoundingBox(x0, y0, z0, x1 + 1, y1 + 1, z1 + 1))) {
            if (e instanceof org.bukkit.entity.Boat || e instanceof org.bukkit.entity.ChestBoat) boats++;
            else if (e instanceof ItemFrame f && f.getItem().getType().name().endsWith("_BOAT")) display++;
            else if (e instanceof ArmorStand) stands++;
            else if (e instanceof Animals) animals++;
        }
        counts.put("$BOAT", boats); counts.put("$BOAT_DISPLAY", display); counts.put("$ANIMAL", animals); counts.put("$ARMOR_STAND", stands);
        return counts;
    }

    private Map<String, Integer> scanBuilding(Building b, Buildings.Type t) {
        World w = Bukkit.getWorld(b.world);
        return w == null ? null : scan(w, b.minX, b.minY, b.minZ, b.maxX, b.maxY, b.maxZ, t);
    }

    // ----- commands -----

    void command(Player p, String[] args) {
        String sub = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "list";
        Land city = book.landsOf(p.getUniqueId()).stream().map(book::land).flatMap(Optional::stream).filter(l -> l.ruinedAt == 0).findFirst().orElse(null);
        switch (sub) {
            case "types" -> {
                for (Buildings.Type t : buildings.rules.types.values()) if (t.enabled)
                    Msg.send(p, Msg.info(t.id + ": " + t.name + ", " + Math.round(t.points) + " points. " + describe(t)));
            }
            case "create" -> {
                if (city == null) { Msg.send(p, Msg.info("You are not in a city.")); return; }
                if (!book.has(city, p.getUniqueId(), Perm.SETTINGS)) { Msg.send(p, Msg.info("Only members with the SETTINGS permission can register buildings for " + city.name + ".")); return; }
                if (args.length < 3) { Msg.send(p, Msg.info("/c building create <type>. Types: " + buildings.enabledTypes() + ".")); return; }
                Buildings.Type t = buildings.type(args[2]);
                if (t == null || !t.enabled) { Msg.send(p, Msg.info("No building type " + args[2] + ". Types: " + buildings.enabledTypes() + ".")); return; }
                ChunkPos here = ProtectListener.chunk(p.getLocation());
                if (!book.landAt(here).map(l -> l == city).orElse(false)) { Msg.send(p, Msg.info("Stand inside " + city.name + "'s claims.")); return; }
                int[] box;
                World w = p.getWorld();
                Location at = p.getLocation();
                if (t.room) {
                    Object[] fill = fillRoom(at, city);
                    if (fill[0] == null) { Msg.send(p, Msg.info((String) fill[1])); return; }
                    box = (int[]) fill[0];
                } else {
                    int r = t.radius;
                    box = new int[]{at.getBlockX() - r, at.getBlockY() - 4, at.getBlockZ() - r, at.getBlockX() + r, at.getBlockY() + Math.max(8, t.minHeight + 2), at.getBlockZ() + r};
                    for (int cx = box[0] >> 4; cx <= box[3] >> 4; cx++) for (int cz = box[2] >> 4; cz <= box[5] >> 4; cz++)
                        if (!book.landAt(new ChunkPos(w.getName(), cx, cz)).map(l -> l == city).orElse(false)) { Msg.send(p, Msg.info("The " + t.name + " plot would reach outside your claims; stand closer to the middle of your land.")); return; }
                }
                Building b = new Building();
                b.world = w.getName(); b.minX = box[0]; b.minY = box[1]; b.minZ = box[2]; b.maxX = box[3]; b.maxY = box[4]; b.maxZ = box[5];
                Map<String, Integer> counts = scan(w, box[0], box[1], box[2], box[3], box[4], box[5], t);
                int height = box[4] - box[1] + 1;
                Result r = buildings.register(city, p.getUniqueId(), t.id, b, counts, height, System.currentTimeMillis());
                if (r.ok() && t.needsWater) b.spawn = new int[]{at.getBlockX(), at.getBlockY(), at.getBlockZ()};
                Msg.send(p, Msg.of(r));
                if (r.ok()) { plugin.shopCommands.tip(p, "buildings", TIP); plugin.save(); }
            }
            case "check" -> {
                if (city == null) { Msg.send(p, Msg.info("You are not in a city.")); return; }
                int n = 0;
                for (Building b : new ArrayList<>(city.buildings)) {
                    Buildings.Type t = buildings.type(b.type);
                    Map<String, Integer> counts = scanBuilding(b, t);
                    if (counts == null || t == null) continue;
                    n++;
                    var msg = buildings.recheck(city, b, counts, b.maxY - b.minY + 1);
                    if (msg.isPresent()) Msg.send(p, Msg.info(msg.get()));
                    else if (b.broken) Msg.send(p, Msg.info(t.name + " is still broken: " + b.missing + "."));
                }
                Msg.send(p, Msg.info(n + " buildings checked. " + buildings.summary(city)));
                plugin.save();
            }
            case "remove" -> {
                if (city == null || args.length < 3) { Msg.send(p, Msg.info("/c building remove <id> (see /c building list).")); return; }
                if (!book.has(city, p.getUniqueId(), Perm.SETTINGS)) { Msg.send(p, Msg.info("Only members with the SETTINGS permission can remove buildings.")); return; }
                Msg.send(p, Msg.of(buildings.remove(city, args[2]))); plugin.save();
            }
            case "boat" -> {
                if (city == null) { Msg.send(p, Msg.info("You are not in a city.")); return; }
                Optional<Building> harbor = city.buildings.stream().filter(b -> !b.broken && b.spawn != null && buildings.type(b.type) != null && buildings.type(b.type).needsWater).findFirst();
                if (harbor.isEmpty()) { Msg.send(p, Msg.info(city.name + " has no working harbor.")); return; }
                Building h = harbor.get();
                World w = Bukkit.getWorld(h.world);
                if (w == null) return;
                plugin.shopCommands.tip(p, "boat", "Harbor boats: /c building boat puts a boat on the water at the harbor (one per minute, at most 3 near it). Stand in the water where boats should appear and use /c building boat set to move the spot.");
                if (args.length > 2 && args[2].equalsIgnoreCase("set")) {
                    if (!book.has(city, p.getUniqueId(), Perm.SETTINGS)) { Msg.send(p, Msg.info("Only members with the SETTINGS permission can move the boat spot.")); return; }
                    Location l = p.getLocation();
                    if (!l.getWorld().getName().equals(h.world) || !book.landAt(ProtectListener.chunk(l)).map(x -> x.name.equals(city.name)).orElse(false)) { Msg.send(p, Msg.info("Stand in " + city.name + "'s land, in the water.")); return; }
                    if (l.getBlock().getType() != org.bukkit.Material.WATER && l.clone().subtract(0, 1, 0).getBlock().getType() != org.bukkit.Material.WATER) { Msg.send(p, Msg.info("Stand in or on the water: that is where boats appear.")); return; }
                    h.spawn = new int[]{l.getBlockX(), l.getBlockY(), l.getBlockZ()};
                    plugin.save();
                    Msg.send(p, Msg.info("Boats will appear here."));
                    return;
                }
                long now = System.currentTimeMillis();
                long wait = Buildings.boatWaitSeconds(boatLast.getOrDefault(p.getUniqueId(), 0L), now, plugin.getConfig().getLong("buildings.boat-cooldown-seconds", 60) * 1000L);
                if (wait > 0) { Msg.send(p, Msg.info("Next boat in " + wait + " seconds.")); return; }
                Location where = new Location(w, h.spawn[0] + 0.5, h.spawn[1], h.spawn[2] + 0.5);
                int near = (int) w.getNearbyEntities(where, 8, 8, 8, e -> e instanceof org.bukkit.entity.Boat || e instanceof org.bukkit.entity.ChestBoat).size();
                if (Buildings.boatCapReached(near, plugin.getConfig().getInt("buildings.boat-cap", 3))) { Msg.send(p, Msg.info("There are enough boats at the harbor already.")); return; }
                int perHour = plugin.getConfig().getInt("war.harbor-boats-per-hour", 6);
                List<Long> hourly = harborBoats.computeIfAbsent(city.name.toLowerCase(Locale.ROOT) + "|" + h.id, k -> new ArrayList<>());
                if (Buildings.harborLimited(hourly, now, perHour)) { Msg.send(p, Msg.info("This harbor has launched its " + perHour + " boats for this hour; try again later.")); return; }
                hourly.add(now);
                boatLast.put(p.getUniqueId(), now);
                w.spawnEntity(where, org.bukkit.entity.EntityType.OAK_BOAT); // Boat.class itself can't be spawned any more: each wood has its own entity type
                Msg.send(p, Msg.info("A boat is waiting at the harbor."));
            }
            default -> {
                if (city == null) { Msg.send(p, Msg.info("You are not in a city.")); return; }
                if (city.buildings.isEmpty()) { Msg.send(p, Msg.info(city.name + " has no buildings. /c building types lists what you can build.")); return; }
                for (Building b : city.buildings)
                    Msg.send(p, Msg.info(b.id + ": " + buildings.nameOf(b) + (b.broken ? " (broken: " + b.missing + ")" : " (works, " + Math.round(buildings.pointsOf(city, b) * 10) / 10.0 + " points)")));
                Msg.send(p, Msg.info(buildings.summary(city)));
            }
        }
    }

    static String describe(Buildings.Type t) {
        List<String> alts = new ArrayList<>();
        for (Map<String, Integer> alt : t.require) {
            List<String> parts = new ArrayList<>();
            alt.forEach((k, v) -> parts.add(v + " " + Buildings.pretty(k)));
            alts.add(String.join(", ", parts));
        }
        return (t.room ? "A closed, roofed room with " : "A plot around you with ") + String.join("  OR  ", alts) + (t.minHeight > 0 ? "; at least " + t.minHeight + " tall" : "") + ".";
    }

    // ----- keeping buildings honest -----

    /** A required block broken or blown up inside a building: scan it again next tick and tell the owner. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) { touched(List.of(e.getBlock())); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onExplode(EntityExplodeEvent e) { touched(new ArrayList<>(e.blockList())); }

    private void touched(List<Block> blocks) {
        Set<String> ids = new LinkedHashSet<>();
        for (Block b : blocks) {
            if (!buildings.relevant(b.getType().name())) continue;
            buildings.at(b.getWorld().getName(), b.getX(), b.getY(), b.getZ()).ifPresent(en -> ids.add(en.getKey().name + "|" + en.getValue().id));
        }
        if (ids.isEmpty()) return;
        Bukkit.getScheduler().runTask(plugin, () -> {
            for (String id : ids) {
                String[] p = id.split("\\|");
                book.land(p[0]).ifPresent(city -> city.buildings.stream().filter(b -> b.id.equals(p[1])).findFirst().ifPresent(b -> recheck(city, b)));
            }
        });
    }

    private void recheck(Land city, Building b) {
        Buildings.Type t = buildings.type(b.type);
        Map<String, Integer> counts = scanBuilding(b, t);
        if (counts == null || t == null) return;
        buildings.recheck(city, b, counts, b.maxY - b.minY + 1).ifPresent(msg -> {
            Player owner = b.owner == null ? null : Bukkit.getPlayer(b.owner);
            if (owner != null) Msg.send(owner, Msg.info(msg));
            plugin.save();
        });
    }

    final Map<UUID, Long> boatLast = new HashMap<>();
    /** Boats launched in the last hour per harbor (city|building id), whoever asked. */
    final Map<String, List<Long>> harborBoats = new HashMap<>();

    /** Every 10 minutes: buildings in loaded chunks are checked again (entities such as boats or armor stands can vanish without a block break). */
    void sweep() {
        long now = System.currentTimeMillis();
        // a shop seen with stock is active; then once a day the market sizes are sampled and the trade capital recomputed
        for (Land city : book.list()) for (Building b : city.buildings) {
            Buildings.Type t = buildings.type(b.type);
            if (t == null || !t.market || b.broken) continue;
            for (Shop s : data.shops.values()) {
                if (s.key == null || s.item == null || s.admin()) continue;
                String[] p = s.key.split(":");
                try { if (!b.contains(p[0], Integer.parseInt(p[1]), Integer.parseInt(p[2]), Integer.parseInt(p[3]))) continue; } catch (RuntimeException ex) { continue; }
                Integer stock = plugin.shopCommands.stockOf(s);
                if (stock != null && stock > 0) s.stockedAt = now;
            }
        }
        if (buildings.sampleDaily(now)) plugin.save();
        for (Land city : new ArrayList<>(book.list())) for (Building b : new ArrayList<>(city.buildings)) {
            World w = Bukkit.getWorld(b.world);
            if (w == null || !w.isChunkLoaded(b.minX >> 4, b.minZ >> 4) || !w.isChunkLoaded(b.maxX >> 4, b.maxZ >> 4)) continue;
            recheck(city, b);
        }
    }
}
