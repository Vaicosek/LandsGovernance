package dev.abex.gov.bukkit;

import dev.abex.gov.core.*;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.Statistic;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ProxiedCommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

import java.util.*;

/** /c and its subcommands. Claims, membership and governance. */
final class GovCommand implements TabExecutor {
    private static final List<String> SUBS = List.of("realm", "rc", "building", "estate", "shop", "fee", "menu", "webmap", "create", "claim", "outpost", "reclaim", "unclaim", "invite", "join", "kick", "role", "lot", "leave", "delete", "owner", "vet", "elect", "run", "vote", "cancel", "charter", "admin", "sorter", "trade", "war", "spawn", "setspawn", "map", "flag", "deposit", "withdraw", "treasury", "tax", "upkeep", "ban", "unban", "chat", "show", "list", "info", "board", "neutral", "online", "here", "jail", "unjail", "bail", "rename", "gov", "heir", "oligarch", "revolt", "camp", "upgrade", "downgrade");

    private final GovPlugin plugin;
    private final ElectionService gov;
    private final NativeLands lands;
    private final LandBook book;

    GovCommand(GovPlugin plugin, ElectionService gov, NativeLands lands, LandBook book) {
        this.plugin = plugin;
        this.gov = gov;
        this.lands = lands;
        this.book = book;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String before = Governments.COMMAND.get();
        Governments.COMMAND.set(String.join(" ", args));   // an oligarchy proposal remembers how to approve it
        try { return handle(sender, command, label, args); }
        finally { if (before == null) Governments.COMMAND.remove(); else Governments.COMMAND.set(before); }
    }

