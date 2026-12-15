package dev.abex.gov.bukkit.menu;

import dev.abex.gov.core.*;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;

import java.util.*;

import static dev.abex.gov.bukkit.menu.CityPages.*;

/**
 * Estate pages behind the /c menu hub: the estate you stand in (spawn, treasury, public spawn, fee, trust, give,
 * unclaim, delete), and making or growing an estate from a city chunk. Clicks run the existing /c estate commands;
 * buttons the player can't use are greyed out with the reason. See docs/menu-map.md.
 */
public final class EstatePages {
    private final MenuHost host;
    private final LandBook book;
    private final CityPages pages;

    public EstatePages(MenuHost host, LandBook book, CityPages pages) {
        this.host = host; this.book = book; this.pages = pages;
    }

    public Estate here(Player p) { return book.estateAt(chunk(p.getLocation())).orElse(null); }

    private boolean owner(Estate e, Player p) { return e.owner.equals(p.getUniqueId()); }

    private boolean manager(Estate e, Player p) { return owner(e, p) || book.has(book.placeCity(e.name), p.getUniqueId(), Perm.PLOTS); }

    private String onlyOwner(Estate e) { return "Only the estate owner (" + name(e.owner) + ") can do this."; }

    private static final int[] SIDES = {1, 0, -1, 0, 0, 1, 0, -1};

    /** Estates touching the chunk the player stands in that they may grow. */
    public List<Estate> touching(Player p) {
        ChunkPos c = chunk(p.getLocation());
        List<Estate> out = new ArrayList<>();
        for (int i = 0; i < SIDES.length; i += 2)
            book.estateAt(new ChunkPos(c.world(), c.x() + SIDES[i], c.z() + SIDES[i + 1])).filter(e -> manager(e, p)).ifPresent(e -> { if (!out.contains(e)) out.add(e); });
        return out;
    }

    // ---- the estate you stand in ----

    public void estate(Player p) {
        Estate e = here(p);
        if (e == null) { host.openHub(p); return; }
        boolean own = owner(e, p), manage = manager(e, p);
        boolean pub = e.flags.getOrDefault("public", false);
        Gui g = new Gui(3, "Estate " + e.name);
        List<String> info = new ArrayList<>(List.of("Owner " + name(e.owner), "City " + book.placeCity(e.name).name, "Chunks " + e.chunks.size(),
                "Visitor fee " + money(e.spawnFee) + ", spawn " + (pub ? "public" : "private")));
        if (own) info.add("Treasury " + money(e.balance));
        g.set(4, Gui.item(Material.OAK_SIGN, e.name, info), null);
        g.set(9, Gui.item(Material.ENDER_PEARL, "Estate spawn", "Travel to " + e.name), run("spawn " + e.name));
        g.set(10, Gui.item(Material.GOLD_NUGGET, "Deposit", "Into the estate treasury"),
                q -> pages.prompt.ask(q, "How much to deposit into " + e.name + "?", a -> q.performCommand("c estate deposit " + a)));
        button(g, 11, own, Material.IRON_NUGGET, "Withdraw", onlyOwner(e),
                q -> pages.prompt.ask(q, "How much to withdraw from " + e.name + "?", a -> q.performCommand("c estate withdraw " + a)), "Balance " + money(e.balance));
        button(g, 12, own, Material.BOOK, "Ledger", onlyOwner(e), run("estate treasury"), "The last 10 payments");
        button(g, 13, own, pub ? Material.LIME_DYE : Material.GRAY_DYE, "Public spawn: " + (pub ? "on" : "off"), onlyOwner(e),
                runThen("estate flag public " + (pub ? "off" : "on"), this::estate), pub ? "Anyone can travel here" : "Only you and trusted players");
        button(g, 14, own, Material.EMERALD, "Visitor fee", onlyOwner(e),
                q -> pages.prompt.ask(q, "Visitor fee for " + e.name + "? (0 for none)", a -> q.performCommand("c estate fee " + a)), "Now " + money(e.spawnFee));
        button(g, 15, own, Material.RED_BED, "Set spawn here", onlyOwner(e), run("estate setspawn"), "Must be inside the estate");
        button(g, 16, own, Material.PLAYER_HEAD, "Trusted players", onlyOwner(e), q -> trust(q, 0), e.trusted.size() + " trusted", "They can build here");
        button(g, 20, own, Material.NAME_TAG, "Give the estate", onlyOwner(e), q -> give(q, 0), "To another city member");
        String noManage = "Only the estate owner or the city's lot managers can do this.";
        boolean spawnChunk = e.spawn != null && e.spawn.chunk().equals(chunk(p.getLocation()));
        button(g, 22, manage && e.chunks.size() > 1 && !spawnChunk, Material.SHEARS, "Give this chunk back",
                !manage ? noManage : e.chunks.size() <= 1 ? "This is the last chunk; delete the estate instead." : "Move the estate spawn off this chunk first.",
                q -> pages.confirm(q, "give this chunk back", List.of("The chunk returns to " + book.placeCity(e.name).name + "."), run("estate unclaim"), this::estate));
        button(g, 24, manage, Material.TNT, "Delete " + e.name, noManage,
                q -> pages.confirm(q, "delete " + e.name, List.of("Every chunk returns to the city.", money(e.balance) + " goes back to " + name(e.owner) + "."),
                        run("estate delete " + e.name), this::estate));
        back(g, host::openHub);
        open(p, g);
        host.tip(p, "menu-estate", ESTATE_TIP);
    }

