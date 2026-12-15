package dev.abex.gov.core;

import java.util.*;

/**
 * Money side of chest shops. The Bukkit layer checks stock and inventory space first, calls buy/sell,
 * and moves the items only when the result is ok.
 */
public final class ShopService {
    private final GovData data;
    private final LandBook book;
    private final EconomyPort economy;

    private final java.util.function.Consumer<Sale> saleRecorded;

    public ShopService(GovData data, LandBook book, EconomyPort economy) {
        this(data, book, economy, sale -> {});
    }

    public ShopService(GovData data, LandBook book, EconomyPort economy, java.util.function.Consumer<Sale> saleRecorded) {
        this.data = data; this.book = book; this.economy = economy; this.saleRecorded = saleRecorded;
    }

    private double cityShopShare = 1;
    private java.util.function.Predicate<String> cityAtWar = c -> false;
    private java.util.function.BiConsumer<String, String> cityNotice = (c, m) -> {};
    /** City-shop payouts count against the setter's daily share of the treasury (with withdrawals) and stop during a war. */
    public void cityShopLimits(double share, java.util.function.Predicate<String> atWar, java.util.function.BiConsumer<String, String> notice) {
        this.cityShopShare = share; this.cityAtWar = atWar; this.cityNotice = notice;
    }

    /** Share of a player shop's sale price paid into the treasury of the city the shop stands in (0.01 = 1%). */
    private double saleFee;

    public void setSaleFee(double fee) {
        if (!Double.isFinite(fee) || fee < 0 || fee >= 1) throw new IllegalArgumentException("Shop sale fee must be from 0 up to (not including) 1.");
        this.saleFee = fee;
    }

    public double saleFee() { return saleFee; }

    /** Fee in whole cents for a player-shop sale, and the city that receives it; null when no fee applies. */
    private Land feeCity(Shop shop) {
        if (saleFee <= 0 || shop.city != null || shop.admin()) return null;
        return book.landAt(ChunkPos.fromKey(shop.chunk)).orElse(null);
    }

    /** One-time tutorial line for the owner of a new player shop that pays the fee; null when none applies. */
    public String feeNotice(Shop shop) {
        Land city = feeCity(shop);
        if (city == null) return null;
        String pct = java.math.BigDecimal.valueOf(saleFee * 100).stripTrailingZeros().toPlainString();
        return "Shop fee: each sale here pays " + pct + "% of the price to " + city.name + "'s treasury; you receive the rest. "
                + "City shops, admin shops and shops outside a city pay no fee.";
    }

    /** Multiplier on the sale fee for shops in this city (a Market or Citizen market building lowers it); 1 = none. */
    public java.util.function.ToDoubleFunction<Land> feeMult = l -> 1;

    private double fee(double price, Land city) { return Math.round(price * saleFee * Math.max(0, feeMult.applyAsDouble(city)) * 100) / 100.0; }

    public Optional<Shop> at(String key) { return Optional.ofNullable(data.shops.get(key)); }

    public List<Shop> of(UUID player) {
        return data.shops.values().stream().filter(s -> s.city == null ? player.equals(s.owner)
                : book.has(book.land(s.city).orElse(null), player, Perm.BANK)).toList();
    }

    public Result create(UUID actor, String key, ChunkPos chunk, String item, int qty, double buy, double sell, boolean cityShop, long now) {
        return create(actor, key, chunk, item, qty, buy, sell, cityShop, false, false, now);
    }

