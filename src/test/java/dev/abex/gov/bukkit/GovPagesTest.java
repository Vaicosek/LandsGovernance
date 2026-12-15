package dev.abex.gov.bukkit;

import dev.abex.gov.bukkit.menu.Gui;
import dev.abex.gov.core.Land;
import dev.abex.gov.core.LandBook;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.junit.jupiter.api.*;
import org.mockbukkit.mockbukkit.*;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Government, upgrade, downgrade and rename pages: every flow by clicks; locked buttons say why; type buttons only for their type. */
class GovPagesTest {
    ServerMock server; GovPlugin plugin; PlayerMock alice, bob, cara; LandBook book; Land city;

    @BeforeEach void setup() throws Exception {
        server = MockBukkit.mock();
        var world = server.addSimpleWorld("world");
        alice = TestPlayers.add(server, "Alice");
        bob = TestPlayers.add(server, "Bob");
        cara = TestPlayers.add(server, "Cara");
        for (var p : new PlayerMock[]{alice, bob, cara}) p.teleport(new Location(world, 8, 61, 8));
        plugin = MockBukkit.load(GovPlugin.class);
        plugin.settlements.settings(plugin.settlements.settings().withStart("city"));
        var f = GovPlugin.class.getDeclaredField("book");
        f.setAccessible(true);
        book = (LandBook) f.get(plugin);
        alice.performCommand("c create Northmark");
        city = book.land("Northmark").orElseThrow();
        city.members.put(bob.getUniqueId(), "member");
        city.members.put(cara.getUniqueId(), "member");
        city.balance = 5000;
        drain(alice); drain(bob);
    }

    @AfterEach void cleanup() { MockBukkit.unmock(); }

    Inventory top(PlayerMock p) { return p.getOpenInventory().getTopInventory(); }
    String title(PlayerMock p) { return top(p).getHolder() instanceof Gui g ? g.title : "(no menu)"; }
    void drain(PlayerMock p) { while (p.nextMessage() != null) { } }

    void click(PlayerMock p, int slot) {
        var e = new InventoryClickEvent(p.getOpenInventory(), InventoryType.SlotType.CONTAINER, slot, ClickType.LEFT, InventoryAction.PICKUP_ALL);
        plugin.menu.click(e);
        assertTrue(e.isCancelled());
        server.getScheduler().performOneTick();
    }

    String text(PlayerMock p, int slot) { var it = top(p).getItem(slot); return it == null ? null : CityPagesTest.text(it.getItemMeta().displayName()); }
    String lore(PlayerMock p, int slot) { return String.join(" / ", top(p).getItem(slot).getItemMeta().lore().stream().map(CityPagesTest::text).toList()); }

    int find(PlayerMock p, String name) {
        for (int i = 0; i < top(p).getSize(); i++) { var it = top(p).getItem(i); if (it != null && it.getItemMeta().hasDisplayName() && CityPagesTest.text(it.getItemMeta().displayName()).equals(name)) return i; }
        return -1;
    }

    int slotNamed(PlayerMock p, String name) {
        int i = find(p, name);
        return i >= 0 ? i : fail("no item " + name + " in " + title(p));
    }

    boolean has(PlayerMock p, String name) { return find(p, name) >= 0; }

    void gov(PlayerMock p) { plugin.menu.open(p); click(p, 32); }

    String messages(PlayerMock p) {
        StringBuilder sb = new StringBuilder();
        String m;
        while ((m = p.nextMessage()) != null) sb.append(m).append('\n');
        return sb.toString();
    }

    @Test void hubLeadsToTheGovernmentPageShowingTypeCostAndCooldown() {
        gov(alice);
        assertEquals("Government of Northmark", title(alice));
        assertEquals(Material.GOLDEN_HELMET, top(alice).getItem(4).getType());
        String info = lore(alice, 4);
        assertTrue(info.contains("A kingdom."), info);
        assertTrue(info.contains("1,000") || info.contains("1000"), info);
        assertTrue(info.contains("7 days"), info);
        assertTrue(lore(alice, slotNamed(alice, "Become a republic")).contains("7 days"));
    }

