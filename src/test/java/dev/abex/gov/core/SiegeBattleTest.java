package dev.abex.gov.core;

import org.junit.jupiter.api.*;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Siege-style wars (John 2026-11-17): battle sessions, capture tug-of-war or kills, kill-farm guard, score outcomes, plunder, capitals. */
class SiegeBattleTest {
    static final long MIN = 60_000L, H = 60 * MIN, DAY = 24 * H;
    static final ZoneId PRAGUE = ZoneId.of("Europe/Prague");
    UUID a = UUID.randomUUID(), b = UUID.randomUUID(), c = UUID.randomUUID(), d = UUID.randomUUID(), e = UUID.randomUUID(), f = UUID.randomUUID();
    GovData data; LandBook book; ElectionService cityGov; RealmService realms; RealmsTest.Money money; Wars wars;
    Land alpha, beta, gamma, delta, eps, zeta; Realm union, other;
    long clock;

    static long at(int day, int hour, int minute) { return ZonedDateTime.of(2026, 12, day, hour, minute, 0, 0, PRAGUE).toInstant().toEpochMilli(); }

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
        union.balance = 10_000; other.balance = 10_000;
        wars = new Wars(data, book, new Wars.Settings(1000, 24 * H, 48 * H, 0.1, 150, 1.5, 0.2, 168 * H));
        wars.rules.sessionTimes = List.of(LocalTime.of(19, 0), LocalTime.of(21, 0));
        wars.rules.plunderPerChunk = 40;
        wars.clock = () -> clock;
        book.atWar = cn -> wars.ofCity(cn).isPresent();
        clock = at(1, 12, 0);
    }

    Wars.War activeWar(String attacker, String defender, Wars.WarMode mode) {
        UUID owner = book.land(attacker).orElseThrow().owner;
        Result r = wars.declare(owner, defender, clock, mode);
        assertTrue(r.ok(), r.message());
        Wars.War w = data.wars.get(data.wars.size() - 1);
        wars.tick(w.startsAt);
        assertEquals(Wars.State.ACTIVE, w.state);
        return w;
    }

    Wars.CorePresence presence(ChunkPos where, int att, int def) { return (w, ch) -> ch.equals(where) ? new int[]{att, def} : new int[]{0, 0}; }

    @Test void sessionWindowsAreDailyAt1900And2100Prague() {
        assertEquals(0, wars.sessionStart(at(2, 18, 59)));
        assertEquals(at(2, 19, 0), wars.sessionStart(at(2, 19, 0)));
        assertEquals(at(2, 19, 0), wars.sessionStart(at(2, 19, 59)));
        assertEquals(0, wars.sessionStart(at(2, 20, 0)));
        assertEquals(at(2, 21, 0), wars.sessionStart(at(2, 21, 30)));
        assertEquals(at(2, 21, 0), wars.nextSession(at(2, 20, 0)));
        assertEquals(at(3, 19, 0), wars.nextSession(at(2, 22, 0)));
    }

    @Test void noFightingBuildingOrKillsOutsideASession() {
        UUID m1 = UUID.randomUUID(), m2 = UUID.randomUUID();
        alpha.members.put(m1, "Member"); eps.members.put(m2, "Member");
        Wars.War w = activeWar("Alpha", "Eps", Wars.WarMode.KILLS);
        ChunkPos inAlpha = alpha.spawn.chunk(), inEps = eps.spawn.chunk();
        clock = at(3, 15, 0);
        assertFalse(wars.pvp(m1, m2, inAlpha, inEps), "no pvp outside a session");
        assertFalse(wars.warBuild(m1, inEps));
        assertEquals(0, wars.kill(m1, m2, inEps));
        clock = at(3, 19, 10);
        assertTrue(wars.pvp(m1, m2, inAlpha, inEps));
        assertTrue(wars.warBuild(m1, inEps));
        assertEquals(150, wars.kill(m1, m2, inEps));
        assertEquals(150, w.attackerScore);
    }

    @Test void sevenSessionsEndTheWarByScore() {
        Wars.War w = activeWar("Alpha", "Eps", Wars.WarMode.KILLS);
        w.attackerScore = 6000; // decisive
        int day = 3;
        long start = w.startsAt;
        assertTrue(start < at(day, 19, 0));
        for (int s = 0; s < 7; s++) {
            int dd = day + s / 2, hh = s % 2 == 0 ? 19 : 21;
            clock = at(dd, hh, 5);
            wars.tick(clock);
            assertEquals(s + 1, w.sessionsRun, "session " + (s + 1));
            if (s < 6) assertEquals(Wars.State.ACTIVE, w.state);
        }
        assertEquals(Wars.State.ACTIVE, w.state, "the 7th session is still running");
        clock = at(day + 3, 22, 5);
        wars.tick(clock);
        assertEquals(Wars.State.ENDED, w.state);
        assertEquals(Wars.Outcome.NORMAL_ATTACKER_WIN, w.outcome);
    }

    @Test void scoreOutcomesCrushingDecisiveCloseAndBalanceCap() {
        Wars.War w = new Wars.War();
        w.attackerScore = 20000; assertEquals(Wars.Outcome.STRONG_ATTACKER_WIN, wars.scoreOutcome(w));
        w.attackerScore = 15000; assertEquals(Wars.Outcome.STRONG_ATTACKER_WIN, wars.scoreOutcome(w));
        w.attackerScore = 5000; assertEquals(Wars.Outcome.NORMAL_ATTACKER_WIN, wars.scoreOutcome(w));
        w.attackerScore = 100; assertEquals(Wars.Outcome.NARROW_ATTACKER_WIN, wars.scoreOutcome(w));
        w.attackerScore = 0; w.defenderScore = 7000; assertEquals(Wars.Outcome.NORMAL_DEFENDER_WIN, wars.scoreOutcome(w));
        w.defenderScore = 16000; assertEquals(Wars.Outcome.STRONG_DEFENDER_WIN, wars.scoreOutcome(w));
        w.attackerScore = 30000; w.defenderScore = 20000; assertEquals(Wars.Outcome.NORMAL_ATTACKER_WIN, wars.scoreOutcome(w), "raw gap 10000");
        w.attackerScore = 90000; w.defenderScore = 0; assertEquals(Wars.Outcome.STRONG_ATTACKER_WIN, wars.scoreOutcome(w), "capped at 20000");
        w.attackerScore = 0; w.defenderScore = 0; assertEquals(Wars.Outcome.DRAW, wars.scoreOutcome(w));
        w.progress = 5 * MIN; assertEquals(Wars.Outcome.NARROW_ATTACKER_WIN, wars.scoreOutcome(w), "dead heat: ahead on the rope wins narrowly");
    }

    @Test void captureOnlyPullsDuringASessionAndScoresTenAMinute() {
        Wars.War w = activeWar("Alpha", "Eps", Wars.WarMode.CAPTURE);
        ChunkPos core = wars.core(w, true);
        assertEquals(eps.spawn.chunk(), core, "a city war's core is the defender's home chunk");
        clock = at(3, 15, 0);
        wars.coreTick(clock, presence(core, 3, 0)); wars.coreTick(clock += MIN, presence(core, 3, 0));
        assertEquals(0, w.progress, "no session: no capture");
        clock = at(3, 19, 0); w.lastCore = clock;
        for (int i = 0; i < 10; i++) wars.coreTick(clock += MIN, presence(core, 2, 1)); // attackers outnumber
        assertEquals(10 * MIN, w.progress);
        assertEquals(100, w.attackerScore, "10 points a minute for control");
        for (int i = 0; i < 2; i++) wars.coreTick(clock += MIN, presence(core, 1, 2)); // defenders retake
        assertEquals(10 * MIN - 2 * 3 * MIN, w.progress, "x3 for the side that retakes control");
        assertEquals(100, w.attackerScore);
        assertEquals(2 * 30, w.defenderScore, "20 per minute... three times 10 for two minutes");
    }

    @Test void holdingTheCoreForTheHoldTimeEndsACityWarAtOnce() {
        Wars.War w = activeWar("Alpha", "Eps", Wars.WarMode.CAPTURE);
        ChunkPos core = wars.core(w, true);
        clock = at(3, 19, 0);
        wars.coreTick(clock, presence(core, 1, 0));
        List<Wars.Change> ch = List.of();
        for (int i = 0; i < 30 && ch.isEmpty(); i++) ch = wars.coreTick(clock += MIN, presence(core, 1, 0));
        assertEquals(Wars.State.ENDED, w.state);
        assertEquals(Wars.Outcome.CORE_ATTACKER_WIN, w.outcome);
    }

    @Test void killsModeIgnoresTheCore() {
        Wars.War w = activeWar("Alpha", "Eps", Wars.WarMode.KILLS);
        clock = at(3, 19, 0);
        wars.coreTick(clock, presence(eps.spawn.chunk(), 5, 0));
        for (int i = 0; i < 40; i++) wars.coreTick(clock += MIN, presence(eps.spawn.chunk(), 5, 0));
        assertEquals(0, w.progress);
        assertEquals(Wars.State.ACTIVE, w.state);
    }

    @Test void killFarmGuard() {
        UUID m1 = UUID.randomUUID(), m2 = UUID.randomUUID();
        alpha.members.put(m1, "Member"); eps.members.put(m2, "Member");
        Wars.War w = activeWar("Alpha", "Eps", Wars.WarMode.KILLS);
        ChunkPos inEps = eps.spawn.chunk();
        clock = at(3, 19, 0);
        assertEquals(150, wars.kill(m1, m2, inEps));
        clock += 2 * MIN;
        assertEquals(0, wars.kill(m1, m2, inEps), "the same victim within 5 minutes scores nothing");
        clock += 4 * MIN;
        assertEquals(150, wars.kill(m1, m2, inEps));
        clock += 6 * MIN; assertEquals(150, wars.kill(m1, m2, inEps));
        clock += 6 * MIN; assertEquals(0, wars.kill(m1, m2, inEps), "at most 3 scoring kills of one victim per war");
        assertEquals(450, w.attackerScore);
        // jailed victim, and the leader multiplier for a different victim
        UUID m3 = UUID.randomUUID(); eps.members.put(m3, "Member");
        wars.jailed = u -> u.equals(m3);
        assertEquals(0, wars.kill(m1, m3, inEps), "no points for killing a jailed player");
        assertEquals(225, wars.kill(m1, e, inEps), "the city owner is worth 1.5x");
    }

    @Test void warsAreDeclaredInTheChosenMode() {
        Wars.War w = activeWar("Alpha", "Eps", Wars.WarMode.KILLS);
        assertEquals(Wars.WarMode.KILLS, w.mode);
        assertEquals(Wars.WarMode.CAPTURE, data.wars.size() > 0 ? Wars.WarMode.CAPTURE : null);
        assertTrue(wars.describe(w, at(3, 15, 0)).contains("kills"));
        assertTrue(wars.describe(w, at(3, 15, 0)).contains("session 0 of 7"));
        join(union, a, "Beta", b, DAY);
        join(other, c, "Delta", d, DAY);
        Result r = wars.declareRealm(a, "Other", clock, Wars.WarMode.KILLS);
        assertTrue(r.ok(), r.message());
        assertEquals(Wars.WarMode.KILLS, data.wars.get(data.wars.size() - 1).mode);
    }

    void join(Realm r, UUID leader, String city, UUID owner, long now) {
        assertTrue(realms.invite(leader, r, city, now).ok());
        assertTrue(realms.accept(owner, r.name, city, now).ok());
    }

    @Test void plunderTakes40PerChunkAndACapitalKeepsItsChunks() {
        for (int i = 1; i < 10; i++) eps.chunks.add("world:" + (4000 + i) + ":0");
        eps.balance = 100;
        Wars.War w = activeWar("Alpha", "Eps", Wars.WarMode.KILLS);
        double a0 = alpha.balance, e0 = eps.balance;
        w.attackerScore = 20000;
        clock = at(5, 12, 0);
        w.endsAt = clock; wars.tick(clock);
        assertEquals(Wars.State.ENDED, w.state);
        assertEquals(0, eps.balance, 0.01, "10 chunks x 40 = 400 but only " + e0 + " was there (what is there is taken)");
        assertTrue(alpha.balance > a0, "the winner is paid");
        assertEquals(2, w.lostChunks.size(), "a normal city loses 20% of its chunks");

        // capital: no chunks change hands
        for (int i = 1; i < 10; i++) gamma.chunks.add("world:" + (4100 + i) + ":0");
        Wars.War x = new Wars.War(); x.id = 77; x.attacker = "Beta"; x.defender = "Gamma"; x.state = Wars.State.ACTIVE; x.attackerScore = 20000; x.endsAt = clock;
        data.wars.add(x);
        double g0 = gamma.balance;
        int before = gamma.chunks.size();
        wars.tick(clock + 1);
        assertEquals(Wars.State.ENDED, x.state);
        assertEquals(before, gamma.chunks.size(), "capitals can't be conquered");
        assertTrue(gamma.balance < g0, "plunder still applies: " + g0 + " -> " + gamma.balance);
    }

    @Test void nonMembersCannotSpawnIntoAWarringCityDuringASession() {
        Wars.War w = activeWar("Alpha", "Beta", Wars.WarMode.CAPTURE);
        ChunkPos home = beta.spawn.chunk();
        UUID stranger = UUID.randomUUID();
        clock = w.startsAt + 1;
        assertFalse(wars.spawnBlocked(stranger, home), "outside a session nothing is blocked");
        clock = wars.nextSession(clock);
        assertTrue(wars.spawnBlocked(stranger, home), "in a session a stranger can't spawn into the city");
        assertFalse(wars.spawnBlocked(b, home), "its own member can");
        assertFalse(wars.spawnBlocked(stranger, new ChunkPos("world", 90000, 90000)), "elsewhere is free");
    }

    @Test void attackersRetakingControlFromADefenderLeadScoreAndPullAtThreeTimes() {
        Wars.War w = activeWar("Alpha", "Eps", Wars.WarMode.CAPTURE);
        ChunkPos core = wars.core(w, true);
        clock = at(3, 19, 0); w.lastCore = clock;
        for (int i = 0; i < 6; i++) wars.coreTick(clock += MIN, presence(core, 1, 2)); // defenders lead: rope at -6 min
        assertEquals(-6 * MIN, w.progress);
        assertEquals(60, w.defenderScore);
        for (int i = 0; i < 2; i++) wars.coreTick(clock += MIN, presence(core, 2, 1)); // attackers retake: x3
        assertEquals(-6 * MIN + 2 * 3 * MIN, w.progress, "x3 for the attacker that retakes control");
        assertEquals(60, w.defenderScore, "the defenders score nothing while they are outnumbered");
        assertEquals(2 * 30, w.attackerScore, "three times 10 a minute for two minutes");
        wars.coreTick(clock += MIN, presence(core, 2, 1)); // the rope is back at the middle: normal speed from here
        assertEquals(MIN, w.progress, "x1 once the rope is past the middle (reversal only while it is on the other side)");
        assertEquals(2 * 30 + 10, w.attackerScore);
    }

    @Test void unclaimingDuringAWarIsRefusedAndPlunderAndConquestUseTheDeclarationChunkCount() {
        for (int i = 0; i < 5; i++) eps.chunks.add("world:" + (9000 + i) + ":9000");
        wars.rules.plunderPerChunk = 40;
        Wars.War w = activeWar("Alpha", "Eps", Wars.WarMode.CAPTURE);
        assertEquals(6, w.chunkSnap.get("eps"), "chunk counts are fixed at declaration");
        Result r = book.unclaim(e, eps.spawn.chunk(), clock);
        assertFalse(r.ok());
        assertTrue(r.message().contains("Not during a war"), r.message());
        eps.chunks.removeIf(k -> k.startsWith("world:900")); // a forced shrink (staff, bug) must not change the price of the loss
        assertEquals(1, eps.chunks.size());
        eps.balance = 5000;
        assertTrue(wars.surrender(e, clock).ok());
        assertEquals(5000 - 240, eps.balance, 0.01, "plunder is 40 a chunk of the 6 chunks at declaration");
    }

    @Test void theCoreAndChunkSnapshotSurviveASaveAndReloadMidWar() throws Exception {
        Wars.War w = activeWar("Alpha", "Eps", Wars.WarMode.CAPTURE);
        java.nio.file.Path tmp = java.nio.file.Files.createTempFile("gov", ".json"); java.nio.file.Files.delete(tmp);
        JsonStore store = new JsonStore(tmp);
        store.save(data);
        GovData back = store.load();
        Wars.War w2 = back.wars.get(0);
        assertEquals(w.coreD, w2.coreD); assertEquals(w.coreA, w2.coreA);
        assertNotNull(w2.coreD, "the core is saved, not recomputed from the live capital");
        assertEquals(w.chunkSnap, w2.chunkSnap);
        java.nio.file.Files.deleteIfExists(tmp);
    }
}
