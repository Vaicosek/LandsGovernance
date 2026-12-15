package me.clip.placeholderapi.expansion;

import org.bukkit.OfflinePlayer;

/**
 * Compile-time stand-in for PlaceholderAPI's class (only the methods we use). It is not packed into the jar; on a
 * server the real PlaceholderAPI class is loaded instead. Used because the build runs offline.
 */
public abstract class PlaceholderExpansion {
    public abstract String getIdentifier();
    public abstract String getAuthor();
    public abstract String getVersion();
    public boolean persist() { return false; }
    public String onRequest(OfflinePlayer player, String params) { return null; }
    public boolean register() { return false; }
    public boolean unregister() { return false; }
}
