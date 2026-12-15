package dev.abex.gov.core;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;

/** FIFO custody ledger. Item is a serialized one-unit stack, including all metadata. */
public final class Depot {
    public String key;
    public String city;
    public UUID creator;
    public List<String> blocks = new ArrayList<>();
    public List<Entry> entries = new ArrayList<>();
    public record Entry(UUID supplier, String item, String material, int count) {}
    public record Credit(UUID player, long cents, int count, boolean supplier) {}
    public synchronized void deposit(UUID supplier, String item, String material, int count) {
        if (supplier == null || item == null || material == null || count <= 0) throw new IllegalArgumentException();
        entries.add(new Entry(supplier, item, material, count));
    }
    public synchronized Map<String, Integer> stock() {
        Map<String, Integer> result = new HashMap<>();
        for (Entry e : entries) result.merge(e.item(), e.count(), Math::addExact);
        return result;
    }
    public synchronized boolean matches(Map<String, Integer> inventory) { return stock().equals(inventory); }
    public synchronized int owned(UUID player, String item) {
        return entries.stream().filter(e -> e.supplier().equals(player) && e.item().equals(item)).mapToInt(Entry::count).sum();
    }
    public synchronized boolean takeBack(UUID player, String item, int count) {
        if (count <= 0 || owned(player, item) < count) return false;
        consume(entries.stream().filter(e -> e.supplier().equals(player) && e.item().equals(item)).toList(), count);
        return true;
    }
    public synchronized List<Entry> plan(String material, int count) {
        if (count < 0) throw new IllegalArgumentException();
        List<Entry> result = new ArrayList<>();
        for (Entry e : entries) {
            if (!e.material().equalsIgnoreCase(material)) continue;
            int n = Math.min(count, e.count());
            if (n > 0) result.add(new Entry(e.supplier(), e.item(), e.material(), n));
            count -= n;
            if (count == 0) break;
        }
        return count == 0 ? result : null;
    }
    public synchronized void consume(List<Entry> plan) {
        for (Entry e : plan) {
            if (!takeBack(e.supplier(), e.item(), e.count())) throw new IllegalStateException("Stale depot plan");
        }
    }
    private void consume(List<Entry> candidates, int count) {
        for (Entry e : candidates) {
            int index = entries.indexOf(e), n = Math.min(count, e.count());
            if (n == e.count()) entries.remove(index);
            else entries.set(index, new Entry(e.supplier(), e.item(), e.material(), e.count() - n));
            count -= n;
            if (count == 0) return;
        }
    }
    /** Cumulative rounding gives deterministic FIFO cent allocation; owner gets exact remainder. */
    public static List<Credit> split(List<Entry> plan, double price, int tradeQty, double share, UUID owner) {
        if (!MoneyAmounts.positive(price) || tradeQty <= 0 || !Double.isFinite(share) || share < 0 || share > 1)
            throw new IllegalArgumentException("Invalid depot price/share");
        long total = BigDecimal.valueOf(price).movePointRight(2).longValueExact(), paid = 0;
        int units = 0;
        List<Credit> credits = new ArrayList<>();
        for (Entry e : plan) {
            units += e.count();
            if (units > tradeQty) throw new IllegalArgumentException("Too many depot units");
            long cumulative = BigDecimal.valueOf(total).multiply(BigDecimal.valueOf(share)).multiply(BigDecimal.valueOf(units))
                    .divide(BigDecimal.valueOf(tradeQty), 0, RoundingMode.HALF_UP).longValueExact();
            credits.add(new Credit(e.supplier(), cumulative - paid, e.count(), true));
            paid = cumulative;
        }
        credits.add(new Credit(owner, total - paid, tradeQty - units, false));
        return credits;
    }
}
