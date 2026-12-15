package dev.abex.gov.bukkit;

import de.bluecolored.bluemap.api.BlueMapAPI;
import de.bluecolored.bluemap.api.markers.MarkerSet;
import de.bluecolored.bluemap.api.markers.POIMarker;
import de.bluecolored.bluemap.api.markers.ShapeMarker;
import de.bluecolored.bluemap.api.math.Color;
import de.bluecolored.bluemap.api.math.Shape;
import dev.abex.gov.core.ChunkPos;
import dev.abex.gov.core.Land;
import dev.abex.gov.core.LandBook;
import dev.abex.gov.core.Realm;
import dev.abex.gov.core.Wars;

import java.util.*;

/** Soft hook: city areas, capitals and active wars as BlueMap markers (only loaded when BlueMap is installed). */
final class BlueMapHook {
    private static final String SET = "vcities";
    private final GovPlugin plugin;
    private final LandBook book;

    BlueMapHook(GovPlugin plugin, LandBook book) { this.plugin = plugin; this.book = book; }

    void start() {
        BlueMapAPI.onEnable(api -> {
            draw(api);
            long ticks = 20L * Math.max(10, plugin.getConfig().getInt("bluemap.refresh-seconds", 60));
            plugin.getServer().getScheduler().runTaskTimer(plugin, () -> BlueMapAPI.getInstance().ifPresent(this::draw), ticks, ticks);
        });
        BlueMapAPI.onDisable(api -> api.getMaps().forEach(m -> m.getMarkerSets().remove(SET)));
    }

    private void draw(BlueMapAPI api) {
        Set<String> atWar = new HashSet<>();
        if (plugin.warCommands != null) for (Wars.War w : plugin.warCommands.wars.open()) atWar.addAll(w.cities());
        Set<String> capitals = new HashSet<>();
        var rs = book.realms();
        if (rs != null) for (Realm r : rs.list()) if (r.capital != null) capitals.add(r.capital.toLowerCase(Locale.ROOT));
        api.getMaps().forEach(map -> {
            String world = map.getWorld().getId();
            MarkerSet set = MarkerSet.builder().label("V Cities").toggleable(true).defaultHidden(false).build();
            for (Land l : book.list()) {
                if (l.ruinedAt > 0 || l.spawn == null) continue;
                boolean war = atWar.contains(l.name), cap = capitals.contains(l.name.toLowerCase(Locale.ROOT));
                int n = 0;
                for (String key : l.chunks) {
                    ChunkPos c = ChunkPos.fromKey(key);
                    if (!mapMatches(api, c.world(), map) || n++ >= 400) continue;
                    double x = c.x() * 16.0, z = c.z() * 16.0;
                    ShapeMarker m = ShapeMarker.builder().label(l.name + (war ? " (at war)" : "")).shape(Shape.createRect(x, z, x + 16, z + 16), 64)
                            .fillColor(new Color(war ? 200 : cap ? 230 : 70, war ? 40 : cap ? 170 : 130, war ? 40 : cap ? 30 : 220, 0.35f))
                            .lineColor(new Color(war ? 200 : 40, war ? 40 : 60, war ? 40 : 90, 0.9f)).depthTestEnabled(false).build();
                    set.put("c-" + l.name + "-" + key, m);
                }
                if (mapMatches(api, l.spawn.world(), map)) {
                    String label = l.name + (cap ? " (capital)" : "") + (war ? " - at war" : "") + (l.occupiedBy != null ? " - occupied by " + l.occupiedBy : "");
                    set.put("p-" + l.name, POIMarker.builder().label(label).position(l.spawn.x(), l.spawn.y(), l.spawn.z()).build());
                }
            }
            map.getMarkerSets().put(SET, set);
            plugin.getLogger().info("[bluemap] map " + map.getId() + ": " + set.getMarkers().size() + " markers, " + capitals.size() + " capitals, " + atWar.size() + " cities at war");
        });
    }

    /** The Bukkit world a BlueMap world stands for (BlueMap's own lookup, so the nether and the end are not mixed up with the overworld). */
    private boolean mapMatches(BlueMapAPI api, String bukkitWorld, de.bluecolored.bluemap.api.BlueMapMap map) {
        org.bukkit.World w = plugin.getServer().getWorld(bukkitWorld);
        return w != null && api.getWorld(w).map(bw -> bw.getId().equals(map.getWorld().getId())).orElse(false);
    }
}
