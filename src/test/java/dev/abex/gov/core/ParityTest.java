package dev.abex.gov.core;

import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Towny/Nations parity batches 1 and 2: boards, neutrality, open realms, realm upkeep, bonus claims. */
class ParityTest {
    static final long DAY = 86_400_000L;
    UUID a = UUID.randomUUID(), b = UUID.randomUUID(), c = UUID.randomUUID(), visitor = UUID.randomUUID();
    GovData data; LandBook book; ElectionService cityGov; RealmService realms; RealmsTest.Money money;
    Land alpha, beta, gamma; Realm realm;

    RealmService service(RealmSettings s) {
        return new RealmService(data, book, cityGov, money, s, RealmService.defaultRoles(), UUID::toString, (n, m) -> {}, m -> {});
    }

    @BeforeEach void setup() {
        data = new GovData(); book = new LandBook(data, Phase1Test.roles(), new ClaimSettings(100, 4));
        book.create(a, "Alpha", new Spot("world", 1, 70, 1, 0, 0), 0);
        book.create(b, "Beta", new Spot("world", 161, 70, 1, 0, 0), 0);
        book.create(c, "Gamma", new Spot("world", 321, 70, 1, 0, 0), 0);
        alpha = book.land("Alpha").orElseThrow(); beta = book.land("Beta").orElseThrow(); gamma = book.land("Gamma").orElseThrow();
        alpha.balance = 100; beta.balance = 100; gamma.balance = 100; money = new RealmsTest.Money(); book.setEconomy(money);
        cityGov = new ElectionService(data, new NativeLands(book, UUID::toString, (n, m) -> {}), new Settings(0, 0, false, 1, 1, 14, 2, Set.of("Owner", "Member")));
        for (UUID u : List.of(a, b, c)) cityGov.setVetted(u, true, "test");
        for (Land l : book.list()) cityGov.sweep(l.name, 0, false);
        realms = service(new RealmSettings(10, 100, 3, 14, 7, 20, 5, 3, 24, true, Set.of(Perm.INTERACT), 5, 2));
        book.setRealms(realms);
        assertTrue(realms.create(a, "Alpha", "Union", 0).ok()); realm = realms.realm("Union").orElseThrow();
    }

    @Test void cityBoardNeedsSettingsAndIsCapped() {
        assertTrue(book.setBoard(a, "Alpha", "Market day on Friday").ok());
        assertEquals("Market day on Friday", alpha.board);
        assertFalse(book.setBoard(visitor, "Alpha", "hi").ok());
        assertFalse(book.setBoard(a, "Alpha", "x".repeat(201)).ok());
        assertTrue(book.setBoard(a, "Alpha", "").ok());
        assertNull(alpha.board);
    }

    @Test void realmBoardNeedsARealmRole() {
        assertTrue(realms.setBoard(a, realm, "Welcome").ok());
        assertEquals("Welcome", realm.board);
        assertFalse(realms.setBoard(visitor, realm, "no").ok());
    }

    @Test void neutralCityCannotDeclareOrBeDeclaredOn() {
        data.realms.clear(); // there are no neutral cities inside a realm
        assertTrue(book.setNeutral(a, "Alpha", true, 0).ok());
        assertTrue(alpha.neutral);
        assertFalse(book.setNeutral(a, "Alpha", false, DAY / 2).ok(), "a flip is locked for a day");
        assertTrue(book.setNeutral(a, "Alpha", false, DAY).ok());
        assertFalse(book.setNeutral(visitor, "Alpha", true, 5 * DAY).ok());
    }

    @Test void openRealmLetsACityJoinWithoutAnInvitation() {
        assertFalse(realms.joinOpen(b, "Union", "Beta", 0).ok(), "closed by default");
        assertTrue(realms.setOpen(a, realm, true).ok());
        assertFalse(realms.joinOpen(visitor, "Union", "Beta", 0).ok(), "only the city owner joins");
        assertTrue(realms.joinOpen(b, "Union", "Beta", 0).ok());
        assertTrue(realm.cities.containsKey("beta"));
        assertFalse(realms.joinOpen(c, "Union", "Alpha", 0).ok(), "already in a realm");
    }

