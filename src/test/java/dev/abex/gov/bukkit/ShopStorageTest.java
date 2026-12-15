package dev.abex.gov.bukkit;

import dev.abex.gov.core.*;
import org.bukkit.Material;
import org.bukkit.block.*;
import org.bukkit.entity.Item;
import org.bukkit.event.*;
import org.bukkit.event.block.*;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.inventory.*;
import org.junit.jupiter.api.*;
import org.mockbukkit.mockbukkit.*;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import java.lang.reflect.Proxy;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ShopStorageTest {
    ServerMock server;
    org.bukkit.World world;
    PlayerMock owner, stranger;
    GovPlugin plugin;
    GovData data;
    ShopService shops;
    ShopCommands commands;

    @BeforeEach void setup() throws Exception {
        server = MockBukkit.mock(); world = server.addSimpleWorld("world");
        owner = TestPlayers.add(server); stranger = TestPlayers.add(server);
        plugin = MockBukkit.load(GovPlugin.class);
        var field = GovPlugin.class.getDeclaredField("data"); field.setAccessible(true);
        data = (GovData) field.get(plugin);
        shops = new ShopService(data, new LandBook(data, GovPlugin.roles(plugin.getConfig()), new ClaimSettings(3, 0)), null);
        commands = plugin.shopCommands;
    }
    @AfterEach void cleanup() { MockBukkit.unmock(); }

    Shop create(Block block) {
        String key = ShopCommands.key(block.getLocation());
        assertTrue(shops.create(owner.getUniqueId(), key, new ChunkPos("world", 0, 0), "diamond", 2, 10, 4, false, 0).ok());
        return data.shops.get(key);
    }
    Block barrel() { Block block = world.getBlockAt(3, 64, 10); block.setType(Material.BARREL); return block; }
    int dropped() { return world.getEntities().stream().filter(e -> e instanceof Item)
            .mapToInt(e -> ((Item)e).getItemStack().getAmount()).sum(); }

    @Test void barrelMigratesMetadataAndAll54SlotsSurviveJsonReload() throws Exception {
        Block block = barrel(); Barrel barrel = (Barrel) block.getState();
        ItemStack named = new ItemStack(Material.DIAMOND, 7);
        var meta = named.getItemMeta(); meta.displayName(net.kyori.adventure.text.Component.text("Keepsake")); named.setItemMeta(meta);
        barrel.getInventory().setItem(26, named);
        Shop shop = create(block);
        Inventory stock = commands.stock(shop, barrel);
        assertEquals(54, stock.getSize()); assertTrue(barrel.getInventory().isEmpty());
        assertEquals(named, stock.getItem(26));
        stock.setItem(53, new ItemStack(Material.EMERALD, 31));
        assertSame(stock, commands.stock(shop, barrel));
        plugin.save();
        plugin.flushForTests();
        GovData loaded = new JsonStore(plugin.getDataFolder().toPath().resolve("data.json")).load();
        Shop restored = loaded.shops.get(shop.key);
        ShopCommands restarted = new ShopCommands(plugin, shops, loaded);
        Inventory reopened = restarted.stock(restored, barrel);
        assertEquals(named, reopened.getItem(26));
        assertEquals(31, reopened.getItem(53).getAmount());
        assertEquals(Material.EMERALD, reopened.getItem(53).getType());
    }

    @Test void removalReturns27SlotsAndDropsOverflowAndClosesViewers() {
        Block block = barrel(); Shop shop = create(block);
        Inventory stock = commands.stock(shop, (Barrel) block.getState());
        for (int i = 0; i < 54; i++) stock.setItem(i, new ItemStack(Material.DIAMOND, 64));
        owner.openInventory(stock);
        commands.releaseBarrel(shop, block, false);
        assertTrue(stock.getViewers().isEmpty()); assertTrue(stock.isEmpty());
        assertEquals(27 * 64, Arrays.stream(((Barrel)block.getState()).getInventory().getContents())
                .filter(Objects::nonNull).mapToInt(ItemStack::getAmount).sum());
        assertEquals(27 * 64, dropped());
        assertNull(shop.barrelStorage);
    }

    @Test void lateCancelledBreakKeepsRecordAndStockThenFinalBreakDropsExactlyOnce() {
        Block block = barrel(); Shop shop = create(block);
        Inventory stock = commands.stock(shop, (Barrel)block.getState());
        stock.setItem(53, new ItemStack(Material.DIAMOND, 19));
        Listener canceller = new Listener() {
            @EventHandler(priority = EventPriority.HIGHEST) public void cancel(BlockBreakEvent e) { e.setCancelled(true); }
        };
        server.getPluginManager().registerEvents(canceller, plugin);
        server.getPluginManager().callEvent(new BlockBreakEvent(block, owner));
        assertSame(shop, data.shops.get(shop.key)); assertEquals(19, stock.getItem(53).getAmount()); assertEquals(0, dropped());
        HandlerList.unregisterAll(canceller);
        server.getPluginManager().callEvent(new BlockBreakEvent(block, owner));
        assertFalse(data.shops.containsKey(shop.key)); assertEquals(19, dropped());
        server.getPluginManager().callEvent(new BlockBreakEvent(block, owner));
        assertEquals(19, dropped());
    }

    private void assertHopperBothWays(Inventory inventory, boolean cancelled) {
        Inventory other = server.createInventory(null, 9);
        for (boolean outgoing : List.of(true, false)) {
            var event = new InventoryMoveItemEvent(outgoing ? inventory : other,
                    new ItemStack(Material.DIAMOND), outgoing ? other : inventory, true);
            commands.onHopper(event);
            assertEquals(cancelled, event.isCancelled());
        }
    }

    // MockBukkit reports every block inventory at the world spawn; a real server reports the block.
    private Inventory located(Inventory inventory, Block block) {
        return proxy(Inventory.class, (p,m,a) -> m.getName().equals("getLocation") ? block.getLocation() : m.invoke(inventory,a));
    }

    @Test void singleChestShopBlocksHoppersBothWaysIncludingNullLocationFallback() {
        Block block = world.getBlockAt(3, 64, 10); block.setType(Material.CHEST); create(block);
        Inventory inventory = located(((Chest) block.getState()).getInventory(), block);
        assertHopperBothWays(inventory, true);
        Inventory unlocated = proxy(Inventory.class, (p,m,a) ->
                m.getName().equals("getLocation") ? null : m.invoke(inventory,a));
        assertHopperBothWays(unlocated, true);
    }

    @Test void distantChestSkipsHolderAndAdjacentPlainChestStillAllowsHoppers() {
        Block shop = barrel(); create(shop);
        Block far = world.getBlockAt(100, 64, 100); far.setType(Material.CHEST);
        Inventory inventory = ((Chest) far.getState()).getInventory();
        Inventory counted = proxy(Inventory.class, (p,m,a) -> {
            if (m.getName().equals("getHolder")) fail("Distant chest must not read its holder");
            return m.invoke(inventory,a);
        });
        assertHopperBothWays(counted, false);
        for (BlockFace face : List.of(BlockFace.EAST, BlockFace.WEST, BlockFace.NORTH, BlockFace.SOUTH)) {
            Block adjacent = shop.getRelative(face); adjacent.setType(Material.CHEST);
            assertHopperBothWays(((Chest) adjacent.getState()).getInventory(), false);
        }
    }

    @Test void doubleChestInventoriesFindEitherStoredHalfOnBothAxesAndNegativeCoordinates() {
        // MockBukkit does not join chests; supply the holder and locations of the combined inventory.
        for (boolean alongX : List.of(true, false)) {
            Block first = world.getBlockAt(-2, 64, -2); first.setType(Material.CHEST);
            Block second = first.getRelative(alongX ? BlockFace.EAST : BlockFace.SOUTH);
            second.setType(Material.CHEST);
            Inventory left = ((Chest) first.getState()).getInventory();
            Inventory right = ((Chest) second.getState()).getInventory();
            DoubleChestInventory pair = proxy(DoubleChestInventory.class, (p,m,a) -> switch (m.getName()) {
                case "getLeftSide" -> left;
                case "getRightSide" -> right;
                default -> throw new UnsupportedOperationException(m.getName());
            });
            DoubleChest holder = new DoubleChest(pair);
            var midpoint = first.getLocation().add(alongX ? 0.5 : 0, 0, alongX ? 0 : 0.5);
            for (Block keyed : List.of(first, second)) {
                Shop shop = create(keyed);
                for (var location : List.of(first.getLocation(), second.getLocation(), midpoint)) {
                    Inventory inventory = proxy(Inventory.class, (p,m,a) -> switch (m.getName()) {
                        case "getHolder" -> holder;
                        case "getLocation" -> location;
                        default -> throw new UnsupportedOperationException(m.getName());
                    });
                    assertHopperBothWays(inventory, true);
                }
                data.shops.remove(shop.key);
            }
        }
    }

    @Test void barrelBlocksHoppersBothWaysAndPistons() {
        Block block = barrel(); create(block);
        Inventory physical = located(((Barrel)block.getState()).getInventory(), block);
        Inventory other = server.createInventory(null, 9);
        for (boolean outgoing : List.of(true, false)) {
            var move = new InventoryMoveItemEvent(outgoing ? physical : other, new ItemStack(Material.DIAMOND), outgoing ? other : physical, true);
            commands.onHopper(move); assertTrue(move.isCancelled());
        }
        var extend = new BlockPistonExtendEvent(world.getBlockAt(2,64,10), List.of(block), BlockFace.EAST);
        commands.onPiston(extend); assertTrue(extend.isCancelled());
        var retract = new BlockPistonRetractEvent(world.getBlockAt(2,64,10), List.of(block), BlockFace.WEST);
        commands.onPiston(retract); assertTrue(retract.isCancelled());
    }

    @Test void barrelOwnerOpens54SlotsAndTradingUsesExtraSlots() throws Exception {
        Map<UUID, Double> balances = new HashMap<>();
        balances.put(owner.getUniqueId(), 100.0); balances.put(stranger.getUniqueId(), 100.0);
        EconomyPort economy = new EconomyPort() {
            public double balance(UUID id) { return balances.getOrDefault(id, 0.0); }
            public boolean withdraw(UUID id, double amount) {
                if (balance(id) < amount) return false;
                balances.put(id, balance(id) - amount); return true;
            }
            public void deposit(UUID id, double amount) { balances.put(id, balance(id) + amount); }
        };
        shops = new ShopService(data, new LandBook(data, GovPlugin.roles(plugin.getConfig()), new ClaimSettings(3,0)), economy);
        HandlerList.unregisterAll(commands);
        commands = new ShopCommands(plugin, shops, data); plugin.shopCommands = commands;
        server.getPluginManager().registerEvents(commands, plugin);
        Block block = barrel(); Shop shop = create(block);
        Inventory stock = commands.stock(shop, (Barrel)block.getState());
        stock.setItem(53, new ItemStack(Material.DIAMOND, 2));
        var open = new org.bukkit.event.player.PlayerInteractEvent(owner, Action.RIGHT_CLICK_BLOCK, null, block, BlockFace.UP, EquipmentSlot.HAND);
        commands.onInteract(open);
        assertTrue(open.isCancelled()); assertSame(stock, owner.getOpenInventory().getTopInventory());
        assertTrue(data.tipsSeen.contains(owner.getUniqueId() + "|shop-storage"));
        var buy = new org.bukkit.event.player.PlayerInteractEvent(stranger, Action.RIGHT_CLICK_BLOCK, null, block, BlockFace.UP, EquipmentSlot.HAND);
        commands.onInteract(buy);
        assertTrue(buy.isCancelled()); assertNull(stock.getItem(53));
        assertEquals(90.0, economy.balance(stranger.getUniqueId()));
        assertEquals(2, stranger.getInventory().getItem(0).getAmount());
        for (int i = 0; i < 53; i++) stock.setItem(i, new ItemStack(Material.STONE,64));
        plugin.getConfig().set("shops.click-cooldown-ms", 0);
        var sell = new org.bukkit.event.player.PlayerInteractEvent(stranger, Action.LEFT_CLICK_BLOCK, null, block, BlockFace.UP, EquipmentSlot.HAND);
        commands.onInteract(sell);
        assertEquals(2, stock.getItem(53).getAmount());
        assertEquals(94.0, economy.balance(stranger.getUniqueId()));
        assertEquals(2, data.sales.size());
        plugin.flushForTests();
        assertNotNull(new JsonStore(plugin.getDataFolder().toPath().resolve("data.json")).load().shops.get(shop.key).barrelStorage[53]);
    }

    @Test void explosionsKeepShopContainersAndOrdinaryBlocksRemainBreakable() {
        Block block = barrel(); Shop shop = create(block);
        Block ordinary = world.getBlockAt(5,64,10); ordinary.setType(Material.STONE);
        var event = new org.bukkit.event.entity.EntityExplodeEvent(null, block.getLocation(), new ArrayList<>(List.of(block,ordinary)), 1, org.bukkit.ExplosionResult.DESTROY);
        commands.onExplode(event);
        assertEquals(List.of(ordinary), event.blockList()); assertSame(shop,data.shops.get(shop.key));
    }

    // MockBukkit does not join chest inventories. Proxy only the pair wiring; delegate other block behavior.
    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler);
    }
    @Test void eitherDoubleChestHalfUsesFixedKeyAndHasBreakHopperPistonProtection() {
        Block[] blocks = new Block[2]; Chest[] states = new Chest[2];
        Inventory[] halves = new Inventory[2];
        DoubleChestInventory pair = proxy(DoubleChestInventory.class, (p,m,a) -> switch(m.getName()) {
            case "getLeftSide" -> halves[0]; case "getRightSide" -> halves[1];
            default -> throw new UnsupportedOperationException(m.getName());
        });
        DoubleChest holder = new DoubleChest(pair);
        for (int i = 0; i < 2; i++) {
            final int index = i;
            Block real = world.getBlockAt(4 - i,64,10); real.setType(Material.CHEST);
            Chest realState = (Chest)real.getState();
            Inventory combined = proxy(Inventory.class, (p,m,a) -> m.getName().equals("getHolder") ? holder : m.invoke(realState.getInventory(),a));
            states[i] = proxy(Chest.class, (p,m,a) -> switch(m.getName()) {
                case "getInventory" -> combined; case "getBlock" -> blocks[index]; default -> m.invoke(realState,a);
            });
            blocks[i] = proxy(Block.class, (p,m,a) -> m.getName().equals("getState") ? states[index] : m.invoke(real,a));
            halves[i] = proxy(Inventory.class, (p,m,a) -> switch(m.getName()) {
                case "getHolder" -> states[index]; case "getLocation" -> real.getLocation(); default -> m.invoke(realState.getInventory(),a);
            });
        }
        Shop shop = create(blocks[1]);
        for (int i = 0; i < 2; i++) {
            assertSame(blocks[1], ShopCommands.canonical(blocks[i]));
            var broken = new BlockBreakEvent(blocks[i], stranger); commands.onBreak(broken); assertTrue(broken.isCancelled());
            assertHopperBothWays(halves[i], true);
            var piston = new BlockPistonExtendEvent(world.getBlockAt(2,64,10), List.of(blocks[i]), BlockFace.EAST);
            commands.onPiston(piston); assertTrue(piston.isCancelled());
        }
        commands.onBreakFinal(new BlockBreakEvent(blocks[0], owner));
        assertFalse(data.shops.containsKey(shop.key));
    }
}
