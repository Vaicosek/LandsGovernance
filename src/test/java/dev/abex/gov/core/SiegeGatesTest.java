package dev.abex.gov.core;

import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Declaration gates, capital-only rule, immunity and development levels (John 2026-11-17). */
class SiegeGatesTest {
    static final long H = 3_600_000L, DAY = 24 * H;
    UUID a = UUID.randomUUID(), b = UUID.randomUUID(), c = UUID.randomUUID(), d = UUID.randomUUID(), e = UUID.randomUUID(), f = UUID.randomUUID();
    GovData data; LandBook book; ElectionService cityGov; RealmService realms; RealmsTest.Money money; Wars wars;
    Land alpha, beta, gamma, delta, eps, zeta; Realm union, other;
    Development dev;

    @BeforeEach void setup() {
        data = new GovData(); book = new LandBook(data, Phase1Test.roles(), new ClaimSettings(100, 4));
        String[] names = {"Alpha", "Beta", "Gamma", "Delta", "Eps", "Zeta"};
        UUID[] owners = {a, b, c, d, e, f};
        for (int i = 0; i < 6; i++) assertTrue(book.create(owners[i], names[i], new Spot("world", 161 * i + 1, 70, 1, 0, 0), 0).ok());
        alpha = book.land("Alpha").orElseThrow(); beta = book.land("Beta").orElseThrow(); gamma = book.land("Gamma").orElseThrow();
        delta = book.land("Delta").orElseThrow(); eps = book.land("Eps").orElseThrow(); zeta = book.land("Zeta").orElseThrow();
        for (Land l : book.list()) l.balance = 5000;
        money = new RealmsTest.Money(); book.setEconomy(money);
        cityGov = new ElectionService(data, new NativeLands(book, UUID::toString, (n, m) -> { }), new Settings(0, 0, false, 1, 1, 14, 2, Set.of("Owner", "Member")));
        realms = new RealmService(data, book, cityGov, money, new RealmSettings(10, 100, 3, 14, 7, 20, 5, 3, 24, true, Set.of(Perm.INTERACT)), RealmService.defaultRoles(), UUID::toString, (n, m) -> { }, m -> { });
        for (UUID u : owners) cityGov.setVetted(u, true, "test");
        for (Land l : book.list()) cityGov.sweep(l.name, 0, false);
        assertTrue(realms.create(a, "Alpha", "Union", 0).ok()); union = realms.realm("Union").orElseThrow();
        assertTrue(realms.create(c, "Gamma", "Other", 0).ok()); other = realms.realm("Other").orElseThrow();
        join(union, a, "Beta", b, DAY); join(other, c, "Delta", d, DAY);
        union.balance = 10_000; other.balance = 10_000;
        wars = new Wars(data, book, Wars.Settings.defaults());
        wars.rules.joinLockMillis = 0;
    }

    void join(Realm r, UUID leader, String city, UUID owner, long now) {
        assertTrue(realms.invite(leader, r, city, now).ok());
        assertTrue(realms.accept(owner, r.name, city, now).ok());
    }

    void withDev() {
        dev = new Development(data, book, new Development.Rules());
        wars.dev = dev;
        wars.rules.maxLevelGap = 1;
    }

    @Test void onlyACapitalCanDeclareOnACapital() {
        Result r = wars.declare(b, "Gamma", 30 * DAY);
        assertFalse(r.ok());
        assertTrue(r.message().contains("Only a capital can declare war on a capital"), r.message());
        assertFalse(wars.mayDeclareOn(beta, gamma, 30 * DAY, false).ok());
        assertFalse(wars.mayDeclareOn(eps, gamma, 30 * DAY, false).ok(), "a city with no realm is no capital");
        assertTrue(wars.mayDeclareOn(alpha, gamma, 30 * DAY, false).ok(), "capital on capital");
        assertTrue(wars.mayDeclareOn(alpha, delta, 30 * DAY, false).ok(), "a capital can attack an ordinary city");
        assertTrue(wars.mayDeclareOn(beta, delta, 30 * DAY, false).ok());
        assertTrue(wars.declare(a, "Gamma", 30 * DAY).ok(), "the capital's owner declares on the capital");
    }

