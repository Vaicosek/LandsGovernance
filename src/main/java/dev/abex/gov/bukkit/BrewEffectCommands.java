package dev.abex.gov.bukkit;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.command.*;
import org.bukkit.entity.ElderGuardian;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason;
import org.bukkit.event.world.EntitiesUnloadEvent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.BoundingBox;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Drink hooks: sender identity is authoritative, even for operators. */
final class BrewEffectCommands implements CommandExecutor, Listener {
    static final NamespacedKey GUARDIAN_TAG = NamespacedKey.fromString("abex:brew_guardian");
    private final GovPlugin plugin;
    // No per-player cap (John 2026-11-04): every drink adds a guardian; the brew price is the limit.
    // brew-effects.max-guardians per player; 0 (default) = no cap, switch on if a war shows lag.
    private final Map<ElderGuardian, BukkitTask> guardians = new HashMap<>();
    private final Map<ElderGuardian, UUID> guardianOwners = new HashMap<>();

    BrewEffectCommands(GovPlugin plugin) { this.plugin = plugin; }

    void register() {
        for (String name : List.of("brewxp", "brewguardian")) {
            PluginCommand command = plugin.getCommand(name);
            // A default-false Bukkit permission also rejects console/command blocks.
            // Keep its declaration in plugin.yml, but enforce the stricter identity gate here.
            command.setPermission(null);
            command.setExecutor(this);
            command.setTabCompleter((sender, cmd, alias, args) -> List.of());
        }
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof ConsoleCommandSender) && !(sender instanceof BlockCommandSender)) {
            sender.sendMessage("You do not have permission.");
            return true;
        }
        boolean xp = command.getName().equalsIgnoreCase("brewxp");
        if (args.length != (xp ? 2 : 1)) {
            sender.sendMessage(xp ? "Usage: /brewxp <player> <amount>" : "Usage: /brewguardian <player>");
            return true;
        }
        Player player = plugin.getServer().getPlayerExact(args[0]);
        if (player == null || !player.isOnline()) {
            sender.sendMessage("Player is offline.");
            return true;
        }
        if (xp) {
            int cap = Math.max(1, Math.min(100000, plugin.getConfig().getInt("brew-effects.max-xp", 5000)));
            int amount;
            try { amount = Integer.parseInt(args[1]); }
            catch (NumberFormatException e) { amount = 0; }
            if (amount < 1 || amount > cap) {
                sender.sendMessage("XP amount must be between 1 and " + cap + " points.");
                return true;
            }
            player.giveExp(amount);
            plugin.shopCommands.tip(player, "brew-xp", "XP brews give you experience toward new levels. Drink them to gain levels for enchanting.");
            sender.sendMessage("Added " + amount + " XP points to " + player.getName() + ".");
            return true;
        }
        plugin.shopCommands.tip(player, "brew-guardian", "A guardian brew summons an Elder Guardian near you. Drink one where there is room for it to appear.");
        UUID owner = player.getUniqueId();
        int maxGuardians = plugin.getConfig().getInt("brew-effects.max-guardians", 0);
        if (maxGuardians > 0 && guardianOwners.values().stream().filter(owner::equals).count() >= maxGuardians) {
            sender.sendMessage("Player already has " + maxGuardians + " brew guardians alive.");
            return true;
        }
        Location spot = safeSpot(player);
        if (spot == null) {
            sender.sendMessage("No safe guardian spawn spot within 3-6 blocks.");
            return true;
        }
        ElderGuardian guardian = spot.getWorld().spawn(spot, ElderGuardian.class, SpawnReason.CUSTOM, entity -> {
            entity.getPersistentDataContainer().set(GUARDIAN_TAG, PersistentDataType.STRING, owner.toString());
            // Temporary summons must not survive a restart or unloaded chunk.
            entity.setPersistent(false);
        });
        if (!guardian.isValid() || guardian.isDead()) {
            sender.sendMessage("Guardian spawn was cancelled.");
            return true;
        }
        track(owner, guardian);
        sender.sendMessage("Summoned a brew guardian near " + player.getName() + ".");
        return true;
    }

    void track(UUID owner, ElderGuardian guardian) {
        long seconds = Math.max(1, plugin.getConfig().getInt("brew-effects.guardian-seconds", 600));
        guardianOwners.put(guardian, owner);
        guardians.put(guardian, plugin.getServer().getScheduler().runTaskLater(plugin, () -> remove(guardian), seconds * 20L));
    }

    static Location safeSpot(Player player) {
        Location origin = player.getLocation();
        var world = player.getWorld();
        for (int dy : new int[]{0, 1, -1, 2, -2}) {
            for (int dx = -6; dx <= 6; dx++) for (int dz = -6; dz <= 6; dz++) {
                Location spot = new Location(world, origin.getBlockX() + dx + 0.5,
                        origin.getBlockY() + dy, origin.getBlockZ() + dz + 0.5);
                double distance = spot.distanceSquared(origin);
                if (distance < 9 || distance > 36) continue;
                if (spot.getY() <= world.getMinHeight() || spot.getY() + 3 >= world.getMaxHeight()) continue;
                // Elder guardians are almost two blocks wide and tall. Reserve three full
                // air blocks in every direction horizontally, plus solid non-hazardous footing.
                boolean safe = true;
                for (int x = -1; x <= 1 && safe; x++) for (int z = -1; z <= 1 && safe; z++) {
                    int bx = spot.getBlockX() + x, bz = spot.getBlockZ() + z;
                    if (!world.isChunkLoaded(bx >> 4, bz >> 4)
                            || !world.getWorldBorder().isInside(new Location(world, bx + 0.5, spot.getY(), bz + 0.5))) {
                        safe = false;
                        break;
                    }
                    Material floor = world.getBlockAt(bx, spot.getBlockY() - 1, bz).getType();
                    if (!floor.isOccluding() || !floor.isSolid() || floor == Material.MAGMA_BLOCK) safe = false;
                    for (int y = 0; y < 3 && safe; y++)
                        if (!world.getBlockAt(bx, spot.getBlockY() + y, bz).getType().isAir()) safe = false;
                }
                if (safe && world.getNearbyEntities(new BoundingBox(spot.getX() - 1, spot.getY(), spot.getZ() - 1,
                        spot.getX() + 1, spot.getY() + 2, spot.getZ() + 1)).isEmpty()) return spot;
            }
        }
        return null;
    }

    @EventHandler public void onUnload(EntitiesUnloadEvent event) {
        for (var entity : event.getEntities()) {
            String owner = entity.getPersistentDataContainer().get(GUARDIAN_TAG, PersistentDataType.STRING);
            if (owner != null) {
                // Also discard stale tagged summons from a previous plugin instance.
                entity.remove();
                if (entity instanceof ElderGuardian g) remove(g);
            }
        }
    }

    private void remove(ElderGuardian guardian) {
        guardianOwners.remove(guardian);
        BukkitTask timer = guardians.remove(guardian);
        if (timer != null) timer.cancel();
        guardian.remove();
    }

    void close() {
        for (ElderGuardian guardian : List.copyOf(guardians.keySet())) remove(guardian);
    }
}
