/*
 * Delivery contracts: trade points offer random orders, players deliver goods to a dropoff chest for money.
 *
 * Ported from UnitedTrade (github.com/United-Lands/UnitedTrade, commit 45b6f89d7ac5defa6e4758c7ec259ce9b78d8574,
 * GPL-3.0, see NOTICE). Original authors: the United Lands contributors (UnitedTrade).
 * Modified by AbexTech 2026-11-16: the order-template / random-order / deadline / penalty rules of OrderTemplate,
 * TradePoint and OrderTracker are kept; storage is our data file, orders live in the data instead of a written
 * book, payment goes through our economy port. Barter orders, shop points and command rewards are not ported.
 *
 * This program is free software: you can redistribute it and/or modify it under the terms of the
 * GNU General Public License as published by the Free Software Foundation, version 3.
 * It is distributed WITHOUT ANY WARRANTY; see the GNU General Public License for details.
 */
package dev.abex.gov.core;

import java.util.*;

/** Contract rules with no Bukkit in them. State lives in {@link GovData}. */
public final class Contracts {
    public static final class Item {
        public String material; public int min, max; public double price;
        public Item() {}
        public Item(String material, int min, int max, double price) { this.material = material; this.min = min; this.max = max; this.price = price; }
    }

    public static final class Template {
        public String id, customer, description;
        public List<Item> items = new ArrayList<>();
        public int minutes = 60;
        /** Share of the reward taken when the deadline passes. */
        public double penalty = 0.25;
    }

    public static final class Offer {
        public String template, customer, description;
        public Map<String, Integer> items = new LinkedHashMap<>();
        public double reward, penalty;
        public int minutes;
    }

    public static final class Point {
        public String name, key;
        public List<String> templates = new ArrayList<>();
        public Offer offer;
        public long restockAt;
    }

    public static final class Dropoff { public String name, key; }

    public static final class Order {
        public UUID player; public String point, customer;
        public Map<String, Integer> items = new LinkedHashMap<>();
        public double reward, penalty;
        public long deadline;
    }

    /** An order that ran out; charged = what was actually taken (never more than the balance). */
    public record Expired(Order order, double charged) {}

    private final GovData data;
    private final EconomyPort economy;
    private final Random random;
    public final Map<String, Template> templates = new LinkedHashMap<>();
    public long restockMillis = 30 * 60_000L;

    public Contracts(GovData data, EconomyPort economy, Random random) {
        this.data = data; this.economy = economy; this.random = random;
    }

    public boolean enabled() { return economy != null; }

    static double cents(double v) { return Math.round(v * 100.0) / 100.0; }

    public Offer generate(Template t) {
        Offer o = new Offer();
        o.template = t.id; o.customer = t.customer; o.description = t.description; o.minutes = t.minutes;
        double reward = 0;
        for (Item i : t.items) {
            int amount = i.min >= i.max ? i.min : i.min + random.nextInt(i.max - i.min + 1);
            o.items.put(i.material, amount);
            reward += amount * i.price;
        }
        o.reward = cents(reward);
        o.penalty = cents(reward * t.penalty);
        return o;
    }

    public Result createPoint(String name, String key) {
        if (name == null || !name.matches("[A-Za-z0-9_-]{1,24}")) return Result.no("Name: 1-24 letters, digits, - or _.");
        if (data.tradePoints.containsKey(name.toLowerCase(Locale.ROOT))) return Result.no("A trade point called " + name + " exists.");
        if (data.tradePoints.values().stream().anyMatch(p -> p.key.equals(key))) return Result.no("That lectern is already a trade point.");
        Point p = new Point(); p.name = name; p.key = key;
        p.templates.addAll(templates.keySet());
        data.tradePoints.put(name.toLowerCase(Locale.ROOT), p);
        return Result.ok("Trade point " + name + " created with " + p.templates.size() + " contract templates. /c admin trade restock " + name + " puts a first offer on it.");
    }

    /** The lectern is gone: nothing can be accepted from this point until it is restocked. Open orders stay (nothing is held; goods go to dropoffs). */
    public void cancelOffer(Point p) { p.offer = null; }

    public Result removePoint(String name) {
        Point p = data.tradePoints.remove(name.toLowerCase(Locale.ROOT));
        if (p == null) return Result.no("No trade point " + name + ".");
        data.orders.removeIf(o -> o.point.equalsIgnoreCase(p.name));
        return Result.ok("Trade point " + name + " removed with its open orders.");
    }

    public Result setTemplate(String name, String template, boolean add) {
        Point p = data.tradePoints.get(name.toLowerCase(Locale.ROOT));
        if (p == null) return Result.no("No trade point " + name + ".");
        if (add && !templates.containsKey(template)) return Result.no("No template " + template + ". Known: " + String.join(", ", templates.keySet()));
        if (add ? !p.templates.contains(template) && p.templates.add(template) : p.templates.remove(template))
            return Result.ok((add ? "Added " : "Removed ") + template + ".");
        return Result.no(add ? "Already there." : "It was not there.");
    }

