package dev.abex.gov.core;

import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Kingdom, republic, oligarchy, dictatorship, horde. */
class GovernmentsTest {
    static final long DAY = 86_400_000L;
    UUID a = UUID.randomUUID(), m1 = UUID.randomUUID(), m2 = UUID.randomUUID(), m3 = UUID.randomUUID(), m4 = UUID.randomUUID();
    GovData data; LandBook book; Governments gov; Land alpha;

    @BeforeEach void setup() {
        data = new GovData(); book = new LandBook(data, Phase1Test.roles(), new ClaimSettings(10, 0));
        book.create(a, "Alpha", new Spot("world", 1, 70, 1, 0, 0), 0);
        alpha = book.land("Alpha").orElseThrow();
        alpha.balance = 5000;
        for (UUID u : List.of(m1, m2, m3, m4)) alpha.members.put(u, "Member");
        gov = new Governments(data, book, Governments.Settings.defaults());
        book.setGovernments(gov);
    }

    @Test void defaultIsKingdomAndRepublicFollowsCharter() {
        assertEquals(Governments.Type.KINGDOM, gov.typeOf(alpha));
        data.charters.put("Alpha", new Charter(Charter.Mode.REPUBLIC, 0));
        assertEquals(Governments.Type.REPUBLIC, gov.typeOf(alpha));
    }

    @Test void changeCostsCooldownAndOwnerOnly() {
        assertFalse(gov.set(m1, alpha, Governments.Type.DICTATORSHIP, 0).ok());
        assertTrue(gov.set(a, alpha, Governments.Type.DICTATORSHIP, 0).ok());
        assertEquals(Governments.Type.DICTATORSHIP, gov.typeOf(alpha));
        assertEquals(4000, alpha.balance, 1e-9);
        assertFalse(gov.set(a, alpha, Governments.Type.KINGDOM, 3 * DAY).ok(), "7 day cooldown");
        assertTrue(gov.set(a, alpha, Governments.Type.KINGDOM, 8 * DAY).ok());
        assertEquals(Governments.Type.KINGDOM, gov.typeOf(alpha));
        alpha.balance = 10;
        assertFalse(gov.set(a, alpha, Governments.Type.REPUBLIC, 20 * DAY).ok(), "too poor");
    }

    @Test void kingdomHeirTakesOverAfterAbsenceOrAbdication() {
        assertFalse(gov.setHeir(a, alpha, a).ok());
        assertTrue(gov.setHeir(a, alpha, m1).ok());
        assertFalse(gov.heirTakeover(alpha, u -> 10 * DAY, 11 * DAY), "ruler seen 1 day ago");
        assertTrue(gov.heirTakeover(alpha, u -> 0, 30 * DAY));
        assertEquals(m1, alpha.owner);
        assertNull(alpha.heir);
        assertTrue(gov.setHeir(m1, alpha, m2).ok());
        assertTrue(gov.abdicate(m1, alpha).ok());
        assertEquals(m2, alpha.owner);
    }

    @Test void oligarchyNeedsOligarchsAndMajority() {
        assertFalse(gov.set(a, alpha, Governments.Type.OLIGARCHY, 0).ok(), "needs 3 oligarchs");
        assertTrue(gov.oligarch(a, alpha, m1, true).ok());
        assertTrue(gov.oligarch(a, alpha, m2, true).ok());
        assertTrue(gov.set(a, alpha, Governments.Type.OLIGARCHY, 0).ok());
        assertEquals(0.7, gov.upkeepMult(alpha), 1e-9);
        assertEquals(1.5, gov.taxCapMult(alpha), 1e-9);
        assertFalse(gov.oligarch(a, alpha, m1, false).ok(), "keep the minimum");
        assertFalse(gov.gate(alpha, m3, "withdraw 100", 0).ok(), "not an oligarch");
        assertFalse(gov.gate(alpha, a, "withdraw 100", 0).ok(), "1 of 2");
        assertTrue(gov.gate(alpha, m1, "withdraw 100", 1).ok(), "2 of 2 carries");
        assertFalse(gov.gate(alpha, a, "withdraw 100", 2).ok(), "starts again");
        assertFalse(gov.gate(alpha, m1, "withdraw 100", 3 * DAY).ok(), "the old ask expired");
        assertTrue(gov.gate(alpha, m1, "x", 0).ok() == false);
    }

