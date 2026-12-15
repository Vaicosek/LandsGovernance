package dev.abex.gov.bukkit.menu;

import dev.abex.gov.core.Wars;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/** What the menu pages need from the plugin; CityMenu (in dev.abex.gov.bukkit) provides it. */
public interface MenuHost {
    Plugin plugin();
    /** Opens the /c menu hub. */
    void openHub(Player p);
    Wars wars();
    /** Special buildings, or null when the host has none. */
    default dev.abex.gov.core.Buildings buildings() { return null; }
    /** Sends an info line with the V Cities chat prefix. */
    void say(Player p, String text);
    /** Sends a one-time tutorial tip (shown the first time only). */
    void tip(Player p, String key, String text);
}
