package dev.abex.gov.bukkit;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.event.block.BlockBreakEvent;
import org.junit.jupiter.api.*;
import org.mockbukkit.mockbukkit.*;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** Towny gap 3: explosions in the wild grow back; fire and building settings. */
class WildernessListenerTest {
    ServerMock server; GovPlugin plugin; World world; PlayerMock player;

    @BeforeEach void setup() {
        server = MockBukkit.mock();
        world = server.addSimpleWorld("world");
        player = TestPlayers.add(server);
        plugin = MockBukkit.load(GovPlugin.class);
    }

    @AfterEach void cleanup() { MockBukkit.unmock(); }

    @Test void wildExplosionTakesBlocksWithoutDropsAndPutsThemBack() {
        Block stone = world.getBlockAt(5, 60, 5), dirt = world.getBlockAt(6, 60, 5), tnt = world.getBlockAt(7, 60, 5);
        stone.setType(Material.STONE); dirt.setType(Material.DIRT); tnt.setType(Material.TNT);
        List<Block> list = new ArrayList<>(List.of(stone, dirt, tnt));
        plugin.wilderness.explode(list);
        assertTrue(list.isEmpty(), "no vanilla drops for wild blocks");
        assertEquals(Material.AIR, stone.getType());
        assertEquals(Material.TNT, tnt.getType(), "TNT is left alone");
        assertEquals(2, plugin.wilderness.pendingCount());
        server.getScheduler().performTicks(20L * 60 + 1);
        assertEquals(Material.STONE, stone.getType());
        assertEquals(Material.DIRT, dirt.getType());
        assertEquals(0, plugin.wilderness.pendingCount());
    }

    @Test void cityBlocksAreNotTouched() {
        player.teleport(new Location(world, 40, 61, 40));
        player.performCommand("c create Townx");
        Block inCity = world.getBlockAt(41, 60, 41);
        inCity.setType(Material.STONE);
        List<Block> list = new ArrayList<>(List.of(inCity));
        plugin.wilderness.explode(list);
        assertEquals(1, list.size(), "city blocks stay for the city rules");
    }

    @Test void revertOffAndNoDamage() {
        Block stone = world.getBlockAt(5, 60, 5); stone.setType(Material.STONE);
        plugin.getConfig().set("wilderness.explosion-revert-seconds", 0);
        List<Block> list = new ArrayList<>(List.of(stone));
        plugin.wilderness.explode(list);
        assertEquals(1, list.size(), "0 = vanilla explosions");
        plugin.getConfig().set("wilderness.explosion-revert-seconds", -1);
        plugin.wilderness.explode(list);
        assertTrue(list.isEmpty());
        assertEquals(Material.STONE, stone.getType(), "-1 = nothing breaks");
    }

    @Test void shutdownPutsBlocksBack() {
        Block stone = world.getBlockAt(5, 60, 5); stone.setType(Material.STONE);
        plugin.wilderness.explode(new ArrayList<>(List.of(stone)));
        plugin.wilderness.restoreNow();
        assertEquals(Material.STONE, stone.getType());
    }

    @Test void wildBuildingCanBeSwitchedOff() {
        Block b = world.getBlockAt(5, 60, 5); b.setType(Material.STONE);
        var e = new BlockBreakEvent(b, player);
        plugin.wilderness.onBreak(e);
        assertFalse(e.isCancelled());
        plugin.getConfig().set("wilderness.build", false);
        e = new BlockBreakEvent(b, player);
        plugin.wilderness.onBreak(e);
        assertTrue(e.isCancelled());
    }

    @Test void pistonsCannotMoveTaggedBlocksOrRoadBlocks() {
        Block bed = world.getBlockAt(5, 60, 5), plain = world.getBlockAt(6, 60, 20), road = world.getBlockAt(200, 60, 200);
        bed.setType(Material.RED_BED); plain.setType(Material.STONE); road.setType(Material.STONE);
        plugin.wilderness.guard.tag(dev.abex.gov.core.WildGuard.key("world", 5, 60, 5), UUID.randomUUID(), System.currentTimeMillis());
        assertTrue(plugin.wilderness.pistonBlocked(List.of(bed), org.bukkit.block.BlockFace.EAST), "a tagged bed is not pushed");
        assertTrue(plugin.wilderness.pistonBlocked(List.of(world.getBlockAt(4, 60, 5)), org.bukkit.block.BlockFace.EAST), "nor is the block the piston would crush into it");
        assertFalse(plugin.wilderness.pistonBlocked(List.of(plain), org.bukkit.block.BlockFace.EAST), "an untagged block moves");
        plugin.wilderness.guard.toggleRoad(ProtectListener.chunk(road.getLocation()).key());
        assertTrue(plugin.wilderness.pistonBlocked(List.of(road), org.bukkit.block.BlockFace.NORTH), "a road block is not pushed");
    }
}
