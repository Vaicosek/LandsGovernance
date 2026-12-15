package dev.abex.gov.core;

import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Nation wars (John 2026-11-17): a realm declares on a realm, every city of both is at war, the lists are locked in; core capture, buffer and border rules. */
class RealmWarTest {
    static final long H = 3_600_000L, DAY = 24 * H;
    UUID a = UUID.randomUUID(), b = UUID.randomUUID(), c = UUID.randomUUID(), d = UUID.randomUUID(), e = UUID.randomUUID(), f = UUID.randomUUID();
    GovData data; LandBook book; ElectionService cityGov; RealmService realms; RealmsTest.Money money; Wars wars;
    Land alpha, beta, gamma, delta, eps, zeta; Realm union, other;
    UUID lastOwner;

    ChunkPos at(int x) { return new ChunkPos("world", x, 0); }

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
        wars.rules.joinLockMillis = 0; // the join lock has its own tests
        realms.atWar(cn -> wars.ofCity(cn).isPresent()); book.atWar = cn -> wars.ofCity(cn).isPresent();
    }

    void join(Realm r, UUID leader, String city, UUID owner, long now) {
        assertTrue(realms.invite(leader, r, city, now).ok());
        assertTrue(realms.accept(owner, r.name, city, now).ok());
    }

    Result found(String name, int x, int z, long now) {
        UUID u = UUID.randomUUID();
        Result r = book.create(u, name, new ChunkPos("world", x, z), now);
        if (r.ok()) { book.land(name).orElseThrow().balance = 5000; lastOwner = u; }
        return r;
    }

    Wars.CorePresence presence(ChunkPos where, int att, int def) { return (w, ch) -> ch.equals(where) ? new int[]{att, def} : new int[]{0, 0}; }

    @Test void onlyTheRealmLeaderDeclaresAndTheRealmTreasuryPays() {
        assertFalse(wars.declareRealm(b, "Other", 2 * DAY).ok(), "a city owner in the realm is not its leader");
        assertFalse(wars.declareRealm(e, "Other", 2 * DAY).ok(), "no realm, no realm war");
        assertFalse(wars.declareRealm(a, "Union", 2 * DAY).ok(), "not on itself");
        assertFalse(wars.declareRealm(a, "Nowhere", 2 * DAY).ok());
        double cost = wars.realmCost(other);
        assertEquals(2 * 1000.0, cost, 0.001, "city war cost times the two cities on the other side");
        Result r = wars.declareRealm(a, "Other", 2 * DAY);
        assertTrue(r.ok(), r.message());
        assertEquals(10_000 - cost, union.balance, 0.001);
        assertEquals(4990, alpha.balance, 0.001, "city treasury untouched (10 was the realm founding fee)");
        assertEquals(cost, data.wars.get(0).chest, 0.001);
        assertTrue(data.wars.get(0).realm);
    }

    @Test void poorRealmCantDeclare() {
        union.balance = 1999;
        assertFalse(wars.declareRealm(a, "Other", 2 * DAY).ok());
        assertTrue(data.wars.isEmpty());
        assertEquals(1999, union.balance, 0.001);
    }

    @Test void thereAreNoNeutralCitiesInARealm() {
        assertFalse(book.setNeutral(d, "Delta", true, 2 * DAY).ok(), "a realm city can't be neutral");
        assertTrue(book.setNeutral(e, "Eps", true, 2 * DAY).ok(), "a city without a realm still can");
        join(union, a, "Eps", e, 3 * DAY);
        assertFalse(eps.neutral, "joining a realm clears neutrality");
        assertFalse(book.setNeutral(e, "Eps", true, 5 * DAY).ok());
    }

    @Test void everyCityOfBothRealmsIsAtWarOutsidersStayOut() {
        assertEquals(2, wars.warCities(other).size());
        assertEquals(2000.0, wars.realmCost(other), 0.001);
        assertTrue(book.setNeutral(f, "Zeta", true, 2 * DAY).ok());
        assertTrue(wars.declareRealm(a, "Other", 2 * DAY).ok());
        Wars.War w = data.wars.get(0);
        assertEquals(List.of("Alpha", "Beta"), w.attackerSide());
        assertEquals(List.of("Gamma", "Delta"), w.defenderSide());
        assertTrue(wars.ofCity("Delta").isPresent(), "no exemption inside the realm");
        assertTrue(wars.ofCity("Eps").isEmpty());
        assertTrue(wars.ofCity("Zeta").isEmpty(), "a city without a realm stays out");
    }

    @Test void citiesJoiningOrLeavingMidWarChangeNothing() {
        assertTrue(wars.declareRealm(a, "Other", 2 * DAY).ok());
        Wars.War w = data.wars.get(0);
        realms.leave(b, union, "Beta", 3 * DAY);
        join(union, a, "Eps", e, 3 * DAY);
        assertEquals(List.of("Alpha", "Beta"), w.attackerSide(), "locked at the declaration");
        assertTrue(wars.ofCity("Eps").isEmpty(), "a city that joins later stays out of that war");
        assertTrue(wars.ofCity("Beta").isPresent(), "a city that left is still in until the war ends");
    }

    @Test void sameTimingAsCityWarsAndFightingRulesApplyToAllCities() {
        UUID memberB = UUID.randomUUID(), memberD = UUID.randomUUID();
        beta.members.put(memberB, "Citizen"); delta.members.put(memberD, "Citizen");
        assertTrue(wars.declareRealm(a, "Other", 2 * DAY).ok());
        Wars.War w = data.wars.get(0);
        assertEquals(2 * DAY + 24 * H, w.startsAt);
        assertEquals(w.startsAt + 48 * H, w.endsAt);
        assertTrue(wars.tick(2 * DAY + 23 * H).isEmpty());
        assertEquals(Wars.State.ACTIVE, wars.tick(w.startsAt).get(0).to());
        assertEquals("attacker", wars.side(w, memberB));
        assertEquals("defender", wars.side(w, memberD));
        assertEquals("attacker", wars.side(w, a));
        assertNull(wars.side(w, e), "a player of a city outside the war is not in it");
        assertTrue(w.chest > 3000, "both realms add their chest share when it starts");
    }

    @Test void aCityWarInsideARealmWarIsRefusedAndSoIsAnotherRealmWar() {
        assertTrue(wars.declareRealm(a, "Other", 2 * DAY).ok());
        assertFalse(wars.declare(a, "Gamma", 2 * DAY).ok(), "already at war");
        assertFalse(wars.declare(b, "Delta", 2 * DAY).ok(), "already at war");
        assertFalse(wars.declareRealm(c, "Union", 2 * DAY).ok(), "the realm is already in a realm war");
    }

    @Test void cityCannotSurrenderARealmWarAloneButTheLeaderCan() {
        assertTrue(wars.declareRealm(a, "Other", 2 * DAY).ok());
        Wars.War w = data.wars.get(0);
        wars.tick(w.startsAt);
        assertFalse(wars.surrender(b, w.startsAt + H).ok(), "a city owner can't end a realm war");
        assertFalse(wars.surrenderRealm(b, w.startsAt + H).ok());
        assertTrue(wars.surrenderRealm(c, w.startsAt + H).ok());
        assertEquals(Wars.State.ENDED, w.state);
        assertEquals(Wars.Outcome.SURRENDER_DEFENDER, w.outcome);
        assertTrue(union.balance > 10_000 - 2000 + 1999, "the attacker realm gets the chest");
    }

    @Test void noCoreTakenHoldBreaksThenChunksBreakThenDraw() {
        assertEquals(Wars.Outcome.NARROW_ATTACKER_WIN, Wars.realmOutcome(60_000, 0, 1, 99));
        assertEquals(Wars.Outcome.NARROW_DEFENDER_WIN, Wars.realmOutcome(0, 60_000, 99, 1));
        assertEquals(Wars.Outcome.NARROW_ATTACKER_WIN, Wars.realmOutcome(0, 0, 8, 5), "chunks only break a tie");
        assertEquals(Wars.Outcome.DRAW, Wars.realmOutcome(0, 0, 5, 5));
    }

    @Test void holdingTheDefendersCoreFor30MinutesWinsWhateverTheClaimSize() {
        for (int i = 1; i <= 8; i++) assertTrue(book.claim(c, new ChunkPos("world", 20 + i, 0)).ok()); // the defender is much bigger
        assertTrue(wars.declareRealm(a, "Other", 2 * DAY).ok());
        Wars.War w = data.wars.get(0);
        wars.tick(w.startsAt);
        ChunkPos core = wars.core(w, true);
        assertEquals(gamma.spawn.chunk(), core, "the core is the capital's home chunk");
        long t = w.startsAt;
        for (int i = 0; i < 29; i++) { t += 60_000; assertTrue(wars.coreTick(t, presence(core, 2, 0)).isEmpty(), "minute " + i); }
        assertEquals(Wars.State.ACTIVE, w.state);
        t += 60_000;
        assertEquals(1, wars.coreTick(t, presence(core, 2, 0)).size());
        assertEquals(Wars.Outcome.CORE_ATTACKER_WIN, w.outcome);
        assertEquals(Wars.State.ENDED, w.state);
    }

    @Test void aTieOrEmptyCoreMovesTheRopeNowhereAndTheRetakingSideGetsTheBonus() {
        assertTrue(wars.declareRealm(a, "Other", 2 * DAY).ok());
        Wars.War w = data.wars.get(0);
        wars.tick(w.startsAt);
        ChunkPos core = wars.core(w, true);
        long t = w.startsAt;
        for (int i = 0; i < 20; i++) wars.coreTick(t += 60_000, presence(core, 1, 0));
        assertEquals(20 * 60_000L, w.progress);
        wars.coreTick(t += 60_000, presence(core, 1, 1)); // a defender walks in: equal numbers, nobody pulls
        wars.coreTick(t += 60_000, presence(core, 0, 0));
        assertEquals(20 * 60_000L, w.progress, "the rope stays where it is");
        assertEquals(Wars.State.ACTIVE, w.state);
        for (int i = 0; i < 4; i++) wars.coreTick(t += 60_000, presence(core, 1, 2)); // defenders outnumber: x3 while retaking
        assertEquals(20 * 60_000L - 4 * 3 * 60_000L, w.progress, "the side that retakes control pulls three times as fast");
        assertTrue(w.attackerBest >= 20 * 60_000L, "the best pull is remembered for the tie-break");
    }

    @Test void theDefenderHoldingItsOwnCoreWins() {
        assertTrue(wars.declareRealm(a, "Other", 2 * DAY).ok());
        Wars.War w = data.wars.get(0);
        wars.tick(w.startsAt);
        ChunkPos core = wars.core(w, true);
        assertEquals(gamma.spawn.chunk(), core, "the core is the defender's capital home chunk");
        long t = w.startsAt;
        for (int i = 0; i < 31; i++) wars.coreTick(t += 60_000, presence(core, 0, 1));
        assertEquals(Wars.Outcome.CORE_DEFENDER_WIN, w.outcome);
    }

    @Test void warRunsToTheEndWithNoCoreTakenAndTheNarrowWinnerGetsMostOfTheChest() {
        assertTrue(book.claim(a, at(1)).ok());
        assertTrue(book.claim(a, at(2)).ok());
        assertTrue(wars.declareRealm(a, "Other", 2 * DAY).ok());
        Wars.War w = data.wars.get(0);
        wars.tick(w.startsAt);
        double chest = w.chest, before = union.balance, otherBefore = other.balance;
        assertEquals(Wars.State.ENDED, wars.tick(w.endsAt).get(0).to());
        assertEquals(Wars.Outcome.NARROW_ATTACKER_WIN, w.outcome, "chunks break the tie when nobody held a core");
        double toA = Math.floor(chest * 0.75 * 100) / 100;
        assertEquals(before + toA, union.balance, 0.01);
        assertEquals(otherBefore + chest - toA, other.balance, 0.02);
        assertEquals(0, w.chest, 0.001);
    }

    @Test void immunityAfterwards() {
        assertTrue(wars.declareRealm(a, "Other", 2 * DAY).ok());
        Wars.War w = data.wars.get(0);
        wars.tick(w.startsAt); wars.tick(w.endsAt);
        assertFalse(wars.declareRealm(a, "Other", w.endsAt + H).ok(), "protected after the war");
    }

    @Test void joinLockStopsADeclarationForSevenDaysCountingTheJoiningCity() {
        wars.rules.joinLockMillis = 7 * DAY;
        assertFalse(wars.declareRealm(a, "Other", 5 * DAY).ok(), "Beta joined on day 1");
        assertTrue(wars.declareRealm(a, "Other", 8 * DAY).ok());
    }

    @Test void aCityThatJoinsLaterStartsTheLockAgain() {
        wars.rules.joinLockMillis = 7 * DAY;
        join(union, a, "Eps", e, 7 * DAY);
        assertFalse(wars.declareRealm(a, "Other", 8 * DAY).ok(), "Eps joined a day ago");
        assertTrue(wars.declareRealm(a, "Other", 15 * DAY).ok());
    }

    @Test void aWarNeedsACapitalOfAgeAndMembers() {
        wars = new Wars(data, book, new Wars.Settings(1000, 24 * H, 48 * H, 0.1, 10, 1.5, 0.2, 72 * H, 0, 10, 0));
        wars.rules.joinLockMillis = 0; wars.rules.minCityAgeMillis = 21 * DAY;
        assertFalse(wars.declareRealm(a, "Other", 30 * DAY).ok(), "one member is too few");
        for (int i = 0; i < 9; i++) alpha.members.put(UUID.randomUUID(), "Citizen");
        assertEquals(10, alpha.members.size());
        assertFalse(wars.declareRealm(a, "Other", 20 * DAY).ok(), "20 days is too young");
        assertTrue(wars.declareRealm(a, "Other", 22 * DAY).ok());
    }

    @Test void aCityWarAlsoNeedsAgeAndMembers() {
        wars = new Wars(data, book, new Wars.Settings(1000, 24 * H, 48 * H, 0.1, 10, 1.5, 0.2, 72 * H, 0, 10, 0));
        wars.rules.minCityAgeMillis = 21 * DAY;
        for (int i = 0; i < 9; i++) eps.members.put(UUID.randomUUID(), "Citizen");
        assertFalse(wars.declare(e, "Zeta", 20 * DAY).ok(), "too young");
        assertTrue(wars.declare(e, "Zeta", 22 * DAY).ok());
    }

    // ----- hard buffer, soft border, border-claim wars -----

    @Test void hardBufferRefusesAClaimWithinTenChunksOfAnotherRealmUnlessAllowed() {
        book.realmBuffer = 10; book.realmBorder = 30;
        assertFalse(found("Near", 30, 10, 0).ok(), "10 chunks from Delta: refused");
        assertFalse(realms.allowClaims(d, other, "Near", true).ok(), "only the leader allows");
        assertTrue(realms.allowClaims(c, other, "Near", true).ok());
        assertTrue(found("Near", 30, 10, 0).ok(), "the leader allowed it");
        assertTrue(book.claim(lastOwner, new ChunkPos("world", 30, 9)).ok(), "claims of an allowed city stay allowed");
    }

    @Test void outpostsFollowTheBufferToo() {
        book.realmBuffer = 10; book.realmBorder = 30;
        assertFalse(book.outpost(e, "Eps", new ChunkPos("world", 35, 5), 0).ok());
    }

    @Test void sameRealmCitiesKeepOnlyTheNormalDistance() {
        book.realmBuffer = 10; book.realmBorder = 30;
        assertTrue(book.claim(b, new ChunkPos("world", 9, 0)).ok(), "Beta is 9 chunks from Alpha but they share a realm");
    }

    @Test void softBorderGivesTheRealmARightAndWarnsTheClaimer() {
        book.realmBuffer = 10; book.realmBorder = 30;
        Result r = found("Edge11", 30, 11, 5 * DAY);
        assertTrue(r.ok(), r.message());
        assertTrue(r.message().contains("can now declare war on you"), r.message());
        assertTrue(book.hasBorderRight("Other", "Edge11", 5 * DAY));
        assertTrue(book.hasBorderRight("Union", "Edge11", 5 * DAY), "Beta is 20 chunks away");
        assertEquals(List.of("Edge11"), book.borderTargets("Other", 5 * DAY));
    }

    @Test void borderEdgesTenIsRefusedThirtyGivesARightThirtyOneNone() {
        book.realmBuffer = 10; book.realmBorder = 30;
        assertFalse(found("E10", 30, 10, 0).ok());
        assertTrue(found("E30", 30, 30, 0).ok());
        assertTrue(book.hasBorderRight("Other", "E30", 0));
        assertTrue(found("E31", 30, 31, 0).ok());
        assertFalse(book.hasBorderRight("Other", "E31", 0));
        assertFalse(book.hasBorderRight("Union", "E31", 0));
    }

    @Test void claimsThatExistedBeforeTheRealmReachedThemGiveNoRight() {
        book.realmBuffer = 10; book.realmBorder = 30;
        assertFalse(book.hasBorderRight("Other", "Zeta", 0), "Zeta was founded before the zones existed");
        assertTrue(found("Late", 30, 15, 0).ok());
        assertTrue(book.hasBorderRight("Other", "Late", 0));
    }

    @Test void aBorderRightLastsWhileTheClaimExistsAndFourteenDaysAtMost() {
        book.realmBuffer = 10; book.realmBorder = 30;
        assertTrue(found("Edge", 30, 20, 0).ok());
        assertTrue(book.hasBorderRight("Other", "Edge", 13 * DAY));
        assertFalse(book.hasBorderRight("Other", "Edge", 15 * DAY), "expired");
        assertTrue(found("Gone", 30, 31, 0).ok());
        assertFalse(book.hasBorderRight("Other", "Gone", DAY));
        assertTrue(book.claim(lastOwner, new ChunkPos("world", 30, 30)).ok());
        assertTrue(book.hasBorderRight("Other", "Gone", DAY), "a new claim into the zone gives the right");
        book.unclaimNewest(book.land("Gone").orElseThrow());
        assertFalse(book.hasBorderRight("Other", "Gone", DAY), "the claim is gone, the right is gone");
    }

    @Test void borderWarIgnoresTargetProtectionCostsTheBaseOnlyAndTheClaimerIsTheOnlyDefender() {
        book.realmBuffer = 10; book.realmBorder = 30;
        assertTrue(found("Proxy", 45, 30, 0).ok(), "30 chunks from Delta, 35 from Beta");
        book.land("Proxy").orElseThrow().neutral = true;
        assertFalse(wars.declareRealm(a, "Proxy", 2 * DAY).ok(), "Union has no right against Proxy");
        double before = other.balance;
        Result r = wars.declareRealm(c, "Proxy", 2 * DAY);
        assertTrue(r.ok(), r.message());
        Wars.War w = data.wars.get(0);
        assertTrue(w.border && w.realm);
        assertEquals(List.of("Proxy"), w.defenderSide());
        assertEquals(before - 1000, other.balance, 0.001, "base cost only, no per-city or per-chunk part");
        assertTrue(wars.ofCity("Proxy").isPresent());
        assertFalse(wars.declareRealm(c, "Proxy", 2 * DAY).ok(), "already at war");
    }

    @Test void borderWarHonoursImmunityAndUsesUpTheRight() {
        book.realmBuffer = 10; book.realmBorder = 30;
        assertTrue(found("Proxy", 45, 30, 0).ok());
        data.warImmunity.put("proxy", 100 * DAY);
        Result protectedRes = wars.declareRealm(c, "Proxy", 2 * DAY);
        assertFalse(protectedRes.ok(), "post-war immunity applies to a border war too");
        data.warImmunity.clear();
        assertTrue(wars.declareRealm(c, "Proxy", 2 * DAY).ok());
        assertFalse(book.hasBorderRight("Other", "Proxy", 2 * DAY), "the border right is consumed by the war");
        Wars.War w = data.wars.get(0);
        wars.surrender(book.land("Proxy").orElseThrow().owner, 3 * DAY);
        assertFalse(wars.declareRealm(c, "Proxy", 30 * DAY).ok(), "no second war on the same claim without a new right");
    }

    @Test void coreIsFixedAtDeclarationAndCapitalOrHomeCannotMoveInAWar() {
        Result r = wars.declareRealm(a, "Other", 2 * DAY);
        assertTrue(r.ok(), r.message());
        Wars.War w = data.wars.get(0);
        ChunkPos before = wars.core(w, true);
        assertEquals(gamma.spawn.chunk(), before);
        Result move = realms.capital(c, other, "Delta", 3 * DAY, false);
        assertFalse(move.ok());
        assertTrue(move.message().contains("Not during a war"), move.message());
        Result staffMove = realms.capital(c, other, "Delta", 3 * DAY, true);
        assertFalse(staffMove.ok(), "staff (ops) can not move a capital mid-war either");
        assertTrue(staffMove.message().contains("Not during a war"), staffMove.message());
        Result home = book.setSpawn(c, "Gamma", new Spot("world", 161 * 2 + 5, 70, 5, 0, 0));
        assertFalse(home.ok());
        assertTrue(home.message().contains("Not during a war"), home.message());
        gamma.spawn = new Spot("world", 161 * 2 + 20, 70, 20, 0, 0); // even a forced change (staff, bug) can't move the core of the war
        assertEquals(before, wars.core(w, true), "the core was snapshotted at declaration");
    }

    @Test void borderWarSurrenderGoesThroughTheClaimerCityAndMoneyIsConserved() {
        book.realmBuffer = 10; book.realmBorder = 30;
        assertTrue(found("Proxy", 45, 30, 0).ok());
        UUID owner = lastOwner;
        assertTrue(wars.declareRealm(c, "Proxy", 2 * DAY).ok());
        Wars.War w = data.wars.get(0);
        wars.tick(w.startsAt);
        Land proxy = book.land("Proxy").orElseThrow();
        double total = proxy.balance + other.balance + w.chest;
        assertTrue(wars.surrender(owner, w.startsAt + H).ok(), "the claimer city can end it");
        assertEquals(Wars.Outcome.SURRENDER_DEFENDER, w.outcome);
        assertEquals(total, proxy.balance + other.balance, 0.05, "money is conserved");
    }
}
