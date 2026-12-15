package dev.abex.gov.bukkit.menu;

import dev.abex.gov.core.*;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.*;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntFunction;

/**
 * The V Cities chest pages behind /c menu: members, treasury, flags, this lot, elections, war, all cities, confirm.
 * Every click runs the existing /c command, so rules and messages stay in one place. Buttons the player's role
 * can't use are greyed out with the reason, so nobody clicks into a refusal. See docs/menu-map.md.
 */
public final class CityPages {
    private final MenuHost host;
    private final LandBook book;
    private final ElectionService gov;
    public final ChatPrompt prompt;
    /** Set by CityMenu once built; the lot page adds the make/grow estate buttons. */
    public EstatePages estates;
    /** Set by CityMenu: jail sentences, max minutes and bail (null in a build without jails). */
    public Jails jails;
    /** The /c jail tutorial tip, shown the first time someone opens the jail picker. */
    public String jailTip = "";

    public CityPages(MenuHost host, LandBook book, ElectionService gov, ChatPrompt prompt) {
        this.host = host; this.book = book; this.gov = gov; this.prompt = prompt;
    }

    // ---- helpers ----

    public static ChunkPos chunk(Location l) { return new ChunkPos(l.getWorld().getName(), l.getBlockX() >> 4, l.getBlockZ() >> 4); }

    static String name(UUID id) {
        String n = id == null ? null : Bukkit.getOfflinePlayer(id).getName();
        return n == null ? "unknown" : n;
    }

    static String money(double v) { return Lots.money(v); }

    /** Runs "/c <args>" as the player with the window closed, so the chat result is readable. */
    public static Consumer<Player> run(String args) {
        return p -> { p.closeInventory(); p.performCommand("c " + args); };
    }

    /** Runs "/c <args>" and reopens a page (for toggles whose result shows in the window). */
    static Consumer<Player> runThen(String args, Consumer<Player> reopen) {
        return p -> { p.performCommand("c " + args); reopen.accept(p); };
    }

    private boolean can(Land c, Player p, Perm perm) { return book.has(c, p.getUniqueId(), perm); }

    private static String role(Land c, Player p) { return c.members.getOrDefault(p.getUniqueId(), "visitor"); }

    /** Lore for a locked button: whose role, and what it can't do. */
    private static String cant(Land c, Player p, String what) {
        if (c.ruinedAt > 0) return c.name + " is in ruins; reclaim it first.";
        return "Your role (" + role(c, p) + ") can't " + what + ".";
    }

    /** Same rule as LandBook: lower rank index is higher; you act only on members below you. */
    private boolean outranks(Land c, UUID actor, UUID target) {
        int a = book.roles().rank(c.members.get(actor)), t = book.roles().rank(c.members.get(target));
        return a >= 0 && t > a;
    }

    /** A button that runs `action` when allowed, or a greyed-out one with the reason. */
    static void button(Gui g, int slot, boolean allowed, Material m, String name, String reason, Consumer<Player> action, String... lore) {
        if (allowed) g.set(slot, Gui.item(m, name, lore), action);
        else g.set(slot, Gui.locked(m, name, reason), null);
    }

    static void back(Gui g, Consumer<Player> to) {
        if (to != null) g.set(g.size() - 9, Gui.item(Material.ARROW, "Back"), to);
    }

    static void open(Player p, Gui g) { p.openInventory(g.getInventory()); }

    public Land cityOf(Player p) {
        UUID id = p.getUniqueId();
        Land at = book.landAt(chunk(p.getLocation())).orElse(null);
        if (at != null && at.members.containsKey(id)) return at;
        List<String> mine = book.landsOf(id);
        return mine.isEmpty() ? null : book.land(mine.getFirst()).orElse(null);
    }

    private void withCity(Player p, Consumer<Land> page) {
        Land city = cityOf(p);
        if (city == null) { p.closeInventory(); host.say(p, "You aren't in a city."); return; }
        page.accept(city);
    }

    private Consumer<Player> hub() { return host::openHub; }

    /** Lays out list items 0..44 with page arrows in the bottom row. */
    static <T> void list(Gui g, List<T> items, int page, Function<T, Map.Entry<ItemStack, Consumer<Player>>> view,
                                 IntFunction<Consumer<Player>> pageTo) {
        int per = 45, from = page * per;
        for (int i = from; i < Math.min(items.size(), from + per); i++) {
            var v = view.apply(items.get(i));
            g.set(i - from, v.getKey(), v.getValue());
        }
        if (page > 0) g.set(48, Gui.item(Material.PAPER, "Page " + page), pageTo.apply(page - 1));
        if (from + per < items.size()) g.set(50, Gui.item(Material.PAPER, "Page " + (page + 2)), pageTo.apply(page + 1));
    }

    // ---- board, neutrality, who's online (hub row 4) ----

    /** Hub buttons for the city board, neutrality and who is online; tipBoard/tipNeutral are the commands' own tips. */
    public void cityExtras(Gui g, Player p, Land c, String tipBoard, String tipNeutral) {
        boolean settings = can(c, p, Perm.SETTINGS);
        button(g, 28, settings, Material.OAK_HANGING_SIGN, "Board", cant(c, p, "set the board"),
                q -> { host.tip(q, "board", tipBoard); prompt.ask(q, "New board text for " + c.name + "? (type clear to remove it)", a -> q.performCommand("c board " + a)); },
                c.board == null ? "No board yet" : "Now: " + c.board);
        String lock = c.neutralLock > System.currentTimeMillis() ? "Locked for " + ((c.neutralLock - System.currentTimeMillis() + 3_599_999L) / 3_600_000L) + " more hours." : null;
        boolean inWar = host.wars() != null && host.wars().ofCity(c.name).isPresent();
        button(g, 29, settings && lock == null && !inWar, c.neutral ? Material.WHITE_BANNER : Material.RED_BANNER, "Neutral: " + (c.neutral ? "on" : "off"),
                !settings ? cant(c, p, "change neutrality") : inWar ? c.name + " is in a war; neutrality can change after it." : lock,
                q -> { host.tip(q, "neutral", tipNeutral); confirm(q, "turn neutrality " + (c.neutral ? "off" : "on"),
                        List.of(c.neutral ? c.name + " can declare war and be declared on again." : c.name + " can't declare war or be declared on.",
                                "The switch is then locked for a while."), run("neutral " + (c.neutral ? "off" : "on")), host::openHub); },
                c.neutral ? "No war can touch this city" : "Wars can be declared on this city");
        g.set(30, Gui.item(Material.SPYGLASS, "Who's online", "Members of " + c.name + " online now"), run("online"));
    }

