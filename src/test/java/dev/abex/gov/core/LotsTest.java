package dev.abex.gov.core;

import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Towny gap 2: lots for sale and rent, lot types. */
class LotsTest {
    UUID mayor = UUID.randomUUID(), citizen = UUID.randomUUID(), member = UUID.randomUUID(), outsider = UUID.randomUUID();
    GovData data; LandBook book; Land city; Lots lots; Phase1Test.FakeEconomy money;
    ChunkPos at(int x) { return new ChunkPos("world", x, 0); }

    @BeforeEach void setup() {
        data = new GovData();
        book = new LandBook(data, Phase1Test.roles(), new ClaimSettings(10, 0));
        assertTrue(book.create(mayor, "Town", at(0), 0).ok());
        for (int x = 1; x < 5; x++) assertTrue(book.claim(mayor, at(x)).ok());
        city = book.land("Town").orElseThrow();
        city.members.put(citizen, "Citizen"); city.members.put(member, "Member");
        money = new Phase1Test.FakeEconomy(); book.setEconomy(money);
        lots = new Lots(data, book, money);
        money.deposit(citizen, 1000); money.deposit(outsider, 1000); money.deposit(member, 5);
    }

    @Test void cityLotSaleGoesToTheTreasury() {
        assertFalse(lots.sell(citizen, at(1), 100).ok(), "a citizen has no PLOTS permission");
        assertTrue(lots.sell(mayor, at(1), 100).ok());
        assertFalse(lots.buy(outsider, at(1), 0).ok(), "outsiders can't buy a normal lot");
        assertFalse(lots.buy(member, at(1), 0).ok(), "too poor");
        Result r = lots.buy(citizen, at(1), 0);
        assertTrue(r.ok(), r.message());
        assertEquals(citizen, city.plots.get(at(1).key()));
        assertEquals(900, money.balance(citizen), 1e-9);
        assertEquals(100, city.balance, 1e-9);
        assertFalse(city.lots.containsKey(at(1).key()), "a sold default lot leaves no record");
        assertTrue(book.can(citizen, at(1), Perm.BUILD));
        assertFalse(book.can(mayor, at(1), Perm.BUILD), "the lot is private now");
        assertFalse(lots.buy(mayor, at(1), 0).ok(), "no longer on sale");
    }

    @Test void holderResellsToAnotherMemberAndIsPaid() {
        book.givePlot(mayor, at(2), citizen);
        assertFalse(lots.sell(mayor, at(2), 50).ok(), "only the holder sells a held lot");
        assertTrue(lots.sell(citizen, at(2), 3).ok());
        assertTrue(lots.buy(member, at(2), 0).ok());
        assertEquals(1003, money.balance(citizen), 1e-9);
        assertEquals(member, city.plots.get(at(2).key()));
        assertEquals(0, city.balance, 1e-9);
    }

    @Test void rentChargesDailyAndReturnsTheLotAfterThreeUnpaidDays() {
        assertFalse(lots.rent(mayor, at(3), 0).ok());
        assertTrue(lots.rent(mayor, at(3), 2).ok());
        Result r = lots.buy(member, at(3), 0);
        assertTrue(r.ok(), r.message());
        assertEquals(3, money.balance(member), 1e-9);
        assertTrue(city.lots.get(at(3).key()).rented);
        lots.rentDay(1, (c, m) -> {});
        assertEquals(1, money.balance(member), 1e-9);
        assertEquals(4, city.balance, 1e-9);
        List<String> told = new ArrayList<>();
        for (int d = 0; d < 3; d++) lots.rentDay(2 + d, (c, m) -> told.add(m));
        assertNull(city.plots.get(at(3).key()), "unpaid rent: back to the city");
        Lot l = city.lots.get(at(3).key());
        assertFalse(l.rented);
        assertEquals(2, l.rent, 1e-9, "the lot is for rent again");
        assertEquals(1, told.size());
    }

    @Test void renterCanGiveTheLotBackAndItIsOfferedAgain() {
        lots.rent(mayor, at(3), 2);
        lots.buy(citizen, at(3), 0);
        assertFalse(lots.sell(citizen, at(3), 10).ok(), "a renter can't sell");
        assertTrue(book.revokePlot(citizen, at(3)).ok());
        assertTrue(city.lots.get(at(3).key()).offered());
        assertFalse(city.lots.get(at(3).key()).rented);
    }

