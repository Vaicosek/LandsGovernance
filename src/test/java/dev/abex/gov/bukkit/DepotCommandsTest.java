package dev.abex.gov.bukkit;

import dev.abex.gov.core.*;
import org.bukkit.*;
import org.bukkit.block.*;
import org.bukkit.event.inventory.*;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.inventory.*;
import org.junit.jupiter.api.*;
import org.mockbukkit.mockbukkit.*;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class DepotCommandsTest {
    ServerMock server; World world; GovPlugin plugin; GovData data; DepotCommands commands;
    PlayerMock owner, supplier, other, buyer; Block block; Inventory inventory; Depot depot; ShopService shops;
    Map<UUID,Double> money = new HashMap<>();
    @BeforeEach void setup() throws Exception {
        server=MockBukkit.mock(); world=server.addSimpleWorld("world"); plugin=MockBukkit.load(GovPlugin.class);
        owner=TestPlayers.add(server); supplier=TestPlayers.add(server); other=TestPlayers.add(server); buyer=TestPlayers.add(server);
        var field=GovPlugin.class.getDeclaredField("data"); field.setAccessible(true); data=(GovData)field.get(plugin);
        Land city=new Land(); city.name="City"; city.owner=owner.getUniqueId(); city.members.put(owner.getUniqueId(),"Admin"); city.members.put(supplier.getUniqueId(),"Citizen"); city.members.put(other.getUniqueId(),"Citizen"); city.chunks.add("world:0:0"); data.lands.put("city",city);
        EconomyPort economy=new EconomyPort(){public double balance(UUID id){return money.getOrDefault(id,0.0);} public boolean withdraw(UUID id,double n){if(balance(id)<n)return false;money.put(id,balance(id)-n);return true;}public void deposit(UUID id,double n){money.put(id,balance(id)+n);}};
        shops=new ShopService(data,new LandBook(data,GovPlugin.roles(plugin.getConfig()),new ClaimSettings(3,0)),economy);
        plugin.shopCommands=new ShopCommands(plugin,shops,data); commands=new DepotCommands(plugin,data,shops); plugin.depotCommands=commands;
        world.loadChunk(0,0);
        block=world.getBlockAt(2,64,2); block.setType(Material.BARREL); inventory=((Barrel)block.getState()).getInventory();
        owner.teleport(block.getLocation()); commands.command(owner,new String[]{"shop","depot","create"},block);
        depot=data.depots.values().iterator().next();
        supplier.openInventory(inventory);
    }
    @AfterEach void close(){MockBukkit.unmock();}
    void click(PlayerMock p,int raw,ClickType click,InventoryAction action){commands.click(new InventoryClickEvent(p.getOpenInventory(),InventoryType.SlotType.CONTAINER,raw,click,action));}
    void deposit(ItemStack item){supplier.setItemOnCursor(item); click(supplier,0,ClickType.LEFT,InventoryAction.PLACE_ALL);}
    @Test void depositTakebackMetadataAndForeignSupplierDenial(){
        ItemStack gear=new ItemStack(Material.DIAMOND_SWORD); gear.addUnsafeEnchantment(org.bukkit.enchantments.Enchantment.SHARPNESS,4);
        deposit(gear); assertTrue(depot.matches(DepotCommands.counts(inventory))); assertTrue(inventory.getItem(0).isSimilar(gear));
        other.openInventory(inventory); click(other,0,ClickType.LEFT,InventoryAction.PICKUP_ALL); assertNotNull(inventory.getItem(0)); assertTrue(DepotCommands.empty(other.getItemOnCursor()));
        click(supplier,0,ClickType.LEFT,InventoryAction.PICKUP_ALL); assertTrue(inventory.isEmpty()); assertTrue(depot.entries.isEmpty()); assertTrue(supplier.getItemOnCursor().isSimilar(gear));
    }
    @Test void shiftDepositAndDragAreAttributedAndUnsupportedCollectionIsBlocked(){
        // Use raw view slots: MockBukkit getItem does not mirror its convertSlot mapping.
        supplier.getOpenInventory().setItem(inventory.getSize(),new ItemStack(Material.HONEYCOMB,7));
        var event = new InventoryClickEvent(supplier.getOpenInventory(),InventoryType.SlotType.CONTAINER,inventory.getSize(),ClickType.SHIFT_LEFT,InventoryAction.MOVE_TO_OTHER_INVENTORY);
        assertNotNull(event.getCurrentItem(), "Bottom item in raw view slot");
        assertSame(depot,commands.at(event.getView().getTopInventory()));
        commands.click(event);
        assertEquals(7,depot.entries.getFirst().count()); assertTrue(DepotCommands.empty(supplier.getOpenInventory().getItem(inventory.getSize())));
        supplier.setItemOnCursor(new ItemStack(Material.HONEYCOMB,4));
        commands.drag(new InventoryDragEvent(supplier.getOpenInventory(),null,new ItemStack(Material.HONEYCOMB,4),false,Map.of(1,new ItemStack(Material.HONEYCOMB,2),2,new ItemStack(Material.HONEYCOMB,2))));
        assertEquals(11,depot.owned(supplier.getUniqueId(),DepotCommands.itemKey(new ItemStack(Material.HONEYCOMB))));
        assertTrue(depot.matches(DepotCommands.counts(inventory)));
        var collect=new InventoryClickEvent(supplier.getOpenInventory(),InventoryType.SlotType.CONTAINER,0,ClickType.DOUBLE_CLICK,InventoryAction.COLLECT_TO_CURSOR); commands.click(collect); assertTrue(collect.isCancelled());
    }
    @Test void hoppersBreakAndMismatchCannotBypassLedger(){
        deposit(new ItemStack(Material.HONEYCOMB,3)); Inventory outside=server.createInventory(null,9);
        for(boolean incoming:List.of(true,false)) {var e=new InventoryMoveItemEvent(incoming?outside:inventory,new ItemStack(Material.HONEYCOMB),incoming?inventory:outside,true);commands.hopper(e);assertTrue(e.isCancelled());}
        var breaking=new BlockBreakEvent(block,owner);commands.breaking(breaking);assertTrue(breaking.isCancelled());
        inventory.setItem(0,new ItemStack(Material.HONEYCOMB,2));click(supplier,0,ClickType.LEFT,InventoryAction.PICKUP_ALL);
        assertEquals(2,inventory.getItem(0).getAmount());assertEquals(3,depot.entries.getFirst().count());
        commands.command(owner,new String[]{"shop","depot","remove"},block);assertEquals(1,data.depots.size());
    }
    @Test void saleUsesOwnStockThenDeliversExactEnchantedDepotStackAndPays(){
        ItemStack gear=new ItemStack(Material.DIAMOND_SWORD);gear.addUnsafeEnchantment(org.bukkit.enchantments.Enchantment.SHARPNESS,4);deposit(gear);
        Block shopBlock=world.getBlockAt(4,64,2);shopBlock.setType(Material.BARREL);String key=ShopCommands.key(shopBlock.getLocation());
        assertTrue(shops.create(owner.getUniqueId(),key,new ChunkPos("world",0,0),"DIAMOND_SWORD",2,10,-1,false,0).ok());
        Shop shop=data.shops.get(key);commands.command(owner,new String[]{"shop","depot","link"},shopBlock);assertEquals(depot.key,shop.depot);
        Inventory stock=plugin.shopCommands.stock(shop,(Barrel)shopBlock.getState());stock.setItem(0,new ItemStack(Material.DIAMOND_SWORD));money.put(buyer.getUniqueId(),100.0);
        try {var trade=ShopCommands.class.getDeclaredMethod("trade",org.bukkit.entity.Player.class,Block.class,boolean.class);trade.setAccessible(true);trade.invoke(plugin.shopCommands,buyer,shopBlock,false);}catch(Exception ex){throw new RuntimeException(ex);}
        List<String> messages = new ArrayList<>(); String message; while ((message = buyer.nextMessage()) != null) messages.add(message);
        assertTrue(inventory.isEmpty(), messages.toString());assertTrue(stock.isEmpty());assertTrue(depot.entries.isEmpty());
        assertTrue(Arrays.stream(buyer.getInventory().getStorageContents()).anyMatch(s->s!=null&&s.isSimilar(gear)));
        assertEquals(3.5,money.get(supplier.getUniqueId()));assertEquals(6.5,money.get(owner.getUniqueId()));assertEquals(90,money.get(buyer.getUniqueId()));
    }
    @Test void depotLedgerUsesPluginBackgroundFlush() throws Exception {
        deposit(new ItemStack(Material.HONEYCOMB,9));plugin.flushForTests();
        GovData loaded=new JsonStore(plugin.getDataFolder().toPath().resolve("data.json")).load();
        assertEquals(9,loaded.depots.get(depot.key).entries.getFirst().count());
        assertTrue(loaded.tipsSeen.contains(supplier.getUniqueId()+"|depot-deposit"));
    }
}
