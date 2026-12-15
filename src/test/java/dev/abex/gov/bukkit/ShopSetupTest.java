package dev.abex.gov.bukkit;

import dev.abex.gov.core.*;
import org.bukkit.*;
import org.bukkit.block.*;
import org.bukkit.entity.Player;
import org.bukkit.event.block.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.*;
import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.*;
import org.mockbukkit.mockbukkit.*;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import java.lang.reflect.Proxy;
import static org.junit.jupiter.api.Assertions.*;

class ShopSetupTest {
    ServerMock server; World world; PlayerMock owner, stranger;
    GovPlugin plugin; GovData data; ShopCommands commands;
    @BeforeEach void setup() throws Exception {
        server = MockBukkit.mock(); world = server.addSimpleWorld("world");
        owner = TestPlayers.add(server); stranger = TestPlayers.add(server); plugin = MockBukkit.load(GovPlugin.class);
        var field = GovPlugin.class.getDeclaredField("data"); field.setAccessible(true);
        data = (GovData) field.get(plugin); commands = plugin.shopCommands;
    }
    @AfterEach void cleanup() { MockBukkit.unmock(); }
    private final java.util.Map<String,Boolean> waxed = new java.util.HashMap<>();
    // MockBukkit lacks sign waxing. Emulate only that property; all other sign/block behavior delegates.
    Block supported(Block block) {
        return (Block) Proxy.newProxyInstance(Block.class.getClassLoader(),new Class<?>[]{Block.class},(p,m,a) -> {
            try {
                Object result=m.invoke(block,a);
                if (m.getName().equals("getRelative")) return supported((Block)result);
                if (m.getName().equals("getState") && result instanceof Sign sign) {
                    String key=ShopCommands.key(block.getLocation());
                    return Proxy.newProxyInstance(Sign.class.getClassLoader(),new Class<?>[]{Sign.class},(sp,sm,sa) -> {
                        if(sm.getName().equals("setWaxed")) { waxed.put(key,(Boolean)sa[0]); return null; }
                        if(sm.getName().equals("isWaxed")) return waxed.getOrDefault(key,false);
                        try { return sm.invoke(sign,sa); }
                        catch(java.lang.reflect.InvocationTargetException ex) { throw ex.getCause(); }
                    });
                }
                return result;
            } catch(java.lang.reflect.InvocationTargetException ex) { throw ex.getCause(); }
        });
    }
    Block chest(int x) { Block b = world.getBlockAt(x, 64, 10); b.setType(Material.CHEST); return supported(b); }
    Player looking(PlayerMock player, Block block) {
        return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (p,m,a) -> {
                    if (m.getName().equals("getTargetBlockExact")) return block;
                    if (m.getName().equals("getFacing")) return BlockFace.NORTH;
                    try { return m.invoke(player,a); }
                    catch (java.lang.reflect.InvocationTargetException ex) { throw ex.getCause(); }
                });
    }
    void command(Player p, String... args) { assertTrue(commands.command(p, "shop", args)); }
    Shop shop(Block b) { return data.shops.get(ShopCommands.key(b.getLocation())); }
    PlayerInteractEvent click(PlayerMock p, Block b) {
        var e = new PlayerInteractEvent(looking(p,b), Action.RIGHT_CLICK_BLOCK, p.getInventory().getItemInMainHand(), b, BlockFace.UP, EquipmentSlot.HAND);
        server.getPluginManager().callEvent(e); return e;
    }
    SignChangeEvent sign(Block chest, String... text) {
        Block sign = chest.getRelative(BlockFace.UP); sign.setType(Material.OAK_SIGN);
        owner.getInventory().setItemInMainHand(new ItemStack(Material.DIAMOND));
        var place = new BlockPlaceEvent(sign, sign.getState(), chest, new ItemStack(Material.OAK_SIGN), owner, true, EquipmentSlot.OFF_HAND);
        server.getPluginManager().callEvent(place);
        owner.getInventory().setItemInMainHand(new ItemStack(Material.EMERALD));
        Component[] lines = java.util.Arrays.stream(text).map(Component::text).toArray(Component[]::new);
        var event = new SignChangeEvent(sign, owner, new java.util.ArrayList<>(java.util.List.of(lines)), org.bukkit.block.sign.Side.FRONT);
        server.getPluginManager().callEvent(event); return event;
    }
    @Test void adminCreationRequiresStaffAndEnabledEmptyChest() {
        Block b=chest(3); owner.getInventory().setItemInMainHand(new ItemStack(Material.GOLD_INGOT));
        owner.addAttachment(plugin,"cities.admin",false);
        command(looking(owner,b),"shop","create","5","20","15","admin"); assertNull(shop(b));
        owner.addAttachment(plugin,"cities.admin",true);
        plugin.getConfig().set("admin-shops.enabled",false);
        command(looking(owner,b),"shop","create","5","20","15","admin"); assertNull(shop(b));
        plugin.getConfig().set("admin-shops.enabled",true);
        ((Chest)b.getState()).getInventory().addItem(new ItemStack(Material.STONE));
        command(looking(owner,b),"shop","create","5","20","15","admin"); assertNull(shop(b));
        ((Chest)b.getState()).getInventory().clear();
        command(looking(owner,b),"shop","create","5","20","15","admin"); assertTrue(shop(b).admin());
        stranger.addAttachment(plugin,"cities.admin",false);
        var broken=new BlockBreakEvent(b,stranger); commands.onBreak(broken); assertTrue(broken.isCancelled());
        plugin.bypass.add(owner.getUniqueId());
        Inventory physical=((Chest)b.getState()).getInventory();
        // MockBukkit reports block inventories at spawn; supply the real chest location.
        Inventory located=(Inventory)Proxy.newProxyInstance(Inventory.class.getClassLoader(),new Class<?>[]{Inventory.class},
                (proxy,method,args) -> method.getName().equals("getLocation") ? b.getLocation() : method.invoke(physical,args));
        var opened=new org.bukkit.event.inventory.InventoryOpenEvent(owner.getOpenInventory()) {
            @Override public Inventory getInventory() { return located; }
        };
        commands.onOpen(opened); assertTrue(opened.isCancelled());
        command(looking(stranger,b),"shop","remove"); assertNotNull(shop(b));
        command(looking(owner,b),"shop","remove"); assertNull(shop(b)); assertEquals(Material.CHEST,b.getType());
    }

    @Test void adminTradesMoveItemsWithoutChangingStock() throws Exception {
        var field=GovPlugin.class.getDeclaredField("book"); field.setAccessible(true);
        var balances=new java.util.HashMap<java.util.UUID,Double>(); balances.put(stranger.getUniqueId(),100.0);
        EconomyPort economy=new EconomyPort() {
            public double balance(java.util.UUID id) { assertEquals(stranger.getUniqueId(),id); return balances.get(id); }
            public boolean withdraw(java.util.UUID id,double amount) { balances.put(id,balance(id)-amount); return true; }
            public void deposit(java.util.UUID id,double amount) { balances.put(id,balance(id)+amount); }
        };
        commands=new ShopCommands(plugin,new ShopService(data,(LandBook)field.get(plugin),economy),data);
        owner.addAttachment(plugin,"cities.admin",true);
        owner.getInventory().setItemInMainHand(new ItemStack(Material.GOLD_INGOT));
        for(Material type:new Material[]{Material.CHEST,Material.BARREL}) {
            Block b=chest(type==Material.CHEST?3:6); b.setType(type);
            command(looking(owner,b),"shop","create","5","20","15","admin");
            stranger.getInventory().clear(); stranger.getInventory().addItem(new ItemStack(Material.GOLD_INGOT,10));
            double before=balances.get(stranger.getUniqueId());
            command(looking(stranger,b),"shop","sell"); command(looking(stranger,b),"shop","sell");
            assertEquals(before+30,balances.get(stranger.getUniqueId()));
            assertFalse(stranger.getInventory().contains(Material.GOLD_INGOT));
            command(looking(stranger,b),"shop","buy"); command(looking(stranger,b),"shop","buy");
            assertEquals(before-10,balances.get(stranger.getUniqueId()));
            assertEquals(10,stranger.getInventory().getItem(0).getAmount());
            assertTrue(((Container)b.getState()).getInventory().isEmpty()); assertNull(shop(b).barrelStorage);
            plugin.flushForTests();
            assertTrue(new JsonStore(plugin.getDataFolder().toPath().resolve("data.json")).load().shops.get(shop(b).key).admin());
        }
    }

    @Test void handwrittenSignUsesDefaultsAndRewritesExistingSignAndSaves() throws Exception {
        command(owner, "shop", "default", "qty", "3", "buy", "10", "sell", "4");
        Block b = chest(3); var e = sign(b, "[shop]", "", "", "");
        Shop s = shop(b); assertNotNull(s); assertEquals(3, s.qty); assertEquals("diamond", s.item);
        assertEquals(Component.text("3 diamond"), e.line(1));
        assertEquals(ShopCommands.key(e.getBlock().getLocation()), s.sign);
        assertTrue(((Sign)e.getBlock().getState()).isWaxed());
        plugin.flushForTests();
        var loaded = new JsonStore(plugin.getDataFolder().toPath().resolve("data.json")).load();
        assertEquals(s.sign, loaded.shops.get(s.key).sign);
        assertEquals(new ShopDefaults(3,10,4), loaded.shopDefaults.get(owner.getUniqueId()));
        for (String tip : new String[]{"shop-sign", "shop-defaults", "shop-copy"})
            assertTrue(loaded.tipsSeen.contains(owner.getUniqueId()+"|"+tip));
    }
    @Test void malformedSignIsLeftAloneAndBothOffCannotCreate() {
        Block a = chest(3); var malformed = sign(a, "[shop]", "3", "10:", "");
        assertNull(shop(a)); assertEquals(Component.text("10:"), malformed.line(2));
        assertFalse(((Sign)malformed.getBlock().getState()).isWaxed());
        Block b = chest(6); sign(b, "[shop]", "", "", ""); assertNull(shop(b));
        Block c = chest(9); sign(c, "[shop city]", "1", "10:4", ""); assertNull(shop(c));
    }
    @Test void commandOmissionsCopyHandAndFirstStackAndLogout() throws Exception {
        command(owner,"shop","default","qty","5","buy","10");
        owner.getInventory().setItemInMainHand(new ItemStack(Material.DIAMOND));
        Block source = chest(3); command(looking(owner,source),"shop","create");
        assertEquals(5, shop(source).qty); assertEquals(-1, shop(source).sell);
        command(looking(owner,source),"shop","copy");
        Block target = chest(6); owner.getInventory().setItemInMainHand(new ItemStack(Material.EMERALD));
        assertTrue(click(owner,target).isCancelled()); assertEquals("emerald",shop(target).item);
        assertEquals(5,shop(target).qty); assertEquals(10,shop(target).buy); assertEquals(-1,shop(target).sell);
        Block stocked = chest(9); ((Chest)stocked.getState()).getInventory().setItem(4,new ItemStack(Material.BREAD,17));
        owner.getInventory().setItemInMainHand(new ItemStack(Material.AIR)); click(owner,stocked);
        assertEquals("bread",shop(stocked).item); assertEquals(17,((Chest)stocked.getState()).getInventory().getItem(4).getAmount());
        Block empty = chest(12); click(owner,empty); assertNull(shop(empty));
        command(owner,"shop","copy","off"); owner.getInventory().setItemInMainHand(new ItemStack(Material.STONE));
        assertFalse(click(owner,empty).isCancelled()); assertNull(shop(empty));
        command(looking(owner,source),"shop","copy");
        commands.onQuit(new PlayerQuitEvent(owner,Component.empty(), PlayerQuitEvent.QuitReason.DISCONNECTED));
        click(owner,empty); assertNull(shop(empty));
        plugin.flushForTests();
        assertNotNull(new JsonStore(plugin.getDataFolder().toPath().resolve("data.json")).load().shops.get(shop(target).key));
    }
    @Test void cityCopyKeepsFlagAndRechecksDestinationRights() throws Exception {
        var field = GovPlugin.class.getDeclaredField("book"); field.setAccessible(true);
        LandBook book = (LandBook) field.get(plugin);
        assertTrue(book.create(owner.getUniqueId(), "Market", new Spot("world",1,64,1,0,0),0).ok());
        command(owner,"shop","default","buy","10","sell","4");
        Block source=chest(3); sign(source,"[shop city]","7","","");
        assertEquals("Market",shop(source).city);
        command(looking(owner,source),"shop","copy");
        Block target=chest(6); click(owner,target); assertEquals("Market",shop(target).city); assertEquals(7,shop(target).qty);
        Block wild=chest(40); click(owner,wild); assertNull(shop(wild));
        Block denied=chest(9); stranger.getInventory().setItemInMainHand(new ItemStack(Material.STONE));
        command(looking(stranger,denied),"shop","create","1","10","4"); assertNull(shop(denied));
    }
    @Test void wallSignOnBarrelAndInvalidSignCanBeCorrected() {
        Block barrel = chest(3); barrel.setType(Material.BARREL);
        var invalid = sign(barrel,"[shop]","1","bad","");
        var corrected = new SignChangeEvent(invalid.getBlock(),owner,new java.util.ArrayList<>(java.util.List.of(Component.text("[shop]"),Component.text("1"),Component.text("10:-"),Component.empty())),org.bukkit.block.sign.Side.FRONT);
        server.getPluginManager().callEvent(corrected);
        assertNotNull(shop(barrel)); assertEquals(54,shop(barrel).barrelStorage.length);
        Block other=chest(6); Block wall=other.getRelative(BlockFace.NORTH); wall.setType(Material.OAK_WALL_SIGN);
        var facing=(org.bukkit.block.data.type.WallSign)wall.getBlockData(); facing.setFacing(BlockFace.NORTH); wall.setBlockData(facing);
        assertEquals(other.getLocation(),ShopCommands.attachedChest(wall).getLocation());
    }
    @Test void invalidDefaultUpdateIsAtomicAndPlayerSpecific() {
        command(owner,"shop","default","buy","10");
        command(owner,"shop","default","qty","5","sell","NaN");
        assertEquals(new ShopDefaults(1,10,-1),data.shopDefaults.get(owner.getUniqueId()));
        command(stranger,"shop","default");
        assertEquals(ShopDefaults.INITIAL,data.shopDefaults.get(stranger.getUniqueId()));
    }
    @Test void copyRejectsStrangersOffhandAndDeniedInteraction() {
        command(owner,"shop","default","buy","10");
        owner.getInventory().setItemInMainHand(new ItemStack(Material.DIAMOND));
        Block source=chest(3), target=chest(6); command(looking(owner,source),"shop","create");
        command(looking(stranger,source),"shop","copy");
        stranger.getInventory().setItemInMainHand(new ItemStack(Material.DIAMOND)); click(stranger,target); assertNull(shop(target));
        command(looking(owner,source),"shop","copy");
        var denied = new PlayerInteractEvent(owner,Action.RIGHT_CLICK_BLOCK,null,target,BlockFace.UP,EquipmentSlot.HAND);
        denied.setCancelled(true); commands.onCopyInteract(denied); assertNull(shop(target));
        var offhand = new PlayerInteractEvent(owner,Action.RIGHT_CLICK_BLOCK,null,target,BlockFace.UP,EquipmentSlot.OFF_HAND);
        commands.onCopyInteract(offhand); assertNull(shop(target));
        click(owner,source); assertEquals(1,data.shops.size());
    }

    @Test void adjacentChestCannotMergeWithAnotherPlayersShop() {
        Block existing=chest(10);Shop shop=new Shop();shop.key=ShopCommands.key(existing.getLocation());shop.owner=owner.getUniqueId();
        data.shops.put(shop.key,shop);
        for(Material material:new Material[]{Material.CHEST,Material.TRAPPED_CHEST}) {
            Block placed=world.getBlockAt(11,64,10);placed.setType(material);
            var event=new BlockPlaceEvent(placed,placed.getState(),existing,new ItemStack(material),stranger,true,EquipmentSlot.HAND);
            commands.onPlace(event);assertTrue(event.isCancelled());
            Block distant=world.getBlockAt(20,64,10);distant.setType(material);
            var control=new BlockPlaceEvent(distant,distant.getState(),distant.getRelative(BlockFace.DOWN),new ItemStack(material),stranger,true,EquipmentSlot.HAND);
            commands.onPlace(control);assertFalse(control.isCancelled());
        }
    }

}
