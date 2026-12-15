package dev.abex.gov.bukkit.menu;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.io.File;
import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

import static dev.abex.gov.bukkit.menu.CityPages.*;

/**
 * Travel pages behind the /c menu hub, for the EssentialsX player commands: homes (go, set, delete), warps, teleport
 * requests (ask to go, ask to bring, accept, deny) and /back. Clicks run the Essentials commands as the player.
 * There is no compile dependency on Essentials: homes come from its userdata YAML ("homes" section of
 * userdata/&lt;uuid&gt;.yml), warps from its warps/ folder, and turned-off commands from disabled-commands in its config.yml.
 * Buttons the player has no Essentials permission for are greyed out with the reason.
 */
public final class TravelPages {
    public static final String TIP = "Travel: your homes, the server warps and teleport requests in one place. Click instead of typing a command; greyed buttons need a permission you don't have.";

    private final MenuHost host;
    private final CityPages pages;

    /** The Essentials data folder, or null when Essentials isn't running (then the hub button is hidden). Tests swap it. */
    public Supplier<File> folder = TravelPages::essentialsFolder;
    /** Runs a command as the player (Player.performCommand); tests swap it to see what was sent. */
    public BiConsumer<Player, String> command = Player::performCommand;
    /** Who sent the player's newest teleport request: a name, "" when there is none, null when unknown. Tests swap it. */
    public Function<Player, String> pendingFrom = TravelPages::essentialsPending;

    public TravelPages(MenuHost host, CityPages pages) { this.host = host; this.pages = pages; }

    // ---- Essentials lookups (no compile dependency) ----

    private static File essentialsFolder() {
        Plugin ess = Bukkit.getPluginManager().getPlugin("Essentials");
        return ess != null && ess.isEnabled() ? ess.getDataFolder() : null;
    }

    public boolean installed() { return folder.get() != null; }

    /** The player's home names from userdata/&lt;uuid&gt;.yml, sorted. */
    public List<String> homes(UUID id) {
        File dir = folder.get();
        if (dir == null) return List.of();
        File f = new File(new File(dir, "userdata"), id + ".yml");
        if (!f.isFile()) return List.of();
        ConfigurationSection s = YamlConfiguration.loadConfiguration(f).getConfigurationSection("homes");
        if (s == null) return List.of();
        List<String> out = new ArrayList<>(s.getKeys(false));
        out.sort(String.CASE_INSENSITIVE_ORDER);
        return out;
    }

    private String where(UUID id, String home) {
        File dir = folder.get();
        if (dir == null) return null;
        ConfigurationSection s = YamlConfiguration.loadConfiguration(new File(new File(dir, "userdata"), id + ".yml")).getConfigurationSection("homes." + home);
        if (s == null) return null;
        return s.getString("world-name", "world") + ", x " + (int) Math.floor(s.getDouble("x")) + " y " + (int) Math.floor(s.getDouble("y")) + " z " + (int) Math.floor(s.getDouble("z"));
    }

    /** Warp names from warps/*.yml ("name" inside the file, else the file name), sorted. */
    public List<String> warps() {
        File dir = folder.get();
        File[] files = dir == null ? null : new File(dir, "warps").listFiles((d, n) -> n.toLowerCase(Locale.ROOT).endsWith(".yml"));
        if (files == null) return List.of();
        List<String> out = new ArrayList<>();
        for (File f : files) {
            String n = YamlConfiguration.loadConfiguration(f).getString("name");
            if (n == null || n.isBlank()) n = f.getName().substring(0, f.getName().length() - 4);
            if (!n.isBlank() && !out.contains(n)) out.add(n);
        }
        out.sort(String.CASE_INSENSITIVE_ORDER);
        return out;
    }

    private YamlConfiguration config() {
        File dir = folder.get();
        File f = dir == null ? null : new File(dir, "config.yml");
        return f != null && f.isFile() ? YamlConfiguration.loadConfiguration(f) : new YamlConfiguration();
    }

    private static Set<String> disabled(YamlConfiguration c) {
        Set<String> out = new HashSet<>();
        for (String s : c.getStringList("disabled-commands")) out.add(s.toLowerCase(Locale.ROOT));
        return out;
    }

    /** Best effort through reflection on the Essentials User; null when it can't tell. */
    private static String essentialsPending(Player p) {
        try {
            Plugin ess = Bukkit.getPluginManager().getPlugin("Essentials");
            if (ess == null) return null;
            Object user = ess.getClass().getMethod("getUser", Player.class).invoke(ess, p);
            Object req = user.getClass().getMethod("getNextTpaRequest", boolean.class, boolean.class, boolean.class).invoke(user, false, false, false);
            if (req == null) return "";
            Object n = req.getClass().getMethod("getName").invoke(req);
            return n == null ? null : n.toString();
        } catch (Throwable t) {
            return null;
        }
    }

