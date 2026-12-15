package dev.abex.gov.core;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ShopListTest {
    UUID a = UUID.randomUUID();
    java.util.function.Function<UUID, String> names = id -> id.equals(a) ? "Vaicos" : null;
    Shop shop(String key, UUID owner, String city, String item, double buy, double sell) {
        Shop s = new Shop(); s.key = key; s.owner = owner; s.city = city; s.item = item; s.qty = 16; s.buy = buy; s.sell = sell; return s;
    }

    @Test void rowsCarryOwnerNameCityPricesAndStockButNoUuid() {
        var o = ShopList.snapshot("srv", List.of(shop("world:1:64:2", a, "Nova", "oak_log", 7, 4)), names, s -> 120);
        var r = o.get("shops").getAsJsonArray().get(0).getAsJsonObject();
        assertEquals("world:1:64:2", r.get("shop").getAsString());
        assertEquals("Vaicos", r.get("owner_name").getAsString()); assertEquals("Nova", r.get("city").getAsString());
        assertEquals("oak_log", r.get("item").getAsString()); assertEquals(16, r.get("qty").getAsInt());
        assertEquals(7.0, r.get("buy").getAsDouble()); assertEquals(4.0, r.get("sell").getAsDouble()); assertEquals(120, r.get("stock").getAsInt());
        assertFalse(ShopList.stamp(o, 1).contains(a.toString()));
        assertFalse(r.has("unlimited"));
    }

    @Test void aSideThatIsOffIsNullAndAnUnloadedChestHasNullStock() {
        var r = ShopList.snapshot("srv", List.of(shop("w:1:1:1", a, null, "stone", 5, -1)), names, s -> null).get("shops").getAsJsonArray().get(0).getAsJsonObject();
        assertTrue(r.get("sell").isJsonNull()); assertTrue(r.get("city").isJsonNull()); assertTrue(r.get("stock").isJsonNull());
        assertEquals(5.0, r.get("buy").getAsDouble());
    }

    @Test void adminShopsAreFlaggedUnlimitedWithNoStock() {
        var r = ShopList.snapshot("srv", List.of(shop("w:1:1:1", null, null, "dirt", 1, 1)), names, s -> 99).get("shops").getAsJsonArray().get(0).getAsJsonObject();
        assertTrue(r.get("unlimited").getAsBoolean()); assertTrue(r.get("stock").isJsonNull()); assertEquals("SERVER", r.get("owner_name").getAsString());
    }

    @Test void listIsCappedAndFingerprintIgnoresStockButSeesPrice() {
        List<Shop> many = new ArrayList<>();
        for (int i = 0; i < 2100; i++) many.add(shop("w:" + i + ":1:1", a, null, "stone", 5, -1));
        assertEquals(ShopList.MAX_ROWS, ShopList.snapshot("srv", many, names, s -> 1).get("shops").getAsJsonArray().size());
        var one = shop("w:1:1:1", a, null, "stone", 5, -1);
        String f1 = ShopList.fingerprint(List.of(one), names); one.buy = 6;
        assertNotEquals(f1, ShopList.fingerprint(List.of(one), names));
    }
}
