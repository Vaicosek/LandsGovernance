package dev.abex.gov.core;

import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** The biggest market on the server is a trade capital: protected by a development-level match, recalculated daily on a 7-day average (John 2026-11-17). */
class TradeCapitalTest {
    static final long DAY = 86_400_000L;
    UUID a = UUID.randomUUID(), b = UUID.randomUUID(), c = UUID.randomUUID();
    GovData data; LandBook book; Buildings buildings; Wars wars; Development dev; Land alpha, beta, gamma;
    long now = 1000 * DAY;

    @BeforeEach void setup() {
        data = new GovData(); book = new LandBook(data, Phase1Test.roles(), new ClaimSettings(100, 4));
        assertTrue(book.create(a, "Alpha", new Spot("world", 1, 70, 1, 0, 0), 0).ok());
        assertTrue(book.create(b, "Beta", new Spot("world", 500, 70, 1, 0, 0), 0).ok());
        assertTrue(book.create(c, "Gamma", new Spot("world", 1000, 70, 1, 0, 0), 0).ok());
        alpha = book.land("Alpha").orElseThrow(); beta = book.land("Beta").orElseThrow(); gamma = book.land("Gamma").orElseThrow();
        Buildings.Rules rules = new Buildings.Rules();
        Buildings.Type market = new Buildings.Type(); market.id = "market"; market.name = "Market"; market.market = true; market.points = 20;
        Buildings.Type citizen = new Buildings.Type(); citizen.id = "citizen_market"; citizen.name = "Citizen market"; citizen.market = true; citizen.citizenMarket = true;
        rules.types.put("market", market); rules.types.put("citizen_market", citizen);
        buildings = new Buildings(data, book, rules);
        wars = new Wars(data, book, Wars.Settings.defaults());
        dev = new Development(data, book, new Development.Rules());
        wars.dev = dev; wars.rules.maxLevelGap = 1;
        wars.tradeCapital = buildings::isTradeCapital;
    }

    Building market(Land city, int x0) {
        Building bx = new Building(); bx.world = "world"; bx.minX = x0; bx.maxX = x0 + 9; bx.minY = 60; bx.maxY = 70; bx.minZ = 0; bx.maxZ = 9;
        assertTrue(buildings.register(city, city.owner, "market", bx, Map.of(), 8, now).ok());
        return bx;
    }

    void shops(Land city, UUID owner, int x0, int n, long stockedAt) {
        city.members.putIfAbsent(owner, "Member");
        for (int i = 0; i < n; i++) {
            Shop s = new Shop(); s.key = "world:" + (x0 + i % 9) + ":62:" + (i / 9 % 9); s.owner = owner; s.item = "minecraft:stone"; s.qty = 1; s.stockedAt = stockedAt;
            data.shops.put(s.key + ":" + owner + i, s); s.key = "world:" + (x0 + i % 9) + ":" + (62 + i / 81) + ":" + (i / 9 % 9);
        }
    }

    @Test void onlyStockedShopsOfMembersInsideAWorkingMarketCount() {
        market(alpha, 0);
        UUID m1 = UUID.randomUUID(), m2 = UUID.randomUUID(), stranger = UUID.randomUUID();
        buildings.perOwnerCap = 100;
        shops(alpha, m1, 0, 3, now - DAY);                   // stocked yesterday: counts
        shops(alpha, m2, 3, 2, now - 8 * DAY);               // stale: no
        shops(alpha, UUID.randomUUID(), 5, 0, now);
        Shop out = new Shop(); out.key = "world:300:62:3"; out.owner = m1; out.item = "minecraft:dirt"; out.qty = 1; out.stockedAt = now; data.shops.put("out", out); // outside the box
        Shop stran = new Shop(); stran.key = "world:5:62:5"; stran.owner = stranger; stran.item = "minecraft:dirt"; stran.qty = 1; stran.stockedAt = now; data.shops.put("stranger", stran); // not a member
        Shop empty = new Shop(); empty.key = "world:6:62:6"; empty.owner = m1; empty.item = "minecraft:dirt"; empty.qty = 1; empty.stockedAt = 0; data.shops.put("never", empty); // never stocked
        assertEquals(3, buildings.activeShops(alpha, now));
        alpha.buildings.get(0).broken = true;
        assertEquals(0, buildings.activeShops(alpha, now), "a market that is not working has no active shops");
    }

