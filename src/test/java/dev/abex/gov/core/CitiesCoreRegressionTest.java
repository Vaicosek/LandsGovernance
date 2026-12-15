package dev.abex.gov.core;

import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class CitiesCoreRegressionTest {
    UUID owner = UUID.randomUUID(), member = UUID.randomUUID();
    LandBook book;
    Land city;
    Phase1Test.FakeEconomy money;
    ChunkPos chunk(int x) { return new ChunkPos("world", x, 0); }
    @BeforeEach void setup() {
        book = new LandBook(new GovData(), Phase1Test.roles(), new ClaimSettings(10, 0));
        assertTrue(book.create(owner, "City", chunk(0), 0).ok());
        city = book.land("City").orElseThrow();
        city.members.put(member, "Citizen");
        money = new Phase1Test.FakeEconomy();
        book.setEconomy(money);
    }
    @Test void deleteReturnsExactCentsOnce() {
        city.balance = 100.01;
        assertEquals("Deleted City. 100.01 returned to the owner.", book.delete(owner, "City", 1).message());
        assertEquals(100.01, money.balance(owner));
        assertEquals(0, city.balance);
        assertFalse(book.delete(owner, "City", 2).ok());
        assertEquals(100.01, money.balance(owner));
    }
    @Test void floatingPointResidueIsPaidAsCents() {
        city.balance = 0.1 + 0.2;
        assertEquals("Deleted City. 0.30 returned to the owner.", book.delete(owner, "City", 1).message());
        assertEquals(0.30, money.balance(owner));
        assertEquals(0, city.balance);
    }
    @Test void adminDeleteAlsoPaysOwner() {
        city.balance = 100;
        assertTrue(book.adminDelete("City", 1).ok());
        assertEquals(100, money.balance(owner));
        assertFalse(book.adminDelete("City", 2).ok());
        assertEquals(100, money.balance(owner));
    }
    @Test void zeroBalanceStillDeletes() {
        assertTrue(book.delete(owner, "City", 1).ok());
        assertTrue(book.landAt(chunk(0)).isEmpty());
    }
    @Test void noProviderRefusesPlayerDeleteAndAdminStillDropsBalance() {
        city.balance = 100;
        book.setEconomy(null);
        assertEquals(LandBook.MONEY_OFF, book.delete(owner, "City", 1).message());
        assertEquals(100, city.balance);
        assertTrue(city.ledger.isEmpty());
        assertTrue(book.adminDelete("City", 1).ok());
        assertEquals(0, city.balance);
        assertEquals(new LedgerEntry(1, owner, -100, "Balance dropped: no economy provider"), city.ledger.getFirst());
    }
    @Test void laterTreasuryFailureRetainsClaimsAndPaidEstatesWithoutDoublePay() {
        assertTrue(book.createEstate(owner, "Estate", member, new Spot("world", 1, 70, 1, 0, 0), 0).ok());
        Estate estate = book.estate("Estate").orElseThrow();
        estate.balance = 12;
        city.balance = 100;
        book.setEconomy(new EconomyPort() {
            public double balance(UUID id) { return money.balance(id); }
            public boolean withdraw(UUID id, double amount) { return money.withdraw(id, amount); }
            public void deposit(UUID id, double amount) {
                if (id.equals(owner)) throw new IllegalStateException("provider failed");
                money.deposit(id, amount);
            }
        });
        assertEquals("Treasury payout failed; city retained.", book.delete(owner, "City", 1).message());
        assertSame(city, book.landAt(chunk(0)).orElseThrow());
        assertSame(estate, book.estate("Estate").orElseThrow());
        assertEquals(member, city.plots.get(chunk(0).key()));
        assertEquals(100, city.balance);
        assertEquals(0, estate.balance);
        assertEquals(12, money.balance(member));
        assertEquals(1, estate.ledger.size());
        book.setEconomy(money);
        assertTrue(book.adminDelete("City", 2).ok());
        assertEquals(100, money.balance(owner));
        assertEquals(12, money.balance(member));
    }
    void charter() {
        book.setGuard(new Guard() {
            public boolean blockKick(String l, UUID u, long n) { return false; }
            public boolean blockDelete(String l) { return false; }
            public boolean blockTransfer(String l) { return false; }
            public boolean plotsLocked(String l) { return true; }
        });
    }
    @Test void charterPreventsUnclaimAndUpkeepFromErasingAnotherMembersLot() {
        assertTrue(book.claim(owner, chunk(1)).ok());
        assertTrue(book.givePlot(owner, chunk(1), member).ok());
        city.spawn = new Spot("world", 1, 70, 1, 0, 0);
        charter();
        assertEquals("You can't revoke this lot.", book.unclaim(owner, chunk(1)).message());
        assertTrue(book.unclaimNewest(city).isEmpty());
        assertEquals(member, city.plots.get(chunk(1).key()));
        book.setGuard(Guard.NONE);
        assertTrue(book.unclaim(owner, chunk(1)).ok());
        assertFalse(city.plots.containsKey(chunk(1).key()));
    }
    @Test void charterAllowsActorToUnclaimOwnLot() {
        assertTrue(book.claim(owner, chunk(1)).ok());
        assertTrue(book.givePlot(owner, chunk(1), owner).ok());
        charter();
        assertTrue(book.unclaim(owner, chunk(1)).ok());
    }
    @Test void charterProtectsEstateUnclaimToo() {
        assertTrue(book.claim(owner, chunk(1)).ok());
        assertTrue(book.createEstate(owner, "Estate", member, new Spot("world", 1, 70, 1, 0, 0), 0).ok());
        assertTrue(book.claimEstate(member, "Estate", chunk(1)).ok());
        charter();
        assertFalse(book.unclaimEstate(owner, "Estate", chunk(1)).ok());
        assertTrue(book.unclaimEstate(member, "Estate", chunk(1)).ok());
    }

    Estate fundedEstate(double balance) {
        assertTrue(book.createEstate(owner, "Estate", member, new Spot("world", 1, 70, 1, 0, 0), 0).ok());
        Estate estate = book.estate("Estate").orElseThrow(); estate.balance = balance; return estate;
    }
    void strictMoney() {
        book.setEconomy(new EconomyPort() {
            public double balance(UUID id) { return money.balance(id); }
            public boolean withdraw(UUID id, double amount) { return money.withdraw(id, amount); }
            public void deposit(UUID id, double amount) {
                if (!MoneyAmounts.positive(amount)) throw new IllegalArgumentException("not cents");
                money.deposit(id, amount);
            }
        });
    }
    Result removal(String action) {
        return switch (action) {
            case "kick" -> book.kick(owner, "City", member, 1);
            case "leave" -> book.leave(member, "City", 1);
            case "ban" -> book.ban(owner, "City", member, 1);
            case "estate" -> book.deleteEstate(member, "Estate", 1);
            default -> book.delete(owner, "City", 1);
        };
    }
    @Test void everyEstateRemovalRoundsAndClearsFullBalance() {
        for (String action : List.of("kick", "leave", "ban", "estate", "city")) {
            for (double balance : new double[]{0.1 + 0.2, 5.55e-17, 1.25}) {
                setup(); strictMoney(); Estate estate = fundedEstate(balance);
                assertTrue(removal(action).ok(), action);
                assertEquals(MoneyAmounts.cents(balance), money.balance(member));
                assertEquals(0, estate.balance);
                assertEquals(-balance, estate.ledger.getFirst().amount());
            }
        }
    }
    @Test void missingProviderRefusesEveryFundedEstateRemovalButAllowsZero() {
        for (String action : List.of("kick", "leave", "ban", "estate", "city")) {
            setup(); Estate estate = fundedEstate(5.55e-17); book.setEconomy(null);
            assertEquals(LandBook.MONEY_OFF, removal(action).message(), action);
            assertEquals(5.55e-17, estate.balance); assertTrue(estate.ledger.isEmpty());
            assertTrue(city.members.containsKey(member)); assertFalse(city.banned.contains(member));
            assertSame(estate, book.estate("Estate").orElseThrow());
            estate.balance = 0; assertTrue(removal(action).ok(), action);
        }
    }

}
