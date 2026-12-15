package dev.abex.gov.core;

import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Fix list round 3: war locks the treasury, city-shop payouts share the daily cap, an unpaid rent day ends the rental. */
class FixBatch3Test {
    UUID mayor = UUID.randomUUID(), officer = UUID.randomUUID(), alt = UUID.randomUUID();
    GovData data; LandBook book; Land city; Phase1Test.FakeEconomy money; ShopService shops; Bank bank; Lots lots;
    Spot spot(int x) { return new Spot("world", x * 16 + 1, 70, 1, 0, 0); }
    ChunkPos inCity = spot(0).chunk();
    boolean war;
    List<String> told = new ArrayList<>();

    @BeforeEach void setup() {
        data = new GovData(); book = new LandBook(data, Phase1Test.roles(), new ClaimSettings(3, 0));
        book.create(mayor, "City", spot(0), 0); city = book.land("City").orElseThrow();
        book.invite(mayor, "City", officer, 0); book.join(officer, "City", 0); city.members.put(officer, "Count");
        money = new Phase1Test.FakeEconomy(); book.setEconomy(money);
        shops = new ShopService(data, book, money);
        shops.cityShopLimits(0.2, c -> war, (c, m) -> told.add(m));
        bank = new Bank(book, money); bank.withdrawShare(0.2); bank.atWar(c -> war);
        lots = new Lots(data, book, money);
        city.balance = 1000;
    }

    @Test void warLocksWithdrawalsEvenForTheOwner() {
        assertTrue(bank.withdraw(mayor, "City", 100, 0).ok());
        war = true;
        assertFalse(bank.withdraw(mayor, "City", 100, 1).ok(), "owner too");
        assertFalse(bank.withdraw(officer, "City", 10, 1).ok());
        war = false;
        assertTrue(bank.withdraw(mayor, "City", 100, 2).ok());
    }

    @Test void cityShopPayoutsCountAgainstTheSettersDailyCap() {
        assertTrue(shops.create(officer, "world:1:64:1", inCity, "dirt", 1, 1, 150, true, 0).ok());
        assertTrue(shops.sell(alt, "world:1:64:1", 0).ok(), "150 <= 20% of 1000");
        assertFalse(shops.sell(alt, "world:1:64:1", 1).ok(), "the second 150 would pass 20% of what the treasury held: capped");
        assertEquals(850, city.balance, 1e-9);
        assertFalse(told.isEmpty(), "payouts of a member below owner are announced");
        assertFalse(bank.withdraw(officer, "City", 100, 2).ok(), "withdrawals share the same cap");
    }

    @Test void cityShopStopsPayingDuringAWar() {
        assertTrue(shops.create(mayor, "world:1:64:1", inCity, "dirt", 1, 1, 5, true, 0).ok());
        war = true;
        assertFalse(shops.sell(alt, "world:1:64:1", 0).ok());
        assertEquals(1000, city.balance, 1e-9);
    }

    @Test void anUnpaidRentDayEndsTheRentalAtOnce() {
        city.members.put(alt, "Citizen");
        assertTrue(lots.rent(mayor, spot(0).chunk(), 20).ok());
        money.deposit(alt, 20);
        assertTrue(lots.buy(alt, spot(0).chunk(), 0).ok(), "pays the first day");
        assertEquals(alt, city.plots.get(spot(0).chunk().key()));
        lots.rentDay(1_000, (c, m) -> {});
        assertNull(city.plots.get(spot(0).chunk().key()), "no money on the next day: the rental ends, no 3-day grace");
    }
}