    public Result createDropoff(String name, String key) {
        if (name == null || !name.matches("[A-Za-z0-9_-]{1,24}")) return Result.no("Name: 1-24 letters, digits, - or _.");
        if (data.dropoffs.containsKey(name.toLowerCase(Locale.ROOT))) return Result.no("A dropoff called " + name + " exists.");
        if (data.dropoffs.values().stream().anyMatch(d -> d.key.equals(key))) return Result.no("That chest is already a dropoff.");
        Dropoff d = new Dropoff(); d.name = name; d.key = key;
        data.dropoffs.put(name.toLowerCase(Locale.ROOT), d);
        return Result.ok("Dropoff " + name + " created. Players with an open order right-click it to hand over the goods.");
    }

    public Result removeDropoff(String name) {
        return data.dropoffs.remove(name.toLowerCase(Locale.ROOT)) == null ? Result.no("No dropoff " + name + ".") : Result.ok("Dropoff removed.");
    }

    /** Puts a new random offer on the point (replacing any unaccepted one). */
    public Result restock(Point p, long now) {
        List<Template> pool = p.templates.stream().map(templates::get).filter(Objects::nonNull).toList();
        if (pool.isEmpty()) return Result.no("The trade point has no usable templates.");
        p.offer = generate(pool.get(random.nextInt(pool.size())));
        p.restockAt = now + restockMillis;
        return Result.ok("New offer: " + p.offer.customer + ".");
    }

    public List<Order> ordersOf(UUID player) { return data.orders.stream().filter(o -> o.player.equals(player)).toList(); }

    public Result accept(UUID player, Point p, long now) {
        if (p.offer == null) return Result.no("Nobody is asking for anything right now. Come back later.");
        if (data.orders.stream().anyMatch(o -> o.player.equals(player) && o.point.equalsIgnoreCase(p.name)))
            return Result.no("You already have an order from this trade point. Deliver it first (/c trade).");
        Order o = new Order();
        o.player = player; o.point = p.name; o.customer = p.offer.customer;
        o.items.putAll(p.offer.items); o.reward = p.offer.reward; o.penalty = p.offer.penalty;
        o.deadline = now + p.offer.minutes * 60_000L;
        data.orders.add(o);
        p.offer = null; p.restockAt = now + restockMillis;
        return Result.ok("Order accepted: " + describe(o.items) + " for " + o.customer + ", " + money(o.reward) + " within " + minutesLeft(o, now) + " minutes.");
    }

    public static Map<String, Integer> missing(Order o, Map<String, Integer> have) {
        Map<String, Integer> out = new LinkedHashMap<>();
        o.items.forEach((m, n) -> { int h = have.getOrDefault(m, 0); if (h < n) out.put(m, n - h); });
        return out;
    }

    /** The caller has already removed the goods; pays and closes the order. */
    public void complete(Order o) {
        data.orders.remove(o);
        double debt = Math.min(o.reward, data.contractDebt.getOrDefault(o.player, 0.0));
        if (debt > 0) {
            if (data.contractDebt.get(o.player) - debt < 0.005) data.contractDebt.remove(o.player); else data.contractDebt.merge(o.player, -debt, Double::sum);
        }
        economy.deposit(o.player, Math.floor((o.reward - debt) * 100.0) / 100.0);
    }

    /** What the player still owes from missed deadlines (taken from their next reward). */
    public double debtOf(UUID player) { return data.contractDebt.getOrDefault(player, 0.0); }

    /** Orders past their deadline: take the penalty, capped at the balance, and close them. */
    public List<Expired> expire(long now) {
        List<Expired> out = new ArrayList<>();
        for (Order o : new ArrayList<>(data.orders)) {
            if (o.deadline > now) continue;
            double charged = Math.min(o.penalty, Math.max(0, economy.balance(o.player)));
            charged = Math.floor(charged * 100.0) / 100.0;
            if (charged > 0 && !economy.withdraw(o.player, charged)) charged = 0;
            double unpaid = Math.floor((o.penalty - charged) * 100.0) / 100.0;
            if (unpaid > 0) data.contractDebt.merge(o.player, unpaid, Double::sum); // dodging by emptying the balance only delays it
            data.orders.remove(o);
            out.add(new Expired(o, charged));
        }
        return out;
    }

    /** Fills points whose offer is empty and whose restock time has come. */
    public int restockDue(long now) {
        int n = 0;
        for (Point p : data.tradePoints.values())
            if (p.offer == null && p.restockAt <= now && restock(p, now).ok()) n++;
        return n;
    }

    public static String describe(Map<String, Integer> items) {
        StringJoiner j = new StringJoiner(", ");
        items.forEach((m, n) -> j.add(n + " " + m.toLowerCase(Locale.ROOT).replace('_', ' ')));
        return j.toString();
    }

    public static String money(double v) { return String.format(Locale.ROOT, "%.2f", v); }

    public static long minutesLeft(Order o, long now) { return Math.max(0, (o.deadline - now + 59_999) / 60_000); }
}
