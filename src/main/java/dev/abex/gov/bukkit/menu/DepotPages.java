package dev.abex.gov.bukkit.menu;

import dev.abex.gov.core.*;
import org.bukkit.Material;
import org.bukkit.block.Barrel;
import org.bukkit.block.Block;
import org.bukkit.block.Chest;
import org.bukkit.block.Sign;
import org.bukkit.entity.Player;

import java.util.*;
import java.util.function.Function;

import static dev.abex.gov.bukkit.menu.CityPages.*;

/**
 * The city depot page behind the /c menu hub (our own code). Clicks run the existing /c shop depot create, link and
 * remove, so every rule stays in DepotCommands; a button the player can't use is greyed out with the reason. The
 * commands act on the block the player looks at, and nobody can look around with a window open, so a click while not
 * looking at the right block closes the window and says what to look at.
 */
public final class DepotPages {
    public static final String TIP = "Depot: one shared chest for the whole city. Members put goods in it; shops linked to it sell those goods and pay each supplier a share. Only the supplier can take their own goods back. To start, look at an empty chest or barrel inside the city and click Create; shop owners look at their shop and click Link.";

    private final MenuHost host;
    private final LandBook book;
    private final Settlements settle;
    private final Governments gov;
    private final CityPages pages;
    private final GovData data;
    /** The block the player looks at (CityMenu passes the same lookup /c shop uses). */
    private final Function<Player, Block> looking;

    public DepotPages(MenuHost host, LandBook book, Settlements settle, Governments gov, CityPages pages, GovData data, Function<Player, Block> looking) {
        this.host = host; this.book = book; this.settle = settle; this.gov = gov; this.pages = pages; this.data = data; this.looking = looking;
    }

    // ---- what the core holds ----

    /** The city's depot, or null. */
    public Depot depotOf(Land c) {
        return data.depots.values().stream().filter(d -> c.name.equalsIgnoreCase(d.city)).findFirst().orElse(null);
    }

    /** "x 2, y 64, z 2 in world" from a depot key "world:x:y:z". */
    public static String where(String key) {
        String[] k = key.split(":");
        return k.length < 4 ? key : "x " + k[1] + ", y " + k[2] + ", z " + k[3] + " in " + k[0];
    }

    static String key(Block b) { return b.getWorld().getName() + ":" + b.getX() + ":" + b.getY() + ":" + b.getZ(); }

    private static String pretty(String material) { return material.toLowerCase(Locale.ROOT).replace('_', ' '); }

    private List<Shop> linked(Depot d) { return data.shops.values().stream().filter(s -> d.key.equals(s.depot)).toList(); }

    /** The player's own shops in this city (the ones they can link). */
    private List<Shop> ownShops(Player p, Land c) {
        return data.shops.values().stream().filter(s -> !s.admin() && p.getUniqueId().equals(s.owner) && s.chunk != null && c.chunks.contains(s.chunk)
                && (s.city == null || s.city.equalsIgnoreCase(c.name))).toList();
    }