    @Test void shopsOfUnvettedOrNewAccountsDoNotCountForTheMarket() {
        market(alpha, 0);
        UUID real = UUID.randomUUID(), alt = UUID.randomUUID();
        shops(alpha, real, 0, 2, now);
        shops(alpha, alt, 3, 3, now);
        buildings.shopOwnerOk = u -> !u.equals(alt); // only accounts with enough playtime (vetted) count
        assertEquals(2, buildings.activeShops(alpha, now));
    }

    @Test void oneOwnerCannotFillAMarketWithAltShops() {
        market(alpha, 0);
        UUID alt = UUID.randomUUID();
        shops(alpha, alt, 0, 30, now);
        assertEquals(3, buildings.activeShops(alpha, now), "at most 3 shops per owner count");
    }

    @Test void dailyAverageDecidesTheTradeCapitalAndAOneDayPropDoesNot() {
        market(alpha, 0); market(beta, 500);
        for (int i = 0; i < 6; i++) { shops(alpha, UUID.randomUUID(), 0, 3, now); }
        buildings.perOwnerCap = 3;
        // alpha: 6 owners x 3 = 18 shops active on 6 days; beta steady 5 shops; then beta props 40 shops for the last day
        long t = now;
        for (int day = 0; day < 6; day++) {
            data.marketSamples.computeIfAbsent("alpha", k -> new ArrayList<>()).add(18);
            data.marketSamples.computeIfAbsent("beta", k -> new ArrayList<>()).add(5);
        }
        for (int i = 0; i < 14; i++) shops(beta, UUID.randomUUID(), 500, 3, now); // 42 now
        buildings.sampleDaily(t);   // day 7
        assertEquals(7, data.marketSamples.get("beta").size());
        assertTrue(buildings.marketAverage(beta) < buildings.marketAverage(alpha), beta.name + " " + buildings.marketAverage(beta) + " vs " + buildings.marketAverage(alpha));
        assertTrue(buildings.isTradeCapital(alpha), "the 7-day average wins, not today's count");
        assertFalse(buildings.isTradeCapital(beta));
        assertFalse(buildings.sampleDaily(t + 1000), "one sample a day");
    }

    @Test void topNCitiesAreTradeCapitals() {
        market(alpha, 0); market(beta, 500);
        shops(alpha, UUID.randomUUID(), 0, 3, now);
        shops(beta, UUID.randomUUID(), 500, 2, now);
        buildings.tradeCapitalTop = 2;
        buildings.sampleDaily(now);
        assertTrue(buildings.isTradeCapital(alpha)); assertTrue(buildings.isTradeCapital(beta));
        assertFalse(buildings.isTradeCapital(gamma), "no market, no trade capital even with room in the top N");
    }

    @Test void warOnATradeCapitalNeedsAnEqualOrHigherLevel() {
        data.tradeCapitals.add("alpha");
        for (int i = 0; i < 20; i++) { String ck = "world:" + (3000 + i) + ":0"; alpha.chunks.add(ck); dev.placed(alpha, ck, 800); }
        int target = dev.level(alpha, now), mine = dev.level(beta, now);
        assertTrue(target > mine, "setup " + target + " vs " + mine);
        wars.rules.maxLevelGap = 99; // the usual gap would allow it; the trade capital rule does not
        Result r = wars.mayDeclareOn(beta, alpha, now, false);
        assertFalse(r.ok());
        assertTrue(r.message().contains("biggest market on the server") && r.message().contains("at least its level"), r.message());
        for (int i = 0; i < 20; i++) { String ck = "world:" + (4000 + i) + ":0"; beta.chunks.add(ck); dev.placed(beta, ck, 800); }
        assertTrue(wars.mayDeclareOn(beta, alpha, now, false).ok(), "an equal level may declare");
        assertTrue(wars.mayDeclareOn(gamma, alpha, now, true).ok(), "a border-right war is still exempt");
    }
}
