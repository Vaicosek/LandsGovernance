package dev.abex.gov.bukkit;

import dev.abex.gov.core.*;
import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.command.PluginCommand;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.bukkit.scheduler.BukkitTask;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.*;
import java.util.HexFormat;
import java.util.HashSet;

// Not final: MockBukkit subclasses the plugin class in tests.
public class GovPlugin extends JavaPlugin {
    private JsonStore store;
    private GovData data;
    private final AtomicBoolean dirty = new AtomicBoolean();
    private BukkitTask flushTask;
    private boolean disabling;
    private final ExecutorService writer = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "Cities-data-writer");
        thread.setDaemon(true);
        return thread;
    });
    private Future<?> lastWrite;
    private volatile long durableSaleId;
    long durableSaleId() { return durableSaleId; }
    private ElectionService gov;
    private EconomyPort economyPort;

    EconomyPort economy() { return economyPort; }

    GovData data() { return data; }

    ElectionService gov() { return gov; }
    private LandBook book;
    LandBook book() { return book; }
    NativeLands lands() { return lands; }
    Governments governments;
    GovTypes govTypes;
    Settlements settlements;
    Phase1 features;
    RealmService realms;
    RealmCommands realmCommands;
    ShopCommands shopCommands;
    DepotCommands depotCommands;
    SorterCommands sorterCommands;
    TradeCommands tradeCommands;
    WarCommands warCommands;
    BuildingCommands buildingCommands;
    JailListener jailListener;
    Lots lots;
    WildernessListener wilderness;
    Ruins ruins;
    WebMap webMap;
    CityMenu menu;
    Placeholders placeholders;
    TestCommands testCommands;
    private BrewEffectCommands brewEffectCommands;
    private ShopFeed shopFeed;
    private ShopEditFeed shopEditFeed;
    final Set<UUID> bypass = new HashSet<>();
    ChunkSnapshots snapshots;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        snapshots = new ChunkSnapshots(this);
        store = new JsonStore(getDataFolder().toPath().resolve("data.json"));
        try {
            data = store.load();
        } catch (IOException e) {
            getLogger().severe("Could not read data.json, refusing to start so nothing gets overwritten: " + e);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        durableSaleId = data.nextSaleId - 1;
        if (data.salt == null) data.salt = HexFormat.of().formatHex(new SecureRandom().generateSeed(16));

        RoleSet roles = roles(getConfig());
        book = new LandBook(data, roles, new ClaimSettings(getConfig().getInt("claims.base-chunks", 8),
                getConfig().getInt("claims.chunks-per-member", 4), Math.max(0, Math.min(16, getConfig().getInt("claims.min-distance", 2))),
                Math.max(0, getConfig().getDouble("claims.outpost-cost", 500)), Math.max(0, getConfig().getInt("claims.max-outposts", 2))), flags(getConfig()));
        book.centreDistance = Math.max(0, getConfig().getDouble("claims.min-centre-distance", 0));
        book.realmBuffer = Math.max(0, getConfig().getInt("claims.realm-buffer", 10));
        book.realmBorder = Math.max(book.realmBuffer, getConfig().getInt("claims.realm-border", 30));
        book.borderRightMillis = (long) (Math.max(0.01, getConfig().getDouble("claims.border-right-days", 14)) * 86_400_000L);
        book.abuseLimits(getConfig().getInt("claims.max-unclaims-per-day", 2), getConfig().getInt("claims.city-per-ip-days", 7));
        NativeLands lands = new NativeLands(book, u -> Bukkit.getOfflinePlayer(u).getName(), (land, message) -> {
            book.land(land).ifPresent(l -> l.members.keySet().forEach(u -> {
                var player = Bukkit.getPlayer(u);
                if (player != null) Msg.send(player, Msg.info(message));
            }));
            getLogger().info("[" + land + "] " + message);
        });
        gov = new ElectionService(data, lands, settings(getConfig()));
        book.setGuard(gov.guard());

        EconomyPort economy = getServer().getPluginManager().isPluginEnabled("Vault") ? VaultEconomy.find() : null;
        economyPort = economy;
        journal = new MoneyJournal(getDataFolder().toPath().resolve("money-journal"));
        book.setJournal(journal);
        // Deposits and withdrawals wait until the journal is reconciled; if the economy is not registered yet, retry each second.
        book.moneyReady(journal.pending().isEmpty());
        if (!book.moneyReady() && !recoverMoney(economy)) {
            getLogger().warning("Money journal has " + journal.pending().size() + " open entries; waiting for the economy to register.");
            int[] tries = {0};
            getServer().getScheduler().runTaskTimer(this, task -> {
                if (recoverMoney(VaultEconomy.find()) || ++tries[0] >= 120) {
                    task.cancel();
                    if (!book.moneyReady()) { getLogger().severe("Money journal could not be reconciled (no economy); money commands stay off."); }
                }
            }, 20L, 20L);
        }
        realms = new RealmService(data, book, gov, economy, realmSettings(getConfig()), realmRoles(getConfig()),
                u -> { String name = Bukkit.getOfflinePlayer(u).getName(); return name == null ? "Unknown player" : name; },
                lands::announce, message -> getLogger().warning(message));
        Msg.names = book; Msg.nameRealms = realms;
        realms.withdrawShare(Math.max(0, Math.min(1, getConfig().getDouble("economy.withdraw-daily-share", 0.2))));
        realms.atWar(c -> warCommands != null && warCommands.wars.ofCity(c).isPresent());
        book.atWar = c -> warCommands != null && warCommands.wars.ofCity(c).isPresent();
        testCommands = new TestCommands(this, economy);
        getServer().getPluginManager().registerEvents(testCommands, this);
        governments = new Governments(data, book, governmentSettings(getConfig()));
        governments.asked = ask -> {
            String asker = Bukkit.getOfflinePlayer(ask.asker()).getName();
            for (UUID id : ask.others()) {
                org.bukkit.entity.Player other = Bukkit.getPlayer(id);
                if (other == null) continue;
                var line = Msg.info(ask.land().shown() + ": " + (asker == null ? "An oligarch" : asker) + " asks to " + Governments.describeDecision(ask.decision()) + ". ");
                if (ask.command() != null) line = line.append(Msg.button("Approve", "/c " + ask.command(), "Approve: the decision is carried out when most oligarchs agree"));
                Msg.send(other, line);
            }
        };
        book.setGovernments(governments);
        settlements = new Settlements(data, book, settlementSettings(getConfig()));
        book.setSettlements(settlements);
        govTypes = new GovTypes(this, book, governments, settlements);
        lots = new Lots(data, book, economy);
        lots.setRentGrace(getConfig().getInt("economy.rent-grace-days", 1));
        ruins = new Ruins(data, book, economy, new Ruins.Settings(
                (long) (Math.max(0, getConfig().getDouble("ruins.inactive-days", 30)) * 86_400_000L),
                (long) (Math.max(0, getConfig().getDouble("ruins.ruin-days", 7)) * 86_400_000L),
                Math.max(0, getConfig().getDouble("ruins.reclaim-cost", 500))));
        this.lands = lands;
        features = new Phase1(this, book, gov, lands, economy);
        realmCommands = new RealmCommands(this, book, realms);
        getServer().getPluginManager().registerEvents(realmCommands, this);
        shopFeed = new ShopFeed(this, data);
        ShopService shopService = new ShopService(data, book, economy, shopFeed::record);
        shopService.cityShopLimits(Math.max(0, Math.min(1, getConfig().getDouble("economy.withdraw-daily-share", 0.2))), c -> warCommands != null && warCommands.wars.ofCity(c).isPresent(), (c, m) -> lands.announce(c, m));
        shopService.setSaleFee(Math.max(0, Math.min(0.5, getConfig().getDouble("economy.shop-sale-fee", 0.01))));
        shopCommands = new ShopCommands(this, shopService, data, shopFeed);
        depotCommands = new DepotCommands(this, data, shopService);
        getServer().getPluginManager().registerEvents(depotCommands, this);
        sorterCommands = new SorterCommands(this, data);
        sorterCommands.start();
        tradeCommands = new TradeCommands(this, data, economy);
        tradeCommands.start();
        getServer().getPluginManager().registerEvents(tradeCommands, this);
        jailListener = new JailListener(this, data, book, economy, lands);
        getServer().getPluginManager().registerEvents(jailListener, this);
        warCommands = new WarCommands(this, data, book);
        warCommands.start();
        features.valuePoints(warCommands.buildings::points);
        getServer().getPluginManager().registerEvents(warCommands, this);
        buildingCommands = new BuildingCommands(this, data, book, warCommands.buildings);
        buildingCommands.start();
        getServer().getPluginManager().registerEvents(buildingCommands, this);
        shopService.feeMult = l -> warCommands.buildings.shopFeeMult(l);
        getServer().getPluginManager().registerEvents(shopCommands, this);
        shopEditFeed = new ShopEditFeed(this, data);
        menu = new CityMenu(this, book, gov);
        getServer().getPluginManager().registerEvents(menu, this);
        webMap = new WebMap(this, data);
        try {
            java.io.File px = new java.io.File(getServer().getWorldContainer(), "config/paper-world-defaults.yml");
            if (px.exists()) { var y = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(px); getLogger().info("[anti-xray] enabled=" + y.getBoolean("anticheat.anti-xray.enabled") + " engine-mode=" + y.getInt("anticheat.anti-xray.engine-mode")); }
        } catch (RuntimeException ignored) { }
        if ((getServer().getPluginManager().getPlugin("Votifier") != null || getServer().getPluginManager().getPlugin("NuVotifier") != null) && getConfig().getBoolean("votes.enabled", true)) {
            try { getServer().getPluginManager().registerEvents(new VoteRewards(this), this); getLogger().info("Votifier found: a vote pays " + getConfig().getDouble("votes.reward", 100) + "."); }
            catch (Throwable t) { getLogger().warning("Vote reward hook failed: " + t); }
        }
        if (getServer().getPluginManager().getPlugin("BlueMap") != null && getConfig().getBoolean("bluemap.enabled", true)) {
            try { new BlueMapHook(this, book).start(); getLogger().info("BlueMap found: drawing cities, capitals and wars."); }
            catch (Throwable t) { getLogger().warning("BlueMap hook failed: " + t); }
        }
        webMap.start();
        placeholders = new Placeholders(book, realms, warCommands.wars, u -> { String n = Bukkit.getOfflinePlayer(u).getName(); return n == null ? "unknown" : n; });
        if (getServer().getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            try {
                Object exp = Class.forName("dev.abex.gov.bukkit.PapiExpansion").getConstructor(GovPlugin.class, Placeholders.class).newInstance(this, placeholders);
                boolean ok = (boolean) exp.getClass().getMethod("register").invoke(exp);
                getLogger().info("PlaceholderAPI: vcities placeholders " + (ok ? "registered." : "could not register."));
            } catch (ReflectiveOperationException | LinkageError e) { getLogger().warning("PlaceholderAPI hook failed: " + e); }
        }
        features.tickDay();
        save();
        getServer().getPluginManager().registerEvents(features, this);
        ProtectListener protect = new ProtectListener(book, gov, lands, this);
        if (getConfig().getBoolean("war.blueprints.enabled", true) && warCommands != null) protect.blueprints = warCommands.blueprints;
        getServer().getPluginManager().registerEvents(protect, this);
        getServer().getPluginManager().registerEvents(new VillagerTradingListener(this), this);
        wilderness = new WildernessListener(this, book);
        getServer().getPluginManager().registerEvents(wilderness, this);
        getServer().getPluginManager().registerEvents(new ClosedSourcesListener(this), this);
        getServer().getPluginManager().registerEvents(new NoHoppersListener(this), this);
        brewEffectCommands = new BrewEffectCommands(this);
        brewEffectCommands.register();
        GovCommand cmd = new GovCommand(this, gov, lands, book);
        PluginCommand pc = getCommand("c");
        pc.setExecutor(cmd);
        pc.setTabCompleter(cmd);

        long minute = 20L * 60;
        getServer().getScheduler().runTaskTimer(this, () -> {
            gov.tick(System.currentTimeMillis());
            realms.tick(System.currentTimeMillis());
            depotCommands.payouts();
            features.tickDay();
            ruinsTick();
            features.refreshChatColors();
            save();
        }, minute, minute);
        getServer().getScheduler().runTaskTimer(this, this::sweepAll, 20L * 30, 5 * minute);
        getServer().getScheduler().runTaskTimer(this, shopCommands::tickWebLinks, 20L * 10, 20L * 10);
        cityPageFeed = new CityPageFeed(this, shopFeed, book, settlements, governments, data);
        shopListFeed = new ShopListFeed(this, shopFeed, data, shopCommands);
        getServer().getScheduler().runTaskLater(this, shopCommands::refreshStaleSigns, 40L); // signs whose web edit waited for a chunk
        getServer().getScheduler().runTaskLater(this, snapshots::resumePending, 100L); // finish a war restore a crash cut short
        getLogger().info("Claims, elections, vetting and charters are on.");
    }

    @Override
    public void onDisable() {
        disabling = true;
        if (brewEffectCommands != null) brewEffectCommands.close();
        if (wilderness != null) wilderness.restoreNow();
        if (webMap != null) webMap.stop();
        cancelFlush();
        if (shopFeed != null) shopFeed.stop();
        if (shopEditFeed != null) shopEditFeed.stop();
        if (cityPageFeed != null) cityPageFeed.stop();
        if (shopListFeed != null) shopListFeed.stop();
        if (shopCommands != null) shopCommands.closeStorageViews();
        writer.shutdown();
        try {
            if (!writer.awaitTermination(30, TimeUnit.SECONDS))
                getLogger().severe("Data writer did not finish within 30 seconds; final save must still wait for disk I/O to preserve write order.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            getLogger().severe("Interrupted while waiting for the data writer; final save will preserve write order.");
        }
        if (data != null) saveForEdits();
    }

    static Map<String, Boolean> flags(FileConfiguration config) {
        Map<String, Boolean> flags = Land.defaultFlags();
        flags.replaceAll((name, value) -> config.getBoolean("flags." + name, value));
        return flags;
    }

    static RoleSet roles(FileConfiguration config) {
        ConfigurationSection section = config.getConfigurationSection("roles");
        if (section == null) throw new IllegalArgumentException("Configure roles from highest to lowest.");
        LinkedHashMap<String, Set<Perm>> roles = new LinkedHashMap<>();
        for (String role : section.getKeys(false)) {
            Set<Perm> perms = EnumSet.noneOf(Perm.class);
            for (String perm : section.getStringList(role)) perms.add(Perm.valueOf(perm.toUpperCase(Locale.ROOT)));
            roles.put(role, perms);
        }
        return RoleSet.of(roles);
    }

    static RealmSettings realmSettings(FileConfiguration c) {
        Set<Perm> ally = EnumSet.noneOf(Perm.class);
        for (String value : c.getStringList("relations.ally-perms")) ally.add(Perm.valueOf(value.toUpperCase(Locale.ROOT)));
        if (!c.contains("relations.ally-perms")) ally.add(Perm.INTERACT);
        return new RealmSettings(c.getDouble("realms.create-cost", 1000), c.getDouble("realms.max-tax", 100),
                c.getInt("realms.unpaid-days-kick", 3), c.getInt("realms.term-days", 14), c.getInt("realms.join-tenure-days", 7),
                c.getDouble("realms.election-withdraw-cap", 100), c.getDouble("realms.spawn-fee", 0),
                c.getInt("relations.truce-days", 3), c.getInt("relations.enemy-delay-hours", 24), c.getBoolean("relations.enemy-pvp", true), ally,
                c.getDouble("realms.upkeep-per-city", 5), c.getInt("realms.bonus-chunks-per-city", 2));
    }

    static RoleSet realmRoles(FileConfiguration c) {
        ConfigurationSection section = c.getConfigurationSection("realms.roles");
        // A config from before realms has no section; Bukkit then hands back an empty one built from the jar defaults.
        if (section == null || section.getKeys(false).isEmpty()) return RealmService.defaultRoles();
        LinkedHashMap<String, Set<Perm>> roles = new LinkedHashMap<>();
        for (String role : section.getKeys(false)) {
            Set<Perm> perms = EnumSet.noneOf(Perm.class);
            for (String value : section.getStringList(role)) perms.add(Perm.valueOf(value.toUpperCase(Locale.ROOT)));
            roles.put(role, perms);
        }
        return RoleSet.of(roles);
    }

    NativeLands lands;
    static final String TIP_RUINS = "Ruins: a city that fell, from debt or because nobody played there. Anyone can build, break and open chests here and PvP is on. A former member can rebuild it with /c reclaim <city> before it is deleted.";

    /** Inactive cities fall into ruin, old ruins are deleted (Towny gap 4). */
    void ruinsTick() {
        long now = System.currentTimeMillis();
        List<String> changed = ruins.tick(now, u -> {
            if (Bukkit.getPlayer(u) != null) return now;
            return Bukkit.getOfflinePlayer(u).getLastSeen();
        }, lands::announce);
        for (Land l : new ArrayList<>(data.lands.values())) { int cut = book.trimToLimit(l); if (cut > 0) lands.announce(l.name, l.name + " lost " + cut + " bonus chunks (newest first): its capital or realm bonus ended."); }
        for (String gone : settlements.decay(now, u -> Bukkit.getPlayer(u) != null ? now : Bukkit.getOfflinePlayer(u).getLastSeen())) { getLogger().info("[camp] " + gone + " decayed to free land"); changed.add("camp:" + gone); }
        for (Land land : new ArrayList<>(data.lands.values())) {
            if (governments.heirTakeover(land, u -> Bukkit.getPlayer(u) != null ? now : Bukkit.getOfflinePlayer(u).getLastSeen(), now)) {
                lands.announce(land.name, "The ruler of " + land.name + " has been away too long: the heir took the crown.");
                changed.add("heir:" + land.name);
            }
        }
        for (String c : changed) getLogger().info("[ruins] " + c);
        if (!changed.isEmpty()) save();
    }

    void observeAll(long now) {
        for (Land land : data.lands.values()) gov.sweep(land.name, now, false);
        features.refreshChatColors();
    }

    static Settlements.Settings settlementSettings(FileConfiguration c) {
        Settlements.Settings d = Settlements.Settings.defaults();
        return new Settlements.Settings(c.getString("settlement.start", d.start()), Math.max(1, c.getInt("settlement.camp.max-chunks", d.campMaxChunks())),
                (long) (Math.max(0, c.getDouble("settlement.camp.decay-days", 7)) * 86_400_000L), Math.max(1, c.getInt("settlement.village.max-chunks", d.villageMaxChunks())),
                Math.max(1, c.getInt("settlement.village.min-members", d.villageMinMembers())), Math.max(0, c.getDouble("settlement.village.upkeep-mult", d.villageUpkeepMult())),
                Math.max(0, c.getDouble("settlement.village.tax-cap-mult", d.villageTaxCapMult())), Math.max(0, c.getDouble("settlement.village.upgrade-cost", d.toVillageCost())),
                Math.max(1, c.getInt("settlement.city.min-members", d.cityMinMembers())), Math.max(1, c.getInt("settlement.city.min-chunks", d.cityMinChunks())), Math.max(0, c.getDouble("settlement.city.upgrade-cost", d.toCityCost())),
                Math.max(0, c.getInt("settlement.capital.bonus-chunks", d.capitalBonusChunks())), Math.max(0, Math.min(1, c.getDouble("settlement.capital.war-loss-share", d.capitalWarLossShare()))),
                Math.max(0, c.getInt("settlement.camp.outposts", d.campOutposts())), Math.max(0, c.getInt("settlement.village.outposts", d.villageOutposts())),
                Math.max(0, c.getInt("settlement.city.outposts", d.cityOutposts())), Math.max(0, c.getInt("settlement.capital.outposts", d.capitalOutposts())));
    }

    static Governments.Settings governmentSettings(FileConfiguration c) {
        Governments.Settings d = Governments.Settings.defaults();
        long day = 86_400_000L;
        return new Governments.Settings(Math.max(0, c.getDouble("gov.change-cost", d.changeCost())), (long) (Math.max(0, c.getDouble("gov.change-cooldown-days", 7)) * day),
                (long) (Math.max(0, c.getDouble("gov.kingdom.heir-inactive-days", 21)) * day),
                Math.max(0, c.getDouble("gov.oligarchy.upkeep-mult", d.oligarchyUpkeepMult())), Math.max(0, c.getDouble("gov.oligarchy.tax-cap-mult", d.oligarchyTaxCapMult())),
                Math.max(2, c.getInt("gov.oligarchy.min", d.oligarchsMin())), Math.max(2, c.getInt("gov.oligarchy.max", d.oligarchsMax())), (long) (Math.max(0.01, c.getDouble("gov.oligarchy.vote-hours", 24)) * 3_600_000L),
                Math.max(0, c.getDouble("gov.dictatorship.tax-cap-mult", d.dictatorTaxCapMult())), Math.max(0, c.getDouble("gov.dictatorship.war-cost-mult", d.dictatorWarCostMult())), Math.max(0, c.getDouble("gov.dictatorship.war-notice-mult", d.dictatorNoticeMult())),
                Math.max(0.01, Math.min(1, c.getDouble("gov.dictatorship.revolt-share", d.revoltShare()))), Math.max(2, c.getInt("gov.dictatorship.revolt-min-members", d.revoltMinMembers())), (long) (Math.max(0.01, c.getDouble("gov.dictatorship.revolt-window-days", 7)) * day),
                Math.max(1, c.getInt("gov.horde.max-chunks", d.hordeMaxChunks())), Math.max(0, c.getDouble("gov.horde.war-cost-mult", d.hordeWarCostMult())), Math.max(0, c.getDouble("gov.horde.war-cooldown-mult", d.hordeCooldownMult())),
                Math.max(1, c.getInt("gov.horde.kill-score-mult", d.hordeScoreMult())), Math.max(0, c.getDouble("gov.horde.move-cost", d.hordeMoveCost())));
    }

    static Settings settings(FileConfiguration c) {
        return new Settings(
                c.getInt("tenure-days", 7),
                c.getInt("vetting.min-playtime-hours", 10),
                c.getBoolean("vetting.one-vetted-account-per-ip", true),
                c.getInt("elections.default-hours", 48),
                c.getInt("elections.min-voters", 3),
                c.getInt("charter.term-days", 30),
                c.getInt("charter.revoke-notice-days", 14),
                new HashSet<>(c.getStringList("voting-roles")));
    }

    /** Refresh tenure of every member of every land. */
    void sweepAll() {
        Collection<Land> all = data.lands.values();
        if (all.isEmpty()) return;
        boolean grandfather = !data.bootstrapped && getConfig().getBoolean("grandfather-existing-members", true);
        long now = System.currentTimeMillis();
        for (Land l : all) gov.sweep(l.name, now, grandfather);
        if (!data.bootstrapped) {
            data.bootstrapped = true;
            getLogger().info("First tenure sweep done over " + all.size() + " cities (grandfathered: " + grandfather + ").");
        }
        save();
    }

    String ipHash(String ip) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest((data.salt + ip).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(h);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // Entry points run on the main thread; dirty and durableSaleId cross threads.
    void save() {
        dirty.set(true);
        scheduleFlush();
    }

    private void scheduleFlush() {
        if (!disabling && flushTask == null)
            flushTask = getServer().getScheduler().runTaskLater(this, this::flush, 100L);
    }

    /**
     * Journaled money edits (deposit/withdraw): data.json is written at most every 5 ticks instead of once per op.
     * A crash in between is safe because the money journal still holds each op until a data.json containing it is durable.
     */
    void saveSoon() {
        dirty.set(true);
        if (disabling) return;
        if (flushTask != null && !flushIsShort) { flushTask.cancel(); flushTask = null; }
        if (flushTask == null) { flushTask = getServer().getScheduler().runTaskLater(this, this::flush, 5L); flushIsShort = true; }
    }

    private boolean flushIsShort;

    private void cancelFlush() {
        if (flushTask != null) flushTask.cancel();
        flushTask = null; flushIsShort = false;
    }

    private String snapshot() {
        if (!Bukkit.isPrimaryThread()) throw new IllegalStateException("Data snapshots require the main thread");
        if (shopCommands != null) shopCommands.snapshotStorage();
        return store.snapshot(data);
    }

    private MoneyJournal journal;
    private CityPageFeed cityPageFeed;
    private ShopListFeed shopListFeed;

    private boolean recoverMoney(EconomyPort economy) {
        if (economy == null) return false;
        try { if (journal.recover(data, book, economy, m -> getLogger().warning(m))) store.save(data); }
        catch (IOException | RuntimeException e) { getLogger().severe("Money journal recovery failed: " + e); return false; }
        book.moneyReady(true);
        return true;
    }

    private void flush() {
        cancelFlush();
        if (disabling) return;
        if (dirty.getAndSet(false)) {
            try {
                String json = snapshot();
                long saleId = data.nextSaleId - 1;
                List<String> ops = new ArrayList<>(data.appliedOps);
                lastWrite = writer.submit(() -> writeSnapshot(json, saleId, ops));
            } catch (RuntimeException e) {
                dirty.set(true);
                getLogger().severe("Could not snapshot data.json: " + e);
            }
        }
        // Check completion on the main thread, including failures with no further trades.
        // Workers never touch Bukkit, GovData, or the scheduler.
        if ((lastWrite != null && !lastWrite.isDone()) || dirty.get()) scheduleFlush();
    }

    private boolean writeSnapshot(String json, long saleId, List<String> ops) {
        try {
            store.saveJson(json);
            durableSaleId = saleId;
            if (journal != null) journal.commit(ops); // data.json holding these operations is durable: their journal lines are done
            return true;
        } catch (IOException | RuntimeException e) {
            dirty.set(true);
            getLogger().severe("Could not save data.json: " + e);
            return false;
        }
    }

    private void awaitWrites() {
        boolean interrupted = false;
        try {
            while (lastWrite != null) {
                try {
                    lastWrite.get();
                    return;
                } catch (InterruptedException e) {
                    interrupted = true;
                } catch (ExecutionException e) {
                    dirty.set(true);
                    getLogger().severe("Data writer failed: " + e.getCause());
                    return;
                }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    boolean saveForEdits() {
        cancelFlush();
        // Preserve interruption, but do not let it abort the final FileChannel write.
        boolean interrupted = Thread.interrupted();
        awaitWrites();
        interrupted |= Thread.interrupted();
        try {
            dirty.set(false);
            boolean saved;
            try {
                String json = snapshot();
                saved = writeSnapshot(json, data.nextSaleId - 1, new ArrayList<>(data.appliedOps));
            } catch (RuntimeException e) {
                dirty.set(true);
                getLogger().severe("Could not snapshot data.json: " + e);
                saved = false;
            }
            if (!saved) scheduleFlush();
            return saved;
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    /** Flush the current dirty snapshot and wait for it, for disk assertions in tests. */
    void flushForTests() {
        flush();
        awaitWrites();
    }
}
