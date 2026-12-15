package dev.abex.gov.bukkit;

import org.bukkit.Material;
import org.bukkit.damage.DamageSource;
import org.bukkit.entity.*;
import org.bukkit.event.Event;
import org.bukkit.event.block.Action;
import org.bukkit.block.BlockFace;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.entity.*;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffectType;
import org.junit.jupiter.api.*;
import org.mockbukkit.mockbukkit.*;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ClosedSourcesListenerTest {
    private static final List<String> RULES = List.of("zombified-piglin-drops", "piglin-barter",
            "zombie-iron-drops", "golem-drops", "villager-breed", "villager-cure", "villager-spawn", "hostile-mobs");
    private ServerMock server;
    private GovPlugin plugin;
    private PlayerMock player;

    @BeforeEach void setup() {
        server = MockBukkit.mock();
        server.addSimpleWorld("world");
        player = TestPlayers.add(server);
        plugin = MockBukkit.load(GovPlugin.class);
        org.bukkit.event.HandlerList.unregisterAll(plugin);
        server.getPluginManager().registerEvents(new ClosedSourcesListener(plugin), plugin);
        while (player.nextMessage() != null) { }
    }

    @AfterEach void cleanup() { MockBukkit.unmock(); }

    // MockBukkit dispatches real events; entity proxies supply only the state the guards inspect.
    private <T extends Entity> T entity(Class<T> api, EntityType type, boolean weak) {
        return api.cast(Proxy.newProxyInstance(api.getClassLoader(), new Class<?>[]{api},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getType" -> type;
                    case "getLocation" -> player.getLocation();
                    case "getKiller" -> null;
                    case "hasPotionEffect" -> weak && args[0].equals(PotionEffectType.WEAKNESS);
                    case "toString" -> type.name();
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> throw new UnsupportedOperationException(method.getName());
                }));
    }

    private LivingEntity entity(EntityType type) {
        return entity(LivingEntity.class, type, false);
    }

    private <T extends Event> T fire(T event) {
        server.getPluginManager().callEvent(event);
        return event;
    }

    // Null tests the fallback for old configs; true and false test explicit overrides.
    private void configure(String rule, Boolean enabled) {
        for (String other : RULES) plugin.getConfig().set("closed-sources." + other, false);
        plugin.getConfig().set("closed-sources." + rule, enabled);
    }

    private EntityDeathEvent death(EntityType type, Material... materials) {
        DamageSource source = (DamageSource) Proxy.newProxyInstance(DamageSource.class.getClassLoader(),
                new Class<?>[]{DamageSource.class}, (proxy, method, args) -> {
                    throw new UnsupportedOperationException(method.getName());
                });
        var drops = new ArrayList<ItemStack>();
        for (Material material : materials) drops.add(new ItemStack(material, 2));
        return fire(new EntityDeathEvent(entity(type), source, drops, 7));
    }

    private void assertDrops(EntityDeathEvent event, Material... expected) {
        assertEquals(Arrays.stream(expected).map(m -> new ItemStack(m, 2)).toList(), event.getDrops());
        assertEquals(7, event.getDroppedExp());
    }

    @Test void pluginRegistersAllHandlersAndShipsEnabledDefaults() {
        GovPlugin loaded = plugin;
        for (String rule : RULES) assertTrue(loaded.getConfig().getBoolean("closed-sources." + rule), rule);
        for (var handlers : List.of(EntityDeathEvent.getHandlerList(), PiglinBarterEvent.getHandlerList(),
                EntityBreedEvent.getHandlerList(), EntityTransformEvent.getHandlerList(),
                PlayerInteractEntityEvent.getHandlerList(), PlayerInteractEvent.getHandlerList(),
                CreatureSpawnEvent.getHandlerList())) {
            assertTrue(Arrays.stream(handlers.getRegisteredListeners()).anyMatch(registration ->
                    registration.getPlugin() == loaded
                            && registration.getListener() instanceof ClosedSourcesListener));
        }
        assertTrue(loaded.getConfig().getBoolean("trading.villagers-disabled"));
    }

    private CreatureSpawnEvent spawn(EntityType type, CreatureSpawnEvent.SpawnReason reason) {
        var api = type.getEntityClass().asSubclass(LivingEntity.class);
        return fire(new CreatureSpawnEvent(entity(api, type, false), reason));
    }

    @Test void hostileSpawnsDefaultOnAndCanBeDisabledForEverySpawnReason() {
        // Concrete API interfaces ensure coverage beyond Monster (e.g. Slime and Hoglin).
        var hostiles = List.of(EntityType.ZOMBIE, EntityType.SKELETON, EntityType.CREEPER,
                EntityType.SPIDER, EntityType.SLIME, EntityType.PHANTOM, EntityType.GHAST,
                EntityType.SHULKER, EntityType.HOGLIN, EntityType.ZOGLIN, EntityType.MAGMA_CUBE,
                EntityType.WARDEN, EntityType.ENDERMAN, EntityType.ZOMBIFIED_PIGLIN,
                EntityType.PIGLIN, EntityType.PIGLIN_BRUTE, EntityType.GUARDIAN,
                EntityType.ELDER_GUARDIAN, EntityType.DROWNED, EntityType.ZOMBIE_VILLAGER,
                EntityType.PILLAGER, EntityType.RAVAGER, EntityType.VEX, EntityType.BLAZE);
        for (Boolean enabled : Arrays.asList(null, true, false)) {
            configure("hostile-mobs", enabled);
            for (EntityType type : hostiles) {
                // Includes NATURAL, SPAWNER, PORTAL, SPAWNER_EGG and all conversion/build reasons.
                for (var reason : CreatureSpawnEvent.SpawnReason.values()) {
                    boolean blocked = !Boolean.FALSE.equals(enabled)
                            && reason != CreatureSpawnEvent.SpawnReason.COMMAND
                            && reason != CreatureSpawnEvent.SpawnReason.CUSTOM;
                    assertEquals(blocked, spawn(type, reason).isCancelled(),
                            type + " / " + reason + " / enabled=" + enabled);
                }
            }
        }
    }

    @Test void villagerSpawnsDefaultOnAndCanBeDisabledForEverySpawnReason() {
        for (Boolean enabled : Arrays.asList(null, true, false)) {
            configure("villager-spawn", enabled);
            for (EntityType type : List.of(EntityType.VILLAGER, EntityType.WANDERING_TRADER,
                    EntityType.TRADER_LLAMA)) {
                for (var reason : CreatureSpawnEvent.SpawnReason.values()) {
                    boolean blocked = !Boolean.FALSE.equals(enabled)
                            && reason != CreatureSpawnEvent.SpawnReason.CUSTOM
                            && reason != CreatureSpawnEvent.SpawnReason.COMMAND;
                    assertEquals(blocked, spawn(type, reason).isCancelled(),
                            type + " / " + reason + " / enabled=" + enabled);
                    assertNull(player.nextMessage(), "Unattributed spawns must not tip witnesses");
                }
            }
            for (EntityType type : List.of(EntityType.LLAMA, EntityType.COW, EntityType.IRON_GOLEM,
                    EntityType.ZOMBIE_VILLAGER)) {
                for (var reason : CreatureSpawnEvent.SpawnReason.values())
                    assertFalse(spawn(type, reason).isCancelled(), type + " / " + reason);
            }
        }
    }

    @Test void bothSpawnRulesPreserveStaffExceptions() {
        for (EntityType type : List.of(EntityType.VILLAGER, EntityType.WANDERING_TRADER,
                EntityType.TRADER_LLAMA, EntityType.ZOMBIE)) {
            assertTrue(spawn(type, CreatureSpawnEvent.SpawnReason.NATURAL).isCancelled());
            assertFalse(spawn(type, CreatureSpawnEvent.SpawnReason.CUSTOM).isCancelled());
            assertFalse(spawn(type, CreatureSpawnEvent.SpawnReason.COMMAND).isCancelled());
        }
    }

    @Test void villagerSpawnRuleAlsoBlocksConversionWithCureRuleDisabled() {
        for (Boolean enabled : Arrays.asList(null, true, false)) {
            configure("villager-spawn", enabled);
            for (var reason : EntityTransformEvent.TransformReason.values()) {
                assertEquals(!Boolean.FALSE.equals(enabled), transform(EntityType.ZOMBIE_VILLAGER,
                        EntityType.VILLAGER, reason).isCancelled(), reason.name());
                assertFalse(transform(EntityType.VILLAGER, EntityType.ZOMBIE_VILLAGER, reason).isCancelled());
                assertFalse(transform(EntityType.ZOMBIE, EntityType.DROWNED, reason).isCancelled());
            }
        }
    }

    private PlayerInteractEvent egg(Material material, EquipmentSlot hand, Action action) {
        var event = new PlayerInteractEvent(player, action, new ItemStack(material),
                action == Action.RIGHT_CLICK_BLOCK ? player.getWorld().getBlockAt(0, 64, 0) : null,
                BlockFace.UP, hand);
        // Model vanilla permitting the item, even when air has no block interaction.
        event.setUseItemInHand(Event.Result.DEFAULT);
        return event;
    }

    @Test void spawnEggsBlockedForBothHandsAndTargetsWithDefaultOnAndOff() {
        for (Boolean enabled : Arrays.asList(null, true, false)) {
            configure("villager-spawn", enabled);
            for (Material material : List.of(Material.VILLAGER_SPAWN_EGG,
                    Material.WANDERING_TRADER_SPAWN_EGG, Material.TRADER_LLAMA_SPAWN_EGG,
                    Material.LLAMA_SPAWN_EGG, Material.COW_SPAWN_EGG)) {
                boolean blocked = !Boolean.FALSE.equals(enabled)
                        && material != Material.LLAMA_SPAWN_EGG && material != Material.COW_SPAWN_EGG;
                for (EquipmentSlot hand : List.of(EquipmentSlot.HAND, EquipmentSlot.OFF_HAND)) {
                    for (Action action : List.of(Action.RIGHT_CLICK_BLOCK, Action.RIGHT_CLICK_AIR)) {
                        assertEquals(blocked, fire(egg(material, hand, action)).useItemInHand() == Event.Result.DENY,
                                material + " / " + hand + " / " + action + " / enabled=" + enabled);
                    }
                    player.getInventory().setItem(hand, new ItemStack(material));
                    assertEquals(blocked, fire(new PlayerInteractEntityEvent(player,
                            entity(EntityType.VILLAGER), hand)).isCancelled());
                }
            }
        }
    }

    @Test void eggTipOnlyReachesActorOnceAcrossInteractions() {
        var witness = TestPlayers.add(server);
        witness.teleport(player.getLocation());
        while (witness.nextMessage() != null) { }
        fire(egg(Material.VILLAGER_SPAWN_EGG, EquipmentSlot.HAND, Action.RIGHT_CLICK_BLOCK));
        assertTrue(player.nextMessage().contains("Villagers can't be spawned on this server."));
        assertNull(player.nextMessage());
        fire(egg(Material.WANDERING_TRADER_SPAWN_EGG, EquipmentSlot.OFF_HAND, Action.RIGHT_CLICK_AIR));
        player.getInventory().setItemInMainHand(new ItemStack(Material.TRADER_LLAMA_SPAWN_EGG));
        fire(new PlayerInteractEntityEvent(player, entity(EntityType.TRADER_LLAMA), EquipmentSlot.HAND));
        assertNull(player.nextMessage());
        assertNull(witness.nextMessage());
        player = witness;
        fire(egg(Material.TRADER_LLAMA_SPAWN_EGG, EquipmentSlot.HAND, Action.RIGHT_CLICK_BLOCK));
        assertTrue(player.nextMessage().contains("Villagers can't be spawned on this server."));
        assertNull(player.nextMessage());
    }

    @Test void unrelatedDeniedAndDisabledEggInteractionsDoNotTip() {
        fire(egg(Material.COW_SPAWN_EGG, EquipmentSlot.HAND, Action.RIGHT_CLICK_BLOCK));
        fire(egg(Material.VILLAGER_SPAWN_EGG, EquipmentSlot.HAND, Action.LEFT_CLICK_AIR));
        var denied = egg(Material.VILLAGER_SPAWN_EGG, EquipmentSlot.HAND, Action.RIGHT_CLICK_BLOCK);
        denied.setUseItemInHand(Event.Result.DENY);
        fire(denied);
        player.getInventory().setItemInMainHand(new ItemStack(Material.VILLAGER_SPAWN_EGG));
        var deniedEntity = new PlayerInteractEntityEvent(player, entity(EntityType.VILLAGER), EquipmentSlot.HAND);
        deniedEntity.setCancelled(true);
        fire(deniedEntity);
        configure("villager-spawn", false);
        fire(egg(Material.VILLAGER_SPAWN_EGG, EquipmentSlot.HAND, Action.RIGHT_CLICK_BLOCK));
        fire(new PlayerInteractEntityEvent(player, entity(EntityType.VILLAGER), EquipmentSlot.HAND));
        assertNull(player.nextMessage());
    }

    @Test void passiveMobsVillagersGolemsAndBossesRemainAllowed() {
        for (Boolean enabled : Arrays.asList(null, true)) {
            configure("hostile-mobs", enabled);
            for (EntityType type : List.of(EntityType.COW, EntityType.PIG, EntityType.VILLAGER,
                    EntityType.WANDERING_TRADER, EntityType.IRON_GOLEM, EntityType.SNOW_GOLEM,
                    EntityType.WITHER, EntityType.ENDER_DRAGON)) {
                for (var reason : CreatureSpawnEvent.SpawnReason.values()) {
                    assertFalse(spawn(type, reason).isCancelled(), type + " / " + reason);
                }
            }
        }
    }

    @Test void piglinGoldOnlyIsRemovedWithDefaultOnAndOff() {
        Material[] input = {Material.GOLD_NUGGET, Material.GOLD_INGOT, Material.GOLDEN_SWORD,
                Material.GOLDEN_HELMET, Material.GOLDEN_CHESTPLATE, Material.GOLDEN_LEGGINGS,
                Material.GOLDEN_BOOTS, Material.GOLDEN_AXE, Material.GOLDEN_PICKAXE,
                Material.GOLDEN_SHOVEL, Material.GOLDEN_HOE, Material.GOLD_BLOCK,
                Material.RAW_GOLD, Material.GOLDEN_APPLE, Material.ENCHANTED_GOLDEN_APPLE,
                Material.GOLDEN_CARROT, Material.ROTTEN_FLESH, Material.IRON_INGOT, Material.STONE};
        for (Boolean enabled : Arrays.asList(null, true, false)) {
            configure("zombified-piglin-drops", enabled);
            assertDrops(death(EntityType.ZOMBIFIED_PIGLIN, input), Boolean.FALSE.equals(enabled)
                    ? input : new Material[]{Material.ROTTEN_FLESH, Material.IRON_INGOT, Material.STONE});
            assertDrops(death(EntityType.PIGLIN, input), input);
        }
    }

    @Test void zombieFamilyFiltersExactlyFourItemsWithDefaultOnAndOff() {
        Material[] input = {Material.IRON_INGOT, Material.GOLD_INGOT, Material.CARROT,
                Material.POTATO, Material.ROTTEN_FLESH, Material.COPPER_INGOT,
                Material.TRIDENT, Material.IRON_SHOVEL, Material.POISONOUS_POTATO, Material.GOLD_NUGGET};
        Material[] kept = {Material.ROTTEN_FLESH, Material.COPPER_INGOT, Material.TRIDENT,
                Material.IRON_SHOVEL, Material.POISONOUS_POTATO, Material.GOLD_NUGGET};
        for (Boolean enabled : Arrays.asList(null, true, false)) {
            configure("zombie-iron-drops", enabled);
            for (EntityType type : List.of(EntityType.ZOMBIE, EntityType.HUSK, EntityType.DROWNED)) {
                assertDrops(death(type, input), Boolean.FALSE.equals(enabled) ? input : kept);
            }
            assertDrops(death(EntityType.ZOMBIFIED_PIGLIN, input), input);
            assertDrops(death(EntityType.SKELETON, input), input);
        }
    }

    @Test void golemTableOnlyIsRemovedWithDefaultOnAndOff() {
        Material[] input = {Material.IRON_INGOT, Material.POPPY, Material.DIAMOND};
        for (Boolean enabled : Arrays.asList(null, true, false)) {
            configure("golem-drops", enabled);
            assertDrops(death(EntityType.IRON_GOLEM, input), Boolean.FALSE.equals(enabled)
                    ? input : new Material[]{Material.DIAMOND});
            assertDrops(death(EntityType.SNOW_GOLEM, input), input);
        }
    }

    @Test void barterDefaultsOnAndCanBeDisabled() {
        for (Boolean enabled : Arrays.asList(null, true, false)) {
            configure("piglin-barter", enabled);
            var outcome = new ArrayList<>(List.of(new ItemStack(Material.ENDER_PEARL)));
            var event = fire(new PiglinBarterEvent(entity(Piglin.class, EntityType.PIGLIN, false),
                    new ItemStack(Material.GOLD_INGOT), outcome));
            assertEquals(!Boolean.FALSE.equals(enabled), event.isCancelled());
            assertEquals(List.of(new ItemStack(Material.ENDER_PEARL)), event.getOutcome());
        }
    }

    @Test void breedingDefaultsOnAndCanBeDisabledWithoutBlockingAnimals() {
        for (Boolean enabled : Arrays.asList(null, true, false)) {
            configure("villager-breed", enabled);
            for (EntityType type : List.of(EntityType.VILLAGER, EntityType.WANDERING_TRADER, EntityType.COW)) {
                var event = fire(new EntityBreedEvent(entity(type), entity(type), entity(type), null, null, 3));
                assertEquals(type != EntityType.COW && !Boolean.FALSE.equals(enabled), event.isCancelled());
            }
        }
    }

    @Test void blockedDropsTipOnceAcrossSourcesButNotForUnchangedDrops() {
        death(EntityType.ZOMBIE, Material.ROTTEN_FLESH);
        assertNull(player.nextMessage());
        death(EntityType.ZOMBIFIED_PIGLIN, Material.GOLD_NUGGET);
        assertTrue(player.nextMessage().contains("Gold comes only from mining; sell it to admin shops."));
        death(EntityType.IRON_GOLEM, Material.IRON_INGOT);
        assertNull(player.nextMessage());
        var other = TestPlayers.add(server);
        other.teleport(player.getLocation());
        while (other.nextMessage() != null) { }
        death(EntityType.ZOMBIE, Material.IRON_INGOT);
        assertNull(player.nextMessage());
        assertTrue(other.nextMessage().contains("Gold comes only from mining"));
        assertNull(other.nextMessage());
    }

    @Test void blockedBreedingTipsNearbyWitnessOnceWithoutBreeder() {
        for (int i = 0; i < 2; i++) {
            var event = fire(new EntityBreedEvent(entity(EntityType.VILLAGER), entity(EntityType.VILLAGER),
                    entity(EntityType.VILLAGER), null, null, 3));
            assertTrue(event.isCancelled());
            if (i == 0) assertTrue(player.nextMessage().contains("Villager breeding is blocked here."));
            else assertNull(player.nextMessage());
        }
    }

    @Test void invisibleSpawnBlockAndDisabledRulesDoNotTip() {
        assertTrue(spawn(EntityType.ZOMBIE, CreatureSpawnEvent.SpawnReason.NATURAL).isCancelled());
        configure("golem-drops", false);
        death(EntityType.IRON_GOLEM, Material.IRON_INGOT);
        fire(new EntityBreedEvent(entity(EntityType.VILLAGER), entity(EntityType.VILLAGER),
                entity(EntityType.VILLAGER), player, null, 3));
        assertNull(player.nextMessage());
    }

    private EntityTransformEvent transform(EntityType from, EntityType to,
                                           EntityTransformEvent.TransformReason reason) {
        return fire(new EntityTransformEvent(entity(from), List.of(entity(to)), reason));
    }

    @Test void cureConversionDefaultsOnAndCanBeDisabledWithoutBlockingOtherTransforms() {
        for (Boolean enabled : Arrays.asList(null, true, false)) {
            configure("villager-cure", enabled);
            assertEquals(!Boolean.FALSE.equals(enabled), transform(EntityType.ZOMBIE_VILLAGER,
                    EntityType.VILLAGER, EntityTransformEvent.TransformReason.CURED).isCancelled());
            // Also guard plugin-triggered conversion regardless of the reported reason.
            assertEquals(!Boolean.FALSE.equals(enabled), transform(EntityType.ZOMBIE_VILLAGER,
                    EntityType.VILLAGER, EntityTransformEvent.TransformReason.UNKNOWN).isCancelled());
            assertFalse(transform(EntityType.ZOMBIE, EntityType.DROWNED,
                    EntityTransformEvent.TransformReason.DROWNED).isCancelled());
            assertFalse(transform(EntityType.VILLAGER, EntityType.ZOMBIE_VILLAGER,
                    EntityTransformEvent.TransformReason.INFECTION).isCancelled());
            assertFalse(transform(EntityType.ZOMBIE_VILLAGER, EntityType.ZOMBIE,
                    EntityTransformEvent.TransformReason.UNKNOWN).isCancelled());
        }
    }

    @Test void cureFeedChecksBothHandsWeaknessAndItemWithDefaultOnAndOff() {
        for (Boolean enabled : Arrays.asList(null, true, false)) {
            configure("villager-cure", enabled);
            for (EquipmentSlot hand : List.of(EquipmentSlot.HAND, EquipmentSlot.OFF_HAND)) {
                for (boolean weak : List.of(true, false)) {
                    for (Material item : List.of(Material.GOLDEN_APPLE, Material.APPLE, Material.NAME_TAG)) {
                        player.getInventory().setItemInMainHand(new ItemStack(Material.AIR));
                        player.getInventory().setItemInOffHand(new ItemStack(Material.AIR));
                        player.getInventory().setItem(hand, new ItemStack(item));
                        var event = fire(new PlayerInteractEntityEvent(player,
                                entity(ZombieVillager.class, EntityType.ZOMBIE_VILLAGER, weak), hand));
                        assertEquals(!Boolean.FALSE.equals(enabled) && weak && item == Material.GOLDEN_APPLE,
                                event.isCancelled());
                    }
                }
            }
            player.getInventory().setItemInMainHand(new ItemStack(Material.GOLDEN_APPLE));
            assertFalse(fire(new PlayerInteractEntityEvent(player,
                    entity(EntityType.ZOMBIE), EquipmentSlot.HAND)).isCancelled());
        }
    }
}