    // ---- helpers ----

    /** Closes the window and runs "/<cmd>" as the player, so the chat result is readable. */
    private Consumer<Player> exec(String cmd) { return p -> { p.closeInventory(); command.accept(p, cmd); }; }

    private static String noPerm(String what, String node) { return "You don't have permission to " + what + " (" + node + ")."; }

    private static final String OFF = "This command is turned off on this server.";

    /** A button for an Essentials command: locked when turned off or without the permission. */
    private void cmdButton(Gui g, int slot, Player p, Set<String> off, String cmd, String node, String what, Material m, String name, Consumer<Player> action, String... lore) {
        boolean isOff = off.contains(cmd);
        button(g, slot, !isOff && p.hasPermission(node), m, name, isOff ? OFF : noPerm(what, node), action, lore);
    }

    // ---- hub ----

    /** The hub's Travel button; nothing when Essentials isn't running. */
    public void hubButton(Gui g, int slot, Player p) {
        if (!installed()) return;
        g.set(slot, Gui.item(Material.ENDER_EYE, "Travel", "Homes, warps and teleport requests", "No commands to type"), this::travel);
    }

    // ---- the Travel page ----

    public void travel(Player p) {
        if (!installed()) { host.openHub(p); return; }
        Set<String> off = disabled(config());
        Gui g = new Gui(3, "Travel");
        int homes = homes(p.getUniqueId()).size(), warps = warps().size();
        boolean anyHome = p.hasPermission("essentials.home") || p.hasPermission("essentials.sethome") || p.hasPermission("essentials.delhome");
        boolean homesOff = off.contains("home") && off.contains("sethome");
        button(g, 10, anyHome && !homesOff, Material.RED_BED, "Homes", homesOff ? OFF : noPerm("use homes", "essentials.home"),
                q -> homes(q, 0), homes == 0 ? "No homes set yet" : homes + (homes == 1 ? " home" : " homes"), "Go home, set or delete a home");
        cmdButton(g, 12, p, off, "warp", "essentials.warp", "use warps", Material.LODESTONE, "Warps", q -> warps(q, 0),
                warps == 0 ? "No warps on this server yet" : warps + (warps == 1 ? " warp" : " warps"), "Places the server set up");
        g.set(14, Gui.item(Material.PLAYER_HEAD, "Teleport requests", "Ask to go to a player or bring one to you", "Accept or deny a request"), this::requests);
        cmdButton(g, 16, p, off, "back", "essentials.back", "use /back", Material.RECOVERY_COMPASS, "Go back",
                exec("back"), "Return to where you were before your last teleport");
        back(g, host::openHub);
        open(p, g);
        host.tip(p, "menu-travel", TIP);
    }

    // ---- homes: home items in rows 1 and 3, each with its Delete button below ----

    static final int HOMES_PER_PAGE = 18;

    public void homes(Player p, int page) {
        if (!installed()) { host.openHub(p); return; }
        Set<String> off = disabled(config());
        UUID id = p.getUniqueId();
        List<String> list = homes(id);
        Gui g = new Gui(6, "Your homes");
        int from = page * HOMES_PER_PAGE;
        boolean go = p.hasPermission("essentials.home") && !off.contains("home");
        boolean del = p.hasPermission("essentials.delhome") && !off.contains("delhome");
        for (int i = from; i < Math.min(list.size(), from + HOMES_PER_PAGE); i++) {
            String h = list.get(i);
            int k = i - from, slot = (k / 9) * 18 + k % 9;
            String at = where(id, h);
            button(g, slot, go, Material.RED_BED, h, off.contains("home") ? OFF : noPerm("go home", "essentials.home"), exec("home " + h),
                    at == null ? "Click to go there" : at, "Click to go there");
            button(g, slot + 9, del, Material.BARRIER, "Delete " + h, off.contains("delhome") ? OFF : noPerm("delete homes", "essentials.delhome"),
                    q -> pages.confirm(q, "delete home " + h, List.of("The home " + h + " is removed.", "This can't be undone."), exec("delhome " + h), q2 -> homes(q2, page)),
                    "Asks before deleting");
        }
        if (list.isEmpty()) g.set(22, Gui.item(Material.PAPER, "No homes yet", "Stand where you want one and click Set a home here"), null);
        if (page > 0) g.set(48, Gui.item(Material.PAPER, "Page " + page), q -> homes(q, page - 1));
        if (from + HOMES_PER_PAGE < list.size()) g.set(50, Gui.item(Material.PAPER, "Page " + (page + 2)), q -> homes(q, page + 1));
        cmdButton(g, 49, p, off, "sethome", "essentials.sethome", "set homes", Material.WHITE_BED, "Set a home here",
                q -> pages.prompt.ask(q, "Name the new home (one word).", a -> setHome(q, a)), "Saves the spot you stand on", "You type the name in chat");
        back(g, this::travel);
        open(p, g);
    }

