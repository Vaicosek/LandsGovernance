package dev.abex.gov.bukkit;

import org.bukkit.Material;
import org.bukkit.block.Dispenser;
import org.bukkit.block.Dropper;
import org.bukkit.block.Hopper;
import org.bukkit.entity.Item;
import org.bukkit.entity.minecart.HopperMinecart;
import org.bukkit.event.HandlerList;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryPickupItemEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.*;
import org.mockbukkit.mockbukkit.*;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

import java.lang.reflect.Proxy;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class NoHoppersListenerTest {
    private ServerMock server;
    private GovPlugin plugin;
    private PlayerMock player;
    private dev.abex.gov.core.GovData data;
    private static final String MESSAGE = "Hoppers do nothing on this server. Move goods with the city depot (/c shop depot) instead.";

    @BeforeEach void setup() throws Exception {
        server = MockBukkit.mock();
        server.addSimpleWorld("world");
        player = TestPlayers.add(server);
        plugin = MockBukkit.load(GovPlugin.class);
        var field = GovPlugin.class.getDeclaredField("data");
        field.setAccessible(true);
        data = (dev.abex.gov.core.GovData) field.get(plugin);
        while (player.nextMessage() != null) { }
    }

    @AfterEach void cleanup() { MockBukkit.unmock(); }

    private void isolateListener() {
        HandlerList.unregisterAll(plugin);
        server.getPluginManager().registerEvents(new NoHoppersListener(plugin), plugin);
    }

    private <T> T stub(Class<T> type) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (proxy, method, args) -> { throw new UnsupportedOperationException(method.getName()); }));
    }

    private Inventory inventory(InventoryHolder holder) {
        return (Inventory) Proxy.newProxyInstance(Inventory.class.getClassLoader(), new Class<?>[]{Inventory.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("getHolder")) return holder;
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    private InventoryMoveItemEvent move(Inventory source, Inventory destination, boolean push) {
        var event = new InventoryMoveItemEvent(source, new ItemStack(Material.STONE), destination, push);
        server.getPluginManager().callEvent(event);
        return event;
    }

    private InventoryPickupItemEvent pickup(Inventory inventory) {
        var event = new InventoryPickupItemEvent(inventory, stub(Item.class));
        server.getPluginManager().callEvent(event);
        return event;
    }

    private BlockPlaceEvent place(Material material, boolean cancelled, boolean canBuild) {
        var block = player.getWorld().getBlockAt(0, 64, 0);
        var replaced = block.getState();
        block.setType(material);
        var event = new BlockPlaceEvent(block, replaced, block.getRelative(0, -1, 0),
                new ItemStack(material), player, canBuild, org.bukkit.inventory.EquipmentSlot.HAND);
        event.setCancelled(cancelled);
        server.getPluginManager().callEvent(event);
        return event;
    }

    @Test void pluginRegistersAllHandlersAndShipsDisabledDefault() {
        assertTrue(plugin.getConfig().getBoolean("hoppers.disabled"));
        for (var handlers : List.of(InventoryMoveItemEvent.getHandlerList(),
                InventoryPickupItemEvent.getHandlerList(), BlockPlaceEvent.getHandlerList())) {
            assertTrue(java.util.Arrays.stream(handlers.getRegisteredListeners())
                    .anyMatch(registration -> registration.getPlugin() == plugin
                            && registration.getListener() instanceof NoHoppersListener));
        }
    }

    @Test void disabledAndMissingConfigBlockBothHopperKindsInBothDirectionsAndPickup() {
        isolateListener();
        for (boolean missing : List.of(false, true)) {
            if (missing) {
                plugin.getConfig().set("hoppers.disabled", null);
                plugin.getConfig().getDefaults().set("hoppers.disabled", null);
            }
            for (var holder : List.of(stub(Hopper.class), stub(HopperMinecart.class))) {
                var hopper = inventory(holder);
                for (boolean push : List.of(false, true)) {
                    assertTrue(move(hopper, player.getInventory(), push).isCancelled());
                    assertTrue(move(player.getInventory(), hopper, push).isCancelled());
                }
                assertTrue(pickup(hopper).isCancelled());
            }
        }
    }

    @Test void falseAllowsMovesAndPickupsForBothHopperKinds() {
        isolateListener();
        plugin.getConfig().set("hoppers.disabled", false);
        for (var holder : List.of(stub(Hopper.class), stub(HopperMinecart.class))) {
            var hopper = inventory(holder);
            for (boolean push : List.of(false, true)) {
                assertFalse(move(hopper, player.getInventory(), push).isCancelled());
                assertFalse(move(player.getInventory(), hopper, push).isCancelled());
            }
            assertFalse(pickup(hopper).isCancelled());
        }
    }

    @Test void nonHopperInventoriesRemainUntouched() {
        isolateListener();
        for (var inventory : List.of(inventory(stub(Dropper.class)), inventory(stub(Dispenser.class)),
                player.getInventory(), inventory(null))) {
            assertFalse(move(inventory, player.getInventory(), true).isCancelled());
            assertFalse(move(player.getInventory(), inventory, false).isCancelled());
            assertFalse(pickup(inventory).isCancelled());
        }
    }

    @Test void allowedPlacementTipsOncePerPlayerAndRecordsExistingTutorialKey() {
        isolateListener();
        assertFalse(place(Material.HOPPER, false, true).isCancelled());
        assertTrue(player.nextMessage().contains(MESSAGE));
        assertTrue(data.tipsSeen.contains(player.getUniqueId() + "|hoppers-disabled"));
        assertFalse(place(Material.HOPPER, false, true).isCancelled());
        assertNull(player.nextMessage());
        player = TestPlayers.add(server);
        while (player.nextMessage() != null) { }
        assertFalse(place(Material.HOPPER, false, true).isCancelled());
        assertTrue(player.nextMessage().contains(MESSAGE));
        assertNull(player.nextMessage());
    }

    @Test void disabledRuleOtherBlocksAndDeniedPlacementsDoNotConsumeTip() {
        isolateListener();
        plugin.getConfig().set("hoppers.disabled", false);
        assertFalse(place(Material.HOPPER, false, true).isCancelled());
        plugin.getConfig().set("hoppers.disabled", true);
        assertFalse(place(Material.DROPPER, false, true).isCancelled());
        assertTrue(place(Material.HOPPER, true, true).isCancelled());
        place(Material.HOPPER, false, false);
        assertNull(player.nextMessage());
        assertFalse(data.tipsSeen.contains(player.getUniqueId() + "|hoppers-disabled"));
        place(Material.HOPPER, false, true);
        assertTrue(player.nextMessage().contains(MESSAGE));
    }
}
