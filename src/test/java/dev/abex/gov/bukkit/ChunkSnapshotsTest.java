package dev.abex.gov.bukkit;

import org.bukkit.Material;
import org.bukkit.World;
import org.junit.jupiter.api.*;
import org.mockbukkit.mockbukkit.*;

import static org.junit.jupiter.api.Assertions.*;

class ChunkSnapshotsTest {
    private ServerMock server;
    private GovPlugin plugin;

    @BeforeEach void setup() {
        server = MockBukkit.mock();
        server.addSimpleWorld("world");
        plugin = MockBukkit.load(GovPlugin.class);
    }

    private void await(java.util.concurrent.CompletableFuture<?> f) throws Exception {
        for (int i = 0; i < 200 && !f.isDone(); i++) { server.getScheduler().performTicks(1); Thread.sleep(10); }
    }

    @AfterEach void teardown() { MockBukkit.unmock(); }

    @Test void savedChunkComesBackAfterDamage() throws Exception {
        World world = server.getWorld("world");
        var chunk = world.getChunkAt(2, 3);
        chunk.getBlock(1, 5, 1).setType(Material.STONE_BRICKS);
        ChunkSnapshots snaps = new ChunkSnapshots(plugin);
        assertFalse(snaps.has(world, 2, 3));
        var saved = snaps.save(chunk);
        await(saved);
        assertTrue(saved.get(5, java.util.concurrent.TimeUnit.SECONDS));
        assertTrue(snaps.has(world, 2, 3));

        chunk.getBlock(1, 5, 1).setType(Material.AIR); // the damage
        var restored = snaps.restore(world, 2, 3);
        await(restored);
        assertTrue(restored.get(5, java.util.concurrent.TimeUnit.SECONDS));
        assertEquals(Material.STONE_BRICKS, chunk.getBlock(1, 5, 1).getType());

        assertTrue(snaps.delete(world, 2, 3));
        assertFalse(snaps.has(world, 2, 3));
    }

    @Test void restoringWithoutSnapshotReportsFalse() throws Exception {
        var restored = new ChunkSnapshots(plugin).restore(server.getWorld("world"), 9, 9);
        await(restored);
        assertFalse(restored.get(5, java.util.concurrent.TimeUnit.SECONDS));
    }

    @Test void restoreOnlyTheListedBlocksAndNeverEmptyAChest() throws Exception {
        World world = server.getWorld("world");
        var chunk = world.getChunkAt(4, 4);
        chunk.getBlock(1, 5, 1).setType(Material.DIAMOND_ORE);
        chunk.getBlock(2, 5, 2).setType(Material.STONE);
        ChunkSnapshots snaps = new ChunkSnapshots(plugin);
        await(snaps.save(chunk));
        chunk.getBlock(1, 5, 1).setType(Material.AIR);          // broken in the war
        chunk.getBlock(2, 5, 2).setType(Material.AIR);          // broken by the defender himself: not logged
        chunk.getBlock(3, 5, 3).setType(Material.CHEST);        // built during the war, holds items
        ((org.bukkit.block.Chest) chunk.getBlock(3, 5, 3).getState()).getInventory().addItem(new org.bukkit.inventory.ItemStack(Material.DIAMOND, 3));
        var logged = new java.util.HashSet<>(java.util.Set.of(chunk.getBlock(1, 5, 1).getX() + "", ""));
        logged.clear();
        for (int[] p : new int[][] {{1, 5, 1}, {3, 5, 3}}) { var b = chunk.getBlock(p[0], p[1], p[2]); logged.add("world:" + b.getX() + ":" + b.getY() + ":" + b.getZ()); }
        var r = snaps.restore(world, 4, 4, logged);
        await(r);
        assertEquals(Material.DIAMOND_ORE, chunk.getBlock(1, 5, 1).getType(), "the logged break comes back");
        assertEquals(Material.AIR, chunk.getBlock(2, 5, 2).getType(), "an unlogged block is left alone");
        assertEquals(Material.CHEST, chunk.getBlock(3, 5, 3).getType(), "a chest with items is never deleted");
    }
}
