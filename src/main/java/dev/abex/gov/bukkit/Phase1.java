package dev.abex.gov.bukkit;

import dev.abex.gov.core.*;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.player.*;
import org.bukkit.scheduler.BukkitRunnable;

import java.time.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

final class Phase1 implements Listener {
    static final String TIP_RENAME = "Renaming: /c rename <new name> gives your city a display name (spaces allowed) that shows in chat, menus, the web map and placeholders. The plain name still works in commands, a rename costs money from the treasury and has a cooldown. /c rename <plain name> goes back.";
    static final String TIP_BOARD = "Board: a short message every member sees when they join and in /c info. Owners and officers set it with /c board <text>; /c board clear removes it.";
    static final String TIP_NEUTRAL = "Neutral: a neutral city can't declare war and can't be declared on. Switch it with /c neutral on|off; a switch is locked for a day, and you can't turn it on while in a war.";
    static final String TIP_DEBT = "Debt: your city could not pay its upkeep, so its treasury is below zero. While in debt it can't claim land, build outposts or declare war. Pay it off with /c deposit <amount>; if the debt grows past 3 upkeep bills the city falls into ruin.";
    private final GovPlugin plugin;
    private final LandBook book;
    private final ElectionService gov;
    private final NativeLands lands;
    private final EconomyPort economy;
    private final Bank bank;
    private final DayProcessor day;
    private volatile Map<UUID, Map<UUID, NamedTextColor>> chatColors = Map.of();
    private final Map<UUID, String> realmChatting = new ConcurrentHashMap<>();
    private final Set<UUID> chatting = ConcurrentHashMap.newKeySet();
    private final Map<UUID, BukkitRunnable> warming = new HashMap<>();
    private final Map<UUID, BukkitRunnable> borders = new HashMap<>();

    Phase1(GovPlugin plugin, LandBook book, ElectionService gov, NativeLands lands, EconomyPort economy) {
        this.plugin = plugin;
        this.book = book;
        this.gov = gov;
        this.lands = lands;
        this.economy = economy;
        book.setEconomy(economy);
        this.bank = new Bank(book, economy);
        bank.withdrawShare(plugin.getConfig().getDouble("economy.withdraw-daily-share", 0.2));
        bank.atWar(c -> plugin.warCommands != null && plugin.warCommands.wars.ofCity(c).isPresent());
        day = new DayProcessor(book, economy, plugin.getConfig().getDouble("economy.upkeep-per-chunk", 1),
                plugin.getConfig().getInt("economy.upkeep-grace-days", 3),
                plugin.getConfig().getInt("economy.tax-grace-days", 3), lands::announce);
        day.setUpkeepEveryDays(Math.max(1, plugin.getConfig().getInt("economy.upkeep-every-days", 7)));
        try {
            day.setValueUpkeep(plugin.getConfig().getDouble("economy.upkeep-value-pct", 0), plugin.getConfig().getDouble("economy.upkeep-value-per-chunk", 100),
                    plugin.getConfig().getDouble("economy.upkeep-value-per-point", 25));
        } catch (IllegalArgumentException ex) { plugin.getLogger().warning("economy.upkeep-value-*: " + ex.getMessage() + " Value upkeep stays off."); }
        day.setRealms(plugin.realms);
        day.setLots(plugin.lots);
        if (plugin.getConfig().getBoolean("ruins.debt", true)) day.setDebt(plugin.ruins, plugin.getConfig().getInt("ruins.max-debt-periods", 3));
    }

    void valuePoints(java.util.function.ToDoubleFunction<Land> points) { day.points = points; }

    static Spot spot(Location l) {
        return new Spot(l.getWorld().getName(), l.getX(), l.getY(), l.getZ(), l.getYaw(), l.getPitch());
    }

    private static final Set<String> NEEDS_LIVE_CITY = Set.of("withdraw", "flag", "tax", "setspawn", "fee");

    private void withLand(Player p, Consumer<Land> action) {
        Land here = book.landAt(ProtectListener.chunk(p.getLocation())).orElse(null);
        if (here != null && here.members.containsKey(p.getUniqueId())) { action.accept(here); return; }
        List<String> mine = book.landsOf(p.getUniqueId());
        if (mine.size() == 1) action.accept(book.land(mine.getFirst()).orElseThrow());
        else Msg.send(p, Msg.info(mine.isEmpty() ? "You aren't a member of any city." : "Stand in the city you mean."));
    }