    // ---- reclaim a ruin ----

    /** Hub Reclaim button: a confirm with the cost; during the former owner's day only they may click it. */
    public void reclaimButton(Gui g, int slot, Player p, Land ruin, double cost) {
        long left = ruin.ruinedOwner == null || p.getUniqueId().equals(ruin.ruinedOwner) ? 0 : ruin.ruinedAt + 86_400_000L - System.currentTimeMillis();
        String name = "Reclaim " + ruin.name;
        if (left > 0) {
            g.set(slot, Gui.locked(Material.BRICKS, name, "The former owner (" + name(ruin.ruinedOwner) + ") has 24 hours to reclaim " + ruin.name
                    + " first; " + ((left + 3_599_999L) / 3_600_000L) + " hours left."), null);
            return;
        }
        g.set(slot, Gui.item(Material.BRICKS, name, "Rebuild this ruin for " + money(cost)),
                q -> confirm(q, "reclaim " + ruin.name, List.of(money(cost) + " from your balance.", "You become the owner; the city is protected again."), run("reclaim " + ruin.name), host::openHub));
    }

    // ---- confirm ----

    /** "Are you sure" page: what happens, with figures, then Confirm or Back. */
    /** Like confirm, plus a second button that declares in kills mode: capture is the first button, kills the second. */
    public void confirmWar(Player p, String what, List<String> details, String command, Consumer<Player> no) {
        Gui g = new Gui(3, "Confirm");
        List<String> lore = new ArrayList<>(details);
        lore.add("Capture: hold the defender's home chunk with more players than they have; holding it long enough wins at once.");
        lore.add("Kills: only kills of the other side score.");
        g.set(4, Gui.item(Material.PAPER, what.substring(0, 1).toUpperCase(Locale.ROOT) + what.substring(1), lore), null);
        g.set(11, Gui.item(Material.LIME_CONCRETE, "Confirm: " + what, "Capture mode"), run(command));
        g.set(13, Gui.item(Material.CROSSBOW, "Confirm: " + what + " (kills mode)", "Only kills score"), run(command + " kills"));
        g.set(15, Gui.item(Material.RED_CONCRETE, "Back"), no);
        open(p, g);
    }

    public void confirm(Player p, String what, List<String> details, Consumer<Player> yes, Consumer<Player> no) {
        Gui g = new Gui(3, "Confirm");
        g.set(4, Gui.item(Material.PAPER, what.substring(0, 1).toUpperCase(Locale.ROOT) + what.substring(1), details), null);
        g.set(11, Gui.item(Material.LIME_CONCRETE, "Confirm: " + what), yes);
        g.set(15, Gui.item(Material.RED_CONCRETE, "Back"), no);
        open(p, g);
    }

    // ---- found a city / invites / outpost ----

    public void found(Player p) {
        prompt.ask(p, "Name your new city.", name -> p.performCommand("c create " + name.split("\\s+")[0]));
    }

    public List<String> invitesOf(UUID id, long now) {
        List<String> out = new ArrayList<>();
        for (var e : gov.data().invites.entrySet()) {
            String k = e.getKey();
            if (!k.endsWith("|" + id) || e.getValue() <= now) continue;
            book.land(k.substring(0, k.length() - id.toString().length() - 1)).ifPresent(l -> out.add(l.name));
        }
        out.sort(String.CASE_INSENSITIVE_ORDER);
        return out;
    }

    public void invites(Player p) {
        Gui g = new Gui(3, "Invites");
        List<String> cities = invitesOf(p.getUniqueId(), System.currentTimeMillis());
        for (int i = 0; i < Math.min(18, cities.size()); i++) {
            String c = cities.get(i);
            Land l = book.land(c).orElseThrow();
            g.set(i, Gui.item(Material.WRITABLE_BOOK, c, "Members " + l.members.size() + ", chunks " + l.chunks.size(), "Click to join"), run("join " + c));
        }
        back(g, hub());
        open(p, g);
    }

    /** Hub button for an outpost on the wilderness chunk the player stands in. */
    public void outpostButton(Gui g, int slot, Player p, Land city) {
        ClaimSettings s = book.claimSettings();
        long have = city.outposts.size();
        String cost = money(s.outpostCost());
        boolean allowed = can(city, p, Perm.CLAIM) && have < s.maxOutposts();
        String reason = !can(city, p, Perm.CLAIM) ? cant(city, p, "claim outposts") : city.name + " has all " + s.maxOutposts() + " outposts.";
        button(g, slot, allowed, Material.CAMPFIRE, "Outpost here", reason,
                q -> confirm(q, "claim an outpost here", List.of(cost + " from the " + city.name + " treasury (now " + money(city.balance) + ").",
                        "Outposts " + have + " of " + s.maxOutposts() + "; it counts toward the chunk limit."), run("outpost"), hub()),
                "Claim this chunk away from " + city.name, "Costs " + cost + " from the treasury", "Outposts " + have + " of " + s.maxOutposts());
    }

    // ---- members ----

    public void members(Player p) { withCity(p, city -> members(p, city)); }

