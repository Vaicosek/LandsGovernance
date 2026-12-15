package dev.abex.gov.core;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Batch 9 #27: a crash at every step of a money operation lands it exactly once. */
class MoneyJournalTest {
    @TempDir Path dir;
    UUID p = UUID.randomUUID();
    Map<UUID, Double> essentials = new HashMap<>(); // the economy plugin's durable file
    boolean refuse;
    JsonStore store; MoneyJournal journal; GovData data; LandBook book;
    EconomyPort economy = new EconomyPort() {
        public double balance(UUID w) { return essentials.getOrDefault(w, 0.0); }
        public boolean withdraw(UUID w, double a) { if (refuse || balance(w) < a) return false; essentials.put(w, balance(w) - a); return true; }
        public void deposit(UUID w, double a) { essentials.put(w, balance(w) + a); }
    };

    @BeforeEach void setup() throws Exception {
        store = new JsonStore(dir.resolve("data.json"));
        essentials.put(p, 1000.0);
        data = new GovData();
        book = new LandBook(data, Phase1Test.roles(), new ClaimSettings(10, 0));
        book.create(p, "Alpha", new Spot("world", 1, 70, 1, 0, 0), 0);
        book.land("Alpha").orElseThrow().balance = 500;
        store.save(data);                    // durable starting state
        journal = new MoneyJournal(dir.resolve("money-journal"));
        book.setJournal(journal);
    }

    /** Process restart: only the files survive. */
    void restart() throws Exception {
        data = store.load();
        book = new LandBook(data, Phase1Test.roles(), new ClaimSettings(10, 0));
        journal = new MoneyJournal(dir.resolve("money-journal"));
        book.setJournal(journal);
        if (journal.recover(data, book, economy, s -> { })) store.save(data);
    }

    double treasury() { return book.land("Alpha").orElseThrow().balance; }
    double player() { return essentials.get(p); }
    double total() { return treasury() + player(); }

    @Test void depositCrashAfterJournalBeforeEconomy() throws Exception {
        book.opBegin(p, -100, "land", "Alpha", player(), 1);
        restart();
        assertEquals(500, treasury(), 1e-9); assertEquals(1000, player(), 1e-9);
        assertTrue(journal.pending().isEmpty());
    }

    @Test void depositCrashAfterEconomyBeforeData() throws Exception {
        String op = book.opBegin(p, -100, "land", "Alpha", player(), 1);
        economy.withdraw(p, 100);            // essentials flushed
        restart();                            // data.json never saw it
        assertEquals(600, treasury(), 1e-9); assertEquals(900, player(), 1e-9);
        assertEquals(1500, total(), 1e-9);
        assertTrue(data.appliedOps.contains(op));
        restart();                            // a second restart must not apply it again
        assertEquals(600, treasury(), 1e-9);
    }

    @Test void depositCrashAfterDataBeforeEconomy() throws Exception {
        String op = book.opBegin(p, -100, "land", "Alpha", player(), 1);
        Bank.record(book.land("Alpha").orElseThrow(), 1, p, 100, "Deposit"); book.opApplied(op);
        store.save(data);                     // data.json durable, essentials not flushed
        restart();
        assertEquals(1500, total(), 1e-9, "money neither created nor lost");
        assertEquals(600, treasury(), 1e-9); assertEquals(900, player(), 1e-9);
    }

    @Test void depositCrashAfterBothBeforeCommit() throws Exception {
        String op = book.opBegin(p, -100, "land", "Alpha", player(), 1);
        economy.withdraw(p, 100);
        Bank.record(book.land("Alpha").orElseThrow(), 1, p, 100, "Deposit"); book.opApplied(op);
        store.save(data);                     // crash before the journal line was removed
        restart();
        assertEquals(600, treasury(), 1e-9); assertEquals(900, player(), 1e-9);
        assertTrue(journal.pending().isEmpty());
    }

    @Test void depositCompletedNormally() throws Exception {
        String op = book.opBegin(p, -100, "land", "Alpha", player(), 1);
        economy.withdraw(p, 100);
        Bank.record(book.land("Alpha").orElseThrow(), 1, p, 100, "Deposit"); book.opApplied(op);
        store.save(data); journal.commit(List.of(op));
        restart();
        assertEquals(600, treasury(), 1e-9); assertEquals(900, player(), 1e-9);
    }

