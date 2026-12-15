package dev.abex.gov.bukkit.menu;

import dev.abex.gov.core.*;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;

import java.util.*;

import static dev.abex.gov.bukkit.menu.CityPages.*;

/**
 * Government, upgrade and rename pages behind the /c menu hub (our own code). Clicks run the existing /c commands
 * (gov, heir, oligarch, revolt, camp, upgrade, downgrade, rename), so every rule stays in core; buttons the player
 * can't use are greyed out with the reason. See docs/menu-map.md.
 */
public final class GovPages {
    public static final String GOV_TIP = "Government: how your city is ruled. Click a type to see what it does and what a change costs; the owner confirms. Buttons for the heir, oligarchs, revolt and camp only show for the type they belong to. Greyed buttons say why you can't use them.";
    public static final String UPGRADE_TIP = "Settlement: a new city starts as a camp, then grows into a village and a city. This page lists what is met and what is still missing. Downgrading first shows what it would cost.";
    public static final String RENAME_TIP = "Rename: gives the city a display name (spaces allowed); the plain name still works in commands. It costs treasury money and has a cooldown.";

    private final MenuHost host;
    private final LandBook book;
    private final Governments gov;
    private final Settlements settle;
    private final CityPages pages;
    private final GovData data;
    /** Set by CityMenu from config rename.city-cost and rename.cooldown-days. */
    public double renameCost = 500;
    public long renameCooldownMillis = 7 * 86_400_000L;

    public GovPages(MenuHost host, LandBook book, Governments gov, Settlements settle, CityPages pages, GovData data) {
        this.host = host; this.book = book; this.gov = gov; this.settle = settle; this.pages = pages; this.data = data;
    }

    private Land city(Player p) { return pages.cityOf(p); }

    private static boolean owner(Land c, Player p) { return p.getUniqueId().equals(c.owner); }

    private static String onlyOwner(Land c) { return "Only the owner (" + name(c.owner) + ") can do this."; }

    private static String days(long ms) { return (ms / 86_400_000L) + (ms / 86_400_000L == 1 ? " day" : " days"); }

    // ---- hub buttons ----

    /** Hub buttons: Government, Upgrade (shows the settlement type) and Rename. */
    public void hubButtons(Gui g, int govSlot, int upSlot, int renameSlot, Player p, Land c) {
        g.set(govSlot, Gui.item(Material.GOLDEN_HELMET, "Government", c.name + " is " + a(gov.typeOf(c).label()) + " " + gov.typeOf(c).label(), "Types, heir, oligarchs, revolt"), this::government);
        g.set(upSlot, Gui.item(Material.EMERALD_BLOCK, "Settlement", c.name + " is a " + settle.typeOf(c).label(), "Upgrade or downgrade"), this::upgrade);
        renameButton(g, renameSlot, p, c);
    }

    public void renameButton(Gui g, int slot, Player p, Land c) {
        String cost = "Costs " + money(renameCost) + " from the treasury, every " + days(renameCooldownMillis) + " at most";
        button(g, slot, owner(c, p) && c.ruinedAt == 0, Material.NAME_TAG, "Rename " + c.name, c.ruinedAt > 0 ? c.name + " is in ruins; reclaim it first." : onlyOwner(c),
                q -> { host.tip(q, "menu-rename", RENAME_TIP);
                    pages.prompt.ask(q, "New name for " + c.name + "? Spaces are fine; a plain name goes back to the original.", a -> q.performCommand("c rename " + a)); },
                "Shows " + (c.displayName == null ? "the plain name now" : c.shown() + " now"), cost);
    }

    // ---- government ----

    private static Material icon(Governments.Type t) {
        return switch (t) { case KINGDOM -> Material.GOLDEN_HELMET; case REPUBLIC -> Material.PAPER; case OLIGARCHY -> Material.LECTERN;
            case DICTATORSHIP -> Material.NETHERITE_SWORD; case HORDE -> Material.CAMPFIRE; };
    }