    public void members(Player p, Land city) {
        Gui g = new Gui(6, "Members of " + city.name);
        RoleSet roles = book.roles();
        List<UUID> ids = new ArrayList<>(city.members.keySet());
        ids.sort(Comparator.comparingInt((UUID u) -> roles.rank(city.members.get(u))).thenComparing(u -> name(u).toLowerCase(Locale.ROOT)));
        for (int i = 0; i < Math.min(45, ids.size()); i++) {
            UUID u = ids.get(i);
            String role = city.members.get(u) + (u.equals(city.owner) ? ", owner" : "");
            g.set(i, Gui.head(Bukkit.getOfflinePlayer(u), name(u), List.of(role, "Click for role, kick, ban")), q -> member(q, city.name, u));
        }
        button(g, 49, can(city, p, Perm.INVITE), Material.WRITABLE_BOOK, "Invite a player", cant(city, p, "invite"), q -> invite(q, city.name), "Players online now");
        button(g, 50, can(city, p, Perm.BAN), Material.IRON_BARS, "Banned", cant(city, p, "ban or unban"), q -> banned(q, city.name), city.banned.size() + " banned");
        back(g, hub());
        open(p, g);
    }

    public void member(Player p, String cityName, UUID target) {
        Land city = book.land(cityName).orElse(null);
        if (city == null || !city.members.containsKey(target)) { members(p); return; }
        String n = name(target);
        UUID me = p.getUniqueId();
        boolean above = outranks(city, me, target);
        String rank = target.equals(me) ? "This is you." : n + " isn't below your role (" + role(city, p) + ").";
        Gui g = new Gui(3, n);
        g.set(4, Gui.head(Bukkit.getOfflinePlayer(target), n, List.of("Role " + city.members.get(target))), null);
        button(g, 10, can(city, p, Perm.SET_ROLES) && above, Material.NAME_TAG, "Set role",
                !can(city, p, Perm.SET_ROLES) ? cant(city, p, "set roles") : rank, q -> roles(q, city.name, target), "Now " + city.members.get(target));
        button(g, 12, me.equals(city.owner) && !target.equals(me), Material.GOLDEN_HELMET, "Make owner",
                me.equals(city.owner) ? rank : "Only the owner can hand over " + city.name + ".",
                q -> confirm(q, "make " + n + " owner", List.of(n + " becomes owner of " + city.name + ".", "You can't undo this yourself."),
                        run("owner " + n), r -> member(r, cityName, target)), "Hand " + city.name + " to " + n);
        button(g, 14, can(city, p, Perm.KICK) && above, Material.LEATHER_BOOTS, "Kick",
                !can(city, p, Perm.KICK) ? cant(city, p, "kick") : rank,
                q -> confirm(q, "kick " + n, List.of(n + " leaves " + city.name + " and loses their lots here."),
                        run("kick " + n), r -> member(r, cityName, target)), "Remove " + n + " from " + city.name);
        button(g, 16, can(city, p, Perm.BAN) && !target.equals(me) && !target.equals(city.owner), Material.IRON_BARS, "Ban",
                !can(city, p, Perm.BAN) ? cant(city, p, "ban") : target.equals(me) ? rank : "The owner can't be banned.",
                q -> confirm(q, "ban " + n, List.of(n + " is removed and can't enter " + city.name + "."),
                        run("ban " + n), r -> member(r, cityName, target)), "Kick and keep " + n + " out");
        jailButton(g, 22, p, city, target);
        back(g, q -> members(q, city));
        open(p, g);
    }

    // ---- jail ----

    /** Jail or release a member; locked with the reason when the role, the jail spot or the target forbids it. */
    void jailButton(Gui g, int slot, Player p, Land city, UUID target) {
        if (jails == null) return;
        String n = name(target);
        long now = System.currentTimeMillis();
        boolean kick = can(city, p, Perm.KICK);
        Jails.Sentence s = jails.isJailed(target, now) ? jails.sentence(target) : null;
        if (s != null) {
            boolean ours = s.city.equalsIgnoreCase(city.name);
            button(g, slot, kick && ours, Material.IRON_DOOR, "Release " + n, !kick ? cant(city, p, "release prisoners") : "Jailed by " + s.city + "; only its officers can release.",
                    run("unjail " + n), "Jailed for " + ((s.until - now + 59_999L) / 60_000L) + " more minutes");
            return;
        }
        String why = !kick ? cant(city, p, "jail players") : city.jail == null ? city.name + " has no jail yet; set it from the hub."
                : target.equals(city.owner) ? "The owner can't be jailed." : target.equals(p.getUniqueId()) ? "You can't jail yourself." : null;
        button(g, slot, why == null, Material.IRON_BARS, "Jail " + n, why, q -> jailFor(q, city.name, target), "Held in the city jail for a while");
    }

    public void jailFor(Player p, String cityName, UUID target) {
        Land city = book.land(cityName).orElse(null);
        if (city == null || jails == null) { host.openHub(p); return; }
        String n = name(target);
        int max = jails.settings().maxMinutes();
        Gui g = new Gui(3, "Jail " + n + " for");
        host.tip(p, "jail", jailTip);
        int slot = 10;
        for (int m : new int[]{5, 10, 15, 30, 60}) {
            if (m > max) break;
            g.set(slot++, Gui.item(Material.CLOCK, m + " minutes"), q -> confirm(q, "jail " + n + " for " + m + " minutes",
                    List.of(n + " is held in " + city.name + "'s jail.", jails.settings().bail() > 0 ? "They can pay " + money(jails.settings().bail()) + " bail to walk free." : "No bail: they wait it out."),
                    run("jail " + n + " " + m), q2 -> member(q2, cityName, target)));
        }
        if (max % 5 != 0 || max > 60) g.set(slot, Gui.item(Material.CLOCK, max + " minutes", "The longest allowed"), run("jail " + n + " " + max));
        back(g, q -> member(q, cityName, target));
        open(p, g);
    }

