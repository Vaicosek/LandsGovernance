package dev.abex.gov.core;

import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Towny gap 4: debt, ruins, inactivity, reclaim. */
class RuinsTest {
    static final long D = 86_400_000L;
    UUID mayor = UUID.randomUUID(), citizen = UUID.randomUUID(), outsider = UUID.randomUUID();
    GovData data; LandBook book; Land city; Ruins ruins; Phase1Test.FakeEconomy money; DayProcessor day;
    List<String> told = new ArrayList<>();
    ChunkPos at(int x) { return new ChunkPos("world", x, 0); }

    @BeforeEach void setup() {
        data = new GovData();
        book = new LandBook(data, Phase1Test.roles(), new ClaimSettings(10, 0));
        assertTrue(book.create(mayor, "Fallen", at(0), 0).ok());
        for (int x = 1; x < 5; x++) assertTrue(book.claim(mayor, at(x)).ok());
        city = book.land("Fallen").orElseThrow();
        city.members.put(citizen, "Citizen");
        money = new Phase1Test.FakeEconomy(); book.setEconomy(money);
        ruins = new Ruins(data, book, money, Ruins.Settings.defaults());
        day = new DayProcessor(book, money, 10, 3, 3, (c, m) -> told.add(m));
        day.setDebt(ruins, 3);
    }

    @Test void unpaidUpkeepBecomesDebtThenRuin() {
        city.balance = 20;                       // 5 chunks x 10 = 50 due
        day.runDay(1);
        assertEquals(-30, city.balance, 1e-9, "debt instead of an unclaimed chunk");
        assertEquals(5, city.chunks.size());
        assertFalse(book.claim(mayor, at(5)).ok(), "no claims while in debt");
        assertTrue(told.get(told.size() - 1).contains("debt"));
        day.runDay(2); day.runDay(3);            // -80, -130
        assertEquals(0, city.ruinedAt);
        day.runDay(4);                           // -180 > 3 x 50
        assertTrue(city.ruinedAt > 0, "debt past 3 bills: ruin");
        assertEquals(0, city.balance, 1e-9, "debt is gone with the city");
        day.runDay(5);
        assertEquals(0, city.balance, 1e-9, "ruins pay no upkeep");
    }

    @Test void depositsPayOffDebt() {
        city.balance = -30;
        Bank bank = new Bank(book, money);
        money.deposit(citizen, 100);
        assertTrue(bank.deposit(citizen, "Fallen", 80, 0).ok());
        assertEquals(50, city.balance, 1e-9);
        day.runDay(1);
        assertEquals(0, city.balance, 1e-9);
        assertEquals(0, city.ruinedAt);
    }

    @Test void ruinsAreOpenToEveryone() {
        city.flags.put("pvp", false);
        assertFalse(book.can(outsider, at(1), Perm.BUILD));
        ruins.ruin(city, 10, "test");
        assertTrue(book.can(outsider, at(1), Perm.BUILD));
        assertTrue(book.can(outsider, at(1), Perm.CONTAINERS));
        assertTrue(book.can(at(1), "pvp"));
        assertFalse(book.can(at(1), "public"));
    }

    @Test void inactiveCitiesFallAndRuinsAreDeleted() {
        Map<UUID, Long> seen = new HashMap<>();
        ruins.tick(0, u -> seen.getOrDefault(u, 0L), (c, m) -> told.add(m));    // feature starts at 0
        assertEquals(0, city.ruinedAt);
        seen.put(citizen, 10 * D);
        assertTrue(ruins.tick(39 * D, u -> seen.getOrDefault(u, 0L), (c, m) -> {}).isEmpty(), "29 days since the citizen played");
        List<String> ch = ruins.tick(40 * D, u -> seen.getOrDefault(u, 0L), (c, m) -> told.add(m));
        assertEquals(List.of("ruined:Fallen"), ch);
        assertEquals(1, ruins.daysLeft(city, 46 * D));
        assertTrue(ruins.tick(46 * D, u -> 0L, (c, m) -> {}).isEmpty());
        assertEquals(List.of("deleted:Fallen"), ruins.tick(47 * D, u -> 0L, (c, m) -> {}));
        assertTrue(book.land("Fallen").isEmpty());
        assertTrue(book.landAt(at(2)).isEmpty(), "the land is free");
    }

    @Test void nobodyIsInactiveFromBeforeTheFeature() {
        ruins.tick(100 * D, u -> 0L, (c, m) -> {});
        assertEquals(0, city.ruinedAt, "first run: the clock starts now");
        ruins.tick(129 * D, u -> 0L, (c, m) -> {});
        assertEquals(0, city.ruinedAt);
    }

    @Test void formerMemberReclaims() {
        ruins.ruin(city, 0, "test");
        assertFalse(ruins.reclaim(outsider, "Fallen", 1).ok(), "only former members");
        assertFalse(ruins.reclaim(citizen, "Fallen", 1).ok(), "costs 500");
        money.deposit(citizen, 600);
        assertFalse(ruins.reclaim(citizen, "Fallen", 1).ok(), "the former owner has 24 h first");
        Result r = ruins.reclaim(citizen, "Fallen", 25 * 3_600_000L);
        assertTrue(r.ok(), r.message());
        assertEquals(100, money.balance(citizen), 1e-9);
        assertEquals(citizen, city.owner);
        assertEquals(0, city.ruinedAt);
        assertFalse(book.can(outsider, at(1), Perm.BUILD), "protected again");
        assertFalse(ruins.reclaim(citizen, "Fallen", 26 * 3_600_000L).ok(), "not a ruin any more");
    }

    @Test void warsEndWhenACityFalls() {
        Land other = null;
        assertTrue(book.create(outsider, "Rival", at(50), 0).ok());
        other = book.land("Rival").orElseThrow();
        other.balance = 2000;
        Wars wars = new Wars(data, book, Wars.Settings.defaults());
        assertTrue(wars.declare(outsider, "Fallen", 0).ok());
        ruins.ruin(city, 1, "test");
        wars.tick(2);
        assertEquals(Wars.State.ENDED, data.wars.get(0).state);
        assertEquals(Wars.Outcome.SURRENDER_DEFENDER, data.wars.get(0).outcome);
        assertFalse(wars.declare(outsider, "Fallen", 3 + 100 * D).ok(), "no wars on ruins");
    }

    @Test void nobodyCanBeInvitedIntoARuin() {
        ruins.ruin(city, 0, "test");
        assertFalse(book.invite(city.owner == null ? citizen : city.members.keySet().iterator().next(), "Fallen", outsider, 1).ok());
        data.invites.put("fallen|" + outsider, 1_000_000_000L);
        assertFalse(book.join(outsider, "Fallen", 1).ok(), "an old invite can't join a ruin either");
    }

    @Test void aRuinRunsNothingButCanBePaidIntoAndLeft() {
        ruins.ruin(city, 0, "test");
        assertFalse(book.has(city, mayor, Perm.SETTINGS), "no tax, spawn or settings in a ruin");
        assertFalse(book.has(city, mayor, Perm.CLAIM));
        assertFalse(book.has(city, mayor, Perm.BANK), "no withdrawals");
        Bank bank = new Bank(book, money);
        money.deposit(mayor, 50);
        assertTrue(bank.deposit(mayor, "Fallen", 20, 1).ok(), "deposit helps pay the debt");
        assertFalse(bank.withdraw(mayor, "Fallen", 5, 1).ok());
        assertTrue(book.leave(citizen, "Fallen").ok(), "leaving is allowed");
    }
}