    public static final String ESTATE_TIP = "Estate: a named piece of a city owned by one member, with its own spawn, treasury and trusted builders. Greyed buttons are for the owner; hover them to see why.";

    public void trust(Player p, int page) {
        Estate e = here(p);
        if (e == null || !owner(e, p)) { estate(p); return; }
        Land city = book.placeCity(e.name);
        Gui g = new Gui(6, "Trust in " + e.name);
        List<UUID> list = city.members.keySet().stream().filter(u -> !u.equals(e.owner))
                .sorted(Comparator.comparing(CityPages::name, String.CASE_INSENSITIVE_ORDER)).toList();
        list(g, list, page, u -> {
            boolean t = e.trusted.contains(u);
            return Map.entry(Gui.head(Bukkit.getOfflinePlayer(u), name(u), List.of(t ? "Trusted: can build here" : "Not trusted", t ? "Click to untrust" : "Click to trust")),
                    runThen("estate " + (t ? "untrust " : "trust ") + name(u), q -> trust(q, page)));
        }, n -> q -> trust(q, n));
        back(g, this::estate);
        open(p, g);
    }

    public void give(Player p, int page) {
        Estate e = here(p);
        if (e == null || !owner(e, p)) { estate(p); return; }
        Land city = book.placeCity(e.name);
        Gui g = new Gui(6, "Give " + e.name + " to");
        List<UUID> list = city.members.keySet().stream().filter(u -> !u.equals(e.owner))
                .sorted(Comparator.comparing(CityPages::name, String.CASE_INSENSITIVE_ORDER)).toList();
        list(g, list, page, u -> Map.entry(Gui.head(Bukkit.getOfflinePlayer(u), name(u), List.of("Click to give")),
                q -> pages.confirm(q, "give " + e.name + " to " + name(u), List.of(name(u) + " owns it and its treasury (" + money(e.balance) + ")."),
                        run("estate give " + name(u)), q2 -> give(q2, page))), n -> q -> give(q, n));
        back(g, this::estate);
        open(p, g);
    }

    // ---- from a city chunk: make an estate or grow one ----

    /** Lot-page buttons: make an estate here, and add this chunk to a touching estate. */
    public void lotButtons(Gui g, int makeSlot, int growSlot, Player p, Land land) {
        boolean plots = book.has(land, p.getUniqueId(), Perm.PLOTS);
        String why = "Your role (" + land.members.getOrDefault(p.getUniqueId(), "visitor") + ") can't manage lots.";
        boolean free = !land.plots.containsKey(chunk(p.getLocation()).key());
        button(g, makeSlot, plots && free, Material.OAK_FENCE, "Make an estate", plots ? "Someone holds this chunk already." : why,
                q -> pages.prompt.ask(q, "Name the new estate.", n -> createFor(q, n.split("\\s+")[0], 0)), "A named place with its own spawn and treasury");
        List<Estate> near = touching(p);
        if (!near.isEmpty() && free) {
            Estate first = near.getFirst();
            g.set(growSlot, Gui.item(Material.OAK_FENCE_GATE, "Add to " + (near.size() == 1 ? first.name : "an estate"), "This chunk joins the touching estate"),
                    near.size() == 1 ? run("estate claim " + first.name) : q -> grow(q, near));
        }
    }

    private void grow(Player p, List<Estate> near) {
        Gui g = new Gui(3, "Add this chunk to");
        for (int i = 0; i < Math.min(9, near.size()); i++) {
            Estate e = near.get(i);
            g.set(9 + i, Gui.item(Material.OAK_FENCE_GATE, e.name, "Owner " + name(e.owner), "Chunks " + e.chunks.size()), run("estate claim " + e.name));
        }
        back(g, pages::lot);
        open(p, g);
    }

    /** Owner picker for a new estate. */
    public void createFor(Player p, String estateName, int page) {
        Land land = book.landAt(chunk(p.getLocation())).orElse(null);
        if (land == null) { host.openHub(p); return; }
        Gui g = new Gui(6, "Owner of " + estateName);
        List<UUID> list = land.members.keySet().stream().sorted(Comparator.comparing(CityPages::name, String.CASE_INSENSITIVE_ORDER)).toList();
        list(g, list, page, u -> Map.entry(Gui.head(Bukkit.getOfflinePlayer(u), name(u), List.of("Click to make " + name(u) + " the owner")),
                run("estate create " + estateName + " " + name(u))), n -> q -> createFor(q, estateName, n));
        back(g, pages::lot);
        open(p, g);
    }
}
