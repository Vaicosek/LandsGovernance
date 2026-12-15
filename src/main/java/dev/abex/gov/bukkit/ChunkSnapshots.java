/*
 * Chunk snapshot save/restore.
 *
 * Derived from UnitedRestoration (ChunkSnapshotManager), https://github.com/United-Lands/UnitedRestoration,
 * commit 944ae96a1868f96dbb49e631e91013d3cfb43b10, licensed GPL-3.0 (see LICENSE and NOTICE).
 * Original: Copyright (c) the United Lands authors (UnitedRestoration, author "Theriel_").
 *
 * Modified by AbexTech: the SQLite store is replaced by one gzip file per chunk under the plugin data
 * folder, the plugin base class and logging are ours, and the restore of a whole city is queued one chunk
 * per tick. The binary snapshot layout (palette + block ids) is kept as in the original.
 *
 * This program is free software: you can redistribute it and/or modify it under the terms of the
 * GNU General Public License as published by the Free Software Foundation, version 3.
 * It is distributed WITHOUT ANY WARRANTY; see the GNU General Public License for details.
 */
package dev.abex.gov.bukkit;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.ChunkSnapshot;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.plugin.java.JavaPlugin;

import dev.abex.gov.core.ChunkPos;

/** Saves a chunk's blocks to disk and puts them back later (blocks only: no chests, signs or entities). */
final class ChunkSnapshots {
    private static final int FILE_MAGIC = 0x43534E50; // "CSNP", same as the original
    private static final short FILE_VERSION = 1;

    private final JavaPlugin plugin;
    private final Path dir;
    private final dev.abex.gov.core.RestoreQueue queue;

    ChunkSnapshots(JavaPlugin plugin) {
        this.plugin = plugin;
        this.dir = plugin.getDataFolder().toPath().resolve("snapshots");
        this.queue = new dev.abex.gov.core.RestoreQueue(plugin.getDataFolder().toPath().resolve("restore-queue"));
    }

    private Path file(String world, int x, int z) {
        return dir.resolve(world.replaceAll("[^A-Za-z0-9_.-]", "_")).resolve(x + "_" + z + ".snap");
    }

    boolean has(World world, int x, int z) { return Files.exists(file(world.getName(), x, z)); }

    boolean delete(World world, int x, int z) {
        try { return Files.deleteIfExists(file(world.getName(), x, z)); }
        catch (IOException e) { plugin.getLogger().log(Level.WARNING, "Could not delete snapshot", e); return false; }
    }

