package dev.abex.gov.core;

import java.util.*;

public final class Land {
    public Map<String, Estate> estates = new LinkedHashMap<>();
    public double spawnFee;
    public String name;
    public UUID owner;
    public Map<UUID, String> members = new LinkedHashMap<>();
    public Set<String> chunks = new LinkedHashSet<>();
    public Map<String, UUID> plots = new LinkedHashMap<>();
    public long created;
    public Spot spawn;
    public Map<String, Boolean> flags = new LinkedHashMap<>();
    public double balance;
    public List<LedgerEntry> ledger = new ArrayList<>();
    public int upkeepStrikes;
    /** Days since the last upkeep charge (economy.upkeep-every-days). */
    public int upkeepDays;
    public double tax;
    /** chunk -> the lot holder's friends (only valid while that holder still holds the lot). */
    public Map<String, LotFriends> friends = new LinkedHashMap<>();
    /** Where jailed players are held; null = no jail. */
    public Spot jail;
    /** Message shown to members and in /c info; null = none. */
    public String board;
    /** Neutral cities can neither declare nor be declared on in a war. */
    public boolean neutral;
    /** A neutrality flip is locked until this time (millis). */
    public long neutralLock;
    /** Display name set by /c rename (null = the plain name); `name` stays the key everything is stored under. */
    public String displayName;
    public Long renamedAt;
    public String shown() { return displayName == null ? name : displayName; }
    /** After a war ends the attacker can't go neutral until this time. */
    public long noNeutralUntil;
    public Map<UUID, Integer> taxStrikes = new LinkedHashMap<>();
    public Set<UUID> banned = new LinkedHashSet<>();
    /** chunk -> sale, rent and type of that lot; only lots that differ from a plain lot are stored. */
    public Map<String, Lot> lots = new LinkedHashMap<>();
    /** Chunks claimed as outposts (not touching the city when claimed). */
    public Set<String> outposts = new LinkedHashSet<>();
    /** chunk -> price the current holder paid when they bought the lot (refunded if the city takes it back). */
    public Map<String, Double> paid = new LinkedHashMap<>();
    /** When members below owner unclaimed chunks (millis), for the daily cap. */
    public List<Long> unclaims = new ArrayList<>();
    /** When the city fell into ruin (unpaid debt or inactivity), or 0. */
    public long ruinedAt;
    /** Government type: "oligarchy", "dictatorship" or "horde"; null = derived from the charter (kingdom or republic). */
    public String gov;
    /** Settlement type: "camp", "village" or "city"; null = a city from before settlement types (full features). */
    public String settlement;
    public Long govChangedAt;
    /** Kingdom: takes over when the ruler leaves or stays away. */
    public UUID heir;
    /** Oligarchy: the owner plus these members decide together. */
    public Set<UUID> oligarchs = new LinkedHashSet<>();
    /** Oligarchy: pending decisions with their approvals. */
    public Map<String, Governments.Proposal> proposals = new LinkedHashMap<>();
    /** Dictatorship: member -> time they joined the revolt. */
    public Map<UUID, Long> revolts = new LinkedHashMap<>();
    /** Owner before the ruin, who may reclaim it. */
    public UUID ruinedOwner;
    /** Development: chunk key -> net blocks players placed there (placed minus broken, never below 0). */
    public Map<String, Integer> devBlocks = new LinkedHashMap<>();
    /** Special buildings registered in the claims (see Buildings). */
    public List<Building> buildings = new ArrayList<>();
    /** Realm that occupies this city after a lost conquest war (null = free), and since when. An occupied city pays an occupation tax and can't unclaim, declare war or leave its realm. */
    /** Siege blueprints this city bought (tier ids, see Blueprints). */
    /** Value (chunks x per-chunk + building points x per-point) taken at the start of the current upkeep cycle; the bill uses the bigger of this and the value at charge time. */
    public double valueSnap;
    public Set<String> blueprints = new LinkedHashSet<>();
    public String occupiedBy;
    public long occupiedAt;

    public static final class LotFriends {
        public UUID holder;
        public Set<UUID> ids = new LinkedHashSet<>();
    }

    public static Map<String, Boolean> defaultFlags() {
        Map<String, Boolean> flags = new LinkedHashMap<>();
        for (String name : List.of("pvp", "monsters", "fire", "explosions", "public", "visitor-interact", "visitor-containers", "public-treasury"))
            flags.put(name, name.equals("monsters"));
        return flags;
    }
}