    private boolean handle(CommandSender sender, Command command, String label, String[] args) {
        String sub = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        if (sub.equals("test")) return plugin.testCommands.command(sender, args);
        if (sub.equals("admin")) {
            admin(sender, args);
            plugin.features.clearInvalidChatModes();
            saveCommand(sub, args);
            return true;
        }
        // "/execute as <player> run city ..." and command blocks arrive wrapped
        if (sender instanceof ProxiedCommandSender proxied) sender = proxied.getCallee();
        if (!(sender instanceof Player p)) {
            Msg.send(sender, "Players only (staff: /c admin).");
            return true;
        }
        long now = System.currentTimeMillis();
        UUID id = p.getUniqueId();
        if (plugin.realmCommands.command(p, sub, args) || plugin.shopCommands.command(p, sub, args) || plugin.features.command(p, sub, args)) {
            plugin.observeAll(now);
            plugin.features.clearInvalidChatModes();
            saveCommand(sub, args);
            return true;
        }
        switch (sub) {
            case "create" -> {
                if (args.length < 2) { Msg.send(p, Msg.info("Usage: /c create <name>")); break; }
                String ip = p.getAddress() == null ? null : plugin.ipHash(p.getAddress().getAddress().getHostAddress());
                Result allowed = book.foundingAllowed(ip, now);
                if (!allowed.ok()) { Msg.send(p, Msg.of(allowed)); break; }
                Result made = book.create(id, args[1], Phase1.spot(p.getLocation()), now);
                if (made.ok()) { book.foundedFrom(ip, now); book.land(args[1]).ifPresent(plugin.settlements::founded);
                    String pageBase = plugin.getConfig().getString("feed.web_base", "").trim().replaceAll("/+$", "");
                    if (!pageBase.isEmpty()) plugin.shopCommands.tip(p, "city-page", "Your city has a public web page: " + pageBase + "/cities/" + CityPage.slug(args[1])
                            + " with its type, government, members, claims and shops. /c flag public-treasury on adds the treasury to it."); }
                if (!made.ok() && made.message().contains("city centres must be")) plugin.shopCommands.tip(p, "centre-distance", "City spacing: two city centres (the spawn, or the middle of the first chunk) must be at least " + (long) book.centreDistance + " blocks apart. Walk farther from the other city before /c create.");
                Msg.send(p, Msg.of(made));
            }
            case "gov", "heir", "oligarch", "revolt", "camp", "upgrade", "downgrade" -> plugin.govTypes.command(p, sub, args);
            case "claim" -> {
                Result claimed = book.claim(id, chunk(p));
                Msg.send(p, Msg.of(claimed));
                if (claimed.message().contains("can now declare war on you")) plugin.shopCommands.tip(p, "border-claim", "Border claim: you claimed land close to another realm. Until the claim is gone, or for 14 days at most, that realm can declare war on your city at the base price, whatever its age or size. Claim farther away to avoid it.");
            }
            case "menu" -> plugin.menu.open(p);
            case "help", "?" -> {
                Msg.send(p, Msg.info("Everything is in the menu: /c menu. Commands: " + String.join(", ", SUBS.stream().filter(s -> !s.equals("admin") && !s.equals("sorter")).toList()) + ". Type /c <command> for its usage."));
            }
            case "webmap" -> {
                String live = plugin.getConfig().getString("bluemap.url", "");
                boolean haveLive = live != null && !live.isBlank();
                if (!haveLive && (plugin.webMap == null || !plugin.webMap.enabled())) { Msg.send(p, Msg.info("The web map is off on this server.")); break; }
                String url = haveLive ? live : plugin.webMap.url();
                Msg.send(p, Msg.info("Web map of every city: ").append(Component.text(url, NamedTextColor.GOLD)
                        .clickEvent(net.kyori.adventure.text.event.ClickEvent.openUrl(url))));
                plugin.shopCommands.tip(p, "webmap", TIP_WEBMAP);
            }
            case "reclaim" -> {
                String name = args.length > 1 ? args[1] : book.landAt(chunk(p)).map(l -> l.name).orElse(null);
                if (name == null) { Msg.send(p, Msg.info("Usage: /c reclaim <city>")); break; }
                Result r = plugin.ruins.reclaim(id, name, now);
                Msg.send(p, Msg.of(r));
                if (r.ok()) lands.announce(name, lands.name(id) + " reclaimed " + name + " from its ruins.");
            }
            case "outpost" -> withLand(p, land -> {
                Result r = book.outpost(id, land, chunk(p), now);
                Msg.send(p, Msg.of(r));
                if (r.ok()) plugin.shopCommands.tip(p, "outpost", TIP_OUTPOST);
            });
            case "unclaim" -> {
                String city = book.landAt(chunk(p)).map(l -> l.name).orElse(null);
                Result r = book.unclaim(id, chunk(p), now);
                Msg.send(p, Msg.of(r));
                if (r.ok() && city != null) lands.announce(city, lands.name(id) + " unclaimed the chunk " + chunk(p).x() + ", " + chunk(p).z() + ".");
            }
            case "join" -> {
                Result joined = args.length < 2 ? Result.no("Usage: /c join <city>") : book.join(id, args[1], now);
                Msg.send(p, Msg.of(joined));
                Land city = joined.ok() ? book.land(args[1]).orElse(null) : null;
                if (city != null) {
                    if (city.board != null) Msg.send(p, Msg.info("Board of " + city.name + ": " + city.board));
                    plugin.realms.ofCity(city.name).filter(r -> r.board != null).ifPresent(r -> Msg.send(p, Msg.info("Board of " + r.name + ": " + r.board)));
                }
            }
            case "invite", "kick", "owner", "role" -> {
                if (args.length < 2 || (sub.equals("role") && args.length < 3)) {
                    Msg.send(p, Msg.of(Result.no("Usage: /c " + sub + " <player>" + (sub.equals("role") ? " <role>" : ""))));
                    break;
                }
                withTarget(p, args[1], target -> withLand(p, land -> {
                    Result result = switch (sub) {
                        case "invite" -> book.invite(id, land, target, now);
                        case "kick" -> book.kick(id, land, target, now);
                        case "owner" -> book.transfer(id, land, target, now);
                        default -> book.setRole(id, land, target, args[2]);
                    };
                    Msg.send(p, Msg.of(result));
                    if (result.ok() && sub.equals("invite")) {
                        Player invited = Bukkit.getPlayer(target);
                        if (invited != null) Msg.send(invited, Msg.info("Invited to " + land + ". ")
                                .append(Msg.button("Join", "/c join " + land, "Accept invitation")));
                    }
                }));
            }
            case "sorter" -> plugin.sorterCommands.command(p, args, plugin.testCommands.target(p));
            case "trade" -> plugin.tradeCommands.command(p, args);
            case "war" -> plugin.warCommands.command(p, args);
            case "building", "buildings" -> plugin.buildingCommands.command(p, args);
            case "lot" -> lot(p, args, now);
            case "leave" -> withLand(p, land -> Msg.send(p, Msg.of(book.leave(id, land))));
            case "delete" -> withLand(p, land -> {
                if (plugin.warCommands != null && plugin.warCommands.wars.ofCity(land).isPresent()) { Msg.send(p, Msg.info("You can't delete " + land + " while it is in a war. End the war first (/c war surrender).")); return; }
                Msg.send(p, Msg.of(book.delete(id, land, now)));
            });
            case "" -> status(p, now);
            case "vet" -> {
                long minutes = p.getStatistic(Statistic.PLAY_ONE_MINUTE) / 20 / 60;
                String ip = p.getAddress() == null ? null : p.getAddress().getAddress().getHostAddress();
                Msg.send(p, Msg.of(gov.tryVet(id, minutes, ip == null ? null : plugin.ipHash(ip))));
            }
            case "elect" -> {
                if (args.length < 2) {
                    Msg.send(p, Msg.info("Usage: /c elect <role> [hours]"));
                    break;
                }
                withLand(p, land -> {
                    int hours = args.length > 2 ? parseInt(args[2]) : 0;
                    Msg.send(p, Msg.of(gov.startElection(land, id, args[1], hours, now)));
                });
            }
            case "run" -> withLand(p, land -> Msg.send(p, Msg.of(gov.run(land, args.length > 1 ? args[1] : null, id, now))));
            case "vote" -> withLand(p, land -> {
                if (args.length < 2) {
                    ballot(p, land);
                    return;
                }
                Optional<UUID> cand = candidateByName(land, args[1]);
                Msg.send(p, cand.isEmpty()
                        ? Msg.of(Result.no(args[1] + " isn't standing in " + land + "."))
                        : Msg.of(gov.vote(land, id, cand.get(), now)));
            });
            case "cancel" -> withLand(p, land -> Msg.send(p, Msg.of(gov.cancel(land, id))));
            case "charter" -> withLand(p, land -> charter(p, land, args, now));
            default -> Msg.send(p, Msg.info("Unknown command. /c help lists them; /c menu opens the menu."));
        }
        plugin.observeAll(now);
        plugin.features.clearInvalidChatModes();
        saveCommand(sub, args);
        return true;
    }

