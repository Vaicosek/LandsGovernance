package dev.abex.gov.bukkit;

import dev.abex.gov.bukkit.menu.ChatPrompt;
import dev.abex.gov.bukkit.menu.CityPages;
import dev.abex.gov.bukkit.menu.EstatePages;
import dev.abex.gov.bukkit.menu.GovPages;
import dev.abex.gov.bukkit.menu.RealmPages;
import dev.abex.gov.bukkit.menu.Gui;
import dev.abex.gov.bukkit.menu.MenuHost;
import dev.abex.gov.core.*;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.plugin.Plugin;

import java.util.*;

/** /c menu: the hub chest window (Towny gap 5, like TownyMenu; our own code). The pages live in bukkit/menu; see docs/menu-map.md. */
final class CityMenu implements Listener, MenuHost {
    static final String TIP = "Menu: /c menu opens this window any time. Click an item instead of typing a command; results show in chat.";

    private final GovPlugin plugin;
    private final LandBook book;
    final CityPages pages;
    final RealmPages realmPages;
    final EstatePages estatePages;
    final GovPages govPages;
    final dev.abex.gov.bukkit.menu.TravelPages travelPages;
    final dev.abex.gov.bukkit.menu.DepotPages depotPages;
    private final Gui.Clicks clicks;

    CityMenu(GovPlugin plugin, LandBook book, ElectionService gov) {
        this.plugin = plugin;
        this.book = book;
        ChatPrompt prompt = new ChatPrompt(plugin, this::say);
        plugin.getServer().getPluginManager().registerEvents(prompt, plugin);
        this.pages = new CityPages(this, book, gov, prompt);
        this.realmPages = new RealmPages(this, book, plugin.realms, pages, plugin.getConfig().getDouble("realms.create-cost", 1000));
        this.estatePages = new EstatePages(this, book, pages);
        this.govPages = new GovPages(this, book, plugin.governments, plugin.settlements, pages, gov.data());
        this.depotPages = new dev.abex.gov.bukkit.menu.DepotPages(this, book, plugin.settlements, plugin.governments, pages, gov.data(), p -> plugin.testCommands == null ? p.getTargetBlockExact(5) : plugin.testCommands.target(p));
        this.travelPages = new dev.abex.gov.bukkit.menu.TravelPages(this, pages);
        govPages.renameCost = Math.max(0, plugin.getConfig().getDouble("rename.city-cost", 500));
        govPages.renameCooldownMillis = (long) (Math.max(0, plugin.getConfig().getDouble("rename.cooldown-days", 7)) * 86_400_000L);
        realmPages.renameCost = Math.max(0, plugin.getConfig().getDouble("rename.realm-cost", 1000));
        realmPages.renameCooldownMillis = govPages.renameCooldownMillis;
        pages.estates = estatePages;
        pages.jails = plugin.jailListener == null ? null : plugin.jailListener.jails;
        pages.jailTip = JailListener.TIP_JAIL;
        this.clicks = new Gui.Clicks(plugin);
    }

    @Override public Plugin plugin() { return plugin; }
    @Override public void openHub(Player p) { open(p); }
    @Override public Wars wars() { return plugin.warCommands.wars; }
    @Override public dev.abex.gov.core.Buildings buildings() { return plugin.warCommands.buildings; }
    @Override public void say(Player p, String text) { Msg.send(p, Msg.info(text)); }
    @Override public void tip(Player p, String key, String text) { plugin.shopCommands.tip(p, key, text); }