    /** Hub button for a jailed player: bail with a confirm, or the time left when bail is off. */
    public void bailButton(Gui g, int slot, Player p) {
        if (jails == null || !jails.isJailed(p.getUniqueId(), System.currentTimeMillis())) return;
        Jails.Sentence s = jails.sentence(p.getUniqueId());
        long mins = (s.until - System.currentTimeMillis() + 59_999L) / 60_000L;
        double bail = jails.settings().bail();
        if (bail <= 0) { g.set(slot, Gui.locked(Material.IRON_BARS, "Jailed by " + s.city, "Bail is off here; " + mins + " minutes left."), null); return; }
        g.set(slot, Gui.item(Material.IRON_BARS, "Pay bail", "Jailed by " + s.city + ", " + mins + " minutes left", "Bail " + money(bail)),
                q -> confirm(q, "pay bail", List.of(money(bail) + " from your balance to " + s.city + ".", "You walk free at once."), run("bail"), host::openHub));
    }

    /** Hub button: set the city jail where you stand (SETTINGS, inside the city). */
    public void jailSpotButton(Gui g, int slot, Player p, Land city, boolean inside) {
        if (jails == null) return;
        boolean settings = can(city, p, Perm.SETTINGS);
        button(g, slot, settings && inside, Material.IRON_BARS, city.jail == null ? "Set the jail here" : "Move the jail here",
                !settings ? cant(city, p, "set the jail") : "Stand inside " + city.name + " to set its jail.",
                runThen("jail set", host::openHub), city.jail == null ? "No jail yet" : "Jail at " + (int) city.jail.x() + ", " + (int) city.jail.y() + ", " + (int) city.jail.z());
    }

    // ---- lot friends ----

    public void lotFriends(Player p, int page) {
        ChunkPos here = chunk(p.getLocation());
        Land land = book.landAt(here).orElse(null);
        if (land == null || !p.getUniqueId().equals(land.plots.get(here.key()))) { lot(p); return; }
        Land.LotFriends f = land.friends.get(here.key());
        Set<UUID> friends = f != null && p.getUniqueId().equals(f.holder) ? f.ids : Set.of();
        Set<UUID> people = new LinkedHashSet<>(friends);
        for (Player o : Bukkit.getOnlinePlayers()) if (!o.getUniqueId().equals(p.getUniqueId())) people.add(o.getUniqueId());
        List<UUID> list = new ArrayList<>(people);
        list.sort(Comparator.comparing(CityPages::name, String.CASE_INSENSITIVE_ORDER));
        Gui g = new Gui(6, "Friends on this lot");
        list(g, list, page, u -> {
            boolean fr = friends.contains(u);
            List<String> lore = new ArrayList<>(List.of(fr ? "Friend: builds and opens containers here" : "Not a friend"));
            if (!fr && friends.size() >= 10) return Map.entry(Gui.locked(Material.PLAYER_HEAD, name(u), "A lot can have at most 10 friends."), null);
            lore.add(fr ? "Click to remove" : "Click to add");
            return Map.entry(Gui.head(Bukkit.getOfflinePlayer(u), name(u), lore), runThen("lot friend " + (fr ? "remove " : "add ") + name(u), q -> lotFriends(q, page)));
        }, n -> q -> lotFriends(q, n));
        back(g, this::lot);
        open(p, g);
    }

    public void roles(Player p, String cityName, UUID target) {
        Land city = book.land(cityName).orElse(null);
        if (city == null) { members(p); return; }
        String n = name(target);
        Gui g = new Gui(3, "Role for " + n);
        // The first role is the owner's; it moves only through Make owner. Roles at or above yours are locked.
        List<String> names = book.roles().names();
        int mine = book.roles().rank(city.members.get(p.getUniqueId()));
        for (int i = 1; i < Math.min(19, names.size()); i++) {
            String role = names.get(i);
            boolean now = role.equalsIgnoreCase(city.members.get(target));
            if (now) g.set(i - 1, Gui.item(Material.NAME_TAG, role, "Current role"), null);
            else button(g, i - 1, i > mine, Material.PAPER, role, "Only roles below yours (" + role(city, p) + ").",
                    runThen("role " + n + " " + role, q -> member(q, cityName, target)), "Click to set");
        }
        back(g, q -> member(q, cityName, target));
        open(p, g);
    }

    public void invite(Player p, String cityName) {
        Land city = book.land(cityName).orElse(null);
        if (city == null) return;
        Gui g = new Gui(6, "Invite to " + city.name);
        List<Player> online = new ArrayList<>(Bukkit.getOnlinePlayers());
        online.removeIf(o -> city.members.containsKey(o.getUniqueId()));
        online.sort(Comparator.comparing(o -> o.getName().toLowerCase(Locale.ROOT)));
        for (int i = 0; i < Math.min(45, online.size()); i++) {
            Player o = online.get(i);
            g.set(i, Gui.head(o, o.getName(), List.of("Click to invite")), run("invite " + o.getName()));
        }
        back(g, q -> members(q, city));
        open(p, g);
    }

    public void banned(Player p, String cityName) {
        Land city = book.land(cityName).orElse(null);
        if (city == null) return;
        Gui g = new Gui(6, "Banned from " + city.name);
        List<UUID> ids = new ArrayList<>(city.banned);
        for (int i = 0; i < Math.min(45, ids.size()); i++) {
            UUID u = ids.get(i);
            g.set(i, Gui.head(Bukkit.getOfflinePlayer(u), name(u), List.of("Click to lift the ban")), runThen("unban " + name(u), q -> banned(q, cityName)));
        }
        back(g, q -> members(q, city));
        open(p, g);
    }

    // ---- treasury ----

    public void treasury(Player p) { withCity(p, city -> treasury(p, city)); }