    static final String TIP_WEBMAP = "Web map: click the link to see every city's land in your browser, coloured by realm. Striped chunks are lots on offer, red borders are cities at war, grey is ruins. It updates every 30 seconds.";
    static final String TIP_OUTPOST = "Outposts: a chunk of your city away from the rest, bought from the treasury. It counts toward your chunk limit; /c claim next to it grows it. Two cities must keep free chunks between them.";
    static final String TIP_LOTS = "Lots: a city can sell or rent out single chunks. Stand on one and use /c lot to see it; /c lot buy buys or rents it. Lot managers use /c lot sell <price>, /c lot rent <per day> and /c lot type shop|farm|arena|embassy. Embassy lots can be bought by players from other cities.";
    static final String TIP_RENT = "Rent: the rent is taken from your balance once a day. After 3 unpaid days the lot goes back to the city. /c lot revoke gives it back now.";

    /** /c lot [give <player> | revoke | sell <price> | rent <per day> | unsell | buy | type <type> | list] */
    private void lot(Player p, String[] args, long now) {
        UUID id = p.getUniqueId();
        ChunkPos here = chunk(p);
        String action = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "info";
        Lots lots = plugin.lots;
        Result r;
        switch (action) {
            case "give" -> {
                if (args.length != 3) { Msg.send(p, Msg.info("Usage: /c lot give <player>")); return; }
                withTarget(p, args[2], target -> Msg.send(p, Msg.of(book.givePlot(id, here, target))));
                return;
            }
            case "revoke" -> r = book.revokePlot(id, here);
            case "sell", "rent" -> {
                if (args.length != 3) { Msg.send(p, Msg.info("Usage: /c lot " + action + " <" + (action.equals("sell") ? "price" : "price per day") + ">")); return; }
                double amount;
                try { amount = Double.parseDouble(args[2]); } catch (NumberFormatException e) { Msg.send(p, Msg.info(MoneyAmounts.HELP)); return; }
                r = action.equals("sell") ? lots.sell(id, here, amount) : lots.rent(id, here, amount);
            }
            case "friend" -> {
                if (args.length != 4 || !Set.of("add", "remove").contains(args[2].toLowerCase(Locale.ROOT))) { Msg.send(p, Msg.info("Usage: /c lot friend add|remove <player>. Friends build and open containers on your lot.")); return; }
                plugin.shopCommands.tip(p, "lot-friend", "Lot friends: the holder of a lot adds up to 10 friends with /c lot friend add <player>. They can build and open containers on that lot only; the friends go away if you give the lot up.");
                boolean add = args[2].equalsIgnoreCase("add");
                withTarget(p, args[3], target -> Msg.send(p, Msg.of(book.lotFriend(id, here, target, add))));
                return;
            }
            case "unsell" -> r = lots.unsell(id, here);
            case "buy" -> r = lots.buy(id, here, now);
            case "type" -> {
                if (args.length != 3) { Msg.send(p, Msg.info("Usage: /c lot type default|shop|farm|arena|embassy")); return; }
                r = lots.type(id, here, args[2]);
            }
            case "list" -> {
                Land land = args.length > 2 ? book.land(args[2]).orElse(null) : book.landAt(here).orElse(null);
                if (land == null) { Msg.send(p, Msg.info("Stand in a city or use /c lot list <city>.")); return; }
                var offers = lots.offers(land);
                if (offers.isEmpty()) Msg.send(p, Msg.info(land.name + " has no lots on offer."));
                for (var e : offers) {
                    ChunkPos c = ChunkPos.fromKey(e.getKey());
                    Lot l = e.getValue();
                    Msg.send(p, Msg.info(land.name + " lot at x " + (c.x() * 16 + 8) + ", z " + (c.z() * 16 + 8) + " (" + l.type + "): "
                            + (l.price >= 0 ? "for sale " + Lots.money(l.price) : "rent " + Lots.money(l.rent) + " a day")));
                }
                plugin.shopCommands.tip(p, "lots", TIP_LOTS);
                return;
            }
            default -> {
                Land land = book.landAt(here).orElse(null);
                if (land == null) { Msg.send(p, Msg.info("Wilderness: no lot here.")); return; }
                UUID holder = land.plots.get(here.key());
                Lot l = Lots.at(land, here).orElse(null);
                String type = l == null ? "default" : l.type;
                Component line = Msg.info(land.name + " lot: " + (holder == null ? "held by the city" : (l != null && l.rented ? "rented by " : "held by ") + lands.name(holder))
                        + ", type " + type + ". " + Lots.explain(type));
                if (l != null && l.offered()) line = line.append(Component.space()).append(Msg.button(l.price >= 0 ? "Buy " + Lots.money(l.price) : "Rent " + Lots.money(l.rent) + "/day",
                        "/c lot buy", l.price >= 0 ? "Buy this lot" : "Rent this lot"));
                Msg.send(p, line);
                plugin.shopCommands.tip(p, "lots", TIP_LOTS);
                return;
            }
        }
        Msg.send(p, Msg.of(r));
        if (r.ok()) {
            plugin.shopCommands.tip(p, "lots", TIP_LOTS);
            if (action.equals("buy") && Lots.at(book.landAt(here).orElseThrow(), here).map(l -> l.rented).orElse(false)) plugin.shopCommands.tip(p, "lot-rent", TIP_RENT);
        }
    }