    Inventory build(Player p) {
        Gui g = new Gui(5, "V Cities");
        UUID id = p.getUniqueId();
        Land at = book.landAt(CityPages.chunk(p.getLocation())).orElse(null);
        Land city = pages.cityOf(p);
        if (city == null) {
            g.set(10, Gui.item(Material.OAK_SAPLING, "Found a city", "Claims the chunk you stand in", "You pick the name in chat"), pages::found);
            int invites = pages.invitesOf(id, System.currentTimeMillis()).size();
            if (invites > 0) g.set(11, Gui.item(Material.WRITABLE_BOOK, "Invites", invites + (invites == 1 ? " city invited you" : " cities invited you")), pages::invites);
            g.set(12, Gui.item(Material.COMPASS, "All cities", "Browse, visit and join"), q -> pages.cities(q, 0));
        } else {
            Land c = city;
            g.set(10, Gui.item(Material.BOOK, city.name, "Members " + city.members.size() + ", chunks " + city.chunks.size() + pages.levelSuffix(city),
                    city.balance < 0 ? "In debt " + Lots.money(city.balance) : "Treasury " + Lots.money(city.balance), city.board == null ? "No board" : "Board: " + city.board), CityPages.run("info " + city.name));
            g.set(11, Gui.item(Material.ENDER_PEARL, "City spawn", "Travel to " + city.name), CityPages.run("spawn " + city.name));
            g.set(12, Gui.head(p, "Members", List.of(city.members.size() + " members", "Roles, invites, kicks")), q -> pages.members(q, c));
            g.set(13, Gui.item(Material.GOLD_INGOT, "Treasury", "Balance, deposit, withdraw, tax"), q -> pages.treasury(q, c));
            g.set(14, Gui.item(Material.LEVER, "Flags", "PvP, fire, explosions, visitors"), q -> pages.flags(q, c));
            g.set(15, Gui.item(Material.PAPER, "Elections", "Ballots, stand, start one"), q -> pages.elections(q, c));
            g.set(16, Gui.item(Material.IRON_SWORD, "War", "Open wars, declare, surrender"), pages::war);
            if (at == null) pages.outpostButton(g, 20, p, c);
            realmPages.hubButton(g, 22, p, c);
            pages.cityExtras(g, p, c, Phase1.TIP_BOARD, Phase1.TIP_NEUTRAL);
            g.set(37, Gui.item(Material.BELL, "Buildings", "Town Hall, harbor, market and more", "Development points and levels"), pages::buildings);
            pages.jailSpotButton(g, 31, p, c, at == c);
            govPages.hubButtons(g, 32, 33, 34, p, c);
            g.set(24, Gui.item(Material.COMPASS, "All cities", "Browse and visit cities"), q -> pages.cities(q, 0));
            if (id.equals(city.owner)) g.set(35, Gui.item(Material.TNT, "Delete " + city.name), q -> pages.delete(q, c));
            else g.set(35, Gui.item(Material.OAK_DOOR, "Leave " + city.name), q -> pages.leave(q, c));
        }
        pages.bailButton(g, 4, p);
        travelPages.hubButton(g, 38, p);
        g.set(19, Gui.item(Material.FILLED_MAP, "Claim map", "The chunks around you; click to claim"), CityPages.run("map"));
        if (city != null && book.depotAllowed(city)) depotPages.hubButton(g, 36, p, city);
        boolean lots = at != null && book.lotsAllowed(at);
        Estate estate = at == null ? null : estatePages.here(p); // a camp keeps its estates (tester P3), so they stay reachable
        if (estate != null) g.set(20, Gui.item(Material.OAK_FENCE, "Estate " + estate.name, "Owner " + Bukkit.getOfflinePlayer(estate.owner).getName(), "Spawn, treasury, trust"), estatePages::estate);
        else if (lots) g.set(20, Gui.item(Material.OAK_SIGN, "This lot", "Holder, type, price; buy or sell"), pages::lot);
        g.set(21, Gui.item(Material.GLOWSTONE_DUST, "Show borders", "Particles along the city border"), CityPages.run("show"));
        g.set(27, Gui.item(Material.COMPASS, "What's here", "Who owns the chunk you stand in"), CityPages.run("here"));
        if ((plugin.webMap != null && plugin.webMap.enabled()) || !plugin.getConfig().getString("bluemap.url", "").isBlank()) g.set(23, Gui.item(Material.MAP, "Web map", "A link to the map of every city"), CityPages.run("webmap"));
        if (at != null && at.ruinedAt > 0 && at.members.containsKey(id)) pages.reclaimButton(g, 25, p, at, plugin.ruins.settings().reclaimCost());
        return g.getInventory();
    }

    void open(Player p) {
        p.openInventory(build(p));
        plugin.shopCommands.tip(p, "menu", TIP);
    }

    @EventHandler public void click(InventoryClickEvent e) { clicks.click(e); }

    @EventHandler public void drag(InventoryDragEvent e) { clicks.drag(e); }
}
