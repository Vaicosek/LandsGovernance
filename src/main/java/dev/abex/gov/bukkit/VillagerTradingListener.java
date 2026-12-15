package dev.abex.gov.bukkit;

import org.bukkit.Material;
import org.bukkit.entity.AbstractVillager;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.inventory.MerchantInventory;

final class VillagerTradingListener implements Listener {
    private final GovPlugin plugin;

    VillagerTradingListener(GovPlugin plugin) { this.plugin = plugin; }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInteract(PlayerInteractEntityEvent event) {
        if (!disabled() || !(event.getRightClicked() instanceof AbstractVillager villager)) return;
        Player player = event.getPlayer();
        Material item = player.getInventory().getItem(event.getHand()).getType();
        // Leave non-trading interactions alone; the inventory guard still catches any trade UI.
        if (!villager.isAdult() || player.isSneaking() || item == Material.NAME_TAG
                || item == Material.LEAD || item.name().endsWith("_SPAWN_EGG")) return;
        event.setCancelled(true);
        notifyPlayer(player, typeOf(event.getRightClicked()));
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInventoryOpen(InventoryOpenEvent event) {
        if (!disabled() || !(event.getInventory() instanceof MerchantInventory)) return;
        event.setCancelled(true);
        if (event.getPlayer() instanceof Player player) notifyPlayer(player, holderType(event.getInventory()));
    }

    private boolean disabled() {
        return plugin.getConfig().getBoolean("trading.villagers-disabled", true);
    }

    private static String holderType(org.bukkit.inventory.Inventory inv) {
        try { return inv.getHolder() instanceof org.bukkit.entity.Entity en ? typeOf(en) : "MERCHANT"; } catch (RuntimeException ex) { return "MERCHANT"; }
    }

    private static String typeOf(org.bukkit.entity.Entity e) {
        try { return e.getType().name(); } catch (RuntimeException ex) { return "UNKNOWN"; }
    }

    private void notifyPlayer(Player player, String entityType) {
        plugin.getLogger().info("[V Cities test] trade refused " + player.getName() + " " + entityType);
        // The refusal shows every time; the longer explanation only once per player.
        Msg.send(player, Msg.info("Trading with villagers is turned off on this server."));
        plugin.shopCommands.tip(player, "villager-trading",
                "Buy and sell with player shops (/c shop) and the admin shops instead.");
    }
}
