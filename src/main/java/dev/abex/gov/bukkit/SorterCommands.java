/*
 * City storage sorter.
 *
 * Idea and sorting rules derived from UnitedStorage (StorageManager), https://github.com/United-Lands/UnitedStorage,
 * commit recorded in NOTICE, licensed GPL-3.0. Original authors: Theriel_ and contributors (G0STG0D).
 *
 * Modified by AbexTech: rewritten as a small city-owned sorter on our claims and data file. A target
 * chest takes an item it already holds (UnitedStorage "automatic" mode); anything else goes to the overflow
 * chest. Filter lists, shulker unpacking, visualisation and the GUI of the original are not ported.
 *
 * This program is free software: you can redistribute it and/or modify it under the terms of the
 * GNU General Public License as published by the Free Software Foundation, version 3.
 * It is distributed WITHOUT ANY WARRANTY; see the GNU General Public License for details.
 */
package dev.abex.gov.bukkit;

import dev.abex.gov.core.*;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.block.Barrel;
import org.bukkit.block.Block;
import org.bukkit.block.Chest;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

import java.util.*;

/** /c sorter create|target|overflow|info|remove, and the sorting tick (one stack per sorter per run). */
final class SorterCommands {
    private final GovPlugin plugin;
    private final GovData data;

    SorterCommands(GovPlugin plugin, GovData data) {
        this.plugin = plugin;
        this.data = data;
    }

