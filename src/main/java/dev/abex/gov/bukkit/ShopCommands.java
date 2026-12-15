package dev.abex.gov.bukkit;

import dev.abex.gov.core.*;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.Material;
import org.bukkit.block.*;

import org.bukkit.block.sign.Side;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

import java.util.*;

/** /c shop and the chest/sign side of shops: trading by right/left-click, protection, hoppers, explosions. */
final class ShopCommands implements Listener {
    private static final Set<Material> CONTAINERS = EnumSet.of(Material.CHEST, Material.TRAPPED_CHEST, Material.BARREL);
    private final GovPlugin plugin;
    private final ShopService shops;
    private final GovData data;
    private record CopySettings(ShopDefaults defaults, boolean city) {}
    private record SignItem(UUID player, Material item) {}
    private final Map<UUID, Long> clickCooldown = new HashMap<>();
    private final Map<UUID, CopySettings> copying = new HashMap<>();
    private final Map<String, SignItem> signItems = new HashMap<>();
    private final Map<String, Inventory> barrelInventories = new HashMap<>();

    ShopCommands(GovPlugin plugin, ShopService shops, GovData data) { this.plugin = plugin; this.shops = shops; this.data = data; }

    private ShopFeed feed;

    ShopCommands(GovPlugin plugin, ShopService shops, GovData data, ShopFeed feed) {
        this(plugin, shops, data);
        this.feed = feed;
    }

    static Component webLink(String base, String token) {
        return Component.text("Open my shops (stays open while you use it)")
                .clickEvent(net.kyori.adventure.text.event.ClickEvent.openUrl(base.replaceAll("/+$", "") + "/shops/" + token));
    }

