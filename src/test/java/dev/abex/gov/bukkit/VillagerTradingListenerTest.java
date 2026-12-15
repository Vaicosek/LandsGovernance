package dev.abex.gov.bukkit;

import org.bukkit.Material;
import org.bukkit.entity.*;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.inventory.*;
import org.junit.jupiter.api.*;
import org.mockbukkit.mockbukkit.*;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

import java.lang.reflect.Proxy;

import static org.junit.jupiter.api.Assertions.*;

class VillagerTradingListenerTest {
    private ServerMock server;
    private GovPlugin plugin;
    private PlayerMock player;
    private static final String REFUSAL = "Trading with villagers is turned off on this server.";
    private static final String TIP = "Buy and sell with player shops (/c shop) and the admin shops instead.";

    private java.util.List<String> drain() {
        var out = new java.util.ArrayList<String>();
        for (String m = player.nextMessage(); m != null; m = player.nextMessage()) out.add(m);
        return out;
    }

    @BeforeEach void setup() {
        server = MockBukkit.mock();
        server.addSimpleWorld("world");
        player = TestPlayers.add(server);
        plugin = MockBukkit.load(GovPlugin.class);
        org.bukkit.event.HandlerList.unregisterAll(plugin);
        server.getPluginManager().registerEvents(new VillagerTradingListener(plugin), plugin);
        while (player.nextMessage() != null) { }
    }

    @AfterEach void cleanup() { MockBukkit.unmock(); }

    // Only the entity's age is needed; no simulated vanilla trading behavior.
    private Entity entity(Class<? extends Entity> type, boolean adult) {
        return (Entity) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (p, method, args) -> {
                    if (method.getName().equals("isAdult")) return adult;
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    private PlayerInteractEntityEvent interact(Class<? extends Entity> type, EquipmentSlot hand) {
        var event = new PlayerInteractEntityEvent(player, entity(type, true), hand);
        server.getPluginManager().callEvent(event);
        return event;
    }

    private InventoryOpenEvent open(boolean merchant) {
        Inventory inventory = merchant
                ? (MerchantInventory) Proxy.newProxyInstance(MerchantInventory.class.getClassLoader(),
                    new Class<?>[]{MerchantInventory.class}, (p, method, args) -> {
                        throw new UnsupportedOperationException(method.getName());
                    })
                : player.getInventory();
        InventoryView view = (InventoryView) Proxy.newProxyInstance(InventoryView.class.getClassLoader(),
                new Class<?>[]{InventoryView.class}, (p, method, args) -> switch (method.getName()) {
                    case "getTopInventory" -> inventory;
                    case "getPlayer" -> player;
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        var event = new InventoryOpenEvent(view);
        server.getPluginManager().callEvent(event);
        return event;
    }

    @Test void pluginRegistersGuardAndShipsDisabledDefault() {
        GovPlugin loaded = plugin;
        assertTrue(loaded.getConfig().getBoolean("trading.villagers-disabled"));
        assertTrue(java.util.Arrays.stream(PlayerInteractEntityEvent.getHandlerList().getRegisteredListeners())
                .anyMatch(registration -> registration.getPlugin() == loaded
                        && registration.getListener() instanceof VillagerTradingListener));
        assertTrue(java.util.Arrays.stream(InventoryOpenEvent.getHandlerList().getRegisteredListeners())
                .anyMatch(registration -> registration.getPlugin() == loaded
                        && registration.getListener() instanceof VillagerTradingListener));
    }

    @Test void defaultsToDisabledForBothVillagerTypesAndHands() {
        for (var type : java.util.List.of(Villager.class, WanderingTrader.class)) {
            for (var hand : java.util.List.of(EquipmentSlot.HAND, EquipmentSlot.OFF_HAND)) {
                assertTrue(interact(type, hand).isCancelled());
            }
        }
        var msgs = drain();
        assertEquals(4, msgs.stream().filter(m -> m.contains(REFUSAL)).count());
        assertEquals(1, msgs.stream().filter(m -> m.contains(TIP)).count());
    }

    @Test void configAllowsBothTypesAndMerchantInventoriesWhenOff() {
        plugin.getConfig().set("trading.villagers-disabled", false);
        assertFalse(interact(Villager.class, EquipmentSlot.HAND).isCancelled());
        assertFalse(interact(WanderingTrader.class, EquipmentSlot.OFF_HAND).isCancelled());
        assertFalse(open(true).isCancelled());
        assertNull(player.nextMessage());
        plugin.getConfig().set("trading.villagers-disabled", true);
        assertTrue(open(true).isCancelled());
    }

    @Test void merchantInventoryGuardBlocksOtherOpeningRoutesOnly() {
        assertTrue(open(true).isCancelled());
        assertTrue(drain().stream().anyMatch(m -> m.contains(REFUSAL)));
        assertFalse(open(false).isCancelled());
    }

    @Test void tipIsSharedAcrossEventsAndOnlyFiresOncePerPlayer() {
        assertTrue(interact(Villager.class, EquipmentSlot.HAND).isCancelled());
        assertEquals(1, drain().stream().filter(m -> m.contains(TIP)).count());
        assertTrue(open(true).isCancelled());
        assertTrue(drain().stream().noneMatch(m -> m.contains(TIP)));
        assertTrue(interact(WanderingTrader.class, EquipmentSlot.OFF_HAND).isCancelled());
        assertTrue(drain().stream().noneMatch(m -> m.contains(TIP)));
        player = TestPlayers.add(server);
        drain();
        assertTrue(open(true).isCancelled());
        assertEquals(1, drain().stream().filter(m -> m.contains(TIP)).count());
    }

    @Test void namingAndOtherNonTradingInteractionsRemainAllowed() {
        for (var item : java.util.List.of(Material.NAME_TAG, Material.LEAD, Material.VILLAGER_SPAWN_EGG)) {
            player.getInventory().setItemInOffHand(new ItemStack(item));
            assertFalse(interact(Villager.class, EquipmentSlot.OFF_HAND).isCancelled());
            assertFalse(interact(WanderingTrader.class, EquipmentSlot.OFF_HAND).isCancelled());
        }
        player.getInventory().setItemInMainHand(new ItemStack(Material.GOLDEN_APPLE));
        assertFalse(interact(ZombieVillager.class, EquipmentSlot.HAND).isCancelled());
        var baby = new PlayerInteractEntityEvent(player, entity(Villager.class, false), EquipmentSlot.HAND);
        server.getPluginManager().callEvent(baby);
        assertFalse(baby.isCancelled());
        player.setSneaking(true);
        assertFalse(interact(Villager.class, EquipmentSlot.HAND).isCancelled());
        assertNull(player.nextMessage());
    }
}
