package dev.abex.gov.core;

import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Pactoria batch (docs/pactoria-batch.md): upkeep by city value, a minimum distance between city centres, siege blueprints. */
class PactoriaBatchTest {
    static final long H = 3_600_000L;
    UUID ownA = UUID.randomUUID(), ownD = UUID.randomUUID(), citA = UUID.randomUUID(), other = UUID.randomUUID();
    GovData data; LandBook book;
    ChunkPos at(int x) { return new ChunkPos("world", x, 0); }
    Spot spotAt(double x, double z) { return new Spot("world", x, 70, z, 0, 0); }

    @BeforeEach void setup() {
        data = new GovData();
        book = new LandBook(data, Phase1Test.roles(), new ClaimSettings(50, 0));
    }

    // ----- upkeep by value -----

    @Test void valueUpkeepIsOffByDefaultAndAddsAShareOfChunkAndBuildingValueWhenOn() {
        assertTrue(book.create(ownA, "Attack", at(0), 0).ok());
        for (int x = 1; x < 10; x++) assertTrue(book.claim(ownA, at(x)).ok());
        Land a = book.land("Attack").orElseThrow();
        Phase1Test.FakeEconomy money = new Phase1Test.FakeEconomy();
        DayProcessor day = new DayProcessor(book, money, 1, 3, 3, (l, m) -> { });
        day.points = l -> 40;
        assertEquals(10, day.due(a), 1e-9, "off: 10 chunks x 1");
        day.setValueUpkeep(1, 100, 25); // 1% of (10 x 100 + 40 x 25) = 1% of 2000 = 20
        assertEquals(30, day.due(a), 1e-9);
        a.balance = 100;
        day.runDay(0);
        assertEquals(70, a.balance, 1e-9);
        assertEquals("Daily upkeep", a.ledger.get(a.ledger.size() - 1).reason());
        assertThrows(IllegalArgumentException.class, () -> day.setValueUpkeep(-1, 100, 25));
        assertThrows(IllegalArgumentException.class, () -> day.setValueUpkeep(Double.NaN, 100, 25));
        assertThrows(IllegalArgumentException.class, () -> day.setValueUpkeep(101, 100, 25));
    }

    @Test void valueUpkeepGoesThroughTheSameMultipliersAndDebtPath() {
        assertTrue(book.create(ownA, "Attack", at(0), 0).ok());
        Land a = book.land("Attack").orElseThrow();
        DayProcessor day = new DayProcessor(book, new Phase1Test.FakeEconomy(), 0, 3, 3, (l, m) -> { });
        day.points = l -> 0;
        day.setValueUpkeep(10, 100, 0); // 10% of 100 = 10 with no per-chunk upkeep at all
        day.setDebt(new Ruins(data, book, null, Ruins.Settings.defaults()), 3);
        a.balance = 4;
        day.runDay(0);
        assertEquals(-6, a.balance, 1e-9, "the value bill drives debt like the chunk bill");
    }

    // ----- distance between city centres -----

    @Test void centreDistanceRefusesANewCityTooNearAnotherCentre() {
        book.centreDistance = 220;
        assertTrue(book.create(ownA, "Attack", spotAt(8, 8), 0).ok());
        Result r = book.create(ownD, "Defend", spotAt(8 + 200, 8), 0);
        assertFalse(r.ok());
        assertTrue(r.message().contains("220") && r.message().contains("Attack"), r.message());
        assertTrue(r.message().contains("200"), "says how far it is: " + r.message());
        assertTrue(book.create(ownD, "Defend", spotAt(8 + 221, 8), 0).ok());
    }