    private void web(Player p, long now) {
        tip(p, "shop-web-name", "On your shop page you can give each shop a name and a short description. Buyers see the name when they click the shop.");
        tip(p, "shop-web", "This link opens your shops, stock and recent sales. You can edit quantities and prices on the page, remove a shop, and see live stock and your depot. Anyone you share it with can edit your shops. It stays open for 24h after you last use it, up to 7 days; /c shop web makes a new one.");
        plugin.save();
        if (feed == null || !feed.webEnabled()) {
            Msg.send(p, Msg.info("Shop web pages are not configured.")); return;
        }
        String token = ShopWeb.token();
        String base = plugin.getConfig().getString("feed.web_base", "").trim();
        try {
            var uri = java.net.URI.create(base);
            if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme())) || uri.getHost() == null
                    || uri.getRawQuery() != null || uri.getRawFragment() != null || uri.getUserInfo() != null)
                throw new IllegalArgumentException();
        } catch (IllegalArgumentException ex) {
            Msg.send(p, Msg.info("Shop web pages are not configured.")); return;
        }
        var snapshot = snapshotFor(p.getUniqueId(), p.getName(), token, now);
        Msg.send(p, Msg.info("Preparing your shop page…"));
        feed.web(snapshot.body(), ok -> {
            if (ok) webLinks.put(p.getUniqueId(), new WebLink(p.getName(), token, now + 7 * 24 * 3_600_000L));
            if (!p.isOnline()) return;
            Msg.send(p, ok ? webLink(base, token) : Msg.info("Could not create your shop page. Try /c shop web again."));
        });
    }

    private record WebLink(String name, String token, long expires) {}
    private final Map<UUID, WebLink> webLinks = new HashMap<>();

    private ShopWeb.Snapshot snapshotFor(UUID owner, String ownerName, String token, long now) {
        return ShopWeb.snapshot(shops, owner, ownerName, feed.server(), token, now,
                this::stockOf, id -> {
                    String name = Bukkit.getOfflinePlayer(id).getName();
                    return name == null ? "Unknown player" : name;
                });
    }

    /** Items in the shop's chest, or null when its chunk is not loaded (never loads a chunk just to count). */
    Integer stockOf(Shop s) {
        String[] pos = s.key.split(":");
        var world = plugin.getServer().getWorld(pos[0]);
        int x = Integer.parseInt(pos[1]), z = Integer.parseInt(pos[3]);
        if (world == null || !world.isChunkLoaded(x >> 4, z >> 4)) return null;
        Material mat = Material.matchMaterial(s.item);
        Block block = world.getBlockAt(x, Integer.parseInt(pos[2]), z);
        return mat != null && block.getState() instanceof Container c ? count(stock(s, c), mat) : null;
    }

    /** Every ~30 s: send the same snapshot (same token, fresh stock and time) for each live /c shop web link, so the page stays current. */
    void tickWebLinks() {
        if (feed == null || !feed.webEnabled() || webLinks.isEmpty()) return;
        long now = System.currentTimeMillis();
        for (var it = webLinks.entrySet().iterator(); it.hasNext();) {
            var e = it.next(); WebLink link = e.getValue();
            if (now >= link.expires()) { it.remove(); continue; }
            var snapshot = snapshotFor(e.getKey(), link.name(), link.token(), now);
            if (snapshot.shops().isEmpty() && snapshot.depot() == null) { it.remove(); continue; }
            feed.web(snapshot.body(), ok -> { });
        }
    }

    static String key(Location l) { return l.getWorld().getName() + ":" + l.getBlockX() + ":" + l.getBlockY() + ":" + l.getBlockZ(); }

    boolean command(Player p, String sub, String[] args) {
        if (!sub.equals("shop")) return false;
        String action = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "";
        long now = System.currentTimeMillis();
        if (action.equals("default")) { defaultsCommand(p, args); return true; }
        if (action.equals("copy") && args.length == 3 && args[2].equalsIgnoreCase("off")) {
            copying.remove(p.getUniqueId()); Msg.send(p, Msg.info("Copy off.")); return true;
        }
        if (action.equals("web")) { web(p, now); return true; }
        if (action.equals("log")) { log(p, args, now); return true; }
        Block target = plugin.testCommands.target(p);
        // Looking at a shop's sign counts as looking at its chest.
        Block chest = target == null ? null : Optional.ofNullable(shopChest(target)).orElse(canonical(chestOf(target)));
        if (action.equals("depot")) { plugin.depotCommands.command(p, args, chest); return true; }
        switch (action) {
            case "copy" -> {
                if (args.length != 2) { Msg.send(p, Msg.info("Use /c shop copy or /c shop copy off.")); return true; }
                Shop source = chest == null ? null : shops.at(key(chest.getLocation())).orElse(null);
                if (source == null || !shops.canAccess(p.getUniqueId(), source.key)) {
                    Msg.send(p, Msg.info("Look at one of your shops to copy it.")); return true;
                }
                copying.put(p.getUniqueId(), new CopySettings(new ShopDefaults(source.qty, source.buy, source.sell), source.city != null));
                Msg.send(p, Msg.info("Copy on: right-click chests to make shops, hold the item to change it."));
                setupTips(p); plugin.save();
            }
            case "create" -> {
                if (chest == null) { Msg.send(p, Msg.info("Look at a chest or barrel.")); return true; }
                boolean city = args.length > 2 && args[args.length - 1].equalsIgnoreCase("city");
                boolean admin = args.length > 2 && args[args.length - 1].equalsIgnoreCase("admin");
                try {
                    ShopDefaults settings = defaults(p).trailing(Arrays.copyOfRange(args, 2, args.length - (city || admin ? 1 : 0)));
                    create(p, chest, p.getInventory().getItemInMainHand().getType(), settings, city, admin, null);
                } catch (IllegalArgumentException ex) { Msg.send(p, Msg.info(ex.getMessage())); }
            }
            case "remove" -> {
                if (chest == null) { Msg.send(p, Msg.info("Look at your shop chest.")); return true; }
                Optional<Shop> shop = shops.at(key(chest.getLocation()));
                if (shop.isPresent() && shops.canAccess(p.getUniqueId(), shop.get().key))
                    releaseBarrel(shop.get(), chest, false);
                Result r;
                if (shop.isPresent() && shop.get().admin() && p.hasPermission("cities.admin")) {
                    shops.forget(shop.get().key);
                    r = Result.ok("Shop closed.");
                } else r = shops.remove(p.getUniqueId(), key(chest.getLocation()));
                if (r.ok()) shop.ifPresent(this::clearSign);
                plugin.save();
                Msg.send(p, Msg.of(r));
            }
            case "buy", "sell" -> {
                if (chest == null || shops.at(key(chest.getLocation())).isEmpty()) { Msg.send(p, Msg.info("Look at a shop.")); return true; }
                trade(p, chest, action.equals("sell"));
            }
            default -> {
                storageTip(p);
                setupTips(p); plugin.save();
                tip(p, "shop", "Shops: put a chest down, hold the item, look at the chest and type /c shop create <qty> <buy> <sell>. Add 'city' to trade from your city treasury.");
                Msg.send(p, Msg.info("/c shop create [qty] [buy|-] [sell|-] [city|admin] · default · copy [off] · depot create|remove|link · remove · buy · sell · web · log [page] (staff: log <player> [page])"));
                for (Shop s : shops.of(p.getUniqueId())) Msg.send(p, Msg.info(s.qty + " " + s.item + "  buy " + show(s.buy) + "  sell " + show(s.sell)
                        + (s.city == null ? "" : "  (" + s.city + ")") + "  at " + s.key));
            }
        }
        return true;
    }

    private ShopDefaults defaults(Player p) {
        return data.shopDefaults.getOrDefault(p.getUniqueId(), ShopDefaults.INITIAL);
    }

    private void defaultsCommand(Player p, String[] args) {
        try {
            ShopDefaults settings = defaults(p).update(Arrays.copyOfRange(args, 2, args.length));
            data.shopDefaults.put(p.getUniqueId(), settings);
            Msg.send(p, Msg.info("Shop defaults: qty " + settings.qty() + " buy " + show(settings.buy()) + " sell " + show(settings.sell())
                    + (settings.buy() < 0 && settings.sell() < 0 ? ". Set buy or sell before creating a shop." : "")));
            setupTips(p); plugin.save();
        } catch (IllegalArgumentException ex) { Msg.send(p, Msg.info(ex.getMessage())); }
    }

    private void setupTips(Player p) {
        tip(p, "shop-sign", "Put a sign in your offhand and hold the trade item in your main hand, then sneak-place the sign on or above a chest/barrel. Write [shop] (or [shop city]); optional line 2 is qty, line 3 buy:sell, line 4 empty. The item is taken from the other hand at placement; blanks use your defaults.");
        tip(p, "shop-defaults", "Use /c shop default buy 10 sell 4, then /c shop default qty 3 to change a run. Initial defaults: qty 1, buy -, sell - (both off). /c shop create also fills omitted trailing numbers from defaults.");
        tip(p, "shop-copy", "Look at your shop and use /c shop copy, then right-click each new chest/barrel once. Hold its trade item, or leave your hand empty to use its first stack. Settings and enabled sides are copied, not the item. /c shop copy off or logout ends copying.");
    }

    private Shop create(Player p, Block chest, Material item, ShopDefaults settings, boolean city, Block writtenSign) {
        return create(p, chest, item, settings, city, false, writtenSign);
    }

    private Shop create(Player p, Block chest, Material item, ShopDefaults settings, boolean city, boolean admin, Block writtenSign) {
        if (admin && !p.hasPermission("cities.admin")) { Msg.send(p, Msg.info("Admin shops require cities.admin.")); return null; }
        if (admin && !plugin.getConfig().getBoolean("admin-shops.enabled", true)) { Msg.send(p, Msg.info("Admin shops are disabled.")); return null; }
        if (admin && chest.getState() instanceof Container container) {
            if (!container.getInventory().isEmpty()) { Msg.send(p, Msg.info("Empty the chest before creating an admin shop.")); return null; }
            for (var viewer : new ArrayList<>(container.getInventory().getViewers())) viewer.closeInventory();
        }
        if (item == null || item.isAir()) { Msg.send(p, Msg.info("Hold the trade item (or, in copy mode, stock the chest and empty your hand).")); return null; }
        Result result = shops.create(p.getUniqueId(), key(chest.getLocation()), ProtectListener.chunk(chest.getLocation()),
                item.getKey().getKey(), settings.qty(), settings.buy(), settings.sell(), city, admin, p.hasPermission("cities.admin"), System.currentTimeMillis());
        Msg.send(p, Msg.of(result));
        if (!result.ok()) return null;
        Shop shop = shops.at(key(chest.getLocation())).orElseThrow();
        if (!shop.admin() && chest.getState() instanceof Barrel barrel) stock(shop, barrel);
        if (writtenSign == null) placeSign(shop, chest, p);
        else shop.sign = key(writtenSign.getLocation());
        // "Shop opened." comes first; then one short tip per kind of shop, the first time only (/c shop lists the rest).
        String feeNotice = shops.feeNotice(shop);
        if (shop.admin()) tip(p, "shop-new-admin", "This shop belongs to the server: it never runs out and buys without limit. /c shop remove closes it.");
        else if (shop.city != null) tip(p, "shop-new-city", "Right-click buys, left-click sells; money goes in and out of the city treasury. Keep it stocked. /c shop remove closes it." + (feeNotice == null ? "" : " " + feeNotice));
        else tip(p, "shop-new-player", "Right-click buys, left-click sells. Keep it stocked and keep money for what it buys. /c shop remove closes it. /c shop shows more.");
        plugin.save();
        return shop;
    }

    @EventHandler
    public void onQuit(org.bukkit.event.player.PlayerQuitEvent e) {
        copying.remove(e.getPlayer().getUniqueId());
        clickCooldown.remove(e.getPlayer().getUniqueId());
        signItems.values().removeIf(item -> item.player().equals(e.getPlayer().getUniqueId()));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSignPlaced(BlockPlaceEvent e) {
        if (!(e.getBlockPlaced().getState() instanceof Sign)) return;
        ItemStack other = e.getHand() == EquipmentSlot.OFF_HAND ? e.getPlayer().getInventory().getItemInMainHand()
                : e.getPlayer().getInventory().getItemInOffHand();
        // Only keep the latest placement per player; sign editing cannot reuse an old captured item.
        signItems.values().removeIf(item -> item.player().equals(e.getPlayer().getUniqueId()));
        signItems.put(key(e.getBlockPlaced().getLocation()), new SignItem(e.getPlayer().getUniqueId(), other.getType()));
    }

    private static String signText(SignChangeEvent e, int line) {
        Component text = e.line(line);
        return text == null ? "" : net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(text).trim();
    }

    static Block attachedChest(Block sign) {
        Block support = sign.getBlockData() instanceof org.bukkit.block.data.type.WallSign wall
                ? sign.getRelative(wall.getFacing().getOppositeFace()) : sign.getRelative(BlockFace.DOWN);
        return canonical(chestOf(support));
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onSignChange(SignChangeEvent e) {
        String header = signText(e, 0);
        if (!header.equalsIgnoreCase("[shop]") && !header.equalsIgnoreCase("[shop city]")) return;
        SignItem captured = signItems.get(key(e.getBlock().getLocation()));
        if (captured == null || !captured.player().equals(e.getPlayer().getUniqueId())) {
            Msg.send(e.getPlayer(), Msg.info("Place a new sign with the trade item in your other hand.")); return;
        }
        Block chest = attachedChest(e.getBlock());
        if (chest == null) { Msg.send(e.getPlayer(), Msg.info("Place the shop sign on or above a chest or barrel.")); return; }
        try {
            ShopDefaults settings = defaults(e.getPlayer()).sign(signText(e, 1), signText(e, 2), signText(e, 3));
            Shop shop = create(e.getPlayer(), chest, captured.item(), settings, header.equalsIgnoreCase("[shop city]"), e.getBlock());
            if (shop == null) return;
            signItems.remove(key(e.getBlock().getLocation()));
            Component[] lines = signLines(shop, e.getPlayer());
            for (int i = 0; i < 4; i++) e.line(i, lines[i]);
            if (e.getBlock().getState() instanceof Sign sign) { sign.setWaxed(true); sign.update(); }
        } catch (IllegalArgumentException ex) { Msg.send(e.getPlayer(), Msg.info(ex.getMessage())); }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onCopyInteract(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND || e.getAction() != Action.RIGHT_CLICK_BLOCK
                || e.getClickedBlock() == null || e.useInteractedBlock() == org.bukkit.event.Event.Result.DENY) return;
        CopySettings settings = copying.get(e.getPlayer().getUniqueId());
        if (settings == null || !CONTAINERS.contains(e.getClickedBlock().getType())) return;
        Block chest = canonical(e.getClickedBlock());
        if (shops.at(key(chest.getLocation())).isPresent()) return;
        e.setCancelled(true);
        Material item = e.getPlayer().getInventory().getItemInMainHand().getType();
        if (item.isAir() && chest.getState() instanceof Container container) {
            for (ItemStack stack : container.getInventory().getStorageContents()) {
                if (stack != null && !stack.getType().isAir()) { item = stack.getType(); break; }
            }
        }
        create(e.getPlayer(), chest, item, settings.defaults(), settings.city(), null);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player p = event.getPlayer();
        if (VaultEconomy.find() != null) tip(p, "money", "Money: /bal shows your balance, /pay <player> <amount> sends money, /baltop lists the richest. You earn it by selling to admin shops and other players' shops. City upkeep, the 1% shop fee in cities and realm costs take it out.");
        List<Sale> unread = shops.unread(p.getUniqueId());
        List<String> low = new ArrayList<>();
        for (Shop shop : shops.of(p.getUniqueId())) {
            String[] pos = shop.key.split(":");
            var world = plugin.getServer().getWorld(pos[0]);
            int x = Integer.parseInt(pos[1]), z = Integer.parseInt(pos[3]);
            if (world == null || !world.isChunkLoaded(x >> 4, z >> 4)) continue;
            Material mat = Material.matchMaterial(shop.item);
            if (mat != null && world.getBlockAt(x, Integer.parseInt(pos[2]), z).getState() instanceof Container chest
                    && count(stock(shop, chest), mat) < shop.qty) low.add(shop.item + " · " + ShopLog.location(shop.key));
        }
        if (unread.isEmpty() && low.isEmpty()) return;
        if (!unread.isEmpty()) {
            double income = unread.stream().filter(sale -> sale.side() == Sale.Side.BUY).mapToDouble(Sale::price).sum();
            double expense = unread.stream().filter(sale -> sale.side() == Sale.Side.SELL).mapToDouble(Sale::price).sum();
            Msg.send(p, Msg.info("While you were away: " + unread.size() + " sales, +" + coins(income) + " / -" + coins(expense) + " ")
                    .append(Msg.button("Shop log", "/c shop log", "Read your shop sales")));
        }
        for (Sale sale : unread.stream().limit(10).toList()) sendSale(p, sale, System.currentTimeMillis());
        for (String stock : low) Msg.send(p, Msg.info("Low stock: " + stock));
        tip(p, "shop-summary", "This summary shows unread shop income and expenses, plus shops needing stock. /c shop log shows all your sales and marks them read.");
        plugin.save();
    }

    private void log(Player p, String[] args, long now) {
        UUID viewer = p.getUniqueId();
        boolean serverLog = false;
        String base = "/c shop log";
        int page = 1;
        if (args.length > 4) { Msg.send(p, Msg.info("Usage: /c shop log [page], or /c shop log <player> [page] for staff.")); return; }
        if (args.length > 2) {
            if (args[2].matches("[+-]?[0-9]+")) {
                if (args.length > 3) { Msg.send(p, Msg.info("Usage: /c shop log [page]")); return; }
                try { page = Integer.parseInt(args[2]); }
                catch (NumberFormatException ex) { Msg.send(p, Msg.info("Invalid page.")); return; }
            } else {
                if (!p.hasPermission("cities.admin")) { Msg.send(p, Msg.info("Only staff can read another player's shop log.")); return; }
                serverLog = args[2].equalsIgnoreCase("SERVER");
                OfflinePlayer target = serverLog ? null : Bukkit.getOfflinePlayerIfCached(args[2]);
                if (!serverLog && target == null) { Msg.send(p, Msg.info("No known player called " + args[2] + ".")); return; }
                if (!serverLog) viewer = target.getUniqueId();
                base += " " + args[2];
                if (args.length > 3) try { page = Integer.parseInt(args[3]); }
                catch (NumberFormatException ex) { Msg.send(p, Msg.info("Invalid page.")); return; }
            }
        }
        List<Sale> rows = serverLog ? data.sales.stream().filter(sale -> sale.owner() == null)
                .sorted(java.util.Comparator.comparingLong(Sale::id).reversed()).toList() : shops.salesOf(viewer);
        int pages = Math.max(1, (rows.size() + 9) / 10);
        if (page < 1 || page > pages) { Msg.send(p, Msg.info("Choose a page from 1 to " + pages + ".")); return; }
        Msg.send(p, Msg.info("Shop log — Page " + page + "/" + pages));
        if (rows.isEmpty()) Msg.send(p, Msg.info("No shop sales yet."));
        for (Sale sale : rows.subList((page - 1) * 10, Math.min(page * 10, rows.size()))) {
            sendSale(p, sale, now);
        }
        Component navigation = Component.empty();
        if (page > 1) navigation = navigation.append(Msg.button("Previous", base + " " + (page - 1), "Previous sales"));
        if (page < pages) navigation = navigation.append(Component.text(" ")).append(Msg.button("Next", base + " " + (page + 1), "More sales"));
        if (page > 1 || page < pages) Msg.send(p, navigation);
        // Staff inspection must not clear the target's unread notification.
        if (!serverLog && viewer.equals(p.getUniqueId())) shops.markRead(viewer, now);
    }

    private void sendSale(Player p, Sale sale, long now) {
        String name = Bukkit.getOfflinePlayer(sale.player()).getName();
        Msg.send(p, Msg.info(ShopLog.line(sale, name == null ? sale.player().toString() : name,
                now, java.time.ZoneId.systemDefault())));
    }

    private static String coins(double amount) { return String.format(Locale.ROOT, "%.2f", amount); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = false)
    public void onInteract(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND || e.getClickedBlock() == null || (e.getAction() != Action.RIGHT_CLICK_BLOCK && e.getAction() != Action.LEFT_CLICK_BLOCK)) return;
        Block chest = shopChest(e.getClickedBlock());
        if (chest == null) return;
        Player p = e.getPlayer();
        if (shops.at(key(chest.getLocation())).orElseThrow().admin())
            tip(p, "shop-admin", "This shop belongs to the server; it never runs out and buys without limit.");
        ShopClick.Action action = ShopClick.decide(shops.canAccess(p.getUniqueId(), key(chest.getLocation())),
                !shops.at(key(chest.getLocation())).orElseThrow().admin() && plugin.bypass.contains(p.getUniqueId()), e.getAction() == Action.LEFT_CLICK_BLOCK);
        if (action == ShopClick.Action.OPEN) {
            // Managers may mine their shop; left-click must not open barrel storage either.
            if (e.getAction() == Action.LEFT_CLICK_BLOCK) return;
            if (chest.getState() instanceof Barrel barrel) {
                e.setCancelled(true);
                storageTip(p);
                p.openInventory(stock(shops.at(key(chest.getLocation())).orElseThrow(), barrel));
            }
            return;
        }
        e.setCancelled(true);
        // Refresh on suppressed attempts too, so continuous mining retries do not sell again.
        if (!allowClick(p.getUniqueId(), System.nanoTime() / 1_000_000L,
                Math.max(0L, plugin.getConfig().getLong("shops.click-cooldown-ms", 400L)))) {
            long t = System.currentTimeMillis();
            Long last = tooFastShown.get(p.getUniqueId());
            if (last == null || t - last >= 1000) { tooFastShown.put(p.getUniqueId(), t); p.sendActionBar(Component.text("Too fast, click again")); }
            return;
        }
        trade(p, chest, action == ShopClick.Action.SELL);
    }

    private final Map<UUID, Long> tooFastShown = new HashMap<>();

    boolean allowClick(UUID player, long now, long cooldownMs) {
        Long previous = clickCooldown.put(player, now);
        return previous == null || now - previous >= cooldownMs;
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onBreak(BlockBreakEvent e) {
        Block chest = shopChest(e.getBlock());
        if (chest == null) return;
        String key = key(chest.getLocation());
        if (shops.at(key).orElseThrow().admin()
                ? !e.getPlayer().hasPermission("cities.admin")
                : !shops.canAccess(e.getPlayer().getUniqueId(), key) && !plugin.bypass.contains(e.getPlayer().getUniqueId())) {
            e.setCancelled(true); Msg.send(e.getPlayer(), Msg.info("That's someone's shop.")); return;
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreakFinal(BlockBreakEvent e) {
        signItems.remove(key(e.getBlock().getLocation()));
        Block chest = shopChest(e.getBlock());
        if (chest == null) return;
        String key = key(chest.getLocation());
        Shop shop = shops.at(key).orElseThrow();
        if (CONTAINERS.contains(e.getBlock().getType())) {
            releaseBarrel(shop, chest, true);
            clearSign(shop);
            shops.forget(key);
            Msg.send(e.getPlayer(), Msg.info("Shop closed."));
        } else shop.sign = null;
        plugin.save();
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onPlace(BlockPlaceEvent e) {
        // A second chest next to a shop would make a double chest that opens the shop's half.
        if (!CONTAINERS.contains(e.getBlockPlaced().getType())) return;
        for (BlockFace f : List.of(BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST))
            if (shopChest(e.getBlockPlaced().getRelative(f)) != null) {
                e.setCancelled(true); Msg.send(e.getPlayer(), Msg.info("Not next to a shop chest.")); return;
            }
    }

    @EventHandler public void onExplode(EntityExplodeEvent e) { e.blockList().removeIf(b -> shopChest(b) != null); }
    @EventHandler public void onExplode(BlockExplodeEvent e) { e.blockList().removeIf(b -> shopChest(b) != null); }
    @EventHandler public void onBurn(BlockBurnEvent e) { if (shopChest(e.getBlock()) != null) e.setCancelled(true); }

    @EventHandler
    public void onHopper(InventoryMoveItemEvent e) {
        if (isShop(e.getSource()) || isShop(e.getDestination())) e.setCancelled(true);
    }

    private boolean isShop(Inventory inv) {
        Location location = inv.getLocation();
        if (location != null) {
            // Inventory locations can be double-chest midpoints; floor before checking either half.
            String world = location.getWorld().getName();
            int x = location.getBlockX(), y = location.getBlockY(), z = location.getBlockZ();
            // Same world:x:y:z format as key(Location), without blocks or state snapshots.
            if (shops.at(world + ":" + x + ":" + y + ":" + z).isEmpty()
                    && shops.at(world + ":" + (x + 1) + ":" + y + ":" + z).isEmpty()
                    && shops.at(world + ":" + (x - 1) + ":" + y + ":" + z).isEmpty()
                    && shops.at(world + ":" + x + ":" + y + ":" + (z + 1)).isEmpty()
                    && shops.at(world + ":" + x + ":" + y + ":" + (z - 1)).isEmpty()) return false;
        }
        if (inv.getHolder() instanceof Container container && shopChest(container.getBlock()) != null) return true;
        Location l = inv.getLocation();
        if (inv.getHolder() instanceof DoubleChest doubleChest) {
            if (doubleChest.getLeftSide() instanceof Container c && shopChest(c.getBlock()) != null) return true;
            if (doubleChest.getRightSide() instanceof Container c && shopChest(c.getBlock()) != null) return true;
        }
        return l != null && shopChest(l.getBlock()) != null;
    }

    private void trade(Player p, Block chest, boolean selling) {
        Shop shop = shops.at(key(chest.getLocation())).orElseThrow();
        tip(p, "shop-buyer", "This is " + (shop.admin() ? "an admin shop" : shop.city == null ? "a player shop" : "a shop of the city " + shop.city) + ". Right-click buys " + shop.qty + " " + shop.item + " for " + show(shop.buy)
                + "; left-click sells to it for " + show(shop.sell) + ".");
        if (shop.name != null) Msg.send(p, Msg.info(shop.name + (shop.description == null ? "" : " - " + shop.description)));
        Material mat = Material.matchMaterial(shop.item);
        if (mat == null || !(chest.getState() instanceof Container container)) { Msg.send(p, Msg.info("This shop is broken; tell its owner.")); return; }
        Inventory stock = shop.admin() ? null : stock(shop, container), mine = p.getInventory();
        if (!selling && shop.depot != null) { depotTrade(p, shop, stock, mine, mat); return; }
        Inventory from = selling ? mine : stock, to = selling ? stock : mine;
        if (!selling && !shop.sells()) { Msg.send(p, Msg.info("This shop doesn't sell.")); return; }
        if (selling && !shop.buys()) { Msg.send(p, Msg.info("This shop doesn't buy.")); return; }
        if (from != null && count(from, mat) < shop.qty) { Msg.send(p, Msg.info(selling ? "You don't have " + shop.qty + " plain " + shop.item + "." : "Out of stock.")); return; }
        if (to != null && !fits(to, mat, shop.qty)) { Msg.send(p, Msg.info(selling ? "The shop is full." : "Your inventory is full.")); return; }
        Result r = selling ? shops.sell(p.getUniqueId(), shop.key, System.currentTimeMillis()) : shops.buy(p.getUniqueId(), shop.key, System.currentTimeMillis());
        if (r.ok()) {
            if (from != null) take(from, mat, shop.qty);
            if (to != null) to.addItem(new ItemStack(mat, shop.qty));
            plugin.save();
        }
        Msg.send(p, Msg.of(r));
    }

    private void depotTrade(Player p, Shop shop, Inventory stock, Inventory mine, Material mat) {
        if (!Bukkit.isPrimaryThread()) throw new IllegalStateException("Depot trades require the server thread");
        Depot depot = data.depots.get(shop.depot);
        if (depot == null || loadedBlock(shop.key) == null) { Msg.send(p, Msg.info("Depot or shop is unavailable.")); return; }
        Inventory source = plugin.depotCommands.inventory(depot);
        if (source == null) { Msg.send(p, Msg.info("Depot chunk is unloaded or its container is missing.")); return; }
        if (!depot.matches(DepotCommands.counts(source))) {
            plugin.depotCommands.mismatch(depot); Msg.send(p, Msg.info("Depot inventory/ledger mismatch; sale refused.")); return;
        }
        int own = Math.min(shop.qty, count(stock, mat));
        List<Depot.Entry> plan = depot.plan(shop.item, shop.qty - own);
        if (plan == null) { Msg.send(p, Msg.info("Out of stock.")); return; }
        Inventory stagedBuyer = copyInventory(mine), stagedShop = copyInventory(stock), stagedDepot = copyInventory(source);
        if (own > 0) {
            if (!stagedBuyer.addItem(new ItemStack(mat, own)).isEmpty()) { Msg.send(p, Msg.info("Your inventory is full.")); return; }
            take(stagedShop, mat, own);
        }
        for (Depot.Entry entry : plan) {
            ItemStack item = DepotCommands.item(entry.item(), entry.count());
            if (!stagedBuyer.addItem(item.clone()).isEmpty()) { Msg.send(p, Msg.info("Your inventory is full.")); return; }
            if (!stagedDepot.removeItem(item).isEmpty()) { plugin.depotCommands.mismatch(depot); return; }
        }
        double share = plugin.getConfig().getDouble("depot.supplier-share", 0.7);
        if (!Double.isFinite(share) || share < 0 || share > 1) { Msg.send(p, Msg.info("Invalid depot supplier-share configuration.")); return; }
        ItemStack[] oldBuyer = copyInventory(mine).getStorageContents(), oldShop = copyInventory(stock).getStorageContents(), oldDepot = copyInventory(source).getStorageContents();
        Result r = shops.buyFromDepot(p.getUniqueId(), shop.key, System.currentTimeMillis(), own,
                () -> DepotCommands.counts(source), committed -> {
                    if (!committed.equals(plan)) throw new IllegalStateException("Depot plan changed");
                    try {
                        source.setStorageContents(stagedDepot.getStorageContents());
                        stock.setStorageContents(stagedShop.getStorageContents());
                        mine.setStorageContents(stagedBuyer.getStorageContents());
                    } catch (RuntimeException ex) {
                        source.setStorageContents(oldDepot); stock.setStorageContents(oldShop); mine.setStorageContents(oldBuyer); throw ex;
                    }
                }, share);
        if (r.ok()) { plugin.save(); plugin.depotCommands.payouts(); }
        else if (r.message().contains("mismatch")) plugin.depotCommands.mismatch(depot);
        Msg.send(p, Msg.of(r));
    }

    private static Inventory copyInventory(Inventory source) {
        ItemStack[] contents = source.getStorageContents();
        Inventory copy = Bukkit.createInventory(null, ((contents.length + 8) / 9) * 9);
        for (int i = 0; i < contents.length; i++) if (contents[i] != null) copy.setItem(i, contents[i].clone());
        return copy;
    }

    /** Only plain items trade, so a renamed or enchanted one can't be passed off as the shop's item. */
    private static boolean plain(ItemStack s, Material mat) { return s != null && s.getType() == mat && s.isSimilar(new ItemStack(mat)); }
    private static int count(Inventory inv, Material mat) {
        int n = 0;
        for (ItemStack s : inv.getStorageContents()) if (plain(s, mat)) n += s.getAmount();
        return n;
    }
    private static void take(Inventory inv, Material mat, int qty) {
        ItemStack[] contents = inv.getStorageContents();
        for (int i = 0; i < contents.length && qty > 0; i++) {
            ItemStack s = contents[i];
            if (!plain(s, mat)) continue;
            int n = Math.min(qty, s.getAmount()); qty -= n; s.setAmount(s.getAmount() - n);
            if (s.getAmount() == 0) contents[i] = null;
        }
        inv.setStorageContents(contents);
    }
    private static boolean fits(Inventory inv, Material mat, int qty) {
        int room = 0, max = mat.getMaxStackSize();
        for (ItemStack s : inv.getStorageContents()) {
            if (s == null || s.getType().isAir()) room += max;
            else if (plain(s, mat)) room += max - s.getAmount();
        }
        return room >= qty;
    }

    /** The shop chest a clicked block belongs to: the chest itself or its sign. */
    private Block shopChest(Block b) {
        Block canonical = canonical(chestOf(b));
        if (canonical != null && shops.at(key(canonical.getLocation())).isPresent()) return canonical;
        if (shops.at(key(b.getLocation())).isPresent()) return b;
        if (!(b.getState() instanceof Sign)) return null;
        String k = key(b.getLocation());
        return data.shops.values().stream().filter(s -> k.equals(s.sign)).findFirst().map(s -> at(s.key)).orElse(null);
    }
    private Block at(String key) {
        String[] p = key.split(":");
        var world = plugin.getServer().getWorld(p[0]);
        return world == null ? null : world.getBlockAt(Integer.parseInt(p[1]), Integer.parseInt(p[2]), Integer.parseInt(p[3]));
    }
    private static Block chestOf(Block b) { return CONTAINERS.contains(b.getType()) ? b : null; }

    private void placeSign(Shop shop, Block chest, Player p) {
        // On top, not on the chest's side: the side toward the player can be where they stand.
        Block spot = chest.getRelative(BlockFace.UP);
        if (!spot.getType().isAir()) return;
        spot.setType(Material.OAK_SIGN);
        if (spot.getBlockData() instanceof org.bukkit.block.data.Rotatable r) { r.setRotation(p.getFacing().getOppositeFace()); spot.setBlockData(r); }
        if (spot.getState() instanceof Sign sign) {
            var side = sign.getSide(Side.FRONT);
            Component[] lines = signLines(shop, p);
            for (int i = 0; i < 4; i++) side.line(i, lines[i]);
            sign.setWaxed(true);
            sign.update();
            shop.sign = key(spot.getLocation());
        }
    }
    private static Component[] signLines(Shop shop, Player p) {
        return new Component[] { Component.text(shop.city == null ? "[Shop]" : "[" + shop.city + "]"),
                Component.text(shop.qty + " " + shop.item), Component.text("B " + show(shop.buy) + " S " + show(shop.sell)),
                Component.text(shop.admin() ? "SERVER" : p.getName()) };
    }

    /** Called by the feed on the main thread; no chunk loading or network I/O. */
    /** Web label text: stripped, spaces collapsed, at most max characters, no control characters or § & < >; null = leave alone, "" = clear. */
    static String cleanLabel(String raw, int max, String what) {
        if (raw == null) return null;
        StringBuilder collapsed = new StringBuilder();
        for (char ch : raw.strip().toCharArray()) { if (Character.isWhitespace(ch) && ch != (char) 10) { if (collapsed.isEmpty() || collapsed.charAt(collapsed.length() - 1) != (char) 32) collapsed.append((char) 32); } else collapsed.append(ch); }
        String s = collapsed.toString();
        if (s.length() > max) throw new IllegalArgumentException("The shop " + what + " is too long (" + max + " characters at most).");
        for (char c : s.toCharArray())
            if (Character.isISOControl(c) || c == '§' || c == '&' || c == '<' || c == '>') throw new IllegalArgumentException("The shop " + what + " can't contain § & < > or control characters.");
        return s;
    }

    Result applyWebEdit(ShopEdits.Edit edit) {
        String name, description;
        try { name = cleanLabel(edit.name(), 32, "name"); description = cleanLabel(edit.description(), 120, "description"); }
        catch (IllegalArgumentException ex) { return Result.no(ex.getMessage()); }
        Result result = applyWebNumbers(edit);
        if (result.ok() && !edit.remove()) {
            Shop shop = shops.at(edit.shop()).orElse(null);
            if (shop != null) {
                if (name != null) shop.name = name.isEmpty() ? null : name;
                if (description != null) shop.description = description.isEmpty() ? null : description;
            }
        }
        return result;
    }

    private Result applyWebNumbers(ShopEdits.Edit edit) {
        Shop shop = shops.at(edit.shop()).orElse(null);
        if (shop == null) return Result.no("No shop there.");
        if (shop.admin() || !shop.owner.toString().equals(edit.owner_uuid())) return Result.no("Shop owner changed.");
        if (shop.city != null && !shops.canAccess(shop.owner, shop.key))
            return Result.no("Shop owner no longer has city treasury rights.");
        if (edit.item() == null || !edit.item().equals(shop.item))
            return Result.no("Shop item changed or missing. Open a fresh shop page.");
        if (edit.remove()) { // like /c shop remove; the chest and its items stay, and no chunk is loaded for it
            Block chest = loadedBlock(shop.key);
            if (chest != null && CONTAINERS.contains(chest.getType())) releaseBarrel(shop, chest, false);
            Result removed = shops.remove(shop.owner, shop.key);
            if (removed.ok() && chest != null) clearSign(shop);
            return removed.ok() ? Result.ok("Shop removed.") : removed;
        }
        try { new ShopDefaults(edit.qty(), edit.buy(), edit.sell()); }
        catch (IllegalArgumentException ex) { return Result.no(ex.getMessage()); }
        if (edit.buy() < 0 && edit.sell() < 0) return Result.no("Enable at least one trade side.");
        Block chest = loadedBlock(shop.key);
        Block signBlock = shop.sign == null ? null : loadedBlock(shop.sign);
        if (chest == null || shop.sign != null && signBlock == null) { // unloaded: keep the edit, rewrite the sign when the chunk loads
            shop.qty = edit.qty(); shop.buy = edit.buy(); shop.sell = edit.sell();
            if (shop.sign != null) shop.signStale = true;
            return Result.ok("Shop updated. The sign follows when its chunk loads.");
        }
        if (!CONTAINERS.contains(chest.getType())) return Result.no("Shop chest is missing.");
        if (shop.sign == null) { // A shop can have no sign (no free side at create, or the sign was broken).
            shop.qty = edit.qty(); shop.buy = edit.buy(); shop.sell = edit.sell();
            return Result.ok("Shop updated.");
        }
        if (!(signBlock.getState() instanceof Sign sign)) return Result.no("Shop sign is missing.");
        Block attached = attachedChest(signBlock);
        if (attached == null || !key(attached.getLocation()).equals(shop.key))
            return Result.no("Shop sign is no longer attached to this chest.");
        int oldQty = shop.qty; double oldBuy = shop.buy, oldSell = shop.sell;
        shop.qty = edit.qty(); shop.buy = edit.buy(); shop.sell = edit.sell();
        var front = sign.getSide(Side.FRONT);
        front.line(1, Component.text(shop.qty + " " + shop.item));
        front.line(2, Component.text("B " + show(shop.buy) + " S " + show(shop.sell)));
        if (!sign.update()) {
            shop.qty = oldQty; shop.buy = oldBuy; shop.sell = oldSell;
            return Result.no("Could not update shop sign.");
        }
        shop.signStale = false;
        return Result.ok("Shop and sign updated.");
    }

    /** Rewrite the sign of every shop whose web edit waited for an unloaded chunk; runs when chunks load and at enable. */
    void refreshStaleSigns() {
        for (Shop shop : new java.util.ArrayList<>(data.shops.values())) {
            if (!shop.signStale) continue;
            Block chest = loadedBlock(shop.key), signBlock = loadedBlock(shop.sign);
            if (chest == null || signBlock == null) continue; // still waiting
            shop.signStale = false;
            if (CONTAINERS.contains(chest.getType()) && signBlock.getState() instanceof Sign sign) {
                Block attached = attachedChest(signBlock);
                if (attached != null && key(attached.getLocation()).equals(shop.key)) {
                    var front = sign.getSide(Side.FRONT);
                    front.line(1, Component.text(shop.qty + " " + shop.item));
                    front.line(2, Component.text("B " + show(shop.buy) + " S " + show(shop.sell)));
                    sign.update();
                }
            }
            plugin.save();
        }
    }

    @EventHandler
    public void onChunkLoadRefreshSigns(org.bukkit.event.world.ChunkLoadEvent e) {
        for (Shop shop : data.shops.values()) if (shop.signStale) {
            plugin.getServer().getScheduler().runTask(plugin, this::refreshStaleSigns);
            return;
        }
    }

    private Block loadedBlock(String key) {
        if (key == null) return null;
        String[] p = key.split(":");
        var world = plugin.getServer().getWorld(p[0]);
        int x = Integer.parseInt(p[1]), z = Integer.parseInt(p[3]);
        return world == null || !world.isChunkLoaded(x >> 4, z >> 4) ? null
                : world.getBlockAt(x, Integer.parseInt(p[2]), z);
    }

    private void clearSign(Shop shop) {
        if (shop.sign == null) return;
        Block b = at(shop.sign);
        if (b != null && b.getState() instanceof Sign) b.setType(Material.AIR);
        shop.sign = null;
    }

    /** Stable identity independent of the half clicked or DoubleChest's midpoint location. */
    static Block canonical(Block block) {
        if (block != null && block.getState() instanceof Chest chest
                && chest.getInventory().getHolder() instanceof DoubleChest pair
                && pair.getLeftSide() instanceof Chest left && pair.getRightSide() instanceof Chest right) {
            Block a = left.getBlock(), b = right.getBlock();
            return a.getX() < b.getX() || (a.getX() == b.getX() && a.getZ() < b.getZ()) ? a : b;
        }
        return block;
    }

    Inventory stock(Shop shop, Container container) {
        if (!(container instanceof Barrel)) return container.getInventory();
        Inventory existing = barrelInventories.get(shop.key);
        // A cached view of a shop that was removed by other means (block broken, city deleted) must not serve a new shop at the same spot:
        // a live shop always has its storage snapshot, a brand-new one has none yet.
        if (existing != null && shop.barrelStorage == null) { barrelInventories.remove(shop.key); existing = null; }
        if (existing != null) return existing;
        Inventory inventory = Bukkit.createInventory(null, 54, Component.text("Shop storage"));
        if (shop.barrelStorage == null) {
            // Close old physical views before moving their contents into the virtual inventory.
            for (var viewer : new ArrayList<>(container.getInventory().getViewers())) viewer.closeInventory();
            ItemStack[] physical = container.getInventory().getStorageContents();
            for (int i = 0; i < physical.length; i++) inventory.setItem(i, physical[i]);
            container.getInventory().clear();
        } else {
            for (int i = 0; i < shop.barrelStorage.length; i++) {
                String item = shop.barrelStorage[i];
                if (item != null) inventory.setItem(i, ItemStack.deserializeBytes(Base64.getDecoder().decode(item)));
            }
        }
        barrelInventories.put(shop.key, inventory);
        snapshot(shop, inventory);
        return inventory;
    }

    private static void snapshot(Shop shop, Inventory inventory) {
        String[] slots = new String[54];
        for (int i = 0; i < slots.length; i++) {
            ItemStack item = inventory.getItem(i);
            if (item != null && !item.getType().isAir()) slots[i] = Base64.getEncoder().encodeToString(item.serializeAsBytes());
        }
        shop.barrelStorage = slots;
    }

    void closeStorageViews() {
        for (Inventory inventory : barrelInventories.values())
            for (var viewer : new ArrayList<>(inventory.getViewers())) viewer.closeInventory();
    }

    void snapshotStorage() {
        barrelInventories.forEach((key, inventory) -> shops.at(key).ifPresent(shop -> snapshot(shop, inventory)));
    }

    void releaseBarrel(Shop shop, Block block, boolean breaking) {
        if (shop.admin() || !(block.getState() instanceof Barrel barrel)) return;
        Inventory inventory = stock(shop, barrel);
        for (var viewer : new ArrayList<>(inventory.getViewers())) viewer.closeInventory();
        for (ItemStack item : inventory.getContents()) {
            if (item == null || item.getType().isAir()) continue;
            if (breaking) block.getWorld().dropItemNaturally(block.getLocation(), item);
            else for (ItemStack overflow : barrel.getInventory().addItem(item).values())
                block.getWorld().dropItemNaturally(block.getLocation(), overflow);
        }
        inventory.clear();
        barrelInventories.remove(shop.key);
        shop.barrelStorage = null;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onOpen(InventoryOpenEvent e) {
        Location location = e.getInventory().getLocation();
        Block block = location == null ? null : shopChest(location.getBlock());
        if (block == null) return;
        if (shops.at(key(block.getLocation())).orElseThrow().admin()) { e.setCancelled(true); return; }
        if (!shops.canAccess(e.getPlayer().getUniqueId(), key(block.getLocation()))
                && !plugin.bypass.contains(e.getPlayer().getUniqueId())) { e.setCancelled(true); return; }
        if (block.getState() instanceof Barrel barrel) {
            e.setCancelled(true);
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                Shop shop = shops.at(key(block.getLocation())).orElse(null);
                if (shop != null && (shops.canAccess(e.getPlayer().getUniqueId(), shop.key)
                        || plugin.bypass.contains(e.getPlayer().getUniqueId()))) e.getPlayer().openInventory(stock(shop, barrel));
            });
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onStorageClick(InventoryClickEvent e) { saveStorageNextTick(e.getView().getTopInventory()); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onStorageDrag(InventoryDragEvent e) { saveStorageNextTick(e.getView().getTopInventory()); }

    private void saveStorageNextTick(Inventory inventory) {
        if (barrelInventories.containsValue(inventory)) plugin.getServer().getScheduler().runTask(plugin, plugin::save);
    }

    @EventHandler
    public void onStorageClose(InventoryCloseEvent e) {
        if (barrelInventories.containsValue(e.getInventory())) plugin.save();
    }

    @EventHandler(ignoreCancelled = true)
    public void onPiston(BlockPistonExtendEvent e) {
        if (e.getBlocks().stream().anyMatch(b -> shopChest(b) != null)) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onPiston(BlockPistonRetractEvent e) {
        if (e.getBlocks().stream().anyMatch(b -> shopChest(b) != null)) e.setCancelled(true);
    }

    private void storageTip(Player player) {
        tip(player, "shop-storage", "Double chests work as shops from either half. Barrel shops open a shared 54-slot store for the owner. Removing one returns items to the barrel and drops overflow; breaking it drops all stock.");
    }

    void tip(Player p, String id, String text) {
        if (data.tipsSeen.add(p.getUniqueId() + "|" + id)) {
            Msg.send(p, Msg.info("Tip: " + text));
            plugin.save();
        }
    }
    private static String show(double price) { return price < 0 ? "-" : String.valueOf(price); }
}
