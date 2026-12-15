package dev.abex.gov.core;

import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Fix list 2026-11-16 section 3: officer withdrawal cap, unclaim cap, one city per IP. */
class AbuseLimitsTest {
    static final long D = 86_400_000L;
    UUID owner = UUID.randomUUID(), officer = UUID.randomUUID();
    GovData data; LandBook book; Land city; Bank bank; Phase1Test.FakeEconomy money;
    ChunkPos at(int x) { return new ChunkPos("world", x, 0); }

    @BeforeEach void setup() {
        data = new GovData();
        book = new LandBook(data, Phase1Test.roles(), new ClaimSettings(20, 0));
        assertTrue(book.create(owner, "Vault", at(0), 0).ok());
        for (int x = 1; x < 6; x++) assertTrue(book.claim(owner, at(x)).ok());
        city = book.land("Vault").orElseThrow();
        city.members.put(officer, "Count");
        money = new Phase1Test.FakeEconomy(); book.setEconomy(money);
        bank = new Bank(book, money);
        city.balance = 1000;
    }

    @Test void officerCannotEmptyTheBankInOneGo() {
        bank.withdrawShare(0.2);
        assertFalse(bank.withdraw(officer, "Vault", 1000, 0).ok());
        assertTrue(bank.withdraw(officer, "Vault", 200, 0).ok());
        assertFalse(bank.withdraw(officer, "Vault", 100, 1000).ok(), "20% of the treasury is the day's limit");
        assertTrue(bank.withdraw(officer, "Vault", 100, D + 1).ok(), "next day");
        assertTrue(bank.withdraw(owner, "Vault", 400, D + 2).ok(), "the owner has no daily cap");
    }

    @Test void unclaimCapBelowOwner() {
        book.abuseLimits(2, 0);
        assertTrue(book.unclaim(officer, at(5), 0).ok());
        assertTrue(book.unclaim(officer, at(4), 1).ok());
        assertFalse(book.unclaim(officer, at(3), 2).ok(), "3rd unclaim in a day");
        assertEquals(4, city.chunks.size());
        assertTrue(book.unclaim(owner, at(3), 3).ok(), "owner is exempt");
        assertTrue(book.unclaim(officer, at(2), D + 5).ok(), "next day");
    }

    @Test void oneCityPerIpPerWeek() {
        book.abuseLimits(0, 7);
        assertTrue(book.foundingAllowed("iphash", 0).ok());
        book.foundedFrom("iphash", 0);
        assertFalse(book.foundingAllowed("iphash", 3 * D).ok());
        assertTrue(book.foundingAllowed("other", 3 * D).ok());
        assertTrue(book.foundingAllowed("iphash", 8 * D).ok());
    }
}
