package dev.abex.gov.bukkit;

import dev.abex.gov.core.*;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.scheduler.BukkitTask;

/** Pushes the public shop list: at once when a shop is opened, closed or repriced (checked every 20 s), and every 60 s for stock. */
final class ShopListFeed {
    private static final long REFRESH_MS = 60_000L;
    private final GovPlugin plugin;
    private final ShopFeed feed;
    private final GovData data;
    private final ShopCommands shopCommands;
    private String sent = "";
    private long sentAt;
    private boolean inFlight;
    private BukkitTask timer;

    ShopListFeed(GovPlugin plugin, ShopFeed feed, GovData data, ShopCommands shopCommands) {
        this.plugin = plugin; this.feed = feed; this.data = data; this.shopCommands = shopCommands;
        if (feed != null && feed.webEnabled())
            timer = plugin.getServer().getScheduler().runTaskTimer(plugin, this::round, 20L * 30, 20L * 20);
    }

    /** One pass; public for tests. */
    void round() {
        if (feed == null || !feed.webEnabled() || inFlight) return;
        long now = System.currentTimeMillis();
        String fingerprint = ShopList.fingerprint(data.shops.values(), this::name);
        if (fingerprint.equals(sent) && now - sentAt < REFRESH_MS) return;
        inFlight = true;
        var snapshot = ShopList.snapshot(feed.server(), data.shops.values(), this::name, shopCommands::stockOf);
        feed.post("shoplist", ShopList.stamp(snapshot, now), ok -> {
            inFlight = false;
            if (ok) { sent = fingerprint; sentAt = System.currentTimeMillis(); }
        });
    }

    private String name(UUID id) { return Bukkit.getOfflinePlayer(id).getName(); }

    void stop() { if (timer != null) timer.cancel(); }
}
