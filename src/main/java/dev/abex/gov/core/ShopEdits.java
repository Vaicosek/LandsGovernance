package dev.abex.gov.core;

import com.google.gson.Gson;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.function.Function;

/** Wire contract and durable receipts. apply() is called only on the server thread. */
public final class ShopEdits {
    private static final Gson JSON = new Gson();
    /** action: "edit" (default, null on old rows) or "remove" (qty/buy/sell are ignored). */
    public record Edit(String edit_id, String server, String owner_uuid, String shop, String item,
                       int qty, double buy, double sell, long expires_ms, String action, String name, String description) {
        public Edit(String edit_id, String server, String owner_uuid, String shop, String item,
                    int qty, double buy, double sell, long expires_ms) { this(edit_id, server, owner_uuid, shop, item, qty, buy, sell, expires_ms, null, null, null); }
        public Edit(String edit_id, String server, String owner_uuid, String shop, String item,
                    int qty, double buy, double sell, long expires_ms, String action) { this(edit_id, server, owner_uuid, shop, item, qty, buy, sell, expires_ms, action, null, null); }
        public boolean remove() { return "remove".equalsIgnoreCase(action); }
    }
    public record Ack(String edit_id, String server, boolean ok, String reason) {
        public String body() { return JSON.toJson(this); }
    }
    public record Receipt(Ack ack, long expires_ms) {}
    public record Pending(Edit[] edits) {}

    public static Ack apply(GovData data, String server, Edit edit, long now, Function<Edit, Result> change) {
        if (!server.equals(edit.server())) return new Ack(edit.edit_id(), server, false, "Wrong server.");
        Receipt prior = data.shopEditReceipts.get(edit.edit_id());
        if (prior != null) return prior.ack();
        Result result;
        try {
            UUID.fromString(edit.edit_id()); UUID.fromString(edit.owner_uuid());
            if (edit.item() == null || edit.item().isBlank())
                throw new IllegalArgumentException("Missing shop item.");
            if (edit.action() != null && !edit.remove() && !"edit".equalsIgnoreCase(edit.action()))
                throw new IllegalArgumentException("Unknown action.");
            if (!edit.remove()) {
                new ShopDefaults(edit.qty(), edit.buy(), edit.sell());
                if (edit.buy() < 0 && edit.sell() < 0) throw new IllegalArgumentException("Enable at least one trade side.");
            }
            if (edit.expires_ms() <= now || edit.expires_ms() > now + 86_400_000L + 300_000L)
                result = Result.no("Edit expired or invalid expiry.");
            else result = change.apply(edit);
        } catch (IllegalArgumentException ex) { result = Result.no(ex.getMessage()); }
        Ack ack = new Ack(edit.edit_id(), server, result.ok(), result.message());
        data.shopEditReceipts.entrySet().removeIf(e -> e.getValue().expires_ms() < now - 86_400_000L);
        data.shopEditReceipts.put(edit.edit_id(), new Receipt(ack, edit.expires_ms()));
        return ack;
    }

    public static Pending parse(String body) { return JSON.fromJson(body, Pending.class); }
    public static HttpRequest poll(String saleUrl, String market, String key, String server, long time) {
        URI uri = URI.create(saleUrl).resolve("pending?server=" + URLEncoder.encode(server, StandardCharsets.UTF_8));
        return signed(uri, market, key, time, "pending\n" + server).GET().build();
    }
    public static HttpRequest ack(String saleUrl, String market, String key, Ack ack, long time) {
        String body = ack.body();
        return signed(URI.create(saleUrl).resolve("edit_ack"), market, key, time, body)
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)).build();
    }
    private static HttpRequest.Builder signed(URI uri, String market, String key, long time, String body) {
        return HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json; charset=utf-8")
                .header("X-Cities-Market", market).header("X-Cities-Time", Long.toString(time))
                .header("X-Cities-Signature", SaleFeed.signature(key, time, body));
    }
}