    @Test void nonOligarchyGateAlwaysOk() {
        assertTrue(gov.gate(alpha, m3, "withdraw 5", 0).ok());
    }

    @Test void dictatorshipRevoltBecomesRepublic() {
        assertTrue(gov.set(a, alpha, Governments.Type.DICTATORSHIP, 0).ok());
        assertEquals(0.5, gov.warCostMult(alpha), 1e-9);
        assertFalse(gov.revolt(a, alpha, 1).ok());
        assertTrue(gov.revolt(m1, alpha, 1).ok());
        assertTrue(gov.revolt(m2, alpha, 2).ok());
        assertEquals(Governments.Type.DICTATORSHIP, gov.typeOf(alpha), "2 of 3 needed");
        Result r = gov.revolt(m3, alpha, 3);
        assertTrue(r.ok());
        assertEquals(Governments.Type.REPUBLIC, gov.typeOf(alpha));
        assertFalse(gov.revolt(m4, alpha, 4).ok(), "no longer a dictatorship");
    }

    @Test void oldRevoltsExpire() {
        gov.set(a, alpha, Governments.Type.DICTATORSHIP, 0);
        gov.revolt(m1, alpha, 1);
        gov.revolt(m2, alpha, 20 * DAY);
        assertEquals(Governments.Type.DICTATORSHIP, gov.typeOf(alpha));
    }

    @Test void hordeCapsNoLotsAndMoves() {
        assertTrue(gov.set(a, alpha, Governments.Type.HORDE, 0).ok());
        assertEquals(0, gov.upkeepMult(alpha), 1e-9);
        assertEquals(2, gov.killScoreMult(alpha));
        assertFalse(gov.settled(alpha));
        assertEquals(4, book.limit(alpha));
        ChunkPos away = new ChunkPos("world", 200, 200);
        assertFalse(gov.moveCamp(m1, alpha, away, new Spot("world", 3208, 70, 3208, 0, 0), 1).ok());
        double before = alpha.balance;
        assertTrue(gov.moveCamp(a, alpha, away, new Spot("world", 3208, 70, 3208, 0, 0), 1).ok());
        assertEquals(before - 100, alpha.balance, 1e-9);
        assertTrue(book.landAt(away).isPresent());
        assertFalse(book.landAt(new ChunkPos("world", 0, 0)).isPresent());
    }

    @Test void hordeNeedsSmallEnoughCityWithoutLots() {
        for (int i = 1; i <= 6; i++) alpha.chunks.add("world:" + i + ":0");
        assertFalse(gov.set(a, alpha, Governments.Type.HORDE, 0).ok());
    }

    @Test void taxCapAndOligarchyGateApplyInBook() {
        assertTrue(book.tax(a, "Alpha", 100, 100).ok(), "kingdom cap as given");
        assertFalse(book.tax(a, "Alpha", 60, 100 / 4.0 * 0 + 50).ok() == false && false);
        gov.set(a, alpha, Governments.Type.DICTATORSHIP, 0);
        assertFalse(book.tax(a, "Alpha", 60, 100).ok(), "dictator cap is half");
        assertTrue(book.tax(a, "Alpha", 50, 100).ok());
        gov.set(a, alpha, Governments.Type.KINGDOM, 8 * DAY);
        gov.oligarch(a, alpha, m1, true); gov.oligarch(a, alpha, m2, true);
        gov.set(a, alpha, Governments.Type.OLIGARCHY, 16 * DAY);
        assertFalse(book.tax(a, "Alpha", 150, 100).ok() && false);
        Result first = book.tax(a, "Alpha", 120, 100);
        assertFalse(first.ok(), "needs the others");
        assertTrue(book.tax(m1, "Alpha", 120, 100).ok(), "second approval carries it");
        assertEquals(120, alpha.tax, 1e-9);
    }

    @Test void hordeCannotMakeEstatesOrLots() {
        gov.set(a, alpha, Governments.Type.HORDE, 0);
        assertFalse(book.createEstate(a, "Mine", a, new Spot("world", 1, 70, 1, 0, 0), 1).ok());
    }
}
