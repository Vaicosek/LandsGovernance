package dev.abex.gov.bukkit;

import dev.abex.gov.core.*;
import org.bukkit.*;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Directional;
import org.bukkit.entity.*;
import org.bukkit.entity.minecart.*;
import org.bukkit.event.block.BlockDispenseEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.vehicle.VehicleDestroyEvent;
import org.bukkit.inventory.*;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.*;
import org.mockbukkit.mockbukkit.*;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import java.lang.reflect.Proxy;
import static org.junit.jupiter.api.Assertions.*;

class CitiesProtectionRegressionTest {
    ServerMock server;
    World world;
    PlayerMock owner, stranger;
    LandBook book;
    ProtectListener listener;
    @BeforeEach void setup() throws Exception {
        server = MockBukkit.mock(); world = server.addSimpleWorld("world");
        owner = TestPlayers.add(server); stranger = TestPlayers.add(server);
        GovPlugin plugin = MockBukkit.load(GovPlugin.class);
        var field = GovPlugin.class.getDeclaredField("book"); field.setAccessible(true);
        book = (LandBook) field.get(plugin);
        assertTrue(book.create(owner.getUniqueId(), "City", new ChunkPos("world", 1, 0), 0).ok());
        listener = new ProtectListener(book, null, null, plugin);
    }
    @AfterEach void teardown() { MockBukkit.unmock(); }
    boolean dispense(Material type, Material item, int x, BlockFace facing) {
        var block = world.getBlockAt(x, 70, 1); block.setType(type);
        var data = (Directional) block.getBlockData(); data.setFacing(facing); block.setBlockData(data);
        var event = new BlockDispenseEvent(block, new ItemStack(item), new Vector());
        server.getPluginManager().callEvent(event);
        return event.isCancelled();
    }
    @Test void dispenserCannotCrossIntoClaimButControlsWork() {
        for (Material liquid : new Material[]{Material.WATER_BUCKET, Material.LAVA_BUCKET}) {
            assertTrue(dispense(Material.DISPENSER, liquid, 15, BlockFace.EAST));
            assertFalse(dispense(Material.DISPENSER, liquid, 20, BlockFace.EAST));
            assertFalse(dispense(Material.DISPENSER, liquid, 2, BlockFace.EAST));
        }
        assertFalse(dispense(Material.DROPPER, Material.WATER_BUCKET, 15, BlockFace.EAST));
    }
    @Test void dispenserRespectsLotAndEstateBorders() {
        assertTrue(book.claim(owner.getUniqueId(), new ChunkPos("world", 2, 0)).ok());
        Land city = book.land("City").orElseThrow();
        city.members.put(stranger.getUniqueId(), book.roles().lowest());
        assertTrue(book.givePlot(owner.getUniqueId(), new ChunkPos("world", 2, 0), stranger.getUniqueId()).ok());
        assertTrue(dispense(Material.DISPENSER, Material.WATER_BUCKET, 31, BlockFace.EAST));
        assertTrue(book.revokePlot(stranger.getUniqueId(), new ChunkPos("world", 2, 0)).ok());
        assertTrue(book.createEstate(owner.getUniqueId(), "Estate", owner.getUniqueId(), new Spot("world", 33, 70, 1, 0, 0), 0).ok());
        assertTrue(dispense(Material.DISPENSER, Material.LAVA_BUCKET, 31, BlockFace.EAST));
    }
    // Proxy the API interface so coverage does not depend on MockBukkit's vehicle implementation.
    Entity vehicle(Class<?> type, int x) {
        return (Entity) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (p, method, args) -> switch (method.getName()) {
            case "getLocation" -> new Location(world, x, 70, 1);
            case "hashCode" -> System.identityHashCode(p);
            case "equals" -> p == args[0];
            case "toString" -> type.getSimpleName();
            default -> throw new UnsupportedOperationException(method.toString());
        });
    }
    @Test void storageVehiclesRequireContainersWithMemberAndWildernessControls() {
        for (Class<?> type : new Class<?>[]{StorageMinecart.class, HopperMinecart.class, ChestBoat.class}) {
            Entity claimed = vehicle(type, 20);
            var denied = new PlayerInteractEntityEvent(stranger, claimed);
            listener.onEntityInteract(denied); assertTrue(denied.isCancelled(), type.getName());
            var allowed = new PlayerInteractEntityEvent(owner, claimed);
            listener.onEntityInteract(allowed); assertFalse(allowed.isCancelled());
            var wild = new PlayerInteractEntityEvent(stranger, vehicle(type, 2));
            listener.onEntityInteract(wild); assertFalse(wild.isCancelled());
            var breaking = new VehicleDestroyEvent((Vehicle) claimed, null, stranger);
            listener.onVehicleBreak(breaking); assertTrue(breaking.isCancelled());
            var inventory = server.createInventory((InventoryHolder) claimed, 27);
            InventoryView view = (InventoryView) Proxy.newProxyInstance(InventoryView.class.getClassLoader(),
                    new Class<?>[]{InventoryView.class}, (p, method, args) -> switch (method.getName()) {
                        case "getPlayer" -> stranger;
                        case "getTopInventory" -> inventory;
                        case "getBottomInventory" -> stranger.getInventory();
                        default -> throw new UnsupportedOperationException(method.toString());
                    });
            var opening = new InventoryOpenEvent(view);
            server.getPluginManager().callEvent(opening); assertTrue(opening.isCancelled());
        }
    }
    @Test void citizenCanOpenStorageVehicle() {
        var citizen = TestPlayers.add(server);
        book.land("City").orElseThrow().members.put(citizen.getUniqueId(), "Citizen");
        var event = new PlayerInteractEntityEvent(citizen, vehicle(StorageMinecart.class, 20));
        listener.onEntityInteract(event); assertFalse(event.isCancelled());
    }
    @Test void ordinaryVehiclesRemainRideable() {
        for (Class<?> type : new Class<?>[]{RideableMinecart.class, Boat.class}) {
            var event = new PlayerInteractEntityEvent(stranger, vehicle(type, 20));
            listener.onEntityInteract(event); assertFalse(event.isCancelled());
        }
    }

    boolean placeChest(Material material, int x, org.bukkit.block.data.type.Chest.Type half,
                       BlockFace facing, PlayerMock player) {
        var block = world.getBlockAt(x,70,1); block.setType(material);
        var data = (org.bukkit.block.data.type.Chest) block.getBlockData();
        data.setType(half); data.setFacing(facing); block.setBlockData(data);
        var event = new org.bukkit.event.block.BlockPlaceEvent(block,block.getState(),block.getRelative(BlockFace.DOWN),
                new ItemStack(material),player,true,EquipmentSlot.HAND);
        listener.onPlace(event); return event.isCancelled();
    }
    @Test void chestMergeChecksOtherHalfWithSingleAndOwnerControls() {
        for (Material material : new Material[]{Material.CHEST,Material.TRAPPED_CHEST}) {
            assertTrue(placeChest(material,15,org.bukkit.block.data.type.Chest.Type.LEFT,BlockFace.NORTH,stranger));
            assertTrue(placeChest(material,32,org.bukkit.block.data.type.Chest.Type.RIGHT,BlockFace.NORTH,stranger));
            assertFalse(placeChest(material,15,org.bukkit.block.data.type.Chest.Type.LEFT,BlockFace.NORTH,owner));
            assertFalse(placeChest(material,15,org.bukkit.block.data.type.Chest.Type.SINGLE,BlockFace.NORTH,stranger));
            assertFalse(placeChest(material,2,org.bukkit.block.data.type.Chest.Type.LEFT,BlockFace.NORTH,stranger));
        }
    }
    @Test void chestCannotMergeAcrossNeighbouringLots() {
        assertTrue(book.claim(owner.getUniqueId(),new ChunkPos("world",2,0)).ok());
        Land city=book.land("City").orElseThrow();city.members.put(stranger.getUniqueId(),book.roles().lowest());
        city.plots.put(new ChunkPos("world",2,0).key(),stranger.getUniqueId());
        assertTrue(placeChest(Material.CHEST,32,org.bukkit.block.data.type.Chest.Type.RIGHT,BlockFace.NORTH,stranger));
        assertFalse(placeChest(Material.CHEST,33,org.bukkit.block.data.type.Chest.Type.LEFT,BlockFace.NORTH,stranger));
    }
    @Test void visitorContainersDoesNotAllowHorseRidingOrDonkeyInventory() {
        book.land("City").orElseThrow().flags.put("visitor-containers",true);
        for(Class<?> type:new Class<?>[]{Horse.class,Donkey.class}) {
            Entity animal=vehicle(type,20);
            var visitor=new PlayerInteractEntityEvent(stranger,animal);
            listener.onEntityInteract(visitor);assertTrue(visitor.isCancelled());
            var own=new PlayerInteractEntityEvent(owner,animal);
            listener.onEntityInteract(own);assertFalse(own.isCancelled());
            var wild=new PlayerInteractEntityEvent(stranger,vehicle(type,2));
            listener.onEntityInteract(wild);assertFalse(wild.isCancelled());
            var inventory=server.createInventory((InventoryHolder)animal,27);
            InventoryView view=(InventoryView)Proxy.newProxyInstance(InventoryView.class.getClassLoader(),new Class<?>[]{InventoryView.class},
                (p,m,a)->switch(m.getName()) {
                    case "getPlayer" -> stranger;
                    case "getTopInventory" -> inventory;
                    case "getBottomInventory" -> stranger.getInventory();
                    default -> throw new UnsupportedOperationException(m.toString());
                });
            var opening=new InventoryOpenEvent(view);listener.onInventoryOpen(opening);assertTrue(opening.isCancelled());
        }
        var storage=new PlayerInteractEntityEvent(stranger,vehicle(StorageMinecart.class,20));
        listener.onEntityInteract(storage);assertFalse(storage.isCancelled());
    }
    Entity arrow(int sourceX) {
        var source=(org.bukkit.projectiles.BlockProjectileSource)Proxy.newProxyInstance(
            org.bukkit.projectiles.BlockProjectileSource.class.getClassLoader(),new Class<?>[]{org.bukkit.projectiles.BlockProjectileSource.class},
            (p,m,a)-> { if(m.getName().equals("getBlock"))return world.getBlockAt(sourceX,70,1);throw new UnsupportedOperationException(m.toString()); });
        return (Entity)Proxy.newProxyInstance(Arrow.class.getClassLoader(),new Class<?>[]{Arrow.class},(p,m,a)->switch(m.getName()) {
            case "getShooter" -> source;
            case "getLocation" -> new Location(world,20,70,1); // Impact point is inside: origin still matters.
            default -> throw new UnsupportedOperationException(m.toString());
        });
    }
    boolean damage(Entity source,Entity target,org.bukkit.event.entity.EntityDamageEvent.DamageCause cause) {
        var damageSource=(org.bukkit.damage.DamageSource)Proxy.newProxyInstance(org.bukkit.damage.DamageSource.class.getClassLoader(),
            new Class<?>[]{org.bukkit.damage.DamageSource.class},(p,m,a)->switch(m.getName()) {
                case "getDirectEntity", "getCausingEntity" -> source;
                default -> null;
            });
        var event=new org.bukkit.event.entity.EntityDamageByEntityEvent(source,target,cause,damageSource,1);
        listener.onDamage(event);listener.onExplosionDamage(event);return event.isCancelled();
    }
    @Test void dispenserDamageUsesOriginAndLeavesHostilesAndPlayersAlone() {
        for(Class<?> type:new Class<?>[]{Cow.class,ArmorStand.class,ItemFrame.class,StorageMinecart.class}) {
            assertTrue(damage(arrow(2),vehicle(type,20),org.bukkit.event.entity.EntityDamageEvent.DamageCause.PROJECTILE));
            assertFalse(damage(arrow(21),vehicle(type,20),org.bukkit.event.entity.EntityDamageEvent.DamageCause.PROJECTILE));
            assertFalse(damage(arrow(2),vehicle(type,3),org.bukkit.event.entity.EntityDamageEvent.DamageCause.PROJECTILE));
        }
        assertFalse(damage(arrow(2),vehicle(Zombie.class,20),org.bukkit.event.entity.EntityDamageEvent.DamageCause.PROJECTILE));
        for(Class<?> type:new Class<?>[]{Zombie.class,Wither.class})
            assertFalse(damage(vehicle(type,2),stranger,org.bukkit.event.entity.EntityDamageEvent.DamageCause.ENTITY_ATTACK));
    }
    @Test void explosionsRespectFlagAndOriginForDamageHangingAndStorageVehicles() {
        Land city=book.land("City").orElseThrow();
        for(boolean enabled:new boolean[]{false,true}) {
            city.flags.put("explosions",enabled);
            for(int sourceX:new int[]{2,21}) {
                Entity tnt=vehicle(TNTPrimed.class,sourceX); boolean blocked=!enabled||sourceX==2;
                for(Class<?> type:new Class<?>[]{ArmorStand.class,ItemFrame.class,StorageMinecart.class})
                    assertEquals(blocked,damage(tnt,vehicle(type,20),org.bukkit.event.entity.EntityDamageEvent.DamageCause.ENTITY_EXPLOSION));
                var hanging=new org.bukkit.event.hanging.HangingBreakByEntityEvent((Hanging)vehicle(ItemFrame.class,20),tnt,null,
                    org.bukkit.event.hanging.HangingBreakEvent.RemoveCause.EXPLOSION);
                listener.onHanging(hanging);listener.onHangingExplosion(hanging);assertEquals(blocked,hanging.isCancelled());
                var cart=new VehicleDestroyEvent((Vehicle)vehicle(StorageMinecart.class,20),null,tnt);
                listener.onVehicleBreak(cart);assertEquals(blocked,cart.isCancelled());
            }
        }
        assertFalse(damage(vehicle(TNTPrimed.class,2),vehicle(ArmorStand.class,3),org.bukkit.event.entity.EntityDamageEvent.DamageCause.ENTITY_EXPLOSION));
    }

}