    /** What a type does, in short lines with the configured numbers. */
    public List<String> describe(Governments.Type t) {
        var s = gov.settings();
        return switch (t) {
            case KINGDOM -> List.of("The owner rules and names an heir.", "The heir takes over if the ruler steps down or is away " + days(s.heirInactiveMillis()) + ".", "No elections.");
            case REPUBLIC -> List.of("The owner is elected by the members.", "Elections work as usual.");
            case OLIGARCHY -> List.of(s.oligarchsMin() + "-" + s.oligarchsMax() + " oligarchs decide together:", "withdraw, war, tax and claims need a majority.",
                    "Upkeep x" + s.oligarchyUpkeepMult() + ", tax cap x" + s.oligarchyTaxCapMult() + ".");
            case DICTATORSHIP -> List.of("War cost x" + s.dictatorWarCostMult() + ", notice x" + s.dictatorNoticeMult() + ", tax cap x" + s.dictatorTaxCapMult() + ".",
                    Math.round(s.revoltShare() * 100) + "% of the members can revolt: then it is a republic.");
            case HORDE -> List.of("At most " + s.hordeMaxChunks() + " chunks, no upkeep, no lots, estates or depot.", "War cost x" + s.hordeWarCostMult() + ", war score x" + s.hordeScoreMult() + ".",
                    "The camp moves for " + money(s.hordeMoveCost()) + ".");
        };
    }

    /** Why the owner can't switch to this type right now (null = can). Mirrors Governments.set without changing anything. */
    public String whyNot(Player p, Land c, Governments.Type t, long now) {
        var s = gov.settings();
        if (!owner(c, p)) return onlyOwner(c);
        if (c.ruinedAt > 0) return c.name + " is in ruins; reclaim it first.";
        if (gov.typeOf(c) == t) return c.name + " is " + a(t.label()) + " " + t.label() + " already.";
        if (c.govChangedAt != null && now - c.govChangedAt < s.changeCooldownMillis())
            return "The government can change again in " + ((s.changeCooldownMillis() - (now - c.govChangedAt) + 3_599_999L) / 3_600_000L) + " hours.";
        if (data.elections.values().stream().anyMatch(e -> e.land.equalsIgnoreCase(c.name) && e.state == Election.State.OPEN)) return "Finish or cancel the open election first.";
        if (t == Governments.Type.OLIGARCHY && gov.oligarchsOf(c).size() < s.oligarchsMin())
            return "Needs " + s.oligarchsMin() + "-" + s.oligarchsMax() + " oligarchs (now " + gov.oligarchsOf(c).size() + "): name them first with the \"Add an oligarch\" button on this page (or /c oligarch add <member>).";
        if (t == Governments.Type.HORDE && c.chunks.size() > s.hordeMaxChunks()) return "A horde holds at most " + s.hordeMaxChunks() + " chunks (" + c.chunks.size() + " now).";
        if (t == Governments.Type.HORDE && (!c.lots.isEmpty() || !c.estates.isEmpty() || !c.plots.isEmpty())) return "A horde has no lots or estates: sell or dissolve them first.";
        if (s.changeCost() > 0 && c.balance < s.changeCost()) return "Changing the government costs " + money(s.changeCost()) + " from the treasury (now " + money(c.balance) + ").";
        return null;
    }

    private static String a(String word) { return "aeiou".indexOf(Character.toLowerCase(word.charAt(0))) >= 0 ? "an" : "a"; }
    private static String cap(String s) { return Character.toUpperCase(s.charAt(0)) + s.substring(1); }

