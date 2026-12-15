package dev.abex.gov.core;

import org.junit.jupiter.api.Test;

import java.util.*;

import static dev.abex.gov.core.VoteLedger.Verdict.*;
import static org.junit.jupiter.api.Assertions.*;

class VoteLedgerTest {
    static final long H = 3_600_000L;
    final UUID u = UUID.randomUUID();
    final List<String> sites = List.of("PlanetMinecraft", "MinecraftServers");

    @Test void onlyListedSitesPay() {
        VoteLedger l = new VoteLedger();
        assertEquals(UNLISTED_SITE, l.check(u, "MadeUpSite1", sites, 0, 12 * H));
        assertEquals(UNLISTED_SITE, l.check(u, "", sites, 0, 12 * H));
        assertEquals(UNLISTED_SITE, l.check(u, "anything", List.of(), 0, 12 * H), "an empty list pays nobody");
        assertEquals(PAY, l.check(u, "planetminecraft", sites, 0, 12 * H), "site names match ignoring case");
    }

    @Test void cooldownPerPlayerAndSiteArmedOnlyAfterPay() {
        VoteLedger l = new VoteLedger();
        assertEquals(PAY, l.check(u, "PlanetMinecraft", sites, 0, 12 * H));
        assertEquals(PAY, l.check(u, "PlanetMinecraft", sites, 1, 12 * H), "a failed pay never called paid(): nothing is armed");
        l.paid(u, "PlanetMinecraft", 1000);
        assertEquals(COOLDOWN, l.check(u, "PLANETMINECRAFT", sites, 2000, 12 * H));
        assertEquals(PAY, l.check(u, "MinecraftServers", sites, 2000, 12 * H), "another listed site is its own cooldown");
        assertEquals(PAY, l.check(u, "PlanetMinecraft", sites, 13 * H, 12 * H));
    }

    @Test void dailyCapIsTheNumberOfListedSites() {
        VoteLedger l = new VoteLedger();
        l.paid(u, "PlanetMinecraft", 0); l.paid(u, "MinecraftServers", 0);
        assertEquals(DAILY_CAP, l.check(u, "PlanetMinecraft", sites, 13 * H, 12 * H), "cooldown over but 2 paid today with 2 sites");
        assertEquals(PAY, l.check(u, "PlanetMinecraft", sites, 25 * H, 12 * H), "a day later it resets");
        assertEquals(PAY, l.check(UUID.randomUUID(), "PlanetMinecraft", sites, 0, 12 * H), "other players are separate");
    }
}
