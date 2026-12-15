package dev.abex.gov.bukkit;

import dev.abex.gov.core.LandBook;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Container;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;

import java.util.*;

/**
 * Wilderness protection (Towny gap 3, 2026-11-16; our own code, the rules follow Towny's unclaimed-zone settings and
 * wilderness explosion revert): config wilderness.build, wilderness.fire-spread, wilderness.explosion-revert-seconds.
 */
final class WildernessListener implements Listener {
    static final String TIP = "Wilderness: land no city owns. Explosions here don't drop blocks and the holes fill back in after a minute, and fire doesn't spread. Found a city with /c create to protect your builds; cities keep a few free chunks between each other.";

    private final GovPlugin plugin;
    private final LandBook book;
    /** Blocks taken by explosions in the wild, put back in order. */
    private final List<BlockState> pending = new ArrayList<>();

    final dev.abex.gov.core.WildGuard guard;

    WildernessListener(GovPlugin plugin, LandBook book) {
        this.plugin = plugin; this.book = book;
        this.guard = new dev.abex.gov.core.WildGuard(plugin.data());
        var c = plugin.getConfig();
        guard.rules.enabled = c.getBoolean("wilderness.protect-placed", true);
        guard.rules.protectMillis = (long) (Math.max(0.01, c.getDouble("wilderness.protect-days", 14)) * 86_400_000L);
        guard.rules.inactiveMillis = (long) (Math.max(0.01, c.getDouble("wilderness.protect-inactive-days", 7)) * 86_400_000L);
    }

    static final String TIP_OWNED = "Wilderness: a chest, furnace, bed or door you place outside any city is yours for 14 days while you play: other players can't open or break it (unless their city is at war). Roads and rails marked by staff can't be broken.";

    private static boolean tracked(Block b) {
        String n = b.getType().name();
        return b.getState() instanceof Container || n.endsWith("_BED") || n.endsWith("_DOOR");
    }

    private boolean atWar(Player p) { return plugin.warCommands != null && plugin.warCommands.warOf(p).isPresent(); }

    /** Test servers only: pretend a player was last seen this many hours ago (c test lastseen). */
    final Map<UUID, Long> seenOverride = new HashMap<>();

    private long lastSeen(UUID u) {
        Long fake = seenOverride.get(u);
        if (fake != null) return fake;
        var op = plugin.getServer().getOfflinePlayer(u);
        return op.isOnline() ? System.currentTimeMillis() : op.getLastSeen();
    }

    private final java.util.Map<UUID, Long> denyMsg = new java.util.HashMap<>();