    @Test void centreIsTheSpawnWhenSetElseTheFirstChunkAndOtherWorldsDoNotCount() {
        book.centreDistance = 220;
        assertTrue(book.create(ownA, "Attack", at(0), 0).ok()); // no spawn: centre = chunk 0 middle (8, 8)
        assertFalse(book.create(ownD, "Defend", spotAt(8 + 219, 8), 0).ok());
        assertTrue(book.create(ownD, "Defend", new Spot("nether", 8, 70, 8, 0, 0), 0).ok(), "other world");
        Land a = book.land("Attack").orElseThrow();
        a.spawn = spotAt(-300, 8);
        assertTrue(book.create(other, "Third", spotAt(8 + 219, 8), 0).ok(), "Attack's centre moved to its spawn");
    }

    @Test void centreDistanceZeroIsOffAndClaimsAreNotAffected() {
        assertTrue(book.create(ownA, "Attack", spotAt(8, 8), 0).ok());
        assertTrue(book.create(ownD, "Defend", spotAt(8 + 16 * 5, 8), 0).ok(), "0 = off");
        book.centreDistance = 220;
        assertTrue(book.claim(ownA, at(1)).ok(), "claims and growth are not limited by centre distance");
    }

    // ----- siege blueprints -----

    Wars warOn() {
        assertTrue(book.create(ownA, "Attack", at(0), 0).ok());
        assertTrue(book.create(ownD, "Defend", at(100), 0).ok());
        for (int x = 1; x < 10; x++) assertTrue(book.claim(ownD, at(100 + x)).ok());
        book.land("Attack").orElseThrow().balance = 30_000;
        book.land("Defend").orElseThrow().balance = 1000;
        book.land("Attack").orElseThrow().members.put(citA, "Citizen");
        Wars wars = new Wars(data, book, Wars.Settings.defaults());
        return wars;
    }

    @Test void blueprintsAreBoughtInOrderFromTheTreasuryBySettingsMembers() {
        Wars wars = warOn();
        Blueprints bp = new Blueprints(book, wars, Blueprints.defaults());
        Land a = book.land("Attack").orElseThrow();
        assertFalse(bp.buy(citA, "Attack", "ram", 0).ok(), "a plain citizen can't buy");
        assertFalse(bp.buy(ownA, "Attack", "cannon", 0).ok(), "the ram comes first");
        assertFalse(bp.buy(ownA, "Attack", "catapult", 0).ok(), "unknown tier");
        Result r = bp.buy(ownA, "Attack", "ram", 0);
        assertTrue(r.ok(), r.message());
        assertEquals(30_000 - 2000, a.balance, 1e-9);
        assertEquals("Siege blueprint: Ram", a.ledger.get(a.ledger.size() - 1).reason());
        assertFalse(bp.buy(ownA, "Attack", "ram", 0).ok(), "already owned");
        assertEquals(8, bp.cap(a));
        assertTrue(bp.buy(ownA, "Attack", "cannon", 0).ok());
        assertEquals(24, bp.cap(a));
        a.balance = 10;
        assertFalse(bp.buy(ownA, "Attack", "trebuchet", 0).ok(), "treasury too low");
        assertEquals(10, a.balance, 1e-9);
    }

    @Test void blastCapOnlyCountsInALiveWarAndUsesTheEnemySidesBestBlueprint() {
        Wars wars = warOn();
        Blueprints bp = new Blueprints(book, wars, Blueprints.defaults());
        assertTrue(bp.buy(ownA, "Attack", "ram", 0).ok());
        assertEquals(0, bp.blastCap(at(100)), "no war yet");
        assertTrue(wars.declare(ownA, "Defend", 0).ok());
        assertEquals(0, bp.blastCap(at(100)), "declared, not live");
        wars.tick(24 * H);
        assertEquals(8, bp.blastCap(at(100)), "the attacker's ram works on the defender");
        assertEquals(0, bp.blastCap(at(0)), "the defender owns no blueprint");
        assertEquals(0, bp.blastCap(at(50)), "wilderness");
    }