    boolean command(Player p, String sub, String[] args) {
        UUID id = p.getUniqueId();
        long now = System.currentTimeMillis();
        if (NEEDS_LIVE_CITY.contains(sub)) {
            Land here = book.landAt(ProtectListener.chunk(p.getLocation())).orElse(null);
            Land mine = here != null && here.members.containsKey(id) ? here : book.landsOf(id).size() == 1 ? book.land(book.landsOf(id).getFirst()).orElse(null) : null;
            if (mine != null && mine.ruinedAt > 0) { Msg.send(p, Msg.info(mine.name + " is in ruins; reclaim it first (/c reclaim " + mine.name + ").")); return true; }
        }
        if (Set.of("deposit", "withdraw", "treasury", "tax", "upkeep").contains(sub) && economy == null) {
            Msg.send(p, Msg.of(Result.no("No economy plugin installed.")));
            return true;
        }
        try {
            switch (sub) {
                case "estate" -> estateCommand(p, args);
                case "fee" -> {
                    if (args.length != 2) { Msg.send(p, Msg.info("Usage: /c fee <amount>")); break; }
                    double amount = Double.parseDouble(args[1]);
                    withLand(p, l -> Msg.send(p, Msg.of(book.fee(id, l.name, amount, plugin.getConfig().getDouble("economy.max-spawn-fee", 100)))));
                }
                case "setspawn" -> withLand(p, l -> Msg.send(p, Msg.of(book.setSpawn(id, l.name, spot(p.getLocation())))));
                case "spawn" -> {
                    if (args.length == 3) {
                        Land city = book.land(args[1]).orElse(null);
                        Estate estate = book.estate(args[2]).orElse(null);
                        if (city == null || estate == null || book.placeCity(args[2]) != city) Msg.send(p, Msg.info("No such estate in that city."));
                        else teleport(p, estate.name);
                    } else if (args.length == 2) teleport(p, args[1]);
                    else withLand(p, l -> teleport(p, l.name));
                }
                case "map" -> map(p);
                case "claimat" -> {
                    if (args.length != 3) { Msg.send(p, Msg.info("Click a wilderness cell in /c map.")); break; }
                    ChunkPos from = ProtectListener.chunk(p.getLocation());
                    Msg.send(p, Msg.of(book.claimAt(id, from, new ChunkPos(from.world(), Integer.parseInt(args[1]), Integer.parseInt(args[2])))));
                    map(p);
                }
                case "flag" -> withLand(p, l -> {
                    if (args.length == 1) flags(p, l);
                    else if (args.length == 3 && Set.of("on", "off").contains(args[2].toLowerCase(Locale.ROOT))) {
                        Msg.send(p, Msg.of(book.flag(id, l.name, args[1].toLowerCase(Locale.ROOT), args[2].equalsIgnoreCase("on"))));
                        flags(p, l);
                    } else Msg.send(p, Msg.info("Usage: /c flag <name> <on|off>"));
                });
                case "deposit", "withdraw", "tax" -> {
                    if (args.length != 2) { Msg.send(p, Msg.info("Usage: /c " + sub + " <amount>")); break; }
                    double amount = Double.parseDouble(args[1]);
                    withLand(p, l -> {
                        Result result = switch (sub) {
                            case "deposit" -> bank.deposit(id, l.name, amount, now);
                            case "withdraw" -> bank.withdraw(id, l.name, amount, now);
                            default -> book.tax(id, l.name, amount, plugin.getConfig().getDouble("economy.max-tax", 100));
                        };
                        Msg.send(p, Msg.of(result));
                        if (result.ok() && sub.equals("tax")) lands.announce(l.name, "Daily member tax is now " + amount + ".");
                        if (result.ok() && sub.equals("withdraw")) lands.announce(l.name, lands.name(id) + " withdrew " + amount + " from the treasury.");
                    });
                }
                case "treasury" -> withLand(p, l -> {
                    Msg.send(p, Msg.info(l.name + " treasury: " + l.balance));
                    for (LedgerEntry entry : bank.recent(l)) Msg.send(p, Msg.info(Instant.ofEpochMilli(entry.time()) + " "
                            + (entry.who() == null ? "City" : lands.name(entry.who())) + " " + entry.amount() + " " + entry.reason()));
                });
                case "upkeep" -> withLand(p, l -> { if (plugin.getConfig().getDouble("economy.upkeep-value-pct", 0) > 0) plugin.shopCommands.tip(p, "upkeep-value", "Upkeep by value: besides a fee per chunk, your city pays a share of what it is worth (claimed land plus special-building points). Big, well-built cities pay more; keep the treasury topped up with /c deposit."); Msg.send(p, Msg.info("Upkeep every " + Math.max(1, plugin.getConfig().getInt("economy.upkeep-every-days", 7)) + " days: "
                        + String.format(java.util.Locale.ROOT, "%.2f", day.due(l))
                        + "; unpaid days: " + l.upkeepStrikes + "." + (plugin.getConfig().getDouble("economy.upkeep-value-pct", 0) > 0
                        ? " The bill also grows with your city's value (land and special buildings): " + plugin.getConfig().getDouble("economy.upkeep-value-pct", 0) + "% of it." : ""))); });
                case "ban", "unban" -> {
                    if (args.length < 2 || args.length > 3) { Msg.send(p, Msg.info("Usage: /c " + sub + " <player>")); break; }
                    OfflinePlayer target = Bukkit.getOfflinePlayerIfCached(args[1]);
                    if (target == null) { Msg.send(p, Msg.info("No known player called " + args[1] + ".")); break; }
                    Consumer<Land> action = l -> Msg.send(p, Msg.of(sub.equals("ban") ? book.ban(id, l.name, target.getUniqueId(), now)
                            : book.unban(id, l.name, target.getUniqueId())));
                    if (args.length == 3) book.land(args[2]).ifPresentOrElse(action, () -> Msg.send(p, Msg.info("No such city.")));
                    else withLand(p, action);
                }
                case "chat" -> {
                    realmChatting.remove(id);
                    if (args.length > 1) chat(p, Component.text(String.join(" ", Arrays.copyOfRange(args, 1, args.length))));
                    else if (chatting.remove(id)) Msg.send(p, Msg.info("City chat off."));
                    else withLand(p, l -> { chatting.add(id); Msg.send(p, Msg.info("City chat on.")); });
                }
                case "jail", "unjail", "bail" -> plugin.jailListener.command(p, sub, args);
                case "rename" -> {
                    if (args.length < 2) { Msg.send(p, Msg.info("Usage: /c rename <new name>. Owners only; the name may use spaces. /c rename <plain name> goes back to the original.")); plugin.shopCommands.tip(p, "rename", TIP_RENAME); break; }
                    Land mine = book.list().stream().filter(l -> id.equals(l.owner)).findFirst().orElse(null);
                    if (mine == null) { Msg.send(p, Msg.info("Only a city owner can rename a city.")); break; }
                    double cost = Math.max(0, plugin.getConfig().getDouble("rename.city-cost", 500));
                    long gap = (long) (Math.max(0, plugin.getConfig().getDouble("rename.cooldown-days", 7)) * 86_400_000L);
                    Msg.send(p, Msg.of(book.rename(id, mine.name, String.join(" ", Arrays.copyOfRange(args, 1, args.length)), now, cost, gap)));
                    plugin.shopCommands.tip(p, "rename", TIP_RENAME);
                }
                case "board" -> withLand(p, l -> {
                    if (args.length == 1) { Msg.send(p, Msg.info(l.board == null ? l.name + " has no board. Owners and officers set one with /c board <text>." : l.name + " board: " + l.board)); plugin.shopCommands.tip(p, "board", TIP_BOARD); }
                    else Msg.send(p, Msg.of(book.setBoard(id, l.name, args.length == 2 && args[1].equalsIgnoreCase("clear") ? null : String.join(" ", Arrays.copyOfRange(args, 1, args.length)))));
                });
                case "neutral" -> withLand(p, l -> {
                    if (args.length == 1) { Msg.send(p, Msg.info(l.name + " is " + (l.neutral ? "neutral" : "not neutral") + ". /c neutral on|off changes it.")); plugin.shopCommands.tip(p, "neutral", TIP_NEUTRAL); }
                    else if (!Set.of("on", "off").contains(args[1].toLowerCase(Locale.ROOT))) Msg.send(p, Msg.info("Usage: /c neutral on|off"));
                    else if (plugin.warCommands != null && plugin.warCommands.wars.ofCity(l.name).isPresent()) Msg.send(p, Msg.info(l.name + " is in a war; neutrality can change after it."));
                    else Msg.send(p, Msg.of(book.setNeutral(id, l.name, args[1].equalsIgnoreCase("on"), now)));
                });
                case "online" -> { Land named = args.length > 1 ? book.land(args[1]).orElse(null) : null;
                    if (args.length > 1 && named == null) { Msg.send(p, Msg.info("No city called " + args[1] + ".")); break; }
                    Consumer<Land> show = l -> {
                    List<String> names = new ArrayList<>();
                    for (UUID u : l.members.keySet()) { Player o = Bukkit.getPlayer(u); if (o != null) names.add(o.getName() + " (" + l.members.get(u) + ")"); }
                    Msg.send(p, Msg.info(l.name + " online: " + (names.isEmpty() ? "nobody" : String.join(", ", names)) + "."));
                    };
                    if (named != null) show.accept(named); else withLand(p, show);
                }
                case "here" -> {
                    ChunkPos at = ProtectListener.chunk(p.getLocation());
                    Land l = book.landAt(at).orElse(null);
                    if (l == null) { Msg.send(p, Msg.info("This is wilderness: nobody owns this chunk.")); break; }
                    UUID holder = l.plots.get(at.key());
                    Msg.send(p, Msg.info(l.name + " (owner " + lands.name(l.owner) + "), chunk " + at.x() + ", " + at.z()
                            + (holder != null ? ", lot held by " + lands.name(holder) : "")
                            + plugin.realms.ofCity(l.name).map(r -> ", realm " + r.name).orElse("") + (l.neutral ? ", neutral" : "") + (l.ruinedAt > 0 ? ", in ruins" : "") + "."));
                }
                case "show" -> show(p);
                case "list" -> list(p, args.length > 1 ? Integer.parseInt(args[1]) : 1);
                case "info" -> {
                    if (args.length > 1) book.land(args[1]).ifPresentOrElse(l -> info(p, l), () -> Msg.send(p, Msg.info("No such city.")));
                    else withLand(p, l -> info(p, l));
                }
                default -> { return false; }
            }
        } catch (NumberFormatException e) { Msg.send(p, Msg.of(Result.no("Use a valid number."))); }
        return true;
    }

