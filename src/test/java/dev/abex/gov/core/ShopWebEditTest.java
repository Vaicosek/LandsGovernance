package dev.abex.gov.bukkit;

import dev.abex.gov.core.*;
import org.bukkit.Material;
import org.bukkit.block.Sign;
import org.bukkit.block.sign.Side;
import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.Test;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class ShopWebEditTest {
    ShopSetupTest fixture;
    GovData data; GovPlugin plugin; ShopCommands commands;
    org.bukkit.World world; org.mockbukkit.mockbukkit.entity.PlayerMock stranger;
    @org.junit.jupiter.api.BeforeEach void setup() throws Exception {
        fixture = new ShopSetupTest(); fixture.setup();
        data=fixture.data; plugin=fixture.plugin; commands=fixture.commands;
        world=fixture.world; stranger=fixture.stranger;
        world.loadChunk(0, 0);
    }
    @org.junit.jupiter.api.AfterEach void cleanup() { fixture.cleanup(); }
    org.bukkit.block.Block chest(int x) { return fixture.chest(x); }
    void sign(org.bukkit.block.Block chest, String... lines) { fixture.sign(chest, lines); }
    Shop shop(org.bukkit.block.Block chest) { return fixture.shop(chest); }
    ShopEdits.Edit edit(Shop shop, String ownerId, long now) {
        return new ShopEdits.Edit(UUID.randomUUID().toString(), "cities", ownerId, shop.key, shop.item, 7, 21.5, -1, now + 60000);
    }
    ShopEdits.Edit named(Shop shop, long now, String name, String description) {
        return new ShopEdits.Edit(UUID.randomUUID().toString(), "cities", shop.owner.toString(), shop.key, shop.item, shop.qty, 21.5, -1, now + 60000, null, name, description);
    }
    @Test void nameAndDescriptionAreSetClearedValidatedAndLeftAloneWhenNull() throws Exception {
        var chest = chest(3); sign(chest, "[shop]", "2", "10:4", "");
        Shop shop = shop(chest); long now = System.currentTimeMillis();
        assertTrue(commands.applyWebEdit(named(shop, now, "  Iron   Corner ", "Cheap iron daily")).ok());
        assertEquals("Iron Corner", shop.name); assertEquals("Cheap iron daily", shop.description);
        assertTrue(commands.applyWebEdit(named(shop, now, null, null)).ok());
        assertEquals("Iron Corner", shop.name, "null leaves the name alone"); assertEquals("Cheap iron daily", shop.description);
        assertTrue(commands.applyWebEdit(named(shop, now, "", null)).ok());
        assertNull(shop.name, "empty string clears"); assertEquals("Cheap iron daily", shop.description);
        var bookField = GovPlugin.class.getDeclaredField("book"); bookField.setAccessible(true);
        var snap = ShopWeb.snapshot(new ShopService(data, (LandBook) bookField.get(plugin), null), shop.owner, "Owner", "cities", "tok", now, s -> 5, u -> "x");
        assertTrue(snap.body().contains("\"description\":\"Cheap iron daily\"") && snap.body().contains("\"name\":null"), snap.body());
    }
    @Test void badLabelsAreRefusedAndChangeNothingNotEvenTheNumbers() throws Exception {
        var chest = chest(3); sign(chest, "[shop]", "2", "10:4", "");
        Shop shop = shop(chest); long now = System.currentTimeMillis();
        for (String bad : new String[]{"a".repeat(33), "A&b", "A<b", "A" + (char) 167 + "b", "A" + (char) 10 + "b"}) {
            double buy = shop.buy;
            assertFalse(commands.applyWebEdit(named(shop, now, bad, null)).ok(), bad);
            assertNull(shop.name); assertEquals(buy, shop.buy, 1e-9, "numbers untouched");
        }
        assertFalse(commands.applyWebEdit(named(shop, now, null, "d".repeat(121))).ok());
        assertNull(shop.description);
        assertTrue(commands.applyWebEdit(named(shop, now, "a".repeat(32), "d".repeat(120))).ok(), "limits are inclusive");
    }
    @Test void appliesDataAndSignPersistsAndReplayCannotUndoNewerEdit() throws Exception {
        var chest = chest(3); sign(chest, "[shop]", "2", "10:4", "");
        Shop shop = shop(chest);
        long now = System.currentTimeMillis();
        var edit = edit(shop, shop.owner.toString(), now);
        var ack = ShopEdits.apply(data, "cities", edit, now, commands::applyWebEdit);
        assertTrue(ack.ok(), ack.reason());
        assertEquals(7, shop.qty); assertEquals(21.5, shop.buy); assertEquals(-1, shop.sell);
        Sign sign = (Sign) world.getBlockAt(3,65,10).getState();
        assertEquals(Component.text("7 diamond"), sign.getSide(Side.FRONT).line(1));
        assertEquals(Component.text("B 21.5 S -"), sign.getSide(Side.FRONT).line(2));
        assertTrue(plugin.saveForEdits());
        GovData loaded = new JsonStore(plugin.getDataFolder().toPath().resolve("data.json")).load();
        assertEquals(7, loaded.shops.get(shop.key).qty);
        assertEquals(ack, loaded.shopEditReceipts.get(edit.edit_id()).ack());
        var newer = new ShopEdits.Edit(UUID.randomUUID().toString(), "cities", shop.owner.toString(), shop.key, shop.item, 4, 5, 2, now+60000);
        assertTrue(ShopEdits.apply(data,"cities",newer,now,commands::applyWebEdit).ok());
        assertEquals(ack, ShopEdits.apply(loaded,"cities",edit,now,e -> { fail("Replay called apply"); return null; }));
        ShopEdits.apply(data,"cities",edit,now,commands::applyWebEdit);
        assertEquals(4, shop.qty);
        assertEquals(Component.text("4 diamond"), ((Sign)world.getBlockAt(3,65,10).getState()).getSide(Side.FRONT).line(1));
    }
    @Test void editsAShopThatHasNoSign() {
        var chest = chest(3); sign(chest, "[shop]", "2", "10:4", "");
        Shop shop = shop(chest);
        world.getBlockAt(3,65,10).setType(Material.AIR); shop.sign = null;
        long now = System.currentTimeMillis();
        var ack = ShopEdits.apply(data, "cities", edit(shop, shop.owner.toString(), now), now, commands::applyWebEdit);
        assertTrue(ack.ok(), ack.reason());
        assertEquals(7, shop.qty); assertEquals(21.5, shop.buy);
    }
    @Test void anEditForAnUnloadedShopIsQueuedAndTheSignFollowsWhenTheChunkLoads() throws Exception {
        var chest = chest(3); sign(chest, "[shop]", "2", "10:4", "");
        Shop shop = shop(chest);
        world.unloadChunk(0, 0);
        long now = System.currentTimeMillis();
        var ack = ShopEdits.apply(data, "cities", edit(shop, shop.owner.toString(), now), now, commands::applyWebEdit);
        assertTrue(ack.ok(), ack.reason());
        assertEquals(7, shop.qty); assertEquals(21.5, shop.buy); assertEquals(-1, shop.sell);
        assertTrue(shop.signStale, "the sign could not be rewritten yet");
        world.loadChunk(0, 0);
        commands.refreshStaleSigns();
        assertFalse(shop.signStale);
        Sign sign = (Sign) world.getBlockAt(3,65,10).getState();
        assertEquals(Component.text("7 diamond"), sign.getSide(Side.FRONT).line(1));
        assertEquals(Component.text("B 21.5 S -"), sign.getSide(Side.FRONT).line(2));
    }
    @Test void aQueuedEditWhoseSignWasBrokenMeanwhileJustClearsTheFlag() throws Exception {
        var chest = chest(3); sign(chest, "[shop]", "2", "10:4", "");
        Shop shop = shop(chest);
        world.unloadChunk(0, 0);
        long now = System.currentTimeMillis();
        assertTrue(ShopEdits.apply(data, "cities", edit(shop, shop.owner.toString(), now), now, commands::applyWebEdit).ok());
        world.loadChunk(0, 0);
        world.getBlockAt(3,65,10).setType(Material.AIR);
        commands.refreshStaleSigns();
        assertFalse(shop.signStale); assertEquals(7, shop.qty);
    }
    @Test void refusesWrongOwnerMissingShopSignExpiredAndBadValues() {
        var chest = chest(3); sign(chest,"[shop]","2","10:4",""); Shop shop=shop(chest);
        long now=System.currentTimeMillis();
        assertFalse(ShopEdits.apply(data,"cities",edit(shop,stranger.getUniqueId().toString(),now),now,commands::applyWebEdit).ok());
        var expired = new ShopEdits.Edit(UUID.randomUUID().toString(),"cities",shop.owner.toString(),shop.key, shop.item,3,5,2,now);
        assertFalse(ShopEdits.apply(data,"cities",expired,now,e -> { fail("Expired edit applied"); return null; }).ok());
        var invalid = new ShopEdits.Edit(UUID.randomUUID().toString(),"cities",shop.owner.toString(),shop.key, shop.item,65,5,2,now+60000);
        assertFalse(ShopEdits.apply(data,"cities",invalid,now,commands::applyWebEdit).ok());
        assertFalse(ShopEdits.apply(data,"other",edit(shop,shop.owner.toString(),now),now,commands::applyWebEdit).ok());
        world.getBlockAt(3,65,10).setType(Material.AIR);
        assertFalse(ShopEdits.apply(data,"cities",edit(shop,shop.owner.toString(),now),now,commands::applyWebEdit).ok());
        data.shops.remove(shop.key);
        assertFalse(ShopEdits.apply(data,"cities",edit(shop,shop.owner.toString(),now),now,commands::applyWebEdit).ok());
        assertEquals(2,shop.qty); assertEquals(10,shop.buy);
    }

    @Test void staleItemAndLegacyMissingItemCannotRepriceReplacement() {
        var chest = chest(3); sign(chest, "[shop]", "2", "10:4", "");
        Shop old = shop(chest); long now = System.currentTimeMillis();
        var stale = edit(old, old.owner.toString(), now);
        data.shops.remove(old.key);
        Shop replacement = new Shop(); replacement.key=old.key; replacement.owner=old.owner;
        replacement.item="oak_log"; replacement.qty=1; replacement.buy=2; replacement.sell=-1;
        data.shops.put(replacement.key,replacement);
        assertFalse(ShopEdits.apply(data,"cities",stale,now,commands::applyWebEdit).ok());
        var legacy = new ShopEdits.Edit(UUID.randomUUID().toString(),"cities",old.owner.toString(),old.key,null,7,21.5,-1,now+60000);
        assertFalse(ShopEdits.apply(data,"cities",legacy,now,commands::applyWebEdit).ok());
        assertFalse(commands.applyWebEdit(legacy).ok());
        assertEquals(2,replacement.buy); assertEquals(1,replacement.qty);
    }
    @Test void cityCreatorLosingTreasuryRightsCannotEdit() throws Exception {
        var field=GovPlugin.class.getDeclaredField("book"); field.setAccessible(true);
        var book=(LandBook)field.get(plugin);
        var id=fixture.owner.getUniqueId();
        assertTrue(book.create(id,"Market",new Spot("world",1,64,1,0,0),0).ok());
        var chest=chest(3); sign(chest,"[shop city]","2","10:4","");
        Shop shop=shop(chest); long now=System.currentTimeMillis();
        var pending=edit(shop,id.toString(),now);
        Land city=book.land("Market").orElseThrow();
        city.owner=stranger.getUniqueId(); city.members.remove(id);
        var ack=ShopEdits.apply(data,"cities",pending,now,commands::applyWebEdit);
        assertFalse(ack.ok()); assertTrue(ack.reason().contains("treasury rights"));
        assertEquals(4,shop.sell); assertEquals(2,shop.qty);
    }


    @Test void removeActionClosesTheShopLikeSlashShopRemoveAndReplayDoesNotActTwice() {
        var chest = chest(3); sign(chest, "[shop]", "2", "10:4", "");
        Shop shop = shop(chest);
        long now = System.currentTimeMillis();
        var wrong = new ShopEdits.Edit(UUID.randomUUID().toString(), "cities", stranger.getUniqueId().toString(), shop.key, shop.item, 1, -1, -1, now + 60000, "remove");
        assertFalse(ShopEdits.apply(data, "cities", wrong, now, commands::applyWebEdit).ok(), "foreign owner refused");
        assertNotNull(data.shops.get(shop.key));
        var remove = new ShopEdits.Edit(UUID.randomUUID().toString(), "cities", shop.owner.toString(), shop.key, shop.item, 1, -1, -1, now + 60000, "remove");
        var ack = ShopEdits.apply(data, "cities", remove, now, commands::applyWebEdit);
        assertTrue(ack.ok(), ack.reason());
        assertNull(data.shops.get(shop.key));
        assertEquals(ack, ShopEdits.apply(data, "cities", remove, now, e -> { fail("replay acted"); return null; }));
        assertFalse(ShopEdits.apply(data, "cities", new ShopEdits.Edit(UUID.randomUUID().toString(), "cities", shop.owner.toString(), shop.key, shop.item, 1, -1, -1, now + 60000, "remove"), now, commands::applyWebEdit).ok(), "already gone");
    }
}
