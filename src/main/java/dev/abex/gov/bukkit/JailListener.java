package dev.abex.gov.bukkit;

import dev.abex.gov.core.*;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.*;

import java.util.*;

/** /c jail set | <player> [minutes], /c unjail <player>, /c bail; keeps jailed players in the jail chunk until the sentence ends. */
final class JailListener implements Listener {
    static final String TIP_JAIL = "Jail: an officer with the kick right sets a jail with /c jail set (stand inside the city), then jails a player with /c jail <player> [minutes]. A jailed player is held in the jail until the time ends; /c unjail frees them early, and /c bail lets them pay the city to walk free (when bail is on).";
    static final String TIP_JAILED = "You are jailed: you can't leave the jail until the time is up. /c bail pays the city to walk free if bail is allowed here.";
    private static final Set<String> BLOCKED = Set.of("spawn", "home", "tp", "tpa", "tpahere", "warp", "back", "rtp", "wild", "sethome");

    private final GovPlugin plugin;
    private final GovData data;
    private final LandBook book;
    private final EconomyPort economy;
    private final NativeLands lands;
    final Jails jails;

    JailListener(GovPlugin plugin, GovData data, LandBook book, EconomyPort economy, NativeLands lands) {
        this.plugin = plugin; this.data = data; this.book = book; this.economy = economy; this.lands = lands;
        var c = plugin.getConfig();
        this.jails = new Jails(data, book, new Jails.Settings(Math.max(1, c.getInt("jail.max-minutes", 30)), Math.max(0, c.getDouble("jail.bail", 50))));
    }

    boolean command(Player p, String sub, String[] args) {
        long now = System.currentTimeMillis();
        UUID id = p.getUniqueId();
        switch (sub) {
            case "bail" -> {
                Msg.send(p, Msg.of(jails.bail(id, economy, now)));
            }
            case "unjail" -> {
                if (args.length != 2) { Msg.send(p, Msg.info("Usage: /c unjail <player>")); return true; }
                OfflinePlayer t = Bukkit.getOfflinePlayerIfCached(args[1]);
                if (t == null) { Msg.send(p, Msg.info("No known player called " + args[1] + ".")); return true; }
                Result r = jails.release(id, t.getUniqueId(), now);
                Msg.send(p, Msg.of(r));
                if (r.ok() && t.getPlayer() != null) Msg.send(t.getPlayer(), Msg.info("You were released from jail."));
            }
            case "jail" -> {
                Land city = book.landsOf(id).stream().map(book::land).flatMap(Optional::stream)
                        .filter(l -> book.has(l, id, Perm.KICK)).findFirst().orElse(null);
                if (args.length >= 2 && args[1].equalsIgnoreCase("set")) {
                    Land own = book.landsOf(id).stream().map(book::land).flatMap(Optional::stream).filter(l -> book.has(l, id, Perm.SETTINGS)).findFirst().orElse(null);
                    if (own == null) { Msg.send(p, Msg.info("Only a city owner or officer with the settings right can set the jail.")); return true; }
                    Msg.send(p, Msg.of(jails.setJail(id, own.name, Phase1.spot(p.getLocation()))));
                    plugin.shopCommands.tip(p, "jail", TIP_JAIL);
                    return true;
                }
                if (args.length < 2) {
                    Msg.send(p, Msg.info("Usage: /c jail set, or /c jail <player> [minutes] (max " + jails.settings().maxMinutes() + ")."));
                    plugin.shopCommands.tip(p, "jail", TIP_JAIL);
                    return true;
                }
                if (city == null) { Msg.send(p, Msg.info("You have no city where you can jail players.")); return true; }
                OfflinePlayer t = Bukkit.getOfflinePlayerIfCached(args[1]);
                if (t == null) { Msg.send(p, Msg.info("No known player called " + args[1] + ".")); return true; }
                int minutes;
                try { minutes = args.length > 2 ? Integer.parseInt(args[2]) : 10; } catch (NumberFormatException e) { Msg.send(p, Msg.info("Use a whole number of minutes.")); return true; }
                Result r = jails.jail(id, city.name, t.getUniqueId(), minutes, now);
                Msg.send(p, Msg.of(r));
                if (r.ok()) {
                    lands.announce(city.name, lands.name(id) + " jailed " + t.getName() + ".");
                    Player target = t.getPlayer();
                    if (target != null) { target.teleport(toLocation(city.jail)); Msg.send(target, Msg.info("You were jailed by " + city.name + ".")); plugin.shopCommands.tip(target, "jailed", TIP_JAILED); }
                }
            }
            default -> { return false; }
        }
        return true;
    }

    private static Location toLocation(Spot s) {
        return new Location(Bukkit.getWorld(s.world()), s.x(), s.y(), s.z(), s.yaw(), s.pitch());
    }

    private Spot cell(UUID who) {
        Jails.Sentence s = jails.sentence(who);
        Land l = s == null ? null : book.land(s.city).orElse(null);
        return l == null ? null : l.jail;
    }

    @EventHandler(ignoreCancelled = true)
    public void move(PlayerMoveEvent e) {
        Player p = e.getPlayer();
        if (data.jailed.isEmpty() || !data.jailed.containsKey(p.getUniqueId())) return;
        if (e.getTo() == null || (e.getFrom().getBlockX() == e.getTo().getBlockX() && e.getFrom().getBlockZ() == e.getTo().getBlockZ())) return;
        if (!jails.isJailed(p.getUniqueId(), System.currentTimeMillis())) { Msg.send(p, Msg.info("Your sentence is over. You are free.")); return; }
        Spot cell = cell(p.getUniqueId());
        if (cell == null) return;
        ChunkPos at = ProtectListener.chunk(e.getTo());
        ChunkPos home = cell.chunk();
        if (!at.world().equals(home.world()) || Math.abs(at.x() - home.x()) > 0 || Math.abs(at.z() - home.z()) > 0) {
            e.setTo(toLocation(cell));
            Msg.send(p, Msg.info("You are jailed. /c bail pays your way out if bail is allowed."));
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void command(PlayerCommandPreprocessEvent e) {
        Player p = e.getPlayer();
        if (!data.jailed.containsKey(p.getUniqueId()) || !jails.isJailed(p.getUniqueId(), System.currentTimeMillis())) return;
        String[] words = e.getMessage().substring(1).toLowerCase(Locale.ROOT).split("\\s+");
        boolean cities = words[0].equals("c") || words[0].equals("cities");
        if (BLOCKED.contains(words[0]) || (cities && words.length > 1 && (words[1].equals("spawn") || (words[1].equals("realm") && words.length > 2 && words[2].equals("spawn"))))) {
            e.setCancelled(true);
            Msg.send(p, Msg.info("You are jailed: no teleporting out."));
        }
    }

    @EventHandler
    public void respawn(PlayerRespawnEvent e) {
        Player p = e.getPlayer();
        if (!jails.isJailed(p.getUniqueId(), System.currentTimeMillis())) return;
        Spot cell = cell(p.getUniqueId());
        if (cell != null) e.setRespawnLocation(toLocation(cell));
    }

    @EventHandler
    public void join(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        if (!jails.isJailed(p.getUniqueId(), System.currentTimeMillis())) return;
        Spot cell = cell(p.getUniqueId());
        if (cell == null) return;
        Bukkit.getScheduler().runTask(plugin, () -> { p.teleport(toLocation(cell)); Msg.send(p, Msg.info("You are still jailed.")); });
    }
}
