package dev.abex.gov.bukkit;

import dev.abex.gov.core.*;
import java.net.http.*;
import java.time.Duration;
import org.bukkit.scheduler.BukkitTask;

/** HTTP runs off-thread; Bukkit and durable state run on the main thread. */
final class ShopEditFeed {
    private final GovPlugin plugin;
    private final GovData data;
    private final String url, market, key, server;
    private BukkitTask timer;
    private boolean busy;
    private boolean dirty;
    private volatile boolean stopped;

    ShopEditFeed(GovPlugin plugin, GovData data) {
        this.plugin = plugin; this.data = data;
        var config = plugin.getConfig();
        url = config.getString("feed.url", "").trim();
        market = config.getString("feed.market-id", "").trim();
        key = config.getString("feed.key", "");
        server = config.getString("feed.server-id", "cities").trim();
        if (!url.isEmpty() && !market.isEmpty() && !key.isBlank() && !server.isEmpty())
            timer = plugin.getServer().getScheduler().runTaskTimer(plugin, this::poll, 200L, 200L);
    }

    private void poll() {
        if (busy || stopped) return;
        busy = true;
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            ShopEdits.Edit[] edits = new ShopEdits.Edit[0];
            try (HttpClient client = client()) {
                var response = client.send(ShopEdits.poll(url, market, key, server, System.currentTimeMillis()),
                        HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() == 200) {
                    var pending = ShopEdits.parse(response.body());
                    if (pending != null && pending.edits() != null && pending.edits().length <= 100) edits = pending.edits();
                }
            } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
            catch (Exception ignored) { /* Next poll retries; never log credentials. */ }
            ShopEdits.Edit[] batch = edits;
            onMain(() -> apply(batch));
        });
    }

    private void apply(ShopEdits.Edit[] edits) {
        var acks = new java.util.ArrayList<ShopEdits.Ack>();
        try {
            acks.addAll(applyDurably(edits, System.currentTimeMillis(),
                    plugin.shopCommands::applyWebEdit, plugin::saveForEdits));
        } catch (RuntimeException ex) { busy = false; return; }
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            try (HttpClient client = client()) {
                for (var ack : acks) {
                    if (stopped) break;
                    client.send(ShopEdits.ack(url, market, key, ack, System.currentTimeMillis()),
                            HttpResponse.BodyHandlers.discarding());
                }
            } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
            catch (Exception ignored) { /* Unacked entries stay pending on the bot. */ }
            finally { onMain(() -> busy = false); }
        });
    }

    // A failed save stays dirty across polls, including polls containing only receipt replays.
    java.util.List<ShopEdits.Ack> applyDurably(ShopEdits.Edit[] edits, long now,
            java.util.function.Function<ShopEdits.Edit, Result> change,
            java.util.function.BooleanSupplier save) {
        var acks = new java.util.ArrayList<ShopEdits.Ack>();
        for (var edit : edits) {
            if (edit == null) continue;
            boolean unseen = server.equals(edit.server()) && !data.shopEditReceipts.containsKey(edit.edit_id());
            var ack = ShopEdits.apply(data, server, edit, now, change);
            dirty |= unseen;
            acks.add(ack);
        }
        if (dirty) {
            if (!save.getAsBoolean()) return java.util.List.of();
            dirty = false;
        }
        return acks;
    }

    private static HttpClient client() {
        return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    private void onMain(Runnable action) {
        if (stopped) return;
        try { plugin.getServer().getScheduler().runTask(plugin, () -> { if (!stopped) action.run(); }); }
        catch (org.bukkit.plugin.IllegalPluginAccessException ignored) { }
    }

    void stop() { stopped = true; if (timer != null) timer.cancel(); }
}