    public void treasury(Player p, Land city) {
        Gui g = new Gui(3, "Treasury of " + city.name);
        List<String> lore = new ArrayList<>();
        lore.add((city.balance < 0 ? "In debt " : "Balance ") + money(city.balance));
        List<LedgerEntry> ledger = city.ledger;
        for (int i = ledger.size() - 1; i >= Math.max(0, ledger.size() - 5); i--) {
            LedgerEntry e = ledger.get(i);
            lore.add(String.format(Locale.ROOT, "%tF  %s  %s  %s", e.time(), e.who() == null ? "City" : name(e.who()), money(e.amount()), e.reason()));
        }
        g.set(4, Gui.item(Material.GOLD_BLOCK, city.name + " treasury", lore), null);
        boolean bank = can(city, p, Perm.BANK), settings = can(city, p, Perm.SETTINGS);
        int[] amounts = {10, 100, 1000};
        for (int i = 0; i < 3; i++) {
            g.set(9 + i, Gui.item(Material.GOLD_NUGGET, "Deposit " + amounts[i], "From your balance into the treasury"), run("deposit " + amounts[i]));
            button(g, 14 + i, bank, Material.IRON_NUGGET, "Withdraw " + amounts[i], cant(city, p, "withdraw"), run("withdraw " + amounts[i]), "From the treasury to you");
        }
        g.set(12, Gui.item(Material.GOLD_INGOT, "Deposit other amount"), q -> prompt.ask(q, "How much to deposit?", a -> q.performCommand("c deposit " + a)));
        button(g, 17, bank, Material.IRON_INGOT, "Withdraw other amount", cant(city, p, "withdraw"),
                q -> prompt.ask(q, "How much to withdraw?", a -> q.performCommand("c withdraw " + a)));
        button(g, 22, settings, Material.PAPER, "Daily member tax", cant(city, p, "set the tax") + " Now " + money(city.tax) + " a day.",
                q -> prompt.ask(q, "New daily tax per member?", a -> q.performCommand("c tax " + a)), "Now " + money(city.tax) + " a day", "Click to change");
        back(g, hub());
        open(p, g);
    }

    // ---- flags ----

    static final Map<String, String> FLAG_NAMES = Map.of("pvp", "PvP", "monsters", "Monsters", "fire", "Fire spread",
            "explosions", "Explosions", "public", "Public spawn", "visitor-interact", "Visitors use doors and buttons",
            "visitor-containers", "Visitors open chests");

    public void flags(Player p) { withCity(p, city -> flags(p, city)); }

    public void flags(Player p, Land city) {
        Gui g = new Gui(3, "Flags of " + city.name);
        boolean settings = can(city, p, Perm.SETTINGS);
        int slot = 10;
        for (String flag : Land.defaultFlags().keySet()) {
            boolean on = city.flags.getOrDefault(flag, Land.defaultFlags().get(flag));
            String label = FLAG_NAMES.getOrDefault(flag, flag) + (on ? ": on" : ": off");
            Material icon = on ? Material.LIME_DYE : Material.GRAY_DYE;
            if (settings) g.set(slot++, Gui.item(icon, label, "Click to turn " + (on ? "off" : "on")), runThen("flag " + flag + (on ? " off" : " on"), q -> flags(q, city)));
            else g.set(slot++, Gui.locked(icon, label, cant(city, p, "change flags")), null);
        }
        back(g, hub());
        open(p, g);
    }

    // ---- this lot ----

    public void lot(Player p) {
        ChunkPos here = chunk(p.getLocation());
        Land land = book.landAt(here).orElse(null);
        if (land == null) { p.closeInventory(); host.say(p, "This chunk is wilderness, not a lot."); return; }
        if (estates != null && estates.here(p) != null) { estates.estate(p); return; }
        Lot lot = Lots.at(land, here).orElse(new Lot());
        UUID holder = land.plots.get(here.key());
        boolean plots = can(land, p, Perm.PLOTS), mine = p.getUniqueId().equals(holder);
        String noPlots = land.members.containsKey(p.getUniqueId()) ? cant(land, p, "manage lots") : "Only members of " + land.name + " manage its lots.";
        Gui g = new Gui(3, "Lot in " + land.name);
        List<String> info = new ArrayList<>();
        info.add("Held by " + (holder == null ? land.name : name(holder)) + (lot.rented ? " (renting)" : ""));
        info.add("Type " + lot.type);
        if (lot.price >= 0) info.add("For sale " + money(lot.price));
        if (lot.rent > 0) info.add("For rent " + money(lot.rent) + " a day");
        g.set(4, Gui.item(Material.OAK_SIGN, "This lot", info), null);
        if (lot.offered() && !mine) {
            boolean sale = lot.price >= 0;
            String figure = sale ? money(lot.price) : money(lot.rent) + " a day";
            boolean mayBuy = land.members.containsKey(p.getUniqueId()) || "embassy".equals(lot.type);
            if (!mayBuy) g.set(10, Gui.locked(Material.EMERALD, (sale ? "Buy for " : "Rent for ") + figure,
                    "Only members of " + land.name + " can " + (sale ? "buy" : "rent") + " this lot (embassy lots are open to everyone)."), null);
            else g.set(10, Gui.item(Material.EMERALD, sale ? "Buy for " + figure : "Rent for " + figure),
                    q -> confirm(q, (sale ? "buy" : "rent") + " this lot", List.of(figure + " from your balance.", sale ? "The lot becomes yours." : "Taken once a day; 3 unpaid days and it goes back."),
                            run("lot buy"), this::lot));
        }
        boolean canSell = holder != null ? mine && !lot.rented : plots;
        button(g, 11, canSell, Material.GOLD_INGOT, "Sell", holder != null ? "Only " + name(holder) + " can sell this lot." : noPlots,
                q -> prompt.ask(q, "Asking price for this lot?", a -> q.performCommand("c lot sell " + a)), "Set an asking price");
        button(g, 12, plots && holder == null, Material.CLOCK, "Rent out", holder != null ? "Someone holds this lot; only city lots are rented out." : noPlots,
                q -> prompt.ask(q, "Rent per day for this lot?", a -> q.performCommand("c lot rent " + a)), "Set rent per day");
        if (lot.offered()) button(g, 13, canSell, Material.BARRIER, "Stop offering", noPlots, run("lot unsell"));
        button(g, 14, plots, Material.NAME_TAG, "Type", noPlots, q -> lotTypes(q, lot.type), "Now " + lot.type);
        button(g, 15, plots, Material.PLAYER_HEAD, "Give to a member", noPlots, q -> lotGive(q, land.name));
        if (holder != null) button(g, 16, plots || mine, Material.SHEARS, mine ? "Give back" : "Take back", noPlots, run("lot revoke"), "Back to the city");
        g.set(22, Gui.item(Material.EMERALD, "Lots on offer in " + land.name), run("lot list " + land.name));
        if (estates != null && land.members.containsKey(p.getUniqueId()) && book.lotsAllowed(land)) estates.lotButtons(g, 20, 21, p, land);
        if (mine) {
            Land.LotFriends lf = land.friends.get(here.key());
            int count = lf != null && p.getUniqueId().equals(lf.holder) ? lf.ids.size() : 0;
            g.set(23, Gui.item(Material.PLAYER_HEAD, "Lot friends", count + " of 10", "They build and open containers here"), q -> lotFriends(q, 0));
        }
        back(g, hub());
        open(p, g);
    }

