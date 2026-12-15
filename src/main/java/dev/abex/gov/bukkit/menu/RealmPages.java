package dev.abex.gov.bukkit.menu;

import dev.abex.gov.core.*;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;

import java.util.*;
import java.util.function.Consumer;

import static dev.abex.gov.bukkit.menu.CityPages.*;

/**
 * Realm pages behind the /c menu hub: found or join a realm, then cities, roles, treasury, relations, invites,
 * the ruler's charter and election, spawn settings. Clicks run the existing /c realm commands; buttons the player's
 * realm role can't use are greyed out with the reason. See docs/menu-map.md.
 */
public final class RealmPages {
    private final MenuHost host;
    private final LandBook book;
    private final RealmService realms;
    private final CityPages pages;
    private final double createCost;
    /** Set by CityMenu from config rename.realm-cost and rename.cooldown-days. */
    public double renameCost = 1000;
    public long renameCooldownMillis = 7 * 86_400_000L;

    public RealmPages(MenuHost host, LandBook book, RealmService realms, CityPages pages, double createCost) {
        this.host = host; this.book = book; this.realms = realms; this.pages = pages; this.createCost = createCost;
    }

    private static final String[] RELATIONS = {"ally", "truce", "neutral", "enemy"};

    private boolean can(Realm r, Player p, Perm perm) { return realms.has(r, p.getUniqueId(), perm); }

    private String roleOf(Realm r, UUID u) {
        if (u.equals(realms.ruler(r))) return realms.roles().top();
        String role = r.roles.get(u);
        return role == null ? "no realm role" : role;
    }

    /** Lore for a locked button: the player's realm role and what it can't do. */
    private String cant(Realm r, Player p, String what) { return "Your realm role (" + roleOf(r, p.getUniqueId()) + ") can't " + what + "."; }

    private boolean ruler(Realm r, Player p) { return p.getUniqueId().equals(realms.ruler(r)); }

    private String onlyRuler(Realm r) { return "Only the ruler (" + name(realms.ruler(r)) + ") can do this."; }

    /** The realm of the player's city (the one they stand in first), or null. */
    public Realm realmOf(Player p) {
        Land city = pages.cityOf(p);
        return city == null ? null : realms.ofCity(city.name).orElse(null);
    }

    /** Pending realm invites for a city, by realm name. */
    public List<String> invitesFor(Land city, long now) {
        List<String> out = new ArrayList<>();
        for (Realm r : realms.list())
            if (realms.data().realmInvites.getOrDefault(r.name.toLowerCase(Locale.ROOT) + "|" + city.name.toLowerCase(Locale.ROOT), 0L) > now) out.add(r.name);
        return out;
    }

    /** Hub button: the realm page, or the way into a realm when the city has none. */
    public void hubButton(Gui g, int slot, Player p, Land city) {
        Realm r = realms.ofCity(city.name).orElse(null);
        if (r != null) g.set(slot, Gui.item(Material.WHITE_BANNER, "Realm " + r.name, "Member cities " + r.cities.size() + ", capital " + r.capital,
                "Your realm role: " + roleOf(r, p.getUniqueId())), this::realm);
        else g.set(slot, Gui.item(Material.WHITE_BANNER, "Realm", city.name + " has no realm", "Found one, or answer an invite"), this::noRealm);
    }

    // ---- no realm yet ----

    public void noRealm(Player p) {
        Land city = pages.cityOf(p);
        if (city == null) { p.closeInventory(); host.say(p, "You aren't in a city."); return; }
        Gui g = new Gui(3, "Realms");
        boolean owner = p.getUniqueId().equals(city.owner);
        String onlyOwner = "Only the owner of " + city.name + " can do this.";
        button(g, 10, owner, Material.WHITE_BANNER, "Found a realm", onlyOwner,
                q -> pages.confirm(q, "found a realm", List.of(money(createCost) + " from the " + city.name + " treasury (" + money(city.balance) + ").",
                        city.name + " becomes the capital; you rule it.", "You pick the name in chat."),
                        q2 -> pages.prompt.ask(q2, "Name your new realm.", n -> q2.performCommand("c realm create " + n.split("\\s+")[0])), this::noRealm),
                "Costs " + money(createCost) + " from the city treasury");
        int slot = 12;
        for (String name : invitesFor(city, System.currentTimeMillis())) {
            if (slot > 16) break;
            if (owner) g.set(slot++, Gui.item(Material.WRITABLE_BOOK, "Invite from " + name, "Click to answer"), q -> invite(q, name));
            else g.set(slot++, Gui.locked(Material.WRITABLE_BOOK, "Invite from " + name, onlyOwner), null);
        }
        g.set(22, Gui.item(Material.COMPASS, "All realms", "Rulers, capitals, cities"), q -> all(q, 0));
        back(g, host::openHub);
        open(p, g);
        host.tip(p, "menu-realm", REALM_TIP);
    }