    @Test void blastKeepsFlagAllowedBlocksAndAtMostCapWarBlocksNearestFirst() {
        List<Integer> blocks = List.of(5, 1, 9, 3, 7, 2);           // distances from the blast
        List<Integer> kept = Blueprints.blast(blocks, b -> b == 9, b -> true, 2, b -> (double) b);
        assertEquals(List.of(9, 1, 2), kept);
        assertEquals(List.of(9), Blueprints.blast(blocks, b -> b == 9, b -> true, 0, b -> (double) b), "no blueprint = flag only");
        assertEquals(List.of(9), Blueprints.blast(blocks, b -> b == 9, b -> false, 5, b -> (double) b), "outside a war zone = flag only");
    }

    @Test void blueprintsSurviveASaveRoundTrip() throws Exception {
        Wars wars = warOn();
        Blueprints bp = new Blueprints(book, wars, Blueprints.defaults());
        assertTrue(bp.buy(ownA, "Attack", "ram", 0).ok());
        java.nio.file.Path f = java.nio.file.Files.createTempFile("bp", ".json");
        java.nio.file.Files.delete(f);
        JsonStore store = new JsonStore(f);
        store.save(data);
        GovData back = store.load();
        assertTrue(back.lands.get("attack").blueprints.contains("ram"));
    }

    // ----- round 8 fixes (#35-#38) -----

    @Test void blueprintBuysShareTheDailyTreasuryCapAndTheWarLock() {
        Wars wars = warOn();
        Blueprints bp = new Blueprints(book, wars, Blueprints.defaults());
        bp.share = 0.2;
        Land a = book.land("Attack").orElseThrow();
        a.members.put(citA, "Admin"); // SETTINGS-less role? give a role below owner that can buy
        Result r = bp.buy(ownA, "Attack", "ram", 0);
        assertTrue(r.ok(), "the owner is not capped: " + r.message());
        // a member below owner with SETTINGS: 20% of (balance + used today)
        UUID mem = UUID.randomUUID();
        a.members.put(mem, "Count");
        a.balance = 10_000;
        assertFalse(bp.buy(mem, "Attack", "cannon", 1000).ok(), "5000 is over 20% of 10000");
        a.balance = 30_000;
        assertTrue(bp.buy(mem, "Attack", "cannon", 1000).ok(), "5000 <= 20% of 30000");
        assertFalse(bp.buy(mem, "Attack", "trebuchet", 2000).ok(), "12000 more would pass the day's share");
        assertTrue(Bank.usedToday(a, mem, 2000) >= 5000, "blueprint buys count as taken today");
        a.blueprints.add("trebuchet");
        // war lock
        a.blueprints.clear(); a.balance = 30_000;
        assertTrue(wars.declare(ownA, "Defend", 0).ok());
        Result locked = bp.buy(ownA, "Attack", "ram", 0);
        assertFalse(locked.ok());
        assertTrue(locked.message().toLowerCase().contains("war"), locked.message());
    }

    @Test void setSpawnCannotPutACentreWithinTheMinimumOfAnotherCity() {
        book.centreDistance = 100;
        assertTrue(book.create(ownA, "Attack", spotAt(8, 8), 0).ok());
        assertTrue(book.create(ownD, "Defend", spotAt(308, 8), 0).ok());
        for (int x = 18; x >= 5; x--) assertTrue(book.claim(ownD, new ChunkPos("world", x, 0)).ok(), "claim " + x);
        assertTrue(book.setSpawn(ownD, "Defend", spotAt(308, 8)).ok(), "its own old spot is fine");
        Result seam = book.setSpawn(ownD, "Defend", spotAt(5 * 16 + 8, 8)); // 80 blocks from Attack's centre
        assertFalse(seam.ok());
        assertTrue(seam.message().contains("100") && seam.message().contains("Attack"), seam.message());
        assertTrue(book.setSpawn(ownD, "Defend", spotAt(9 * 16 + 8, 8)).ok(), "144 blocks away is allowed");
    }