    @Test void embassyLotsAreOpenToOutsiders() {
        lots.sell(mayor, at(4), 200);
        assertFalse(lots.buy(outsider, at(4), 0).ok());
        assertTrue(lots.type(mayor, at(4), "embassy").ok());
        assertTrue(lots.buy(outsider, at(4), 0).ok());
        assertTrue(book.can(outsider, at(4), Perm.BUILD));
        assertTrue(book.can(outsider, at(4), Perm.INTERACT), "holders use doors on their own lot");
        assertFalse(book.can(outsider, at(3), Perm.BUILD));
        assertTrue(book.ban(mayor, "Town", outsider, 0).ok());
        assertNull(city.plots.get(at(4).key()), "a ban takes the embassy back");
    }

    @Test void typesArenaAndShop() {
        assertFalse(lots.type(mayor, at(1), "jail").ok());
        assertFalse(book.can(at(1), "pvp"));
        assertTrue(lots.type(mayor, at(1), "arena").ok());
        assertTrue(book.can(at(1), "pvp"), "arena lots have PvP");
        assertFalse(book.can(at(2), "pvp"));
        assertFalse(book.can(outsider, at(2), Perm.INTERACT));
        lots.type(mayor, at(2), "shop");
        assertTrue(book.can(outsider, at(2), Perm.INTERACT), "visitors use doors in shops");
        assertFalse(book.can(outsider, at(2), Perm.CONTAINERS));
        assertEquals("farm", lots.type(mayor, at(3), "farm").ok() ? book.lotType(at(3)) : "");
        lots.type(mayor, at(3), "default");
        assertFalse(city.lots.containsKey(at(3).key()), "back to default leaves no record");
    }

    @Test void unclaimAndLeavingDropTheLot() {
        lots.sell(mayor, at(4), 10);
        assertTrue(book.unclaim(mayor, at(4)).ok());
        assertFalse(city.lots.containsKey(at(4).key()));
        lots.rent(mayor, at(3), 1); lots.buy(citizen, at(3), 0);
        assertTrue(book.leave(citizen, "Town", 0).ok());
        assertNull(city.plots.get(at(3).key()));
        assertTrue(city.lots.get(at(3).key()).offered(), "for rent again after the renter left");
    }

    @Test void estatesAndUnsell() {
        assertTrue(book.createEstate(mayor, "Manor", citizen, new Spot("world", 2 * 16 + 1, 70, 1, 0, 0), 0).ok());
        assertFalse(lots.sell(mayor, at(2), 10).ok(), "estates use estate commands");
        lots.sell(mayor, at(1), 10);
        assertFalse(lots.unsell(citizen, at(1)).ok());
        assertTrue(lots.unsell(mayor, at(1)).ok());
        assertFalse(lots.buy(citizen, at(1), 0).ok());
    }

    @Test void savedAndLoaded() throws Exception {
        lots.rent(mayor, at(3), 2); lots.buy(citizen, at(3), 0); lots.type(mayor, at(1), "arena");
        GovData back = new com.google.gson.Gson().fromJson(new com.google.gson.Gson().toJson(data), GovData.class);
        Land l = back.lands.get("town");
        assertTrue(l.lots.get(at(3).key()).rented);
        assertEquals("arena", l.lots.get(at(1).key()).type);
    }

    @Test void aBoughtLotIsRefundedFromTheTreasuryWhenTheCityTakesItBack() {
        assertTrue(lots.sell(mayor, at(1), 100).ok());
        assertTrue(lots.buy(citizen, at(1), 0).ok());
        assertEquals(100, city.paid.get(at(1).key()), 1e-9, "the price paid is stored");
        assertTrue(book.revokePlot(mayor, at(1)).ok());
        assertEquals(1000, money.balance(citizen), 1e-9, "refunded 100");
        assertEquals(0, city.balance, 1e-9);
        assertFalse(city.paid.containsKey(at(1).key()));
    }

    @Test void refundIsCappedByTheTreasuryAndSkippedWhenTheHolderGivesItUp() {
        assertTrue(lots.sell(mayor, at(1), 100).ok());
        assertTrue(lots.buy(citizen, at(1), 0).ok());
        city.balance = 30;
        assertTrue(book.unclaim(mayor, at(1), 5).ok());
        assertEquals(930, money.balance(citizen), 1e-9, "only the 30 the treasury holds");
        assertTrue(lots.sell(mayor, at(2), 50).ok());
        assertTrue(lots.buy(citizen, at(2), 0).ok());
        assertTrue(book.revokePlot(citizen, at(2)).ok(), "the holder gives it up himself");
        assertEquals(880, money.balance(citizen), 1e-9, "no refund for giving up");
    }
}