    public Result create(UUID actor, String key, ChunkPos chunk, String item, int qty, double buy, double sell,
                         boolean cityShop, boolean adminShop, boolean staff, long now) {
        if (adminShop && !staff) return Result.no("Admin shops require cities.admin.");
        if (adminShop && cityShop) return Result.no("Choose city or admin.");
        if (data.depots.containsKey(key)) return Result.no("That container is a depot.");
        if (data.shops.containsKey(key)) return Result.no("That chest is already a shop.");
        if (qty < 1 || qty > 64) return Result.no("Trade 1 to 64 items at a time.");
        if (!price(buy) || !price(sell) || (buy < 0 && sell < 0)) return Result.no(MoneyAmounts.HELP + " Maximum 1000000; use - for off. Enable at least one side.");
        Land land = book.landAt(chunk).orElse(null);
        if (cityShop && !book.has(land, actor, Perm.BANK)) return Result.no("City shops need treasury rights in the city you stand in.");
        if (!adminShop && !cityShop && !book.can(actor, chunk, Perm.CONTAINERS)) return Result.no("You can't open a shop here.");
        if (adminShop) {
            // Admin shops must not allow a loop: the cheapest admin price the player pays for an item can't be below the highest admin price the player gets for it.
            double pay = buy >= 0 ? buy / qty : Double.MAX_VALUE, get = sell >= 0 ? sell / qty : -1;
            for (Shop other : data.shops.values()) {
                if (!other.admin() || !other.item.equals(item)) continue;
                if (other.sells()) pay = Math.min(pay, other.buy / other.qty);
                if (other.buys()) get = Math.max(get, other.sell / other.qty);
            }
            if (pay < get - 1e-9) return Result.no("Admin prices for " + item + " would let players profit by buying and selling back: the lowest admin buy price per item (" + Math.round(pay * 10000) / 10000.0 + ") must not be below the highest admin sell price (" + Math.round(get * 10000) / 10000.0 + ").");
        }
        Shop shop = new Shop();
        shop.key = key; shop.chunk = chunk.key(); shop.owner = adminShop ? null : actor; shop.city = cityShop ? land.name : null;
        shop.item = item; shop.qty = qty; shop.buy = buy; shop.sell = sell; shop.created = now;
        data.shops.put(key, shop);
        return Result.ok(adminShop ? "Admin shop opened." : cityShop ? "City shop opened for " + land.name + "." : "Shop opened.");
    }

    /** Owner, or for a city shop anyone with treasury rights; the creator once the city is gone. */
    public boolean canAccess(UUID player, String key) {
        Shop shop = data.shops.get(key);
        if (shop == null) return true;
        if (shop.city == null) return player.equals(shop.owner);
        Land land = book.land(shop.city).orElse(null);
        return land == null ? player.equals(shop.owner) : book.has(land, player, Perm.BANK);
    }

    public Result remove(UUID actor, String key) {
        if (!data.shops.containsKey(key)) return Result.no("No shop there.");
        if (!canAccess(actor, key)) return Result.no("Only the shop's owner can close it.");
        data.shops.remove(key);
        return Result.ok("Shop closed.");
    }

    /** Called when the chest is gone (broken by its owner, staff, or an explosion we let through). */
    public void forget(String key) { data.shops.remove(key); }

    /** Player pays the buy price; the owner or city treasury receives it. */
    public Result buy(UUID player, String key, long now) {
        Shop shop = data.shops.get(key);
        Result open = open(shop, player);
        if (!open.ok()) return open;
        if (!shop.sells()) return Result.no("This shop doesn't sell.");
        if (economy.balance(player) < shop.buy || !economy.withdraw(player, shop.buy)) return Result.no("You can't afford " + shop.buy + ".");
        if (shop.city != null) {
            Bank.record(book.land(shop.city).orElseThrow(), now, player, shop.buy, "Shop sale");
        } else if (!shop.admin()) {
            Land feeTo = feeCity(shop);
            double fee = feeTo == null ? 0 : fee(shop.buy, feeTo);
            try { economy.deposit(shop.owner, Math.round((shop.buy - fee) * 100) / 100.0); }
            catch (RuntimeException e) { economy.deposit(player, shop.buy); return Result.no("The payment failed; you were refunded."); }
            if (fee > 0) Bank.record(feeTo, now, player, fee, "Shop sale fee");
        }
        record(shop, player, Sale.Side.BUY, shop.buy, now);
        return Result.ok("Bought " + shop.qty + " " + shop.item + " for " + shop.buy + ".");
    }

