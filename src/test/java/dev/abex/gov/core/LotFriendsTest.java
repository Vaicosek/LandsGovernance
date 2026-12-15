package dev.abex.gov.core;

import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Towny parity batch 4: a lot holder's friends build and open containers on that lot only. */
class LotFriendsTest {
    UUID owner = UUID.randomUUID(), holder = UUID.randomUUID(), friend = UUID.randomUUID(), stranger = UUID.randomUUID(), buyer = UUID.randomUUID();
    GovData data; LandBook book; Land land;
    ChunkPos at(int x, int z) { return new ChunkPos("world", x, z); }

    @BeforeEach void setup() {
        data = new GovData(); book = new LandBook(data, Phase1Test.roles(), new ClaimSettings(50, 4));
        assertTrue(book.create(owner, "Alpha", at(0, 0), 0).ok());
        assertTrue(book.claim(owner, at(1, 0)).ok());
        land = book.land("Alpha").orElseThrow();
        land.members.put(holder, "Citizen"); land.members.put(friend, "Citizen"); land.members.put(buyer, "Citizen");
        assertTrue(book.givePlot(owner, at(1, 0), holder).ok());
    }

    @Test void friendOfTheHolderBuildsOnTheLotOnly() {
        assertFalse(book.can(friend, at(1, 0), Perm.BUILD));
        assertTrue(book.lotFriend(holder, at(1, 0), friend, true).ok());
        assertTrue(book.can(friend, at(1, 0), Perm.BUILD));
        assertTrue(book.can(friend, at(1, 0), Perm.CONTAINERS));
        assertFalse(book.can(stranger, at(1, 0), Perm.BUILD));
        assertFalse(book.can(friend, at(0, 0), Perm.BUILD) && !book.has(land, friend, Perm.BUILD), "friendship gives nothing outside the lot");
    }

    @Test void onlyTheHolderManagesFriendsAndTheyCanBeRemoved() {
        assertFalse(book.lotFriend(friend, at(1, 0), friend, true).ok());
        assertFalse(book.lotFriend(owner, at(1, 0), friend, true).ok(), "not even the owner");
        assertFalse(book.lotFriend(holder, at(0, 0), friend, true).ok(), "no lot there");
        assertTrue(book.lotFriend(holder, at(1, 0), friend, true).ok());
        assertTrue(book.lotFriend(holder, at(1, 0), friend, false).ok());
        assertFalse(book.can(friend, at(1, 0), Perm.BUILD));
        assertFalse(book.lotFriend(holder, at(1, 0), friend, false).ok(), "not a friend");
    }

    @Test void newHolderDoesNotInheritOldFriends() {
        assertTrue(book.lotFriend(holder, at(1, 0), friend, true).ok());
        assertTrue(book.revokePlot(owner, at(1, 0)).ok());
        assertTrue(book.givePlot(owner, at(1, 0), buyer).ok());
        assertFalse(book.can(friend, at(1, 0), Perm.BUILD), "friends belonged to the old holder");
        assertTrue(book.can(buyer, at(1, 0), Perm.BUILD));
    }

    @Test void friendListIsCapped() {
        for (int i = 0; i < 10; i++) assertTrue(book.lotFriend(holder, at(1, 0), UUID.randomUUID(), true).ok());
        assertFalse(book.lotFriend(holder, at(1, 0), friend, true).ok(), "at most 10 friends");
    }
}
