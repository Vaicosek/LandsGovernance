package dev.abex.gov.core;

import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Towny gap 3: outposts and the distance kept between cities. */
class OutpostsTest {
    UUID mayor = UUID.randomUUID(), citizen = UUID.randomUUID(), other = UUID.randomUUID();
    GovData data; LandBook book; Land city;
    ChunkPos at(int x, int z) { return new ChunkPos("world", x, z); }

    @BeforeEach void setup() {
        data = new GovData();
        book = new LandBook(data, Phase1Test.roles(), new ClaimSettings(6, 0, 2, 500, 2));
        assertTrue(book.create(mayor, "Home", at(0, 0), 0).ok());
        city = book.land("Home").orElseThrow();
        city.members.put(citizen, "Member");
        city.balance = 1200;
    }

    @Test void citiesKeepTwoFreeChunksApart() {
        Result r = book.create(other, "Next", at(2, 0), 0);
        assertFalse(r.ok());
        assertTrue(r.message().contains("Too close to Home"), r.message());
        assertFalse(book.create(other, "Diag", at(2, 2), 0).ok(), "diagonal counts too");
        assertTrue(book.create(other, "Far", at(3, 0), 0).ok());
        assertFalse(book.claim(mayor, at(1, 0)).ok(), "a claim may not come within 2 chunks of another city");
        assertTrue(book.claim(mayor, at(-1, 0)).ok());
    }

    @Test void outpostCostsAndCounts() {
        assertFalse(book.outpost(citizen, "Home", at(10, 10), 0).ok(), "needs CLAIM");
        assertFalse(book.outpost(mayor, "Home", at(1, 0), 0).ok(), "touching: use /c claim");
        Result r = book.outpost(mayor, "Home", at(10, 10), 0);
        assertTrue(r.ok(), r.message());
        assertEquals(700, city.balance, 1e-9);
        assertTrue(city.outposts.contains(at(10, 10).key()));
        assertEquals(city, book.landAt(at(10, 10)).orElseThrow());
        assertTrue(book.claim(mayor, at(11, 10)).ok(), "claims grow from the outpost");
        assertTrue(book.outpost(mayor, "Home", at(20, 20), 0).ok());
        assertEquals(200, city.balance, 1e-9);
        city.balance = 5000;
        assertFalse(book.outpost(mayor, "Home", at(30, 30), 0).ok(), "two outposts at most");
        assertTrue(book.unclaim(mayor, at(20, 20)).ok());
        assertFalse(city.outposts.contains(at(20, 20).key()));
        assertTrue(book.outpost(mayor, "Home", at(30, 30), 0).ok(), "a free outpost slot again");
    }

    @Test void outpostLimits() {
        city.balance = 100;
        assertFalse(book.outpost(mayor, "Home", at(10, 10), 0).ok(), "too poor");
        city.balance = 10_000;
        assertTrue(book.create(other, "Rival", at(40, 0), 0).ok());
        assertFalse(book.outpost(mayor, "Home", at(41, 1), 0).ok(), "next to another city");
        for (int x = 1; x <= 5; x++) assertTrue(book.claim(mayor, at(-x, 0)).ok());
        assertFalse(book.outpost(mayor, "Home", at(10, 10), 0).ok(), "no chunks left (6)");
        city.balance = -5;
        assertFalse(book.claim(mayor, at(0, 1)).ok(), "no claims in debt");
    }

    @Test void oldConstructorKeepsDistanceOff() {
        LandBook loose = new LandBook(new GovData(), Phase1Test.roles(), new ClaimSettings(8, 4));
        assertTrue(loose.create(mayor, "Aaa", at(0, 0), 0).ok());
        assertTrue(loose.create(other, "Bbb", at(1, 0), 0).ok());
    }
}