    private void flags(Player p, Land land) {
        land.flags.forEach((name, enabled) -> Msg.send(p, Msg.info(name + ": " + (enabled ? "on " : "off "))
                .append(Msg.button(enabled ? "off" : "on", "/c flag " + name + (enabled ? " off" : " on"), "Toggle " + name))));
    }

    private void map(Player p) {
        Msg.send(p, Msg.info("North ↑ | yellow: you, aqua: your realm, green: allies, red: enemies, gray: others"));
        for (var row : ClaimMap.render(book, ProtectListener.chunk(p.getLocation()), p.getUniqueId(), 4)) {
            Component line = Component.empty();
            for (var cell : row) {
                NamedTextColor color = switch (cell.kind()) {
                    case YOU -> NamedTextColor.YELLOW;
                    case OWN_LAND -> NamedTextColor.GREEN;
                    case OWN_PLOT -> NamedTextColor.AQUA;
                    case OTHER_LAND -> NamedTextColor.GRAY;
                    case WILD -> NamedTextColor.DARK_GRAY;
                };
                Land city = book.landAt(cell.chunk()).orElse(null);
                Realm realm = city == null ? null : plugin.realms.ofCity(city.name).orElse(null);
                if (realm != null && cell.kind() != ClaimMap.Kind.YOU) {
                    if (plugin.realms.enemy(p.getUniqueId(), realm, System.currentTimeMillis())) color = NamedTextColor.RED;
                    else if (plugin.realms.ofPlayer(p.getUniqueId()).contains(realm)) color = NamedTextColor.AQUA;
                    else if (plugin.realms.friendly(p.getUniqueId(), realm, System.currentTimeMillis())) color = NamedTextColor.GREEN;
                }
                Component square = Component.text("■", color).hoverEvent(Component.text(cell.land() + (realm == null ? "" : " (" + realm.name + ")") + (cell.claimable() ? " — click to claim" : "")));
                if (cell.claimable() && cell.kind() == ClaimMap.Kind.WILD)
                    square = square.clickEvent(ClickEvent.runCommand("/c claimat " + cell.chunk().x() + " " + cell.chunk().z()));
                line = line.append(square);
            }
            Msg.send(p, line);
        }
    }

