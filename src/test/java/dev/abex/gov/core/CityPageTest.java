package dev.abex.gov.core;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CityPageTest {
    UUID a = UUID.randomUUID(), b = UUID.randomUUID();
    Land city() {
        Land l = new Land(); l.name = "Goldgate"; l.balance = 1234.5;
        l.members.put(a, "owner"); l.members.put(b, "citizen");
        l.chunks.add("world:1:1"); l.chunks.add("world:1:2"); l.flags.put("public", true);
        return l;
    }
    Shop shop(String city, String item) { Shop s = new Shop(); s.owner = a; s.city = city; s.item = item; s.qty = 2; s.buy = 10; s.sell = -1; return s; }
    java.util.function.Function<UUID, String> names = id -> id.equals(a) ? "Vaicos" : id.equals(b) ? "Steve" : null;

    @Test void treasuryStaysHiddenUnlessTheCityMadeItPublic() {
        var l = city();
        assertTrue(CityPage.snapshot("cities", l, "city", "republic", names, List.of()).get("treasury").isJsonNull());
        l.flags.put(CityPage.PUBLIC_TREASURY, true);
        assertEquals(1234.5, CityPage.snapshot("cities", l, "city", "republic", names, List.of()).get("treasury").getAsDouble());
    }

    @Test void listsMembersClaimsAndOnlyThisCitysShops() {
        var o = CityPage.snapshot("cities", city(), "capital", "kingdom", names,
                List.of(shop("Goldgate", "diamond"), shop("Other", "gold_ingot"), shop(null, "stone")));
        assertEquals("Goldgate", o.get("name").getAsString());
        assertEquals(2, o.get("members").getAsJsonArray().size());
        assertEquals("Steve", o.get("members").getAsJsonArray().get(0).getAsString());
        assertEquals(2, o.get("claims").getAsInt());
        assertEquals(1, o.get("shops").getAsJsonArray().size());
        assertEquals("diamond", o.get("shops").getAsJsonArray().get(0).getAsJsonObject().get("item").getAsString());
    }

    @Test void stampAddsTheTimeAndGoneNamesTheCity() {
        var o = CityPage.snapshot("cities", city(), "city", "republic", names, List.of());
        assertTrue(CityPage.stamp(o, 42).contains("\"time_ms\":42"));
        assertTrue(CityPage.gone("cities", "Goldgate", 7).contains("\"gone\":true"));
    }
}
