package dev.abex.gov.core;

import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Towny parity batch 3: jail, release, bail. */
class JailsTest {
    static final long MIN = 60_000L;
    UUID owner = UUID.randomUUID(), officer = UUID.randomUUID(), member = UUID.randomUUID(), visitor = UUID.randomUUID(), other = UUID.randomUUID();
    GovData data; LandBook book; Jails jails; Land city;
    Map<UUID, Double> purse = new HashMap<>();
    EconomyPort money = new EconomyPort() {
        public double balance(UUID w) { return purse.getOrDefault(w, 0.0); }
        public boolean withdraw(UUID w, double n) { if (balance(w) < n) return false; purse.put(w, balance(w) - n); return true; }
        public void deposit(UUID w, double n) { purse.put(w, balance(w) + n); }
    };
    Spot jailSpot = new Spot("world", 5, 64, 5, 0, 0);

    @BeforeEach void setup() {
        data = new GovData(); book = new LandBook(data, Phase1Test.roles(), new ClaimSettings(50, 4));
        assertTrue(book.create(owner, "Alpha", new Spot("world", 1, 64, 1, 0, 0), 0).ok());
        assertTrue(book.create(other, "Beta", new Spot("world", 320, 64, 1, 0, 0), 0).ok());
        city = book.land("Alpha").orElseThrow();
        city.members.put(officer, "Admin"); city.members.put(member, "Citizen");
        jails = new Jails(data, book, new Jails.Settings(30, 50));
    }

    @Test void jailSpotNeedsSettingsAndMustBeInsideTheCity() {
        assertFalse(jails.setJail(member, "Alpha", jailSpot).ok());
        assertFalse(jails.setJail(owner, "Alpha", new Spot("world", 9999, 64, 9999, 0, 0)).ok());
        assertTrue(jails.setJail(owner, "Alpha", jailSpot).ok());
        assertEquals(jailSpot, city.jail);
    }

    @Test void jailingNeedsAJailAndKickRightsAndSparesTheOwner() {
        assertFalse(jails.jail(officer, "Alpha", visitor, 10, 0).ok(), "no jail set yet");
        jails.setJail(owner, "Alpha", jailSpot);
        assertFalse(jails.jail(member, "Alpha", visitor, 10, 0).ok(), "a plain citizen can't jail");
        assertFalse(jails.jail(officer, "Alpha", owner, 10, 0).ok(), "never the owner");
        assertFalse(jails.jail(officer, "Alpha", visitor, 0, 0).ok(), "at least a minute");
        assertTrue(jails.jail(officer, "Alpha", visitor, 10, 0).ok());
        assertTrue(jails.isJailed(visitor, 5 * MIN));
        assertFalse(jails.jail(officer, "Alpha", visitor, 10, 0).ok(), "already jailed");
        assertFalse(jails.isJailed(member, 0));
    }

    @Test void sentenceIsCappedAndEndsByItself() {
        jails.setJail(owner, "Alpha", jailSpot);
        assertTrue(jails.jail(officer, "Alpha", visitor, 500, 0).ok());
        assertEquals(30 * MIN, data.jailed.get(visitor).until, "capped at the maximum");
        assertTrue(jails.isJailed(visitor, 29 * MIN));
        assertFalse(jails.isJailed(visitor, 30 * MIN), "free at the end");
        assertFalse(data.jailed.containsKey(visitor), "the record is dropped");
    }

    @Test void releaseNeedsKickRightsOfTheJailingCity() {
        jails.setJail(owner, "Alpha", jailSpot);
        jails.jail(officer, "Alpha", visitor, 10, 0);
        assertFalse(jails.release(member, visitor, 0).ok());
        assertFalse(jails.release(other, visitor, 0).ok(), "another city's owner can't");
        assertTrue(jails.release(officer, visitor, 0).ok());
        assertFalse(jails.isJailed(visitor, 0));
        assertFalse(jails.release(officer, visitor, 0).ok(), "not jailed");
    }

    @Test void bailPaysTheCityAndFreesThePlayer() {
        jails.setJail(owner, "Alpha", jailSpot);
        jails.jail(officer, "Alpha", visitor, 10, 0);
        assertFalse(jails.bail(visitor, money, 0).ok(), "no money");
        purse.put(visitor, 80.0);
        double before = city.balance;
        assertTrue(jails.bail(visitor, money, 0).ok());
        assertEquals(30.0, purse.get(visitor), 0.001);
        assertEquals(before + 50, city.balance, 0.001);
        assertFalse(jails.isJailed(visitor, 0));
        assertFalse(jails.bail(visitor, money, 0).ok(), "not jailed any more");
    }

    @Test void bailOfZeroMeansNoBail() {
        Jails free = new Jails(data, book, new Jails.Settings(30, 0));
        free.setJail(owner, "Alpha", jailSpot);
        free.jail(officer, "Alpha", visitor, 10, 0);
        assertFalse(free.bail(visitor, money, 0).ok());
        assertTrue(free.isJailed(visitor, 0));
    }
}
