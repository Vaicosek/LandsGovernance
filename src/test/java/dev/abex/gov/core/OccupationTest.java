package dev.abex.gov.core;

import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Occupation, revolt, peace treaties and the war chat audience (John 2026-11-17, SiegeWar-style). */
class OccupationTest {
    static final long MIN = 60_000L, H = 60 * MIN, DAY = 24 * H;
    UUID a = UUID.randomUUID(), b = UUID.randomUUID(), c = UUID.randomUUID(), d = UUID.randomUUID(), e = UUID.randomUUID(), f = UUID.randomUUID();
    GovData data; LandBook book; ElectionService cityGov; RealmService realms; RealmsTest.Money money; Wars wars;
    Land alpha, beta, gamma, delta, eps, zeta; Realm union, other;
    long clock;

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
        assertTrue(realms.invite(a, union, "Beta", DAY).ok()); assertTrue(realms.accept(b, "Union", "Beta", DAY).ok());
        union.balance = 10_000; other.balance = 10_000;
        wars = new Wars(data, book, new Wars.Settings(1000, 24 * H, 48 * H, 0.1, 150, 1.5, 0.2, 168 * H));
        wars.rules.plunderPerChunk = 0;
        wars.clock = () -> clock;
        clock = 1000 * DAY;
        wars.rules.occupation = true; wars.rules.sessionTimes = List.of();
        wars.rules.occupationTax = 5.0;
        wars.rules.revoltDelayMillis = 72 * H; wars.rules.revoltCooldownMillis = 7 * DAY;
        wars.rules.peacePayPerPoint = 0.1; wars.rules.peacePointsPerChunk = 2000; wars.rules.peaceFreePoints = 5000;
        realms.atWar(cn -> wars.ofCity(cn).isPresent());
        book.atWar = cn -> wars.ofCity(cn).isPresent();
    }

    Wars.War activeWar(String attacker, String defender) {
        UUID owner = book.land(attacker).orElseThrow().owner;
        Result r = wars.declare(owner, defender, clock, Wars.WarMode.CAPTURE);
        assertTrue(r.ok(), r.message());
        Wars.War w = data.wars.get(data.wars.size() - 1);
        wars.tick(w.startsAt);
        clock = w.startsAt;
        assertEquals(Wars.State.ACTIVE, w.state);
        return w;
    }

    void extraChunks(String name, int x) { for (int i = 0; i < 5; i++) book.land(name).orElseThrow().chunks.add("world:" + (x + i) + ":9000"); }

    /** An active city war that the defender then loses by surrendering. */
    Wars.War lost(String attacker, String defender) {
        Wars.War w = activeWar(attacker, defender);
        assertTrue(wars.surrender(book.land(defender).orElseThrow().owner, clock).ok());
        return w;
    }

    @Test void aLosingCityIsOccupiedByTheWinnersRealmInsteadOfLosingChunks() {
        extraChunks("Eps", 9000);
        lost("Alpha", "Eps");
        assertEquals("Union", eps.occupiedBy);
        assertEquals(clock, eps.occupiedAt);
        assertEquals(6, eps.chunks.size(), "occupation replaces the chunk loss");
    }

    @Test void aWinnerWithoutARealmAnnexesChunksInstead() {
        extraChunks("Eps", 9000);
        lost("Zeta", "Eps");
        assertNull(eps.occupiedBy);
        assertEquals(5, eps.chunks.size(), "20% of the 6 chunks at declaration");
    }

    @Test void capitalsCannotBeOccupied() {
        lost("Alpha", "Gamma");
        assertNull(gamma.occupiedBy, "a capital keeps its land and its freedom");
    }

    @Test void anOccupiedCityCannotUnclaimDeclareWarOrLeaveItsRealm() {
        assertTrue(realms.invite(c, other, "Eps", DAY).ok()); assertTrue(realms.accept(e, "Other", "Eps", DAY).ok());
        extraChunks("Eps", 9000);
        lost("Alpha", "Eps");
        clock += 200 * H; wars.tick(clock);
        Result un = book.unclaim(e, eps.spawn.chunk(), clock);
        assertFalse(un.ok()); assertTrue(un.message().contains("occupied"), un.message());
        Result decl = wars.declare(e, "Zeta", clock, Wars.WarMode.CAPTURE);
        assertFalse(decl.ok()); assertTrue(decl.message().contains("occupied by Union"), decl.message());
        assertFalse(wars.cityMayDeclare(eps, clock).ok(), "the menu lock says why");
        Result leave = realms.leave(e, other, "Eps", clock);
        assertFalse(leave.ok()); assertTrue(leave.message().contains("occupied"), leave.message());
    }

    @Test void theOccupierRealmGetsFivePerChunkPerDayAndTheUnpaidRestBecomesDebt() {
        extraChunks("Eps", 9000);
        lost("Alpha", "Eps");
        eps.balance = 1000; double before = union.balance;
        assertTrue(wars.occupationTick(clock + DAY));
        assertEquals(30.0, union.balance - before, 0.001, "6 chunks x 5");
        assertEquals(970.0, eps.balance, 0.001);
        assertFalse(wars.occupationTick(clock + DAY + H), "once a day");
        eps.balance = 2; before = union.balance;
        assertTrue(wars.occupationTick(clock + 2 * DAY));
        assertEquals(2.0, union.balance - before, 0.001, "the realm gets what the treasury held");
        assertEquals(-28.0, eps.balance, 0.001, "the unpaid 28 is debt, so an empty treasury does not dodge the tax");
        assertTrue(wars.occupationTick(clock + 3 * DAY));
        assertEquals(-58.0, eps.balance, 0.001, "and it keeps growing while the city is occupied and broke");
    }

    @Test void aDeletedOccupierRealmReleasesTheCity() {
        lost("Alpha", "Eps");
        eps.occupiedBy = "Gone";
        wars.occupationTick(clock + DAY);
        assertNull(eps.occupiedBy);
    }

    @Test void revoltNeedsSeventyTwoHoursAndWinningFreesTheCity() {
        lost("Alpha", "Eps");
        Result early = wars.declareRevolt(e, clock + 10 * H, Wars.WarMode.CAPTURE);
        assertFalse(early.ok()); assertTrue(early.message().contains("72"), early.message());
        clock += 80 * H; wars.tick(clock);
        eps.balance = 5000;
        Result r = wars.declareRevolt(e, clock, Wars.WarMode.CAPTURE);
        assertTrue(r.ok(), r.message());
        Wars.War w = data.wars.get(data.wars.size() - 1);
        assertTrue(w.revolt); assertEquals("Eps", w.attacker); assertEquals("Alpha", w.defender, "the occupier realm's capital");
        wars.tick(w.startsAt); clock = w.startsAt;
        assertTrue(wars.surrender(a, clock).ok(), "the occupier concedes");
        assertNull(eps.occupiedBy, "winning the revolt frees the city");
        assertTrue(data.warImmunity.get("eps") > clock, "and protects it for a while");
    }

    @Test void aLostRevoltCannotBeRepeatedForSevenDays() {
        lost("Alpha", "Eps");
        clock += 80 * H; wars.tick(clock);
        eps.balance = 5000;
        assertTrue(wars.declareRevolt(e, clock, Wars.WarMode.CAPTURE).ok());
        Wars.War w = data.wars.get(data.wars.size() - 1);
        wars.tick(w.startsAt); clock = w.startsAt;
        assertTrue(wars.surrender(e, clock).ok(), "the revolt fails");
        assertNotNull(eps.occupiedBy);
        Result again = wars.declareRevolt(e, clock + 2 * DAY, Wars.WarMode.CAPTURE);
        assertFalse(again.ok()); assertTrue(again.message().contains("7 days"), again.message());
    }

    @Test void whitePeaceEndsTheWarAndOnlyTheOtherSideCanAccept() {
        Wars.War w = activeWar("Alpha", "Eps");
        assertTrue(wars.proposePeace(a, "white", 0, clock).ok());
        assertFalse(wars.acceptPeace(a, clock).ok(), "you can't accept your own offer");
        assertTrue(wars.acceptPeace(e, clock).ok());
        assertEquals(Wars.State.ENDED, w.state);
        assertEquals(Wars.Outcome.PEACE, w.outcome);
        assertNull(eps.occupiedBy);
    }

    @Test void demandsAreCappedByThePointsTheProposerEarned() {
        Wars.War w = activeWar("Alpha", "Eps");
        w.attackerScore = 1000;
        w.chest = 0; // keep the treasury maths to the treaty alone
        assertFalse(wars.proposePeace(a, "pay", 500, clock).ok(), "1000 points allow at most 100");
        assertTrue(wars.proposePeace(a, "pay", 100, clock).ok());
        double ee = eps.balance;
        assertTrue(wars.acceptPeace(e, clock).ok());
        assertEquals(ee - 100, eps.balance, 0.001, "the demanded sum left the payer");
    }

    @Test void chunkDemandsFollowPointsToo() {
        extraChunks("Eps", 9000);
        Wars.War w = activeWar("Alpha", "Eps");
        w.attackerScore = 4000;
        assertFalse(wars.proposePeace(a, "chunks", 3, clock).ok(), "4000 points buy 2 chunks");
        assertTrue(wars.proposePeace(a, "chunks", 2, clock).ok());
        assertTrue(wars.acceptPeace(e, clock).ok());
        assertEquals(4, eps.chunks.size());
        assertEquals(2, w.lostChunks.size());
    }

    @Test void endingTheOccupationNeedsPointsFromTheOccupiedAndIsFreeFromTheOccupier() {
        lost("Alpha", "Eps");
        clock += 80 * H; wars.tick(clock);
        eps.balance = 5000;
        assertTrue(wars.declareRevolt(e, clock, Wars.WarMode.CAPTURE).ok());
        Wars.War w = data.wars.get(data.wars.size() - 1);
        wars.tick(w.startsAt); clock = w.startsAt;
        assertFalse(wars.proposePeace(e, "free", 0, clock).ok(), "the occupied side needs 5000 points to demand freedom");
        w.attackerScore = 5000; // the revolting side
        assertTrue(wars.proposePeace(e, "free", 0, clock).ok());
        assertTrue(wars.declinePeace(a, clock).ok());
        assertTrue(wars.proposePeace(a, "free", 0, clock).ok(), "the occupier may always offer freedom");
        assertTrue(wars.acceptPeace(e, clock).ok());
        assertNull(eps.occupiedBy);
    }

    @Test void warChatReachesBothSidesAndTheirRealms() {
        Wars.War w = activeWar("Alpha", "Eps");
        Set<String> aud = wars.chatAudience(w);
        assertTrue(aud.contains("Alpha") && aud.contains("Eps"));
        assertTrue(aud.contains("Beta"), "Alpha's realm (Union) has Beta");
        assertFalse(aud.contains("Zeta"));
    }
}