    private void invite(Player p, String realm) {
        Realm r = realms.realm(realm).orElse(null);
        if (r == null) { noRealm(p); return; }
        Gui g = new Gui(3, "Invite from " + r.name);
        g.set(4, Gui.item(Material.PAPER, r.name, "Ruler " + name(realms.ruler(r)), "Capital " + r.capital,
                "Member cities " + r.cities.size() + ", daily tax " + money(r.tax)), null);
        g.set(11, Gui.item(Material.LIME_CONCRETE, "Join " + r.name, "Your city pays the realm's daily tax"), run("realm accept " + r.name));
        g.set(15, Gui.item(Material.RED_CONCRETE, "Decline"), run("realm decline " + r.name));
        back(g, this::noRealm);
        open(p, g);
    }

    // ---- realm page ----

    public void realm(Player p) {
        Realm r = realmOf(p);
        if (r == null) { noRealm(p); return; }
        Land city = pages.cityOf(p);
        Gui g = new Gui(5, "Realm " + r.name);
        long now = System.currentTimeMillis();
        boolean elected = realms.charter(r).mode != Charter.Mode.NONE;
        g.set(4, Gui.item(Material.BOOK, r.name, "Ruler " + name(realms.ruler(r)), "Capital " + r.capital,
                "Daily tax " + money(r.tax) + ", charter " + (elected ? "elected" : "none"), "Your realm role: " + roleOf(r, p.getUniqueId()),
                r.board == null ? "No board" : "Board: " + r.board), null);
        g.set(10, Gui.item(Material.ENDER_PEARL, "Realm spawn", "Travel to " + r.name), run("realm spawn " + r.name));
        g.set(11, Gui.item(Material.BOOK, "Member cities", r.cities.size() + " cities", "Visit, kick, move the capital"), q -> cities(q, 0));
        button(g, 12, can(r, p, Perm.REALM_ROLES), Material.NAME_TAG, "Roles", cant(r, p, "set realm roles"), q -> members(q, 0), "Give members a realm role");
        g.set(13, Gui.item(Material.GOLD_INGOT, "Treasury", can(r, p, Perm.REALM_TREASURY) ? "Balance " + money(r.balance) : "Deposit into the realm"), this::treasury);
        int requests = realms.requests(r, now).size();
        g.set(14, Gui.item(Material.SHIELD, "Relations", "Ally, truce, neutral, enemy", requests > 0 ? requests + " request(s) waiting" : "No requests waiting"), q -> relations(q, 0));
        button(g, 15, can(r, p, Perm.REALM_INVITE), Material.WRITABLE_BOOK, "Invite a city", cant(r, p, "invite cities"), q -> inviteCity(q, 0), "Any city without a realm");
        g.set(16, Gui.item(Material.PAPER, "Ruler election", elected ? "Ballot and standing" : "Charter: none", "Sign or revoke the charter"), this::election);
        button(g, 19, can(r, p, Perm.REALM_SPAWN), Material.RED_BED, "Set spawn here", cant(r, p, "set the realm spawn"), run("realm setspawn"), "Must be in a member city");
        button(g, 20, can(r, p, Perm.REALM_SPAWN), r.publicSpawn ? Material.LIME_DYE : Material.GRAY_DYE, "Public spawn: " + (r.publicSpawn ? "on" : "off"),
                cant(r, p, "change the spawn"), runThen("realm flag public " + (r.publicSpawn ? "off" : "on"), this::realm), r.publicSpawn ? "Anyone can travel here" : "Members and allies only");
        button(g, 21, can(r, p, Perm.REALM_SPAWN), Material.EMERALD, "Visitor fee", cant(r, p, "set the visitor fee"),
                q -> pages.prompt.ask(q, "Visitor fee for the realm spawn? (0 for none)", a -> q.performCommand("c realm fee " + a)), "Now " + money(r.spawnFee));
        g.set(22, Gui.item(Material.OAK_SIGN, "Realm chat", "Switch your chat to the realm and back"), run("realm chat"));
        g.set(24, Gui.item(Material.COMPASS, "All realms", "Rulers, capitals, relations"), q -> all(q, 0));
        button(g, 23, can(r, p, Perm.REALM_RELATIONS), Material.OAK_HANGING_SIGN, "Realm board", cant(r, p, "set the realm board"),
                q -> pages.prompt.ask(q, "New board text for " + r.name + "? (type clear to remove it)", a -> q.performCommand("c realm board " + a)),
                r.board == null ? "No board yet" : "Now: " + r.board);
        button(g, 25, can(r, p, Perm.REALM_INVITE), r.open ? Material.LIME_DYE : Material.GRAY_DYE, "Open realm: " + (r.open ? "on" : "off"),
                cant(r, p, "open or close the realm"), runThen("realm open " + (r.open ? "off" : "on"), this::realm),
                r.open ? "Any city owner can join without an invite" : "Invited cities only");
        g.set(28, Gui.item(Material.SPYGLASS, "Who's online", "Realm members online now"), run("realm online"));
        button(g, 27, ruler(r, p), Material.NAME_TAG, "Rename " + r.name, onlyRuler(r),
                q -> { host.tip(q, "menu-realm-rename", RENAME_TIP); pages.prompt.ask(q, "New name for " + r.name + "? Spaces are fine; a plain name goes back to the original.", a -> q.performCommand("c realm rename " + a)); },
                "Shows " + r.shown() + " now", "Costs " + money(renameCost) + " from the realm treasury, every " + (renameCooldownMillis / 86_400_000L) + " days at most");
        realmWarButton(g, 29, r, p);
        if (ruler(r, p)) g.set(26, Gui.item(Material.TNT, "Delete " + r.name), q -> pages.confirm(q, "delete " + r.name,
                List.of("Every city leaves the realm.", money(r.balance) + " goes to " + r.capital + "."), run("realm delete"), this::realm));
        else if (city != null && p.getUniqueId().equals(city.owner) && !r.capital.equalsIgnoreCase(city.name))
            g.set(26, Gui.item(Material.OAK_DOOR, city.name + " leaves " + r.name), q -> pages.confirm(q, city.name + " leaves " + r.name,
                    List.of("Your city's members lose their realm roles."), run("realm leave confirm"), this::realm));
        back(g, host::openHub);
        open(p, g);
        host.tip(p, "menu-realm", REALM_TIP);
    }

