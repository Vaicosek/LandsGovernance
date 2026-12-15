package dev.abex.gov.bukkit;

import dev.abex.gov.bukkit.menu.Gui;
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

import static org.junit.jupiter.api.Assertions.*;

/** Realm and estate menu pages: found, invite, join, roles, relations, estates, all by clicks; locked buttons say why. */
class RealmEstatePagesTest {
    ServerMock server; GovPlugin plugin; PlayerMock alice, bob, cara; LandBook book;

    @BeforeEach void setup() throws Exception {
        server = MockBukkit.mock();
        var world = server.addSimpleWorld("world");
        alice = TestPlayers.add(server, "Alice");
        bob = TestPlayers.add(server, "Bob");
        cara = TestPlayers.add(server, "Cara");
        alice.teleport(new Location(world, 8, 61, 8));
        bob.teleport(new Location(world, 8, 61, 8));
        cara.teleport(new Location(world, 8 + 16 * 20, 61, 8));
        plugin = MockBukkit.load(GovPlugin.class);
        plugin.settlements.settings(plugin.settlements.settings().withStart("city"));
        var f = GovPlugin.class.getDeclaredField("book");
        f.setAccessible(true);
        book = (LandBook) f.get(plugin);
    }

    @AfterEach void cleanup() { MockBukkit.unmock(); }

    Inventory top(PlayerMock p) { return p.getOpenInventory().getTopInventory(); }

    Gui gui(PlayerMock p) { return (Gui) top(p).getHolder(); }

    String title(PlayerMock p) { return top(p).getHolder() instanceof Gui g ? g.title : "(no menu)"; }

    void click(PlayerMock p, int slot) {
        var e = new InventoryClickEvent(p.getOpenInventory(), InventoryType.SlotType.CONTAINER, slot, ClickType.LEFT, InventoryAction.PICKUP_ALL);
        plugin.menu.click(e);
        assertTrue(e.isCancelled());
        server.getScheduler().performOneTick();
    }

    String lore(PlayerMock p, int slot) { return CityPagesTest.text(top(p).getItem(slot).getItemMeta().lore().getFirst()); }

    int slotNamed(PlayerMock p, String name) {
        for (int i = 0; i < top(p).getSize(); i++) {
            var it = top(p).getItem(i);
            if (it != null && it.getItemMeta().hasDisplayName() && CityPagesTest.text(it.getItemMeta().displayName()).equals(name)) return i;
        }
        return fail("no item " + name + " in " + title(p));
    }

    /** Alice founds Northmark (city) and realm Crown through the menu. */
    void foundRealm() {
        alice.performCommand("c create Northmark");
        plugin.menu.open(alice);
        assertEquals(Material.WHITE_BANNER, top(alice).getItem(22).getType(), "realm button on the hub");
        click(alice, 22);
        assertEquals("Realms", title(alice));
        click(alice, 10);
        assertEquals("Confirm", title(alice));
        click(alice, 11);
        assertTrue(plugin.menu.pages.prompt.waiting(alice), "asks for the realm name");
        plugin.menu.pages.prompt.offer(alice, "Crown");
        server.getScheduler().performOneTick();
        assertTrue(plugin.realms.realm("Crown").isPresent());
    }

    @Test void foundARealmInviteACityAndItJoinsByClicks() {
        foundRealm();
        cara.performCommand("c create Southby");
        assertTrue(book.land("Southby").isPresent(), "Cara could not found Southby: " + cara.nextMessage());
        plugin.menu.realmPages.realm(alice);
        assertEquals("Realm Crown", title(alice));
        click(alice, 15);
        assertEquals("Invite to Crown", title(alice));
        click(alice, slotNamed(alice, "Southby"));
        plugin.menu.open(cara);
        click(cara, 22);
        assertEquals("Realms", title(cara));
        click(cara, slotNamed(cara, "Invite from Crown"));
        click(cara, 11);
        assertEquals("Crown", plugin.realms.ofCity("Southby").orElseThrow().name);
    }

    @Test void plainCitizenSeesRealmButtonsLockedWithTheReason() {
        foundRealm();
        alice.performCommand("c invite Bob");
        bob.performCommand("c join Northmark");
        plugin.menu.realmPages.realm(bob);
        assertEquals("Realm Crown", title(bob));
        assertNull(gui(bob).actions.get(12), "roles locked");
        assertTrue(lore(bob, 12).contains("can't set realm roles"), lore(bob, 12));
        assertNull(gui(bob).actions.get(15), "invite locked");
        assertNull(gui(bob).actions.get(19), "set spawn locked");
        assertNull(gui(bob).actions.get(26), "no leave or delete for a citizen");
        plugin.menu.realmPages.treasury(bob);
        assertNotNull(gui(bob).actions.get(9), "members may deposit");
        assertNull(gui(bob).actions.get(14), "withdraw locked");
        assertTrue(lore(bob, 14).contains("can't withdraw"), lore(bob, 14));
        plugin.menu.realmPages.election(bob);
        assertNull(gui(bob).actions.get(51), "charter is the ruler's");
        assertTrue(lore(bob, 51).contains("Only the ruler (Alice)"), lore(bob, 51));
        plugin.menu.realmPages.realm(alice);
        assertNotNull(gui(alice).actions.get(12), "the ruler sets roles");
        assertEquals(Material.TNT, top(alice).getItem(26).getType(), "the ruler can delete");
    }

