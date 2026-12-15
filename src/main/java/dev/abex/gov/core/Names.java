package dev.abex.gov.core;

import java.util.*;
import java.util.regex.*;

/** Swaps the internal names of renamed cities and realms for their display names in outgoing text. */
public final class Names {
    private Names() {}

    /** internal name -> display name, for renamed cities and realms only (empty when nothing was renamed). */
    public static Map<String, String> swaps(LandBook book, RealmService realms) {
        Map<String, String> swap = new HashMap<>();
        for (Land l : book.list()) if (l.displayName != null) swap.put(l.name, l.displayName);
        if (realms != null) for (Realm r : realms.list()) if (r.displayName != null) swap.putIfAbsent(r.name, r.displayName);
        return swap;
    }

    /** Whole-word, case-sensitive match of any internal name in the map, longest first. */
    public static Pattern pattern(Map<String, String> swap) {
        String alternation = String.join("|", swap.keySet().stream().sorted(Comparator.comparingInt(String::length).reversed()).map(Pattern::quote).toList());
        return Pattern.compile("(?<![A-Za-z0-9_])(?:" + alternation + ")(?![A-Za-z0-9_])");
    }

    /** The name with an invisible zero-width space inside, so display-name swapping leaves it alone (the "old name" in a rename message). */
    public static String literal(String name) { return name.length() < 2 ? name : name.charAt(0) + "​" + name.substring(1); }

    public static String display(LandBook book, RealmService realms, String text) {
        if (text == null || text.isEmpty()) return text;
        Map<String, String> swap = swaps(book, realms);
        if (swap.isEmpty()) return text;
        Matcher m = pattern(swap).matcher(text);
        StringBuilder out = new StringBuilder();
        while (m.find()) m.appendReplacement(out, Matcher.quoteReplacement(swap.get(m.group())));
        m.appendTail(out);
        return out.toString();
    }
}
