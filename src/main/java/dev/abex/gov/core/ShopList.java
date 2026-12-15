package dev.abex.gov.core;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import java.util.Comparator;
import java.util.UUID;
import java.util.function.Function;

/**
 * The public shop list sent to the web bot (POST shoplist): every shop with owner name, city, item, per-trade quantity, the
 * customer's buy and sell price and the stock, so the sales page can say who sells what. No owner uuid, no tokens. The full
 * list replaces the bot's previous list for this server.
 */
public final class ShopList {
    private ShopList() {}
    public static final int MAX_ROWS = 2000;

    /** Body without a time so an unchanged list can be recognised; {@link #stamp} adds time_ms. Stock is left out of this form. */
    public static JsonObject snapshot(String server, Iterable<Shop> shops, Function<UUID, String> names, Function<Shop, Integer> stock) {
        JsonObject o = new JsonObject();
        o.addProperty("server", server);
        java.util.List<Shop> sorted = new java.util.ArrayList<>();
        for (Shop s : shops) if (s.item != null && s.key != null) sorted.add(s);
        sorted.sort(Comparator.comparing((Shop s) -> s.key));
        JsonArray rows = new JsonArray();
        for (Shop s : sorted) {
            if (rows.size() >= MAX_ROWS) break;
            JsonObject r = new JsonObject();
            r.addProperty("shop", s.key);
            String owner = s.owner == null ? "SERVER" : names.apply(s.owner);
            r.addProperty("owner_name", owner == null ? "Unknown player" : owner);
            if (s.city == null) r.add("city", JsonNull.INSTANCE); else r.addProperty("city", s.city);
            r.addProperty("item", s.item);
            r.addProperty("qty", Math.max(1, s.qty));
            if (s.sells()) r.addProperty("buy", s.buy); else r.add("buy", JsonNull.INSTANCE);
            if (s.buys()) r.addProperty("sell", s.sell); else r.add("sell", JsonNull.INSTANCE);
            if (s.admin()) { r.addProperty("unlimited", true); r.add("stock", JsonNull.INSTANCE); }
            else { Integer n = stock == null ? null : stock.apply(s); if (n == null) r.add("stock", JsonNull.INSTANCE); else r.addProperty("stock", n); }
            rows.add(r);
        }
        o.add("shops", rows);
        return o;
    }

    /** Changes when a shop is opened, closed or repriced; not when stock moves. */
    public static String fingerprint(Iterable<Shop> shops, Function<UUID, String> names) {
        return snapshot("", shops, names, null).toString();
    }

    public static String stamp(JsonObject snapshot, long now) {
        JsonObject copy = snapshot.deepCopy();
        copy.addProperty("time_ms", now);
        return new GsonBuilder().serializeNulls().disableHtmlEscaping().create().toJson(copy);
    }
}