    private void saveCommand(String sub, String[] args) {
        // Also flush failed commands: a payout may have succeeded before a later one failed.
        String action = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "";
        boolean money = sub.equals("lot") && action.equals("buy") || Set.of("create", "deposit", "withdraw", "tax", "delete", "kick", "leave", "ban").contains(sub)
                || sub.equals("estate") && Set.of("deposit", "withdraw", "delete").contains(action)
                || sub.equals("realm") && Set.of("deposit", "withdraw", "tax", "delete", "create").contains(action)
                || sub.equals("admin") && action.equals("delete");
        boolean journaled = Set.of("deposit", "withdraw").contains(sub)
                || (sub.equals("estate") || sub.equals("realm")) && Set.of("deposit", "withdraw").contains(action);
        if (journaled) plugin.saveSoon(); else if (money) plugin.saveForEdits(); else plugin.save();
    }

    private void status(Player p, long now) {
        plugin.features.status(p);
        UUID id = p.getUniqueId();
        Land here = book.landAt(chunk(p)).orElse(null);
        // Cities the player belongs to already got their realm line from features.status above.
        if (here != null && !here.members.containsKey(id)) plugin.realmCommands.cityLink(p, here);
        if (here == null) Msg.send(p, Msg.info("Wilderness."));
        else {
            UUID plot = here.plots.get(chunk(p).key());
            Msg.send(p, Msg.info(here.name + ": owner " + lands.name(here.owner) + ", your role: "
                    + here.members.getOrDefault(id, "visitor") + (plot == null ? "" : ", lot owner: " + lands.name(plot)) + "."));
        }
        Msg.send(p, gov.isVetted(id)
                ? Msg.info("You are vetted.")
                : Msg.info("You are not vetted, so you can't vote or run. ")
                .append(Msg.button("Get vetted", "/c vet", "Needs " + gov.settings().minPlaytimeHours() + " h playtime")));
        List<String> mine = book.landsOf(id);
        if (mine.isEmpty()) {
            Msg.send(p, Msg.info("You aren't a member of any city."));
            return;
        }
        for (String land : mine) {
            long days = gov.tenureDays(land, id, now);
            String role = lands.roleOf(land, id).orElse("-");
            Charter c = gov.charter(land);
            Msg.send(p, Msg.info(land + ": " + role + (days >= 0 ? ", " + days + " days" : "")
                    + ". Charter: " + c.mode.name().toLowerCase(Locale.ROOT)
                    + (c.revokeAt > 0 ? " (ending)" : "") + "."));
            for (Election e : gov.data().openElections(land)) {
                long h = Math.max(0, (e.closes - now) / 3_600_000L);
                Msg.send(p, Component.text("  Election for " + e.role + ", closes in " + h + " h, "
                                + e.candidates.size() + " standing. ", NamedTextColor.GRAY)
                        .append(Msg.button("Vote", "/c vote", "See the candidates"))
                        .append(Component.space())
                        .append(Msg.button("Stand", "/c run " + e.role, "Stand for " + e.role)));
            }
        }
    }

