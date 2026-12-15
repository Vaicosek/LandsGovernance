package dev.abex.gov.bukkit;

import dev.abex.gov.core.*;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.*;

/** /c gov, /c heir, /c oligarch, /c revolt, /c camp: the government type of a city. */
final class GovTypes {
    static final String TIP_GOV = "Government: /c gov <kingdom|republic|oligarchy|dictatorship|horde> sets how your city is ruled. Kingdom: the owner rules and names an heir (/c heir). Republic: elected owner. Oligarchy: 3-5 oligarchs decide withdrawals, war, tax and claims together (/c oligarch add), lower upkeep. Dictatorship: cheap fast wars, low tax cap, but 60% of members can /c revolt. Horde: tiny, no upkeep, no lots, the camp moves (/c camp). A change costs money and has a cooldown.";
    static final String TIP_HEIR = "Heir: /c heir <member> names who takes over your kingdom when you leave (/c heir step-down) or stay away too long. /c heir none clears it.";
    static final String TIP_OLIGARCH = "Oligarchy: the owner names oligarchs with /c oligarch add <member>. A decision (withdraw, war, tax, claim) needs most oligarchs: one runs the command, the others run the same command to confirm.";
    static final String TIP_REVOLT = "Revolt: in a dictatorship, /c revolt joins a rising. When 60% of the other members join within the window, the city becomes a republic.";
    static final String TIP_UPGRADE = "Settlement: a new city starts as a camp (up to 4 chunks, no upkeep, no lots, no depot; it turns back into free land after 7 days with nobody online). /c upgrade grows it: village (3 members, lots, small upkeep, tax cap), then city (6 members, 8 chunks, depots, full features). A realm's capital city gets bonus claims and 3 outposts. /c downgrade warns before it takes anything.";
    static final String TIP_CAMP = "Horde camp: /c camp moves your horde onto the free chunk you stand on for a fee. A horde has one small camp, no upkeep, no lots, double war points.";

    private final GovPlugin plugin;
    private final LandBook book;
    private final Governments gov;
    private final Settlements settle;

    GovTypes(GovPlugin plugin, LandBook book, Governments gov, Settlements settle) { this.plugin = plugin; this.book = book; this.gov = gov; this.settle = settle; }

    private Land mine(UUID id) {
        return book.list().stream().filter(l -> l.members.containsKey(id) && l.ruinedAt == 0).findFirst().orElse(null);
    }

    private UUID member(Land land, String name) {
        for (UUID u : land.members.keySet()) { String n = Bukkit.getOfflinePlayer(u).getName(); if (n != null && n.equalsIgnoreCase(name)) return u; }
        return null;
    }

    private String names(Collection<UUID> ids) {
        List<String> out = new ArrayList<>();
        for (UUID u : ids) { String n = Bukkit.getOfflinePlayer(u).getName(); out.add(n == null ? "?" : n); }
        return String.join(", ", out);
    }

    private static String types() { return Arrays.stream(Governments.Type.values()).map(Governments.Type::label).toList().toString(); }

    void command(Player p, String sub, String[] args) {
        long now = System.currentTimeMillis();
        UUID id = p.getUniqueId();
        Land land = mine(id);
        if (land == null) { Msg.send(p, Msg.info("You are not in a city.")); return; }
        switch (sub) {
            case "gov" -> {
                plugin.shopCommands.tip(p, "gov", TIP_GOV);
                if (args.length < 2) {
                    var s = gov.settings();
                    Msg.send(p, Msg.info(land.name + " is a " + gov.typeOf(land).label() + ". Types: " + types()
                            + ". /c gov <type> changes it (cost " + Lots.money(s.changeCost()) + ", every " + s.changeCooldownMillis() / 86_400_000L + " days)."));
                    if (gov.typeOf(land) == Governments.Type.OLIGARCHY) Msg.send(p, Msg.info("Oligarchs: " + names(gov.oligarchsOf(land))));
                    if (land.heir != null) Msg.send(p, Msg.info("Heir: " + names(List.of(land.heir))));
                    return;
                }
                Governments.Type t = Governments.Type.parse(args[1]);
                if (t == null) Msg.send(p, Msg.info("Types: " + types()));
                else Msg.send(p, Msg.of(gov.set(id, land, t, now)));
            }
            case "heir" -> {
                plugin.shopCommands.tip(p, "heir", TIP_HEIR);
                if (args.length < 2) { Msg.send(p, Msg.info("Usage: /c heir <member|none|step-down>. Kingdom only." + (land.heir == null ? "" : " Heir now: " + names(List.of(land.heir))))); return; }
                if (args[1].equalsIgnoreCase("step-down")) { Msg.send(p, Msg.of(gov.abdicate(id, land))); return; }
                if (args[1].equalsIgnoreCase("none")) { Msg.send(p, Msg.of(gov.setHeir(id, land, null))); return; }
                UUID heir = member(land, args[1]);
                Msg.send(p, heir == null ? Msg.info("No member called " + args[1] + ".") : Msg.of(gov.setHeir(id, land, heir)));
            }
            case "oligarch" -> {
                plugin.shopCommands.tip(p, "oligarch", TIP_OLIGARCH);
                if (args.length < 3 || !(args[1].equalsIgnoreCase("add") || args[1].equalsIgnoreCase("remove"))) {
                    Msg.send(p, Msg.info("Usage: /c oligarch <add|remove> <member>. Oligarchs now: " + names(gov.oligarchsOf(land)))); return; }
                UUID target = member(land, args[2]);
                Msg.send(p, target == null ? Msg.info("No member called " + args[2] + ".") : Msg.of(gov.oligarch(id, land, target, args[1].equalsIgnoreCase("add"))));
            }
            case "revolt" -> {
                plugin.shopCommands.tip(p, "revolt", TIP_REVOLT);
                Result r = gov.revolt(id, land, now);
                Msg.send(p, Msg.of(r));
                if (r.ok() && gov.typeOf(land) == Governments.Type.REPUBLIC) plugin.lands().announce(land.name, "The people of " + land.name + " overthrew the dictator: it is a republic now.");
            }
            case "upgrade" -> {
                plugin.shopCommands.tip(p, "upgrade", TIP_UPGRADE);
                Settlements.Type t = settle.typeOf(land);
                if (args.length >= 2 && args[1].equalsIgnoreCase("info")) {
                    var missing = settle.requirements(land);
                    Msg.send(p, Msg.info(land.name + " is a " + t.label() + ". " + (missing.isEmpty() ? "Ready: /c upgrade." : t == Settlements.Type.CITY || t == Settlements.Type.CAPITAL ? missing.getFirst() : "Next step needs: " + String.join("; ", missing) + ".")));
                    return;
                }
                Msg.send(p, Msg.of(settle.upgrade(id, land, now)));
            }
            case "downgrade" -> {
                plugin.shopCommands.tip(p, "upgrade", TIP_UPGRADE);
                Msg.send(p, Msg.of(settle.downgrade(id, land, args.length >= 2 && args[1].equalsIgnoreCase("confirm"))));
            }
            case "camp" -> {
                plugin.shopCommands.tip(p, "camp", TIP_CAMP);
                Msg.send(p, Msg.of(gov.moveCamp(id, land, ProtectListener.chunk(p.getLocation()), Phase1.spot(p.getLocation()), now)));
            }
            default -> { }
        }
    }
}
