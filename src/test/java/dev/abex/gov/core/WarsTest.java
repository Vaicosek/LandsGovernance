package dev.abex.gov.core;

import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class WarsTest {
    static final long H = 3_600_000L;
    UUID ownA = UUID.randomUUID(), ownD = UUID.randomUUID(), citA = UUID.randomUUID(), citD = UUID.randomUUID(), outsider = UUID.randomUUID();
    GovData data; LandBook book; Wars wars; Land a, d;
    ChunkPos at(int x) { return new ChunkPos("world", x, 0); }

    @BeforeEach void setup() {
        data = new GovData();
        book = new LandBook(data, Phase1Test.roles(), new ClaimSettings(50, 0));
        assertTrue(book.create(ownA, "Attack", at(0), 0).ok());
        assertTrue(book.create(ownD, "Defend", at(100), 0).ok());
        for (int x = 1; x < 10; x++) assertTrue(book.claim(ownD, at(100 + x)).ok());
        a = book.land("Attack").orElseThrow(); d = book.land("Defend").orElseThrow();
        a.members.put(citA, "Citizen"); d.members.put(citD, "Citizen");
        a.balance = 2000; d.balance = 1000;
        wars = new Wars(data, book, Wars.Settings.defaults());
    }

    @Test void declareChargesAndNeedsRights() {
        assertFalse(wars.declare(citA, "Defend", 0).ok(), "a plain citizen can't declare");
        assertFalse(wars.declare(ownA, "Attack", 0).ok(), "not on itself");
        assertFalse(wars.declare(ownA, "Nowhere", 0).ok());
        Result r = wars.declare(ownA, "Defend", 0);
        assertTrue(r.ok(), r.message());
        assertEquals(1000, a.balance, 0.001);
        assertEquals(1000, data.wars.get(0).chest, 0.001);
        assertFalse(wars.declare(ownD, "Attack", 1).ok(), "already at war");
    }

    @Test void neutralCitiesStayOutOfWars() {
        assertTrue(book.setNeutral(ownD, "Defend", true, 0).ok());
        assertFalse(wars.declare(ownA, "Defend", 0).ok(), "can't declare on a neutral city");
        assertTrue(data.wars.isEmpty());
        assertEquals(2000, a.balance, 0.001, "nothing charged");
        assertTrue(book.setNeutral(ownA, "Attack", true, 0).ok());
        assertTrue(book.setNeutral(ownD, "Defend", false, 24 * H).ok());
        assertFalse(wars.declare(ownA, "Defend", 24 * H).ok(), "a neutral city can't declare");
    }

    @Test void tooPoorCantDeclare() {
        a.balance = 999;
        assertFalse(wars.declare(ownA, "Defend", 0).ok());
        assertTrue(data.wars.isEmpty());
    }

    @Test void noticeThenFightThenEnd() {
        wars.declare(ownA, "Defend", 0);
        Wars.War w = data.wars.get(0);
        assertTrue(wars.tick(23 * H).isEmpty());
        assertFalse(wars.pvp(citA, citD, at(100), at(100)), "no PvP during the notice time");
        assertFalse(wars.warBuild(citA, at(100)));
        List<Wars.Change> ch = wars.tick(24 * H);
        assertEquals(Wars.State.ACTIVE, ch.get(0).to());
        // both pay 10% of their treasury: 100 + 100
        assertEquals(1200, w.chest, 0.001);
        assertEquals(900, a.balance, 0.001);
        assertEquals(900, d.balance, 0.001);
        assertTrue(wars.pvp(citA, citD, at(100), at(0)));
        assertFalse(wars.pvp(citA, citD, at(100), at(500)), "not in the wild");
        assertFalse(wars.pvp(citA, outsider, at(100), at(100)), "not with outsiders");
        assertFalse(wars.pvp(citA, ownA, at(0), at(0)), "not on your own side");
        assertTrue(wars.warBuild(citA, at(101)), "attackers build in the defender city");
        assertFalse(wars.warBuild(citA, at(0)), "war gives nothing in your own city");
        assertTrue(wars.warBuild(citD, at(0)));
        assertFalse(wars.warBuild(outsider, at(101)));
        assertEquals(15, wars.kill(citA, ownD), "the owner counts 1.5x");
        assertEquals(10, wars.kill(citA, citD));
        assertEquals(0, wars.kill(citA, outsider));
        ch = wars.tick(72 * H);
        assertEquals(Wars.State.ENDED, ch.get(0).to());
        assertEquals(Wars.Outcome.STRONG_ATTACKER_WIN, w.outcome);
        assertEquals(0, w.chest, 0.001);
        assertEquals(Math.round(900 + 1200 * w.outcome.attackerShare), Math.round(a.balance));
        assertEquals(2, w.lostChunks.size(), "20% of the 10 defender chunks");
        assertEquals(8, d.chunks.size());
        assertFalse(wars.declare(ownA, "Defend", 73 * H).ok(), "defender immunity");
        a.balance = 5000;
        assertTrue(wars.declare(ownA, "Defend", 72 * H + 73 * H).ok(), "after immunity");
    }

    @Test void outcomeBands() {
        assertEquals(Wars.Outcome.DRAW, Wars.outcome(0, 0));
        assertEquals(Wars.Outcome.DRAW, Wars.outcome(10, 10));
        assertEquals(Wars.Outcome.NARROW_ATTACKER_WIN, Wars.outcome(60, 40));
        assertEquals(Wars.Outcome.NORMAL_ATTACKER_WIN, Wars.outcome(70, 30));
        assertEquals(Wars.Outcome.STRONG_DEFENDER_WIN, Wars.outcome(0, 10));
    }

    @Test void surrenderEndsAndPaysOtherSide() {
        wars.declare(ownA, "Defend", 0);
        wars.tick(24 * H);
        assertFalse(wars.surrender(citD, 25 * H).ok(), "a plain citizen can't surrender");
        Result r = wars.surrender(ownD, 25 * H);
        assertTrue(r.ok(), r.message());
        Wars.War w = data.wars.get(0);
        assertEquals(Wars.State.ENDED, w.state);
        assertEquals(Wars.Outcome.SURRENDER_DEFENDER, w.outcome);
        assertTrue(wars.open().isEmpty());
        assertFalse(wars.pvp(citA, citD, at(100), at(100)));
    }

    @Test void deletedCityEndsTheWar() {
        wars.declare(ownA, "Defend", 0);
        wars.tick(24 * H);
        data.lands.remove(d.name.toLowerCase(Locale.ROOT));
        data.lands.values().removeIf(l -> l == d);
        assertEquals(Wars.State.ENDED, wars.tick(25 * H).get(0).to());
        assertTrue(a.balance > 900, "the chest goes to the city that is left");
    }

    Wars.Settings strict() {
        return new Wars.Settings(1000, 24 * H, 48 * H, 0.1, 10, 1.5, 0.2, 72 * H, 7 * 24 * H, 3, 100);
    }

    @Test void declareNeedsMembersCooldownAndScalesWithChunks() {
        wars = new Wars(data, book, strict());
        assertFalse(wars.declare(ownA, "Defend", 0).ok(), "Attack has 2 members, 3 needed");
        a.members.put(UUID.randomUUID(), "Citizen");
        a.balance = 5000;
        assertEquals(2000, wars.cost(d), 0.001, "1000 + 100 per chunk x 10 chunks");
        assertTrue(wars.declare(ownA, "Defend", 0).ok());
        assertEquals(3000, a.balance, 0.001);
        wars.surrender(ownA, 1); // cancelled before it began
        d.members.put(UUID.randomUUID(), "Citizen");
        assertFalse(wars.declare(ownA, "Defend", 2 * 24 * H).ok(), "same target again within 7 days");
        assertTrue(wars.declare(ownA, "Defend", 8 * 24 * H).ok(), "after the cooldown");
    }

    @Test void cancellingBeforeTheStartGivesNoImmunityAndNoLandLoss() {
        wars.declare(ownA, "Defend", 0);
        assertTrue(wars.surrender(ownD, 1).ok(), "the defender may cancel too");
        assertEquals(10, d.chunks.size(), "no land changes hands before the fighting");
        assertEquals(1, a.chunks.size());
        assertTrue(data.warImmunity.isEmpty(), "a declare-and-surrender buys no immunity");
        a.balance = 5000;
        assertTrue(wars.declare(ownA, "Defend", 2).ok());
    }

    @Test void killsOutsideEitherCityDontScore() {
        wars.declare(ownA, "Defend", 0);
        wars.tick(24 * H);
        assertEquals(0, wars.kill(citA, citD, new ChunkPos("world", 5000, 5000)), "wilderness kill");
        assertEquals(10, wars.kill(citA, citD, at(100)));
    }

    @Test void anOwnerWhoIsAlsoAMemberElsewhereActsForTheirOwnCity() {
        // ownA joins Defend first (listed first), but owns Attack
        d.members.put(ownA, "Citizen");
        assertTrue(wars.declare(ownA, "Defend", 0).ok(), "acts for Attack, which they own");
        assertEquals("Attack", data.wars.get(0).attacker);
        assertTrue(wars.surrender(ownA, 1).ok());
    }

    @Test void aLotSomeoneBoughtIsNotLostInConquest() {
        UUID holder = UUID.randomUUID();
        for (int x = 8; x < 10; x++) d.plots.put(at(100 + x).key(), holder); // the two newest chunks are held lots
        wars.declare(ownA, "Defend", 0);
        wars.tick(24 * H);
        data.wars.get(0).attackerScore = 100;
        wars.tick(72 * H);
        assertEquals(2, data.wars.get(0).lostChunks.size());
        assertFalse(data.wars.get(0).lostChunks.contains(at(109).key()), "held lot kept");
        assertEquals(holder, d.plots.get(at(109).key()));
    }
}