    private void ballot(Player p, String land) {
        List<Election> open = gov.data().openElections(land);
        if (open.isEmpty()) {
            Msg.send(p, Msg.info("No open election in " + land + "."));
            return;
        }
        for (Election e : open) {
            Map<UUID, Integer> tally = e.tally();
            UUID mine = e.votes.get(p.getUniqueId());
            Msg.send(p, Msg.info("Election for " + e.role + ":"));
            if (e.candidates.isEmpty()) Msg.send(p, Component.text("  Nobody is standing yet.", NamedTextColor.GRAY));
            for (UUID c : e.candidates) {
                String name = lands.name(c);
                Msg.send(p, Component.text("  " + name + " (" + tally.get(c) + ") ", NamedTextColor.WHITE)
                        .append(c.equals(mine)
                                ? Component.text("your vote", NamedTextColor.GREEN)
                                : Msg.button("Vote", "/c vote " + name, "Vote for " + name + " as " + e.role)));
            }
        }
    }

    private void charter(Player p, String land, String[] args, long now) {
        UUID id = p.getUniqueId();
        if (args.length >= 3 && args[1].equalsIgnoreCase("sign")) {
            Charter.Mode m = switch (args[2].toLowerCase(Locale.ROOT)) {
                case "council" -> Charter.Mode.COUNCIL;
                case "republic" -> Charter.Mode.REPUBLIC;
                default -> null;
            };
            Msg.send(p, m == null ? Msg.info("Charters: council or republic.") : Msg.of(gov.signCharter(land, id, m, now)));
        } else if (args.length >= 2 && args[1].equalsIgnoreCase("revoke")) {
            Msg.send(p, Msg.of(gov.revokeCharter(land, id, now)));
        } else {
            Charter c = gov.charter(land);
            Msg.send(p, Msg.info(land + " charter: " + c.mode.name().toLowerCase(Locale.ROOT) + ". ")
                    .append(Msg.button("Council", "/c charter sign council", "Owner can't cancel elections; offices are re-elected every "
                            + gov.settings().termDays() + " days"))
                    .append(Component.space())
                    .append(Msg.button("Republic", "/c charter sign republic", "Like council, and the owner is elected too")));
        }
    }

    /** Admin chunk snapshots (from UnitedRestoration): /c admin snapshot save|restore|has|delete, saveland|restoreland <city>. */
    private void snapshot(CommandSender s, String[] args) {
        String usage = "/c admin snapshot save|restore|has|delete (your chunk), saveland|restoreland <city>";
        ChunkSnapshots snaps = plugin.snapshots;
        if (args.length < 3) { Msg.send(s, Msg.info(usage)); return; }
        String action = args[2].toLowerCase(Locale.ROOT);
        if (action.equals("saveland") || action.equals("restoreland")) {
            if (args.length < 4) { Msg.send(s, Msg.info(usage)); return; }
            Optional<Land> land = book.land(args[3]);
            if (land.isEmpty()) { Msg.send(s, Msg.info("No city called " + args[3] + ".")); return; }
            List<ChunkPos> chunks = land.get().chunks.stream().map(ChunkPos::fromKey).toList();
            boolean save = action.equals("saveland");
            Msg.send(s, Msg.info((save ? "Saving " : "Restoring ") + chunks.size() + " chunks of " + land.get().name + ", one per tick..."));
            (save ? snaps.saveAll(chunks) : snaps.restoreAll(chunks)).thenAccept(n -> Bukkit.getScheduler().runTask(plugin,
                    () -> Msg.send(s, Msg.info((save ? "Saved " : "Restored ") + n + " of " + chunks.size() + " chunks."))));
            return;
        }
        if (!(s instanceof Player p)) { Msg.send(s, Msg.info("Players only.")); return; }
        org.bukkit.Chunk chunk = p.getLocation().getChunk();
        switch (action) {
            case "save" -> snaps.save(chunk).thenAccept(ok -> Bukkit.getScheduler().runTask(plugin,
                    () -> Msg.send(s, Msg.info(ok ? "Snapshot of this chunk saved." : "Save failed, see the console."))));
            case "restore" -> snaps.restore(chunk.getWorld(), chunk.getX(), chunk.getZ()).thenAccept(ok -> Bukkit.getScheduler().runTask(plugin,
                    () -> Msg.send(s, Msg.info(ok ? "Chunk restored from its snapshot." : "No snapshot for this chunk."))));
            case "has" -> Msg.send(s, Msg.info(snaps.has(chunk.getWorld(), chunk.getX(), chunk.getZ()) ? "This chunk has a snapshot." : "No snapshot for this chunk."));
            case "delete" -> Msg.send(s, Msg.info(snaps.delete(chunk.getWorld(), chunk.getX(), chunk.getZ()) ? "Snapshot deleted." : "No snapshot for this chunk."));
            default -> Msg.send(s, Msg.info(usage));
        }
    }