    public void lotTypes(Player p, String current) {
        Gui g = new Gui(3, "Lot type");
        List<String> types = new ArrayList<>(new TreeSet<>(Lot.TYPES));
        Map<String, Material> icons = Map.of("default", Material.GRASS_BLOCK, "shop", Material.CHEST, "farm", Material.WHEAT,
                "arena", Material.IRON_SWORD, "embassy", Material.WHITE_BANNER);
        for (int i = 0; i < types.size(); i++) {
            String t = types.get(i);
            boolean now = t.equals(current);
            g.set(10 + i, Gui.item(icons.getOrDefault(t, Material.PAPER), t, Lots.explain(t), now ? "Current type" : "Click to set"),
                    now ? null : runThen("lot type " + t, this::lot));
        }
        back(g, this::lot);
        open(p, g);
    }

    public void lotGive(Player p, String cityName) {
        Land city = book.land(cityName).orElse(null);
        if (city == null) return;
        Gui g = new Gui(6, "Give this lot to");
        List<UUID> ids = new ArrayList<>(city.members.keySet());
        for (int i = 0; i < Math.min(45, ids.size()); i++) {
            UUID u = ids.get(i);
            g.set(i, Gui.head(Bukkit.getOfflinePlayer(u), name(u), List.of(city.members.get(u))), run("lot give " + name(u)));
        }
        back(g, this::lot);
        open(p, g);
    }

    // ---- elections ----

    public void elections(Player p) { withCity(p, city -> elections(p, city)); }

    public void elections(Player p, Land city) {
        Gui g = new Gui(6, "Elections in " + city.name);
        long now = System.currentTimeMillis();
        List<Election> open = gov.data().openElections(city.name);
        for (int i = 0; i < Math.min(45, open.size()); i++) {
            Election e = open.get(i);
            List<String> lore = new ArrayList<>();
            lore.add(now < e.opens ? "Opens in " + Wars.hours(e.opens - now) + " h" : "Closes in " + Wars.hours(e.closes - now) + " h");
            lore.add(e.candidates.size() + " standing, " + e.votes.size() + " voted");
            lore.add("Click for the ballot");
            g.set(i, Gui.item(Material.PAPER, "Election for " + e.role, lore), q -> ballot(q, city.name, e.id));
        }
        boolean owner = p.getUniqueId().equals(city.owner);
        String onlyOwner = "Only the owner of " + city.name + " can do this.";
        button(g, 49, owner, Material.BELL, "Start an election", onlyOwner, q -> electRoles(q, city.name), "Pick the seat");
        if (!open.isEmpty()) button(g, 50, owner, Material.BARRIER, "Cancel an election", onlyOwner,
                q -> confirm(q, "cancel the election", List.of("Ends the open election in " + city.name + " with no winner."), run("cancel"), r -> elections(r, city)));
        back(g, hub());
        open(p, g);
    }

    public void ballot(Player p, String cityName, String electionId) {
        Election e = gov.data().elections.get(electionId);
        Land city = book.land(cityName).orElse(null);
        if (e == null || city == null || e.state != Election.State.OPEN) { elections(p); return; }
        Gui g = new Gui(6, "Ballot: " + e.role);
        Map<UUID, Integer> tally = e.tally();
        UUID mine = e.votes.get(p.getUniqueId());
        for (int i = 0; i < Math.min(45, e.candidates.size()); i++) {
            UUID c = e.candidates.get(i);
            String n = name(c);
            g.set(i, Gui.head(Bukkit.getOfflinePlayer(c), n, List.of(tally.getOrDefault(c, 0) + " votes", c.equals(mine) ? "Your vote" : "Click to vote")),
                    c.equals(mine) ? null : run("vote " + n));
        }
        if (!e.candidates.contains(p.getUniqueId()))
            g.set(49, Gui.item(Material.LECTERN, "Stand in this election", "Put your name on the ballot"), run("run " + e.role));
        back(g, q -> elections(q, city));
        open(p, g);
    }

    public void electRoles(Player p, String cityName) {
        Gui g = new Gui(3, "Election for which seat");
        List<String> names = book.roles().names();
        for (int i = 0; i < Math.min(18, names.size()); i++)
            g.set(i, Gui.item(Material.PAPER, names.get(i), "Start an election for " + names.get(i)), run("elect " + names.get(i)));
        back(g, this::elections);
        open(p, g);
    }

    // ---- war ----