    @Test void capitalRuleHoldsForBorderWarsToo() {
        assertFalse(wars.mayDeclareOn(eps, gamma, 30 * DAY, true).ok(), "even a border war: an ordinary city on a capital");
    }

    @Test void minChunksTreasurySizeGapAndOneWar() {
        wars.rules.minChunks = 8;
        Result few = wars.declare(a, "Eps", 30 * DAY);
        assertFalse(few.ok());
        assertTrue(few.message().contains("at least 8 chunks"), few.message());
        for (int i = 1; i < 8; i++) alpha.chunks.add("world:" + (5000 + i) + ":0");
        for (int i = 1; i < 3; i++) eps.chunks.add("world:" + (6000 + i) + ":0");
        assertTrue(wars.cityReady(alpha, 30 * DAY).ok());
        wars.rules.maxSizeGap = 2;
        Result gap = wars.mayDeclareOn(alpha, eps, 30 * DAY, false); // 8 chunks vs 3
        assertFalse(gap.ok());
        assertTrue(gap.message().contains("times the 3"), gap.message());
        assertTrue(wars.mayDeclareOn(alpha, eps, 30 * DAY, true).ok(), "a border-right war is exempt from the size gap");
        wars.rules.maxSizeGap = 3;
        assertTrue(wars.declare(a, "Eps", 30 * DAY).ok());
        assertFalse(wars.declare(a, "Zeta", 30 * DAY).ok(), "one active war per city");
        wars.rules.minTreasury = 6000;
        assertFalse(wars.cityReady(beta, 30 * DAY).ok());
    }

    @Test void failedOrAbandonedDeclarationWaits12Hours() {
        wars.rules.failCooldownMillis = 12 * H;
        assertTrue(wars.declare(a, "Eps", 30 * DAY).ok());
        double before = alpha.balance;
        assertTrue(wars.surrender(a, 30 * DAY + H).ok(), "the attacker abandons before it starts");
        assertTrue(alpha.balance <= before, "abandoning refunds nothing");
        assertTrue(data.warCooldown.containsKey("fail|alpha"), "the fail cooldown is set");
        Result again = wars.declare(a, "Zeta", 30 * DAY + 2 * H);
        assertFalse(again.ok());
        assertTrue(again.message().contains("after its last failed"), again.message());
        assertFalse(wars.cityMayDeclare(alpha, 30 * DAY + 2 * H).ok(), "the menu lock says why");
        assertTrue(wars.declare(a, "Zeta", 30 * DAY + 14 * H).ok(), "after 12 h it may declare again");
    }

    @Test void immunityIs168HoursAnd336ForCapitals() {
        wars.rules.capitalImmunityMillis = 336 * H;
        wars = new Wars(data, book, new Wars.Settings(1000, 24 * H, 48 * H, 0.1, 10, 1.5, 0.2, 168 * H));
        wars.rules.capitalImmunityMillis = 336 * H;
        Wars.War w = new Wars.War(); w.id = 90; w.attacker = "Alpha"; w.defender = "Eps"; w.state = Wars.State.ACTIVE; w.attackerScore = 100; w.endsAt = 31 * DAY;
        data.wars.add(w);
        wars.tick(31 * DAY);
        assertEquals(31 * DAY + 168 * H, data.warImmunity.get("eps"));
        Wars.War x = new Wars.War(); x.id = 91; x.attacker = "Alpha"; x.defender = "Gamma"; x.state = Wars.State.ACTIVE; x.attackerScore = 100; x.endsAt = 40 * DAY;
        data.wars.add(x);
        wars.tick(40 * DAY);
        assertEquals(40 * DAY + 336 * H, data.warImmunity.get("gamma"));
    }

