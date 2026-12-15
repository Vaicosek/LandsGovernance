package dev.abex.gov.bukkit;

import dev.abex.gov.core.Land;
import dev.abex.gov.core.LandBook;
import dev.abex.gov.bukkit.menu.Gui;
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

/** The /c menu pages: every flow a player clicks through without typing a command or a name. */
class CityPagesTest {
    ServerMock server; GovPlugin plugin; PlayerMock alice, bob; LandBook book;

    @BeforeEach void setup() throws Exception {
        server = MockBukkit.mock();
        var world = server.addSimpleWorld("world");
        alice = TestPlayers.add(server, "Alice");
        bob = TestPlayers.add(server, "Bob");
        alice.teleport(new Location(world, 8, 61, 8));
        bob.teleport(new Location(world, 8, 61, 8));
        plugin = MockBukkit.load(GovPlugin.class);
        var f = GovPlugin.class.getDeclaredField("book");
        f.setAccessible(true);
        book = (LandBook) f.get(plugin);
    }

    @AfterEach void cleanup() { MockBukkit.unmock(); }

    Inventory top(PlayerMock p) { return p.getOpenInventory().getTopInventory(); }

    String title(PlayerMock p) { return top(p).getHolder() instanceof Gui g ? g.title : "(no menu)"; }

    void click(PlayerMock p, int slot) {
        var e = new InventoryClickEvent(p.getOpenInventory(), InventoryType.SlotType.CONTAINER, slot, ClickType.LEFT, InventoryAction.PICKUP_ALL);
        plugin.menu.click(e);
        assertTrue(e.isCancelled(), "menu items can't be taken");
        server.getScheduler().performOneTick();
    }

    void drain(PlayerMock p) { while (p.nextMessage() != null) { } }

    @Test void foundACityByNamingItInChat() {
        plugin.menu.open(alice);
        click(alice, 10);
        assertTrue(plugin.menu.pages.prompt.waiting(alice), "asks for the name");
        assertTrue(plugin.menu.pages.prompt.offer(alice, "Promptville"));
        server.getScheduler().performOneTick();
        assertTrue(book.land("Promptville").isPresent());
        assertFalse(plugin.menu.pages.prompt.waiting(alice), "one answer only");
    }

    @Test void cancelTypedInChatFoundsNothing() {
        plugin.menu.open(alice);
        click(alice, 10);
        plugin.menu.pages.prompt.offer(alice, "cancel");
        server.getScheduler().performOneTick();
        assertTrue(book.landsOf(alice.getUniqueId()).isEmpty());
    }

    @Test void flagToggleFlipsAndStaysOpen() {
        alice.performCommand("c create Flagtown");
        plugin.menu.open(alice);
        click(alice, 14);
        assertEquals("Flags of Flagtown", title(alice));
        assertEquals(Material.GRAY_DYE, top(alice).getItem(10).getType(), "pvp starts off");
        click(alice, 10);
        assertTrue(book.land("Flagtown").orElseThrow().flags.get("pvp"));
        assertEquals("Flags of Flagtown", title(alice), "the page reopens");
        assertEquals(Material.LIME_DYE, top(alice).getItem(10).getType());
    }

    @Test void inviteJoinRoleKickWithoutTypingNames() {
        alice.performCommand("c create Clicktown");
        plugin.menu.open(alice);
        click(alice, 12);
        assertEquals("Members of Clicktown", title(alice));
        click(alice, 49);
        assertEquals("Invite to Clicktown", title(alice));
        assertEquals(Material.PLAYER_HEAD, top(alice).getItem(0).getType(), "Bob is listed");
        click(alice, 0);

        plugin.menu.open(bob);
        assertEquals(Material.WRITABLE_BOOK, top(bob).getItem(11).getType(), "Bob sees his invite");
        click(bob, 11);
        assertEquals("Invites", title(bob));
        click(bob, 0);
        Land town = book.land("Clicktown").orElseThrow();
        assertTrue(town.members.containsKey(bob.getUniqueId()), "Bob joined by clicking");

        plugin.menu.pages.members(alice, town);
        int bobSlot = -1;
        for (int i = 0; i < 45; i++) {
            var it = top(alice).getItem(i);
            if (it != null && "Bob".equals(net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(it.getItemMeta().displayName()))) bobSlot = i;
        }
        assertTrue(bobSlot >= 0, "Bob's head is on the members page");
        click(alice, bobSlot);
        assertEquals("Bob", title(alice));
        String before = town.members.get(bob.getUniqueId());
        click(alice, 10);
        assertTrue(title(alice).startsWith("Role for"));
        int other = -1;
        for (int i = 0; i < 18; i++) if (top(alice).getItem(i) != null && top(alice).getItem(i).getType() == Material.PAPER) { other = i; break; }
        assertTrue(other >= 0, "another role to pick");
        drain(alice);
        click(alice, other);
        String said = "";
        for (String m; (m = alice.nextMessage()) != null; ) said += m + "\n";
        assertNotEquals(before, town.members.get(bob.getUniqueId()), "role changed: " + said);

        plugin.menu.pages.member(alice, "Clicktown", bob.getUniqueId());
        click(alice, 14);
        assertEquals("Confirm", title(alice));
        assertTrue(town.members.containsKey(bob.getUniqueId()), "nothing happens before Confirm");
        click(alice, 11);
        assertFalse(town.members.containsKey(bob.getUniqueId()), "kicked after Confirm");
    }

