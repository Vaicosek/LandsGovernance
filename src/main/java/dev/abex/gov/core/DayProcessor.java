package dev.abex.gov.core;

import java.util.UUID;
import java.util.function.BiConsumer;

public final class DayProcessor {
    private RealmService realms;
    public void setRealms(RealmService realms) { this.realms = realms; }
    private Lots lots;
    public void setLots(Lots lots) { this.lots = lots; }
    private Ruins ruins;
    private int maxDebtPeriods;
    /** Debt mode (Towny bankruptcy): unpaid upkeep makes the treasury negative instead of unclaiming; deeper than maxDebtPeriods bills = ruin. */
    public void setDebt(Ruins ruins, int maxDebtPeriods) { this.ruins = ruins; this.maxDebtPeriods = Math.max(1, maxDebtPeriods); }
    private final LandBook book;
    private final EconomyPort economy;
    private final double upkeep;
    private final int upkeepGrace, taxGrace;
    private final BiConsumer<String, String> announce;

    public DayProcessor(LandBook book, EconomyPort economy, double upkeep, int upkeepGrace, int taxGrace,
                        BiConsumer<String, String> announce) {
        if (!Double.isFinite(upkeep) || upkeep < 0 || upkeepGrace < 0 || taxGrace < 1)
            throw new IllegalArgumentException("Invalid economy settings.");
        this.book = book;
        this.economy = economy;
        this.upkeep = upkeep;
        this.upkeepGrace = upkeepGrace;
        this.taxGrace = taxGrace;
        this.announce = announce;
    }

    /** Development points of a city (Buildings.points); used by the value upkeep. */
    public java.util.function.ToDoubleFunction<Land> points = l -> 0;
    private double valuePct, valuePerChunk, valuePerPoint;

    /** Pactoria-style upkeep: pct percent of (chunks x perChunk + building points x perPoint), added to the per-chunk bill. 0 = off. */
    public void setValueUpkeep(double pct, double perChunk, double perPoint) {
        if (!Double.isFinite(pct) || pct < 0 || pct > 100 || !Double.isFinite(perChunk) || perChunk < 0 || !Double.isFinite(perPoint) || perPoint < 0)
            throw new IllegalArgumentException("Invalid value upkeep settings.");
        valuePct = pct; valuePerChunk = perChunk; valuePerPoint = perPoint;
    }

    private double valueOf(Land land) { return land.chunks.size() * valuePerChunk + points.applyAsDouble(land) * valuePerPoint; }

    /** What the city owes at the next upkeep charge. */
    public double due(Land land) {
        double value = valuePct <= 0 ? 0 : valuePct / 100.0 * Math.max(valueOf(land), land.valueSnap);
        return (land.chunks.size() * upkeep + value) * (book.governments() == null ? 1 : book.governments().upkeepMult(land)) * (book.settlements() == null ? 1 : book.settlements().upkeepMult(land));
    }

    private int upkeepEveryDays = 1;

    /** Upkeep is charged once every this many days (1 = daily); each city counts its own days in data.json. */
    public void setUpkeepEveryDays(int days) {
        if (days < 1) throw new IllegalArgumentException("Upkeep period must be at least one day.");
        this.upkeepEveryDays = days;
    }

    public void runDay(long now) {
        if (economy == null) return;
        for (Land land : book.list()) {
            if (land.ruinedAt > 0) continue;
            for (UUID member : land.members.keySet()) {
                if (member.equals(land.owner) || land.tax <= 0) continue;
                if (Double.isFinite(land.balance + land.tax) && economy.balance(member) >= land.tax
                        && economy.withdraw(member, land.tax)) {
                    Bank.record(land, now, member, land.tax, "Daily tax");
                    land.taxStrikes.remove(member);
                } else {
                    int strikes = land.taxStrikes.merge(member, 1, Integer::sum);
                    if (strikes >= taxGrace) announce.accept(land.name, "A member has " + strikes
                            + " unpaid tax days. Review /c; nobody was removed.");
                }
            }
            if (land.upkeepDays == 0 && valuePct > 0) land.valueSnap = valueOf(land);
            land.upkeepDays++;
            if (land.upkeepDays < upkeepEveryDays) continue;
            land.upkeepDays = 0;
            double due = due(land);
            if (ruins != null && land.balance < due && due > 0) {
                Bank.record(land, now, null, -due, "Upkeep (debt)");
                land.upkeepStrikes++;
                if (-land.balance > maxDebtPeriods * due) {
                    ruins.ruin(land, now, "debt");
                    announce.accept(land.name, land.name + " fell into ruin: its debt grew past " + maxDebtPeriods + " upkeep bills.");
                } else announce.accept(land.name, "Upkeep unpaid: the treasury is in debt (" + String.format(java.util.Locale.ROOT, "%.2f", land.balance)
                        + "). Pay it off with /c deposit; if the debt grows past " + maxDebtPeriods + " upkeep bills the city falls into ruin.");
                continue;
            }
            if (land.balance >= due) {
                if (due > 0) Bank.record(land, now, null, -due, upkeepEveryDays == 1 ? "Daily upkeep" : "Upkeep");
                land.upkeepStrikes = 0;
            } else {
                if (land.balance > 0) Bank.record(land, now, null, -land.balance, "Unpaid upkeep");
                land.upkeepStrikes++;
                announce.accept(land.name, "Upkeep unpaid: strike " + land.upkeepStrikes + ".");
                if (land.upkeepStrikes > upkeepGrace) book.unclaimNewest(land).ifPresent(chunk ->
                        announce.accept(land.name, "The newest non-spawn chunk was unclaimed for unpaid upkeep."));
            }
            if (land.balance < due)
                announce.accept(land.name, "The treasury won't cover " + (upkeepEveryDays == 1 ? "tomorrow's" : "the next") + " upkeep. Use /c deposit <amount>.");
        }
        if (lots != null) lots.rentDay(now, announce);
        if (realms != null) realms.taxDay(now);
    }
}
