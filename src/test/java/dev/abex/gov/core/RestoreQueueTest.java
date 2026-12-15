package dev.abex.gov.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class RestoreQueueTest {
    @TempDir Path dir;

    @Test void queueSurvivesACrashAndResumesWhereItStopped() {
        Path f = dir.resolve("restore-queue");
        RestoreQueue q = new RestoreQueue(f);
        ChunkPos a = new ChunkPos("world", 1, 2), b = new ChunkPos("world", -3, 4), c = new ChunkPos("world_nether", 5, 6);
        q.enqueue(List.of(new RestoreQueue.Item(a, null), new RestoreQueue.Item(b, new LinkedHashSet<>(List.of("world:-48:70:64", "world:-47:70:64"))), new RestoreQueue.Item(c, null)));
        q.done(a); // crash here, after one chunk
        RestoreQueue after = new RestoreQueue(f);
        assertEquals(2, after.items().size());
        assertEquals(b, after.items().get(0).pos());
        assertEquals(Set.of("world:-48:70:64", "world:-47:70:64"), after.items().get(0).only());
        assertNull(after.items().get(1).only());
        after.done(b); after.done(c);
        assertTrue(new RestoreQueue(f).items().isEmpty());
        assertFalse(java.nio.file.Files.exists(f));
    }

    @Test void newerEntryReplacesOlderForTheSameChunk() {
        RestoreQueue q = new RestoreQueue(dir.resolve("q"));
        ChunkPos a = new ChunkPos("world", 1, 2);
        q.enqueue(List.of(new RestoreQueue.Item(a, Set.of("world:16:70:32"))));
        q.enqueue(List.of(new RestoreQueue.Item(a, null)));
        assertEquals(1, new RestoreQueue(dir.resolve("q")).items().size());
        assertNull(new RestoreQueue(dir.resolve("q")).items().get(0).only());
    }
}
