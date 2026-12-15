package dev.abex.gov.core;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * Batch 9 #28: the after-war restore work list, kept on disk so a crash mid-restore resumes on the next start.
 * One line per chunk: chunkKey TAB block,block,... (no blocks = the whole chunk). A line is removed once its chunk is back.
 * Restoring a chunk twice is harmless, so a crash between "restored" and "line removed" only repeats one chunk.
 */
public final class RestoreQueue {
    public record Item(ChunkPos pos, Set<String> only) {}

    private final Path file;
    private final List<Item> items = new ArrayList<>();

    public RestoreQueue(Path file) {
        this.file = file;
        try {
            if (Files.exists(file)) for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                if (line.isBlank()) continue;
                try {
                    String[] p = line.split("\t", -1);
                    Set<String> only = p.length > 1 && !p[1].isEmpty() ? new LinkedHashSet<>(Arrays.asList(p[1].split(","))) : null;
                    items.add(new Item(ChunkPos.fromKey(p[0]), only));
                } catch (RuntimeException ignored) { /* damaged line: skip it */ }
            }
        } catch (IOException ignored) { }
    }

    public synchronized List<Item> items() { return List.copyOf(items); }

    /** Add work (a chunk already queued is replaced by the newer entry) and make it durable before returning. */
    public synchronized void enqueue(List<Item> add) {
        for (Item a : add) { items.removeIf(i -> i.pos().equals(a.pos())); items.add(a); }
        write();
    }

    public synchronized void done(ChunkPos pos) {
        if (items.removeIf(i -> i.pos().equals(pos))) write();
    }

    private void write() {
        try {
            if (items.isEmpty()) { Files.deleteIfExists(file); return; }
            Files.createDirectories(file.toAbsolutePath().getParent());
            StringBuilder sb = new StringBuilder();
            for (Item i : items) sb.append(i.pos().key()).append('\t').append(i.only() == null ? "" : String.join(",", i.only())).append('\n');
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            try (FileChannel ch = FileChannel.open(tmp, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
                ch.write(ByteBuffer.wrap(sb.toString().getBytes(StandardCharsets.UTF_8)));
                ch.force(true);
            }
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) { throw new IllegalStateException("restore queue unavailable: " + e.getMessage(), e); }
    }
}
