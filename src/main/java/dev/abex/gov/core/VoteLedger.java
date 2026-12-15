package dev.abex.gov.core;

import java.util.*;

/** Who may be paid for a vote: only a listed site, once per cooldown per player and site, and never more votes per day than there are listed sites. The state is armed only after a successful pay. */
public final class VoteLedger {
    public enum Verdict { PAY, UNLISTED_SITE, COOLDOWN, DAILY_CAP }

    private final Map<String, Long> last = new HashMap<>();
    private final Map<UUID, List<Long>> paidToday = new HashMap<>();

    public static String siteKey(String s) { return s == null ? "" : s.trim().toLowerCase(Locale.ROOT); }

    /** Checks a vote; nothing is stored until {@link #paid}. */
    public Verdict check(UUID player, String service, Collection<String> listed, long now, long cooldownMs) {
        Set<String> sites = new HashSet<>(); for (String s : listed) sites.add(siteKey(s));
        String site = siteKey(service);
        if (site.isEmpty() || !sites.contains(site)) return Verdict.UNLISTED_SITE;
        Long before = last.get(player + "|" + site);
        if (before != null && now - before < cooldownMs) return Verdict.COOLDOWN;
        List<Long> times = paidToday.computeIfAbsent(player, k -> new ArrayList<>());
        times.removeIf(t -> now - t >= 86_400_000L);
        if (times.size() >= sites.size()) return Verdict.DAILY_CAP;
        return Verdict.PAY;
    }

    /** Call after the money really was paid. */
    public void paid(UUID player, String service, long now) {
        last.put(player + "|" + siteKey(service), now);
        paidToday.computeIfAbsent(player, k -> new ArrayList<>()).add(now);
    }
}
