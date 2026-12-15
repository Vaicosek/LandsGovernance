package dev.abex.gov.core;

import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Batch 12 (tester-2): clearer messages for camps at their cap, oligarchy approvals and downgrades. */
class BatchTwelveTest {
    UUID a = UUID.randomUUID(), m1 = UUID.randomUUID(), m2 = UUID.randomUUID();
    GovData data; LandBook book; Governments gov; Settlements set; Land alpha;

    @BeforeEach void setup() {
        data = new GovData(); book = new LandBook(data, Phase1Test.roles(), new ClaimSettings(10, 0));
        book.create(a, "Alpha", new Spot("world", 1, 70, 1, 0, 0), 0);
        alpha = book.land("Alpha").orElseThrow(); alpha.balance = 10000;
        gov = new Governments(data, book, Governments.Settings.defaults());
        set = new Settlements(data, book, Settlements.Settings.defaults());
        book.setGovernments(gov); book.setSettlements(set); set.founded(alpha);
    }

    @Test void aCampAtItsCapSaysHowToGrow() {
        for (int x = 2; x <= 4; x++) assertTrue(book.claim(a, new ChunkPos("world", x - 1, 0)).ok());
        Result r = book.claim(a, new ChunkPos("world", 4, 0));
        assertFalse(r.ok());
        assertEquals("A camp holds 4 chunks. Upgrade to a village (/c upgrade) for more.", r.message());
        assertEquals("Touch a city where you can claim and have chunks available.", book.claim(a, new ChunkPos("world", 40, 40)).message());
    }

    @Test void oligarchyAskNamesTheCommandAndTellsTheOtherOligarchs() {
        alpha.members.put(m1, "Member"); alpha.members.put(m2, "Member");
        gov.oligarch(a, alpha, m1, true); gov.oligarch(a, alpha, m2, true);
        assertTrue(gov.set(a, alpha, Governments.Type.OLIGARCHY, 0).ok());
        List<Governments.Ask> asks = new ArrayList<>();
        gov.asked = asks::add;
        Governments.COMMAND.set("withdraw 100");
        try {
            Result r = gov.gate(alpha, a, "withdraw 100", 0);
            assertFalse(r.ok());
            assertTrue(r.message().contains("approves in the Government page or with /c withdraw 100"), r.message());
        } finally { Governments.COMMAND.remove(); }
        assertEquals(1, asks.size());
        assertEquals(Set.of(m1, m2), asks.get(0).others());
        assertEquals("withdraw 100", asks.get(0).command());
        assertEquals("withdraw 100", alpha.proposals.get("withdraw 100").command);
    }

    @Test void downgradeListsWhatIsLost() {
        alpha.settlement = "city";
        String w = set.downgradeWarning(alpha);
        assertTrue(w.contains("You lose: the depot"), w);
        alpha.settlement = "village";
        assertTrue(set.downgradeWarning(alpha).contains("You lose: lots, the depot"));
    }
}