    @Test void withdrawCrashAfterEconomyBeforeData() throws Exception {
        String op = book.opBegin(p, 100, "land", "Alpha", player(), 1);
        economy.deposit(p, 100);              // player got paid, treasury still 500 on disk: would be a doubled withdrawal
        restart();
        assertEquals(400, treasury(), 1e-9); assertEquals(1100, player(), 1e-9);
        assertEquals(1500, total(), 1e-9);
    }

    @Test void withdrawCrashAfterDataBeforeEconomy() throws Exception {
        String op = book.opBegin(p, 100, "land", "Alpha", player(), 1);
        Bank.record(book.land("Alpha").orElseThrow(), 1, p, -100, "Withdrawal"); book.opApplied(op);
        store.save(data);                     // treasury paid out, player never got it
        restart();
        assertEquals(400, treasury(), 1e-9); assertEquals(1100, player(), 1e-9);
    }

    @Test void depositWherePlayerCannotPayUndoesTheTreasury() throws Exception {
        String op = book.opBegin(p, -100, "land", "Alpha", player(), 1);
        Bank.record(book.land("Alpha").orElseThrow(), 1, p, 100, "Deposit"); book.opApplied(op);
        store.save(data);
        refuse = true;                        // the economy plugin refuses the charge now
        restart();
        assertEquals(500, treasury(), 1e-9);
        assertEquals(1000, player(), 1e-9);
    }

    /** Coalesced saves: several ops of one player are in the journal at the crash; economy landed 4, data.json holds 2. */
    @Test void severalOpsInFlightForOnePlayerAreReconciledInOrder() throws Exception {
        List<String> ops = new ArrayList<>();
        for (int i = 0; i < 6; i++) ops.add(book.opBegin(p, -10, "land", "Alpha", 1000.0 - 10 * i, 1 + i));
        for (int i = 0; i < 4; i++) economy.withdraw(p, 10);                   // essentials flushed 4 ops
        for (int i = 0; i < 2; i++) { Bank.record(book.land("Alpha").orElseThrow(), 1, p, 10, "Deposit"); book.opApplied(ops.get(i)); }
        store.save(data);                                                        // data.json holds 2
        restart();
        assertEquals(540, treasury(), 1e-9, "4 landed deposits counted once each");
        assertEquals(960, player(), 1e-9);
        assertEquals(1500, total(), 1e-9);
        assertTrue(journal.pending().isEmpty());
    }

    /** The city was created and deposited into inside one flush window and never reached disk: the player gets the money back. */
    @Test void depositIntoACityThatNeverReachedDiskIsRefunded() throws Exception {
        book.opBegin(p, -100, "land", "Ghost", player(), 1);
        economy.withdraw(p, 100);
        restart();
        assertEquals(1000, player(), 1e-9);
        assertTrue(journal.pending().isEmpty());
    }

    /** Hack 10b: until the journal is reconciled, deposits and withdrawals wait, so a half-finished op is never built on. */
    @Test void moneyCommandsWaitWhileTheJournalIsUnreconciled() {
        Bank bank = new Bank(book, economy);
        book.moneyReady(false);
        assertFalse(bank.deposit(p, "Alpha", 100, 1).ok());
        assertFalse(bank.withdraw(p, "Alpha", 10, 1).ok());
        assertEquals(1000, player(), 1e-9); assertEquals(500, treasury(), 1e-9);
        book.moneyReady(true);
        assertTrue(bank.deposit(p, "Alpha", 100, 2).ok());
    }

    @Test void abortedOperationLeavesNoEntry() {
        String op = book.opBegin(p, -100, "land", "Alpha", player(), 1);
        book.opAbort(op);
        assertTrue(journal.pending().isEmpty());
        assertFalse(Files.exists(dir.resolve("money-journal")));
    }

    @Test void bankUsesTheJournalEndToEnd() throws Exception {
        Bank bank = new Bank(book, economy);
        assertTrue(bank.deposit(p, "Alpha", 100, 1).ok());
        assertEquals(1, journal.pending().size());
        assertTrue(data.appliedOps.contains(journal.pending().getFirst().id()));
        store.save(data); journal.commit(new ArrayList<>(data.appliedOps));
        assertTrue(journal.pending().isEmpty());
        assertTrue(bank.withdraw(p, "Alpha", 50, 2).ok());
        assertEquals(1, journal.pending().size());
    }
}
