package dev.abex.gov.bukkit;

import dev.abex.gov.core.Placeholders;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;

/** %vcities_...% for PlaceholderAPI. Loaded by reflection only when PlaceholderAPI runs. */
public final class PapiExpansion extends PlaceholderExpansion {
    private final GovPlugin plugin;
    private final Placeholders values;

    public PapiExpansion(GovPlugin plugin, Placeholders values) { this.plugin = plugin; this.values = values; }

    @Override public String getIdentifier() { return "vcities"; }
    @Override public String getAuthor() { return "AbexTech"; }
    @Override public String getVersion() { return plugin.getPluginMeta().getVersion(); }
    @Override public boolean persist() { return true; }

    @Override public String onRequest(OfflinePlayer player, String params) {
        if (player == null) return "";
        Player online = player.getPlayer();
        return values.value(player.getUniqueId(), online == null ? null : ProtectListener.chunk(online.getLocation()), params);
    }
}
