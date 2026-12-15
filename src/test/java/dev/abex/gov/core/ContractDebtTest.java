package dev.abex.gov.core;

import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Fix list 2026-11-16: emptying the balance must not dodge a contract penalty. */
class ContractDebtTest {
    @Test void unpaidPenaltyBecomesDebtTakenFromNextReward() {
        GovData data = new GovData();
        var money = new Phase1Test.FakeEconomy();
        Contracts c = new Contracts(data, money, new Random(1));
        UUID p = UUID.randomUUID();
        Contracts.Order late = new Contracts.Order();
        late.player = p; late.point = "a"; late.customer = "Bob"; late.reward = 100; late.penalty = 25; late.deadline = 10;
        data.orders.add(late);                       // balance is 0: nothing can be taken
        var out = c.expire(11);
        assertEquals(0, out.get(0).charged(), 1e-9);
        assertEquals(25, c.debtOf(p), 1e-9, "the penalty is now a debt");
        assertTrue(data.orders.isEmpty(), "the order is closed, nothing stays locked");
        Contracts.Order next = new Contracts.Order();
        next.player = p; next.point = "a"; next.customer = "Bob"; next.reward = 100; data.orders.add(next);
        c.complete(next);
        assertEquals(75, money.balance(p), 1e-9, "100 reward minus the 25 debt");
        assertEquals(0, c.debtOf(p), 1e-9);
    }

    @Test void brokenLecternCancelsItsOffer() {
        GovData data = new GovData();
        Contracts c = new Contracts(data, new Phase1Test.FakeEconomy(), new Random(1));
        Contracts.Point p = new Contracts.Point(); p.name = "mill"; p.key = "world:1:64:1";
        p.offer = new Contracts.Offer(); p.offer.reward = 10; p.offer.customer = "Bob";
        data.tradePoints.put("mill", p);
        c.cancelOffer(p);
        assertNull(p.offer);
        assertFalse(c.accept(UUID.randomUUID(), p, 0).ok(), "nothing to accept at a broken lectern");
    }
}