    public void government(Player p) {
        Land c = city(p);
        if (c == null) { p.closeInventory(); host.say(p, "You aren't in a city."); return; }
        long now = System.currentTimeMillis();
        var s = gov.settings();
        Governments.Type cur = gov.typeOf(c);
        boolean own = owner(c, p);
        Gui g = new Gui(4, "Government of " + c.name);
        List<String> info = new ArrayList<>();
        info.add(cap(a(cur.label())) + " " + cur.label() + ".");
        info.addAll(describe(cur));
        info.add("A change costs " + money(s.changeCost()) + " from the treasury, once every " + days(s.changeCooldownMillis()) + ".");
        if (c.govChangedAt != null && now - c.govChangedAt < s.changeCooldownMillis())
            info.add("Next change in " + ((s.changeCooldownMillis() - (now - c.govChangedAt) + 3_599_999L) / 3_600_000L) + " hours.");
        g.set(4, Gui.item(icon(cur), c.name, info), null);
        int slot = 9;
        for (Governments.Type t : Governments.Type.values()) {
            String why = whyNot(p, c, t, now);
            List<String> lore = new ArrayList<>(describe(t));
            lore.add("Change: " + money(s.changeCost()) + ", then " + days(s.changeCooldownMillis()) + " cooldown.");
            String name = (t == cur ? "Now: " : "Become " + a(t.label()) + " ") + t.label();
            if (t == cur) g.set(slot, Gui.item(icon(t), name, lore), null);
            else if (why != null) g.set(slot, Gui.locked(icon(t), name, why), null);
            else g.set(slot, Gui.item(icon(t), name, lore), q -> confirmChange(q, c, t));
            slot++;
            if (slot == 14) slot = 15;
        }
        // type-specific buttons, only for the type they belong to
        String ownerOnly = onlyOwner(c);
        switch (cur) {
            case KINGDOM -> {
                g.set(19, Gui.item(Material.PLAYER_HEAD, "Heir", c.heir == null ? "No heir named" : "Heir: " + name(c.heir)), null);
                button(g, 20, own, Material.NAME_TAG, "Name an heir", ownerOnly, q -> heirs(q, 0), "Takes over when you step down or stay away");
                button(g, 21, own && c.heir != null, Material.BARRIER, "Clear the heir", own ? "No heir is named." : ownerOnly, runThen("heir none", this::government));
                button(g, 22, own && c.heir != null && c.members.containsKey(c.heir), Material.OAK_DOOR, "Step down", own ? "Name an heir first." : ownerOnly,
                        q -> pages.confirm(q, "step down as ruler", List.of(name(c.heir) + " becomes the owner.", "You stay a member."), run("heir step-down"), this::government));
            }
            case OLIGARCHY -> {
                var council = gov.oligarchsOf(c);
                g.set(19, Gui.item(Material.LECTERN, "Oligarchs " + council.size() + " of " + s.oligarchsMax(),
                        council.stream().map(CityPages::name).toList()), null);
                button(g, 20, own && council.size() < s.oligarchsMax(), Material.EMERALD, "Add an oligarch", own ? "An oligarchy has at most " + s.oligarchsMax() + " oligarchs." : ownerOnly,
                        q -> oligarchs(q, 0, true), "From the members");
                button(g, 21, own && council.size() > s.oligarchsMin(), Material.REDSTONE, "Remove an oligarch", own ? "An oligarchy needs at least " + s.oligarchsMin() + " oligarchs." : ownerOnly,
                        q -> oligarchs(q, 0, false), "They stay members");
                // decisions another oligarch asked for and this one has not approved yet
                int ask = 23;
                for (var e : c.proposals.entrySet()) {
                    var pr = e.getValue();
                    if (ask > 25 || pr.expires <= now || pr.command == null || !council.contains(p.getUniqueId()) || pr.approvals.contains(p.getUniqueId())) continue;
                    String command = pr.command;
                    g.set(ask++, Gui.item(Material.LIME_DYE, "Approve: " + Governments.describeDecision(e.getKey()), List.of(pr.approvals.size() + " approved so far.", "Click to approve.")), runThen(command, this::government));
                }
            }
            case DICTATORSHIP -> {
                boolean member = c.members.containsKey(p.getUniqueId());
                String why = !member ? "Only members can revolt." : own ? "The dictator does not revolt against themself."
                        : c.members.size() < s.revoltMinMembers() ? "A revolt needs a city of at least " + s.revoltMinMembers() + " members." : null;
                g.set(19, Gui.item(Material.PAPER, "Revolt", c.revolts.size() + " joined so far"), null);
                button(g, 20, why == null, Material.TNT, "Join a revolt", why == null ? "" : why,
                        q -> pages.confirm(q, "join a revolt", List.of("When " + Math.round(s.revoltShare() * 100) + "% of the other members join within " + days(s.revoltWindowMillis()) + ",",
                                c.name + " becomes a republic."), run("revolt"), this::government));
            }
            case HORDE -> {
                boolean here = book.landAt(chunk(p.getLocation())).isEmpty();
                String why = !own ? ownerOnly : !here ? "Stand on free land to move the camp there." : c.balance < s.hordeMoveCost() ? "Moving the camp costs " + money(s.hordeMoveCost()) + " from the treasury." : null;
                button(g, 19, why == null, Material.CAMPFIRE, "Move the camp here", why == null ? "" : why,
                        q -> pages.confirm(q, "move the camp here", List.of(money(s.hordeMoveCost()) + " from the treasury (now " + money(c.balance) + ").", "The horde settles on the chunk you stand on."),
                                run("camp"), this::government), "Costs " + money(s.hordeMoveCost()));
            }
            default -> { }
        }
        if (cur != Governments.Type.OLIGARCHY) { // an oligarchy needs 3 oligarchs before the change, so the owner can name them in any type
            var council = gov.oligarchsOf(c);
            button(g, 24, own && council.size() < s.oligarchsMax(), Material.EMERALD, "Add an oligarch", own ? "An oligarchy has at most " + s.oligarchsMax() + " oligarchs." : ownerOnly,
                    q -> oligarchs(q, 0, true), "Oligarchs now " + council.size() + " of " + s.oligarchsMax() + "; an oligarchy needs " + s.oligarchsMin());
        }
        back(g, host::openHub);
        open(p, g);
        host.tip(p, "menu-gov", GOV_TIP);
    }

