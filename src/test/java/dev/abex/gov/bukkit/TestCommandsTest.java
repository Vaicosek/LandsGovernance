package dev.abex.gov.bukkit;

import dev.abex.gov.core.*;
import org.bukkit.*;
import org.bukkit.block.Barrel;
import org.bukkit.event.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.*;
import org.mockbukkit.mockbukkit.*;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class TestCommandsTest {
    ServerMock server; World world; GovPlugin plugin; PlayerMock player;
    @BeforeEach void setup() {
        server=MockBukkit.mock(); world=server.addSimpleWorld("world");
        player=TestPlayers.add(server); plugin=MockBukkit.load(GovPlugin.class);
    }
    @AfterEach void cleanup() { MockBukkit.unmock(); }
    void enable() { plugin.getConfig().set("test.click-command",true); }
    void run(String command) { assertTrue(server.dispatchCommand(server.getConsoleSender(),"c test "+command)); }
    @Test void disabledIsUnknownForConsoleAndOpAndAbsentFromCompletion() {
        assertFalse(plugin.testCommands.enabled()); player.setOp(true);
        for (int i=0;i<100 && player.nextComponentMessage()!=null;i++) {}
        for (int i=0;i<100 && server.getConsoleSender().nextComponentMessage()!=null;i++) {}
        server.dispatchCommand(player,"c test inv "+player.getName());
        assertEquals("Unknown command. Try /c",player.nextMessage());
        run("inv "+player.getName());
        assertEquals("Unknown command. Try /c",server.getConsoleSender().nextMessage());
        var command=plugin.getCommand("c");
        assertFalse(command.tabComplete(player,"c",new String[]{"t"}).contains("test"));
        assertTrue(command.tabComplete(player,"c",new String[]{"test",""}).isEmpty());
    }
    @Test void configRequiresGateForConsoleAndOp() {
        plugin.getConfig().set("hoppers.disabled",true);
        player.setOp(true);
        for (int i=0;i<100 && player.nextComponentMessage()!=null;i++) {}
        for (int i=0;i<100 && server.getConsoleSender().nextComponentMessage()!=null;i++) {}
        run("config hoppers.disabled false");
        assertEquals("Unknown command. Try /c",server.getConsoleSender().nextMessage());
        assertTrue(plugin.getConfig().getBoolean("hoppers.disabled"));
        assertTrue(server.dispatchCommand(player,"c test config hoppers.disabled false"));
        assertEquals("Unknown command. Try /c",player.nextMessage());
        assertTrue(plugin.getConfig().getBoolean("hoppers.disabled"));
    }
    @Test void configChangesOnlyMemoryAndRepliesForConsoleAndOp() throws Exception {
        enable();
        var configFile=plugin.getDataFolder().toPath().resolve("config.yml");
        byte[] before=java.nio.file.Files.readAllBytes(configFile);
        run("config hoppers.disabled false");
        assertFalse(plugin.getConfig().getBoolean("hoppers.disabled"));
        List<String> console=new ArrayList<>();
        for(int i=0;i<100;i++) { String line=server.getConsoleSender().nextMessage(); if(line==null)break; console.add(line); }
        assertTrue(console.stream().anyMatch(l -> l.contains("config hoppers.disabled=false")));
        player.setOp(true);
        for (int i=0;i<100 && player.nextComponentMessage()!=null;i++) {}
        assertTrue(server.dispatchCommand(player,"c test config hoppers.disabled true"));
        assertTrue(plugin.getConfig().getBoolean("hoppers.disabled"));
        assertEquals("hoppers.disabled=true",player.nextMessage());
        assertArrayEquals(before,java.nio.file.Files.readAllBytes(configFile));
    }
    @Test void configRejectsNonOpEvenWithGate() {
        enable(); player.setOp(false);
        plugin.getConfig().set("hoppers.disabled",true);
        for (int i=0;i<100 && player.nextComponentMessage()!=null;i++) {}
        assertTrue(server.dispatchCommand(player,"c test config hoppers.disabled false"));
        assertEquals("Console or op only.",player.nextMessage());
        assertTrue(plugin.getConfig().getBoolean("hoppers.disabled"));
    }
    @Test void configRejectsOtherKeysAndMalformedValuesWithoutChanges() {
        enable(); player.setOp(true);
        var before=new HashMap<>(plugin.getConfig().getValues(true));
        for (String command:List.of("config test.click-command false", "config other.key true",
                "config hoppers.disabled typo", "config",
                "config hoppers.disabled false extra")) {
            for (int i=0;i<100 && player.nextComponentMessage()!=null;i++) {}
            assertTrue(server.dispatchCommand(player,"c test "+command));
            String expected=command.startsWith("config test.") || command.startsWith("config other.")
                    ? "Only hoppers.disabled may be changed."
                    : command.endsWith("typo") ? "Value must be true or false."
                    : "Usage: /c test config hoppers.disabled [true|false]";
            assertEquals(expected,player.nextMessage(),command);
            assertEquals(before,plugin.getConfig().getValues(true),command);
        }
    }
    @Test void enabledStillRequiresOpAndLookClearsOnQuit() throws Exception {
        enable();
        assertFalse(TestCommands.allowed(player));
        assertTrue(TestCommands.allowed(server.getConsoleSender()));
        run("look "+player.getName()+" 3 64 10");
        assertEquals(world.getBlockAt(3,64,10),plugin.testCommands.target(player));
        plugin.testCommands.quit(new PlayerQuitEvent(player,net.kyori.adventure.text.Component.empty(),PlayerQuitEvent.QuitReason.DISCONNECTED));
        var field=TestCommands.class.getDeclaredField("look"); field.setAccessible(true);
        assertTrue(((Map<?,?>)field.get(plugin.testCommands)).isEmpty());
        run("look "+player.getName()+" 3 64 10");
        run("look "+player.getName()+" off");
        assertTrue(((Map<?,?>)field.get(plugin.testCommands)).isEmpty());
    }
    @Test void clickDispatchesRealEventWithHandFaceAndRestoresSneak() {
        enable(); player.teleport(new Location(world,5,64,10));
        var block=world.getBlockAt(3,64,10); block.setType(Material.STONE);
        player.getInventory().setItemInMainHand(new ItemStack(Material.DIAMOND,3));
        List<PlayerInteractEvent> events=new ArrayList<>();
        server.getPluginManager().registerEvents(new Listener() {
            @EventHandler public void clicked(PlayerInteractEvent e) { assertTrue(e.getPlayer().isSneaking()); events.add(e); }
        },plugin);
        run("click "+player.getName()+" 3 64 10 sneak left");
        assertFalse(player.isSneaking()); assertEquals(1,events.size());
        assertEquals(org.bukkit.event.block.Action.LEFT_CLICK_BLOCK,events.getFirst().getAction());
        assertEquals(Material.DIAMOND,events.getFirst().getItem().getType());
        assertEquals(org.bukkit.inventory.EquipmentSlot.HAND,events.getFirst().getHand());
        assertEquals(org.bukkit.block.BlockFace.EAST,events.getFirst().getBlockFace());
    }
    @Test void commandClickBuysFromShopThroughRegisteredListener() throws Exception {
        enable(); var owner=TestPlayers.add(server);
        var field=GovPlugin.class.getDeclaredField("data"); field.setAccessible(true);
        GovData data=(GovData)field.get(plugin);
        Map<UUID,Double> balances=new HashMap<>(); balances.put(player.getUniqueId(),100.0);
        EconomyPort economy=new EconomyPort() {
            public double balance(UUID id) { return balances.getOrDefault(id,0.0); }
            public boolean withdraw(UUID id,double amount) { if(balance(id)<amount)return false; balances.put(id,balance(id)-amount); return true; }
            public void deposit(UUID id,double amount) { balances.put(id,balance(id)+amount); }
        };
        var shops=new ShopService(data,new LandBook(data,GovPlugin.roles(plugin.getConfig()),new ClaimSettings(3,0)),economy);
        HandlerList.unregisterAll(plugin.shopCommands);
        plugin.shopCommands=new ShopCommands(plugin,shops,data);
        server.getPluginManager().registerEvents(plugin.shopCommands,plugin);
        var block=world.getBlockAt(3,64,10); block.setType(Material.BARREL);
        String key=ShopCommands.key(block.getLocation());
        assertTrue(shops.create(owner.getUniqueId(),key,new ChunkPos("world",0,0),"diamond",2,10,4,false,0).ok());
        var stock=plugin.shopCommands.stock(data.shops.get(key),(Barrel)block.getState());
        stock.setItem(53,new ItemStack(Material.DIAMOND,2));
        run("click "+player.getName()+" 3 64 10");
        assertNull(stock.getItem(53)); assertEquals(2,TestCommands.counts(player.getInventory()).get("DIAMOND"));
        assertEquals(90,economy.balance(player.getUniqueId())); assertEquals(10,economy.balance(owner.getUniqueId()));
        assertEquals(1,data.sales.size()); assertEquals(Sale.Side.BUY,data.sales.getFirst().side());
    }
    @Test void asEchoesInfoAndResultsOnlyDuringDispatch() {
        enable(); List<String> messages=new ArrayList<>();
        UUID previous=Msg.testPlayer; var previousEcho=Msg.testEcho;
        Msg.testPlayer=player.getUniqueId(); Msg.testEcho=messages::add;
        try {
            Msg.send(player,Msg.info("info")); Msg.send(player,Msg.of(Result.no("result")));
            Msg.send(TestPlayers.add(server),Msg.info("other"));
            assertEquals(List.of("V Cities info","V Cities result"),messages);
            run("as "+player.getName()+" c shop default buy 10");
            assertEquals(List.of("V Cities info","V Cities result"),messages);
            assertEquals(player.getUniqueId(),Msg.testPlayer);
            assertNotNull(Msg.testEcho);
            List<String> console=new ArrayList<>();
            for(int i=0;i<100;i++) { String line=server.getConsoleSender().nextMessage(); if(line==null)break; console.add(line); }
            assertTrue(console.stream().anyMatch(line -> line.contains("[V Cities test] to "+player.getName()+": V Cities Shop defaults:")));
        } finally { Msg.testPlayer=previous; Msg.testEcho=previousEcho; }
    }
}
