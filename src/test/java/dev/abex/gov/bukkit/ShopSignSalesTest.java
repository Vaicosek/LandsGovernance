package dev.abex.gov.bukkit;

import dev.abex.gov.core.*;
import org.bukkit.Material;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Container;
import org.bukkit.event.HandlerList;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.*;
import org.mockbukkit.mockbukkit.MockBukkit;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ShopSignSalesTest {
    @AfterEach void tearDown() { MockBukkit.unmock(); }

    @Test void moneyTipFiresOnceOnJoinOnlyWithEconomy() throws Exception {
        var server = MockBukkit.mock();
        var player = TestPlayers.add(server);
        GovPlugin plugin = MockBukkit.load(GovPlugin.class);
        var field = GovPlugin.class.getDeclaredField("data");
        field.setAccessible(true);
        GovData data = (GovData) field.get(plugin);
        var event = new org.bukkit.event.player.PlayerJoinEvent(player, (net.kyori.adventure.text.Component) null);
        String key = player.getUniqueId() + "|money";
        while (player.nextMessage() != null) { }

        // Empty shop history takes onJoin's early return, but must not skip the money tip.
        for (int join = 0; join < 2; join++) {
            plugin.shopCommands.onJoin(event);
            assertNull(player.nextMessage());
            assertFalse(data.tipsSeen.contains(key));
        }
        var economy = (net.milkbowl.vault.economy.Economy) java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{net.milkbowl.vault.economy.Economy.class},
                (proxy, method, args) -> { throw new AssertionError("Join must not call economy operations"); });
        server.getServicesManager().register(net.milkbowl.vault.economy.Economy.class, economy, plugin,
                org.bukkit.plugin.ServicePriority.Normal);
        plugin.shopCommands.onJoin(event);
        String message = player.nextMessage();
        assertNotNull(message);
        assertTrue(message.contains("Tip: Money: /bal shows your balance, /pay <player> <amount> sends money, /baltop lists the richest. You earn it by selling to admin shops and other players' shops. City upkeep, the 1% shop fee in cities and realm costs take it out."));
        assertNull(player.nextMessage());
        assertTrue(data.tipsSeen.contains(key));

        plugin.shopCommands.onJoin(event);
        assertNull(player.nextMessage());
        var book = new LandBook(data, GovPlugin.roles(plugin.getConfig()), new ClaimSettings(3, 0));
        var recreated = new ShopCommands(plugin, new ShopService(data, book, VaultEconomy.find()), data);
        recreated.onJoin(event);
        assertNull(player.nextMessage());
    }

    @Test void adminShopTipFiresOnceAcrossChestAndSignClicks() throws Exception {
        var server = MockBukkit.mock();
        var world = server.addSimpleWorld("world");
        var player = TestPlayers.add(server);
        GovPlugin plugin = MockBukkit.load(GovPlugin.class);
        var field = GovPlugin.class.getDeclaredField("data");
        field.setAccessible(true);
        GovData data = (GovData) field.get(plugin);
        var chest = world.getBlockAt(0, 64, 0); chest.setType(Material.CHEST);
        var sign = world.getBlockAt(0, 65, 0); sign.setType(Material.OAK_SIGN);
        Shop shop = new Shop();
        shop.key = ShopCommands.key(chest.getLocation());
        shop.sign = ShopCommands.key(sign.getLocation());
        shop.item = "gold_ingot"; shop.qty = 1; shop.buy = -1; shop.sell = 1;
        data.shops.put(shop.key, shop);
        while (player.nextMessage() != null) { }
        for (var block : List.of(chest, sign)) {
            var event = new PlayerInteractEvent(player, Action.RIGHT_CLICK_BLOCK, null, block,
                    BlockFace.UP, EquipmentSlot.HAND);
            plugin.shopCommands.onInteract(event);
            assertTrue(event.isCancelled());
            int tips = 0;
            String message;
            while ((message = player.nextMessage()) != null)
                if (message.contains("This shop belongs to the server; it never runs out and buys without limit.")) tips++;
            assertEquals(block == chest ? 1 : 0, tips);
        }
        assertTrue(data.tipsSeen.contains(player.getUniqueId() + "|shop-admin"));
        var book = new LandBook(data, GovPlugin.roles(plugin.getConfig()), new ClaimSettings(3, 0));
        var recreated = new ShopCommands(plugin, new ShopService(data, book, null), data);
        recreated.tip(player, "shop-admin", "Should not repeat");
        assertNull(player.nextMessage());
    }

    @Test void leftClickSignPaysSellerMovesItemsAndRecordsSale() throws Exception {
        var server = MockBukkit.mock();
        var world = server.addSimpleWorld("world");
        var owner = TestPlayers.add(server);
        var buyer = TestPlayers.add(server);
        GovPlugin plugin = MockBukkit.load(GovPlugin.class);
        // Reuse the plugin's persisted data, but supply a deterministic economy instead of Vault.
        var field = GovPlugin.class.getDeclaredField("data");
        field.setAccessible(true);
        GovData data = (GovData) field.get(plugin);
        LandBook book = new LandBook(data, GovPlugin.roles(plugin.getConfig()), new ClaimSettings(3, 0));
        Map<UUID, Double> balances = new HashMap<>();
        balances.put(buyer.getUniqueId(), 100.0);
        EconomyPort economy = new EconomyPort() {
            public double balance(UUID id) { return balances.getOrDefault(id, 0.0); }
            public boolean withdraw(UUID id, double amount) {
                if (balance(id) < amount) return false;
                balances.put(id, balance(id) - amount); return true;
            }
            public void deposit(UUID id, double amount) { balances.put(id, balance(id) + amount); }
        };
        ShopService shops = new ShopService(data, book, economy);
        HandlerList.unregisterAll(plugin.shopCommands);
        plugin.shopCommands = new ShopCommands(plugin, shops, data);
        server.getPluginManager().registerEvents(plugin.shopCommands, plugin);
        var chest = world.getBlockAt(0, 64, 0); chest.setType(Material.CHEST);
        var sign = world.getBlockAt(0, 65, 0); sign.setType(Material.OAK_SIGN);
        String key = ShopCommands.key(chest.getLocation());
        assertTrue(shops.create(owner.getUniqueId(), key, new ChunkPos("world", 0, 0), "diamond", 2, 10, 4, false, 0).ok());
        data.shops.get(key).sign = ShopCommands.key(sign.getLocation());
        // MockBukkit doesn't keep a chest's contents between getState() calls, so this checks the left-click
        // sell side, which takes from the player's inventory and only needs room in the (empty) chest.
        balances.put(owner.getUniqueId(), 100.0);
        buyer.getInventory().addItem(new ItemStack(Material.DIAMOND, 2));
        buyer.setSneaking(true);
        plugin.getConfig().set("shops.click-cooldown-ms", 60000);
        var event = new PlayerInteractEvent(buyer, Action.LEFT_CLICK_BLOCK, null, sign, BlockFace.UP, EquipmentSlot.HAND);
        server.getPluginManager().callEvent(event);
        assertTrue(event.isCancelled(), "a non-owner's click never opens the shop");
        assertEquals(104, economy.balance(buyer.getUniqueId()));
        assertEquals(96, economy.balance(owner.getUniqueId()));
        assertEquals(0, Arrays.stream(buyer.getInventory().getStorageContents()).filter(Objects::nonNull)
                .filter(item -> item.getType() == Material.DIAMOND).mapToInt(ItemStack::getAmount).sum());
        assertEquals(1, data.sales.size());
        assertEquals(Sale.Side.SELL, data.sales.getFirst().side());
        assertEquals(buyer.getUniqueId(), data.sales.getFirst().player());
        buyer.getInventory().addItem(new ItemStack(Material.DIAMOND, 2));
        // Holding/retrying left-click, including switching to the chest, cannot repeat the sale.
        for (var target : List.of(sign, chest)) {
            var repeat = new PlayerInteractEvent(buyer, Action.LEFT_CLICK_BLOCK, null, target, BlockFace.UP, EquipmentSlot.HAND);
            server.getPluginManager().callEvent(repeat);
            assertTrue(repeat.isCancelled());
            var breaking = new org.bukkit.event.block.BlockBreakEvent(target, buyer);
            server.getPluginManager().callEvent(breaking);
            assertTrue(breaking.isCancelled());
        }
        assertEquals(1, data.sales.size());
        assertEquals(104, economy.balance(buyer.getUniqueId()));
        assertEquals(2, buyer.getInventory().getItem(0).getAmount());
        var ownerClick = new PlayerInteractEvent(owner, Action.LEFT_CLICK_BLOCK, null, chest, BlockFace.UP, EquipmentSlot.HAND);
        server.getPluginManager().callEvent(ownerClick);
        assertFalse(ownerClick.isCancelled());
        assertEquals(1, data.sales.size());
    }
    @Test void cooldownIsPerPlayerAndRepeatedAttemptsExtendQuietTime() {
        var commands = new ShopCommands(null, null, null);
        var player = UUID.randomUUID();
        var other = UUID.randomUUID();
        assertTrue(commands.allowClick(player, 0, 400));
        assertFalse(commands.allowClick(player, 200, 400));
        assertFalse(commands.allowClick(player, 400, 400));
        assertTrue(commands.allowClick(other, 400, 400));
        assertFalse(commands.allowClick(player, 799, 400));
        assertTrue(commands.allowClick(player, 1199, 400));
        assertTrue(commands.allowClick(player, 1200, 0));
    }
}

