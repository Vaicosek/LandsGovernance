package dev.abex.gov.core;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;

/**
 * Write-ahead money journal (batch 9 #27). A deposit or withdrawal touches two durable stores that cannot be written
 * atomically: the economy plugin's balance file and our data.json. One fsynced line is written before the economy call;
 * the line is removed once a data.json that contains the operation is on disk. After a crash, the lines still present are
 * the operations that may have landed in only one store, and {@link #recover} finishes each so it counts exactly once.
 * <p>
 * Line: id|player|delta|kind|name|before|time. delta is the change of the PLAYER's balance (deposit into a city is
 * negative). The treasury moves by the opposite amount. data.appliedOps holds the ids whose treasury change is in data.json.
 */
public final class MoneyJournal {
    public record Entry(String id, UUID player, double delta, String kind, String name, double before, long time) {
        String line() { return id + "|" + player + "|" + delta + "|" + kind + "|" + name.replace('|', '_') + "|" + before + "|" + time; }
        static Entry parse(String line) {
            String[] p = line.split("\\|", -1);
            if (p.length != 7) return null;
            try { return new Entry(p[0], UUID.fromString(p[1]), Double.parseDouble(p[2]), p[3], p[4], Double.parseDouble(p[5]), Long.parseLong(p[6])); }
            catch (RuntimeException e) { return null; }
        }
    }

    private final Path file;
    private final List<Entry> pending = new ArrayList<>();
    private long counter;

    public MoneyJournal(Path file) {
        this.file = file;
        try {
            if (Files.exists(file)) for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                Entry e = Entry.parse(line);
                if (e != null) pending.add(e);
            }
        } catch (IOException ignored) { }
    }

    public synchronized List<Entry> pending() { return List.copyOf(pending); }

    /** Journal the intent, durably, before the economy plugin is touched. Returns the id, or throws if it cannot be made durable. */
    public synchronized String begin(UUID player, double delta, String kind, String name, double before, long now) {
        String id = Long.toString(now, 36) + Long.toString(counter++, 36) + Integer.toString(new Random().nextInt(46656), 36);
        Entry e = new Entry(id, player, delta, kind, name, before, now);
        try {
            Files.createDirectories(file.toAbsolutePath().getParent());
            try (FileChannel ch = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.APPEND)) {
                ch.write(ByteBuffer.wrap((e.line() + "\n").getBytes(StandardCharsets.UTF_8)));
                ch.force(true);
            }
        } catch (IOException ex) { throw new IllegalStateException("money journal unavailable: " + ex.getMessage(), ex); }
        pending.add(e);
        return id;
    }

    /** These operations are in a durable data.json (or were abandoned before any change): drop their lines. */
    public synchronized void commit(Collection<String> ids) {
        if (ids.isEmpty() || !pending.removeIf(e -> ids.contains(e.id()))) return;
        rewrite();
    }

    private void rewrite() {
        try {
            if (pending.isEmpty()) { Files.deleteIfExists(file); return; }
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            StringBuilder sb = new StringBuilder();
            for (Entry e : pending) sb.append(e.line()).append('\n');
            try (FileChannel ch = FileChannel.open(tmp, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
                ch.write(ByteBuffer.wrap(sb.toString().getBytes(StandardCharsets.UTF_8)));
                ch.force(true);
            }
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException ignored) { /* a stale line only triggers a harmless re-check on the next start */ }
    }

    /**
     * On enable, after data.json and the economy are loaded: finish every unfinished operation. Returns true if data changed
     * (the caller saves). The economy plugin's balance tells whether its half landed; data.appliedOps whether ours did.
     */
    public boolean recover(GovData data, LandBook book, EconomyPort economy, Consumer<String> log) {
        boolean changed = false;
        List<Entry> todo;
        synchronized (this) { todo = new ArrayList<>(pending); }
        List<String> done = new ArrayList<>();
        // Group by player in begin order. The economy's balance moves by each landed op in sequence, so the number of
        // landed ops m is the prefix whose running total equals the balance now (several ops can be in flight at once).
        Map<UUID, List<Entry>> byPlayer = new LinkedHashMap<>();
        for (Entry e : todo) byPlayer.computeIfAbsent(e.player(), k -> new ArrayList<>()).add(e);
        for (List<Entry> list : byPlayer.values()) {
            double now = economy == null ? list.get(0).before() : economy.balance(list.get(0).player());
            int landed = -1; double run = list.get(0).before();
            for (int m = 0; m <= list.size(); m++) {
                if (Math.abs(now - run) < 0.005) { landed = m; break; }
                if (m < list.size()) run += list.get(m).delta();
            }
            if (landed < 0) {
                log.accept("money journal: player " + list.get(0).player() + " balance " + now + " matches no point of " + list.size() + " journaled ops; left alone");
                for (Entry e : list) done.add(e.id());
                continue;
            }
            for (int idx = 0; idx < list.size(); idx++) {
                Entry e = list.get(idx);
                boolean ourHalf = data.appliedOps.contains(e.id());
                boolean theirHalf = idx < landed;
                if (theirHalf == ourHalf) { log.accept("money journal: " + e.id() + (ourHalf ? " had landed in both stores" : " had landed in neither store") + "; nothing to fix"); done.add(e.id()); continue; }
                if (theirHalf) { // the player paid or was paid but the treasury never moved: finish the treasury
                    if (!treasury(data, book, e, -e.delta(), "Recovered after crash")) { // the city itself never reached disk
                        if (e.delta() < 0 && economy != null) { economy.deposit(e.player(), -e.delta()); log.accept("money journal: treasury " + e.kind() + " " + e.name() + " is gone; refunded " + -e.delta() + " for " + e.id()); }
                        else log.accept("money journal: treasury " + e.kind() + " " + e.name() + " is gone; " + e.id() + " dropped");
                    }
                    else { data.markApplied(e.id()); changed = true; log.accept("money journal: finished treasury side of " + e.id() + " (" + e.name() + " " + -e.delta() + ")"); }
                } else { // the treasury moved but the player was not charged or paid: finish the player
                    try {
                        if (e.delta() < 0) {
                            if (economy == null || !economy.withdraw(e.player(), -e.delta())) { // cannot pay: undo the treasury credit instead
                                treasury(data, book, e, e.delta(), "Deposit undone after crash"); changed = true;
                                log.accept("money journal: " + e.id() + " player could not pay; treasury credit undone");
                            } else log.accept("money journal: charged player for " + e.id());
                        } else if (economy != null) { economy.deposit(e.player(), e.delta()); log.accept("money journal: paid player for " + e.id()); }
                    } catch (RuntimeException ex) { log.accept("money journal: could not finish " + e.id() + ": " + ex); continue; }
                }
                done.add(e.id());
            }
        }
        commit(done);
        return changed;
    }

    private static boolean treasury(GovData data, LandBook book, Entry e, double change, String reason) {
        switch (e.kind()) {
            case "land" -> { Land l = book.land(e.name()).orElse(null); if (l == null) return false; Bank.record(l, System.currentTimeMillis(), e.player(), change, reason); return true; }
            case "estate" -> { Estate s = book.estate(e.name()).orElse(null); if (s == null) return false; Bank.record(s, System.currentTimeMillis(), e.player(), change, reason); return true; }
            case "realm" -> { Realm r = book.realms() == null ? null : book.realms().realm(e.name()).orElse(null); if (r == null) return false; Bank.record(r, System.currentTimeMillis(), e.player(), change, reason); return true; }
            default -> { return false; }
        }
    }
}