    /** Caller holds the inventory on the server thread. Lock covers validation, custody and charge. */
    public Result buyFromDepot(UUID player, String key, long now, int ownUnits,
                               java.util.function.Supplier<Map<String, Integer>> inventory,
                               java.util.function.Consumer<List<Depot.Entry>> moveItems, double share) {
        synchronized (data) {
            Shop shop = data.shops.get(key);
            Result open = open(shop, player);
            if (!open.ok()) return open;
            if (!shop.sells()) return Result.no("This shop doesn't sell.");
            Depot depot = data.depots.get(shop.depot);
            Land location = book.landAt(ChunkPos.fromKey(shop.chunk)).orElse(null);
            if (depot == null || location == null || shop.admin()
                    || !(Objects.equals(location.owner, shop.owner) || location.members.containsKey(shop.owner))
                    || location.banned.contains(shop.owner) || !location.name.equalsIgnoreCase(depot.city)
                    || (shop.city != null && !shop.city.equalsIgnoreCase(depot.city))) return Result.no("Depot link is no longer valid.");
            synchronized (depot) {
                if (ownUnits < 0 || ownUnits > shop.qty) return Result.no("Invalid stock count.");
                Map<String, Integer> actual = inventory.get();
                if (actual == null) return Result.no("Depot chunk is unloaded or its container is missing.");
                if (!depot.matches(actual)) return Result.no("Depot inventory/ledger mismatch; sale refused.");
                List<Depot.Entry> plan = depot.plan(shop.item, shop.qty - ownUnits);
                if (plan == null) return Result.no("Out of stock.");
                List<Depot.Credit> credits = Depot.split(plan, shop.buy, shop.qty, share, shop.owner);
                if (economy.balance(player) < shop.buy || !economy.withdraw(player, shop.buy)) return Result.no("You can't afford " + shop.buy + ".");
                try { moveItems.accept(plan); }
                catch (RuntimeException ex) { economy.deposit(player, shop.buy); return Result.no("Could not move depot stock; refunded."); }
                depot.consume(plan);
                Land feeTo = feeCity(shop);
                long feeCents = feeTo == null ? 0 : Math.round(fee(shop.buy, feeTo) * 100);
                for (int i = credits.size() - 1; i >= 0 && feeCents > 0; i--) { // the fee comes out of the owner's own share first, then suppliers'
                    Depot.Credit c = credits.get(i);
                    long take = Math.min(feeCents, c.cents());
                    if (c.supplier() || take <= 0) continue;
                    credits.set(i, new Depot.Credit(c.player(), c.cents() - take, c.count(), false));
                    feeCents -= take;
                    Bank.record(feeTo, now, player, take / 100.0, "Shop sale fee");
                }
                for (Depot.Credit credit : credits) {
                    if (credit.cents() > 0 && !(!credit.supplier() && shop.city != null)) {
                        var ring = data.depotPayouts.computeIfAbsent(credit.player(), k -> new ArrayList<>());
                        ring.addFirst(new DepotPayout(now, depot.key, shop.item, credit.count(), credit.cents() / 100.0, credit.supplier() ? "supplier" : "owner"));
                        while (ring.size() > 50) ring.removeLast();
                    }
                    if (!credit.supplier() && shop.city != null)
                        Bank.record(book.land(shop.city).orElseThrow(), now, player, credit.cents() / 100.0, "Shop sale");
                    else data.depotCredits.add(credit);
                }
                record(shop, player, Sale.Side.BUY, shop.buy, now);
                return Result.ok("Bought " + shop.qty + " " + shop.item + " for " + shop.buy + ".");
            }
        }
    }

    /** Read-only depot report for the shop web page: stock of depots the player created, their own supplies, their last payouts. */
    public ShopWeb.DepotReport depotReport(UUID owner) {
        Map<String, Integer> stock = new TreeMap<>(), supplied = new TreeMap<>();
        Map<String, String> city = new HashMap<>();
        for (Depot d : data.depots.values()) synchronized (d) {
            for (Depot.Entry e : d.entries) {
                String k = d.key + "~" + e.material().toLowerCase(Locale.ROOT);
                if (owner.equals(d.creator)) { stock.merge(k, e.count(), Integer::sum); city.put(d.key, d.city); }
                if (owner.equals(e.supplier())) supplied.merge(k, e.count(), Integer::sum);
            }
        }
        List<ShopWeb.DepotStock> stockRows = stock.entrySet().stream().limit(500).map(e -> {
            String[] k = e.getKey().split("~"); return new ShopWeb.DepotStock(k[0], city.get(k[0]), k[1], e.getValue()); }).toList();
        List<ShopWeb.DepotSupplied> suppliedRows = supplied.entrySet().stream().limit(500).map(e -> {
            String[] k = e.getKey().split("~"); return new ShopWeb.DepotSupplied(k[0], k[1], e.getValue()); }).toList();
        List<DepotPayout> payouts = new ArrayList<>(data.depotPayouts.getOrDefault(owner, List.of()));
        if (stockRows.isEmpty() && suppliedRows.isEmpty() && payouts.isEmpty()) return null;
        return new ShopWeb.DepotReport(stockRows, suppliedRows, payouts.stream().limit(50).toList());
    }