    private void confirmChange(Player p, Land c, Governments.Type t) {
        var s = gov.settings();
        List<String> d = new ArrayList<>();
        d.add(money(s.changeCost()) + " from the treasury (now " + money(c.balance) + ").");
        d.add("Then " + days(s.changeCooldownMillis()) + " before it can change again.");
        d.addAll(describe(t));
        pages.confirm(p, "become " + a(t.label()) + " " + t.label(), d, run("gov " + t.label()), this::government);
    }

    private void heirs(Player p, int page) {
        Land c = city(p);
        if (c == null || !owner(c, p)) { government(p); return; }
        Gui g = new Gui(6, "Name an heir");
        List<UUID> list = c.members.keySet().stream().filter(u -> !u.equals(c.owner)).sorted(Comparator.comparing(CityPages::name, String.CASE_INSENSITIVE_ORDER)).toList();
        list(g, list, page, u -> Map.entry(Gui.head(Bukkit.getOfflinePlayer(u), name(u), List.of(u.equals(c.heir) ? "The heir now" : "Click to name " + name(u) + " heir")),
                runThen("heir " + name(u), this::government)), n -> q -> heirs(q, n));
        back(g, this::government);
        open(p, g);
    }

    private void oligarchs(Player p, int page, boolean add) {
        Land c = city(p);
        if (c == null || !owner(c, p)) { government(p); return; }
        Gui g = new Gui(6, add ? "Add an oligarch" : "Remove an oligarch");
        var council = gov.oligarchsOf(c);
        List<UUID> list = c.members.keySet().stream().filter(u -> !u.equals(c.owner) && council.contains(u) != add)
                .sorted(Comparator.comparing(CityPages::name, String.CASE_INSENSITIVE_ORDER)).toList();
        list(g, list, page, u -> Map.entry(Gui.head(Bukkit.getOfflinePlayer(u), name(u), List.of(add ? "Click to make " + name(u) + " an oligarch" : "Click to remove " + name(u) + " as oligarch")),
                runThen("oligarch " + (add ? "add " : "remove ") + name(u), this::government)), n -> q -> oligarchs(q, n, add));
        back(g, this::government);
        open(p, g);
    }

    // ---- upgrade / downgrade ----

    /** The next settlement type, or null at the top (a horde stays a camp). */
    private Settlements.Type nextOf(Land c) {
        return switch (settle.typeOf(c)) { case CAMP -> Settlements.Type.VILLAGE; case VILLAGE -> Settlements.Type.CITY; default -> null; };
    }

    private Settlements.Type prevOf(Land c) {
        return switch (settle.typeOf(c)) { case CITY -> Settlements.Type.VILLAGE; case VILLAGE -> Settlements.Type.CAMP; default -> null; };
    }

    /** The requirement rows of the next step: "ok: ..." met, "missing: ..." not met. */
    public List<String> requirementRows(Land c) {
        Settlements.Type to = nextOf(c);
        if (to == null) return List.of();
        var s = settle.settings();
        List<String> missing = settle.requirements(c);
        List<String> rows = new ArrayList<>();
        int members = to == Settlements.Type.VILLAGE ? s.villageMinMembers() : s.cityMinMembers();
        double cost = to == Settlements.Type.VILLAGE ? s.toVillageCost() : s.toCityCost();
        rows.add(row(missing, "Members", c.members.size() + " of " + members));
        if (to == Settlements.Type.CITY) rows.add(row(missing, "Chunks", c.chunks.size() + " of " + s.cityMinChunks()));
        rows.add(row(missing, "Treasury", money(c.balance) + " of " + money(cost)));
        return rows;
    }

