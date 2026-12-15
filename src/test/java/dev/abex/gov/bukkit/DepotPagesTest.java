package dev.abex.gov.bukkit;

import dev.abex.gov.bukkit.menu.DepotPages;
import dev.abex.gov.bukkit.menu.Gui;
import dev.abex.gov.core.*;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.junit.jupiter.api.*;
import org.mockbukkit.mockbukkit.*;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

import static org.junit.jupiter.api.Assertions.*;

/** The depot page: shown only for a city, create / link / remove by clicks, look-at-the-chest hints, confirm, locked reasons, tip. */
class DepotPagesTest {
    ServerMock server; World world; GovPlugin plugin; PlayerMock alice, bob; LandBook book; GovData data; Land city;

    @BeforeEach void setup() throws Exception {
        server = MockBukkit.mock();
        world = server.addSimpleWorld("world");
        alice = TestPlayers.add(server, "Alice");
        bob = TestPlayers.add(server, "Bob");
        for (var p : new PlayerMock[]{alice, bob}) p.teleport(new Location(world, 4, 64, 4));
        plugin = MockBukkit.load(GovPlugin.class);
        plugin.settlements.settings(plugin.settlements.settings().withStart("city"));
        var f = GovPlugin.class.getDeclaredField("book");
        f.setAccessible(true);
        book = (LandBook) f.get(plugin);
        var d = GovPlugin.class.getDeclaredField("data");
        d.setAccessible(true);
        data = (GovData) d.get(plugin);
        alice.performCommand("c create Northmark");
        city = book.land("Northmark").orElseThrow();
        city.members.put(bob.getUniqueId(), "member");
        world.loadChunk(0, 0);
        world.getBlockAt(2, 64, 2).setType(Material.BARREL);
        plugin.getConfig().set("test.click-command", true); // lets the test say what each player looks at
        drain(alice); drain(bob);
    }

    @AfterEach void cleanup() { MockBukkit.unmock(); }

    Inventory top(PlayerMock p) { return p.getOpenInventory().getTopInventory(); }
    String title(PlayerMock p) { return top(p) != null && top(p).getHolder() instanceof Gui g ? g.title : "(no menu)"; }
    void drain(PlayerMock p) { while (p.nextMessage() != null) { } }

    void click(PlayerMock p, int slot) {
        var e = new InventoryClickEvent(p.getOpenInventory(), InventoryType.SlotType.CONTAINER, slot, ClickType.LEFT, InventoryAction.PICKUP_ALL);
        plugin.menu.click(e);
        assertTrue(e.isCancelled());
        server.getScheduler().performOneTick();
    }

    String text(PlayerMock p, int slot) { var it = top(p).getItem(slot); return it == null ? null : CityPagesTest.text(it.getItemMeta().displayName()); }
    String lore(PlayerMock p, int slot) { return String.join(" / ", top(p).getItem(slot).getItemMeta().lore().stream().map(CityPagesTest::text).toList()); }

    String messages(PlayerMock p) {
        StringBuilder sb = new StringBuilder();
        String m;
        while ((m = p.nextMessage()) != null) sb.append(m).append('\n');
        return sb.toString();
    }

    void look(PlayerMock p, int x, int y, int z) {
        assertTrue(server.dispatchCommand(server.getConsoleSender(), "c test look " + p.getName() + " " + x + " " + y + " " + z));
    }

    void page(PlayerMock p) { plugin.menu.open(p); click(p, 36); }

    Depot makeDepot() {
        look(alice, 2, 64, 2);
        alice.performCommand("c shop depot create");
        drain(alice);
        return data.depots.values().iterator().next();
    }

    @Test void hubShowsTheDepotButtonOnlyForACity() {
        plugin.menu.open(alice);
        assertEquals("Depot", text(alice, 36));
        assertEquals(Material.CHEST, top(alice).getItem(36).getType());
        assertTrue(lore(alice, 36).contains("No depot yet"), lore(alice, 36));
        city.settlement = "village";
        plugin.menu.open(alice);
        assertNull(top(alice).getItem(36), "a village has no depot");
        city.settlement = "camp";
        plugin.menu.open(alice);
        assertNull(top(alice).getItem(36), "a camp has no depot");
        city.settlement = "city";
        city.gov = "horde";
        plugin.menu.open(alice);
        assertNull(top(alice).getItem(36), "a horde has no depot");
    }

    @Test void createAsksToLookAtAChestFirstThenCreatesByClick() {
        page(alice);
        assertEquals("Depot of Northmark", title(alice));
        assertEquals("No depot yet", text(alice, 4));
        assertEquals("Back", text(alice, 27));
        look(alice, 3, 64, 3); // air
        click(alice, 11);
        assertEquals("(no menu)", title(alice), "the window closes so the player can look");
        assertTrue(messages(alice).contains("Look at an empty chest or barrel"));
        assertTrue(data.depots.isEmpty());
        look(alice, 2, 64, 2);
        page(alice);
        click(alice, 11);
        assertEquals(1, data.depots.size());
        Depot d = data.depots.values().iterator().next();
        assertEquals("Northmark", d.city);
        page(alice);
        assertEquals("Depot of Northmark", text(alice, 4));
        assertTrue(lore(alice, 4).contains("x 2, y 64, z 2 in world"), lore(alice, 4));
        assertTrue(lore(alice, 11).contains("already has a depot"), lore(alice, 11));
        click(alice, 11);
        assertEquals("Depot of Northmark", title(alice), "locked button does nothing");
        plugin.menu.open(alice);
        assertTrue(lore(alice, 36).contains("x 2, y 64, z 2"), lore(alice, 36));
    }

