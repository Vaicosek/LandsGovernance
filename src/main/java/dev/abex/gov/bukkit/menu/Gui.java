package dev.abex.gov.bukkit.menu;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.plugin.Plugin;

import java.util.*;
import java.util.function.Consumer;

/** One chest window: items in slots, each slot may have a click action. Items can't be taken out. */
public final class Gui implements InventoryHolder {
    public final Map<Integer, Consumer<Player>> actions = new HashMap<>();
    public final String title;
    private final Inventory inventory;

    public Gui(int rows, String title) {
        this.title = title;
        this.inventory = Bukkit.createInventory(this, rows * 9, Component.text(title));
    }

    @Override public Inventory getInventory() { return inventory; }

    public Gui set(int slot, ItemStack item, Consumer<Player> action) {
        inventory.setItem(slot, item);
        if (action != null) actions.put(slot, action);
        else actions.remove(slot);
        return this;
    }

    public int size() { return inventory.getSize(); }

    public static ItemStack item(Material m, String name, String... lore) {
        return meta(new ItemStack(m), name, Arrays.asList(lore));
    }

    public static ItemStack item(Material m, String name, List<String> lore) {
        return meta(new ItemStack(m), name, lore);
    }

    public static ItemStack head(OfflinePlayer owner, String name, List<String> lore) {
        ItemStack it = new ItemStack(Material.PLAYER_HEAD);
        if (it.getItemMeta() instanceof SkullMeta skull && owner != null) {
            skull.setOwningPlayer(owner);
            it.setItemMeta(skull);
        }
        return meta(it, name, lore);
    }

    /** A button the player's role can't use: grey name, the reason in the lore, no click action. */
    public static ItemStack locked(Material m, String name, String reason) {
        return meta(new ItemStack(m), name, List.of(reason), NamedTextColor.DARK_GRAY);
    }

    private static ItemStack meta(ItemStack it, String name, List<String> lore) { return meta(it, name, lore, NamedTextColor.WHITE); }

    private static ItemStack meta(ItemStack it, String name, List<String> lore, NamedTextColor nameColor) {
        ItemMeta meta = it.getItemMeta();
        meta.displayName(Component.text(name, nameColor).decoration(TextDecoration.ITALIC, false));
        List<Component> lines = new ArrayList<>();
        for (String l : lore) if (l != null) lines.add(Component.text(l, NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false));
        meta.lore(lines);
        it.setItemMeta(meta);
        return it;
    }

    /** Cancels every click in a Gui and runs the slot's action on the next tick (opening windows inside a click is unsafe). */
    public static final class Clicks implements Listener {
        private final Plugin plugin;
        public Clicks(Plugin plugin) { this.plugin = plugin; }

        @EventHandler
        public void click(InventoryClickEvent e) {
            if (!(e.getInventory().getHolder() instanceof Gui gui)) return;
            e.setCancelled(true);
            if (!(e.getWhoClicked() instanceof Player p) || e.getClickedInventory() != e.getInventory()) return;
            Consumer<Player> action = gui.actions.get(e.getRawSlot());
            if (action != null) Bukkit.getScheduler().runTask(plugin, () -> action.accept(p));
        }

        @EventHandler
        public void drag(InventoryDragEvent e) { if (e.getInventory().getHolder() instanceof Gui) e.setCancelled(true); }
    }
}
