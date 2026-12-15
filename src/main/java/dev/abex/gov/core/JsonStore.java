package dev.abex.gov.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;

/** Durable replacement with one previous validated generation retained as .bak. */
public final class JsonStore {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private final Path file;
    public JsonStore(Path file) { this.file = file; }

    public GovData load() throws IOException {
        if (Files.notExists(file)) return new GovData();
        return decode(Files.readString(file, StandardCharsets.UTF_8));
    }

    private static GovData decode(String json) throws IOException {
        try {
            GovData data = GSON.fromJson(json, GovData.class);
            if (data == null) throw new IOException("Empty or null city data; refusing to overwrite it.");
            return data;
        } catch (RuntimeException ex) {
            throw new IOException("Unreadable city data; refusing to overwrite it.", ex);
        }
    }

    /** Call on the owning thread; the returned string is safe to hand to a writer. */
    public String snapshot(GovData data) { return GSON.toJson(data); }

    public void save(GovData data) throws IOException {
        saveJson(snapshot(data));
    }

    public synchronized void saveJson(String json) throws IOException {
        Files.createDirectories(file.toAbsolutePath().getParent());
        // Validate before replacing either the primary or its last good backup.
        byte[] previous = null;
        if (!Files.notExists(file)) {
            previous = Files.readAllBytes(file);
            decode(new String(previous, StandardCharsets.UTF_8));
        }
        decode(json);
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        durableWrite(tmp, json.getBytes(StandardCharsets.UTF_8));
        if (previous != null) {
            Path backup = file.resolveSibling(file.getFileName() + ".bak");
            Path backupTmp = file.resolveSibling(file.getFileName() + ".bak.tmp");
            durableWrite(backupTmp, previous);
            Files.move(backupTmp, backup, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        }
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    private static void durableWrite(Path target, byte[] bytes) throws IOException {
        try (FileChannel channel = FileChannel.open(target, StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
            ByteBuffer buffer = ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) channel.write(buffer);
            channel.force(true);
        }
    }
}
