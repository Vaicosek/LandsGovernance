package dev.abex.gov.core;

import java.util.*;

public final class Bank {
    private final LandBook book;
    private final EconomyPort economy;

    public Bank(LandBook book, EconomyPort economy) { this.book = book; this.economy = economy; }

    public Result deposit(UUID actor, String name, double amount, long now) {
        if (economy == null) return Result.no("No economy plugin installed.");
        Land land = book.land(name).orElse(null);
        if (land == null || !land.members.containsKey(actor)) return Result.no("Only members can deposit.");
        if (!valid(amount) || !Double.isFinite(land.balance + amount)) return Result.no(MoneyAmounts.HELP);
        double before = economy.balance(actor);
        if (before < amount) return Result.no("You couldn't pay that amount.");
        if (!book.moneyReady()) return Result.no("The money system is starting up. Try again in a few seconds.");
        String op = book.opBegin(actor, -amount, "land", land.name, before, now);
        if (!economy.withdraw(actor, amount)) { book.opAbort(op); return Result.no("You couldn't pay that amount."); }
        record(land, now, actor, amount, "Deposit"); book.opApplied(op);
        return Result.ok("Deposited " + amount + ".");
    }

    private double withdrawShare = 1;
    private java.util.function.Predicate<String> atWar = c -> false;
    /** Cities for which this is true (declared or fought war) pay out nothing: withdrawals and city-shop buys, owner included. */
    public void atWar(java.util.function.Predicate<String> atWar) { this.atWar = atWar; }

    /** What the setter has already taken out of the treasury in the last 24 h (withdrawals and city-shop payouts). */
    public static double usedToday(Land land, UUID who, long now) {
        double used = 0;
        for (LedgerEntry e : land.ledger)
            if (who.equals(e.who()) && e.amount() < 0 && ("Withdrawal".equals(e.reason()) || "Shop purchase".equals(e.reason()) || e.reason().startsWith("Siege blueprint")) && now - e.time() < 86_400_000L) used -= e.amount();
        return used;
    }

    /** Room left today for a member below owner: share x (treasury + already taken), minus what was taken. Infinity when no cap applies. */
    public static double roomToday(Land land, UUID who, long now, double share) {
        if (share >= 1 || who.equals(land.owner)) return Double.POSITIVE_INFINITY;
        double used = usedToday(land, who, now);
        return Math.max(0, Math.floor((land.balance + used) * share * 100) / 100 - used);
    }
    /** Share of the treasury a member below owner may take out per day (1 = no limit). */
    public void withdrawShare(double share) { withdrawShare = Math.max(0, Math.min(1, share)); }

    public Result withdraw(UUID actor, String name, double amount, long now) {
        if (economy == null) return Result.no("No economy plugin installed.");
        Land land = book.land(name).orElse(null);
        if (!book.has(land, actor, Perm.BANK)) return Result.no("You can't withdraw here.");
        if (!valid(amount)) return Result.no(MoneyAmounts.HELP);
        if (atWar.test(land.name)) return Result.no(land.name + " is in a war: the treasury is locked until it is over.");
        if (amount > land.balance) return Result.no("Choose an amount the treasury can cover.");
        double room = roomToday(land, actor, now, withdrawShare);
        if (amount > room + 0.0001) return Result.no("Members below owner may take out at most " + Math.round(withdrawShare * 100) + "% of the treasury per day (withdrawals and city-shop payouts together): you can take " + Lots.money(room) + " more today.");
        Result gate = book.govGate(land, actor, "withdraw " + amount, now);
        if (!gate.ok()) return gate;
        // The adapter must throw if a deposit fails; leave the bank untouched in that case.
        if (!book.moneyReady()) return Result.no("The money system is starting up. Try again in a few seconds.");
        String op = book.opBegin(actor, amount, "land", land.name, economy.balance(actor), now);
        try { economy.deposit(actor, amount); }
        catch (RuntimeException e) { book.opAbort(op); return Result.no("The economy couldn't accept the withdrawal."); }
        record(land, now, actor, -amount, "Withdrawal"); book.opApplied(op);
        return Result.ok("Withdrew " + amount + ".");
    }

    private static boolean valid(double amount) { return MoneyAmounts.positive(amount); }

    public static void record(Land land, long now, UUID who, double amount, String reason) {
        land.balance += amount;
        land.ledger.add(new LedgerEntry(now, who, amount, reason));
        while (land.ledger.size() > 50) land.ledger.removeFirst();
    }

    public List<LedgerEntry> recent(Land land) {
        List<LedgerEntry> entries = new ArrayList<>(land.ledger.subList(Math.max(0, land.ledger.size() - 10), land.ledger.size()));
        Collections.reverse(entries);
        return List.copyOf(entries);
    }

    public static void record(Estate estate, long now, UUID who, double amount, String reason) {
        estate.balance += amount;
        estate.ledger.add(new LedgerEntry(now, who, amount, reason));
        while (estate.ledger.size() > 50) estate.ledger.removeFirst();
    }
    public static void record(Realm realm, long now, UUID who, double amount, String reason) {
        realm.balance += amount;
        realm.ledger.add(new LedgerEntry(now, who, amount, reason));
        while (realm.ledger.size() > 50) realm.ledger.removeFirst();
    }
    public Result estateDeposit(UUID actor, String name, double amount, long now) {
        Estate estate = book.estate(name).orElse(null);
        if (economy == null) return Result.no("No economy plugin installed.");
        if (estate == null || !valid(amount) || !Double.isFinite(estate.balance + amount)) return Result.no(MoneyAmounts.HELP);
        double before = economy.balance(actor);
        if (before < amount) return Result.no("You cannot pay that amount.");
        if (!book.moneyReady()) return Result.no("The money system is starting up. Try again in a few seconds.");
        String op = book.opBegin(actor, -amount, "estate", estate.name, before, now);
        if (!economy.withdraw(actor, amount)) { book.opAbort(op); return Result.no("You cannot pay that amount."); }
        record(estate, now, actor, amount, "Deposit"); book.opApplied(op); return Result.ok("Deposited " + amount + ".");
    }
    public Result estateWithdraw(UUID actor, String name, double amount, long now) {
        Estate estate = book.estate(name).orElse(null);
        if (economy == null) return Result.no("No economy plugin installed.");
        if (estate == null || !estate.owner.equals(actor)) return Result.no("Only the estate owner can withdraw.");
        if (!valid(amount)) return Result.no(MoneyAmounts.HELP);
        if (amount > estate.balance) return Result.no("Choose an amount the treasury can cover.");
        if (!book.moneyReady()) return Result.no("The money system is starting up. Try again in a few seconds.");
        String op = book.opBegin(actor, amount, "estate", estate.name, economy.balance(actor), now);
        try { economy.deposit(actor, amount); } catch (RuntimeException failure) { book.opAbort(op); return Result.no("Payout failed."); }
        record(estate, now, actor, -amount, "Withdrawal"); book.opApplied(op); return Result.ok("Withdrew " + amount + ".");
    }
}