    /** Cancels and tells the player when the block belongs to someone else's fresh wilderness property. */
    private boolean denied(Player p, Block b, String what) {
        if (staff(p) || !wild(b)) return false;
        String key = dev.abex.gov.core.WildGuard.key(b.getWorld().getName(), b.getX(), b.getY(), b.getZ());
        UUID tagged = guard.ownerOf(key);
        if (tagged == null) return false;
        UUID owner = guard.blockedFor(key, p.getUniqueId(), System.currentTimeMillis(), lastSeen(tagged), atWar(p));
        if (owner == null) return false;
        String ownerName = plugin.getServer().getOfflinePlayer(owner).getName();
        p.sendActionBar(net.kyori.adventure.text.Component.text("This belongs to " + ownerName + " (wilderness protection)"));
        long nowMs = System.currentTimeMillis();
        Long lastMsg = denyMsg.get(p.getUniqueId());
        if (lastMsg == null || nowMs - lastMsg > 5000) { denyMsg.put(p.getUniqueId(), nowMs); Msg.send(p, Msg.info("This belongs to " + ownerName + " (wilderness protection): you can't use or break it for now.")); }
        plugin.shopCommands.tip(p, "wild-owned", TIP_OWNED);
        plugin.getLogger().info("[wilderness] " + p.getName() + " denied " + what + " at " + b.getWorld().getName() + " " + b.getX() + "," + b.getY() + "," + b.getZ() + " (owner " + plugin.getServer().getOfflinePlayer(owner).getName() + ")");
        return true;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onOpen(org.bukkit.event.player.PlayerInteractEvent e) {
        Block b = e.getClickedBlock();
        if (b == null || e.getAction() != org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK || !tracked(b)) return;
        if (denied(e.getPlayer(), b, "use")) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void tagPlaced(BlockPlaceEvent e) {
        Block b = e.getBlockPlaced();
        if (wild(b) && tracked(b)) {
            guard.tag(dev.abex.gov.core.WildGuard.key(b.getWorld().getName(), b.getX(), b.getY(), b.getZ()), e.getPlayer().getUniqueId(), System.currentTimeMillis());
            plugin.shopCommands.tip(e.getPlayer(), "wild-owned", TIP_OWNED);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void untagBroken(BlockBreakEvent e) {
        Block b = e.getBlock();
        guard.untag(dev.abex.gov.core.WildGuard.key(b.getWorld().getName(), b.getX(), b.getY(), b.getZ()));
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void guardBreak(BlockBreakEvent e) {
        Block b = e.getBlock();
        if (wild(b) && !staff(e.getPlayer()) && guard.isRoad(ProtectListener.chunk(b.getLocation()).key())) {
            e.setCancelled(true);
            e.getPlayer().sendActionBar(net.kyori.adventure.text.Component.text("Road and rail can't be broken"));
            return;
        }
        if (denied(e.getPlayer(), b, "break")) e.setCancelled(true);
    }

    /** True when a piston move would push, pull or crush a tagged wilderness block or a block of a marked road chunk (the piston itself is not in the list). */
    boolean pistonBlocked(java.util.Collection<Block> moved, org.bukkit.block.BlockFace dir) {
        for (Block b : moved) {
            if (protectedFromPistons(b) || protectedFromPistons(b.getRelative(dir)) || protectedFromPistons(b.getRelative(dir.getOppositeFace()))) return true;
        }
        return false;
    }

    private boolean protectedFromPistons(Block b) {
        if (!wild(b)) return false;
        if (guard.isRoad(ProtectListener.chunk(b.getLocation()).key())) return true;
        return guard.ownerOf(dev.abex.gov.core.WildGuard.key(b.getWorld().getName(), b.getX(), b.getY(), b.getZ())) != null;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonExtend(org.bukkit.event.block.BlockPistonExtendEvent e) {
        if (pistonBlocked(e.getBlocks(), e.getDirection())) { e.setCancelled(true); plugin.getLogger().info("[wilderness] piston at " + e.getBlock().getX() + "," + e.getBlock().getY() + "," + e.getBlock().getZ() + " refused: it would move a protected block"); }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonRetract(org.bukkit.event.block.BlockPistonRetractEvent e) {
        if (pistonBlocked(e.getBlocks(), e.getDirection())) e.setCancelled(true);
    }

    private boolean wild(Block b) { return book.landAt(ProtectListener.chunk(b.getLocation())).isEmpty(); }

    private boolean staff(Player p) { return plugin.bypass.contains(p.getUniqueId()) || p.hasPermission("cities.admin"); }

    private boolean buildOff() { return !plugin.getConfig().getBoolean("wilderness.build", true); }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        if (buildOff() && wild(e.getBlock()) && !staff(e.getPlayer())) { e.setCancelled(true); e.getPlayer().sendActionBar(net.kyori.adventure.text.Component.text("Building is off in the wilderness")); }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        if (buildOff() && wild(e.getBlock()) && !staff(e.getPlayer())) { e.setCancelled(true); e.getPlayer().sendActionBar(net.kyori.adventure.text.Component.text("Building is off in the wilderness")); }
    }

    private boolean fireOff() { return !plugin.getConfig().getBoolean("wilderness.fire-spread", false); }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onSpread(BlockSpreadEvent e) {
        String source = e.getSource().getType().name();
        if (fireOff() && (source.equals("FIRE") || source.equals("SOUL_FIRE")) && wild(e.getBlock())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBurn(BlockBurnEvent e) { if (fireOff() && wild(e.getBlock())) e.setCancelled(true); }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onIgnite(BlockIgniteEvent e) {
        if (fireOff() && e.getCause() == BlockIgniteEvent.IgniteCause.SPREAD && wild(e.getBlock())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent e) { explode(e.blockList()); }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent e) { explode(e.blockList()); }

    /** Wilderness blocks leave the explosion; with a revert time they are removed without drops and put back later. */
    void explode(List<Block> blocks) {
        int seconds = plugin.getConfig().getInt("wilderness.explosion-revert-seconds", 60);
        if (seconds == 0) return;
        List<BlockState> taken = new ArrayList<>();
        for (Iterator<Block> it = blocks.iterator(); it.hasNext(); ) {
            Block b = it.next();
            if (!wild(b)) continue;
            it.remove();
            if (seconds < 0 || b.getState() instanceof Container || b.getType() == Material.TNT) continue;
            taken.add(b.getState());
        }
        if (taken.isEmpty()) return;
        // top blocks first so torches and plants are not left floating, then remove without physics
        taken.sort(Comparator.comparingInt(BlockState::getY).reversed());
        for (BlockState s : taken) s.getBlock().setType(Material.AIR, false);
        pending.addAll(taken);
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> restore(taken), 20L * seconds);
    }

    private void restore(List<BlockState> states) {
        // bottom first, so blocks that need support have it
        List<BlockState> order = new ArrayList<>(states);
        order.sort(Comparator.comparingInt(BlockState::getY));
        for (BlockState s : order) {
            if (!pending.remove(s)) continue;
            Material now = s.getBlock().getType();
            if (now.isAir() || now == Material.WATER || now == Material.LAVA || now == Material.FIRE) s.update(true, false);
        }
    }

    /** On shutdown: put back everything still waiting. */
    void restoreNow() { restore(new ArrayList<>(pending)); }

    int pendingCount() { return pending.size(); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent e) {
        if (e.getTo() == null || ProtectListener.chunk(e.getFrom()).equals(ProtectListener.chunk(e.getTo()))) return;
        if (book.landAt(ProtectListener.chunk(e.getFrom())).isPresent() && wild(e.getTo().getBlock()))
            plugin.shopCommands.tip(e.getPlayer(), "wilderness", TIP);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
            if (p.isOnline() && wild(p.getLocation().getBlock())) plugin.shopCommands.tip(p, "wilderness", TIP);
        }, 100L);
    }
}