    @Test void rulerGivesARealmRoleByClicks() {
        foundRealm();
        alice.performCommand("c invite Bob");
        bob.performCommand("c join Northmark");
        plugin.menu.realmPages.members(alice, 0);
        click(alice, slotNamed(alice, "Bob"));
        assertEquals("Realm role for Bob", title(alice));
        click(alice, slotNamed(alice, "Steward"));
        var crown = plugin.realms.realm("Crown").orElseThrow();
        assertEquals("Steward", crown.roles.get(bob.getUniqueId()));
        plugin.menu.realmPages.treasury(bob);
        assertNotNull(gui(bob).actions.get(14), "a Steward may withdraw");
    }

    @Test void allyRequestIsAnsweredFromTheRelationsPage() {
        foundRealm();
        cara.performCommand("c create Southby");
        assertTrue(book.land("Southby").isPresent(), "Cara could not found Southby: " + cara.nextMessage());
        cara.performCommand("c realm create Mitre");
        plugin.menu.realmPages.relations(alice, 0);
        click(alice, slotNamed(alice, "Mitre"));
        assertEquals("Crown and Mitre", title(alice));
        click(alice, slotNamed(alice, "Ally"));
        plugin.menu.realmPages.relations(cara, 0);
        assertEquals(Material.WRITABLE_BOOK, top(cara).getItem(slotNamed(cara, "Crown")).getType(), "the request shows");
        click(cara, slotNamed(cara, "Crown"));
        click(cara, slotNamed(cara, "Accept ally"));
        var crown = plugin.realms.realm("Crown").orElseThrow();
        assertEquals("ally", plugin.realms.relation(crown, plugin.realms.realm("Mitre").orElseThrow(), System.currentTimeMillis()));
    }

    @Test void makeAnEstateFromTheLotPageThenOnlyTheOwnerRunsIt() {
        alice.performCommand("c create Northmark");
        alice.performCommand("c invite Bob");
        bob.performCommand("c join Northmark");
        plugin.menu.pages.lot(alice);
        click(alice, 20);
        plugin.menu.pages.prompt.offer(alice, "Orchard");
        server.getScheduler().performOneTick();
        assertEquals("Owner of Orchard", title(alice));
        click(alice, slotNamed(alice, "Bob"));
        var estate = book.estate("Orchard").orElseThrow();
        assertEquals(bob.getUniqueId(), estate.owner);
        plugin.menu.open(alice);
        assertEquals(Material.OAK_FENCE, top(alice).getItem(20).getType(), "the hub offers the estate here");
        click(alice, 20);
        assertEquals("Estate Orchard", title(alice));
        assertNull(gui(alice).actions.get(13), "the city owner can't flip the estate's public spawn");
        assertTrue(lore(alice, 13).contains("Only the estate owner (Bob)"), lore(alice, 13));
        assertNotNull(gui(alice).actions.get(24), "a lot manager may delete the estate");
        plugin.menu.estatePages.estate(bob);
        click(bob, 13);
        assertTrue(estate.flags.get("public"), "the owner toggles public spawn");
        assertEquals("Estate Orchard", title(bob), "the page reopens");
        click(bob, 16);
        click(bob, slotNamed(bob, "Alice"));
        assertTrue(estate.trusted.contains(alice.getUniqueId()), "trust by clicking a head");
    }

    @Test void plainMemberCantMakeAnEstate() {
        alice.performCommand("c create Northmark");
        alice.performCommand("c invite Bob");
        bob.performCommand("c join Northmark");
        plugin.menu.pages.lot(bob);
        assertNull(gui(bob).actions.get(20));
        assertTrue(lore(bob, 20).contains("can't manage lots"), lore(bob, 20));
    }

    @Test void boardNeutralOnlineFromTheHub() {
        alice.performCommand("c create Northmark");
        alice.performCommand("c invite Bob");
        bob.performCommand("c join Northmark");
        plugin.menu.open(alice);
        click(alice, 28);
        assertTrue(plugin.menu.pages.prompt.waiting(alice), "asks for the board text");
        plugin.menu.pages.prompt.offer(alice, "Market on Sunday");
        server.getScheduler().performOneTick();
        assertEquals("Market on Sunday", book.land("Northmark").orElseThrow().board);
        plugin.menu.open(alice);
        click(alice, 29);
        assertEquals("Confirm", title(alice));
        click(alice, 11);
        assertTrue(book.land("Northmark").orElseThrow().neutral, "neutral after Confirm");
        plugin.menu.open(alice);
        assertNull(gui(alice).actions.get(29), "neutrality is locked after a switch");
        plugin.menu.open(bob);
        assertNull(gui(bob).actions.get(28), "a Member can't set the board");
        assertTrue(lore(bob, 28).contains("can't set the board"), lore(bob, 28));
        assertNotNull(gui(bob).actions.get(30), "anyone sees who's online");
        assertNotNull(gui(bob).actions.get(27), "anyone asks what's here");
    }

