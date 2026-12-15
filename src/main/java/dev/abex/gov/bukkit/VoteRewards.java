package dev.abex.gov.bukkit;

import com.vexsoftware.votifier.model.Vote;
import com.vexsoftware.votifier.model.VotifierEvent;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;

import java.util.*;

/** Vote reward: a vote from a listing site pays the player money (config votes.reward), once per service per cooldown. Loaded only when NuVotifier is installed. */
final class VoteRewards implements Listener {
    static final String TIP = "Voting: vote for the server on the listing sites and you are paid for each vote (the server announces it). Look for the vote links on the Discord or the website.";

    private final GovPlugin plugin;
    private final dev.abex.gov.core.VoteLedger ledger = new dev.abex.gov.core.VoteLedger();

    VoteRewards(GovPlugin plugin) { this.plugin = plugin; }

    @EventHandler
    public void onVote(VotifierEvent event) {
        Vote vote = event.getVote();
        String name = vote.getUsername();
        if (name == null || name.isBlank()) return;
        OfflinePlayer who = plugin.getServer().getOfflinePlayerIfCached(name);
        if (who == null) who = plugin.getServer().getOfflinePlayer(name);
        if (who.getPlayer() == null && !who.hasPlayedBefore()) { plugin.getLogger().info("[vote] " + name + " voted on " + vote.getServiceName() + " but has never joined this server: no reward."); return; }
        long now = System.currentTimeMillis();
        long cooldown = (long) (Math.max(0, plugin.getConfig().getDouble("votes.cooldown-hours", 12)) * 3_600_000L);
        String svc = vote.getServiceName();
        switch (ledger.check(who.getUniqueId(), svc, plugin.getConfig().getStringList("votes.sites"), now, cooldown)) {
            case UNLISTED_SITE -> { plugin.getLogger().info("[vote] " + name + " voted on unlisted site \"" + svc + "\": no reward (list real sites in votes.sites)."); return; }
            case COOLDOWN -> { plugin.getLogger().info("[vote] " + name + " voted on " + svc + " again inside the cooldown: no reward."); return; }
            case DAILY_CAP -> { plugin.getLogger().info("[vote] " + name + " already got a reward for every listed site today: no reward."); return; }
            case PAY -> { }
        }
        double reward = Math.max(0, plugin.getConfig().getDouble("votes.reward", 100));
        var eco = plugin.economy();
        if (eco == null || reward <= 0) { plugin.getLogger().info("[vote] " + name + " voted on " + vote.getServiceName() + " (no money reward configured)"); return; }
        try { eco.deposit(who.getUniqueId(), reward); }
        catch (RuntimeException ex) { plugin.getLogger().info("[vote] " + name + " voted on " + vote.getServiceName() + " but the reward could not be paid (" + ex.getMessage() + ")."); return; }
        ledger.paid(who.getUniqueId(), svc, now);
        plugin.getLogger().info("[vote] " + name + " voted on " + vote.getServiceName() + ": paid " + reward);
        Player online = who.getPlayer();
        if (online != null) { Msg.send(online, Msg.info("Thanks for voting on " + vote.getServiceName() + "! You got " + reward + ".")); plugin.shopCommands.tip(online, "vote", TIP); }
        if (plugin.getConfig().getBoolean("votes.announce", true)) plugin.getServer().broadcast(net.kyori.adventure.text.Component.text(name + " voted for the server and got " + reward + ". Thank you!"));
    }
}