    public void war(Player p) {
        long now = System.currentTimeMillis();
        Wars wars = host.wars();
        host.tip(p, "development", DEV_TIP);
        Gui g = new Gui(4, "War");
        List<Wars.War> open = wars.open();
        for (int i = 0; i < Math.min(9, open.size()); i++) {
            Wars.War w = open.get(i);
            g.set(i, Gui.item(Material.IRON_SWORD, w.attacker + " vs " + w.defender, wrap(wars.describe(w, now))), null);
        }
        Land city = cityOf(p);
        if (city != null) {
            boolean settings = can(city, p, Perm.SETTINGS);
            Result may = wars.cityReady(city, now);
            button(g, 20, settings && may.ok(), Material.TNT, "Declare war", settings ? may.message() : cant(city, p, "declare war"), q -> warTargets(q, 0),
                    "Costs " + money(wars.settings().declareCost()) + " plus " + money(wars.settings().costPerChunk()) + " per chunk the other city holds, from the treasury");
            if (wars.ofCity(city.name).isPresent())
                button(g, 24, settings, Material.WHITE_BANNER, "Surrender", cant(city, p, "surrender"),
                        q -> confirm(q, "surrender", List.of(city.name + " gives up the war; the other side wins the chest."), run("war surrender"), this::war));
            if (city.occupiedBy != null) {
                g.set(4, Gui.item(Material.IRON_BARS, "Occupied by " + city.occupiedBy, wrap("This city pays a daily tax per chunk and can't unclaim, declare war or leave its realm. After 72 hours it can revolt.")), null);
                Result rv = wars.canRevolt(city, now);
                button(g, 22, settings && rv.ok(), Material.CROSSBOW, "Revolt", settings ? rv.message() : cant(city, p, "revolt"),
                        q -> confirm(q, "revolt against " + city.occupiedBy, List.of("Declares war on the occupier's capital; winning frees " + city.name + "."), run("war revolt"), this::war));
            }
            Optional<Wars.War> mineWar = wars.ofCity(city.name);
            if (mineWar.isPresent() && mineWar.get().state == Wars.State.ACTIVE) {
                Wars.War mw = mineWar.get();
                String mySide = mw.attacker.equalsIgnoreCase(city.name) ? "attacker" : "defender";
                if (mw.peaceKind == null) {
                    button(g, 26, settings, Material.WHITE_DYE, "Offer white peace", cant(city, p, "offer peace"),
                            q -> confirm(q, "offer white peace", List.of("The war ends and nothing changes hands, if " + (mySide.equals("attacker") ? mw.defender : mw.attacker) + " accepts.", "Other terms: /c war peace pay <amount>, chunks <n>, free."), run("war peace white"), this::war));
                } else if (!mySide.equals(mw.peaceBy)) {
                    g.set(18, Gui.item(Material.PAPER, "Peace offer", wrap(wars.peaceText(mw))), null);
                    button(g, 25, settings, Material.LIME_DYE, "Accept peace", cant(city, p, "accept peace"), q -> confirm(q, "accept the peace terms", List.of(wars.peaceText(mw)), run("war peace accept"), this::war));
                    button(g, 26, settings, Material.RED_DYE, "Decline peace", cant(city, p, "decline peace"), q -> { q.performCommand("c war peace decline"); war(q); });
                } else {
                    g.set(18, Gui.item(Material.PAPER, "Your peace offer", wrap(wars.peaceText(mw))), null);
                    button(g, 26, settings, Material.RED_DYE, "Take the offer back", cant(city, p, "cancel the offer"), q -> { q.performCommand("c war peace cancel"); war(q); });
                }
            }
        }
        back(g, hub());
        open(p, g);
    }

    private Map.Entry<ItemStack, Consumer<Player>> declareEntry(Land mine, Land target, Consumer<Player> back) {
        double cost = host.wars().cost(target);
        Result lock = mine == null ? Result.ok("") : host.wars().mayDeclareOn(mine, target, System.currentTimeMillis(), false);
        if (!lock.ok()) return new AbstractMap.SimpleEntry<>(Gui.item(Material.BARRIER, target.name, lock.message()), null);
        return Map.entry(Gui.item(Material.BOOK, target.name, "Members " + target.members.size() + ", chunks " + target.chunks.size() + levelSuffix(target)),
                q -> confirmWar(q, "declare war on " + target.name, List.of(money(cost) + " from your treasury.", "Notice first, then the war starts."),
                        "war declare " + target.name, back));
    }

    public void warTargets(Player p, int page) {
        Land mine = cityOf(p);
        Gui g = new Gui(6, "Declare war on");
        List<Land> targets = new ArrayList<>(book.list());
        targets.removeIf(l -> (mine != null && l.name.equalsIgnoreCase(mine.name)) || l.ruinedAt > 0);
        list(g, targets, page, l -> declareEntry(mine, l, r -> warTargets(r, page)), n -> q -> warTargets(q, n));
        back(g, this::war);
        open(p, g);
    }

    static List<String> wrap(String text) {
        List<String> out = new ArrayList<>();
        StringBuilder line = new StringBuilder();
        for (String w : text.split(" ")) {
            if (line.length() + w.length() > 40 && !line.isEmpty()) { out.add(line.toString()); line.setLength(0); }
            if (!line.isEmpty()) line.append(' ');
            line.append(w);
        }
        if (!line.isEmpty()) out.add(line.toString());
        return out;
    }

    // ---- all cities ----

    public void cities(Player p, int page) {
        Gui g = new Gui(6, "All cities");
        List<Land> all = new ArrayList<>(book.list());
        all.sort(Comparator.comparing((Land l) -> -l.members.size()).thenComparing(l -> l.name.toLowerCase(Locale.ROOT)));
        list(g, all, page, l -> Map.entry(Gui.item(l.ruinedAt > 0 ? Material.BRICKS : Material.BOOK, l.name,
                l.ruinedAt > 0 ? "Ruin" : "Owner " + name(l.owner), "Members " + l.members.size() + ", chunks " + l.chunks.size()),
                q -> city(q, l.name, page)), n -> q -> cities(q, n));
        back(g, hub());
        open(p, g);
    }

    static Material icon(String type) {
        return switch (type) {
            case "town_hall" -> Material.BELL; case "harbor" -> Material.OAK_BOAT; case "market" -> Material.BARREL; case "citizen_market" -> Material.EMERALD;
            case "religion" -> Material.CANDLE; case "barracks" -> Material.RED_BED; case "farm" -> Material.WHEAT; case "watchtower" -> Material.SPYGLASS;
            case "walls" -> Material.STONE_BRICK_WALL;
            default -> type.startsWith("house_") ? Material.CRAFTING_TABLE : Material.BOOK;
        };
    }

