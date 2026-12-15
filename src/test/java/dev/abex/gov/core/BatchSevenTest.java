package dev.abex.gov.core;

import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Fix batch 7 (abuser2): realm leave/kick release, newcomer upkeep, rejoin lock after a tax kick, no neutral after a war. */
class BatchSevenTest {
    static final long DAY = 86_400_000L;
    UUID a = UUID.randomUUID(), b = UUID.randomUUID();
    GovData data; LandBook book; ElectionService cityGov; RealmService realms; RealmsTest.Money money;
    Land alpha, beta; Realm realm;

    ChunkPos at(int x) { return new ChunkPos("world", x, 0); }

    @BeforeEach void setup() {
        data = new GovData(); book = new LandBook(data, Phase1Test.roles(), new ClaimSettings(3, 0));
        book.create(a, "Alpha", new Spot("world", 1, 70, 1, 0, 0), 0);
        book.create(b, "Beta", new Spot("world", 1601, 70, 1, 0, 0), 0);
        alpha = book.land("Alpha").orElseThrow(); beta = book.land("Beta").orElseThrow();
        alpha.balance = 100; beta.balance = 100; money = new RealmsTest.Money(); book.setEconomy(money);
        cityGov = new ElectionService(data, new NativeLands(book, UUID::toString, (n, m) -> {}), new Settings(0, 0, false, 1, 1, 14, 2, Set.of("Owner", "Member")));
        for (UUID u : List.of(a, b)) cityGov.setVetted(u, true, "test");
        for (Land l : book.list()) cityGov.sweep(l.name, 0, false);
        realms = new RealmService(data, book, cityGov, money, new RealmSettings(10, 100, 3, 14, 7, 20, 5, 3, 24, true, Set.of(Perm.INTERACT), 5, 2),
                RealmService.defaultRoles(), UUID::toString, (n, m) -> {}, m -> {});
        book.setRealms(realms);
        assertTrue(realms.create(a, "Alpha", "Union", 0).ok()); realm = realms.realm("Union").orElseThrow();
        assertTrue(realms.setOpen(a, realm, true).ok());
    }

    @Test void leavingReleasesChunksAboveTheCityOwnCapNewestFirst() {
        assertTrue(realms.joinOpen(b, "Union", "Beta", 0).ok());
        for (int x = 1; x < 5; x++) assertTrue(book.claim(a, at(x)).ok(), "claim " + x); // 5 chunks: 3 own + 2 realm bonus
        assertEquals(5, alpha.chunks.size());
        assertTrue(realms.kick(a, realm, "Beta", 0, true).ok());
        assertEquals(3, alpha.chunks.size(), "back to the own cap");
        assertTrue(alpha.chunks.contains(at(0).key()), "oldest stays");
        assertFalse(alpha.chunks.contains(at(4).key()), "newest goes first");
    }

    @Test void leaveWarnsHowManyChunksWillGo() {
        assertTrue(realms.joinOpen(b, "Union", "Beta", 0).ok());
        for (int x = 1; x < 5; x++) assertTrue(book.claim(b, new ChunkPos("world", 100 + x, 0)).ok());
        assertEquals(2, realms.chunksLostOnLeave(realm, "Beta"));
    }

    @Test void newcomerCityPaysItsOwnUpkeepForSevenDays() {
        realm.balance = 1000;
        assertTrue(realms.joinOpen(b, "Union", "Beta", 10 * DAY).ok());
        double before = realm.balance, betaBefore = beta.balance;
        realms.taxDay(12 * DAY);
        assertEquals(before - 5, realm.balance, 1e-9, "realm pays only for the capital");
        assertEquals(betaBefore - 5, beta.balance, 1e-9, "newcomer pays its own share");
        double r2 = realm.balance;
        realms.taxDay(18 * DAY);
        assertEquals(r2 - 10, realm.balance, 1e-9, "after 7 days the realm pays for both");
    }

    @Test void kickedForTaxCannotRejoinForSevenDaysAndKeepsTheDebt() {
        realm.balance = 1000;
        assertTrue(realms.tax(a, realm, 10, 0).ok());
        assertTrue(realms.joinOpen(b, "Union", "Beta", 0).ok());
        beta.balance = 0;
        for (long d = 2; d <= 5; d++) realms.taxDay(d * DAY);
        assertTrue(realms.ofCity("Beta").isEmpty(), "kicked after 3 unpaid days");
        Result early = realms.joinOpen(b, "Union", "Beta", 7 * DAY);
        assertFalse(early.ok(), early.message());
        beta.balance = 1000;
        Result later = realms.joinOpen(b, "Union", "Beta", 20 * DAY);
        assertTrue(later.ok(), later.message());
        assertTrue(beta.balance < 1000, "the debt was collected on rejoin");
    }

    @Test void warAttackerCannotGoNeutralForSevenDays() {
        data.realms.clear(); // there are no neutral cities inside a realm
        alpha.noNeutralUntil = 7 * DAY;
        assertFalse(book.setNeutral(a, "Alpha", true, 3 * DAY).ok());
        assertTrue(book.setNeutral(a, "Alpha", true, 8 * DAY).ok());
    }
}