    private void admin(CommandSender s, String[] args) {
        if (!s.hasPermission("cities.admin")) {
            Msg.send(s, Msg.info("No permission."));
            return;
        }
        if (args.length >= 2 && args[1].equalsIgnoreCase("bypass")) {
            if (!(s instanceof Player player)) { Msg.send(s, Msg.info("Players only.")); return; }
            UUID id = player.getUniqueId();
            boolean enabled = plugin.bypass.add(id);
            if (!enabled) plugin.bypass.remove(id);
            Msg.send(s, Msg.info("Protection bypass " + (enabled ? "on." : "off.")));
            return;
        }
        if (args.length >= 2 && args[1].equalsIgnoreCase("road")) {
            String act = args.length > 2 ? args[2].toLowerCase(Locale.ROOT) : "toggle";
            Player pl = s instanceof Player sp ? sp : args.length > 2 ? plugin.getServer().getPlayerExact(args[2]) : null; // the console names a player: /c admin road <player>
            if (pl == null && !act.equals("list")) { Msg.send(s, Msg.info("Stand in the chunk (players) or name the player: /c admin road <player>.")); return; }
            String ck = pl == null ? "" : ProtectListener.chunk(pl.getLocation()).key();
            if (act.equals("list")) { Msg.send(s, Msg.info(plugin.wilderness.guard.roadCount() + " road/rail chunks are marked.")); return; }
            boolean on = plugin.wilderness.guard.toggleRoad(ck);
            Msg.send(s, Msg.info("This chunk is " + (on ? "now marked as road/rail: unclaimed blocks here can't be broken." : "no longer marked as road/rail.")));
            plugin.saveSoon();
            return;
        }
        if (args.length >= 2 && args[1].equalsIgnoreCase("snapshot")) {
            snapshot(s, args);
            return;
        }
        if (args.length >= 2 && args[1].equalsIgnoreCase("trade")) {
            plugin.tradeCommands.admin(s, args);
            return;
        }
        if (args.length >= 2 && args[1].equalsIgnoreCase("war")) {
            plugin.warCommands.admin(s, args);
            return;
        }
        // /c admin settle <city> <camp|village|city>: set the settlement type directly (staff and tests)
        if (args.length >= 4 && args[1].equalsIgnoreCase("settle")) {
            Land land = book.land(args[2]).orElse(null);
            Settlements.Type t = Settlements.Type.parse(args[3]);
            if (land == null || t == null || t == Settlements.Type.CAPITAL) { Msg.send(s, Msg.info("Usage: /c admin settle <city> <camp|village|city>")); return; }
            land.settlement = t.label();
            Msg.send(s, Msg.info(land.name + " is a " + t.label() + " now."));
            return;
        }
        // /c admin ruin <city> [expire]: ruin a city now, or let its ruin be deleted on the next check (staff and tests)
        if (args.length >= 3 && args[1].equalsIgnoreCase("ruin")) {
            Land land = book.land(args[2]).orElse(null);
            if (land == null) { Msg.send(s, Msg.info("No city called " + args[2] + ".")); return; }
            long now = System.currentTimeMillis();
            if (args.length >= 4 && args[3].equalsIgnoreCase("expire")) {
                if (land.ruinedAt == 0) { Msg.send(s, Msg.info(land.name + " is not in ruins.")); return; }
                land.ruinedAt = now - plugin.ruins.settings().ruinMillis();
                plugin.ruinsTick();
                Msg.send(s, Msg.info(book.land(args[2]).isPresent() ? land.name + " is still there." : "The ruin of " + land.name + " was deleted."));
                return;
            }
            plugin.ruins.ruin(land, now, "staff");
            lands.announce(land.name, land.name + " fell into ruin.");
            Msg.send(s, Msg.info(land.name + " is now in ruins."));
            return;
        }
        if (args.length < 3) {
            Msg.send(s, Msg.info("/c admin vet|unvet <player>, close|delete <city>, bypass, snapshot save|restore|has|delete|saveland|restoreland, trade ..., war start|end <city>, ruin <city> [expire]"));
            return;
        }
        switch (args[1].toLowerCase(Locale.ROOT)) {
            case "vet", "unvet" -> {
                OfflinePlayer target = Bukkit.getOfflinePlayerIfCached(args[2]);
                if (target == null) {
                    Msg.send(s, Msg.info("Never seen a player called " + args[2] + "."));
                    return;
                }
                boolean vet = args[1].equalsIgnoreCase("vet");
                gov.setVetted(target.getUniqueId(), vet, s.getName());
                Msg.send(s, Msg.info(args[2] + (vet ? " is now vetted." : " is no longer vetted.")));
            }
            case "delete" -> {
                Result result = book.adminDelete(args[2]);
                Msg.send(s, Msg.of(result));
                if (result.ok()) plugin.getLogger().warning(s.getName() + " deleted city " + args[2] + "; open elections voided.");
            }
            case "close", "end" -> Msg.send(s, Msg.of(gov.closeNow(args[2], System.currentTimeMillis())));
            // staff support and testing: run /c as an online player; their replies are copied back to you
            case "as" -> {
                Player target = Bukkit.getPlayerExact(args[2]);
                if (target == null || args.length < 4) {
                    Msg.send(s, Msg.info("/c admin as <online player> <city command...>"));
                    return;
                }
                Msg.echo = s;
                try {
                    target.performCommand("c " + String.join(" ", Arrays.copyOfRange(args, 3, args.length)));
                } finally {
                    Msg.echo = null;
                }
            }
            default -> Msg.send(s, Msg.info("/c admin vet|unvet <player>, /c admin close <city>"));
        }
    }