    private void teleport(Player p, String name) { teleport(p, name, false); }
    void realmTeleport(Player p, String name) { teleport(p, name, true); }
    private Result access(Player p, String name, boolean realm) {
        return realm ? plugin.realms.spawn(p.getUniqueId(), plugin.realms.realm(name).orElse(null), System.currentTimeMillis()) : book.spawn(p.getUniqueId(), name);
    }
    private void teleport(Player p, String name, boolean realm) {
        if (plugin.jailListener != null && plugin.jailListener.jails.isJailed(p.getUniqueId(), System.currentTimeMillis())) { Msg.send(p, Msg.info("You are jailed: no teleporting out.")); return; }
        Result result = access(p, name, realm);
        if (!result.ok()) { Msg.send(p, Msg.of(result)); return; }
        cancelWarmup(p, false);
        int seconds = Math.max(0, plugin.getConfig().getInt("spawn.warmup-seconds", 3));
        if (seconds == 0) { finishTeleport(p, name, realm); return; }
        BukkitRunnable task = new BukkitRunnable() {
            public void run() { warming.remove(p.getUniqueId()); if (p.isOnline()) finishTeleport(p, name, realm); }
        };
        warming.put(p.getUniqueId(), task);
        task.runTaskLater(plugin, seconds * 20L);
        Msg.send(p, Msg.info("Stand still for " + seconds + " seconds."));
    }

    private void finishTeleport(Player p, String name, boolean realm) {
        Result result = access(p, name, realm);
        if (!result.ok()) { Msg.send(p, Msg.of(result)); return; }
        Spot spot = realm ? plugin.realms.realm(name).orElseThrow().spawn : book.placeSpawn(name);
        World world = Bukkit.getWorld(spot.world());
        if (world == null) { Msg.send(p, Msg.info("The spawn world isn't loaded.")); return; }
        java.util.function.BooleanSupplier teleport = () -> p.teleport(new Location(world, spot.x(), spot.y(), spot.z(), spot.yaw(), spot.pitch()));
        Msg.send(p, Msg.of(realm ? plugin.realms.arrive(p.getUniqueId(), plugin.realms.realm(name).orElseThrow(), System.currentTimeMillis(), teleport)
                : book.arrive(p.getUniqueId(), name, System.currentTimeMillis(), teleport)));
        plugin.saveForEdits();
    }

