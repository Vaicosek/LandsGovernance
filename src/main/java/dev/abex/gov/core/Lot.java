package dev.abex.gov.core;

import java.util.Locale;
import java.util.Set;

/** Sale, rent and type of one city lot (chunk). The holder stays in Land.plots. */
public final class Lot {
    /** Lot types (from Towny's plot types; jail, inn, bank and wilds are not used here). */
    public static final Set<String> TYPES = Set.of("default", "shop", "farm", "arena", "embassy");

    /** Asking price, or -1 when not for sale. */
    public double price = -1;
    /** Rent per day, or -1 when not for rent. Only lots the city holds can be rented out. */
    public double rent = -1;
    public String type = "default";
    /** True while the holder in Land.plots is renting from the city. */
    public boolean rented;
    public int rentStrikes;

    public boolean offered() { return price >= 0 || rent > 0; }
    public boolean plain() { return !offered() && !rented && "default".equals(type); }

    public static String type(String raw) {
        String t = raw == null ? "" : raw.toLowerCase(Locale.ROOT);
        return TYPES.contains(t) ? t : null;
    }
}