    @Test void leaveNeedsConfirmAndBackKeepsYouIn() {
        alice.performCommand("c create Leavetown");
        book.land("Leavetown").orElseThrow();
        alice.performCommand("c invite Bob");
        bob.performCommand("c join Leavetown");
        plugin.menu.open(bob);
        assertEquals(Material.OAK_DOOR, top(bob).getItem(35).getType());
        click(bob, 35);
        click(bob, 15);
        assertEquals("V Cities", title(bob), "Back returns to the hub");
        assertTrue(book.land("Leavetown").orElseThrow().members.containsKey(bob.getUniqueId()));
        click(bob, 35);
        click(bob, 11);
        assertFalse(book.land("Leavetown").orElseThrow().members.containsKey(bob.getUniqueId()));
        plugin.menu.open(alice);
        assertEquals(Material.TNT, top(alice).getItem(35).getType(), "the owner gets Delete, not Leave");
    }

    @Test void allCitiesToCityPageToVisit() {
        alice.performCommand("c create Visitville");
        plugin.menu.open(bob);
        click(bob, 12);
        assertEquals("All cities", title(bob));
        assertEquals(Material.BOOK, top(bob).getItem(0).getType());
        click(bob, 0);
        assertEquals("Visitville", title(bob));
        drain(bob);
        click(bob, 10);
        String all = "";
        for (String m; (m = bob.nextMessage()) != null; ) all += m + "\n";
        assertTrue(all.contains("Visitville"), "Info ran: " + all);
    }

    @Test void warDeclareGoesThroughConfirmWithTheCost() {
        alice.performCommand("c create Red");
        bob.teleport(new Location(alice.getWorld(), 800, 61, 800));
        bob.performCommand("c create Blue");
        plugin.menu.open(alice);
        click(alice, 16);
        assertEquals("War", title(alice));
        click(alice, 20);
        assertEquals("War", title(alice), "locked: a new city with one member can't declare (10 members and 21 days)");
        Land red = book.land("Red").orElseThrow();
        red.created = 0;
        for (int i = 1; i < 8; i++) red.chunks.add("world:" + (9000 + i) + ":9");
        red.balance = 5000; // war.min-chunks 8, min-treasury 500
        for (int i = 1; i < 4; i++) book.land("Blue").orElseThrow().chunks.add("world:" + (9500 + i) + ":9"); // size gap 3
        for (int i = 0; i < 9; i++) red.members.put(java.util.UUID.randomUUID(), "Citizen");
        plugin.menu.open(alice);
        click(alice, 16);
        click(alice, 20);
        assertEquals("Declare war on", title(alice));
        click(alice, 0);
        assertEquals("Confirm", title(alice));
        String lore = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(top(alice).getItem(4).getItemMeta().lore().getFirst());
        assertTrue(lore.contains("1080.00"), lore); // base 1000 + 20 per chunk of the target (4 chunks)
        assertTrue(plugin.warCommands.wars.open().isEmpty(), "nothing declared before Confirm");
    }

    static String text(net.kyori.adventure.text.Component c) { return net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(c); }

    @Test void plainMemberSeesLockedButtonsWithTheReason() {
        alice.performCommand("c create Locktown");
        alice.performCommand("c invite Bob");
        bob.performCommand("c join Locktown");
        Land town = book.land("Locktown").orElseThrow();
        plugin.menu.pages.treasury(bob, town);
        Gui g = (Gui) top(bob).getHolder();
        assertNull(g.actions.get(14), "Withdraw has no click for a Member");
        String lore = text(top(bob).getItem(14).getItemMeta().lore().getFirst());
        assertTrue(lore.contains("can't withdraw"), lore);
        assertNotNull(g.actions.get(9), "anyone can deposit");
        plugin.menu.pages.flags(bob, town);
        assertNull(((Gui) top(bob).getHolder()).actions.get(10), "flags locked for a Member");
        plugin.menu.pages.member(bob, "Locktown", alice.getUniqueId());
        assertNull(((Gui) top(bob).getHolder()).actions.get(14), "can't kick the owner");
        plugin.menu.pages.treasury(alice, town);
        assertNotNull(((Gui) top(alice).getHolder()).actions.get(14), "the owner can withdraw");
    }

    @Test void outpostFromTheHubShowsCostAndConfirms() {
        plugin.settlements.settings(plugin.settlements.settings().withStart("city")); // a camp has no lots, so no lot button
        alice.performCommand("c create Postville");
        alice.teleport(new Location(alice.getWorld(), 8 + 16 * 8, 61, 8));
        plugin.menu.open(alice);
        assertEquals(Material.CAMPFIRE, top(alice).getItem(20).getType(), "outpost button in the wilderness");
        click(alice, 20);
        assertEquals("Confirm", title(alice));
        String lore = text(top(alice).getItem(4).getItemMeta().lore().getFirst());
        assertTrue(lore.contains("500.00"), lore);
        alice.teleport(new Location(alice.getWorld(), 8, 61, 8));
        plugin.menu.open(alice);
        assertEquals(Material.OAK_SIGN, top(alice).getItem(20).getType(), "inside the city slot 20 is This lot");
    }
}