    /** The Buildings page: this city's registered buildings (working or broken), development level, and the list of types to build. */
    public void buildings(Player p) {
        Buildings bs = host.buildings();
        Land c = cityOf(p);
        if (bs == null || c == null) { host.openHub(p); return; }
        long now = System.currentTimeMillis();
        Gui g = new Gui(6, "Buildings");
        host.tip(p, "buildings", "Special buildings: stand inside a finished room (or on the plot, for a farm or harbor) in your city and pick a type here, or run /c building create <type>. The plugin scans the space and checks the blocks the type needs. Valid buildings give development points (a second of the same type gives half, a third a quarter) and some give fee discounts. A removed required block breaks the building; /c building check scans again. A Town Hall is needed for level 3 and up.");
        int slot = 0;
        for (Building b : c.buildings) {
            if (slot >= 45) break;
            String name = bs.nameOf(b);
            g.set(slot++, Gui.item(icon(b.type), name + (b.broken ? " (broken)" : ""),
                    b.broken ? List.of("Broken: " + b.missing + ".", "Fix it, then /c building check", "Click to remove it") : List.of("Works: " + Math.round(bs.pointsOf(c, b) * 10) / 10.0 + " development points", "Click to remove it"))
                    , q -> confirm(q, "remove the " + name, List.of("The building is forgotten; its points stop.", "The blocks stay as they are."), run("building remove " + b.id), this::buildings));
        }
        Wars w = host.wars();
        g.set(47, Gui.item(Material.LECTERN, "Development" + levelSuffix(c).replace(", d", ": d"), bs.summary(c), "Level 3 and up need a working Town Hall"), null);
        g.set(49, Gui.item(Material.CRAFTING_TABLE, "Building types", "Stand inside the room, then pick one"), q -> buildingTypes(q, 0));
        back(g, hub());
        open(p, g);
    }

    public void buildingTypes(Player p, int page) {
        Buildings bs = host.buildings();
        if (bs == null) { host.openHub(p); return; }
        Gui g = new Gui(6, "Building types");
        List<Buildings.Type> types = new ArrayList<>();
        for (Buildings.Type t : bs.rules.types.values()) if (t.enabled) types.add(t);
        list(g, types, page, t -> {
            List<String> lore = new ArrayList<>();
            lore.add(Math.round(t.points) + " development points" + (t.shopFeeMult < 1 ? ", shop fee x" + t.shopFeeMult : ""));
            lore.addAll(wrap(dev.abex.gov.bukkit.menu.CityPages.describeType(t)));
            lore.add("Click while standing inside it");
            return Map.entry(Gui.item(icon(t.id), t.name, lore), run("building create " + t.id));
        }, n -> q -> buildingTypes(q, n));
        back(g, this::buildings);
        open(p, g);
    }

    static String describeType(Buildings.Type t) {
        List<String> alts = new ArrayList<>();
        for (Map<String, Integer> alt : t.require) {
            List<String> parts = new ArrayList<>();
            alt.forEach((k, v) -> parts.add(v + " " + Buildings.pretty(k)));
            alts.add(String.join(", ", parts));
        }
        return (t.room ? "A closed roofed room with " : "A plot around you with ") + String.join(" OR ", alts) + (t.minHeight > 0 ? "; at least " + t.minHeight + " tall" : "") + ".";
    }

    /** ", development level N" for lists and the hub, or "" when levels are off. */
    public String levelSuffix(Land l) {
        Wars w = host.wars();
        if (w == null || w.dev == null) return "";
        return ", development level " + w.dev.level(l, System.currentTimeMillis()) + (l.occupiedBy != null ? ", occupied by " + l.occupiedBy : "");
    }

    public static final String DEV_TIP = "Development level (1-5): points from blocks your members place in your claims, active members, the city's age and its type. A city can't declare war on a city more than one level above its own, so build up first. A capital can only be attacked by a capital.";

    public void city(Player p, String cityName, int fromPage) {
        Land l = book.land(cityName).orElse(null);
        if (l == null) { cities(p, fromPage); return; }
        Gui g = new Gui(3, l.name);
        g.set(4, Gui.item(Material.BOOK, l.name, "Owner " + name(l.owner), "Members " + l.members.size() + ", chunks " + l.chunks.size() + levelSuffix(l)), null);
        g.set(10, Gui.item(Material.WRITTEN_BOOK, "Info", "Details in chat"), run("info " + l.name));
        g.set(11, Gui.item(Material.ENDER_PEARL, "Visit", l.spawnFee > 0 ? "Fee " + money(l.spawnFee) : "Free"), run("spawn " + l.name));
        g.set(12, Gui.item(Material.EMERALD, "Lots on offer"), run("lot list " + l.name));
        if (invitesOf(p.getUniqueId(), System.currentTimeMillis()).contains(l.name))
            g.set(14, Gui.item(Material.WRITABLE_BOOK, "Join " + l.name, "You have an invite"), run("join " + l.name));
        Land mine = cityOf(p);
        if (mine != null && !mine.name.equalsIgnoreCase(l.name) && l.ruinedAt == 0) {
            var e = declareEntry(mine, l, r -> city(r, cityName, fromPage));
            Result lock = host.wars().mayDeclareOn(mine, l, System.currentTimeMillis(), false);
            button(g, 16, can(mine, p, Perm.SETTINGS) && lock.ok(), Material.TNT, "Declare war", can(mine, p, Perm.SETTINGS) ? lock.message() : cant(mine, p, "declare war"), e.getValue(),
                    "Costs " + money(host.wars().cost(l)) + " from the treasury");
        }
        back(g, q -> cities(q, fromPage));
        open(p, g);
    }

    // ---- leave / delete ----

    public void leave(Player p, Land city) {
        confirm(p, "leave " + city.name, List.of("You stop being a member of " + city.name + ".", "Your lots there go back to the city."), run("leave"), hub());
    }

    public void delete(Player p, Land city) {
        confirm(p, "delete " + city.name, List.of("Deletes " + city.name + ", its " + city.chunks.size() + " chunks and its treasury of " + money(city.balance) + ".",
                "This can't be undone."), run("delete"), hub());
    }
}
