package dev.abex.gov.core;

import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Towny gap 5: PlaceholderAPI values and the web map data. */
class PlaceholdersAndMapTest {
    UUID mayor = UUID.randomUUID(), citizen = UUID.randomUUID(), loner = UUID.randomUUID(), rival = UUID.randomUUID();
    GovData data; LandBook book; Wars wars; Placeholders ph; Land city;
    ChunkPos at(int x) { return new ChunkPos("world", x, 0); }

    @BeforeEach void setup() {
        data = new GovData();
        book = new LandBook(data, Phase1Test.roles(), new ClaimSettings(10, 0));
        book.create(mayor, "Capital", at(0), 0); book.claim(mayor, at(1));
        book.create(rival, "Rival", at(20), 0);
        city = book.land("Capital").orElseThrow();
        city.members.put(citizen, "Citizen"); city.balance = 1234.5;
        city.lots.put(at(1).key(), new Lot()); city.lots.get(at(1).key()).price = 50;
        wars = new Wars(data, book, Wars.Settings.defaults());
        ph = new Placeholders(book, null, wars, u -> u.equals(mayor) ? "Mayor" : "Someone");
    }

    @Test void values() {
        assertEquals("Capital", ph.value(citizen, at(0), "city"));
        assertEquals("Citizen", ph.value(citizen, at(0), "role"));
        assertEquals("1234.50", ph.value(citizen, null, "treasury"));
        assertEquals("2", ph.value(citizen, null, "members"));
        assertEquals("2", ph.value(citizen, null, "chunks"));
        assertEquals("", ph.value(loner, at(5), "city"), "no city: empty");
        assertEquals("Wilderness", ph.value(loner, at(5), "here"));
        assertEquals("Capital", ph.value(loner, at(0), "here"));
        assertEquals("Mayor", ph.value(loner, at(0), "here_owner"));
        assertEquals("For sale 50.00", ph.value(loner, at(1), "lot"));
        assertEquals("", ph.value(loner, null, "here"), "offline: no position");
        assertNull(ph.value(loner, null, "nonsense"));
        assertEquals("", ph.value(citizen, null, "war"));
        city.balance = 5000;
        assertTrue(wars.declare(mayor, "Rival", 0).ok());
        assertEquals("War declared: Rival", ph.value(citizen, null, "war"));
        assertEquals("War declared: Capital", ph.value(rival, null, "war"));
        city.ruinedAt = 5;
        assertEquals("Ruins of Capital", ph.value(loner, at(0), "here"));
    }

    @Test void mapData() {
        city.outposts.add(at(1).key());
        Map<String, List<MapData.City>> m = MapData.build(data, null, wars, u -> "P");
        List<MapData.City> w = m.get("world");
        assertEquals(List.of("Capital", "Rival"), w.stream().map(MapData.City::name).toList());
        MapData.City c = w.get(0);
        assertEquals(2, c.chunks().size());
        assertEquals(1, c.forSale().size());
        assertEquals(1, c.outposts().size());
        assertFalse(c.atWar());
        assertEquals(MapData.colour("Capital"), c.colour());
        String json = new com.google.gson.Gson().toJson(m);
        assertTrue(json.contains("\"forSale\":[[1,0]]"), json);
    }
}