    /** Lines about the depot: where, size, goods, suppliers and linked shops. */
    public List<String> describe(Depot d, Player p) {
        List<String> lines = new ArrayList<>();
        lines.add("At " + where(d.key));
        lines.add(d.blocks.size() > 1 ? "A double chest" : "One container");
        Map<String, Integer> byMaterial = new TreeMap<>();
        Set<UUID> suppliers = new HashSet<>();
        int total = 0, mine = 0;
        for (Depot.Entry e : d.entries) {
            byMaterial.merge(e.material(), e.count(), Integer::sum);
            suppliers.add(e.supplier());
            total += e.count();
            if (e.supplier().equals(p.getUniqueId())) mine += e.count();
        }
        if (total == 0) lines.add("Empty: no goods yet");
        else {
            lines.add("Holds " + total + (total == 1 ? " item" : " items") + " from " + suppliers.size() + (suppliers.size() == 1 ? " supplier" : " suppliers"));
            byMaterial.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed()).limit(5)
                    .forEach(e -> lines.add("  " + e.getValue() + " " + pretty(e.getKey())));
            if (byMaterial.size() > 5) lines.add("  and " + (byMaterial.size() - 5) + " more kinds");
            lines.add("Yours: " + mine + (mine == 1 ? " item" : " items"));
        }
        int shops = linked(d).size();
        lines.add(shops == 0 ? "No shop is linked yet" : shops + (shops == 1 ? " shop sells from it" : " shops sell from it"));
        return lines;
    }

    /** Why this city can't have a depot at all (null = it can). */
    public String whyNoDepot(Land c) {
        if (c.ruinedAt > 0) return c.name + " is in ruins; reclaim it first.";
        if (book.depotAllowed(c)) return null;
        if (gov != null && gov.typeOf(c) == Governments.Type.HORDE) return "A horde has no depot. Change the government to settle first.";
        String type = settle == null ? "settlement" : settle.typeOf(c).label();
        return c.name + " is a " + type + ": only a city has a depot. Upgrade it on the Settlement page.";
    }

    private Block target(Player p) {
        try { return looking == null ? null : looking.apply(p); } catch (RuntimeException e) { return null; }
    }

    private static boolean container(Block b) { return b != null && (b.getState() instanceof Chest || b.getState() instanceof Barrel); }

    private static boolean isDepot(Depot d, Block b) {
        if (b == null) return false;
        String k = key(b);
        return d.key.equals(k) || d.blocks.contains(k);
    }

    private void tell(Player p, String text) { p.closeInventory(); host.say(p, text); }

    // ---- hub button ----

    /** Hub button: the depot and where it is, or how to make one. */
    public void hubButton(Gui g, int slot, Player p, Land c) {
        Depot d = depotOf(c);
        List<String> lore = new ArrayList<>();
        if (d == null) { lore.add("No depot yet"); lore.add("A shared chest your shops sell from"); }
        else {
            lore.add("At " + where(d.key));
            int total = d.entries.stream().mapToInt(Depot.Entry::count).sum();
            lore.add(total == 0 ? "Empty" : "Holds " + total + (total == 1 ? " item" : " items"));
        }
        g.set(slot, Gui.item(Material.CHEST, "Depot", lore), this::depot);
    }

    // ---- the page ----

    public void depot(Player p) {
        Land c = pages.cityOf(p);
        if (c == null) { tell(p, "You aren't in a city."); return; }
        Depot d = depotOf(c);
        String no = whyNoDepot(c);
        Gui g = new Gui(4, "Depot of " + c.name);
        if (d != null) g.set(4, Gui.item(Material.CHEST, "Depot of " + c.name, describe(d, p)), null);
        else g.set(4, Gui.item(Material.CHEST, "No depot yet", no != null ? List.of(no)
                : List.of("Make one at an empty chest or barrel", "inside " + c.name + ", away from any shop.")), null);

        // create
        String createWhy = no != null ? no : d != null ? c.name + " already has a depot (at " + where(d.key) + ")." : null;
        button(g, 11, createWhy == null, Material.CHEST, "Create the depot", createWhy == null ? "" : createWhy, q -> {
                    if (!container(target(q))) { tell(q, "Look at an empty chest or barrel inside " + c.name + " first, then open the menu and click Create the depot again."); return; }
                    run("shop depot create").accept(q);
                }, "Look at an empty chest or barrel", "inside the city before you open the menu");

        // link
        List<Shop> own = ownShops(p, c);
        String linkWhy = no != null ? no : d == null ? "Create the depot first." : own.isEmpty() ? "You own no shop in " + c.name + " to link." : null;
        long linkedMine = d == null ? 0 : own.stream().filter(s -> d.key.equals(s.depot)).count();
        button(g, 13, linkWhy == null, Material.LEAD, "Link a shop", linkWhy == null ? "" : linkWhy, q -> {
                    Block b = target(q);
                    if (!container(b) && !(b != null && b.getState() instanceof Sign)) { tell(q, "Look at your shop's chest or sign first, then open the menu and click Link a shop again."); return; }
                    run("shop depot link").accept(q);
                }, "The shop then sells depot goods", "and pays each supplier a share",
                "Your shops linked: " + linkedMine + " of " + own.size(), "Look at your shop before you open the menu");

        // remove
        int left = d == null ? 0 : d.entries.stream().mapToInt(Depot.Entry::count).sum();
        String removeWhy = d == null ? "There is no depot to remove." : left > 0 ? "Suppliers must take back all their goods first (" + left + (left == 1 ? " item" : " items") + " left)." : null;
        button(g, 15, removeWhy == null, Material.BARRIER, "Remove the depot", removeWhy == null ? "" : removeWhy, q -> {
                    if (!isDepot(d, target(q))) { tell(q, "Look at the depot chest (at " + where(d.key) + ") first, then open the menu and click Remove the depot again."); return; }
                    int shops = linked(d).size();
                    pages.confirm(q, "remove the depot", List.of("The chest at " + where(d.key) + " becomes a plain container.",
                            shops == 0 ? "No shop is linked to it." : shops + (shops == 1 ? " shop is" : " shops are") + " unlinked."), run("shop depot remove"), this::depot);
                }, "Only when it is empty", "Look at the depot chest before you open the menu");

        back(g, host::openHub);
        open(p, g);
        host.tip(p, "menu-depot", TIP);
    }
}