    @Test void realmUpkeepIsPaidFromTheRealmTreasuryAndAnUnpaidRealmFalls() {
        assertTrue(realms.setOpen(a, realm, true).ok());
        assertTrue(realms.joinOpen(b, "Union", "Beta", -8 * DAY).ok());
        realm.balance = 25;
        realms.taxDay(DAY);                       // 2 cities x 5
        assertEquals(15, realm.balance, 0.001);
        realms.taxDay(2 * DAY); assertEquals(5, realm.balance, 0.001);
        realms.taxDay(3 * DAY); assertEquals(1, realm.upkeepStrikes);
        realms.taxDay(4 * DAY); realms.taxDay(5 * DAY);
        assertTrue(realms.realm("Union").isEmpty(), "three unpaid days end the realm");
    }

    @Test void biggerRealmGivesEveryCityBonusChunks() {
        long base = book.limit(beta);
        assertTrue(realms.setOpen(a, realm, true).ok());
        assertTrue(realms.joinOpen(b, "Union", "Beta", 0).ok());
        assertEquals(base + 2, book.limit(beta), "2 bonus chunks per other city in the realm");
        assertTrue(realms.joinOpen(c, "Union", "Gamma", 0).ok());
        assertEquals(base + 4, book.limit(beta));
    }

    // ---- fix batch 4 (abuser #12-#14, lot scam, #9) ----

    List<String> told = new ArrayList<>();

    void joinBetaAsSteward() {
        realms = new RealmService(data, book, cityGov, money, new RealmSettings(10, 100, 3, 14, 7, 20, 5, 3, 24, true, Set.of(Perm.INTERACT), 5, 2),
                RealmService.defaultRoles(), UUID::toString, (n, m) -> told.add(n + ": " + m), m -> {});
        book.setRealms(realms);
        realm = realms.realm("Union").orElse(null);
        if (realm == null) { assertTrue(realms.create(a, "Alpha", "Union", 0).ok()); realm = realms.realm("Union").orElseThrow(); }
        assertTrue(realms.setOpen(a, realm, true).ok());
        assertTrue(realms.joinOpen(b, "Union", "Beta", 0).ok());
        assertTrue(realms.role(a, realm, b, "Steward", 0, false).ok());
    }

    @Test void realmTreasuryHasTheDailyShareCapForStewardsAndAnnouncesWithdrawals() {
        joinBetaAsSteward();
        realm.balance = 1000; realms.withdrawShare(0.2);
        assertFalse(realms.withdraw(b, realm, 300, DAY, false).ok(), "over 20%");
        assertTrue(realms.withdraw(b, realm, 200, DAY, false).ok());
        assertFalse(realms.withdraw(b, realm, 1, DAY, false).ok(), "cap used up today");
        assertTrue(told.stream().anyMatch(t -> t.contains("withdrew")), "announced: " + told);
        assertTrue(realms.withdraw(a, realm, 500, DAY, false).ok(), "the ruler is not capped");
        assertTrue(realms.withdraw(b, realm, 50, 2 * DAY, false).ok(), "the cap renews after a day");
    }

    @Test void realmTreasuryIsLockedWhileAMemberCityIsAtWar() {
        joinBetaAsSteward();
        realm.balance = 1000; realms.atWar(c -> c.equalsIgnoreCase("Beta"));
        assertFalse(realms.withdraw(a, realm, 10, DAY, false).ok(), "even the ruler");
        realms.atWar(c -> false);
        assertTrue(realms.withdraw(a, realm, 10, DAY, false).ok());
    }

    @Test void realmTaxIncreaseWaitsADayAndADecreaseIsImmediate() {
        joinBetaAsSteward();
        assertTrue(realms.tax(a, realm, 10, 0).ok());
        assertEquals(0, realm.tax, 0.001, "an increase is only announced");
        assertEquals(10, realm.pendingTax, 0.001);
        assertTrue(told.stream().anyMatch(t -> t.contains("24 hours")), "member cities are told: " + told);
        realm.balance = 100; beta.balance = 100;
        realms.taxDay(DAY / 2);
        assertEquals(0, realm.tax, 0.001, "not yet");
        realms.taxDay(DAY + 1);
        assertEquals(10, realm.tax, 0.001, "applied after 24 h");
        assertTrue(realms.tax(a, realm, 4, DAY + 2).ok());
        assertEquals(4, realm.tax, 0.001, "a decrease applies at once");
        assertEquals(0, realm.pendingTax, 0.001);
    }