    private static String row(List<String> missing, String label, String figures) {
        boolean miss = missing.stream().anyMatch(m -> m.startsWith(label + ":"));
        return (miss ? "Missing: " : "Met: ") + label.toLowerCase(Locale.ROOT) + " " + figures;
    }

    public void upgrade(Player p) {
        Land c = city(p);
        if (c == null) { p.closeInventory(); host.say(p, "You aren't in a city."); return; }
        var s = settle.settings();
        Settlements.Type cur = settle.typeOf(c), to = nextOf(c), down = prevOf(c);
        boolean own = owner(c, p), horde = gov.typeOf(c) == Governments.Type.HORDE;
        Gui g = new Gui(3, "Settlement of " + c.name);
        List<String> info = new ArrayList<>();
        info.add("A " + cur.label() + ".");
        switch (cur) {
            case CAMP -> info.add(horde ? "A horde stays a camp; change the government to settle." : "Up to " + s.campMaxChunks() + " chunks, no upkeep, no lots, no depot. Empty for " + days(s.campDecayMillis()) + " it turns back into free land.");
            case VILLAGE -> info.add("Up to " + s.villageMaxChunks() + " chunks, lots, upkeep x" + s.villageUpkeepMult() + ", no depot.");
            case CITY -> info.add("Full features, depots. A realm capital gets more.");
            case CAPITAL -> info.add("The realm capital: bonus claims and outposts.");
        }
        g.set(4, Gui.item(Material.EMERALD_BLOCK, c.name, info), null);
        if (to != null && !horde) {
            double cost = to == Settlements.Type.VILLAGE ? s.toVillageCost() : s.toCityCost();
            List<String> lines = new ArrayList<>(requirementRows(c));
            lines.add("Costs " + money(cost) + " from the treasury.");
            g.set(11, Gui.item(Material.PAPER, "Becoming a " + to.label(), lines), null);
            List<String> missing = settle.requirements(c);
            String why = !own ? onlyOwner(c) : c.ruinedAt > 0 ? c.name + " is in ruins." : missing.isEmpty() ? null : "Still missing: " + String.join("; ", missing) + ".";
            button(g, 13, why == null, Material.LIME_CONCRETE, "Upgrade to " + to.label(), why == null ? "" : why,
                    q -> {
                        List<String> d = new ArrayList<>(List.of(money(cost) + " from the treasury (now " + money(c.balance) + ")."));
                        double war = host.wars() == null ? 0 : host.wars().cost(c);
                        if (to == Settlements.Type.CITY && c.balance - cost < war)
                            d.add("Warning: after paying, the treasury (" + money(c.balance - cost) + ") is under what a war costs (about " + money(war) + "). Deposit more before you declare one.");
                        pages.confirm(q, "upgrade " + c.name + " to a " + to.label(), d, run("upgrade"), this::upgrade);
                    });
        } else {
            g.set(11, Gui.item(Material.PAPER, horde ? "A horde stays a camp" : "Top of the ladder", horde ? "Change the government to settle." : cur == Settlements.Type.CAPITAL ? "A capital is the top settlement." : "Make it a realm capital for more."), null);
        }
        if (down != null) {
            String why = !own ? onlyOwner(c) : null;
            button(g, 15, why == null, Material.RED_CONCRETE, "Downgrade to " + down.label(), why == null ? "" : why,
                    q -> pages.confirm(q, "downgrade " + c.name + " to a " + down.label(), CityPages.wrap(settle.downgradeWarning(c)), run("downgrade confirm"), this::upgrade),
                    "Shows what it costs first");
        } else if (cur == Settlements.Type.CAPITAL) g.set(15, Gui.locked(Material.RED_CONCRETE, "Downgrade", "A capital cannot be downgraded; move the realm capital first."), null);
        back(g, host::openHub);
        open(p, g);
        host.tip(p, "menu-upgrade", UPGRADE_TIP);
    }
}