    @Test void changingTheGovernmentNeedsAConfirmAndThenTheCooldownLocksIt() {
        gov(alice);
        click(alice, slotNamed(alice, "Become a republic"));
        assertEquals("Confirm", title(alice));
        assertTrue(lore(alice, 4).contains("1,000") || lore(alice, 4).contains("1000"));
        click(alice, 11);
        assertEquals("republic", plugin.governments.typeOf(city).label());
        gov(alice);
        assertTrue(lore(alice, 4).contains("A republic."));
        int k = slotNamed(alice, "Become a kingdom");
        assertTrue(lore(alice, k).contains("hours"), "cooldown reason: " + lore(alice, k));
        click(alice, k);
        assertEquals("Government of Northmark", title(alice), "locked button does nothing");
    }

    @Test void aMemberSeesLockedTypeButtonsWithTheOwnerReason() {
        gov(bob);
        int s = slotNamed(bob, "Become a republic");
        assertTrue(lore(bob, s).contains("Only the owner"), lore(bob, s));
        click(bob, s);
        assertEquals("Government of Northmark", title(bob));
        assertEquals("kingdom", plugin.governments.typeOf(city).label());
    }

    @Test void aPoorTreasuryAndMissingOligarchsLockWithReasons() {
        city.balance = 10;
        gov(alice);
        assertTrue(lore(alice, slotNamed(alice, "Become a republic")).contains("costs"), "treasury");
        city.balance = 5000;
        gov(alice);
        String o = lore(alice, slotNamed(alice, "Become an oligarchy"));
        assertTrue(o.contains("Add an oligarch"), o);
    }

    @Test void kingdomHeirButtonsNameAnHeirAndStepDown() {
        gov(alice);
        assertFalse(has(alice, "Remove an oligarch"), "remove only in an oligarchy");
        assertFalse(has(alice, "Join a revolt"));
        assertFalse(has(alice, "Move the camp here"));
        assertEquals(Material.BARRIER, top(alice).getItem(slotNamed(alice, "Clear the heir")).getType());
        assertTrue(lore(alice, slotNamed(alice, "Step down")).contains("Name an heir first"));
        click(alice, slotNamed(alice, "Name an heir"));
        assertEquals("Name an heir", title(alice));
        click(alice, slotNamed(alice, "Bob"));
        assertEquals(bob.getUniqueId(), city.heir);
        assertEquals("Government of Northmark", title(alice));
        click(alice, slotNamed(alice, "Step down"));
        assertEquals("Confirm", title(alice));
        click(alice, 11);
        assertEquals(bob.getUniqueId(), city.owner);
        gov(bob);
        click(bob, slotNamed(bob, "Name an heir"));
        click(bob, slotNamed(bob, "Alice"));
        assertEquals(alice.getUniqueId(), city.heir);
        click(bob, slotNamed(bob, "Clear the heir"));
        assertNull(city.heir);
    }

    @Test void oligarchyButtonsAddUpToTheMaximumAndKeepTheMinimum() {
        city.gov = "oligarchy";
        gov(alice);
        assertFalse(has(alice, "Name an heir"));
        assertTrue(lore(alice, slotNamed(alice, "Remove an oligarch")).contains("at least 3"), "alice alone");
        click(alice, slotNamed(alice, "Add an oligarch"));
        assertEquals("Add an oligarch", title(alice));
        click(alice, slotNamed(alice, "Bob"));
        click(alice, slotNamed(alice, "Add an oligarch"));
        click(alice, slotNamed(alice, "Cara"));
        assertEquals(3, plugin.governments.oligarchsOf(city).size());
        assertTrue(lore(alice, slotNamed(alice, "Remove an oligarch")).contains("at least 3"), "at the minimum");
    }

