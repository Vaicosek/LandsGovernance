/*
 * Delivery contracts: trade point lecterns, dropoff chests, /c trade and /c admin trade.
 *
 * Ported from UnitedTrade (github.com/United-Lands/UnitedTrade, commit 45b6f89d7ac5defa6e4758c7ec259ce9b78d8574,
 * GPL-3.0, see NOTICE): LecternListener, DropoffPointListener, CheckOrderCommand, the admin trade point and dropoff
 * point handlers and OrderTemplateManager's template loading. Original authors: the United Lands contributors.
 * Modified by AbexTech 2026-11-16: chat buttons instead of the Paper dialog / Floodgate panel, the order is kept in
 * our data file instead of a written book, templates come from contracts.yml, money through our economy port.
 *
 * This program is free software: you can redistribute it and/or modify it under the terms of the
 * GNU General Public License as published by the Free Software Foundation, version 3.
 * It is distributed WITHOUT ANY WARRANTY; see the GNU General Public License for details.
 */
package dev.abex.gov.bukkit;

import dev.abex.gov.core.*;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.block.Block;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.*;

final class TradeCommands implements Listener {
    private final GovPlugin plugin;
    private final GovData data;
    final Contracts contracts;

    TradeCommands(GovPlugin plugin, GovData data, EconomyPort economy) {
        this.plugin = plugin;
        this.data = data;
        this.contracts = new Contracts(data, economy, new Random());
        loadTemplates();
    }

    /** Reads contracts.yml from the plugin folder (written from the jar on first start). */
    void loadTemplates() {
        File file = new File(plugin.getDataFolder(), "contracts.yml");
        YamlConfiguration yml;
        if (!file.exists()) {
            try { plugin.saveResource("contracts.yml", false); } catch (IllegalArgumentException ignored) { }
        }
        if (file.exists()) yml = YamlConfiguration.loadConfiguration(file);
        else {
            var in = plugin.getResource("contracts.yml");
            yml = in == null ? new YamlConfiguration() : YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        contracts.templates.clear();
        contracts.restockMillis = Math.max(1, yml.getInt("restock-minutes", 30)) * 60_000L;
        ConfigurationSection all = yml.getConfigurationSection("templates");
        if (all == null) return;
        for (String id : all.getKeys(false)) {
            ConfigurationSection t = all.getConfigurationSection(id);
            if (t == null) continue;
            Contracts.Template tpl = new Contracts.Template();
            tpl.id = id;
            tpl.customer = t.getString("customer", id);
            tpl.description = t.getString("description", "");
            tpl.minutes = Math.max(1, t.getInt("minutes", 60));
            tpl.penalty = Math.max(0, Math.min(1, t.getDouble("penalty", 0.25)));
            for (Map<?, ?> m : t.getMapList("items")) {
                Material mat = Material.matchMaterial(String.valueOf(m.get("material")));
                if (mat == null || !mat.isItem()) { plugin.getLogger().warning("contracts.yml " + id + ": unknown item " + m.get("material")); continue; }
                int min = num(m.get("min"), 1), max = Math.max(min, num(m.get("max"), min));
                double price = m.get("price") instanceof Number n ? n.doubleValue() : 0;
                tpl.items.add(new Contracts.Item(mat.name(), Math.max(1, min), max, Math.max(0, price)));
            }
            if (!tpl.items.isEmpty()) contracts.templates.put(id, tpl);
        }
    }

    private static int num(Object o, int dflt) { return o instanceof Number n ? n.intValue() : dflt; }

    void start() {
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 200L, 200L);
    }

    void tick() {
        if (!contracts.enabled()) return;
        long now = System.currentTimeMillis();
        boolean changed = contracts.restockDue(now) > 0;
        for (Contracts.Expired e : contracts.expire(now)) {
            changed = true;
            Player p = Bukkit.getPlayer(e.order().player);
            if (p != null) Msg.send(p, Msg.info("Your order for " + e.order().customer + " ran out of time."
                    + (e.charged() > 0 ? " Penalty paid: " + Contracts.money(e.charged()) + "." : "")
                    + (contracts.debtOf(e.order().player) > 0 ? " You still owe " + Contracts.money(contracts.debtOf(e.order().player)) + ", taken from your next order reward." : "")));
        }
        if (changed) plugin.save();
    }

    private Contracts.Point pointAt(String key) {
        return data.tradePoints.values().stream().filter(p -> p.key.equals(key)).findFirst().orElse(null);
    }

    private Contracts.Dropoff dropoffAt(String key) {
        return data.dropoffs.values().stream().filter(d -> d.key.equals(key)).findFirst().orElse(null);
    }

    private static boolean dropoffBlock(Block b) {
        return b != null && (b.getType() == Material.CHEST || b.getType() == Material.TRAPPED_CHEST || b.getType() == Material.BARREL);
    }

