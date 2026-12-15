package dev.abex.gov.bukkit;

import dev.abex.gov.core.*;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Container;
import org.bukkit.block.Jukebox;
import org.bukkit.block.Lectern;
import org.bukkit.block.data.Directional;
import org.bukkit.entity.*;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.hanging.HangingBreakByEntityEvent;
import org.bukkit.event.player.*;

import java.util.List;
import java.util.UUID;

final class ProtectListener implements Listener {
    private final LandBook book;
    private final ElectionService gov;
    private final NativeLands lands;
    private final GovPlugin plugin;

    ProtectListener(LandBook book, ElectionService gov, NativeLands lands, GovPlugin plugin) {
        this.book = book;
        this.gov = gov;
        this.lands = lands;
        this.plugin = plugin;
    }

    static ChunkPos chunk(Location location) {
        return new ChunkPos(location.getWorld().getName(), location.getBlockX() >> 4, location.getBlockZ() >> 4);
    }

    private static boolean crop(Block block) {
        String type = block.getType().name();
        return block.getBlockData() instanceof org.bukkit.block.data.Ageable || type.equals("FARMLAND")
                || type.equals("MELON") || type.equals("PUMPKIN") || type.equals("HAY_BLOCK");
    }

    private boolean denied(Player player, Location location, Perm perm) { return denied(player, location, perm, false); }

    private boolean denied(Player player, Location location, Perm perm, boolean animal) {
        if (plugin.bypass.contains(player.getUniqueId())) return false;
        ChunkPos pos = chunk(location);
        if (book.can(player.getUniqueId(), pos, perm)) return false;
        // farm lots (Towny plot type): every city member may plant, harvest and breed there
        if (perm == Perm.BUILD && book.lotType(pos).equals("farm")
                && book.landAt(pos).map(l -> l.members.containsKey(player.getUniqueId())).orElse(false)
                && (animal || crop(location.getBlock()))) return false;
        // war (rules from UnitedWar): enemies may build and break in a city they are at war with, never its containers
        if (perm == Perm.BUILD && plugin.warCommands != null && plugin.warCommands.wars.warBuild(player.getUniqueId(), pos)
                && !(location.getBlock().getState() instanceof Container)) return false;
        book.landAt(pos).ifPresent(l -> player.sendActionBar(Component.text("This is " + l.name + "'s city")));
        return true;
    }

