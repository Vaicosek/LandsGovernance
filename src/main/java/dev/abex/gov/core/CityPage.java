package dev.abex.gov.core;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.List;
import java.util.function.Function;

/** The public city page snapshot sent to the web bot (/cities/<name>). The treasury is included only when the city made it public. */
public final class CityPage {
    private CityPage() {}

    /** Same rule as the bot's city_slug, so the plugin can print the page address. */
    public static String slug(String name) {
        String s = name.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        return s.length() > 64 ? s.substring(0, 64) : s;
    }

    public static final String PUBLIC_TREASURY = "public-treasury";

    /** Body without a time so unchanged pages can be recognised; {@link #stamp} adds time_ms. */
    public static JsonObject snapshot(String server, Land city, String type, String government, Function<java.util.UUID, String> names,
                                      Iterable<Shop> shops) {
        JsonObject o = new JsonObject();
        o.addProperty("server", server);
        o.addProperty("name", city.shown());
        o.addProperty("type", type);
        o.addProperty("government", government);
        JsonArray members = new JsonArray();
        city.members.keySet().stream().map(id -> {
            String n = names.apply(id);
            return n == null ? "Unknown player" : n;
        }).sorted(String.CASE_INSENSITIVE_ORDER).limit(500).forEach(members::add);
        o.add("members", members);
        o.addProperty("claims", city.chunks.size());
        if (Boolean.TRUE.equals(city.flags.get(PUBLIC_TREASURY))) o.addProperty("treasury", city.balance); else o.add("treasury", com.google.gson.JsonNull.INSTANCE);
        JsonArray rows = new JsonArray();
        int count = 0;
        for (Shop s : shops) {
            if (s.admin() || s.city == null || !s.city.equalsIgnoreCase(city.name) || s.item == null || count >= 300) continue;
            JsonObject row = new JsonObject();
            row.addProperty("item", s.item);
            row.addProperty("qty", Math.max(0, Math.min(64, s.qty)));
            row.addProperty("buy", s.buy);
            row.addProperty("sell", s.sell);
            String owner = s.owner == null ? null : names.apply(s.owner);
            row.addProperty("owner", owner == null ? "Unknown player" : owner);
            rows.add(row); count++;
        }
        o.add("shops", rows);
        return o;
    }

    public static String stamp(JsonObject snapshot, long now) {
        JsonObject copy = snapshot.deepCopy();
        copy.addProperty("time_ms", now);
        return new GsonBuilder().serializeNulls().disableHtmlEscaping().create().toJson(copy);
    }

    public static String gone(String server, String name, long now) {
        JsonObject o = new JsonObject();
        o.addProperty("server", server); o.addProperty("name", name); o.addProperty("gone", true); o.addProperty("time_ms", now);
        return o.toString();
    }

    /** Names for a list of cities in a stable order, for tests and the feed's change detection. */
    public static String fingerprint(JsonObject snapshot) { return snapshot.toString(); }
}