    /** The land you stand in if you're a member there, else your only land. */
    private void withLand(Player p, java.util.function.Consumer<String> action) {
        UUID id = p.getUniqueId();
        Land here = book.landAt(chunk(p)).orElse(null);
        if (here != null && here.members.containsKey(id)) {
            action.accept(here.name);
            return;
        }
        List<String> mine = book.landsOf(id);
        if (mine.size() == 1) action.accept(mine.getFirst());
        else if (mine.isEmpty()) Msg.send(p, Msg.info("You aren't a member of any city."));
        else Msg.send(p, Msg.info("You're in several cities (" + String.join(", ", mine) + "). Stand inside the one you mean."));
    }

    private Optional<UUID> candidateByName(String land, String name) {
        return gov.data().openElections(land).stream()
                .flatMap(e -> e.candidates.stream())
                .filter(c -> lands.name(c).equalsIgnoreCase(name))
                .findFirst();
    }

    private static ChunkPos chunk(Player player) {
        return ProtectListener.chunk(player.getLocation());
    }

    private void withTarget(Player player, String name, java.util.function.Consumer<UUID> action) {
        OfflinePlayer target = Bukkit.getPlayerExact(name);
        if (target == null) target = Bukkit.getOfflinePlayerIfCached(name);
        if (target == null) Msg.send(player, Msg.of(Result.no("No known player called " + name + ".")));
        else action.accept(target.getUniqueId());
    }