    @Test void spawnCannotSitInAnOutpostSoTheCentreStaysAtHome() {
        book.centreDistance = 100;
        assertTrue(book.create(ownA, "Attack", spotAt(8, 8), 0).ok());
        Land a = book.land("Attack").orElseThrow();
        ChunkPos far = new ChunkPos("world", 50, 0);
        a.balance = 1000;
        Result op = book.outpost(ownA, "Attack", far, 0);
        assertTrue(op.ok(), op.message());
        Result r = book.setSpawn(ownA, "Attack", spotAt(50 * 16 + 8, 8));
        assertFalse(r.ok());
        assertTrue(r.message().toLowerCase().contains("outpost"), r.message());
        // a spawn left inside an outpost from before does not count as the centre
        a.spawn = spotAt(50 * 16 + 8, 8);
        Result near = book.create(ownD, "Defend", spotAt(8 + 60, 8), 0);
        assertFalse(near.ok(), "the home chunk still keeps newcomers 100 blocks away");
    }

    @Test void valueUpkeepUsesTheBiggerOfTheCycleStartAndChargeTimeValue() {
        assertTrue(book.create(ownA, "Attack", at(0), 0).ok());
        Land a = book.land("Attack").orElseThrow();
        DayProcessor day = new DayProcessor(book, new Phase1Test.FakeEconomy(), 0, 3, 3, (l, m) -> { });
        day.setUpkeepEveryDays(2);
        double[] points = {100};
        day.points = l -> points[0];
        day.setValueUpkeep(10, 0, 10); // 10% of points x 10 = points
        a.balance = 1000;
        day.runDay(0);            // day 1: snapshot of the value (100 points = bill 100)
        points[0] = 0;            // a block broken right before the charge
        day.runDay(1);            // day 2: charge
        assertEquals(900, a.balance, 1e-9, "billed on the cycle-start value");
        points[0] = 100;
        day.runDay(2); // new cycle starts with the full value again
    }

    // ----- Hack round 8 -----

    @Test void stackedBlastsShareOneBudgetPerWindowAndTheWindowResets() {
        Wars wars = warOn();
        Blueprints bp = new Blueprints(book, wars, Blueprints.defaults());
        bp.windowMillis = 30_000;
        assertTrue(bp.buy(ownA, "Attack", "ram", 0).ok()); // cap 8
        assertTrue(wars.declare(ownA, "Defend", 0).ok());
        wars.tick(24 * H);
        ChunkPos zone = at(100);
        long t = 24 * H + 1000;
        assertEquals(8, bp.allowance(zone, t));
        bp.spend(zone, 5, t);
        assertEquals(3, bp.allowance(zone, t + 5000), "same window: only what is left");
        bp.spend(zone, 3, t + 5000);
        assertEquals(0, bp.allowance(zone, t + 6000), "six TNT in one second can not beat the tier");
        assertEquals(8, bp.allowance(zone, t + 31_000), "a new window starts");
        assertEquals(0, bp.allowance(at(50), t), "wilderness");
    }

    @Test void hordeCampHonoursTheCentreDistanceToo() {
        UUID owner = UUID.randomUUID();
        assertTrue(book.create(ownA, "Attack", spotAt(8, 8), 0).ok());
        assertTrue(book.create(owner, "Horde", spotAt(8 + 400, 8), 0).ok());
        Governments gov = new Governments(data, book, Governments.Settings.defaults());
        book.setGovernments(gov);
        Land h = book.land("Horde").orElseThrow(); h.balance = 10_000;
        book.centreDistance = 100;
        h.gov = "horde";
        Spot near = spotAt(8 + 60, 8);
        Result r = gov.moveCamp(owner, h, near.chunk(), near, 1);
        assertFalse(r.ok());
        assertTrue(r.message().contains("100") && r.message().contains("Attack"), r.message());
        Spot far = spotAt(8 + 160, 8);
        assertTrue(gov.moveCamp(owner, h, far.chunk(), far, 2).ok(), "160 blocks away is allowed");
    }
}