    @Test void oligarchsCanBeRemovedAboveTheMinimumByClicking() {
        city.gov = "oligarchy";
        UUID dan = UUID.randomUUID();
        city.members.put(dan, "member");
        for (UUID u : new UUID[]{bob.getUniqueId(), cara.getUniqueId(), dan}) plugin.governments.oligarch(alice.getUniqueId(), city, u, true);
        assertEquals(4, plugin.governments.oligarchsOf(city).size());
        gov(alice);
        click(alice, slotNamed(alice, "Remove an oligarch"));
        assertEquals("Remove an oligarch", title(alice));
        click(alice, slotNamed(alice, "Cara"));
        assertEquals(3, plugin.governments.oligarchsOf(city).size());
    }

    @Test void dictatorshipRevoltShowsOnlyThereAndTheDictatorIsLocked() {
        city.gov = "dictatorship";
        city.members.put(UUID.randomUUID(), "member");
        gov(alice);
        String l = lore(alice, slotNamed(alice, "Join a revolt"));
        assertTrue(l.contains("dictator"), l);
        assertFalse(has(alice, "Name an heir"));
        gov(bob);
        click(bob, slotNamed(bob, "Join a revolt"));
        assertEquals("Confirm", title(bob));
        click(bob, 11);
        assertTrue(city.revolts.containsKey(bob.getUniqueId()), "Bob joined the revolt");
    }

    @Test void hordeCampButtonNeedsFreeLandAndTheHubHidesLots() {
        city.members.clear();
        city.members.put(alice.getUniqueId(), "owner");
        city.gov = "horde";
        gov(alice);
        String l = lore(alice, slotNamed(alice, "Move the camp here"));
        assertTrue(l.contains("free land"), l);
        assertFalse(has(alice, "Name an heir"));
        plugin.menu.open(alice);
        assertNull(top(alice).getItem(20), "no lot button in a horde");
        alice.teleport(new Location(alice.getWorld(), 8 + 16 * 40, 61, 8));
        gov(alice);
        click(alice, slotNamed(alice, "Move the camp here"));
        assertEquals("Confirm", title(alice));
        assertTrue(lore(alice, 4).contains("100"), lore(alice, 4));
    }

    @Test void campHidesTheLotButtonAndVillageShowsIt() {
        city.settlement = "camp";
        plugin.menu.open(alice);
        assertNull(top(alice).getItem(20), "camp: no lots");
        city.settlement = "village";
        plugin.menu.open(alice);
        assertEquals(Material.OAK_SIGN, top(alice).getItem(20).getType());
    }

    @Test void upgradePageListsMetAndMissingRequirementsThenConfirms() {
        city.settlement = "camp";
        city.members.remove(bob.getUniqueId());
        city.members.remove(cara.getUniqueId());
        city.balance = 100;
        plugin.menu.open(alice);
        click(alice, 33);
        assertEquals("Settlement of Northmark", title(alice));
        String req = lore(alice, 11);
        assertTrue(req.contains("Missing: members 1 of 3"), req);
        assertTrue(req.contains("Missing: treasury"), req);
        int up = slotNamed(alice, "Upgrade to village");
        assertTrue(lore(alice, up).contains("Still missing"), lore(alice, up));
        click(alice, up);
        assertEquals("camp", plugin.settlements.typeOf(city).label());
        city.members.put(bob.getUniqueId(), "member");
        city.members.put(cara.getUniqueId(), "member");
        city.balance = 800;
        plugin.menu.open(alice);
        click(alice, 33);
        req = lore(alice, 11);
        assertTrue(req.contains("Met: members 3 of 3") && req.contains("Met: treasury"), req);
        click(alice, slotNamed(alice, "Upgrade to village"));
        assertEquals("Confirm", title(alice));
        click(alice, 11);
        assertEquals("village", plugin.settlements.typeOf(city).label());
        assertEquals(300, city.balance, 0.01);
    }

    @Test void downgradeShowsTheWarningThenConfirm() {
        city.settlement = "village";
        plugin.menu.open(alice);
        click(alice, 33);
        click(alice, slotNamed(alice, "Downgrade to camp"));
        assertEquals("Confirm", title(alice));
        assertTrue(lore(alice, 4).contains("Downgrading"), lore(alice, 4));
        click(alice, 11);
        assertEquals("camp", plugin.settlements.typeOf(city).label());
    }