    private void setHome(Player p, String answer) {
        String name = answer.trim().split("\\s+")[0];
        if (!name.matches("[A-Za-z0-9_-]{1,32}")) { host.say(p, "Use one word of letters, numbers, - or _ for the home name."); return; }
        command.accept(p, "sethome " + name);
    }

    // ---- warps ----

    public void warps(Player p, int page) {
        if (!installed()) { host.openHub(p); return; }
        YamlConfiguration c = config();
        Set<String> off = disabled(c);
        boolean perWarp = c.getBoolean("per-warp-permission", false);
        boolean can = p.hasPermission("essentials.warp") && !off.contains("warp");
        Gui g = new Gui(6, "Warps");
        List<String> list = warps();
        list(g, list, page, w -> {
            String node = "essentials.warps." + w;
            boolean ok = can && (!perWarp || p.hasPermission(node) || p.hasPermission(node.toLowerCase(Locale.ROOT)) || p.hasPermission("essentials.warps.*"));
            String why = off.contains("warp") ? OFF : !p.hasPermission("essentials.warp") ? noPerm("use warps", "essentials.warp") : noPerm("use this warp", node);
            return new AbstractMap.SimpleEntry<>(ok ? Gui.item(Material.LODESTONE, w, "Click to warp there") : Gui.locked(Material.LODESTONE, w, why), ok ? exec("warp " + w) : null);
        }, n -> q -> warps(q, n));
        if (list.isEmpty()) g.set(22, Gui.item(Material.PAPER, "No warps yet", "Staff set warps with /setwarp"), null);
        back(g, this::travel);
        open(p, g);
    }

    // ---- teleport requests ----

    public void requests(Player p) {
        if (!installed()) { host.openHub(p); return; }
        Set<String> off = disabled(config());
        Gui g = new Gui(3, "Teleport requests");
        cmdButton(g, 10, p, off, "tpa", "essentials.tpa", "send teleport requests", Material.ENDER_PEARL, "Go to a player",
                q -> pick(q, "tpa", 0), "Pick a player; they must accept");
        cmdButton(g, 11, p, off, "tpahere", "essentials.tpahere", "ask players to come to you", Material.LEAD, "Bring a player here",
                q -> pick(q, "tpahere", 0), "Pick a player; they must accept");
        String from = pendingFrom.apply(p);
        String req = from == null ? "Your newest request" : from.isEmpty() ? "No request waiting right now" : "Request from " + from;
        cmdButton(g, 14, p, off, "tpaccept", "essentials.tpaccept", "accept teleport requests", Material.LIME_DYE, "Accept", exec("tpaccept"), req);
        cmdButton(g, 15, p, off, "tpdeny", "essentials.tpdeny", "deny teleport requests", Material.RED_DYE, "Deny", exec("tpdeny"), req);
        back(g, this::travel);
        open(p, g);
    }

    /** Online-player head picker; a click sends "/<cmd> <name>". */
    public void pick(Player p, String cmd, int page) {
        Gui g = new Gui(6, cmd.equals("tpa") ? "Go to which player" : "Bring which player");
        List<Player> list = Bukkit.getOnlinePlayers().stream().map(o -> (Player) o)
                .filter(o -> !o.getUniqueId().equals(p.getUniqueId()) && p.canSee(o))
                .sorted(Comparator.comparing(Player::getName, String.CASE_INSENSITIVE_ORDER)).toList();
        list(g, list, page, o -> Map.entry(Gui.head(o, o.getName(), List.of(cmd.equals("tpa") ? "Ask to go to " + o.getName() : "Ask " + o.getName() + " to come to you")),
                exec(cmd + " " + o.getName())), n -> q -> pick(q, cmd, n));
        if (list.isEmpty()) g.set(22, Gui.item(Material.PAPER, "Nobody else is online"), null);
        back(g, this::requests);
        open(p, g);
    }
}
