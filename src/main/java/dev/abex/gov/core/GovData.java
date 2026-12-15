package dev.abex.gov.core;

import java.util.*;

/** Everything the plugin stores; saved as one JSON file. */
public final class GovData {
    public Map<String, Land> lands = new LinkedHashMap<>();
    public Map<String, Long> invites = new HashMap<>();
    public Map<UUID, PlayerRecord> players = new HashMap<>();
    /** land|uuid -> since when the player has continuously held a voting role there. */
    public Map<String, Long> votingSince = new HashMap<>();
    public Map<String, Election> elections = new LinkedHashMap<>();
    /** land|role -> elected seat. */
    public Map<String, Office> offices = new HashMap<>();
    public Map<String, Charter> charters = new HashMap<>();
    public Map<String, Realm> realms = new LinkedHashMap<>();
    public Map<String, Long> realmInvites = new HashMap<>();
    /** A claim made 10..30 chunks from a realm's land gives that realm the right to declare on the claimer (see LandBook.borderRight). */
    public static final class BorderRight { public String realm, city, chunk; public long at; }
    public List<BorderRight> borderRights = new ArrayList<>();
    /** "realm|city" (lower case): the realm's leader lets this city claim inside the hard buffer. */
    public Set<String> realmAllow = new LinkedHashSet<>();
    public Map<String, RealmRelation> realmRelations = new LinkedHashMap<>();
    /** Separate election namespace; initialized only for the root data by RealmService. */
    public GovData realmGovernance;
    public Long lastRealmDay;
    /** Last 50 depot payouts per player, newest first (shown on the shop web page). */
    public Map<UUID, List<DepotPayout>> depotPayouts = new HashMap<>();
    /** realm|city -> earliest time that city may rejoin (after a tax kick), and the tax it still owes. */
    public Map<String, Long> realmRejoin = new HashMap<>();
    public Map<String, Double> realmDebt = new HashMap<>();
    /** Ids of money operations whose treasury change is in this data (see MoneyJournal); the newest 500 are kept. */
    public List<String> appliedOps = new ArrayList<>();
    public void markApplied(String id) { appliedOps.add(id); while (appliedOps.size() > 500) appliedOps.removeFirst(); }
    public Map<UUID, Double> pendingRefunds = new HashMap<>();
    /** world:x:y:z of the chest -> shop. */
    public Map<String, Shop> shops = new LinkedHashMap<>();
    public Map<String, Depot> depots = new LinkedHashMap<>();
    public Map<String, Sorter> sorters = new LinkedHashMap<>();
    /** Delivery contracts (ported from UnitedTrade): lowercase name -> trade point / dropoff, plus open orders. */
    public Map<String, Contracts.Point> tradePoints = new LinkedHashMap<>();
    public Map<String, Contracts.Dropoff> dropoffs = new LinkedHashMap<>();
    public List<Contracts.Order> orders = new ArrayList<>();
    /** City wars (rules adapted from UnitedWar) and defender immunity: lowercase city -> until. */
    public List<Wars.War> wars = new ArrayList<>();
    public Map<String, Long> warImmunity = new HashMap<>();
    /** attacker|defender (lower case) -> when the attacker may declare on that target again. */
    public Map<String, Long> warCooldown = new HashMap<>();
    /** hashed IP -> when it last founded a city. */
    public Map<String, Long> cityFoundedByIp = new HashMap<>();
    /** Contract penalties a player could not pay at the deadline; taken from their next order reward. */
    public Map<UUID, Double> contractDebt = new HashMap<>();
    /** Jailed players: uuid -> city and release time. */
    public Map<UUID, Jails.Sentence> jailed = new HashMap<>();
    public int nextWarId = 1;
    /** When ruins and inactivity checks first ran; nobody counts as inactive from before then. */
    public long ruinsSince;
    public List<Depot.Credit> depotCredits = new ArrayList<>();
    public Map<UUID, String> depotNotices = new HashMap<>();
    public Map<UUID, ShopDefaults> shopDefaults = new HashMap<>();
    /** uuid|tip for one-time tutorial tips already shown. */
    public Set<String> tipsSeen = new HashSet<>();
    public List<Sale> sales = new ArrayList<>();
    public List<SaleFeed.Pending> saleFeed = new ArrayList<>();
    public Map<String, ShopEdits.Receipt> shopEditReceipts = new HashMap<>();
    public long nextSaleId = 1;
    /** Viewer -> last time they read their shop log. */
    public Map<UUID, Long> seen = new HashMap<>();
    public int nextBuildingId = 1;
    /** Day number of the last occupation-tax collection (one a day). */
    public long occupationDay = -1;
    /** Wilderness containers and beds: block key -> "owner|placedAt". Marked road and rail chunks: chunk keys. */
    public Map<String, String> wildTags = new HashMap<>();
    public Set<String> roadChunks = new HashSet<>();
    /** Trade capital: city key -> its active-shop count on each of the last days (one sample a day), the day number of the last sample, and the current trade capitals. */
    public Map<String, List<Integer>> marketSamples = new HashMap<>();
    public long marketSampledDay = -1;
    public Set<String> tradeCapitals = new LinkedHashSet<>();
    /** Event watermark prevents same-millisecond trades being lost after a read. */
    public Map<UUID, Long> salesSeenId = new HashMap<>();
    public int nextId = 1;
    public String lastEconomyDay;
    /** Random per server; IPs are stored only as sha256(salt + ip). */
    public String salt;
    /** Set after the first tenure sweep, which grandfathers members who were there before the plugin. */
    public boolean bootstrapped;

    public static String key(String land, Object part) {
        return land + "|" + part;
    }

    public Optional<Election> openElection(String land, String role) {
        return elections.values().stream()
                .filter(e -> e.state == Election.State.OPEN && e.land.equalsIgnoreCase(land) && e.role.equalsIgnoreCase(role))
                .findFirst();
    }

    public List<Election> openElections(String land) {
        return elections.values().stream()
                .filter(e -> e.state == Election.State.OPEN && e.land.equalsIgnoreCase(land))
                .toList();
    }
}