    private boolean claimed(Block block) { return book.landAt(chunk(block.getLocation())).isPresent(); }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        if (denied(e.getPlayer(), e.getBlock().getLocation(), Perm.BUILD)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        if (denied(e.getPlayer(), e.getBlock().getLocation(), Perm.BUILD)) e.setCancelled(true);
        if (e.getBlock().getBlockData() instanceof org.bukkit.block.data.type.Chest chest
                && chest.getType() != org.bukkit.block.data.type.Chest.Type.SINGLE) {
            BlockFace facing = chest.getFacing();
            BlockFace right = switch (facing) {
                case NORTH -> BlockFace.EAST;
                case EAST -> BlockFace.SOUTH;
                case SOUTH -> BlockFace.WEST;
                case WEST -> BlockFace.NORTH;
                default -> throw new IllegalStateException("Non-horizontal chest");
            };
            Block other = e.getBlock().getRelative(chest.getType() == org.bukkit.block.data.type.Chest.Type.LEFT
                    ? right : right.getOppositeFace());
            if (denied(e.getPlayer(), other.getLocation(), Perm.BUILD)) e.setCancelled(true);
        }
        if (e instanceof BlockMultiPlaceEvent multi) {
            for (var state : multi.getReplacedBlockStates()) {
                if (denied(e.getPlayer(), state.getLocation(), Perm.BUILD)) e.setCancelled(true);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEmpty(PlayerBucketEmptyEvent e) {
        if (denied(e.getPlayer(), e.getBlock().getLocation(), Perm.BUILD)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onFill(PlayerBucketFillEvent e) {
        if (denied(e.getPlayer(), e.getBlock().getLocation(), Perm.BUILD)) e.setCancelled(true);
    }

    // Interactions can start cancelled when vanilla has no action; still deny both item and block use.
    @EventHandler(priority = EventPriority.HIGH)
    public void onInteract(PlayerInteractEvent e) {
        Block block = e.getClickedBlock();
        if (block == null) return;
        String type = block.getType().name();
        Perm perm = null;
        if (e.getAction() == Action.RIGHT_CLICK_BLOCK) {
            var state = block.getState();
            if (state instanceof Container || state instanceof Lectern || state instanceof Jukebox) perm = Perm.CONTAINERS;
            else if (type.endsWith("_DOOR") || type.endsWith("_TRAPDOOR") || type.endsWith("_FENCE_GATE")
                    || type.endsWith("_BUTTON") || type.equals("LEVER") || type.endsWith("_BED")) perm = Perm.INTERACT;
            // repeaters, comparators, note blocks, signs, cake, cauldrons...: changing them is building
            else if (block.getType().isInteractable()) perm = Perm.BUILD;
        } else if (e.getAction() == Action.PHYSICAL) {
            if (type.endsWith("_PRESSURE_PLATE") || type.equals("TRIPWIRE")) perm = Perm.INTERACT;
            else if (type.equals("FARMLAND") || type.equals("TURTLE_EGG")) perm = Perm.BUILD;
        }
        if (perm == Perm.CONTAINERS && plugin.depotCommands != null
                && plugin.depotCommands.member(plugin.depotCommands.at(block), e.getPlayer().getUniqueId())) return;
        if (perm != null && denied(e.getPlayer(), block.getLocation(), perm)) e.setCancelled(true);
    }

    private static boolean storageVehicle(Entity entity) {
        return !(entity instanceof LivingEntity) && entity instanceof Vehicle && entity instanceof org.bukkit.inventory.InventoryHolder;
    }

    private static boolean protectedEntity(Entity entity) {
        return entity instanceof ItemFrame || entity instanceof ArmorStand || entity instanceof Animals;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityInteract(PlayerInteractEntityEvent e) {
        if ((storageVehicle(e.getRightClicked()) || protectedEntity(e.getRightClicked()))
                && denied(e.getPlayer(), e.getRightClicked().getLocation(), storageVehicle(e.getRightClicked()) ? Perm.CONTAINERS : Perm.BUILD,
                    e.getRightClicked() instanceof Animals)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityInteractAt(PlayerInteractAtEntityEvent e) {
        if ((storageVehicle(e.getRightClicked()) || protectedEntity(e.getRightClicked()))
                && denied(e.getPlayer(), e.getRightClicked().getLocation(), storageVehicle(e.getRightClicked()) ? Perm.CONTAINERS : Perm.BUILD)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInventoryOpen(org.bukkit.event.inventory.InventoryOpenEvent e) {
        if (e.getPlayer() instanceof Player player && e.getInventory().getHolder() instanceof Entity entity
                && (storageVehicle(entity) || protectedEntity(entity))
                && denied(player, entity.getLocation(), storageVehicle(entity) ? Perm.CONTAINERS : Perm.BUILD)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onArmorStand(PlayerArmorStandManipulateEvent e) {
        if (denied(e.getPlayer(), e.getRightClicked().getLocation(), Perm.BUILD)) e.setCancelled(true);
    }

    private static Player player(Entity entity) {
        if (entity instanceof Player player) return player;
        if (entity instanceof Projectile projectile && projectile.getShooter() instanceof Player player) return player;
        return null;
    }

    private static Location sourceLocation(Entity source) {
        if (source instanceof Projectile projectile) {
            if (projectile.getShooter() instanceof org.bukkit.projectiles.BlockProjectileSource block)
                return block.getBlock().getLocation();
            if (projectile.getShooter() instanceof Entity shooter) return shooter.getLocation();
        }
        return source == null ? null : source.getLocation();
    }

    private boolean environmentalDamage(Entity target, Entity source, boolean explosion) {
        ChunkPos at = chunk(target.getLocation());
        if (book.landAt(at).isEmpty()) return false;
        if (explosion && !book.can(at, "explosions")) return true;
        Location origin = sourceLocation(source);
        return origin == null || !book.sameClaim(chunk(origin), at);
    }

    private static boolean explosive(Entity source) {
        return source instanceof TNTPrimed || source instanceof Explosive
                || source instanceof EnderCrystal || source instanceof org.bukkit.entity.minecart.ExplosiveMinecart;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onExplosionDamage(EntityDamageEvent e) {
        if (!(protectedEntity(e.getEntity()) || storageVehicle(e.getEntity()))) return;
        if (e.getCause() != EntityDamageEvent.DamageCause.BLOCK_EXPLOSION
                && e.getCause() != EntityDamageEvent.DamageCause.ENTITY_EXPLOSION) return;
        ChunkPos at = chunk(e.getEntity().getLocation());
        if (book.landAt(at).isEmpty()) return;
        if (!book.can(at, "explosions")) e.setCancelled(true);
        else if (!(e instanceof EntityDamageByEntityEvent)) {
            Location origin = e.getDamageSource().getDamageLocation();
            if (origin == null || !book.sameClaim(chunk(origin), at)) e.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent e) {
        Player player = player(e.getDamager());
        if (player == null && (protectedEntity(e.getEntity()) || storageVehicle(e.getEntity()))
                && environmentalDamage(e.getEntity(), e.getDamager(),
                    e.getCause() == EntityDamageEvent.DamageCause.BLOCK_EXPLOSION
                    || e.getCause() == EntityDamageEvent.DamageCause.ENTITY_EXPLOSION)) e.setCancelled(true);
        if (player != null && e.getEntity() instanceof Player target
                && !plugin.bypass.contains(player.getUniqueId())
                && !(plugin.warCommands != null && plugin.warCommands.wars.pvp(player.getUniqueId(), target.getUniqueId(), chunk(player.getLocation()), chunk(target.getLocation())))
                && !plugin.realms.pvp(player.getUniqueId(), target.getUniqueId(), chunk(player.getLocation()), chunk(target.getLocation()),
                    book.can(chunk(target.getLocation()), "pvp") && book.can(chunk(player.getLocation()), "pvp"), System.currentTimeMillis()))
            e.setCancelled(true);
        if (player != null && !(e.getEntity() instanceof Monster) && !(e.getEntity() instanceof Player)
                && denied(player, e.getEntity().getLocation(), Perm.BUILD, e.getEntity() instanceof Animals)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onHanging(HangingBreakByEntityEvent e) {
        Player player = player(e.getRemover());
        if (player == null && environmentalDamage(e.getEntity(), e.getRemover(),
                e.getCause() == org.bukkit.event.hanging.HangingBreakEvent.RemoveCause.EXPLOSION)) e.setCancelled(true);
        if (player != null && denied(player, e.getEntity().getLocation(), Perm.BUILD)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onHangingExplosion(org.bukkit.event.hanging.HangingBreakEvent e) {
        if (e.getCause() != org.bukkit.event.hanging.HangingBreakEvent.RemoveCause.EXPLOSION) return;
        Entity source = e instanceof HangingBreakByEntityEvent byEntity ? byEntity.getRemover() : null;
        if (environmentalDamage(e.getEntity(), source, true)) e.setCancelled(true);
    }

    /** Armor stands, boats, minecarts, end crystals. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityPlace(EntityPlaceEvent e) {
        if (e.getPlayer() != null && denied(e.getPlayer(), e.getEntity().getLocation(), Perm.BUILD)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onVehicleBreak(org.bukkit.event.vehicle.VehicleDestroyEvent e) {
        Player player = e.getAttacker() == null ? null : player(e.getAttacker());
        if (player == null && storageVehicle(e.getVehicle())
                && environmentalDamage(e.getVehicle(), e.getAttacker(), explosive(e.getAttacker()))) e.setCancelled(true);
        if (player != null && (denied(player, e.getVehicle().getLocation(), Perm.BUILD)
                || (storageVehicle(e.getVehicle()) && denied(player, e.getVehicle().getLocation(), Perm.CONTAINERS)))) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onFertilize(BlockFertilizeEvent e) {
        if (e.getPlayer() != null && denied(e.getPlayer(), e.getBlock().getLocation(), Perm.BUILD)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent e) {
        if (blueprints == null) return;
        var origin = e.getLocation();
        long now = System.currentTimeMillis();
        int before = e.blockList().size();
        // Blocks the flag does not allow, in a war zone with a blueprint against it: nearest first, each defending city has one shared budget
        // (the window), so stacked TNT in any order can not beat the tier. Everything else the flag does not allow stays out of the blast.
        java.util.Map<String, Integer> room = new java.util.HashMap<>();
        java.util.List<org.bukkit.block.Block> keep = new java.util.ArrayList<>(), contested = new java.util.ArrayList<>();
        for (var b : e.blockList()) {
            ChunkPos c = chunk(b.getLocation());
            if (book.can(c, "explosions")) keep.add(b);
            else if (blueprints.blastCap(c) > 0 && !(b.getState() instanceof org.bukkit.block.Container)) contested.add(b);
        }
        contested.sort(java.util.Comparator.comparingDouble(b -> b.getLocation().distanceSquared(origin)));
        java.util.Map<String, Integer> used = new java.util.HashMap<>();
        java.util.Map<String, ChunkPos> zones = new java.util.HashMap<>();
        for (var b : contested) {
            ChunkPos c = chunk(b.getLocation());
            String z = blueprints.zoneKey(c);
            if (z == null) continue;
            int left = room.computeIfAbsent(z, k -> blueprints.allowance(c, now));
            if (left <= 0) continue;
            room.put(z, left - 1);
            used.merge(z, 1, Integer::sum);
            zones.putIfAbsent(z, c);
            keep.add(b);
        }
        e.blockList().retainAll(keep);
        if (!contested.isEmpty()) {
            plugin.getLogger().info("[blast] " + e.getEntityType() + " list " + before + " -> " + e.blockList().size() + ", war-zone blocks " + contested.size()
                    + " -> " + used.values().stream().mapToInt(Integer::intValue).sum() + " " + used);
            // The cap is shared by every explosion in the same war zone within the window (stacked TNT), and the blocks drop nothing:
            // the war-end restore puts them back, so a drop would be a copy.
            for (var en : used.entrySet()) blueprints.spend(zones.get(en.getKey()), en.getValue(), now);
            e.setYield(0f);
        }
    }

    /** Siege blueprints (set by GovPlugin); null = off. */
    dev.abex.gov.core.Blueprints blueprints;

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent e) { e.blockList().removeIf(this::claimed); }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onSpread(BlockSpreadEvent e) {
        String source = e.getSource().getType().name();
        if ((source.equals("FIRE") || source.equals("SOUL_FIRE")) && !book.can(chunk(e.getBlock().getLocation()), "fire")) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBurn(BlockBurnEvent e) { if (!book.can(chunk(e.getBlock().getLocation()), "fire")) e.setCancelled(true); }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onIgnite(BlockIgniteEvent e) {
        if (e.getPlayer() != null && plugin.bypass.contains(e.getPlayer().getUniqueId())) return;
        if (!book.can(chunk(e.getBlock().getLocation()), "fire")) e.setCancelled(true);
        else if (e.getPlayer() != null && denied(e.getPlayer(), e.getBlock().getLocation(), Perm.BUILD)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onMonsterSpawn(CreatureSpawnEvent e) {
        if (e.getEntity() instanceof Monster
                && (e.getSpawnReason() == CreatureSpawnEvent.SpawnReason.NATURAL || e.getSpawnReason() == CreatureSpawnEvent.SpawnReason.SPAWNER
                    || e.getSpawnReason() == CreatureSpawnEvent.SpawnReason.TRIAL_SPAWNER)
                && !book.can(chunk(e.getLocation()), "monsters")) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEnderman(EntityChangeBlockEvent e) {
        if (e.getEntity() instanceof Enderman && claimed(e.getBlock())) e.setCancelled(true);
    }

    private boolean crosses(Block piston, List<Block> blocks, BlockFace direction) {
        ChunkPos origin = chunk(piston.getLocation());
        for (Block block : blocks) {
            if (!book.sameClaim(origin, chunk(block.getLocation()))
                    || !book.sameClaim(origin, chunk(block.getRelative(direction).getLocation()))) return true;
        }
        return false;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onExtend(BlockPistonExtendEvent e) {
        if (crosses(e.getBlock(), e.getBlocks(), e.getDirection())
                || !book.sameClaim(chunk(e.getBlock().getLocation()), chunk(e.getBlock().getRelative(e.getDirection()).getLocation()))) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onRetract(BlockPistonRetractEvent e) {
        // Read the piston facing: retraction moves blocks back toward its base.
        BlockFace direction = ((Directional) e.getBlock().getBlockData()).getFacing().getOppositeFace();
        if (crosses(e.getBlock(), e.getBlocks(), direction)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDispense(BlockDispenseEvent e) {
        if (e.getBlock().getType() != org.bukkit.Material.DISPENSER) return;
        Block target = e.getBlock().getRelative(((Directional) e.getBlock().getBlockData()).getFacing());
        if (claimed(target) && !book.sameClaim(chunk(e.getBlock().getLocation()), chunk(target.getLocation()))) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onFlow(BlockFromToEvent e) {
        if (claimed(e.getToBlock()) && !book.sameClaim(chunk(e.getBlock().getLocation()), chunk(e.getToBlock().getLocation()))) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent e) {
        if (e.getTo() == null) return;
        ChunkPos from = chunk(e.getFrom()), to = chunk(e.getTo());
        if (from.equals(to)) return;
        String offer = lotNote(to);
        if (book.sameClaim(from, to) && offer.equals(lotNote(from))) return;
        Land land = book.landAt(to).orElse(null);
        String message = "Wilderness";
        if (land != null) {
            UUID plot = land.plots.get(to.key());
            Estate estate = book.estateAt(to).orElse(null);
            message = estate != null ? estate.name + " (" + land.name + ")"
                    : plot == null ? land.name : lands.name(plot) + "'s lot";
            Realm realm = plugin.realms.ofCity(land.name).orElse(null);
            if (realm != null) message = land.name + " (" + realm.name + ")" + (estate == null ? "" : " — " + estate.name);
            message += offer;
            if (land.ruinedAt > 0) { message = "Ruins of " + land.name; plugin.shopCommands.tip(e.getPlayer(), "ruins", GovPlugin.TIP_RUINS); }
            if (!offer.isEmpty()) plugin.shopCommands.tip(e.getPlayer(), "lots", GovCommand.TIP_LOTS);
        }
        e.getPlayer().sendActionBar(Component.text(message));
    }

    /** " — for sale 100.00" / " — arena" etc. for the action bar, or "". */
    private String lotNote(ChunkPos chunk) {
        Land land = book.landAt(chunk).orElse(null);
        Lot lot = land == null ? null : land.lots.get(chunk.key());
        if (lot == null) return "";
        String out = lot.type.equals("default") ? "" : " — " + lot.type;
        if (lot.price >= 0) out += " — for sale " + Lots.money(lot.price) + " (/c lot)";
        else if (lot.rent > 0 && !lot.rented) out += " — for rent " + Lots.money(lot.rent) + "/day (/c lot)";
        return out;
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        long now = System.currentTimeMillis();
        for (String land : book.landsOf(e.getPlayer().getUniqueId())) gov.observe(land, e.getPlayer().getUniqueId(), now);
    }
}
