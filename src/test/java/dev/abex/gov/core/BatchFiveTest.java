package dev.abex.gov.core;

import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Fix batch 5: depot cleanup on delete, ruin keeps the treasury minus debt. */
class BatchFiveTest {
    UUID mayor = UUID.randomUUID(), supplier = UUID.randomUUID();
    GovData data; LandBook book; Land city; Ruins ruins; Phase1Test.FakeEconomy money;
    ChunkPos at(int x) { return new ChunkPos("world", x, 0); }

    @BeforeEach void setup() {
        data = new GovData(); book = new LandBook(data, Phase1Test.roles(), new ClaimSettings(10, 0));
        assertTrue(book.create(mayor, "Fallen", at(0), 0).ok());
        city = book.land("Fallen").orElseThrow();
        money = new Phase1Test.FakeEconomy(); book.setEconomy(money);
        ruins = new Ruins(data, book, money, new Ruins.Settings(30 * 86_400_000L, 7 * 86_400_000L, 0));
    }

    Depot depot() {
        Depot d = new Depot(); d.key = "world:1:64:1"; d.city = "Fallen"; d.creator = mayor;
        d.deposit(supplier, "stone", "STONE", 10);
        data.depots.put(d.key, d); return d;
    }

    @Test void deletingACityRemovesItsDepotAndTellsSuppliers() {
        depot();
        assertTrue(book.delete(mayor, "Fallen", 0).ok());
        assertTrue(data.depots.isEmpty());
        assertTrue(data.depotNotices.get(supplier).contains("Fallen"));
    }

    @Test void adminDeleteAlsoRemovesTheDepot() {
        depot();
        assertTrue(book.adminDelete("Fallen", 0).ok());
        assertTrue(data.depots.isEmpty());
    }

    @Test void otherCitiesDepotsStay() {
        Depot d = depot(); d.city = "Elsewhere";
        assertTrue(book.delete(mayor, "Fallen", 0).ok());
        assertEquals(1, data.depots.size());
    }

    @Test void ruinKeepsTreasuryAndReclaimPaysItBack() {
        city.balance = 120;
        ruins.ruin(city, 1, "test");
        assertEquals(120, city.balance, 1e-9);
        double before = money.balance(mayor);
        assertTrue(ruins.reclaim(mayor, "Fallen", 2).ok());
        assertEquals(before + 120, money.balance(mayor), 1e-9);
        assertEquals(0, city.balance, 1e-9);
    }

    @Test void ruinDropsDebtButKeepsNothingNegative() {
        city.balance = -40;
        ruins.ruin(city, 1, "test");
        assertEquals(0, city.balance, 1e-9);
    }

    @Test void adminShopsCannotCreateABuySellLoop() {
        ShopService shops = new ShopService(data, book, money);
        assertTrue(shops.create(mayor, "world:1:64:1", at(0), "DIAMOND", 1, 10, -1, false, true, true, 0).ok(), "players pay 10");
        assertFalse(shops.create(mayor, "world:2:64:1", at(0), "DIAMOND", 1, -1, 12, false, true, true, 0).ok(), "players would get 12");
        assertTrue(shops.create(mayor, "world:3:64:1", at(0), "DIAMOND", 1, -1, 8, false, true, true, 0).ok());
        assertFalse(shops.create(mayor, "world:5:64:1", at(0), "DIAMOND", 1, 7, -1, false, true, true, 0).ok(), "7 < 8 refused");
        assertTrue(shops.create(mayor, "world:6:64:1", at(0), "GOLD_INGOT", 1, -1, 50, false, true, true, 0).ok(), "other items unaffected");
    }
}
