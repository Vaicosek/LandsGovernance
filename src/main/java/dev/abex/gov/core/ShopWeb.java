package dev.abex.gov.core;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import java.security.SecureRandom;
import java.util.*;
import java.util.function.Function;

/** Immutable wire snapshot; inventory and name callbacks run on the server thread. */
public final class ShopWeb {
    private ShopWeb() {}
    public static String token() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
    public record Row(String shop, String item, String side, double price, Integer stock, String city, int qty, String owner_uuid, String name, String description) {
        public Row(String shop, String item, String side, double price, Integer stock, String city, int qty, String owner_uuid) { this(shop, item, side, price, stock, city, qty, owner_uuid, null, null); }
    }
    public record Trade(long time_ms, String item, int qty, double price, String side, String buyer) {}
    public record DepotStock(String depot, String city, String item, int count) {}
    public record DepotSupplied(String depot, String item, int count) {}
    public record DepotReport(List<DepotStock> stock, List<DepotSupplied> supplied, List<DepotPayout> payouts) {}
    public record Snapshot(String token, String owner_uuid, String owner_name, String server,
                           long time_ms, List<Row> shops, List<Trade> sales, DepotReport depot) {
        public Snapshot(String token, String owner_uuid, String owner_name, String server, long time_ms, List<Row> shops, List<Trade> sales) {
            this(token, owner_uuid, owner_name, server, time_ms, shops, sales, null);
        }
        public String body() {
            var gson = new GsonBuilder().serializeNulls().disableHtmlEscaping().create();
            JsonObject tree = gson.toJsonTree(this).getAsJsonObject();
            if (depot == null) tree.remove("depot"); // the bot refuses a partial object, so it is simply left out
            return gson.toJson(tree);
        }
    }
    public static Snapshot snapshot(ShopService service, UUID owner, String ownerName, String server,
                                    String token, long now, Function<Shop, Integer> stock,
                                    Function<UUID, String> names) {
        List<Row> rows = new ArrayList<>();
        service.of(owner).stream().sorted(Comparator.comparing(s -> s.key)).forEach(s -> {
            Integer count = stock.apply(s);
            // BUY/SELL use the same customer perspective as the sale feed.
            if (s.sells()) rows.add(new Row(s.key, s.item, "BUY", s.buy, count, s.city, s.qty, s.owner.toString(), s.name, s.description));
            if (s.buys()) rows.add(new Row(s.key, s.item, "SELL", s.sell, count, s.city, s.qty, s.owner.toString(), s.name, s.description));
        });
        List<Trade> sales = service.salesOf(owner).stream().limit(50)
                .map(s -> new Trade(s.time(), s.item(), s.qty(), s.price(), s.side().name(), names.apply(s.player())))
                .toList();
        return new Snapshot(token, owner.toString(), ownerName, server, now, List.copyOf(rows), sales, service.depotReport(owner));
    }
}