    // ---- realm war ----

    public static final String WAR_TIP = "Realm war: the ruler declares war on another realm. Every city of both realms fights, the price is the city war cost for each city on the other side, paid from the realm treasury, and the list of cities is locked until the war ends. Hold the other realm's core (its capital's home chunk) for the hold time to win; chunks only break a tie. A city claiming 10-30 chunks from your land give you a Border claim: you can declare on that city alone. Your leader can let a city claim closer with /c realm allow <city>.";

    private void realmWarButton(Gui g, int slot, Realm r, Player p) {
        Wars wars = host.wars();
        if (wars == null) return;
        Optional<Wars.War> now = wars.realmWarOf(r.name);
        if (now.isPresent()) {
            Wars.War w = now.get();
            boolean mineAttacker = r.name.equalsIgnoreCase(w.attacker);
            button(g, slot, ruler(r, p), Material.TNT, "Realm war", onlyRuler(r),
                    q -> pages.confirm(q, "surrender the realm war", List.of(r.name + " gives up; the other realm wins the chest.", "Only the ruler can do this."), run("realm war surrender"), this::realm),
                    wars.describe(w, System.currentTimeMillis()), mineAttacker ? "Click to surrender (asks first)" : "Click to surrender (asks first)");
            return;
        }
        long when = System.currentTimeMillis();
        Result may = ruler(r, p) ? wars.realmMayDeclare(r, when) : Result.ok("");
        List<String> lore = new ArrayList<>(List.of("Declare war on another realm: every city of both realms fights",
                "Price: the city war cost for each city on the other side, from the realm treasury (" + money(r.balance) + ")",
                "Win by holding the other realm's core (capital home chunk) for the hold time"));
        for (String city : book.borderTargets(r.name, when)) lore.add("Border claim on " + city + ": you may declare on it");
        button(g, slot, ruler(r, p) && may.ok(), Material.TNT, "Realm war", ruler(r, p) ? may.message() : onlyRuler(r), this::realmWarTargets, lore.toArray(new String[0]));
    }

