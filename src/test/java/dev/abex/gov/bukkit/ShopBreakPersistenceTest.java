package dev.abex.gov.bukkit;

import dev.abex.gov.core.*;
import org.bukkit.Material;
import org.bukkit.event.block.BlockBreakEvent;
import org.junit.jupiter.api.*;
import org.mockbukkit.mockbukkit.MockBukkit;
import static org.junit.jupiter.api.Assertions.*;

class ShopBreakPersistenceTest {
    @AfterEach void tearDown() { MockBukkit.unmock(); }

    @Test void strangerCannotBreakChestOrSignAndOwnerClosureIsDurable() throws Exception {
        var server = MockBukkit.mock();
        var world = server.addSimpleWorld("world");
        var owner = TestPlayers.add(server);
        var stranger = TestPlayers.add(server);
        GovPlugin plugin = MockBukkit.load(GovPlugin.class);
        var field = GovPlugin.class.getDeclaredField("data"); field.setAccessible(true);
        GovData data = (GovData) field.get(plugin);
        LandBook book = new LandBook(data, GovPlugin.roles(plugin.getConfig()), new ClaimSettings(3, 0));
        ShopService shops = new ShopService(data, book, null);
        var chest = world.getBlockAt(3, 64, 10); chest.setType(Material.CHEST);
        var sign = world.getBlockAt(3, 65, 10); sign.setType(Material.OAK_SIGN);
        String key = ShopCommands.key(chest.getLocation());
        assertTrue(shops.create(owner.getUniqueId(), key, new ChunkPos("world", 0, 0), "diamond", 2, 10, 4, false, 0).ok());
        String signKey = ShopCommands.key(sign.getLocation());
        data.shops.get(key).sign = signKey;
        plugin.save();
        JsonStore store = new JsonStore(plugin.getDataFolder().toPath().resolve("data.json"));
        plugin.flushForTests();
        assertTrue(store.load().shops.containsKey(key));
        var inv = ((org.bukkit.block.Container) chest.getState()).getInventory();
        inv.addItem(new org.bukkit.inventory.ItemStack(Material.DIAMOND, 10));
        int stock = java.util.Arrays.stream(inv.getContents()).filter(java.util.Objects::nonNull).mapToInt(i -> i.getAmount()).sum();
        assertEquals(10, stock);

        var breakChest = new BlockBreakEvent(chest, stranger);
        server.getPluginManager().callEvent(breakChest);
        assertTrue(breakChest.isCancelled());
        assertTrue(shops.at(key).isPresent());
        var breakSign = new BlockBreakEvent(sign, stranger);
        server.getPluginManager().callEvent(breakSign);
        assertTrue(breakSign.isCancelled());
        assertTrue(shops.at(key).isPresent());
        assertEquals(signKey, data.shops.get(key).sign);
        assertEquals(stock, countItems(inv), "refused break must not touch stock");

        var ownerBreak = new BlockBreakEvent(chest, owner);
        server.getPluginManager().callEvent(ownerBreak);
        assertFalse(ownerBreak.isCancelled());
        assertTrue(shops.at(key).isEmpty());
        assertEquals(Material.AIR, sign.getType());
        // No dupes: the plugin itself neither spawns drops nor copies stock; the chest keeps exactly what it had.
        assertEquals(0, world.getEntitiesByClass(org.bukkit.entity.Item.class).size(), "plugin must not spawn item drops");
        assertEquals(stock, countItems(inv), "stock must not be copied or removed by the plugin");
        // A repeated owner break of the same spot is harmless (no exception, no second 'shop closed').
        server.getPluginManager().callEvent(new BlockBreakEvent(chest, owner));
        assertTrue(shops.at(key).isEmpty());
        // The next coalesced flush must persist the removal.
        plugin.flushForTests();
        assertFalse(store.load().shops.containsKey(key));
    }

    private static int countItems(org.bukkit.inventory.Inventory inv) {
        return java.util.Arrays.stream(inv.getContents()).filter(java.util.Objects::nonNull).mapToInt(i -> i.getAmount()).sum();
    }
}
