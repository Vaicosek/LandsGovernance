package dev.abex.gov.core;

import java.util.UUID;

/** A chest that trades one item. Prices are per trade of {@code qty} items; a negative price turns that side off. */
public final class Shop {
    /** world:x:y:z of the chest. */
    public String key;
    public String chunk;
    /** world:x:y:z of the sign showing it, or null. */
    public String sign;
    /** Who opened the shop; keeps the chest if a city shop's city is deleted. */
    public UUID owner;
    /** Set for a city shop: money goes in and out of this city's treasury. */
    public String city;
    /** Linked city depot, or null. */
    public String depot;
    public String item;
    public int qty;
    public double buy;
    public double sell;
    public long created;
    /** Last time the chest was seen stocked (or traded); an "active" shop was stocked in the last 7 days. */
    public long stockedAt;
    /** Base64 Paper item bytes, one entry per slot; null until a barrel is migrated. */
    public String[] barrelStorage;
    /** A web edit changed the numbers while the sign's chunk was unloaded; the sign is rewritten when it loads. */
    public boolean signStale;
    /** Optional label and blurb set from the shop web page (null = unset). */
    public String name, description;

    /** Ownerless shops trade against the server, without stock or account limits. */
    public boolean admin() { return owner == null && city == null; }

    public boolean buys() { return sell >= 0; }
    public boolean sells() { return buy >= 0; }
}
