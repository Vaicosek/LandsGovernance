package dev.abex.gov.bukkit;

import com.google.gson.Gson;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.abex.gov.core.GovData;
import dev.abex.gov.core.MapData;
import org.bukkit.Bukkit;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Executors;

/**
 * Web map of the cities (Towny gap 5; our own code instead of a Dynmap/BlueMap layer, so it needs no map plugin):
 * a small HTTP server on webmap.port serving one page and /cities.json. The JSON is built on the server thread every
 * 30 s; HTTP threads only read that string.
 */
final class WebMap {
    private final GovPlugin plugin;
    private final GovData data;
    private HttpServer http;
    private volatile String json = "{}";
    private byte[] page;

    WebMap(GovPlugin plugin, GovData data) { this.plugin = plugin; this.data = data; }

    boolean enabled() { return plugin.getConfig().getBoolean("webmap.enabled", false); }

    String url() {
        String pub = plugin.getConfig().getString("webmap.public-url", "");
        return pub == null || pub.isBlank() ? "http://localhost:" + plugin.getConfig().getInt("webmap.port", 8124) + "/" : pub;
    }

    void start() {
        if (!enabled()) return;
        try (InputStream in = plugin.getResource("web/map.html")) {
            page = in.readAllBytes();
        } catch (IOException | NullPointerException e) { plugin.getLogger().severe("Web map page missing: " + e); return; }
        refresh();
        Bukkit.getScheduler().runTaskTimer(plugin, this::refresh, 20L * 30, 20L * 30);
        int port = plugin.getConfig().getInt("webmap.port", 8124);
        try {
            http = HttpServer.create(new InetSocketAddress(plugin.getConfig().getString("webmap.bind", "0.0.0.0"), port), 16);
            http.setExecutor(Executors.newFixedThreadPool(2, r -> { Thread t = new Thread(r, "Cities-webmap"); t.setDaemon(true); return t; }));
            http.createContext("/", this::serve);
            http.start();
            plugin.getLogger().info("Web map on port " + port + ".");
        } catch (IOException | RuntimeException e) {
            plugin.getLogger().severe("Web map could not open port " + port + ": " + e);
        }
    }

    void stop() { if (http != null) http.stop(0); }

    /** Main thread. */
    void refresh() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("server", plugin.getConfig().getString("webmap.title", "V Cities"));
        out.put("updated", System.currentTimeMillis());
        out.put("worlds", MapData.build(data, plugin.realms, plugin.warCommands == null ? null : plugin.warCommands.wars,
                u -> { if (u == null) return "nobody"; String n = Bukkit.getOfflinePlayer(u).getName(); return n == null ? "unknown" : n; }));
        json = new Gson().toJson(out);
    }

    String json() { return json; }

    private void serve(HttpExchange x) throws IOException {
        String path = x.getRequestURI().getPath();
        byte[] body; String type; int code = 200;
        if (path.equals("/cities.json")) { body = json.getBytes(StandardCharsets.UTF_8); type = "application/json"; }
        else if (path.equals("/") || path.equals("/index.html")) { body = page; type = "text/html; charset=utf-8"; }
        else { body = "Not found".getBytes(StandardCharsets.UTF_8); type = "text/plain"; code = 404; }
        x.getResponseHeaders().set("Content-Type", type);
        x.getResponseHeaders().set("Cache-Control", "no-cache");
        x.sendResponseHeaders(code, body.length);
        try (OutputStream o = x.getResponseBody()) { o.write(body); }
    }
}