    @Test void developmentPointsFromBlocksMembersAgeAndType() {
        withDev();
        long now = 100 * DAY;
        assertEquals(1, dev.level(eps, now));
        for (int i = 0; i < 5; i++) { String ck = "world:" + i + ":0"; eps.chunks.add(ck); dev.placed(eps, ck, 2000); }
        assertEquals(5 * 40.0, dev.blockPoints(eps), 0.001, "each chunk is capped at 40 points");
        dev.placed(eps, "world:0:0", -5000);
        assertEquals(4 * 40.0, dev.blockPoints(eps), 0.001, "breaking removes but never goes negative");
        dev.rules.blockMax = 100;
        assertEquals(100.0, dev.blockPoints(eps), 0.001, "a whole city's block points have a total cap, so building everywhere can't carry a level");
        dev.rules.blockMax = 0;
        dev.placed(eps, "world:99:0", 500);
        assertEquals(4 * 40.0, dev.blockPoints(eps), 0.001, "blocks outside the city's chunks don't count");
        UUID m1 = UUID.randomUUID(), m2 = UUID.randomUUID();
        eps.members.put(m1, "Member"); eps.members.put(m2, "Member");
        dev.lastSeen = u -> u.equals(m1) ? now - 3 * DAY : u.equals(m2) ? now - 20 * DAY : 0;
        assertEquals(1, dev.activeMembers(eps, now), "m1 seen 3 days ago counts, m2 (20 days) and the unseen owner do not");
        assertEquals(5.0, dev.memberPoints(eps, now), 0.001);
        assertEquals(Math.min(30, 100 * 0.5), dev.agePoints(eps, now), 0.001, "age is capped");
    }

    @Test void levelsFollowThresholdsAndATownHallCapsLevelThree() {
        withDev();
        long now = 400 * DAY;
        assertEquals(1, dev.level(zeta, 0));
        for (int i = 0; i < 20; i++) { String ck = "world:" + i + ":0"; zeta.chunks.add(ck); dev.placed(zeta, ck, 5000); }
        assertEquals(5, dev.level(zeta, now));
        dev.levelCap = l -> 2;
        assertEquals(2, dev.level(zeta, now), "no Town Hall, no level above 2");
    }

    @Test void cannotDeclareMoreThanOneLevelAboveAndBorderWarIsExempt() {
        withDev();
        long now = 400 * DAY;
        for (int i = 0; i < 20; i++) { String ck = "world:" + (7000 + i) + ":0"; eps.chunks.add(ck); dev.placed(eps, ck, 5000); }
        int big = dev.level(eps, now), small = dev.level(zeta, now);
        assertTrue(big - small > 1, "setup: " + big + " vs " + small);
        Result r = wars.declare(f, "Eps", now);
        assertFalse(r.ok());
        assertTrue(r.message().startsWith("Your city is development level " + small + "; Eps is level " + big + ". Build up first."), r.message());
        assertTrue(wars.mayDeclareOn(zeta, eps, now, true).ok(), "a border-right war against a fresh claimer is exempt");
        assertTrue(wars.mayDeclareOn(eps, zeta, now, false).ok(), "a bigger city may attack a smaller one");
        wars.rules.maxLevelGap = 99;
        assertTrue(wars.mayDeclareOn(zeta, eps, now, false).ok(), "gap off");
    }

    @Test void placedBlocksTrackedPerChunk() {
        withDev();
        String ck = "world:3:3"; zeta.chunks.add(ck);
        dev.placed(zeta, ck, 1); dev.placed(zeta, ck, 1); dev.placed(zeta, ck, -1);
        assertEquals(1, zeta.devBlocks.get(ck));
        dev.placed(zeta, ck, -1); dev.placed(zeta, ck, -1);
        assertNull(zeta.devBlocks.get(ck), "empty entries are dropped");
    }
}