    /** Failed deposits remain an explicit liability in GovData and are retried later. */
    public void payDepotCredits() {
        if (economy == null) return;
        synchronized (data) {
            for (var it = data.depotCredits.iterator(); it.hasNext();) {
                Depot.Credit c = it.next();
                try { if (c.cents() > 0) economy.deposit(c.player(), c.cents() / 100.0); }
                catch (RuntimeException ex) { continue; }
                it.remove();
                if (c.supplier() && c.cents() > 0 && !data.tipsSeen.contains(c.player() + "|depot-payout"))
                    data.depotNotices.putIfAbsent(c.player(), "You were paid " + String.format(Locale.ROOT, "%.2f", c.cents() / 100.0)
                            + " for " + c.count() + " items sold from the depot");
            }
        }
    }

    /** Owner or city treasury pays the sell price to the player. */
    public Result sell(UUID player, String key, long now) {
        Shop shop = data.shops.get(key);
        Result open = open(shop, player);
        if (!open.ok()) return open;
        if (!shop.buys()) return Result.no("This shop doesn't buy.");
        if (shop.admin()) {
            try { economy.deposit(player, shop.sell); }
            catch (RuntimeException e) { return Result.no("The payment failed."); }
        } else if (shop.city != null) {
            Land land = book.land(shop.city).orElseThrow();
            if (land.balance < shop.sell) return Result.no("The city treasury can't pay for that.");
            if (cityAtWar.test(land.name)) return Result.no(land.name + " is in a war: its shop can't pay out until it is over.");
            UUID setter = shop.owner;
            if (setter != null && shop.sell > Bank.roomToday(land, setter, now, cityShopShare) + 0.0001)
                return Result.no("This city shop has paid out its daily limit; try tomorrow.");
            try { economy.deposit(player, shop.sell); }
            catch (RuntimeException e) { return Result.no("The payment failed."); }
            Bank.record(land, now, setter != null ? setter : player, -shop.sell, "Shop purchase"); // booked on the setter: it counts against their daily limit
            if (setter != null && !setter.equals(land.owner)) cityNotice.accept(land.name, "City shop paid " + shop.sell + " for " + shop.item + " (set up by a member below owner).");
        } else {
            if (economy.balance(shop.owner) < shop.sell || !economy.withdraw(shop.owner, shop.sell)) return Result.no("The owner can't pay for that.");
            try { economy.deposit(player, shop.sell); }
            catch (RuntimeException e) { economy.deposit(shop.owner, shop.sell); return Result.no("The payment failed."); }
        }
        record(shop, player, Sale.Side.SELL, shop.sell, now);
        return Result.ok("Sold " + shop.qty + " " + shop.item + " for " + shop.sell + ".");
    }

    private void record(Shop shop, UUID player, Sale.Side side, double price, long now) {
        Sale sale = new Sale(data.nextSaleId++, now, shop.key, shop.owner, shop.city,
                player, side, shop.item, shop.qty, price);
        data.sales.add(sale);
        saleRecorded.accept(sale);
        if (data.sales.size() > 10_000) data.sales.subList(0, data.sales.size() - 10_000).clear();
    }

    /** Historical ownership survives shop removal; city access follows current treasury rights. */
    public List<Sale> salesOf(UUID viewer) {
        return data.sales.stream().filter(s -> s.city() == null ? viewer.equals(s.owner())
                : book.has(book.land(s.city()).orElse(null), viewer, Perm.BANK))
                .sorted(Comparator.comparingLong(Sale::id).reversed()).toList();
    }

    public List<Sale> unread(UUID viewer) {
        Long id = data.salesSeenId.get(viewer);
        return salesOf(viewer).stream().filter(s -> id != null ? s.id() > id
                : s.time() > data.seen.getOrDefault(viewer, Long.MIN_VALUE)).toList();
    }

    public void markRead(UUID viewer, long now) {
        data.seen.put(viewer, now);
        data.salesSeenId.put(viewer, data.nextSaleId - 1);
    }

    private Result open(Shop shop, UUID player) {
        if (shop == null) return Result.no("No shop there.");
        if (economy == null) return Result.no("No economy plugin installed.");
        if (!price(shop.buy) || !price(shop.sell)) return Result.no("Shop prices need updating. " + MoneyAmounts.HELP);
        if (canAccess(player, shop.key)) return Result.no("That's your own shop.");
        if (shop.city != null && book.land(shop.city).isEmpty()) return Result.no("This shop's city is gone.");
        Land here = data.lands.values().stream().filter(l -> l.chunks.contains(shop.chunk)).findFirst().orElse(null);
        if (here != null && here.banned.contains(player)) return Result.no("You're banned from " + here.name + ".");
        return Result.ok("");
    }

    private static boolean price(double p) { return MoneyAmounts.price(p); }
}