    @Test void creatingAnEstateNeedsSettingsAndTheCityOwnerCanDissolveAny() {
        LinkedHashMap<String, Set<Perm>> roles = new LinkedHashMap<>();
        roles.put("Owner", EnumSet.allOf(Perm.class));
        roles.put("Lotmaster", EnumSet.of(Perm.PLOTS, Perm.BUILD, Perm.CONTAINERS, Perm.INTERACT));
        roles.put("Citizen", EnumSet.of(Perm.BUILD, Perm.INTERACT));
        GovData d = new GovData(); LandBook bk = new LandBook(d, RoleSet.of(roles), new ClaimSettings(50, 4));
        UUID boss = UUID.randomUUID(), master = UUID.randomUUID(), citizen = UUID.randomUUID();
        assertTrue(bk.create(boss, "Town", new Spot("world", 1, 70, 1, 0, 0), 0).ok());
        Land t = bk.land("Town").orElseThrow(); t.members.put(master, "Lotmaster"); t.members.put(citizen, "Citizen");
        assertTrue(bk.has(t, master, Perm.PLOTS) && !bk.has(t, master, Perm.SETTINGS));
        assertFalse(bk.createEstate(master, "Fair", citizen, new Spot("world", 1, 70, 1, 0, 0), 0).ok(), "PLOTS alone is not enough");
        assertTrue(bk.createEstate(boss, "Fair", citizen, new Spot("world", 1, 70, 1, 0, 0), 0).ok());
        bk.setGuard(new Guard() {
            public boolean blockKick(String l, UUID u, long n) { return false; }
            public boolean blockDelete(String l) { return false; }
            public boolean blockTransfer(String l) { return false; }
            public boolean plotsLocked(String l) { return true; }
        });
        assertFalse(bk.deleteEstate(master, "Fair", 1).ok(), "an elected charter protects the estate from a lot manager");
        bk.setGuard(Guard.NONE);
        assertTrue(bk.deleteEstate(boss, "Fair", 1).ok(), "the owner dissolves any estate");
    }

    @Test void lotRevokeIsRefusedWhenTheTreasuryCannotPayTheFullRefund() {
        UUID holder = UUID.randomUUID();
        alpha.members.put(holder, "Citizen");
        assertTrue(book.claim(a, new ChunkPos("world", 1, 0)).ok());
        assertTrue(book.givePlot(a, new ChunkPos("world", 1, 0), holder).ok());
        alpha.paid.put(new ChunkPos("world", 1, 0).key(), 100.0);
        alpha.balance = 30;
        assertFalse(book.revokePlot(a, new ChunkPos("world", 1, 0)).ok(), "the treasury holds 30 of the 100 owed");
        assertEquals(holder, alpha.plots.get(new ChunkPos("world", 1, 0).key()), "the lot stays with its holder");
        alpha.balance = 100;
        assertTrue(book.revokePlot(a, new ChunkPos("world", 1, 0)).ok());
    }

    @Test void chatCooldownLetsOneLinePerIntervalThrough() {
        Cooldown c = new Cooldown();
        assertTrue(c.ready(a, 0, 1000));
        assertFalse(c.ready(a, 500, 1000));
        assertTrue(c.ready(b, 500, 1000), "per player");
        assertTrue(c.ready(a, 1000, 1000));
        assertTrue(c.ready(a, 1001, 0), "0 = no cooldown");
    }

    @Test void joiningAnUnknownRealmNamesTheMissingRealm() {
        Result r = realms.joinOpen(b, "Nowhere", "Beta", 0);
        assertFalse(r.ok());
        assertTrue(r.message().contains("No realm called Nowhere"), r.message());
    }
}