    void start() {
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 40L, 10L);
    }

    private static boolean container(Block b) { return b != null && (b.getState() instanceof Chest || b.getState() instanceof Barrel); }

    private Block loaded(String key) {
        String[] p = key.split(":");
        World w = Bukkit.getWorld(p[0]);
        int x = Integer.parseInt(p[1]), z = Integer.parseInt(p[3]);
        return w == null || !w.isChunkLoaded(x >> 4, z >> 4) ? null : w.getBlockAt(x, Integer.parseInt(p[2]), z);
    }

    private Inventory inv(String key) {
        Block b = loaded(key);
        return b != null && b.getState() instanceof org.bukkit.block.Container c ? c.getInventory() : null;
    }

    private Sorter at(String key) { return data.sorters.get(key); }

    private boolean inUse(String key) {
        return at(key) != null || data.shops.containsKey(key) || data.depots.values().stream().anyMatch(d -> d.key.equals(key) || d.blocks.contains(key))
                || data.sorters.values().stream().anyMatch(s -> s.targets.contains(key) || key.equals(s.overflow));
    }

    private Land cityOf(Player p, Block b) {
        String chunk = ProtectListener.chunk(b.getLocation()).key();
        return data.lands.values().stream().filter(l -> l.chunks.contains(chunk)
                && (p.getUniqueId().equals(l.owner) || l.members.containsKey(p.getUniqueId()))
                && !l.banned.contains(p.getUniqueId())).findFirst().orElse(null);
    }

    private static void say(Player p, String text) { Msg.send(p, Msg.info(text)); }

    /** args = ["sorter", action, ...]; target = block the player looks at. */
    void command(Player p, String[] args, Block target) {
        String action = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "";
        Block b = ShopCommands.canonical(target);
        if (!Set.of("create", "target", "overflow", "info", "remove").contains(action)) {
            say(p, "/c sorter create (look at the input chest), target (add a chest that takes items it already holds), overflow, info, remove");
            return;
        }
        if (!container(b) || b.getWorld() != p.getWorld() || b.getLocation().distanceSquared(p.getLocation()) > 25) {
            say(p, "Stand next to and look at a chest or barrel.");
            return;
        }
        String key = ShopCommands.key(b.getLocation());
        Sorter existing = data.sorters.values().stream().filter(s -> s.key.equals(key) || s.targets.contains(key) || key.equals(s.overflow)).findFirst().orElse(null);
        if (action.equals("info")) {
            if (existing == null) { say(p, "This chest is not part of a sorter."); return; }
            say(p, "Sorter of " + existing.city + ": " + existing.targets.size() + " target chests, overflow "
                    + (existing.overflow == null ? "none" : "set") + (existing.blocked ? ". BLOCKED: nothing fits, empty the overflow." : "."));
            return;
        }
        Land city = cityOf(p, b);
        if (city == null) { say(p, "Sorters work inside your own city, on your own land."); return; }
        if (action.equals("remove")) {
            if (existing == null || !existing.key.equals(key)) { say(p, "Look at the sorter's input chest."); return; }
            data.sorters.remove(existing.key);
            say(p, "Sorter removed. Its chests stay as plain chests.");
            plugin.save();
            return;
        }
        if (action.equals("create")) {
            if (inUse(key)) { say(p, "This chest is already used by a shop, depot or sorter."); return; }
            Sorter s = new Sorter();
            s.key = key; s.city = city.name; s.owner = p.getUniqueId();
            data.sorters.put(key, s);
            plugin.shopCommands.tip(p, "sorter", "Sorter: drop goods into the input chest and it files them, one stack every half second. Look at other chests and type /c sorter target to add a chest that takes items it already holds, then /c sorter overflow for a chest that takes the rest. Hoppers do nothing here, the sorter replaces them.");
            say(p, "Sorter created. Add target chests with /c sorter target.");
            plugin.save();
            return;
        }
        Sorter mine = data.sorters.values().stream().filter(s -> s.owner.equals(p.getUniqueId()) && s.city.equalsIgnoreCase(city.name)).findFirst().orElse(null);
        if (mine == null) { say(p, "Create a sorter first: look at the input chest and type /c sorter create."); return; }
        if (inUse(key)) { say(p, "This chest is already used by a shop, depot or sorter."); return; }
        if (action.equals("target")) {
            if (mine.targets.size() >= 20) { say(p, "A sorter can have at most 20 target chests."); return; }
            mine.targets.add(key);
            say(p, "Target chest added (" + mine.targets.size() + "). Put one of an item in it first: it takes more of what it already holds.");
        } else {
            mine.overflow = key;
            mine.blocked = false;
            say(p, "Overflow chest set. Items no target takes go here.");
        }
        plugin.save();
    }

    /** One stack per sorter per run, from loaded chunks only. */
    void tick() {
        for (Sorter s : new ArrayList<>(data.sorters.values())) {
            Inventory in = inv(s.key);
            if (in == null) continue;
            int slot = -1;
            ItemStack stack = null;
            ItemStack[] contents = in.getStorageContents();
            for (int i = 0; i < contents.length; i++) if (!DepotCommands.empty(contents[i])) { slot = i; stack = contents[i]; break; }
            if (stack == null) { s.blocked = false; continue; }
            ItemStack moving = stack.clone();
            ItemStack left = place(s, moving);
            if (left == null || left.getAmount() < stack.getAmount()) {
                in.setItem(slot, left == null || left.getAmount() <= 0 ? null : left);
                s.blocked = false;
            } else if (!s.blocked) {
                s.blocked = true;
                Player owner = Bukkit.getPlayer(s.owner);
                if (owner != null) say(owner, "A sorter in " + s.city + " is stuck: no chest takes " + stack.getType() + " and the overflow is full or missing.");
            }
        }
    }

    /** Returns what is left after trying the targets that already hold the item, then the overflow. */
    private ItemStack place(Sorter s, ItemStack item) {
        for (String key : s.targets) {
            Inventory target = inv(key);
            if (target == null || !target.containsAtLeast(item, 1)) continue;
            item = fill(target, item);
            if (item == null) return null;
        }
        if (s.overflow != null) {
            Inventory overflow = inv(s.overflow);
            if (overflow != null) item = fill(overflow, item);
        }
        return item;
    }

    private static ItemStack fill(Inventory inventory, ItemStack item) {
        Map<Integer, ItemStack> leftover = inventory.addItem(item);
        return leftover.isEmpty() ? null : leftover.values().iterator().next();
    }
}
