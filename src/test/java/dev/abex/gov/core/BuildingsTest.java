package dev.abex.gov.core;

import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Special buildings (John 2026-11-17): requirements, repeats, breaking, overlap, war lock, Town Hall level cap, fee bonus, citizen market. */
class BuildingsTest {
    UUID a = UUID.randomUUID(), b = UUID.randomUUID();
    GovData data; LandBook book; Buildings buildings; Land alpha, beta;

    static Map<String, Integer> req(Object... kv) {
        Map<String, Integer> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], (Integer) kv[i + 1]);
        return m;
    }

    static Buildings.Type type(String id, double points, Map<String, Integer>... alts) {
        Buildings.Type t = new Buildings.Type(); t.id = id; t.name = id; t.points = points; t.require = new ArrayList<>(List.of(alts));
        return t;
    }

    @BeforeEach void setup() {
        data = new GovData(); book = new LandBook(data, Phase1Test.roles(), new ClaimSettings(100, 4));
        assertTrue(book.create(a, "Alpha", new Spot("world", 1, 70, 1, 0, 0), 0).ok());
        assertTrue(book.create(b, "Beta", new Spot("world", 500, 70, 1, 0, 0), 0).ok());
        alpha = book.land("Alpha").orElseThrow(); beta = book.land("Beta").orElseThrow();
        Buildings.Rules rules = new Buildings.Rules();
        rules.types.put("town_hall", type("town_hall", 40, req("LECTERN", 1, "BELL", 1, "*_BANNER", 4)));
        rules.types.put("barracks", type("barracks", 20, req("*_BED", 4, "ARMOR_STAND", 2, "SMITHING_TABLE", 1)));
        Buildings.Type market = type("market", 15, req("BARREL|CHEST", 6, "*_SIGN", 3)); market.shopFeeMult = 0.5; market.market = true;
        rules.types.put("market", market);
        Buildings.Type citizen = type("citizen_market", 25, req("$CITIZEN_SHOPS", 4)); citizen.citizenMarket = true; citizen.market = true; citizen.shopFeeMult = 0.6;
        rules.types.put("citizen_market", citizen);
        rules.types.put("religion", type("religion", 15, req("BELL", 1, "CANDLE", 2), req("LECTERN|ENCHANTING_TABLE", 1, "CANDLE", 4)));
        Buildings.Type tower = type("watchtower", 10, req("BELL", 1)); tower.minHeight = 20; tower.enabled = false;
        rules.types.put("watchtower", tower);
        Buildings.Type tall = type("lookout", 10, req("BELL", 1)); tall.minHeight = 20;
        rules.types.put("lookout", tall);
        buildings = new Buildings(data, book, rules);
    }

    Building box(int x, int z) { Building bx = new Building(); bx.world = "world"; bx.minX = x; bx.maxX = x + 5; bx.minY = 60; bx.maxY = 66; bx.minZ = z; bx.maxZ = z + 5; return bx; }

    @Test void registersWhenTheRequiredBlocksAreThere() {
        Result lack = buildings.register(alpha, a, "town_hall", box(0, 0), req("LECTERN", 1, "BELL", 1, "WHITE_BANNER", 2), 6, 0);
        assertFalse(lack.ok());
        assertTrue(lack.message().contains("2 more banner"), lack.message());
        Result ok = buildings.register(alpha, a, "town_hall", box(0, 0), req("LECTERN", 1, "BELL", 1, "WHITE_BANNER", 2, "RED_BANNER", 2), 6, 0);
        assertTrue(ok.ok(), ok.message());
        assertEquals(1, alpha.buildings.size());
        assertEquals(40, buildings.points(alpha), 0.001);
    }

    @Test void wildcardAndAlternativesAndEitherMaterial() {
        assertTrue(buildings.register(alpha, a, "barracks", box(0, 0), req("RED_BED", 2, "BLUE_BED", 2, "ARMOR_STAND", 2, "SMITHING_TABLE", 1), 6, 0).ok());
        assertTrue(buildings.register(alpha, a, "market", box(10, 0), req("BARREL", 3, "CHEST", 3, "OAK_SIGN", 2, "BIRCH_WALL_SIGN", 1), 6, 0).ok());
        assertTrue(buildings.register(alpha, a, "religion", box(20, 0), req("BELL", 1, "CANDLE", 2), 6, 0).ok(), "bell + 2 candles");
        assertTrue(buildings.register(alpha, a, "religion", box(30, 0), req("ENCHANTING_TABLE", 1, "CANDLE", 4), 6, 0).ok(), "altar + 4 candles");
        assertFalse(buildings.register(alpha, a, "religion", box(40, 0), req("CANDLE", 3), 6, 0).ok());
    }

    @Test void repeatsGiveHalfThenAQuarter() {
        for (int i = 0; i < 4; i++)
            assertTrue(buildings.register(alpha, a, "religion", box(i * 10, 0), req("BELL", 1, "CANDLE", 2), 6, 0).ok());
        assertEquals(15 + 7.5 + 3.75 + 3.75, buildings.points(alpha), 0.001);
    }

    @Test void aBrokenBuildingGivesNoPointsAndThenWorksAgain() {
        buildings.register(alpha, a, "town_hall", box(0, 0), req("LECTERN", 1, "BELL", 1, "WHITE_BANNER", 4), 6, 0);
        Building th = alpha.buildings.get(0);
        Optional<String> msg = buildings.recheck(alpha, th, req("LECTERN", 1, "WHITE_BANNER", 4), 6);
        assertTrue(msg.isPresent() && msg.get().contains("is broken") && msg.get().contains("bell"), msg.toString());
        assertTrue(th.broken);
        assertEquals(0, buildings.points(alpha), 0.001);
        assertEquals(2, buildings.levelCap(alpha), "the Town Hall stopped working");
        assertTrue(buildings.recheck(alpha, th, req("LECTERN", 1, "WHITE_BANNER", 4), 6).isEmpty(), "no repeat message while it stays broken");
        assertTrue(buildings.recheck(alpha, th, req("LECTERN", 1, "BELL", 1, "WHITE_BANNER", 4), 6).get().contains("works again"));
        assertEquals(40, buildings.points(alpha), 0.001);
    }

    @Test void aBrokenBuildingDoesNotCountForTheRepeatOrder() {
        buildings.register(alpha, a, "religion", box(0, 0), req("BELL", 1, "CANDLE", 2), 6, 0);
        buildings.register(alpha, a, "religion", box(10, 0), req("BELL", 1, "CANDLE", 2), 6, 0);
        buildings.recheck(alpha, alpha.buildings.get(0), req("CANDLE", 2), 6);
        assertEquals(15, buildings.points(alpha), 0.001, "the second one now counts as the first");
    }

    @Test void noOverlapEvenWithAnotherCity() {
        assertTrue(buildings.register(alpha, a, "religion", box(0, 0), req("BELL", 1, "CANDLE", 2), 6, 0).ok());
        Result r = buildings.register(alpha, a, "religion", box(3, 3), req("BELL", 1, "CANDLE", 2), 6, 0);
        assertFalse(r.ok()); assertTrue(r.message().contains("overlaps"), r.message());
        assertFalse(buildings.register(beta, b, "religion", box(3, 3), req("BELL", 1, "CANDLE", 2), 6, 0).ok(), "not inside another city's building");
        assertTrue(buildings.register(beta, b, "religion", box(100, 100), req("BELL", 1, "CANDLE", 2), 6, 0).ok());
    }

    @Test void noRegisteringOrRemovingDuringAWar() {
        assertTrue(buildings.register(alpha, a, "religion", box(0, 0), req("BELL", 1, "CANDLE", 2), 6, 0).ok());
        buildings.inWar = l -> l == alpha;
        Result r = buildings.register(alpha, a, "religion", box(20, 0), req("BELL", 1, "CANDLE", 2), 6, 0);
        assertFalse(r.ok()); assertTrue(r.message().contains("at war"), r.message());
        assertFalse(buildings.remove(alpha, alpha.buildings.get(0).id).ok(), "can't be moved (removed) either");
        buildings.inWar = l -> false;
        assertTrue(buildings.remove(alpha, alpha.buildings.get(0).id).ok());
        assertTrue(alpha.buildings.isEmpty());
    }

    @Test void townHallUnlocksLevelThreeAndUp() {
        Development dev = new Development(data, book, new Development.Rules());
        dev.levelCap = buildings::levelCap; dev.buildings = buildings::points;
        for (int i = 0; i < 40; i++) { String ck = "world:" + i + ":0"; alpha.chunks.add(ck); dev.placed(alpha, ck, 5000); }
        assertEquals(2, dev.level(alpha, 400L * 86_400_000L), "without a Town Hall the level stops at 2");
        buildings.register(alpha, a, "town_hall", box(0, 0), req("LECTERN", 1, "BELL", 1, "WHITE_BANNER", 4), 6, 0);
        assertEquals(5, dev.level(alpha, 400L * 86_400_000L));
    }

    @Test void marketLowersTheShopFeeAndBrokenOnesDont() {
        assertEquals(1, buildings.shopFeeMult(alpha), 0.001);
        buildings.register(alpha, a, "market", box(0, 0), req("BARREL", 6, "OAK_SIGN", 3), 6, 0);
        assertEquals(0.5, buildings.shopFeeMult(alpha), 0.001);
        buildings.recheck(alpha, alpha.buildings.get(0), req("BARREL", 2), 6);
        assertEquals(1, buildings.shopFeeMult(alpha), 0.001);
    }

    @Test void citizenMarketNeedsFourDifferentCitizensShops() {
        Building bx = box(0, 0);
        UUID same = UUID.randomUUID();
        for (int i = 0; i < 4; i++) shop("world:" + (1 + i) + ":62:1", same);
        Result r = buildings.register(alpha, a, "citizen_market", bx, req(), 6, 0);
        assertFalse(r.ok()); assertTrue(r.message().contains("3 more"), r.message());
        for (int i = 0; i < 3; i++) shop("world:" + (1 + i) + ":62:2", UUID.randomUUID());
        assertTrue(buildings.register(alpha, a, "citizen_market", box(0, 0), req(), 6, 0).ok());
        assertTrue(buildings.citizenMarketOf(alpha).isPresent());
        shop("world:900:62:900", UUID.randomUUID()); // outside the box: not counted
        assertEquals(4, buildings.citizenShops(alpha.buildings.get(0)).size());
    }

    void shop(String key, UUID owner) {
        Shop s = new Shop(); s.key = key; s.owner = owner; s.city = null; s.item = "minecraft:stone"; s.qty = 1;
        data.shops.put(key, s);
    }

    @Test void heightAndDisabledTypes() {
        assertFalse(buildings.register(alpha, a, "watchtower", box(0, 0), req("BELL", 1), 25, 0).ok(), "disabled in config");
        Result low = buildings.register(alpha, a, "lookout", box(0, 0), req("BELL", 1), 12, 0);
        assertFalse(low.ok()); assertTrue(low.message().contains("20 blocks tall"), low.message());
        assertTrue(buildings.register(alpha, a, "lookout", box(0, 0), req("BELL", 1), 22, 0).ok());
        assertFalse(buildings.register(alpha, a, "nothing", box(50, 0), req(), 6, 0).ok());
    }

    @Test void relevantMaterialsAreFilteredForBlockBreaks() {
        assertTrue(buildings.relevant("BELL"));
        assertTrue(buildings.relevant("PINK_BED"));
        assertFalse(buildings.relevant("DIRT"));
    }

    @org.junit.jupiter.api.Test void harborBoatsPerHourIgnoreWhoAsks() {
        java.util.List<Long> t = new java.util.ArrayList<>();
        for (int i = 0; i < 6; i++) { org.junit.jupiter.api.Assertions.assertFalse(Buildings.harborLimited(t, 1000L * i, 6)); t.add(1000L * i); }
        org.junit.jupiter.api.Assertions.assertTrue(Buildings.harborLimited(t, 10_000, 6), "the 7th boat in the hour is refused");
        org.junit.jupiter.api.Assertions.assertFalse(Buildings.harborLimited(t, 3_700_000, 6), "an hour later the old ones drop off");
        org.junit.jupiter.api.Assertions.assertFalse(Buildings.harborLimited(new java.util.ArrayList<>(), 0, 0), "0 = no limit");
    }

    @org.junit.jupiter.api.Test void harborBoatCooldownAndCap() {
        org.junit.jupiter.api.Assertions.assertEquals(0, Buildings.boatWaitSeconds(0, 100_000, 60_000));
        org.junit.jupiter.api.Assertions.assertEquals(20, Buildings.boatWaitSeconds(50_000, 90_000, 60_000));
        org.junit.jupiter.api.Assertions.assertTrue(Buildings.boatCapReached(3, 3));
        org.junit.jupiter.api.Assertions.assertFalse(Buildings.boatCapReached(2, 3));
        org.junit.jupiter.api.Assertions.assertFalse(Buildings.boatCapReached(9, 0), "0 = no cap");
    }
}
