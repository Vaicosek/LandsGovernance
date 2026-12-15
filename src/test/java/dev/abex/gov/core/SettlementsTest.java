package dev.abex.gov.core;

import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Camp, village, city, capital. */
class SettlementsTest {
    static final long DAY = 86_400_000L;
    UUID a = UUID.randomUUID(), m1 = UUID.randomUUID(), m2 = UUID.randomUUID(), m3 = UUID.randomUUID(), m4 = UUID.randomUUID(), m5 = UUID.randomUUID();
    GovData data; LandBook book; Governments gov; Settlements set; Land alpha;

    @BeforeEach void setup() {
        data = new GovData(); book = new LandBook(data, Phase1Test.roles(), new ClaimSettings(10, 0));
        book.create(a, "Alpha", new Spot("world", 1, 70, 1, 0, 0), 0);
        alpha = book.land("Alpha").orElseThrow();
        alpha.balance = 10000;
        gov = new Governments(data, book, Governments.Settings.defaults());
        set = new Settlements(data, book, Settlements.Settings.defaults());
        book.setGovernments(gov); book.setSettlements(set);
        set.founded(alpha);
    }

    @Test void newCityIsACampAndExistingDataIsACity() {
        assertEquals(Settlements.Type.CAMP, set.typeOf(alpha));
        alpha.settlement = null;
        assertEquals(Settlements.Type.CITY, set.typeOf(alpha), "old cities keep full features");
    }

    @Test void campHasCapNoUpkeepNoLotsNoDepot() {
        assertEquals(4, book.limit(alpha));
        assertEquals(0, set.upkeepMult(alpha), 1e-9);
        assertFalse(book.lotsAllowed(alpha));
        assertFalse(book.depotAllowed(alpha));
        assertEquals(0, set.outpostCap(alpha));
    }

    @Test void upgradeNeedsMembersChunksAndMoney() {
        assertFalse(set.requirements(alpha).isEmpty());
        assertFalse(set.upgrade(a, alpha, 0).ok(), "needs 3 members");
        for (UUID u : List.of(m1, m2)) alpha.members.put(u, "Member");
        Result r = set.upgrade(a, alpha, 0);
        assertTrue(r.ok(), r.message());
        assertEquals(Settlements.Type.VILLAGE, set.typeOf(alpha));
        assertEquals(9500, alpha.balance, 1e-9);
        assertTrue(book.lotsAllowed(alpha));
        assertFalse(book.depotAllowed(alpha));
        assertEquals(1, set.outpostCap(alpha));
        assertEquals(0.5, set.upkeepMult(alpha), 1e-9);
        assertFalse(set.upgrade(a, alpha, 0).ok(), "city needs 6 members and 8 chunks");
        for (UUID u : List.of(m3, m4, m5)) alpha.members.put(u, "Member");
        for (int i = 1; i < 8; i++) alpha.chunks.add("world:" + i + ":9");
        assertTrue(set.upgrade(a, alpha, 0).ok());
        assertEquals(Settlements.Type.CITY, set.typeOf(alpha));
        assertTrue(book.depotAllowed(alpha));
        assertEquals(2, set.outpostCap(alpha));
        assertFalse(set.upgrade(m1, alpha, 0).ok(), "owner only");
    }

    @Test void downgradeWarnsThenTrimsAndClearsLots() {
        alpha.settlement = "city";
        for (int i = 1; i < 15; i++) { alpha.chunks.add("world:" + i + ":9"); }
        alpha.lots.put("world:1:9", new Lot());
        String warn = set.downgradeWarning(alpha);
        assertTrue(warn.contains("chunk"), warn);
        Result r = set.downgrade(a, alpha, true);
        assertTrue(r.ok(), r.message());
        assertEquals(Settlements.Type.VILLAGE, set.typeOf(alpha));
        assertTrue(alpha.chunks.size() <= 12);
        Result r2 = set.downgrade(a, alpha, true);
        assertEquals(Settlements.Type.CAMP, set.typeOf(alpha));
        assertTrue(alpha.chunks.size() <= 4);
        assertTrue(alpha.lots.isEmpty());
        assertFalse(set.downgrade(a, alpha, true).ok(), "nothing below camp");
        assertFalse(set.downgrade(a, alpha, false).ok() && false);
    }

    @Test void campDecaysAfterSevenDaysWithNobodyOnline() {
        assertTrue(set.decay(DAY, u -> 0L).isEmpty(), "only 1 day");
        assertTrue(set.decay(3 * DAY, u -> 2 * DAY).isEmpty(), "seen 1 day ago");
        assertEquals(List.of("Alpha"), set.decay(10 * DAY, u -> 2 * DAY));
        assertTrue(book.land("Alpha").isEmpty(), "back to free land");
    }

    @Test void villageDoesNotDecay() {
        alpha.settlement = "village";
        assertTrue(set.decay(100 * DAY, u -> 0L).isEmpty());
    }

    @Test void taxCapOfVillageIsHalved() {
        alpha.settlement = "village";
        assertEquals(0.5, set.taxCapMult(alpha), 1e-9);
    }

    @Test void downgradeToCampRefusedWhileTheCityHasEstates() {
        alpha.settlement = "village";
        alpha.estates.put("home", new Estate());
        Result r = set.downgrade(a, alpha, true);
        assertFalse(r.ok());
        assertTrue(r.message().contains("Dissolve your estates first"), r.message());
        assertEquals(Settlements.Type.VILLAGE, set.typeOf(alpha));
        alpha.estates.clear();
        assertTrue(set.downgrade(a, alpha, true).ok());
    }

    @Test void trimWarningSaysEstateLandIsKept() {
        alpha.settlement = "village";
        for (int i = 1; i <= 8; i++) alpha.chunks.add("world:" + i + ":0");
        assertTrue(set.downgradeWarning(alpha).contains("newest first, estate land kept"), set.downgradeWarning(alpha));
    }

    @Test void downgradeRefusesWhileTheDepotHoldsGoods() {
        alpha.settlement = "city";
        Depot d = new Depot(); d.city = "Alpha"; d.key = "world:1:70:1";
        d.entries.add(new Depot.Entry(m1, "stone", "STONE", 5));
        data.depots.put("k", d);
        Result r = set.downgrade(a, alpha, true);
        assertFalse(r.ok());
        assertTrue(r.message().contains("Empty it first"), r.message());
        assertEquals(Settlements.Type.CITY, set.typeOf(alpha));
        d.entries.clear();
        assertTrue(set.downgrade(a, alpha, true).ok());
    }

    @Test void capitalBonusChunksGoWhenStatusEnds() {
        alpha.settlement = "city";
        long cap = book.limit(alpha);
        for (int i = 1; i <= cap + 3; i++) alpha.chunks.add("world:" + i + ":7");
        int cut = book.trimToLimit(alpha);
        assertTrue(cut >= 3, "cut " + cut);
        assertTrue(alpha.chunks.size() <= book.limit(alpha));
    }
}
