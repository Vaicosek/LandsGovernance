package dev.abex.gov.core;

import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Server money rules (John 2026-11-14, economy-plan option B): 1% sale fee into the city treasury, weekly upkeep. */
class EconomyRulesTest {
    UUID mayor = UUID.randomUUID(), seller, buyer = UUID.randomUUID();
    GovData data; LandBook book; Land city; Phase1Test.FakeEconomy money; ShopService shops;
    Spot spot(int x) { return new Spot("world", x * 16 + 1, 70, 1, 0, 0); }
    ChunkPos inCity = spot(0).chunk(), wild = spot(9).chunk();

    @BeforeEach void setup() {
        data = new GovData(); book = new LandBook(data, Phase1Test.roles(), new ClaimSettings(3, 0));
        book.create(mayor, "City", spot(0), 0); city = book.land("City").orElseThrow();
        seller = mayor; // the city owner may open player shops on its land
        money = new Phase1Test.FakeEconomy(); book.setEconomy(money);
        shops = new ShopService(data, book, money);
        shops.setSaleFee(0.01);
        money.deposit(buyer, 1000);
    }

    @Test void playerShopSaleInACityPaysOnePercentIntoThatCityTreasury() {
        assertTrue(shops.create(seller, "world:1:64:1", inCity, "gold_ingot", 1, 250, -1, false, 0).ok());
        assertTrue(shops.buy(buyer, "world:1:64:1", 5).ok());
        assertEquals(750, money.balance(buyer), 1e-9);
        assertEquals(247.50, money.balance(seller), 1e-9);
        assertEquals(2.50, city.balance, 1e-9);
        assertEquals("Shop sale fee", city.ledger.get(city.ledger.size() - 1).reason());
    }

    @Test void noFeeOnWildernessAdminOrCityShopsAndZeroFeeChangesNothing() {
        book.setEconomy(money);
        // a wilderness shop: no city takes a fee
        UUID loner = UUID.randomUUID();
        assertTrue(shops.create(loner, "world:145:64:1", wild, "dirt", 1, 100, -1, false, 0).ok());
        assertTrue(shops.buy(buyer, "world:145:64:1", 1).ok());
        assertEquals(100, money.balance(loner), 1e-9);
        // a city shop already pays the treasury in full
        assertTrue(shops.create(mayor, "world:2:64:1", inCity, "stone", 1, 50, -1, true, 0).ok());
        assertTrue(shops.buy(buyer, "world:2:64:1", 2).ok());
        assertEquals(50, city.balance, 1e-9);
        // fee 0 = the old behaviour
        shops.setSaleFee(0);
        assertTrue(shops.create(seller, "world:3:64:1", inCity, "sand", 1, 100, -1, false, 0).ok());
        assertTrue(shops.buy(buyer, "world:3:64:1", 3).ok());
        assertEquals(100, money.balance(seller), 1e-9);
        assertEquals(50, city.balance, 1e-9);
    }

    @Test void feeRoundsToCentsAndBadFeesAreRefused() {
        assertTrue(shops.create(seller, "world:1:64:1", inCity, "gold_ingot", 1, 0.99, -1, false, 0).ok());
        assertTrue(shops.buy(buyer, "world:1:64:1", 5).ok());
        assertEquals(0.98, money.balance(seller), 1e-9);
        assertEquals(0.01, city.balance, 1e-9);
        assertThrows(IllegalArgumentException.class, () -> shops.setSaleFee(-0.01));
        assertThrows(IllegalArgumentException.class, () -> shops.setSaleFee(1));
        assertThrows(IllegalArgumentException.class, () -> shops.setSaleFee(Double.NaN));
    }

    @Test void ownerIsToldAboutTheFeeOnlyWhereItApplies() {
        assertTrue(shops.create(seller, "world:1:64:1", inCity, "gold_ingot", 1, 250, -1, false, 0).ok());
        assertEquals("Shop fee: each sale here pays 1% of the price to City's treasury; you receive the rest. "
                + "City shops, admin shops and shops outside a city pay no fee.", shops.feeNotice(data.shops.get("world:1:64:1")));
        assertTrue(shops.create(seller, "world:145:64:1", wild, "dirt", 1, 100, -1, false, 0).ok());
        assertNull(shops.feeNotice(data.shops.get("world:145:64:1")));
        shops.setSaleFee(0);
        assertNull(shops.feeNotice(data.shops.get("world:1:64:1")));
    }

    @Test void upkeepIsChargedOncePerPeriodNotDaily() {
        city.balance = 100;
        DayProcessor day = new DayProcessor(book, money, 10, 3, 3, (l, m) -> {});
        day.setUpkeepEveryDays(7);
        for (int i = 1; i <= 6; i++) day.runDay(i);
        assertEquals(100, city.balance, 1e-9, "no charge in the first six days");
        day.runDay(7);
        assertEquals(90, city.balance, 1e-9, "one chunk x 10 on day seven");
        for (int i = 8; i <= 13; i++) day.runDay(i);
        assertEquals(90, city.balance, 1e-9);
        day.runDay(14);
        assertEquals(80, city.balance, 1e-9);
        assertEquals("Upkeep", city.ledger.get(city.ledger.size() - 1).reason());
        assertThrows(IllegalArgumentException.class, () -> day.setUpkeepEveryDays(0));
    }

    @Test void zeroUpkeepNeverStrikesOrUnclaims() {
        DayProcessor day = new DayProcessor(book, money, 0, 3, 3, (l, m) -> {});
        day.setUpkeepEveryDays(7);
        for (int i = 1; i <= 30; i++) day.runDay(i);
        assertEquals(0, city.upkeepStrikes);
        assertEquals(1, city.chunks.size());
    }
}
