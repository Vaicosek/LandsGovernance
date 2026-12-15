package dev.abex.gov.bukkit;

import dev.abex.gov.core.*;
import java.util.*;
import org.bukkit.Bukkit;
import org.bukkit.scheduler.BukkitTask;

/**
 * Pushes the public city pages (/cities/<name>) to the web bot: one signed snapshot per city when it changes (and every
 * 30 minutes so a restarted bot refills), a "gone" for a deleted city. Snapshots are built on the main thread; HTTP is async.
 */
final class CityPageFeed {
    private static final long REFRESH_MS = 30 * 60_000L;
    private static final int PER_ROUND = 30;
    private final GovPlugin plugin;
    private final ShopFeed feed;
    private final LandBook book;
    private final Settlements settlements;
    private final Governments governments;
    private final GovData data;
    private final Map<String, String> sent = new HashMap<>();   // city key -> fingerprint of the last accepted snapshot
    private final Map<String, Long> sentAt = new HashMap<>();
    private final Map<String, String> displayNames = new HashMap<>();
    private final Set<String> inFlight = new HashSet<>();
    private BukkitTask timer;

    CityPageFeed(GovPlugin plugin, ShopFeed feed, LandBook book, Settlements settlements, Governments governments, GovData data) {
        this.plugin = plugin; this.feed = feed; this.book = book; this.settlements = settlements; this.governments = governments; this.data = data;
        if (feed != null && feed.webEnabled())
            timer = plugin.getServer().getScheduler().runTaskTimer(plugin, this::round, 20L * 5, 20L * 20);
    }

    /** One pass: the first few changed cities, then removals. Public for tests. */
    void round() {
        if (feed == null || !feed.webEnabled()) return;
        long now = System.currentTimeMillis();
        int budget = PER_ROUND;
        // newest cities first, so a city founded just now is not stuck behind the refill backlog
        List<Land> cities = new ArrayList<>(data.lands.values());
        cities.sort(Comparator.comparingLong((Land l) -> l.created).reversed());
        for (Land city : cities) {
            if (budget <= 0) break;
            String key = city.name.toLowerCase(Locale.ROOT);
            if (inFlight.contains(key)) continue;
            var snapshot = CityPage.snapshot(feed.server(), city, settlements.typeOf(city).name().toLowerCase(Locale.ROOT),
                    governments.typeOf(city).name().toLowerCase(Locale.ROOT), this::name, data.shops.values());
            if (city.occupiedBy != null) snapshot.addProperty("occupied_by", city.occupiedBy);
            if (plugin.warCommands != null) {
                snapshot.addProperty("level", plugin.warCommands.dev.level(city, now));
                var bs = plugin.warCommands.buildings;
                com.google.gson.JsonArray list = new com.google.gson.JsonArray();
                for (var b : city.buildings) { var row = new com.google.gson.JsonObject(); row.addProperty("name", bs.nameOf(b)); row.addProperty("ok", !b.broken); list.add(row); if (list.size() >= 60) break; }
                snapshot.add("buildings", list);
                snapshot.addProperty("trade_capital", bs.isTradeCapital(city));
                bs.citizenMarketOf(city).ifPresent(m -> snapshot.addProperty("market", bs.nameOf(m) + ", " + bs.citizenShops(m).size() + " citizens' shops"));
            }
            String fingerprint = CityPage.fingerprint(snapshot);
            if (fingerprint.equals(sent.get(key)) && now - sentAt.getOrDefault(key, 0L) < REFRESH_MS) continue;
            budget--;
            inFlight.add(key);
            displayNames.put(key, city.shown());
            feed.post("citypage", CityPage.stamp(snapshot, now), ok -> {
                inFlight.remove(key);
                if (ok) { sent.put(key, fingerprint); sentAt.put(key, System.currentTimeMillis()); }
            });
        }
        for (String key : new ArrayList<>(sent.keySet())) {
            if (budget <= 0) break;
            if (data.lands.containsKey(key) || inFlight.contains(key)) continue;
            budget--;
            inFlight.add(key);
            feed.post("citypage", CityPage.gone(feed.server(), displayNames.getOrDefault(key, key), now), ok -> {
                inFlight.remove(key);
                if (ok) { sent.remove(key); sentAt.remove(key); displayNames.remove(key); }
            });
        }
    }

    private String name(UUID id) { return Bukkit.getOfflinePlayer(id).getName(); }

    void stop() { if (timer != null) timer.cancel(); }
}
