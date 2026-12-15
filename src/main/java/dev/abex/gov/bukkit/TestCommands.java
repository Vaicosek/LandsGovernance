package dev.abex.gov.bukkit;

import dev.abex.gov.core.EconomyPort;
import net.kyori.adventure.text.Component;
import org.bukkit.*;
import org.bukkit.block.*;
import org.bukkit.block.sign.Side;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.block.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.*;
import java.util.*;

/** Explicitly enabled test-server bridge for clients whose use/look packets are lost. */
final class TestCommands implements Listener {
    private final GovPlugin plugin;
    private final EconomyPort economy;
    private final Map<UUID, Location> look = new HashMap<>();
    TestCommands(GovPlugin plugin, EconomyPort economy) { this.plugin = plugin; this.economy = economy; }
    boolean enabled() { return plugin.getConfig().getBoolean("test.click-command", false); }
    static boolean allowed(CommandSender sender) { return sender instanceof ConsoleCommandSender || sender instanceof Player && sender.isOp(); }
    Block target(Player player) {
        Location at = enabled() ? look.get(player.getUniqueId()) : null;
        return at == null ? player.getTargetBlockExact(5) : at.getBlock();
    }
    @EventHandler public void quit(PlayerQuitEvent event) { look.remove(event.getPlayer().getUniqueId()); }
    record Request(String action, String player, int x, int y, int z, boolean sneak, boolean left, String text) {}
    static Request parse(String[] args) {
        if (args.length < 3) throw new IllegalArgumentException("Usage: /c test <click|sign|inv|look|as|break> <player> ...");
        String action = args[1].toLowerCase(Locale.ROOT);
        if (action.equals("inv") && args.length == 3) return new Request(action,args[2],0,0,0,false,false,"");
        if (action.equals("as") && args.length >= 4) return new Request(action,args[2],0,0,0,false,false,String.join(" ",Arrays.copyOfRange(args,3,args.length)).replaceFirst("^/", ""));
        if (action.equals("look") && args.length == 4 && args[3].equalsIgnoreCase("off")) return new Request(action,args[2],0,0,0,false,false,"off");
        if (!Set.of("click","sign","look","break").contains(action) || args.length < 6) throw new IllegalArgumentException("Invalid test command arguments.");
        int x, y, z;
        try { x=Integer.parseInt(args[3]); y=Integer.parseInt(args[4]); z=Integer.parseInt(args[5]); }
        catch (NumberFormatException ex) { throw new IllegalArgumentException("Coordinates must be integers."); }
        boolean sneak=false, left=false;
        String text="";
        if (action.equals("click")) {
            for (int i=6;i<args.length;i++) {
                if (args[i].equalsIgnoreCase("sneak") && !sneak) sneak=true;
                else if (args[i].equalsIgnoreCase("left") && !left) left=true;
                else throw new IllegalArgumentException("Click accepts [sneak] [left] once each.");
            }
        } else if (action.equals("sign")) {
            text=String.join(" ",Arrays.copyOfRange(args,6,args.length));
            if (text.split("\\|",-1).length != 4) throw new IllegalArgumentException("Sign needs four lines separated by |.");
        } else if (args.length != 6) throw new IllegalArgumentException("Look needs x y z or off.");
        return new Request(action,args[2],x,y,z,sneak,left,text);
    }
    void log(String text) { plugin.getServer().getConsoleSender().sendMessage("[V Cities test] " + text.replace('\n',' ').replace('\r',' ')); }
    boolean command(CommandSender sender, String[] args) {
        if (!enabled()) { Msg.send(sender,"Unknown command. Try /c"); return true; }
        log(sender.getName()+": /c "+String.join(" ",args));
        if (!allowed(sender)) { Msg.send(sender,"Console or op only."); return true; }
        try {
            if (args.length > 1 && args[1].equalsIgnoreCase("config")) {
                if (args.length != 3 && args.length != 4) throw new IllegalArgumentException("Usage: /c test config hoppers.disabled [true|false]");
                if (!args[2].equals("hoppers.disabled")) throw new IllegalArgumentException("Only hoppers.disabled may be changed.");
                if (args.length == 4) {
                    if (!args[3].equalsIgnoreCase("true") && !args[3].equalsIgnoreCase("false"))
                        throw new IllegalArgumentException("Value must be true or false.");
                    plugin.getConfig().set("hoppers.disabled",Boolean.parseBoolean(args[3]));
                }
                boolean now=plugin.getConfig().getBoolean("hoppers.disabled",true);
                Msg.send(sender,"hoppers.disabled="+now);
                log("config hoppers.disabled="+now);
                return true;
            }
            if (args.length > 1 && args[1].equalsIgnoreCase("occupation")) {
                // /c test occupation tick | age <city> <hours>: run the daily occupation tax now, or make an occupation older
                var wars = plugin.warCommands.wars;
                if (args.length >= 3 && args[2].equalsIgnoreCase("tick")) { plugin.data().occupationDay = -1; wars.occupationTick(System.currentTimeMillis()); plugin.save(); Msg.send(sender, Msg.info("Occupation tax ran.")); return true; }
                if (args.length >= 5 && args[2].equalsIgnoreCase("age")) {
                    var land = plugin.book().land(args[3]).orElseThrow(() -> new IllegalArgumentException("No city " + args[3]));
                    land.occupiedAt -= (long) (Double.parseDouble(args[4]) * 3_600_000L);
                    plugin.data().warCooldown.remove("revolt|" + land.name.toLowerCase(Locale.ROOT));
                    plugin.save(); Msg.send(sender, Msg.info(land.name + " has been occupied since " + land.occupiedAt)); return true;
                }
                throw new IllegalArgumentException("Usage: /c test occupation tick | age <city> <hours>");
            }
            if (args.length >= 3 && args[1].equalsIgnoreCase("wildage")) {
                // /c test wildage <hours>: make every wilderness tag that much older
                long shift = (long) (Double.parseDouble(args[2]) * 3_600_000L);
                plugin.data().wildTags.replaceAll((k, v) -> { int i = v.indexOf('|'); return v.substring(0, i + 1) + (Long.parseLong(v.substring(i + 1)) - shift); });
                plugin.save(); Msg.send(sender, Msg.info("Wilderness tags aged.")); return true;
            }
            if (args.length == 4 && args[1].equalsIgnoreCase("boat")) {
                // /c test boat <player> reset|clear: forget the player's boat cooldown, or remove the boats within 12 blocks
                Player who = plugin.getServer().getPlayerExact(args[2]);
                if (who == null) throw new IllegalArgumentException("Player must be online: " + args[2]);
                if (args[3].equalsIgnoreCase("reset")) plugin.buildingCommands.boatLast.remove(who.getUniqueId());
                else if (args[3].equalsIgnoreCase("hourly")) plugin.buildingCommands.harborBoats.clear();
                else who.getNearbyEntities(12, 12, 12).stream().filter(e -> e instanceof org.bukkit.entity.Boat || e instanceof org.bukkit.entity.ChestBoat).forEach(org.bukkit.entity.Entity::remove);
                Msg.send(sender, Msg.info("Boats " + args[3])); return true;
            }
            if (args.length >= 4 && args[1].equalsIgnoreCase("lastseen")) {
                // /c test lastseen <player> <hoursAgo|off>: fake the owner's last seen time for the wilderness rules
                var op = plugin.getServer().getOfflinePlayer(args[2]);
                if (args[3].equalsIgnoreCase("off")) plugin.wilderness.seenOverride.remove(op.getUniqueId());
                else plugin.wilderness.seenOverride.put(op.getUniqueId(), System.currentTimeMillis() - (long) (Double.parseDouble(args[3]) * 3_600_000L));
                Msg.send(sender, Msg.info("Last seen set.")); return true;
            }
            if (args.length >= 4 && args[1].equalsIgnoreCase("warscore")) {
                // /c test warscore <city> <points>: set the points of that city's side
                var w = plugin.warCommands.wars.ofCity(args[2]).orElseThrow(() -> new IllegalArgumentException(args[2] + " is not in a war"));
                int v = (int) Double.parseDouble(args[3]);
                if (w.attacker.equalsIgnoreCase(args[2])) w.attackerScore = v; else w.defenderScore = v;
                plugin.save(); Msg.send(sender, Msg.info("Score set.")); return true;
            }
            if (args.length == 3 && args[1].equalsIgnoreCase("harbor")) {
                // /c test harbor <player>: a working harbor in the player's city with the boat spot where the player stands (water below)
                Player who = plugin.getServer().getPlayerExact(args[2]);
                if (who == null) throw new IllegalArgumentException("Player must be online: " + args[2]);
                var city = plugin.book().landsOf(who.getUniqueId()).stream().findFirst().flatMap(n -> plugin.book().land(n)).orElseThrow(() -> new IllegalArgumentException("No city"));
                var bs = plugin.warCommands.buildings;
                String typeId = bs.rules.types.entrySet().stream().filter(e -> e.getValue().needsWater).map(Map.Entry::getKey).findFirst().orElseThrow(() -> new IllegalArgumentException("No harbor type"));
                Location l = who.getLocation();
                l.getBlock().setType(Material.WATER, false);
                var b = new dev.abex.gov.core.Building();
                b.id = "T" + System.nanoTime(); b.type = typeId; b.world = l.getWorld().getName(); b.owner = who.getUniqueId(); b.created = System.currentTimeMillis();
                b.minX = l.getBlockX() - 3; b.maxX = l.getBlockX() + 3; b.minY = l.getBlockY() - 2; b.maxY = l.getBlockY() + 3; b.minZ = l.getBlockZ() - 3; b.maxZ = l.getBlockZ() + 3;
                b.spawn = new int[]{l.getBlockX(), l.getBlockY(), l.getBlockZ()};
                city.buildings.add(b); plugin.save();
                Msg.send(sender, Msg.info("Harbor added to " + city.name)); return true;
            }
            if (args.length > 1 && args[1].equalsIgnoreCase("day")) {
                plugin.features.testDay();
                plugin.saveSoon();
                Msg.send(sender,"Daily processor ran once.");
                log("day ran");
                return true;
            }
            if (args.length == 7 && args[1].equalsIgnoreCase("place")) {
                Player who=plugin.getServer().getPlayerExact(args[2]);
                if (who == null) throw new IllegalArgumentException("Player must be online: "+args[2]);
                org.bukkit.Material item=org.bukkit.Material.matchMaterial(args[6]);
                if (item == null || !item.isBlock()) throw new IllegalArgumentException("Not a block: "+args[6]);
                org.bukkit.block.Block target=who.getWorld().getBlockAt(Integer.parseInt(args[3]),Integer.parseInt(args[4]),Integer.parseInt(args[5]));
                ItemStack stack=new ItemStack(item);
                org.bukkit.block.BlockState before=target.getState();
                target.setType(item,false);
                org.bukkit.event.block.BlockPlaceEvent place=new org.bukkit.event.block.BlockPlaceEvent(target,before,target.getRelative(org.bukkit.block.BlockFace.DOWN),stack,who,true,org.bukkit.inventory.EquipmentSlot.HAND);
                plugin.getServer().getPluginManager().callEvent(place);
                boolean ok=!place.isCancelled() && place.canBuild();
                if (!ok) before.update(true,false);
                log(who.getName()+" place="+args[3]+","+args[4]+","+args[5]+" "+item+" placed="+ok);
                return true;
            }
            Request r=parse(args);
            Player p=plugin.getServer().getPlayerExact(r.player());
            if (p == null) throw new IllegalArgumentException("Player must be online: "+r.player());
            switch (r.action()) {
                case "as" -> {
                    // Paper may run the player's command after dispatchCommand returns, and replies such as the
                    // web link come a few ticks later, so the echo stays on for 5 s instead of the call only.
                    java.util.function.Consumer<String> echo=text -> log("to "+p.getName()+": "+text);
                    Msg.testPlayer=p.getUniqueId(); Msg.testEcho=echo;
                    plugin.getServer().dispatchCommand(p,r.text());
                    plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
                        if (Msg.testEcho==echo) { Msg.testPlayer=null; Msg.testEcho=null; }
                    }, 100L);
                }
                case "inv" -> {
                    ItemStack hand=p.getInventory().getItemInMainHand();
                    log(p.getName()+" main-hand="+hand.getType()+" count="+hand.getAmount());
                    log(p.getName()+" inventory="+counts(p.getInventory()));
                    log(p.getName()+" balance="+(economy == null ? "unavailable" : economy.balance(p.getUniqueId())));
                    Inventory top=p.getOpenInventory().getTopInventory();
                    if (top.getType() != org.bukkit.event.inventory.InventoryType.CRAFTING && top.getType() != org.bukkit.event.inventory.InventoryType.CREATIVE)
                        log(p.getName()+" open="+top.getType()+" size="+top.getSize()+" counts="+counts(top));
                }
                case "look" -> {
                    if (r.text().equals("off")) look.remove(p.getUniqueId());
                    else look.put(p.getUniqueId(),block(p,r).getLocation());
                    log(p.getName()+" look="+(r.text().equals("off") ? "off" : r.x()+","+r.y()+","+r.z()));
                }
                case "break" -> log(p.getName()+" break="+ShopCommands.key(block(p,r).getLocation())+" broken="+p.breakBlock(block(p,r)));
                case "click" -> click(p,block(p,r),r.sneak(),r.left());
                case "sign" -> sign(p,block(p,r),r.text().split("\\|",-1));
                default -> throw new IllegalArgumentException("Unknown test command.");
            }
        } catch (IllegalArgumentException ex) { log("error: "+ex.getMessage()); Msg.send(sender,ex.getMessage()); }
        return true;
    }
    private Block block(Player p, Request r) {
        if (r.y()<p.getWorld().getMinHeight() || r.y()>=p.getWorld().getMaxHeight()) throw new IllegalArgumentException("Y is outside the world.");
        return p.getWorld().getBlockAt(r.x(),r.y(),r.z());
    }
    static Map<String,Integer> counts(Inventory inv) {
        Map<String,Integer> result=new TreeMap<>();
        for (ItemStack item:inv.getContents()) if(item!=null && !item.getType().isAir()) result.merge(item.getType().name(),item.getAmount(),Integer::sum);
        return result;
    }
    static BlockFace face(Player p, Block block) {
        var delta=p.getEyeLocation().toVector().subtract(block.getLocation().toVector().add(new org.bukkit.util.Vector(.5,.5,.5)));
        double x=delta.getX(), y=delta.getY(), z=delta.getZ();
        if (Math.abs(y)>=Math.abs(x) && Math.abs(y)>=Math.abs(z)) return y>=0 ? BlockFace.UP : BlockFace.DOWN;
        if (Math.abs(x)>=Math.abs(z)) return x>=0 ? BlockFace.EAST : BlockFace.WEST;
        return z>=0 ? BlockFace.SOUTH : BlockFace.NORTH;
    }
    PlayerInteractEvent click(Player p, Block block, boolean sneak, boolean left) {
        boolean previous=p.isSneaking();
        try {
            if(sneak) p.setSneaking(true);
            var event=new PlayerInteractEvent(p,left ? Action.LEFT_CLICK_BLOCK : Action.RIGHT_CLICK_BLOCK,p.getInventory().getItemInMainHand(),block,face(p,block),EquipmentSlot.HAND);
            plugin.getServer().getPluginManager().callEvent(event);
            if (!left && !event.isCancelled() && event.useInteractedBlock()!=Event.Result.DENY && block.getState() instanceof Container container)
                p.openInventory(container.getInventory());
            log(p.getName()+" click="+ShopCommands.key(block.getLocation())+" cancelled="+event.isCancelled());
            return event;
        } finally { p.setSneaking(previous); }
    }
    private void sign(Player p, Block block, String[] lines) {
        BlockState old=block.getState();
        block.setType(Material.OAK_SIGN,false);
        EquipmentSlot hand=p.getInventory().getItemInOffHand().getType().name().endsWith("_SIGN") ? EquipmentSlot.OFF_HAND : EquipmentSlot.HAND;
        ItemStack item=hand==EquipmentSlot.OFF_HAND ? p.getInventory().getItemInOffHand() : p.getInventory().getItemInMainHand();
        var place=new BlockPlaceEvent(block,old,block.getRelative(BlockFace.DOWN),item,p,true,hand);
        plugin.getServer().getPluginManager().callEvent(place);
        if(place.isCancelled() || !place.canBuild()) { old.update(true,false); log(p.getName()+" sign placement cancelled"); return; }
        var event=new SignChangeEvent(block,p,new ArrayList<>(Arrays.stream(lines).map(Component::text).toList()),Side.FRONT);
        plugin.getServer().getPluginManager().callEvent(event);
        if(!event.isCancelled() && block.getState() instanceof Sign sign) {
            for(int i=0;i<4;i++) sign.getSide(Side.FRONT).line(i,event.line(i));
            sign.update(true,false);
        }
        log(p.getName()+" sign="+ShopCommands.key(block.getLocation())+" cancelled="+event.isCancelled());
    }
}