    @Test void thePageShowsWhatTheDepotHolds() {
        Depot d = makeDepot();
        d.deposit(bob.getUniqueId(), "k1", "DIAMOND", 3);
        d.deposit(alice.getUniqueId(), "k2", "OAK_LOG", 2);
        page(alice);
        String info = lore(alice, 4);
        assertTrue(info.contains("Holds 5 items from 2 suppliers"), info);
        assertTrue(info.contains("3 diamond") && info.contains("2 oak log"), info);
        assertTrue(info.contains("Yours: 2 items"), info);
        assertTrue(info.contains("No shop is linked yet"), info);
    }

    @Test void removeIsLockedWhileGoodsRemainThenNeedsTheChestAndAConfirm() {
        Depot d = makeDepot();
        d.deposit(bob.getUniqueId(), "k1", "DIAMOND", 3);
        page(alice);
        assertTrue(lore(alice, 15).contains("take back all their goods first (3 items left)"), lore(alice, 15));
        click(alice, 15);
        assertEquals("Depot of Northmark", title(alice));
        d.entries.clear();
        look(alice, 3, 64, 3);
        page(alice);
        click(alice, 15);
        assertEquals("(no menu)", title(alice));
        assertTrue(messages(alice).contains("Look at the depot chest (at x 2, y 64, z 2 in world)"));
        look(alice, 2, 64, 2);
        page(alice);
        click(alice, 15);
        assertEquals("Confirm", title(alice));
        assertTrue(lore(alice, 4).contains("plain container"), lore(alice, 4));
        click(alice, 11);
        assertTrue(data.depots.isEmpty(), "removed");
        page(alice);
        assertTrue(lore(alice, 15).contains("no depot to remove"), lore(alice, 15));
    }

    @Test void linkIsLockedWithoutADepotOrAShopAndLinksTheShopLookedAt() {
        page(alice);
        assertTrue(lore(alice, 13).contains("Create the depot first"), lore(alice, 13));
        Depot d = makeDepot();
        page(alice);
        assertTrue(lore(alice, 13).contains("You own no shop in Northmark"), lore(alice, 13));
        world.getBlockAt(5, 64, 5).setType(Material.CHEST);
        Shop s = new Shop();
        s.key = "world:5:64:5"; s.chunk = "world:0:0"; s.owner = alice.getUniqueId(); s.item = "DIAMOND"; s.qty = 1; s.buy = 10; s.sell = -1;
        data.shops.put(s.key, s);
        look(alice, 9, 64, 9); // air
        page(alice);
        assertTrue(lore(alice, 13).contains("Your shops linked: 0 of 1"), lore(alice, 13));
        click(alice, 13);
        assertEquals("(no menu)", title(alice));
        assertTrue(messages(alice).contains("Look at your shop's chest or sign"));
        look(alice, 5, 64, 5);
        page(alice);
        click(alice, 13);
        assertEquals(d.key, s.depot, messages(alice));
        page(alice);
        assertTrue(lore(alice, 13).contains("Your shops linked: 1 of 1"), lore(alice, 13));
        assertTrue(lore(alice, 4).contains("1 shop sells from it"), lore(alice, 4));
    }

    @Test void aSmallerSettlementOrAHordeGetsTheReasonOnThePage() {
        city.settlement = "village";
        plugin.menu.depotPages.depot(alice);
        assertTrue(lore(alice, 11).contains("only a city has a depot"), lore(alice, 11));
        assertTrue(lore(alice, 4).contains("Upgrade it on the Settlement page"), lore(alice, 4));
        city.settlement = "city";
        city.gov = "horde";
        plugin.menu.depotPages.depot(alice);
        assertTrue(lore(alice, 11).contains("A horde has no depot"), lore(alice, 11));
        city.gov = "kingdom";
        city.ruinedAt = 1;
        plugin.menu.depotPages.depot(alice);
        assertTrue(lore(alice, 11).contains("in ruins"), lore(alice, 11));
    }

    @Test void aMemberCanUseThePageToo() {
        page(bob);
        assertEquals("Depot of Northmark", title(bob));
        assertEquals("Create the depot", text(bob, 11));
        look(bob, 2, 64, 2);
        page(bob);
        click(bob, 11);
        assertEquals(1, data.depots.size());
    }

    @Test void theTipShowsOnlyTheFirstTime() {
        page(alice);
        String first = messages(alice);
        assertTrue(first.contains("Depot:") && first.contains("shared chest"), first);
        page(alice);
        assertFalse(messages(alice).contains("Depot:"), "tip once");
        assertTrue(DepotPages.TIP.startsWith("Depot:"));
    }
}
