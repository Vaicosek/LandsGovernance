package dev.abex.gov.bukkit;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.junit.jupiter.api.*;
import org.mockbukkit.mockbukkit.*;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

import static org.junit.jupiter.api.Assertions.*;

/** Towny gap 5: the /c menu chest window. */
class CityMenuTest {
    ServerMock server; GovPlugin plugin; PlayerMock player;

    @BeforeEach void setup() {
        server = MockBukkit.mock();
        var world = server.addSimpleWorld("world");
        player = TestPlayers.add(server);
        player.teleport(new Location(world, 8, 61, 8));
        plugin = MockBukkit.load(GovPlugin.class);
    }

    @AfterEach void cleanup() { MockBukkit.unmock(); }

    @Test void withoutACityOffersFounding() {
        Inventory inv = plugin.menu.build(player);
        assertEquals(Material.OAK_SAPLING, inv.getItem(10).getType());
        assertNull(inv.getItem(23), "web map is off by default");
    }

    @Test void menuRunsCommandsAndCannotBeLooted() {
        player.performCommand("c create Menutown");
        player.performCommand("c menu");
        Inventory inv = player.getOpenInventory().getTopInventory();
        assertEquals(Material.BOOK, inv.getItem(10).getType());
        assertEquals(Material.ENDER_PEARL, inv.getItem(11).getType());
        while (player.nextMessage() != null) { }
        var view = player.getOpenInventory();
        var e = new InventoryClickEvent(view, InventoryType.SlotType.CONTAINER, 10, ClickType.LEFT, InventoryAction.PICKUP_ALL);
        plugin.menu.click(e);
        assertTrue(e.isCancelled(), "items can't be taken");
        server.getScheduler().performOneTick();
        String all = "";
        for (String m; (m = player.nextMessage()) != null; ) all += m + "\n";
        assertTrue(all.contains("Menutown"), "the book ran /c info: " + all);
    }
}
