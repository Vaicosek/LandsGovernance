package dev.abex.gov.bukkit;

import dev.abex.gov.core.*;
import org.bukkit.*;
import org.bukkit.block.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.*;
import java.util.*;

/** All inventory mutation runs synchronously; unsupported clicks are deliberately cancelled. */
final class DepotCommands implements Listener {
    private final GovPlugin plugin;
    private final GovData data;
    private final ShopService shops;
    DepotCommands(GovPlugin plugin, GovData data, ShopService shops) {
        this.plugin = plugin; this.data = data; this.shops = shops;
    }
    boolean member(Depot d, UUID id) {
        return d != null && data.lands.values().stream().anyMatch(l -> l.name.equalsIgnoreCase(d.city)
                && (id.equals(l.owner) || l.members.containsKey(id)) && !l.banned.contains(id));
    }
    Depot at(Block b) {
        if (b == null) return null;
        String key = ShopCommands.key(b.getLocation());
        return data.depots.values().stream().filter(d -> d.key.equals(key) || d.blocks.contains(key)).findFirst().orElse(null);
    }
    Depot at(Inventory inv) {
        if (inv.getHolder() instanceof Container c) return at(c.getBlock());
        if (inv.getHolder() instanceof DoubleChest c) {
            if (c.getLeftSide() instanceof Container left) { Depot d = at(left.getBlock()); if (d != null) return d; }
            if (c.getRightSide() instanceof Container right) return at(right.getBlock());
        }
        return inv.getLocation() == null ? null : at(inv.getLocation().getBlock());
    }
    Inventory inventory(Depot d) {
        for (String key : d.blocks) if (loaded(key) == null) return null;
        Block b = loaded(d.key);
        return b != null && b.getState() instanceof Container c ? c.getInventory() : null;
    }
    private Block loaded(String key) {
        String[] p = key.split(":");
        World w = Bukkit.getWorld(p[0]); int x = Integer.parseInt(p[1]), z = Integer.parseInt(p[3]);
        return w == null || !w.isChunkLoaded(x >> 4, z >> 4) ? null : w.getBlockAt(x, Integer.parseInt(p[2]), z);
    }
    void command(Player p, String[] args, Block target) {
        String action = args.length == 3 ? args[2].toLowerCase(Locale.ROOT) : "";
        Block b = ShopCommands.canonical(target);
        if (b == null || b.getWorld() != p.getWorld() || b.getLocation().distanceSquared(p.getLocation()) > 25
                || !(b.getState() instanceof Chest || b.getState() instanceof Barrel)) {
            say(p, "Stand next to and look at a chest or barrel."); return;
        }
        if (action.equals("create")) {
            String chunk = ProtectListener.chunk(b.getLocation()).key();
            Land city = data.lands.values().stream().filter(l -> l.chunks.contains(chunk)
                    && (p.getUniqueId().equals(l.owner) || l.members.containsKey(p.getUniqueId()))
                    && !l.banned.contains(p.getUniqueId())).findFirst().orElse(null);
            if (city == null) { say(p, "Create a depot inside your own city."); return; }
            if (!plugin.book().depotAllowed(city)) { say(p, city.name + " needs to be a city (not a camp, village or horde) for a depot. /c upgrade shows how."); return; }
            if (data.depots.values().stream().anyMatch(d -> d.city.equalsIgnoreCase(city.name))) { say(p, "Your city already has a depot."); return; }
            Container c = (Container)b.getState();
            List<Block> blocks = new ArrayList<>(); blocks.add(b);
            if (c.getInventory().getHolder() instanceof DoubleChest pair) {
                blocks.clear(); blocks.add(((Chest)pair.getLeftSide()).getBlock()); blocks.add(((Chest)pair.getRightSide()).getBlock());
            }
            if (!c.getInventory().isEmpty() || blocks.stream().anyMatch(x -> at(x) != null
                    || data.shops.containsKey(ShopCommands.key(x.getLocation())) || !city.chunks.contains(ProtectListener.chunk(x.getLocation()).key()))) {
                say(p, "Use an empty container entirely inside your city, without a shop."); return;
            }
            Depot d = new Depot(); d.key = ShopCommands.key(b.getLocation()); d.city = city.name; d.creator = p.getUniqueId();
            d.blocks = blocks.stream().map(x -> ShopCommands.key(x.getLocation())).toList(); data.depots.put(d.key, d);
            for (var viewer : new ArrayList<>(c.getInventory().getViewers())) viewer.closeInventory();
            plugin.shopCommands.tip(p, "depot-create", "City depot created. Members deposit by click, drag or shift-click; only suppliers can take their own goods back. Shop owners use /c shop depot link at their shops.");
            say(p, "Depot created for " + city.name + ".");
        } else if (action.equals("remove")) {
            Depot d = at(b);
            if (!member(d, p.getUniqueId())) { say(p, "Only city members can remove this depot."); return; }
            Inventory inv = inventory(d);
            if (inv == null || !inv.isEmpty() || !d.entries.isEmpty()) { say(p, "Suppliers must take back all stock before removing the depot."); return; }
            data.depots.remove(d.key);
            data.shops.values().stream().filter(s -> d.key.equals(s.depot)).forEach(s -> s.depot = null);
            say(p, "Depot removed.");
        } else if (action.equals("link")) {
            Shop s = data.shops.get(ShopCommands.key(b.getLocation()));
            if (s == null || s.admin() || !p.getUniqueId().equals(s.owner) || !shops.canAccess(p.getUniqueId(), s.key)) {
                say(p, "Look at a shop you own in your city."); return;
            }
            Depot d = data.depots.values().stream().filter(x -> member(x, p.getUniqueId())
                    && data.lands.values().stream().anyMatch(l -> l.name.equalsIgnoreCase(x.city) && l.chunks.contains(s.chunk))
                    && (s.city == null || s.city.equalsIgnoreCase(x.city))).findFirst().orElse(null);
            if (d == null) { say(p, "Create a depot in this shop's city first."); return; }
            s.depot = d.key; say(p, "Shop linked to " + d.city + "'s depot.");
        } else say(p, "/c shop depot create · remove · link");
        plugin.save();
    }
    static String itemKey(ItemStack item) {
        ItemStack one = item.clone(); one.setAmount(1);
        return Base64.getEncoder().encodeToString(one.serializeAsBytes());
    }
    static ItemStack item(String key, int count) {
        ItemStack item = ItemStack.deserializeBytes(Base64.getDecoder().decode(key)); item.setAmount(count); return item;
    }
    static Map<String, Integer> counts(Inventory inv) {
        Map<String, Integer> result = new HashMap<>();
        for (ItemStack s : inv.getStorageContents()) if (!empty(s)) result.merge(itemKey(s), s.getAmount(), Integer::sum);
        return result;
    }
    static boolean empty(ItemStack s) { return s == null || s.getType().isAir() || s.getAmount() <= 0; }
    private boolean valid(Depot d, Inventory inv, Player p) {
        if (!member(d, p.getUniqueId())) { say(p, "Only city members may use this depot."); return false; }
        if (!d.matches(counts(inv))) { mismatch(d); say(p, "Depot inventory/ledger mismatch; ask staff to repair it."); return false; }
        return true;
    }
    void mismatch(Depot d) { plugin.getLogger().warning("Depot inventory/ledger mismatch at " + d.key + "; refusing transaction."); }
    private void deposit(Depot d, Player p, ItemStack stack, int n) {
        d.deposit(p.getUniqueId(), itemKey(stack), stack.getType().name(), n);
        plugin.shopCommands.tip(p, "depot-deposit", "Your depot goods are recorded. Linked shops sell them in deposit order and pay you a supplier share. You may take back only your own unsold goods.");
        plugin.save();
    }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void open(InventoryOpenEvent e) {
        Depot d = at(e.getInventory());
        if (d != null && !member(d, e.getPlayer().getUniqueId())) e.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void click(InventoryClickEvent e) {
        Inventory top = e.getView().getTopInventory(); Depot d = at(top);
        if (d == null || !(e.getWhoClicked() instanceof Player p)) return;
        e.setCancelled(true);
        if (!valid(d, top, p) || e instanceof InventoryCreativeEvent) return;
        int raw = e.getRawSlot();
        if (raw < 0) return;
        boolean upper = raw < top.getSize();
        ItemStack current = e.getCurrentItem(), cursor = e.getCursor();
        if (!upper) {
            if (e.getAction() == InventoryAction.MOVE_TO_OTHER_INVENTORY && !empty(current)) {
                ItemStack offered = current.clone();
                int left = top.addItem(offered.clone()).values().stream().mapToInt(ItemStack::getAmount).sum();
                int n = offered.getAmount() - left;
                if (n > 0) { e.setCurrentItem(left == 0 ? null : offered.asQuantity(left)); deposit(d, p, offered, n); }
            } else if (e.getAction() != InventoryAction.COLLECT_TO_CURSOR && !e.isShiftClick()) e.setCancelled(false);
            return;
        }
        switch (e.getAction()) {
            case PLACE_ALL, PLACE_SOME, PLACE_ONE -> {
                if (empty(cursor) || (!empty(current) && !current.isSimilar(cursor))) return;
                int room = Math.min(top.getMaxStackSize(), cursor.getMaxStackSize()) - (empty(current) ? 0 : current.getAmount());
                int n = Math.min(room, e.getAction() == InventoryAction.PLACE_ONE ? 1 : cursor.getAmount());
                if (n <= 0) return;
                top.setItem(raw, cursor.asQuantity(n + (empty(current) ? 0 : current.getAmount())));
                p.setItemOnCursor(cursor.getAmount() == n ? null : cursor.asQuantity(cursor.getAmount() - n)); deposit(d, p, cursor, n);
            }
            case PICKUP_ALL, PICKUP_HALF, PICKUP_ONE, PICKUP_SOME, MOVE_TO_OTHER_INVENTORY -> {
                if (empty(current)) return;
                String key = itemKey(current);
                int n = Math.min(d.owned(p.getUniqueId(), key), e.getAction() == InventoryAction.PICKUP_HALF ? (current.getAmount() + 1) / 2
                        : e.getAction() == InventoryAction.PICKUP_ONE ? 1 : current.getAmount());
                if (n <= 0) { say(p, "You may only take back your own goods."); return; }
                if (e.getAction() == InventoryAction.MOVE_TO_OTHER_INVENTORY) {
                    int left = p.getInventory().addItem(current.asQuantity(n)).values().stream().mapToInt(ItemStack::getAmount).sum(); n -= left;
                } else {
                    if (!empty(cursor) && !cursor.isSimilar(current)) return;
                    n = Math.min(n, current.getMaxStackSize() - (empty(cursor) ? 0 : cursor.getAmount()));
                    if (n > 0) p.setItemOnCursor(current.asQuantity(n + (empty(cursor) ? 0 : cursor.getAmount())));
                }
                if (n > 0) { d.takeBack(p.getUniqueId(), key, n); top.setItem(raw, current.getAmount() == n ? null : current.asQuantity(current.getAmount() - n)); plugin.save(); }
            }
            default -> { /* Swaps, drop keys, double-click collection and creative cloning cannot bypass custody. */ }
        }
    }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void drag(InventoryDragEvent e) {
        Inventory top = e.getView().getTopInventory(); Depot d = at(top);
        if (d == null || e.getRawSlots().stream().noneMatch(i -> i < top.getSize())) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player p) || !valid(d, top, p)) return;
        // Apply the entire drag (including bottom slots) ourselves, before any other sale can run.
        int n = 0;
        ItemStack cursor = e.getOldCursor();
        for (var entry : e.getNewItems().entrySet()) {
            ItemStack old = e.getView().getItem(entry.getKey());
            if (!entry.getValue().isSimilar(cursor) || (!empty(old) && !old.isSimilar(cursor))) return;
            int delta = entry.getValue().getAmount() - (empty(old) ? 0 : old.getAmount());
            if (delta < 0) return;
            if (entry.getKey() < top.getSize()) n += delta;
        }
        for (var entry : e.getNewItems().entrySet()) e.getView().setItem(entry.getKey(), entry.getValue());
        p.setItemOnCursor(e.getCursor());
        if (n > 0) deposit(d, p, cursor, n);
    }
    @EventHandler public void hopper(InventoryMoveItemEvent e) { if (at(e.getSource()) != null || at(e.getDestination()) != null) e.setCancelled(true); }
    @EventHandler public void pickup(InventoryPickupItemEvent e) { if (at(e.getInventory()) != null) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST) public void breaking(BlockBreakEvent e) { if (at(e.getBlock()) != null) { e.setCancelled(true); say(e.getPlayer(), "Empty and remove the depot first."); } }
    @EventHandler public void burn(BlockBurnEvent e) { if (at(e.getBlock()) != null) e.setCancelled(true); }
    @EventHandler public void explode(EntityExplodeEvent e) { e.blockList().removeIf(b -> at(b) != null); }
    @EventHandler public void explode(BlockExplodeEvent e) { e.blockList().removeIf(b -> at(b) != null); }
    @EventHandler public void piston(BlockPistonExtendEvent e) { if (e.getBlocks().stream().anyMatch(b -> at(b) != null)) e.setCancelled(true); }
    @EventHandler public void piston(BlockPistonRetractEvent e) { if (e.getBlocks().stream().anyMatch(b -> at(b) != null)) e.setCancelled(true); }
    @EventHandler public void place(BlockPlaceEvent e) {
        if (!(e.getBlock().getState() instanceof Chest)) return;
        for (BlockFace f : List.of(BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST))
            if (at(e.getBlock().getRelative(f)) != null) { e.setCancelled(true); return; }
    }
    void payouts() {
        shops.payDepotCredits();
        for (Player p : Bukkit.getOnlinePlayers()) notice(p);
        plugin.save();
    }
    private void notice(Player p) {
        String text = data.depotNotices.remove(p.getUniqueId());
        if (text != null) { plugin.shopCommands.tip(p, "depot-payout", text); plugin.save(); }
    }
    @EventHandler public void join(PlayerJoinEvent e) { payouts(); }
    private static void say(Player p, String text) { Msg.send(p, Msg.info(text)); }
}
