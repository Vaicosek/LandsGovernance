package dev.abex.gov.bukkit;

import org.bukkit.Material;
import org.bukkit.entity.EnderDragon;
import org.bukkit.entity.Enemy;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Wither;
import org.bukkit.entity.ZombieVillager;
import org.bukkit.event.Event;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityBreedEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityTransformEvent;
import org.bukkit.event.entity.PiglinBarterEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.entity.Player;
import org.bukkit.entity.LivingEntity;
import org.bukkit.potion.PotionEffectType;

final class ClosedSourcesListener implements Listener {
    private final GovPlugin plugin;

    ClosedSourcesListener(GovPlugin plugin) {
        this.plugin = plugin;
    }

    private boolean closed(String rule) {
        return plugin.getConfig().getBoolean("closed-sources." + rule, true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onSpawn(CreatureSpawnEvent event) {
        if (event.getSpawnReason() == CreatureSpawnEvent.SpawnReason.CUSTOM
                || event.getSpawnReason() == CreatureSpawnEvent.SpawnReason.COMMAND) return;
        var entity = event.getEntity();
        if (closed("villager-spawn") && (entity.getType() == EntityType.VILLAGER
                || entity.getType() == EntityType.WANDERING_TRADER
                || entity.getType() == EntityType.TRADER_LLAMA)) {
            event.setCancelled(true);
        }
        // Enemy includes Monster plus hostile slimes, flying mobs and hoglins.
        // Keep both bosses available, including player-built withers.
        if (closed("hostile-mobs") && entity instanceof Enemy && !(entity instanceof Wither) && !(entity instanceof EnderDragon)) {
            event.setCancelled(true);
        }
    }

    // CreatureSpawnEvent has no player attribution. Tip only the player using an egg.
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onSpawnEgg(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK && event.getAction() != Action.RIGHT_CLICK_AIR) return;
        // Air interactions can start cancelled for block use while item use is still allowed.
        if (event.useItemInHand() == Event.Result.DENY || !blockedEgg(event.getItem())) return;
        event.setCancelled(true);
        spawnTip(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onSpawnEggEntity(PlayerInteractEntityEvent event) {
        if (!blockedEgg(event.getPlayer().getInventory().getItem(event.getHand()))) return;
        event.setCancelled(true);
        spawnTip(event.getPlayer());
    }

    private boolean blockedEgg(ItemStack item) {
        if (!closed("villager-spawn") || item == null) return false;
        return switch (item.getType()) {
            case VILLAGER_SPAWN_EGG, WANDERING_TRADER_SPAWN_EGG, TRADER_LLAMA_SPAWN_EGG -> true;
            default -> false;
        };
    }

    private void spawnTip(Player player) {
        plugin.shopCommands.tip(player, "villager-spawn", "Villagers can't be spawned on this server.");
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDeath(EntityDeathEvent event) {
        int before = event.getDrops().size();
        switch (event.getEntityType()) {
            case ZOMBIFIED_PIGLIN -> {
                if (closed("zombified-piglin-drops")) {
                    // Include equipment and custom gold drops; preserve non-gold items.
                    event.getDrops().removeIf(item -> item.getType().name().contains("GOLD"));
                }
            }
            case ZOMBIE, HUSK, DROWNED -> {
                if (closed("zombie-iron-drops")) {
                    event.getDrops().removeIf(item -> switch (item.getType()) {
                        case IRON_INGOT, GOLD_INGOT, CARROT, POTATO -> true;
                        default -> false;
                    });
                }
            }
            case IRON_GOLEM -> {
                if (closed("golem-drops")) {
                    event.getDrops().removeIf(item -> item.getType() == Material.IRON_INGOT
                            || item.getType() == Material.POPPY);
                }
            }
            default -> { }
        }
        if (event.getDrops().size() < before)
            affectedTip(event.getEntity(), event.getEntity().getKiller(), "closed-source-drops",
                    "This mob's drops are blocked. Gold comes only from mining; sell it to admin shops.");
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBarter(PiglinBarterEvent event) {
        if (closed("piglin-barter")) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBreed(EntityBreedEvent event) {
        if (closed("villager-breed") && (event.getEntityType() == EntityType.VILLAGER
                || event.getEntityType() == EntityType.WANDERING_TRADER)) {
            event.setCancelled(true);
            affectedTip(event.getEntity(), event.getBreeder() instanceof Player p ? p : null,
                    "villager-breeding", "Villager breeding is blocked here. Use player shops (/c shop) and admin shops to trade.");
        }
    }

    // Villagers usually breed without a credited breeder; nearby witnesses still meet the restriction.
    private void affectedTip(LivingEntity entity, Player actor, String key, String text) {
        if (actor != null) plugin.shopCommands.tip(actor, key, text);
        var location = entity.getLocation();
        for (Player player : location.getWorld().getPlayers()) {
            if (player.getLocation().distanceSquared(location) <= 16 * 16)
                plugin.shopCommands.tip(player, key, text);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onTransform(EntityTransformEvent event) {
        if ((closed("villager-cure") || closed("villager-spawn")) && event.getEntityType() == EntityType.ZOMBIE_VILLAGER
                && event.getTransformedEntities().stream()
                    .anyMatch(entity -> entity.getType() == EntityType.VILLAGER)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onCureFeed(PlayerInteractEntityEvent event) {
        if (closed("villager-cure") && event.getRightClicked() instanceof ZombieVillager zombie
                && event.getPlayer().getInventory().getItem(event.getHand()).getType() == Material.GOLDEN_APPLE
                && zombie.hasPotionEffect(PotionEffectType.WEAKNESS)) {
            event.setCancelled(true);
        }
    }
}