    public void realmWarTargets(Player p) { realmWarTargets(p, 0); }

    public void realmWarTargets(Player p, int page) {
        Realm r = realmOf(p);
        if (r == null) { noRealm(p); return; }
        Wars wars = host.wars();
        Gui g = new Gui(6, "Realm war on");
        long now = System.currentTimeMillis();
        List<Object> targets = new ArrayList<>(book.borderTargets(r.name, now));
        realms.list().stream().filter(o -> o != r).forEach(targets::add);
        list(g, targets, page, t -> {
            if (t instanceof String city) {
                double base = wars.settings().declareCost();
                String why = wars.realmWarOf(r.name).isPresent() ? r.shown() + " is already in a realm war." : r.balance < base ? "The realm treasury has " + money(r.balance) + "; this war costs " + money(base) + "." : null;
                if (why != null) return new AbstractMap.SimpleEntry<org.bukkit.inventory.ItemStack, Consumer<Player>>(Gui.item(Material.BARRIER, "Border claim on " + city, why), null);
                return Map.entry(Gui.item(Material.CROSSBOW, "Border claim on " + city, city + " claimed land near " + r.shown(), "Costs " + money(base) + " (base only) from the realm treasury"),
                        q -> pages.confirmWar(q, "declare war on " + city, List.of(money(base) + " from the realm treasury.", "Only " + city + " is attacked; no target limits apply.", "Notice first, then the war starts."), "realm war declare " + city, this::realm));
            }
            Realm o = (Realm) t;
            double cost = wars.realmCost(o);
            int fighting = wars.warCities(o).size();
            String why = wars.realmWarOf(o.name).isPresent() ? o.shown() + " is already in a realm war."
                    : realms.relation(r, o, now).equals("ally") ? o.shown() + " is an ally. End the alliance first."
                    : fighting == 0 ? o.shown() + " has no city that can be attacked."
                    : r.balance < cost ? "The realm treasury has " + money(r.balance) + "; this war costs " + money(cost) + "." : null;
            if (why != null) return new AbstractMap.SimpleEntry<org.bukkit.inventory.ItemStack, Consumer<Player>>(Gui.item(Material.BARRIER, o.shown(), why), null);
            return Map.entry(Gui.item(Material.IRON_SWORD, o.shown(), fighting + " cities fight on its side", "Costs " + money(cost) + " from the realm treasury"),
                    q -> pages.confirmWar(q, "declare war on " + o.shown(), List.of(money(cost) + " from the realm treasury (" + fighting + " cities).",
                            "All " + wars.warCities(r).size() + " cities of " + r.shown() + " and " + fighting + " of " + o.shown() + " go to war.",
                            "Notice first, then the war starts."), "realm war declare " + o.name, this::realm));
        }, n -> q -> realmWarTargets(q, n));
        back(g, this::realm);
        open(p, g);
        host.tip(p, "menu-realm-war", WAR_TIP);
    }

    public static final String RENAME_TIP = "Rename: gives the realm a display name (spaces allowed); the plain name still works in commands. It costs realm treasury money and has a cooldown.";

    public static final String REALM_TIP = "Realm: a union of cities under one ruler, with its own treasury, tax and relations. Greyed buttons need a realm role; hover them to see why.";

    // ---- cities ----

    public void cities(Player p, int page) {
        Realm r = realmOf(p);
        if (r == null) { noRealm(p); return; }
        Gui g = new Gui(6, "Member cities of " + r.name);
        List<Land> list = r.cities.keySet().stream().map(c -> book.land(c).orElse(null)).filter(Objects::nonNull).toList();
        list(g, list, page, l -> Map.entry(Gui.item(l.name.equalsIgnoreCase(r.capital) ? Material.BEACON : Material.BOOK, l.name,
                l.name.equalsIgnoreCase(r.capital) ? "Capital" : "Member city", "Owner " + name(l.owner),
                r.unpaid.getOrDefault(l.name.toLowerCase(Locale.ROOT), 0) > 0 ? "Unpaid tax days: " + r.unpaid.get(l.name.toLowerCase(Locale.ROOT)) : "Tax paid"),
                q -> city(q, l.name)), n -> q -> cities(q, n));
        back(g, this::realm);
        open(p, g);
    }

