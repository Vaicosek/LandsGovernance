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

class TradeCommandsTest {
    ServerMock server; World world; GovPlugin plugin; GovData data; TradeCommands trade; PlayerMock player;
    Block lectern, dropoff;
    final Map<UUID, Double> balances = new HashMap<>();
    final EconomyPort economy = new EconomyPort() {
        public double balance(UUID who) { return balances.getOrDefault(who, 0.0); }
        public boolean withdraw(UUID who, double amount) { if (balance(who) < amount) return false; balances.put(who, balance(who) - amount); return true; }
        public void deposit(UUID who, double amount) { balances.put(who, balance(who) + amount); }
    };

    String messages(PlayerMock p) { StringBuilder sb = new StringBuilder(); String m; while ((m = p.nextMessage()) != null) sb.append(m).append('|'); return sb.toString(); }

    @BeforeEach void setup() throws Exception {
        server = MockBukkit.mock(); world = server.addSimpleWorld("world"); plugin = MockBukkit.load(GovPlugin.class);
        var field = GovPlugin.class.getDeclaredField("data"); field.setAccessible(true); data = (GovData) field.get(plugin);
        trade = new TradeCommands(plugin, data, economy); plugin.tradeCommands = trade;
        player = TestPlayers.add(server); player.setOp(true);
        world.loadChunk(0, 0);
        lectern = world.getBlockAt(1, 64, 1); lectern.setType(Material.LECTERN);
        dropoff = world.getBlockAt(3, 64, 1); dropoff.setType(Material.BARREL);
        player.teleport(lectern.getLocation().clone().add(0, 1, 0));
        // one fixed template so amounts are known
        trade.contracts.templates.clear();
        Contracts.Template t = new Contracts.Template(); t.id = "grain"; t.customer = "Miller"; t.minutes = 10; t.penalty = 0.5;
        t.items.add(new Contracts.Item("WHEAT", 10, 10, 1.5));
        trade.contracts.templates.put("grain", t);
        assertTrue(trade.contracts.createPoint("mill", ShopCommands.key(lectern.getLocation())).ok());
        assertTrue(trade.contracts.createDropoff("drop", ShopCommands.key(dropoff.getLocation())).ok());
        trade.contracts.restock(data.tradePoints.get("mill"), System.currentTimeMillis());
        messages(player);
    }
    @AfterEach void close() { MockBukkit.unmock(); }

    @Test void templatesShipInTheJar() {
        TradeCommands fresh = new TradeCommands(plugin, data, economy);
        assertTrue(fresh.contracts.templates.size() >= 3, "contracts.yml starter templates load");
    }

    @Test void breakingTheLecternCancelsItsOffer() {
        assertNotNull(data.tradePoints.get("mill").offer, "the point starts with an offer");
        trade.lecternBroken(new org.bukkit.event.block.BlockBreakEvent(lectern, player));
        assertNull(data.tradePoints.get("mill").offer, "no offer survives the lectern");
        lectern.setType(Material.AIR);
        trade.command(player, new String[]{"trade", "accept", "mill"});
        assertEquals(0, data.orders.size(), "nothing can be accepted at a broken lectern");
    }

    @Test void offerAcceptDeliverPaysOnce() {
        trade.showOffer(player, data.tradePoints.get("mill"));
        String shown = messages(player);
        assertTrue(shown.contains("10 wheat") && shown.contains("15.00"), shown);
        trade.command(player, new String[]{"trade", "accept", "mill"});
        assertEquals(1, data.orders.size());
        assertNull(data.tradePoints.get("mill").offer, "the offer is taken");

        trade.deliver(player, dropoff);
        assertEquals(0.0, economy.balance(player.getUniqueId()), "nothing paid without the goods");
        assertTrue(messages(player).contains("Still missing"));

        player.getInventory().addItem(new ItemStack(Material.WHEAT, 12));
        trade.deliver(player, dropoff);
        assertEquals(15.0, economy.balance(player.getUniqueId()), 1e-9);
        assertTrue(data.orders.isEmpty());
        assertTrue(player.getInventory().containsAtLeast(new ItemStack(Material.WHEAT), 2));
        assertFalse(player.getInventory().containsAtLeast(new ItemStack(Material.WHEAT), 3), "exactly 10 taken");
        trade.deliver(player, dropoff);
        assertEquals(15.0, economy.balance(player.getUniqueId()), 1e-9, "a second click pays nothing");
    }

    @Test void secondOrderAtTheSamePointIsRefusedAndFarAwayAcceptIsRefused() {
        player.teleport(new Location(world, 100, 64, 100));
        trade.command(player, new String[]{"trade", "accept", "mill"});
        assertTrue(data.orders.isEmpty());
        player.teleport(lectern.getLocation().clone().add(0, 1, 0));
        trade.command(player, new String[]{"trade", "accept", "mill"});
        trade.contracts.restock(data.tradePoints.get("mill"), System.currentTimeMillis());
        trade.command(player, new String[]{"trade", "accept", "mill"});
        assertEquals(1, data.orders.size());
    }

    @Test void expiryTakesPenaltyCappedAtBalance() {
        trade.command(player, new String[]{"trade", "accept", "mill"});
        balances.put(player.getUniqueId(), 3.0);
        data.orders.get(0).deadline = System.currentTimeMillis() - 1;
        trade.tick();
        assertTrue(data.orders.isEmpty());
        assertEquals(0.0, economy.balance(player.getUniqueId()), 1e-9, "penalty 7.50 capped at the 3.00 balance");
        assertTrue(messages(player).contains("ran out of time"));
    }

    @Test void openOrderSurvivesRestart() throws Exception {
        trade.command(player, new String[]{"trade", "accept", "mill"});
        String json = new com.google.gson.Gson().toJson(data);
        GovData back = new com.google.gson.Gson().fromJson(json, GovData.class);
        assertEquals(1, back.orders.size());
        assertEquals(10, back.orders.get(0).items.get("WHEAT"));
        assertEquals("mill", back.tradePoints.keySet().iterator().next());
        assertEquals(1, back.dropoffs.size());
    }

    @Test void tipsFireOnce() {
        trade.showOffer(player, data.tradePoints.get("mill"));
        trade.showOffer(player, data.tradePoints.get("mill"));
        assertEquals(1, messages(player).split("This lectern is a trade point", -1).length - 1);
        trade.command(player, new String[]{"trade", "accept", "mill"});
        assertTrue(messages(player).contains("Contract taken"));
        player.getInventory().addItem(new ItemStack(Material.WHEAT, 10));
        trade.deliver(player, dropoff);
        assertTrue(messages(player).contains("Contract done"));
        assertTrue(data.tipsSeen.contains(player.getUniqueId() + "|trade-done"));
    }

    @Test void aLecternOrChestIsRegisteredOnceAndRemovingAPointDropsItsOrders() {
        assertFalse(trade.contracts.createPoint("mill2", ShopCommands.key(lectern.getLocation())).ok());
        assertFalse(trade.contracts.createDropoff("drop2", ShopCommands.key(dropoff.getLocation())).ok());
        trade.command(player, new String[]{"trade", "accept", "mill"});
        assertTrue(trade.contracts.removePoint("mill").ok());
        assertTrue(data.orders.isEmpty());
    }
}