    /** Breaking a trade point's lectern cancels the offer on it. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void lecternBroken(org.bukkit.event.block.BlockBreakEvent e) {
        if (e.getBlock().getType() != Material.LECTERN) return;
        Contracts.Point point = pointAt(ShopCommands.key(e.getBlock().getLocation()));
        if (point == null || point.offer == null) return;
        contracts.cancelOffer(point);
        plugin.save();
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void interact(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getHand() != EquipmentSlot.HAND || e.getClickedBlock() == null) return;
        Block b = e.getClickedBlock();
        if (b.getType() == Material.LECTERN) {
            Contracts.Point point = pointAt(ShopCommands.key(b.getLocation()));
            if (point == null) return;
            e.setCancelled(true);
            showOffer(e.getPlayer(), point);
        } else if (dropoffBlock(b)) {
            Contracts.Dropoff d = dropoffAt(ShopCommands.key(ShopCommands.canonical(b).getLocation()));
            if (d == null) return;
            e.setCancelled(true);
            deliver(e.getPlayer(), b);
        }
    }

    void showOffer(Player p, Contracts.Point point) {
        plugin.shopCommands.tip(p, "trade-point", "This lectern is a trade point. It offers a delivery contract: accept it, gather the goods and right-click a dropoff chest before the time runs out to get paid. A late order costs you the penalty.");
        if (!contracts.enabled()) { Msg.send(p, Msg.info("Contracts need the server economy, which is not running.")); return; }
        Contracts.Offer o = point.offer;
        if (o == null) {
            long mins = Math.max(1, (point.restockAt - System.currentTimeMillis() + 59_999) / 60_000);
            Msg.send(p, Msg.info("No contract on offer. A new one comes in about " + mins + " minutes."));
            return;
        }
        Msg.send(p, Msg.info(o.customer + (o.description == null || o.description.isEmpty() ? "" : ": " + o.description)));
        Msg.send(p, Msg.info("Wants " + Contracts.describe(o.items) + " within " + o.minutes + " minutes. Pays "
                + Contracts.money(o.reward) + ", penalty if late " + Contracts.money(o.penalty) + ". ")
                .append(Msg.button("Accept", "/c trade accept " + point.name, "Take this contract")));
    }

    /** Counts plain items (no name, lore or enchantments) the player carries. */
    static Map<String, Integer> carried(PlayerInventory inv) {
        Map<String, Integer> have = new HashMap<>();
        for (ItemStack it : inv.getStorageContents())
            if (it != null && it.isSimilar(new ItemStack(it.getType()))) have.merge(it.getType().name(), it.getAmount(), Integer::sum);
        return have;
    }

    private static void take(PlayerInventory inv, Map<String, Integer> items) {
        items.forEach((m, n) -> inv.removeItem(new ItemStack(Material.valueOf(m), n)));
    }

    void deliver(Player p, Block at) {
        List<Contracts.Order> mine = contracts.ordersOf(p.getUniqueId());
        if (mine.isEmpty()) { Msg.send(p, Msg.info("This is a dropoff for delivery contracts. Take one at a trade point lectern first.")); return; }
        Map<String, Integer> have = carried(p.getInventory());
        for (Contracts.Order o : mine) {
            if (!Contracts.missing(o, have).isEmpty()) continue;
            take(p.getInventory(), o.items);
            contracts.complete(o);
            at.getWorld().spawnParticle(Particle.HAPPY_VILLAGER, at.getLocation().add(0.5, 1, 0.5), 16, 0.5, 0.5, 0.5);
            at.getWorld().playSound(at.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.8f, 1f);
            Msg.send(p, Msg.info("Delivered to " + o.customer + ". You were paid " + Contracts.money(o.reward) + "."));
            plugin.shopCommands.tip(p, "trade-done", "Contract done: the goods are gone and the money is on your balance (/bal). Trade points put up a new contract after a while.");
            plugin.save();
            return;
        }
        Contracts.Order first = mine.get(0);
        Msg.send(p, Msg.info("Still missing for " + first.customer + ": " + Contracts.describe(Contracts.missing(first, have)) + "."));
    }