    private void cancelWarmup(Player p, boolean tell) {
        BukkitRunnable task = warming.remove(p.getUniqueId());
        if (task == null) return;
        task.cancel();
        if (tell) Msg.send(p, Msg.info("Spawn cancelled because you moved."));
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void move(PlayerMoveEvent event) { checkMove(event); }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void teleportEvent(PlayerTeleportEvent event) { checkMove(event); }

    private void checkMove(PlayerMoveEvent event) {
        Location to = event.getTo(), from = event.getFrom();
        if (to == null) return;
        boolean moved = !Objects.equals(from.getWorld(), to.getWorld()) || from.getX() != to.getX()
                || from.getY() != to.getY() || from.getZ() != to.getZ();
        if (moved) cancelWarmup(event.getPlayer(), true);
        if (ProtectListener.chunk(from).equals(ProtectListener.chunk(to))) return;
        Land land = book.landAt(ProtectListener.chunk(to)).orElse(null);
        if (land != null && land.banned.contains(event.getPlayer().getUniqueId())
                && !plugin.bypass.contains(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
            event.getPlayer().sendActionBar(Component.text("You are banned from " + land.name + "."));
        }
    }

    /** A banned player in a boat, minecart or on a mount is stopped at the border like one on foot. */
    private boolean ejectBanned(org.bukkit.entity.Entity vehicle, Location from, Location to) {
        if (to == null || ProtectListener.chunk(from).equals(ProtectListener.chunk(to))) return false;
        Land land = book.landAt(ProtectListener.chunk(to)).orElse(null);
        if (land == null) return false;
        boolean any = false;
        for (org.bukkit.entity.Entity rider : new ArrayList<>(vehicle.getPassengers())) {
            if (!(rider instanceof Player p) || !land.banned.contains(p.getUniqueId()) || plugin.bypass.contains(p.getUniqueId())) continue;
            vehicle.removePassenger(p);
            p.teleport(from);
            p.sendActionBar(Component.text("You are banned from " + land.name + "."));
            any = true;
        }
        if (any) vehicle.teleport(from);
        return any;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void vehicleMove(org.bukkit.event.vehicle.VehicleMoveEvent event) { ejectBanned(event.getVehicle(), event.getFrom(), event.getTo()); }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void mountMove(io.papermc.paper.event.entity.EntityMoveEvent event) { ejectBanned(event.getEntity(), event.getFrom(), event.getTo()); }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void vehicleEnter(org.bukkit.event.vehicle.VehicleEnterEvent event) {
        if (!(event.getEntered() instanceof Player p)) return;
        Land land = book.landAt(ProtectListener.chunk(event.getVehicle().getLocation())).orElse(null);
        if (land != null && land.banned.contains(p.getUniqueId()) && !plugin.bypass.contains(p.getUniqueId())) {
            event.setCancelled(true);
            p.sendActionBar(Component.text("You are banned from " + land.name + "."));
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void asyncChat(AsyncChatEvent event) {
        String selectedRealm = realmChatting.get(event.getPlayer().getUniqueId());
        if (!chatting.contains(event.getPlayer().getUniqueId()) && selectedRealm == null) {
            var original = event.renderer();
            var colors = chatColors.getOrDefault(event.getPlayer().getUniqueId(), Map.of());
            event.renderer((source, displayName, message, viewer) -> {
                NamedTextColor color = viewer instanceof Player target ? colors.get(target.getUniqueId()) : null;
                return original.render(source, color == null ? displayName : displayName.color(color), message, viewer);
            });
            return;
        }
        event.setCancelled(true);
        Player player = event.getPlayer();
        Component message = event.message();
        var viewers = Set.copyOf(event.viewers());
        var renderer = event.renderer();
        // Claim data and online membership are confined to the server thread.
        Bukkit.getScheduler().runTask(plugin, () -> { if (player.isOnline()) {
            clearInvalidChatMode(player);
            Realm realm = selectedRealm == null ? null : plugin.realms.realm(selectedRealm).orElse(null);
            boolean publicChat = selectedRealm == null ? book.landsOf(player.getUniqueId()).isEmpty()
                    : realm == null || !plugin.realms.members(realm).contains(player.getUniqueId());
            if (publicChat) {
                // Reuse this event's message, renderer and audience; do not recursively fire chat.
                for (var viewer : viewers) viewer.sendMessage(renderer.render(player, player.displayName(), message, viewer));
            } else if (realm != null) realmChat(player, realm, message);
            else chat(player, message);
        } });
    }

    void clearInvalidChatModes() {
        for (Player player : Bukkit.getOnlinePlayers()) clearInvalidChatMode(player);
    }

    private void clearInvalidChatMode(Player player) {
        UUID id = player.getUniqueId();
        if (chatting.contains(id) && book.landsOf(id).isEmpty() && chatting.remove(id))
            Msg.send(player, Msg.info("You are no longer in a city, so city chat is off."));
        String selected = realmChatting.get(id);
        if (selected != null) {
            Realm realm = plugin.realms.realm(selected).orElse(null);
            if ((realm == null || !plugin.realms.members(realm).contains(id)) && realmChatting.remove(id, selected))
                Msg.send(player, Msg.info("You are no longer in that realm, so realm chat is off."));
        }
    }

    /** Publish immutable colour data on the main thread; async renderers never read realm state. */
    void refreshChatColors() {
        Map<UUID, Map<UUID, NamedTextColor>> snapshot = new HashMap<>();
        long now = System.currentTimeMillis();
        for (Player source : Bukkit.getOnlinePlayers()) {
            Map<UUID, NamedTextColor> viewers = new HashMap<>();
            List<Realm> sourceRealms = plugin.realms.ofPlayer(source.getUniqueId());
            for (Player target : Bukkit.getOnlinePlayers()) {
                List<Realm> targetRealms = plugin.realms.ofPlayer(target.getUniqueId());
                boolean enemy = sourceRealms.stream().anyMatch(a -> targetRealms.stream().anyMatch(b -> plugin.realms.relation(a, b, now).equals("enemy")));
                boolean ally = sourceRealms.stream().anyMatch(a -> targetRealms.stream().anyMatch(b -> plugin.realms.relation(a, b, now).equals("ally")));
                if (enemy || ally) viewers.put(target.getUniqueId(), enemy ? NamedTextColor.RED : NamedTextColor.GREEN);
            }
            snapshot.put(source.getUniqueId(), Map.copyOf(viewers));
        }
        chatColors = Map.copyOf(snapshot);
    }

    void toggleRealmChat(Player p, Realm r) {
        chatting.remove(p.getUniqueId());
        if (realmChatting.remove(p.getUniqueId()) != null) Msg.send(p, Msg.info("Realm chat off."));
        else { realmChatting.put(p.getUniqueId(), r.name); Msg.send(p, Msg.info("Realm chat on.")); }
    }

    void realmChat(Player p, Realm r, Component message) {
        if (!plugin.realms.members(r).contains(p.getUniqueId())) { realmChatting.remove(p.getUniqueId()); Msg.send(p, Msg.info("You are no longer in that realm.")); return; }
        Component line = Component.text("[" + r.name + "] " + p.getName() + ": ", NamedTextColor.AQUA).append(message);
        for (UUID member : plugin.realms.members(r)) { Player target = Bukkit.getPlayer(member); if (target != null) Msg.send(target, line); }
    }

    private final Cooldown chatGap = new Cooldown();

    private void chat(Player p, Component message) {
        if (!chatGap.ready(p.getUniqueId(), System.currentTimeMillis(), Math.max(0, plugin.getConfig().getLong("chat.cooldown-ms", 1000)))) { Msg.send(p, Msg.info("Too fast: one city chat line per second.")); return; }
        withLand(p, l -> {
            Component line = Component.text("[" + l.name + "] " + p.getName() + ": ", NamedTextColor.GREEN).append(message);
            for (UUID member : l.members.keySet()) {
                Player target = Bukkit.getPlayer(member);
                if (target != null) Msg.send(target, line);
            }
        });
    }

    @EventHandler public void quit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        chatting.remove(id);
        realmChatting.remove(id);
        plugin.bypass.remove(id);
        cancelWarmup(event.getPlayer(), false);
        BukkitRunnable task = borders.remove(id);
        if (task != null) task.cancel();
    }

    private void show(Player p) {
        UUID id = p.getUniqueId();
        BukkitRunnable previous = borders.remove(id);
        if (previous != null) previous.cancel();
        BukkitRunnable task = new BukkitRunnable() {
            int seconds;
            public void run() {
                if (!p.isOnline() || seconds++ >= 10) { borders.remove(id); cancel(); return; }
                ChunkPos center = ProtectListener.chunk(p.getLocation());
                double y = p.getEyeLocation().getY();
                for (int dx = -4; dx <= 4; dx++) for (int dz = -4; dz <= 4; dz++) {
                    ChunkPos chunk = new ChunkPos(center.world(), center.x() + dx, center.z() + dz);
                    Land land = book.landAt(chunk).orElse(null);
                    if (land == null) continue;
                    Particle.DustOptions dust = new Particle.DustOptions(land.members.containsKey(id) ? Color.LIME : Color.RED, 1);
                    double x = chunk.x() * 16.0, z = chunk.z() * 16.0;
                    for (int i = 0; i < 16; i += 2) for (int h : new int[]{-1, 1}) {
                        particle(p, x + i, y + h, z, dust);
                        particle(p, x + i, y + h, z + 16, dust);
                        particle(p, x, y + h, z + i, dust);
                        particle(p, x + 16, y + h, z + i, dust);
                    }
                }
            }
        };
        borders.put(id, task);
        task.runTaskTimer(plugin, 0, 20);
    }

    private void particle(Player p, double x, double y, double z, Particle.DustOptions dust) {
        p.spawnParticle(Particle.DUST, x, y, z, 1, 0, 0, 0, 0, dust);
    }

    private void list(Player p, int page) {
        List<Land> all = book.list();
        int pages = Math.max(1, (all.size() + 9) / 10);
        page = Math.max(1, Math.min(page, pages));
        Msg.send(p, Msg.info("(page " + page + "/" + pages + ")"));
        for (int i = (page - 1) * 10; i < Math.min(page * 10, all.size()); i++) {
            Land land = all.get(i);
            Msg.send(p, Msg.button(land.name, "/c info " + land.name, "View city")
                    .append(Component.text(" " + land.members.size() + (land.members.size() == 1 ? " member" : " members"))));
        }
        if (page > 1) Msg.send(p, Msg.button("Previous", "/c list " + (page - 1), "Previous page"));
        if (page < pages) Msg.send(p, Msg.button("Next", "/c list " + (page + 1), "Next page"));
    }

    private void info(Player p, Land land) {
        Msg.send(p, Msg.info(land.name + " — owner: " + lands.name(land.owner) + "; members: " + land.members.size()
                + "; chunks: " + land.chunks.size() + (land.outposts.isEmpty() ? "" : " (" + land.outposts.size() + " outposts)")
                + "; charter: " + gov.charter(land.name).mode.name().toLowerCase(Locale.ROOT) + "."));
        if (land.occupiedBy != null) Msg.send(p, Msg.info(land.name + " is occupied by " + land.occupiedBy + ": it pays a daily tax per chunk and can't unclaim, declare war or leave its realm."));
        if (land.ruinedAt > 0) {
            Msg.send(p, Msg.info(land.name + " is in ruins and is deleted in " + plugin.ruins.daysLeft(land, System.currentTimeMillis()) + " days. ")
                    .append(Msg.button("Reclaim", "/c reclaim " + land.name, "Former members: rebuild it for " + Lots.money(plugin.ruins.settings().reclaimCost()))));
            plugin.shopCommands.tip(p, "ruins", GovPlugin.TIP_RUINS);
        } else if (land.balance < 0 && land.members.containsKey(p.getUniqueId())) {
            Msg.send(p, Msg.info(land.name + " is in debt: " + Lots.money(land.balance) + "."));
            plugin.shopCommands.tip(p, "debt", TIP_DEBT);
        }
        if (land.board != null) Msg.send(p, Msg.info("Board: " + land.board));
        if (land.neutral) Msg.send(p, Msg.info(land.name + " is neutral."));
        plugin.realmCommands.cityLink(p, land, false);
        for (Election e : gov.data().openElections(land.name)) Msg.send(p, Msg.info("Open election: " + e.role));
        Msg.send(p, Msg.info("Visitor flags: " + land.flags));
        for (Estate estate : land.estates.values()) Msg.send(p, Msg.info(estate.name + " — owner: " + lands.name(estate.owner) + " ")
                .append(Msg.button("Spawn (" + estate.spawnFee + ")", "/c spawn " + estate.name, "Visit " + estate.name)));
        if (land.members.containsKey(p.getUniqueId()) || land.flags.getOrDefault("public", false)) Msg.send(p, Msg.button("Spawn (" + land.spawnFee + ")", "/c spawn " + land.name, "Visit " + land.name));
    }

    void status(Player p) {
        book.estateAt(ProtectListener.chunk(p.getLocation())).ifPresent(e -> estateStatus(p, e));
        for (String name : book.landsOf(p.getUniqueId())) {
            Land land = book.land(name).orElseThrow();
            plugin.realmCommands.cityLink(p, land);
            for (UUID banned : land.banned) Msg.send(p, Msg.info(name + " banned: " + lands.name(banned) + " ")
                    .append(Msg.button("unban", "/c unban " + lands.name(banned) + " " + name, "Unban from " + name)));
            if (p.getUniqueId().equals(land.owner)) land.taxStrikes.forEach((who, count) -> {
                if (count >= plugin.getConfig().getInt("economy.tax-grace-days", 3))
                    Msg.send(p, Msg.info(name + ": " + lands.name(who) + " has " + count + " unpaid tax days."));
            });
            Integer ownStrikes = land.taxStrikes.get(p.getUniqueId());
            if (ownStrikes != null) Msg.send(p, Msg.info(name + ": you have " + ownStrikes + " unpaid tax days."));
        }
        Msg.send(p, Msg.button("Map", "/c map", "Click to claim").append(Component.space())
                .append(Msg.button("V Cities", "/c list", "Browse cities")).append(Component.space())
                .append(Msg.button("Flags", "/c flag", "City settings")).append(Component.space())
                .append(Msg.button("Spawn", "/c spawn", "Go home")));
    }

    /** Test servers only (/c test day): run the daily processor once now, whatever the clock says. */
    void testDay() { day.runDay(System.currentTimeMillis()); }

    void tickDay() {
        if (economy == null) return;
        ZonedDateTime now = ZonedDateTime.now();
        int hour = Math.max(0, Math.min(23, plugin.getConfig().getInt("economy.day-hour", 0)));
        LocalDate date = now.toLocalDate();
        if (now.getHour() < hour) date = date.minusDays(1);
        String key = date.toString();
        // Start a new installation without charging for a day before it was enabled.
        if (gov.data().lastEconomyDay == null) { gov.data().lastEconomyDay = key; return; }
        if (key.compareTo(gov.data().lastEconomyDay) <= 0) return;
        day.runDay(System.currentTimeMillis());
        gov.data().lastEconomyDay = key;
        for (Player p : Bukkit.getOnlinePlayers()) {
            for (String name : book.landsOf(p.getUniqueId())) {
                Land land = book.land(name).orElseThrow();
                if (land.balance < 0) plugin.shopCommands.tip(p, "debt", TIP_DEBT);
                if (land.ruinedAt > 0) plugin.shopCommands.tip(p, "ruins", GovPlugin.TIP_RUINS);
                int strikes = land.taxStrikes.getOrDefault(p.getUniqueId(), 0);
                if (strikes >= plugin.getConfig().getInt("economy.tax-grace-days", 3))
                    Msg.send(p, Msg.info(name + ": you have " + strikes + " unpaid tax days. You remain a member."));
            }
        }
    }

    private void estateStatus(Player p, Estate estate) {
        Msg.send(p, Msg.info(estate.name + " — owner: " + lands.name(estate.owner) + "; fee: " + estate.spawnFee
                + (estate.owner.equals(p.getUniqueId()) ? "; treasury: " + estate.balance : ""))
                .append(Component.space()).append(Msg.button("Spawn", "/c spawn " + estate.name, "Visit estate")));
        if (estate.owner.equals(p.getUniqueId())) Msg.send(p, Msg.button("Treasury", "/c estate treasury", "View ledger")
                .append(Component.space()).append(Msg.button("Public " + (estate.flags.getOrDefault("public", false) ? "off" : "on"),
                        "/c estate flag public " + (estate.flags.getOrDefault("public", false) ? "off" : "on"), "Toggle public spawn")));
    }
    private void estateCommand(Player p, String[] args) {
        UUID actor = p.getUniqueId(); long now = System.currentTimeMillis();
        ChunkPos chunk = ProtectListener.chunk(p.getLocation());
        if (args.length < 2) {
            book.estateAt(chunk).ifPresentOrElse(e -> estateStatus(p, e), () -> Msg.send(p, Msg.info("/c estate create <name> <owner>; claim, unclaim, delete, give, trust, untrust, setspawn, flag, fee, treasury, deposit, withdraw")));
            return;
        }
        String action = args[1].toLowerCase(Locale.ROOT);
        if (action.equals("create")) {
            if (args.length != 4) { Msg.send(p, Msg.info("Usage: /c estate create <name> <owner>")); return; }
            OfflinePlayer owner = Bukkit.getOfflinePlayerIfCached(args[3]);
            if (owner == null) { Msg.send(p, Msg.info("No known player called " + args[3])); return; }
            Msg.send(p, Msg.of(book.createEstate(actor, args[2], owner.getUniqueId(), spot(p.getLocation()), now))); return;
        }
        Estate estate = action.equals("delete") && args.length == 3 ? book.estate(args[2]).orElse(null) : book.estateAt(chunk).orElse(null);
        if (action.equals("claim")) {
            List<Estate> adjacent = new ArrayList<>();
            for (int[] d : new int[][]{{1,0},{-1,0},{0,1},{0,-1}}) book.estateAt(new ChunkPos(chunk.world(), chunk.x()+d[0], chunk.z()+d[1]))
                    .filter(e -> e.owner.equals(actor) || book.has(book.placeCity(e.name), actor, Perm.PLOTS))
                    .ifPresent(e -> { if (!adjacent.contains(e)) adjacent.add(e); });
            if (args.length == 3) estate = adjacent.stream().filter(e -> e.name.equalsIgnoreCase(args[2])).findFirst().orElse(null);
            else if (adjacent.size() == 1) estate = adjacent.getFirst();
            else {
                Msg.send(p, Msg.info("Choose a touching estate:"));
                for (Estate e : adjacent) Msg.send(p, Msg.button(e.name, "/c estate claim " + e.name, "Add this chunk"));
                return;
            }
        }
        if (estate == null) { Msg.send(p, Msg.info("Stand in an estate, or beside it to claim.")); return; }
        Result result;
        switch (action) {
            case "claim" -> result = book.claimEstate(actor, estate.name, chunk);
            case "unclaim" -> result = book.unclaimEstate(actor, estate.name, chunk);
            case "delete" -> result = book.deleteEstate(actor, estate.name);
            case "setspawn" -> result = book.setEstateSpawn(actor, estate.name, spot(p.getLocation()));
            case "give", "trust", "untrust" -> {
                if (args.length != 3) { Msg.send(p, Msg.info("Usage: /c estate " + action + " <player>")); return; }
                OfflinePlayer target = Bukkit.getOfflinePlayerIfCached(args[2]);
                if (target == null) { Msg.send(p, Msg.info("No known player called " + args[2])); return; }
                result = action.equals("give") ? book.giveEstate(actor, estate.name, target.getUniqueId())
                        : book.trustEstate(actor, estate.name, target.getUniqueId(), action.equals("trust"));
            }
            case "flag" -> {
                if (args.length != 4 || !args[2].equalsIgnoreCase("public") || !Set.of("on", "off").contains(args[3].toLowerCase(Locale.ROOT))) {
                    Msg.send(p, Msg.info("Usage: /c estate flag public <on|off>")); return;
                }
                result = book.publicEstate(actor, estate.name, args[3].equalsIgnoreCase("on"));
            }
            case "fee", "deposit", "withdraw" -> {
                if (args.length != 3) { Msg.send(p, Msg.info("Usage: /c estate " + action + " <amount>")); return; }
                double amount = Double.parseDouble(args[2]);
                result = switch (action) {
                    case "fee" -> book.fee(actor, estate.name, amount, plugin.getConfig().getDouble("economy.max-spawn-fee", 100));
                    case "deposit" -> bank.estateDeposit(actor, estate.name, amount, now);
                    default -> bank.estateWithdraw(actor, estate.name, amount, now);
                };
            }
            case "treasury" -> {
                if (!estate.owner.equals(actor)) { Msg.send(p, Msg.info("Only the estate owner can view its treasury.")); return; }
                estateStatus(p, estate);
                for (int i = estate.ledger.size()-1; i >= Math.max(0, estate.ledger.size()-10); i--) {
                    LedgerEntry entry = estate.ledger.get(i);
                    Msg.send(p, Msg.info(Instant.ofEpochMilli(entry.time()) + " " + (entry.who() == null ? "Estate" : lands.name(entry.who())) + " " + entry.amount() + " " + entry.reason()));
                }
                return;
            }
            default -> { Msg.send(p, Msg.info("Unknown estate command. Use /c estate.")); return; }
        }
        Msg.send(p, Msg.of(result));
    }
}