    public void city(Player p, String cityName) {
        Realm r = realmOf(p);
        Land c = book.land(cityName).orElse(null);
        if (r == null || c == null) { realm(p); return; }
        boolean capital = r.capital.equalsIgnoreCase(c.name);
        Gui g = new Gui(3, c.name);
        g.set(4, Gui.item(Material.PAPER, c.name, capital ? "Capital of " + r.name : "Member of " + r.name, "Owner " + name(c.owner)), null);
        g.set(11, Gui.item(Material.ENDER_PEARL, "Visit " + c.name), run("spawn " + c.name));
        if (!capital) {
            button(g, 13, can(r, p, Perm.REALM_KICK), Material.IRON_DOOR, "Kick from the realm", cant(r, p, "kick cities"),
                    q -> pages.confirm(q, "kick " + c.name, List.of(c.name + " leaves " + r.name + ".", "Its members lose their realm roles."),
                            run("realm kick " + c.name), q2 -> city(q2, c.name)));
            button(g, 15, ruler(r, p), Material.BEACON, "Make capital", onlyRuler(r),
                    q -> pages.confirm(q, "make " + c.name + " the capital", List.of("The realm spawn moves to " + c.name + ".",
                            realms.charter(r).mode == Charter.Mode.NONE ? c.name + "'s owner becomes the ruler." : "The elected ruler stays."),
                            run("realm capital " + c.name), q2 -> city(q2, c.name)));
        }
        back(g, q -> cities(q, 0));
        open(p, g);
    }

    // ---- roles ----

    public void members(Player p, int page) {
        Realm r = realmOf(p);
        if (r == null) { noRealm(p); return; }
        Gui g = new Gui(6, "Roles in " + r.name);
        List<UUID> list = new ArrayList<>(realms.members(r));
        list.sort(Comparator.comparing(CityPages::name, String.CASE_INSENSITIVE_ORDER));
        list(g, list, page, u -> Map.entry(Gui.head(Bukkit.getOfflinePlayer(u), name(u), List.of("Realm role: " + roleOf(r, u))),
                q -> rolesFor(q, u)), n -> q -> members(q, n));
        back(g, this::realm);
        open(p, g);
    }

    public void rolesFor(Player p, UUID target) {
        Realm r = realmOf(p);
        if (r == null) { noRealm(p); return; }
        Gui g = new Gui(3, "Realm role for " + name(target));
        RoleSet roles = realms.roles();
        int mine = roles.rank(roleOf(r, p.getUniqueId())), theirs = roles.rank(r.roles.get(target));
        boolean isRuler = target.equals(realms.ruler(r));
        boolean outranks = mine >= 0 && (theirs < 0 || theirs > mine) && !isRuler;
        List<String> names = roles.names();
        for (int i = 1; i < names.size() && i < 9; i++) {
            String role = names.get(i);
            boolean allowed = outranks && i > mine && can(r, p, Perm.REALM_ROLES);
            String reason = isRuler ? "The ruler's role can't change here." : !outranks ? name(target) + " isn't below your realm role."
                    : "Your realm role (" + roleOf(r, p.getUniqueId()) + ") can't hand out " + role + ".";
            button(g, 9 + i, allowed, Material.PAPER, role, reason, run("realm role " + name(target) + " " + role),
                    role.equals(r.roles.get(target)) ? "Current role" : "Click to set");
        }
        back(g, q -> members(q, 0));
        open(p, g);
    }

    // ---- treasury ----