    @Test void openRealmIsJoinedFromAllRealmsWithoutAnInvite() {
        foundRealm();
        plugin.menu.realmPages.realm(alice);
        click(alice, 25);
        assertTrue(plugin.realms.realm("Crown").orElseThrow().open, "open toggled by click");
        cara.performCommand("c create Southby");
        assertTrue(book.land("Southby").isPresent(), "Cara could not found Southby: " + cara.nextMessage());
        plugin.menu.realmPages.all(cara, 0);
        click(cara, slotNamed(cara, "Crown"));
        assertEquals("Confirm", title(cara));
        click(cara, 11);
        assertEquals("Crown", plugin.realms.ofCity("Southby").orElseThrow().name);
    }

    @Test void ruinLocksSayRuinAndReclaimConfirmsAndWaitsForTheFormerOwner() {
        alice.performCommand("c create Northmark");
        alice.performCommand("c invite Bob");
        bob.performCommand("c join Northmark");
        var town = book.land("Northmark").orElseThrow();
        plugin.ruins.ruin(town, System.currentTimeMillis(), "test");
        plugin.menu.pages.treasury(alice, town);
        assertTrue(lore(alice, 14).contains("Northmark is in ruins; reclaim it first"), "O2: " + lore(alice, 14));
        plugin.menu.open(bob);
        assertNull(gui(bob).actions.get(25), "O5: a member waits for the former owner");
        assertTrue(lore(bob, 25).contains("The former owner (Alice) has 24 hours"), lore(bob, 25));
        plugin.menu.open(alice);
        click(alice, 25);
        assertEquals("Confirm", title(alice), "O3: reclaim goes through Confirm");
        assertTrue(lore(alice, 4).contains("500.00"), lore(alice, 4));
        assertTrue(town.ruinedAt > 0, "nothing paid before Confirm");
    }

    @Test void outsiderSeesBuyLockedOnAMembersOnlyLot() {
        alice.performCommand("c create Northmark");
        alice.performCommand("c lot sell 60");
        cara.teleport(alice.getLocation());
        plugin.menu.pages.lot(cara);
        assertNull(gui(cara).actions.get(10), "O6: Buy locked for an outsider");
        assertTrue(lore(cara, 10).contains("Only members of Northmark can buy this lot"), lore(cara, 10));
    }

    @Test void jailFromTheMemberPageAndBailFromTheHub() {
        alice.performCommand("c create Northmark");
        alice.performCommand("c invite Bob");
        bob.performCommand("c join Northmark");
        var town = book.land("Northmark").orElseThrow();
        plugin.menu.pages.member(alice, "Northmark", bob.getUniqueId());
        assertNull(gui(alice).actions.get(22), "no jail set yet");
        assertTrue(lore(alice, 22).contains("has no jail yet"), lore(alice, 22));
        plugin.menu.open(alice);
        click(alice, 31);
        assertNotNull(town.jail, "jail set from the hub");
        plugin.menu.pages.member(alice, "Northmark", bob.getUniqueId());
        click(alice, 22);
        assertEquals("Jail Bob for", title(alice));
        click(alice, 10);
        assertEquals("Confirm", title(alice));
        click(alice, 11);
        assertTrue(plugin.jailListener.jails.isJailed(bob.getUniqueId(), System.currentTimeMillis()));
        plugin.menu.open(bob);
        assertEquals(Material.IRON_BARS, top(bob).getItem(4).getType(), "the jailed player sees bail or time left");
        plugin.menu.pages.member(bob, "Northmark", alice.getUniqueId());
        assertNull(gui(bob).actions.get(22), "a Member can't jail");
        plugin.menu.pages.member(alice, "Northmark", bob.getUniqueId());
        assertEquals("Release Bob", CityPagesTest.text(top(alice).getItem(22).getItemMeta().displayName()));
        click(alice, 22);
        assertFalse(plugin.jailListener.jails.isJailed(bob.getUniqueId(), System.currentTimeMillis()), "released by click");
    }

    @Test void lotHolderAddsAFriendByClickingAHead() {
        alice.performCommand("c create Northmark");
        alice.performCommand("c invite Bob");
        bob.performCommand("c join Northmark");
        alice.performCommand("c lot give Bob");
        plugin.menu.pages.lot(bob);
        assertEquals(Material.PLAYER_HEAD, top(bob).getItem(23).getType(), "holder sees Lot friends");
        click(bob, 23);
        assertEquals("Friends on this lot", title(bob));
        click(bob, slotNamed(bob, "Cara"));
        var town = book.land("Northmark").orElseThrow();
        String key = dev.abex.gov.bukkit.menu.CityPages.chunk(bob.getLocation()).key();
        assertTrue(town.friends.get(key).ids.contains(cara.getUniqueId()));
        plugin.menu.pages.lot(alice);
        assertNull(top(alice).getItem(23), "only the holder manages friends");
    }
}