    private static int parseInt(String s) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static List<String> matching(List<String> choices, String prefix) {
        return choices.stream().filter(s -> s.toLowerCase(Locale.ROOT).startsWith(prefix.toLowerCase(Locale.ROOT))).toList();
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        String sub = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        if (sub.equals("test")) {
            if (!plugin.testCommands.enabled() || !TestCommands.allowed(sender)) return List.of();
            if (args.length == 2) return matching(List.of("click", "sign", "inv", "look", "as"), args[1]);
            if (args.length == 3) return matching(Bukkit.getOnlinePlayers().stream().map(Player::getName).toList(), args[2]);
            return List.of();
        }
        if (args.length == 1 && plugin.testCommands.enabled() && TestCommands.allowed(sender)) {
            List<String> choices = new ArrayList<>(SUBS); choices.add("test");
            return matching(choices, args[0]);
        }
        if (sub.equals("realm") && sender instanceof Player p) return plugin.realmCommands.complete(p, args);
        if (sub.equals("shop")) {
            if (args.length == 2) return matching(List.of("create", "default", "copy", "remove", "buy", "sell", "log", "web", "depot"), args[1]);
            if (args.length == 3 && args[1].equalsIgnoreCase("depot")) return matching(List.of("create", "remove", "link"), args[2]);
            if (args.length == 3 && args[1].equalsIgnoreCase("copy")) return matching(List.of("off"), args[2]);
            if (args.length >= 3 && args[1].equalsIgnoreCase("default")) {
                if (args.length % 2 == 1) return matching(List.of("qty", "buy", "sell"), args[args.length - 1]);
                return matching(args[args.length - 2].equalsIgnoreCase("qty") ? List.of("1", "3", "5", "7", "9") : List.of("-"), args[args.length - 1]);
            }
            if (args.length == 3 && args[1].equalsIgnoreCase("log")) {
                List<String> choices = new ArrayList<>(List.of("1"));
                if (sender.hasPermission("cities.admin")) Bukkit.getOnlinePlayers().forEach(p -> choices.add(p.getName()));
                return matching(choices, args[2]);
            }
            if (args.length == 4 && args[1].equalsIgnoreCase("log") && sender.hasPermission("cities.admin")) return matching(List.of("1"), args[3]);
        }
        if ((args.length == 2 && Set.of("elect", "run").contains(sub)) || (args.length == 3 && sub.equals("role"))) {
            return matching(book.roles().names(), args[args.length - 1]);
        }
        if (args.length == 2 && sub.equals("reclaim")) return matching(book.list().stream().filter(l -> l.ruinedAt > 0).map(l -> l.name).toList(), args[1]);
        if (args.length == 2 && Set.of("join", "spawn", "info").contains(sub)) {
            List<String> places = new ArrayList<>(book.list().stream().map(l -> l.name).toList());
            if (sub.equals("spawn")) book.list().forEach(l -> l.estates.values().forEach(e -> places.add(e.name)));
            return matching(places, args[1]);
        }
        if (args.length == 3 && sub.equals("spawn")) return matching(book.land(args[1]).stream()
                .flatMap(l -> l.estates.values().stream()).map(e -> e.name).toList(), args[2]);
        if (sub.equals("estate")) {
            if (args.length == 2) return matching(List.of("create", "claim", "unclaim", "delete", "give", "trust", "untrust", "setspawn", "fee", "flag", "treasury", "deposit", "withdraw"), args[1]);
            if ((args.length == 4 && args[1].equalsIgnoreCase("create")) || (args.length == 3 && Set.of("give", "trust", "untrust").contains(args[1].toLowerCase(Locale.ROOT))))
                return matching(Bukkit.getOnlinePlayers().stream().map(Player::getName).toList(), args[args.length-1]);
            if (args.length == 3 && Set.of("delete", "claim").contains(args[1].toLowerCase(Locale.ROOT)))
                return matching(book.list().stream().flatMap(l -> l.estates.values().stream()).map(e -> e.name).toList(), args[2]);
            if (args.length == 3 && args[1].equalsIgnoreCase("flag")) return matching(List.of("public"), args[2]);
            if (args.length == 4 && args[1].equalsIgnoreCase("flag")) return matching(List.of("on", "off"), args[3]);
        }
        if (args.length == 2 && sub.equals("lot")) return matching(List.of("give", "revoke", "sell", "rent", "unsell", "buy", "type", "list", "friend"), args[1]);
        if (args.length == 3 && sub.equals("lot") && args[1].equalsIgnoreCase("type")) return matching(new ArrayList<>(new TreeSet<>(Lot.TYPES)), args[2]);
        if (args.length == 3 && sub.equals("lot") && args[1].equalsIgnoreCase("list")) return matching(book.list().stream().map(l -> l.name).toList(), args[2]);
        if ((args.length == 2 && Set.of("invite", "kick", "owner", "role", "ban", "unban").contains(sub))
                || (args.length == 3 && sub.equals("lot") && args[1].equalsIgnoreCase("give"))
                || (args.length == 3 && sub.equals("admin") && Set.of("vet", "unvet").contains(args[1].toLowerCase(Locale.ROOT)))) {
            return matching(Bukkit.getOnlinePlayers().stream().map(Player::getName).toList(), args[args.length - 1]);
        }
        if (args.length == 2 && sub.equals("flag")) return matching(new ArrayList<>(Land.defaultFlags().keySet()), args[1]);
        if (args.length == 3 && sub.equals("flag")) return matching(List.of("on", "off"), args[2]);
        if (args.length == 1) return SUBS.stream().filter(s -> s.startsWith(args[0].toLowerCase(Locale.ROOT))).toList();
        if (args.length == 2 && args[0].equalsIgnoreCase("charter")) return List.of("sign", "revoke");
        if (args.length == 3 && args[0].equalsIgnoreCase("charter")) return List.of("council", "republic");
        if (args.length == 2 && args[0].equalsIgnoreCase("sorter")) return List.of("create", "target", "overflow", "info", "remove");
        if (args.length == 2 && args[0].equalsIgnoreCase("admin")) return List.of("vet", "unvet", "close", "bypass", "delete", "snapshot", "trade", "war", "ruin", "settle", "road");
        if (args.length == 3 && args[0].equalsIgnoreCase("admin") && args[1].equalsIgnoreCase("war")) return List.of("start", "end");
        if (args.length == 2 && args[0].equalsIgnoreCase("war")) return List.of("declare", "surrender", "abandon", "info", "revolt", "peace", "chat");
        if (args.length == 3 && args[0].equalsIgnoreCase("war") && args[1].equalsIgnoreCase("peace")) return List.of("propose", "white", "pay", "chunks", "free", "accept", "decline", "cancel");
        if (args.length == 2 && args[0].equalsIgnoreCase("building")) return List.of("create", "check", "list", "types", "remove", "boat");
        if (args.length == 3 && args[0].equalsIgnoreCase("building") && args[1].equalsIgnoreCase("create")) return new ArrayList<>(plugin.warCommands.buildings.rules.types.keySet());
        if (args.length == 3 && args[0].equalsIgnoreCase("admin") && args[1].equalsIgnoreCase("trade")) return List.of("create", "remove", "info", "restock", "template", "dropoff", "reload");
        if (args.length == 2 && args[0].equalsIgnoreCase("trade")) return List.of("accept");
        if (args.length == 3 && args[0].equalsIgnoreCase("admin") && args[1].equalsIgnoreCase("snapshot")) return List.of("save", "restore", "has", "delete", "saveland", "restoreland");
        if (args.length == 2 && args[0].equalsIgnoreCase("vote") && sender instanceof Player p) {
            List<String> out = new ArrayList<>();
            for (String land : book.landsOf(p.getUniqueId())) {
                for (Election e : gov.data().openElections(land)) e.candidates.forEach(c -> out.add(lands.name(c)));
            }
            return out;
        }
        return List.of();
    }
}