    /** /c trade [accept <point>] */
    void command(Player p, String[] args) {
        long now = System.currentTimeMillis();
        if (args.length >= 3 && args[1].equalsIgnoreCase("accept")) {
            Contracts.Point point = data.tradePoints.get(args[2].toLowerCase(Locale.ROOT));
            if (point == null) { Msg.send(p, Msg.info("No such trade point.")); return; }
            Block lectern = block(point.key);
            if (lectern == null || lectern.getType() != Material.LECTERN || lectern.getWorld() != p.getWorld() || lectern.getLocation().distanceSquared(p.getLocation()) > 64) {
                Msg.send(p, Msg.info("Stand at the trade point to accept its contract.")); return;
            }
            if (!contracts.enabled()) { Msg.send(p, Msg.info("Contracts need the server economy, which is not running.")); return; }
            Result r = contracts.accept(p.getUniqueId(), point, now);
            Msg.send(p, Msg.of(r));
            if (r.ok()) {
                plugin.shopCommands.tip(p, "trade-accepted", "Contract taken. /c trade shows your open orders and the time left. Carry the goods to a dropoff chest and right-click it.");
                plugin.save();
            }
            return;
        }
        List<Contracts.Order> mine = contracts.ordersOf(p.getUniqueId());
        if (mine.isEmpty()) { Msg.send(p, Msg.info("You have no open delivery orders. Trade point lecterns offer them.")); return; }
        Map<String, Integer> have = carried(p.getInventory());
        for (Contracts.Order o : mine) {
            Map<String, Integer> miss = Contracts.missing(o, have);
            Msg.send(p, Msg.info(o.customer + " (" + o.point + "): " + Contracts.describe(o.items) + ", pays " + Contracts.money(o.reward)
                    + ", " + Contracts.minutesLeft(o, now) + " min left" + (miss.isEmpty() ? ", you carry everything." : ", missing " + Contracts.describe(miss) + ".")));
        }
    }

    private static Block block(String key) {
        String[] k = key.split(":");
        var w = Bukkit.getWorld(k[0]);
        return w == null ? null : w.getBlockAt(Integer.parseInt(k[1]), Integer.parseInt(k[2]), Integer.parseInt(k[3]));
    }

    /** /c admin trade create|remove|info|restock|template|dropoff|reload ... (cities.admin, checked by the caller). */
    void admin(CommandSender s, String[] args) {
        String usage = "/c admin trade create|remove|info|restock <point>, template add|remove <point> <template>, dropoff create|remove <name>, reload";
        String action = args.length > 2 ? args[2].toLowerCase(Locale.ROOT) : "";
        long now = System.currentTimeMillis();
        Result r;
        switch (action) {
            case "reload" -> { loadTemplates(); r = Result.ok("Loaded " + contracts.templates.size() + " contract templates: " + String.join(", ", contracts.templates.keySet())); }
            case "create" -> {
                if (!(s instanceof Player p) || args.length < 4) { r = Result.no("Look at a lectern: /c admin trade create <name>"); break; }
                Block b = plugin.testCommands.target(p);
                if (b == null || b.getType() != Material.LECTERN) { r = Result.no("Look at a lectern."); break; }
                r = contracts.createPoint(args[3], ShopCommands.key(b.getLocation()));
                if (r.ok()) contracts.restock(data.tradePoints.get(args[3].toLowerCase(Locale.ROOT)), now);
            }
            case "remove" -> r = args.length < 4 ? Result.no(usage) : contracts.removePoint(args[3]);
            case "restock" -> {
                Contracts.Point pt = args.length < 4 ? null : data.tradePoints.get(args[3].toLowerCase(Locale.ROOT));
                r = pt == null ? Result.no("No such trade point.") : contracts.restock(pt, now);
            }
            case "info" -> {
                Contracts.Point pt = args.length < 4 ? null : data.tradePoints.get(args[3].toLowerCase(Locale.ROOT));
                r = pt == null ? Result.ok("Trade points: " + String.join(", ", data.tradePoints.values().stream().map(x -> x.name).toList())
                        + ". Dropoffs: " + String.join(", ", data.dropoffs.values().stream().map(x -> x.name).toList()) + ". Templates: " + String.join(", ", contracts.templates.keySet()))
                        : Result.ok(pt.name + " at " + pt.key + ", templates " + pt.templates + ", offer " + (pt.offer == null ? "none" : pt.offer.customer)
                        + ", open orders " + data.orders.stream().filter(o -> o.point.equalsIgnoreCase(pt.name)).count());
            }
            case "template" -> r = args.length < 6 ? Result.no(usage) : contracts.setTemplate(args[4], args[5], args[3].equalsIgnoreCase("add"));
            case "dropoff" -> {
                String sub = args.length > 3 ? args[3].toLowerCase(Locale.ROOT) : "";
                if (sub.equals("remove") && args.length > 4) r = contracts.removeDropoff(args[4]);
                else if (sub.equals("create") && args.length > 4 && s instanceof Player p) {
                    Block b = ShopCommands.canonical(plugin.testCommands.target(p));
                    r = dropoffBlock(b) ? contracts.createDropoff(args[4], ShopCommands.key(b.getLocation())) : Result.no("Look at a chest, trapped chest or barrel.");
                } else r = Result.no(usage);
            }
            default -> r = Result.no(usage);
        }
        Msg.send(s, Msg.of(r));
        if (r.ok()) plugin.save();
    }
}