    public void treasury(Player p) {
        Realm r = realmOf(p);
        if (r == null) { noRealm(p); return; }
        Gui g = new Gui(3, "Treasury of " + r.name);
        boolean see = can(r, p, Perm.REALM_TREASURY);
        List<String> lore = new ArrayList<>();
        if (see) {
            lore.add("Balance " + money(r.balance));
            for (int i = r.ledger.size() - 1; i >= Math.max(0, r.ledger.size() - 5); i--) {
                LedgerEntry e = r.ledger.get(i);
                lore.add(java.time.Instant.ofEpochMilli(e.time()).toString().substring(0, 10) + "  " + (e.who() == null ? r.name : name(e.who())) + "  " + money(e.amount()) + "  " + e.reason());
            }
        } else lore.add(cant(r, p, "see the balance"));
        g.set(4, Gui.item(Material.GOLD_BLOCK, r.name + " treasury", lore), null);
        int[] amounts = {10, 100, 1000};
        for (int i = 0; i < 3; i++) {
            int a = amounts[i];
            g.set(9 + i, Gui.item(Material.GOLD_NUGGET, "Deposit " + a), runThen("realm deposit " + a, this::treasury));
            button(g, 14 + i, see, Material.IRON_NUGGET, "Withdraw " + a, cant(r, p, "withdraw"), runThen("realm withdraw " + a, this::treasury));
        }
        g.set(12, Gui.item(Material.GOLD_INGOT, "Deposit other amount"), q -> pages.prompt.ask(q, "How much to deposit?", a -> q.performCommand("c realm deposit " + a)));
        button(g, 17, see, Material.IRON_INGOT, "Withdraw other amount", cant(r, p, "withdraw"),
                q -> pages.prompt.ask(q, "How much to withdraw?", a -> q.performCommand("c realm withdraw " + a)));
        button(g, 22, can(r, p, Perm.REALM_TAX), Material.PAPER, "Daily tax per city", cant(r, p, "set the realm tax"),
                q -> pages.prompt.ask(q, "Daily tax each member city pays?", a -> q.performCommand("c realm tax " + a)), "Now " + money(r.tax));
        back(g, this::realm);
        open(p, g);
    }

    // ---- relations ----

    public void relations(Player p, int page) {
        Realm r = realmOf(p);
        if (r == null) { noRealm(p); return; }
        long now = System.currentTimeMillis();
        Gui g = new Gui(6, "Relations of " + r.name);
        List<Realm> requests = realms.requests(r, now);
        List<Realm> others = realms.list().stream().filter(o -> o != r).sorted(Comparator.comparing(o -> o.name, String.CASE_INSENSITIVE_ORDER)).toList();
        list(g, others, page, o -> {
            String rel = realms.relation(r, o, now);
            boolean asks = requests.contains(o);
            Material m = asks ? Material.WRITABLE_BOOK : rel.equals("ally") ? Material.LIME_BANNER : rel.equals("enemy") ? Material.RED_BANNER
                    : rel.equals("truce") ? Material.YELLOW_BANNER : Material.WHITE_BANNER;
            List<String> lore = new ArrayList<>(List.of("Now: " + rel));
            if (asks) lore.add("Asks for " + realms.relationRecord(r, o).requested + ": click to answer");
            return Map.entry(Gui.item(m, o.name, lore), q -> relation(q, o.name));
        }, n -> q -> relations(q, n));
        back(g, this::realm);
        open(p, g);
    }

    public void relation(Player p, String otherName) {
        Realm r = realmOf(p);
        Realm o = realms.realm(otherName).orElse(null);
        if (r == null || o == null) { realm(p); return; }
        long now = System.currentTimeMillis();
        Gui g = new Gui(3, r.name + " and " + o.name);
        String rel = realms.relation(r, o, now);
        boolean allowed = can(r, p, Perm.REALM_RELATIONS);
        String reason = cant(r, p, "change relations");
        g.set(4, Gui.item(Material.PAPER, o.name, "Now: " + rel, "Ruler " + name(realms.ruler(o)), "Member cities " + o.cities.size()), null);
        if (realms.requests(r, now).contains(o)) {
            String asked = realms.relationRecord(r, o).requested;
            button(g, 11, allowed, Material.LIME_CONCRETE, "Accept " + asked, reason, run("realm acceptrelation " + o.name + " " + r.name));
            button(g, 15, allowed, Material.RED_CONCRETE, "Decline " + asked, reason, run("realm declinerelation " + o.name + " " + r.name));
        } else {
            Material[] icons = {Material.LIME_BANNER, Material.YELLOW_BANNER, Material.WHITE_BANNER, Material.RED_BANNER};
            String[] notes = {"They must accept", "They must accept", "Ends ally or truce", "Starts after the notice period"};
            for (int i = 0; i < RELATIONS.length; i++) {
                String kind = RELATIONS[i];
                if (kind.equals(rel)) continue;
                Consumer<Player> act = kind.equals("enemy")
                        ? q -> pages.confirm(q, "make " + o.name + " an enemy", List.of("Members of both realms can fight after the notice.", "Truces block this until they end."),
                                run("realm enemy " + o.name), q2 -> relation(q2, o.name))
                        : run("realm " + kind + " " + o.name);
                button(g, 10 + i * 2, allowed, icons[i], kind.substring(0, 1).toUpperCase(Locale.ROOT) + kind.substring(1), reason, act, notes[i]);
            }
        }
        back(g, q -> relations(q, 0));
        open(p, g);
    }

