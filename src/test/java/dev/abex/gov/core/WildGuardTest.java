package dev.abex.gov.core;

import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class WildGuardTest {
    static final long DAY = 86_400_000L;
    GovData data = new GovData(); WildGuard g = new WildGuard(data);
    UUID owner = UUID.randomUUID(), other = UUID.randomUUID();
    String k = WildGuard.key("world", 5, 64, 5);
    long now = 100 * DAY;

    @Test void ownerIsFreeOthersAreBlockedWhileFreshAndActive() {
        g.tag(k, owner, now);
        assertNull(g.blockedFor(k, owner, now, now, false));
        assertEquals(owner, g.blockedFor(k, other, now + DAY, now + DAY, false));
    }
    @Test void warInactivityAndAgeLiftTheProtection() {
        g.tag(k, owner, now);
        assertNull(g.blockedFor(k, other, now + DAY, now + DAY, true), "at war");
        assertNull(g.blockedFor(k, other, now + 9 * DAY, now + DAY, false), "owner away 8 days");
        assertNull(g.blockedFor(k, other, now + 15 * DAY, now + 15 * DAY, false), "older than the protection time");
    }
    @Test void untagAndPruneAndDisable() {
        g.tag(k, owner, now); g.untag(k);
        assertNull(g.blockedFor(k, other, now, now, false));
        g.tag(k, owner, now);
        assertEquals(1, g.prune(now + 20 * DAY));
        g.rules.enabled = false; g.tag(k, owner, now);
        assertNull(g.ownerOf(k));
    }
    @Test void roadChunksToggle() {
        assertTrue(g.toggleRoad("world:1:1")); assertTrue(g.isRoad("world:1:1"));
        assertFalse(g.toggleRoad("world:1:1")); assertFalse(g.isRoad("world:1:1"));
    }
}