    /** Capture on the main thread, write on an async thread. */
    CompletableFuture<Boolean> save(Chunk chunk) {
        ChunkSnapshot snapshot = chunk.getChunkSnapshot(true, true, false);
        int min = chunk.getWorld().getMinHeight(), max = chunk.getWorld().getMaxHeight();
        String world = chunk.getWorld().getName();
        int x = chunk.getX(), z = chunk.getZ();
        CompletableFuture<Boolean> done = new CompletableFuture<>();
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                byte[] data = serialize(snapshot, min, max);
                Path target = file(world, x, z);
                Files.createDirectories(target.getParent());
                Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
                Files.write(tmp, data);
                Files.move(tmp, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                done.complete(true);
            } catch (Exception e) {
                plugin.getLogger().log(Level.SEVERE, "Failed to save snapshot " + world + ":" + x + ":" + z, e);
                done.complete(false);
            }
        });
        return done;
    }

    /** Read off-thread, place blocks on the main thread. Completes false when there is no snapshot. */
    CompletableFuture<Boolean> restore(World world, int x, int z) { return restore(world, x, z, null); }

    /** As restore(World,int,int), but with only = world:x:y:z keys, puts back just those blocks. */
    CompletableFuture<Boolean> restore(World world, int x, int z, java.util.Set<String> only) {
        CompletableFuture<Boolean> done = new CompletableFuture<>();
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                Path source = file(world.getName(), x, z);
                if (!Files.exists(source)) { done.complete(false); return; }
                Decoded decoded = deserialize(Files.readAllBytes(source));
                Bukkit.getScheduler().runTask(plugin, () -> {
                    try { apply(world, decoded, only); done.complete(true); }
                    catch (Exception e) {
                        plugin.getLogger().log(Level.SEVERE, "Failed to apply snapshot " + x + "," + z, e);
                        done.complete(false);
                    }
                });
            } catch (Exception e) {
                plugin.getLogger().log(Level.SEVERE, "Failed to restore snapshot " + x + "," + z, e);
                done.complete(false);
            }
        });
        return done;
    }

    /** Saves chunks one per tick so a big city does not stall the server. Result: how many were saved. */
    CompletableFuture<Integer> saveAll(List<ChunkPos> chunks) { return chain(chunks, 0, 0, true); }

    /** Restores chunks one per tick. Result: how many had a snapshot and were restored. */
    CompletableFuture<Integer> restoreAll(List<ChunkPos> chunks) { return chain(chunks, 0, 0, false); }

    /** Restores each chunk one per tick, but for a chunk with an entry in onlyBlocks only the listed blocks (world:x:y:z). */
    CompletableFuture<Integer> restoreAll(List<ChunkPos> chunks, Map<ChunkPos, java.util.Set<String>> onlyBlocks) {
        List<dev.abex.gov.core.RestoreQueue.Item> items = new java.util.ArrayList<>();
        for (ChunkPos c : chunks) items.add(new dev.abex.gov.core.RestoreQueue.Item(c, onlyBlocks.get(c)));
        queue.enqueue(items); // durable before the first block moves
        return chainOnly(chunks, 0, 0, onlyBlocks);
    }

    /** On enable: finish a restore a crash interrupted. */
    void resumePending() {
        List<dev.abex.gov.core.RestoreQueue.Item> left = queue.items();
        if (left.isEmpty()) return;
        List<ChunkPos> chunks = new java.util.ArrayList<>();
        Map<ChunkPos, java.util.Set<String>> only = new java.util.HashMap<>();
        for (var i : left) { chunks.add(i.pos()); if (i.only() != null) only.put(i.pos(), i.only()); }
        plugin.getLogger().warning("War restore was interrupted: resuming " + chunks.size() + " chunks");
        chainOnly(chunks, 0, 0, only).thenAccept(n -> plugin.getLogger().info("War restore resumed: " + n + " chunks restored"));
    }

    private CompletableFuture<Integer> chainOnly(List<ChunkPos> chunks, int index, int okCount, Map<ChunkPos, java.util.Set<String>> only) {
        if (index >= chunks.size()) return CompletableFuture.completedFuture(okCount);
        ChunkPos pos = chunks.get(index);
        World world = Bukkit.getWorld(pos.world());
        CompletableFuture<Boolean> step = world == null ? CompletableFuture.completedFuture(false) : restore(world, pos.x(), pos.z(), only.get(pos));
        CompletableFuture<Integer> result = new CompletableFuture<>();
        step.thenAccept(ok -> Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (world != null) queue.done(pos);
            chainOnly(chunks, index + 1, okCount + (ok ? 1 : 0), only).thenAccept(result::complete);
        }, 1L));
        return result;
    }

    private CompletableFuture<Integer> chain(List<ChunkPos> chunks, int index, int okCount, boolean save) {
        if (index >= chunks.size()) return CompletableFuture.completedFuture(okCount);
        ChunkPos pos = chunks.get(index);
        World world = Bukkit.getWorld(pos.world());
        CompletableFuture<Boolean> step = world == null ? CompletableFuture.completedFuture(false)
                : save ? save(world.getChunkAt(pos.x(), pos.z())) : restore(world, pos.x(), pos.z());
        CompletableFuture<Integer> result = new CompletableFuture<>();
        step.thenAccept(ok -> Bukkit.getScheduler().runTaskLater(plugin, () ->
                chain(chunks, index + 1, okCount + (ok ? 1 : 0), save).thenAccept(result::complete), 1L));
        return result;
    }

    // ---- serialisation, kept as in UnitedRestoration ----

    private byte[] serialize(ChunkSnapshot snap, int min, int max) throws IOException {
        Map<String, Short> palette = new LinkedHashMap<>();
        short next = 0;
        int height = max - min;
        short[] ids = new short[16 * 16 * height];
        int index = 0;
        for (int x = 0; x < 16; x++)
            for (int z = 0; z < 16; z++)
                for (int y = 0; y < height; y++) {
                    String key = snap.getBlockData(x, min + y, z).getAsString();
                    if (!palette.containsKey(key)) palette.put(key, next++);
                    ids[index++] = palette.get(key);
                }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(new GZIPOutputStream(bytes))) {
            out.writeInt(FILE_MAGIC);
            out.writeShort(FILE_VERSION);
            out.writeInt(snap.getX());
            out.writeInt(snap.getZ());
            out.writeInt(min);
            out.writeInt(max);
            out.writeShort(palette.size());
            for (Map.Entry<String, Short> entry : palette.entrySet()) {
                out.writeShort(entry.getValue());
                out.writeUTF(entry.getKey());
            }
            for (short id : ids) out.writeShort(id);
        }
        return bytes.toByteArray();
    }

    private Decoded deserialize(byte[] data) throws IOException {
        try (DataInputStream in = new DataInputStream(new GZIPInputStream(new ByteArrayInputStream(data)))) {
            if (in.readInt() != FILE_MAGIC) throw new IOException("Not a snapshot file");
            if (in.readShort() != FILE_VERSION) throw new IOException("Unsupported snapshot version");
            int x = in.readInt(), z = in.readInt(), min = in.readInt(), max = in.readInt();
            int height = max - min;
            int size = in.readShort() & 0xFFFF;
            String[] palette = new String[size];
            for (int i = 0; i < size; i++) {
                short id = in.readShort();
                palette[id] = in.readUTF();
            }
            BlockData[] cache = new BlockData[size];
            BlockData[][][] blocks = new BlockData[16][16][height];
            for (int bx = 0; bx < 16; bx++)
                for (int bz = 0; bz < 16; bz++)
                    for (int y = 0; y < height; y++) {
                        short id = in.readShort();
                        if (cache[id] == null) cache[id] = Bukkit.createBlockData(palette[id]);
                        blocks[bx][bz][y] = cache[id];
                    }
            return new Decoded(x, z, min, max, blocks);
        }
    }

    private void apply(World world, Decoded d, java.util.Set<String> only) {
        Chunk chunk = world.getChunkAt(d.x, d.z);
        int height = d.max - d.min;
        for (int x = 0; x < 16; x++)
            for (int z = 0; z < 16; z++)
                for (int y = 0; y < height; y++) {
                    org.bukkit.block.Block b = chunk.getBlock(x, d.min + y, z);
                    if (only != null && !only.contains(world.getName() + ":" + b.getX() + ":" + b.getY() + ":" + b.getZ())) continue;
                    if (b.getBlockData().equals(d.blocks[x][z][y])) continue;
                    // never delete a container that holds items (a chest built during the war keeps its contents)
                    if (b.getState(false) instanceof org.bukkit.block.Container c && !c.getInventory().isEmpty()) continue;
                    b.setBlockData(d.blocks[x][z][y], false);
                }
        try { world.refreshChunk(d.x, d.z); } catch (RuntimeException ignored) { } // test servers lack it
    }

    private record Decoded(int x, int z, int min, int max, BlockData[][][] blocks) {}
}