    @Test void aMemberCannotUpgradeOrDowngrade() {
        city.settlement = "village";
        plugin.menu.open(bob);
        click(bob, 33);
        assertTrue(lore(bob, slotNamed(bob, "Upgrade to city")).contains("Only the owner"));
        assertTrue(lore(bob, slotNamed(bob, "Downgrade to camp")).contains("Only the owner"));
    }

    @Test void renameTheCityByTypingAndMembersAreLocked() {
        plugin.menu.open(bob);
        assertTrue(lore(bob, 34).contains("Only the owner"), lore(bob, 34));
        plugin.getConfig().set("rename.city-cost", 0); // no economy plugin in MockBukkit
        plugin.menu.open(alice);
        assertEquals("Rename Northmark", text(alice, 34));
        click(alice, 34);
        assertTrue(plugin.menu.pages.prompt.waiting(alice));
        plugin.menu.pages.prompt.offer(alice, "North Mark");
        server.getScheduler().performOneTick();
        assertEquals("North Mark", city.shown());
        assertEquals(5000, city.balance, 0.01);
    }

    @Test void renameTheRealmFromTheRealmPage() {
        plugin.getConfig().set("rename.realm-cost", 0);
        alice.performCommand("c realm create Crown");
        var realm = plugin.realms.realm("Crown").orElse(null);
        assertNotNull(realm, "realm created");
        realm.balance = 2000;
        plugin.menu.realmPages.realm(alice);
        assertEquals("Rename Crown", text(alice, 27));
        click(alice, 27);
        assertTrue(plugin.menu.pages.prompt.waiting(alice));
        plugin.menu.pages.prompt.offer(alice, "Grand Crown");
        server.getScheduler().performOneTick();
        assertEquals("Grand Crown", realm.shown());
    }

    @Test void eachNewPageShowsItsTipOnlyTheFirstTime() {
        gov(alice);
        assertTrue(messages(alice).contains("Government:"), "gov tip");
        gov(alice);
        assertFalse(messages(alice).contains("Government:"), "tip once");
        plugin.menu.open(alice); click(alice, 33);
        assertTrue(messages(alice).contains("Settlement:"), "upgrade tip");
        plugin.menu.open(alice); click(alice, 34);
        assertTrue(messages(alice).contains("Rename:"), "rename tip");
    }

    @Test void ownerReachesAnOligarchyByMenuAloneFromAKingdom() {
        gov(alice);
        click(alice, slotNamed(alice, "Add an oligarch"));
        assertEquals("Add an oligarch", title(alice));
        click(alice, slotNamed(alice, "Bob"));
        gov(alice);
        click(alice, slotNamed(alice, "Add an oligarch"));
        click(alice, slotNamed(alice, "Cara"));
        gov(alice);
        click(alice, slotNamed(alice, "Become an oligarchy"));
        assertEquals("Confirm", title(alice));
        click(alice, 11);
        assertEquals("oligarchy", plugin.governments.typeOf(city).label());
        gov(bob);
        assertTrue(lore(bob, slotNamed(bob, "Add an oligarch")).contains("Only the owner"), "members are locked");
    }

    @Test void oligarchsSeeAnApproveButtonForADecisionAnotherAsked() {
        gov(alice);
        click(alice, slotNamed(alice, "Add an oligarch")); click(alice, slotNamed(alice, "Bob"));
        gov(alice); click(alice, slotNamed(alice, "Add an oligarch")); click(alice, slotNamed(alice, "Cara"));
        gov(alice); click(alice, slotNamed(alice, "Become an oligarchy")); click(alice, 11);
        city.balance = 5000;
        dev.abex.gov.core.Governments.COMMAND.set("withdraw 100");
        try { assertFalse(plugin.governments.gate(city, alice.getUniqueId(), "withdraw 100", System.currentTimeMillis()).ok()); }
        finally { dev.abex.gov.core.Governments.COMMAND.remove(); }
        gov(bob);
        assertTrue(has(bob, "Approve: withdraw 100"));
        gov(alice);
        assertFalse(has(alice, "Approve: withdraw 100"), "the asker already approved");
    }
}
