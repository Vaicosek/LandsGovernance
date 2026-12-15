package dev.abex.gov.bukkit;

import dev.abex.gov.core.*;
import org.bukkit.*;
import org.bukkit.block.*;
import org.bukkit.inventory.*;
import org.junit.jupiter.api.*;
import org.mockbukkit.mockbukkit.*;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class SorterCommandsTest {
    ServerMock server; World world; GovPlugin plugin; GovData data; SorterCommands sorters; PlayerMock owner, outsider;
    Block input, target, overflow, other;

    Block chest(int x, Material type) { Block b = world.getBlockAt(x, 64, 2); b.setType(type); return b; }
    Inventory inv(Block b) { return ((Container) b.getState()).getInventory(); }
    String messages(PlayerMock p) { StringBuilder sb = new StringBuilder(); String m; while ((m = p.nextMessage()) != null) sb.append(m).append('|'); return sb.toString(); }

    @BeforeEach void setup() throws Exception {
        server = MockBukkit.mock(); world = server.addSimpleWorld("world"); plugin = MockBukkit.load(GovPlugin.class);
        owner = TestPlayers.add(server); outsider = TestPlayers.add(server);
        var field = GovPlugin.class.getDeclaredField("data"); field.setAccessible(true); data = (GovData) field.get(plugin);
        Land city = new Land(); city.name = "City"; city.owner = owner.getUniqueId(); city.members.put(owner.getUniqueId(), "Admin"); city.chunks.add("world:0:0"); data.lands.put("city", city);
        sorters = new SorterCommands(plugin, data); plugin.sorterCommands = sorters;
        world.loadChunk(0, 0);
        input = chest(1, Material.BARREL); target = chest(3, Material.BARREL); overflow = chest(5, Material.BARREL); other = chest(7, Material.BARREL);
        owner.teleport(input.getLocation());
    }
    @AfterEach void close() { MockBukkit.unmock(); }

    void build() {
        sorters.command(owner, new String[]{"sorter", "create"}, input);
        sorters.command(owner, new String[]{"sorter", "target"}, target);
        sorters.command(owner, new String[]{"sorter", "overflow"}, overflow);
    }

    @Test void itemsGoToTheChestThatAlreadyHoldsThemElseOverflow() {
        build();
        assertEquals(1, data.sorters.size());
        inv(target).addItem(new ItemStack(Material.COBBLESTONE, 1));
        inv(input).addItem(new ItemStack(Material.COBBLESTONE, 10), new ItemStack(Material.DIAMOND, 3));
        sorters.tick(); sorters.tick();
        assertTrue(inv(input).isEmpty());
        assertTrue(inv(target).containsAtLeast(new ItemStack(Material.COBBLESTONE), 11));
        assertTrue(inv(overflow).containsAtLeast(new ItemStack(Material.DIAMOND), 3));
    }

    @Test void fullOverflowBlocksAndTellsTheOwnerOnce() {
        build();
        Inventory full = inv(overflow);
        for (int i = 0; i < full.getSize(); i++) full.setItem(i, new ItemStack(Material.STONE, 64));
        inv(input).addItem(new ItemStack(Material.DIAMOND, 3));
        messages(owner);
        sorters.tick(); sorters.tick();
        assertTrue(data.sorters.values().iterator().next().blocked);
        assertTrue(inv(input).containsAtLeast(new ItemStack(Material.DIAMOND), 3), "nothing is lost");
        assertEquals(1, messages(owner).split("stuck", -1).length - 1);
    }

    @Test void onlyCityMembersInsideTheirCityCanCreateAndChestsCannotBeReused() {
        outsider.teleport(input.getLocation());
        sorters.command(outsider, new String[]{"sorter", "create"}, input);
        assertTrue(data.sorters.isEmpty());
        build();
        sorters.command(owner, new String[]{"sorter", "create"}, target);
        assertEquals(1, data.sorters.size(), "a target chest cannot start another sorter");
        sorters.command(owner, new String[]{"sorter", "remove"}, input);
        assertTrue(data.sorters.isEmpty());
    }

    @Test void firstUseShowsTheTutorialTipOnce() throws Exception {
        plugin.shopCommands = new ShopCommands(plugin, new ShopService(data, new LandBook(data, GovPlugin.roles(plugin.getConfig()), new ClaimSettings(3, 0)),
                new EconomyPort() { public double balance(UUID id) { return 0; } public boolean withdraw(UUID id, double n) { return false; } public void deposit(UUID id, double n) { } }), data);
        messages(owner);
        sorters.command(owner, new String[]{"sorter", "create"}, input);
        assertTrue(messages(owner).contains("Tip: Sorter"));
        sorters.command(owner, new String[]{"sorter", "remove"}, input);
        messages(owner);
        sorters.command(owner, new String[]{"sorter", "create"}, input);
        assertFalse(messages(owner).contains("Tip: Sorter"));
    }
}
