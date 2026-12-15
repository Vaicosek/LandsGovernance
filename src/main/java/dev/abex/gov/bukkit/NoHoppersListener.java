package dev.abex.gov.bukkit;

import org.bukkit.Material;
import org.bukkit.block.Hopper;
import org.bukkit.entity.minecart.HopperMinecart;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryPickupItemEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

final class NoHoppersListener implements Listener {
    private final GovPlugin plugin;

    NoHoppersListener(GovPlugin plugin) { this.plugin = plugin; }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onMove(InventoryMoveItemEvent event) {
        if (disabled() && (isHopper(event.getSource()) || isHopper(event.getDestination()))) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPickup(InventoryPickupItemEvent event) {
        if (disabled() && isHopper(event.getInventory())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        if (!disabled() || !event.canBuild() || event.getBlockPlaced().getType() != Material.HOPPER) return;
        plugin.shopCommands.tip(event.getPlayer(), "hoppers-disabled",
                "Hoppers do nothing on this server. Move goods with the city depot (/c shop depot) instead.");
    }

    private boolean disabled() {
        return plugin.getConfig().getBoolean("hoppers.disabled", true);
    }

    private static boolean isHopper(Inventory inventory) {
        InventoryHolder holder = inventory.getHolder();
        return holder instanceof Hopper || holder instanceof HopperMinecart;
    }
}