    // ---- invite a city ----

    public void inviteCity(Player p, int page) {
        Realm r = realmOf(p);
        if (r == null) { noRealm(p); return; }
        Gui g = new Gui(6, "Invite to " + r.name);
        List<Land> free = book.list().stream().filter(l -> l.ruinedAt <= 0 && realms.ofCity(l.name).isEmpty())
                .sorted(Comparator.comparing(l -> l.name, String.CASE_INSENSITIVE_ORDER)).toList();
        list(g, free, page, l -> Map.entry(Gui.item(Material.BOOK, l.name, "Owner " + name(l.owner), "Members " + l.members.size() + ", chunks " + l.chunks.size(), "Click to invite"),
                runThen("realm invite " + l.name, q -> inviteCity(q, page))), n -> q -> inviteCity(q, n));
        back(g, this::realm);
        open(p, g);
    }

    // ---- ruler election and charter ----

    public void election(Player p) {
        Realm r = realmOf(p);
        if (r == null) { noRealm(p); return; }
        long now = System.currentTimeMillis();
        Gui g = new Gui(6, "Ruler of " + r.name);
        Election open = realms.elections().data().openElections(r.name).stream().filter(e -> now < e.closes).findFirst().orElse(null);
        if (open != null) {
            Map<UUID, Integer> tally = open.tally();
            int i = 0;
            for (UUID c : open.candidates) {
                if (i >= 36) break;
                g.set(i++, Gui.head(Bukkit.getOfflinePlayer(c), name(c), List.of(tally.getOrDefault(c, 0) + " votes", "Click to vote")),
                        runThen("realm vote " + name(c) + " " + r.name, this::election));
            }
            if (!open.candidates.contains(p.getUniqueId()))
                g.set(49, Gui.item(Material.GOLDEN_HELMET, "Stand for ruler", "Closes " + java.time.Instant.ofEpochMilli(open.closes).toString().substring(0, 16).replace('T', ' ')),
                        runThen("realm run " + r.name, this::election));
        }
        boolean elected = realms.charter(r).mode != Charter.Mode.NONE;
        if (!elected) button(g, 51, ruler(r, p), Material.WRITABLE_BOOK, "Sign elected charter", onlyRuler(r),
                q -> pages.confirm(q, "sign the elected charter", List.of("The ruler is elected from now on.", "A ruler election opens at once."),
                        run("realm charter sign elected"), this::election));
        else button(g, 51, ruler(r, p), Material.BARRIER, "Revoke charter", onlyRuler(r),
                q -> pages.confirm(q, "revoke the charter", List.of("A notice period starts; then the capital's owner rules again."),
                        run("realm charter revoke"), this::election));
        back(g, this::realm);
        open(p, g);
    }

    // ---- all realms ----

    /** An open realm is joined by a city owner without a realm (confirm first); otherwise the click visits it. */
    private Consumer<Player> joinOrVisit(Player p, Realm o) {
        Land city = pages.cityOf(p);
        if (!o.open || city == null || !p.getUniqueId().equals(city.owner) || realms.ofCity(city.name).isPresent()) return run("realm spawn " + o.name);
        return q -> pages.confirm(q, city.name + " joins " + o.name, List.of("No invitation needed: " + o.name + " is open.",
                "Your city pays its daily tax (" + money(o.tax) + ")."), run("realm join " + o.name), q2 -> all(q2, 0));
    }

    public void all(Player p, int page) {
        Gui g = new Gui(6, "All realms");
        List<Realm> list = realms.list().stream().sorted(Comparator.comparing(o -> o.name, String.CASE_INSENSITIVE_ORDER)).toList();
        list(g, list, page, o -> Map.entry(Gui.item(Material.WHITE_BANNER, o.name, "Ruler " + name(realms.ruler(o)), "Capital " + o.capital,
                "Member cities " + o.cities.size(), (o.open ? "Open: city owners join with a click. " : "") + (o.publicSpawn ? "Public spawn" : "Spawn for members and allies") + (o.spawnFee > 0 ? ", fee " + money(o.spawnFee) : "")),
                joinOrVisit(p, o)), n -> q -> all(q, n));
        back(g, q -> { if (realmOf(q) != null) realm(q); else host.openHub(q); });
        open(p, g);
    }
}
