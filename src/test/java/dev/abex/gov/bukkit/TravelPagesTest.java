package dev.abex.gov.bukkit;

import dev.abex.gov.bukkit.menu.Gui;
import dev.abex.gov.bukkit.menu.TravelPages;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.*;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Travel pages over EssentialsX: homes, warps and teleport requests by clicks, read from a fake Essentials data folder; locked buttons say why. */
class TravelPagesTest {
    ServerMock server; GovPlugin plugin; PlayerMock alice, bob, cara; TravelPages travel;
    final List<String> sent = new ArrayList<>();
    @TempDir Path ess;

    static final String[] ALL = {"essentials.home", "essentials.sethome", "essentials.delhome", "essentials.warp", "essentials.tpa",
            "essentials.tpahere", "essentials.tpaccept", "essentials.tpdeny", "essentials.back"};

    @BeforeEach void setup() throws Exception {
        server = MockBukkit.mock();
        var world = server.addSimpleWorld("world");
        alice = TestPlayers.add(server, "Alice");
        bob = TestPlayers.add(server, "Bob");
        cara = TestPlayers.add(server, "Cara");
        for (var p : new PlayerMock[]{alice, bob, cara}) p.teleport(new Location(world, 8, 61, 8));
        plugin = MockBukkit.load(GovPlugin.class);
        travel = plugin.menu.travelPages;
        Files.createDirectories(ess.resolve("userdata"));
        Files.createDirectories(ess.resolve("warps"));
        Files.writeString(ess.resolve("userdata").resolve(alice.getUniqueId() + ".yml"), """
                money: '10.0'
                homes:
                  base:
                    world: 429a40e5-79d8-4558-bfd8-69de84beff4b
                    world-name: world
                    x: 120.5
                    y: 64.0
                    z: -30.5
                    yaw: 0.0
                    pitch: 0.0
                  farm:
                    world-name: world_nether
                    x: 5.0
                    y: 70.0
                    z: 9.0
                """);
        Files.writeString(ess.resolve("warps").resolve("spawn.yml"), "name: Spawn\nworld-name: world\nx: 0.0\ny: 64.0\nz: 0.0\n");
        Files.writeString(ess.resolve("warps").resolve("market.yml"), "world-name: world\nx: 1.0\ny: 64.0\nz: 1.0\n");
        Files.writeString(ess.resolve("warps").resolve("notes.txt"), "not a warp");
        File dir = ess.toFile();
        travel.folder = () -> dir;
        travel.command = (p, c) -> sent.add(p.getName() + ": /" + c);
        travel.pendingFrom = p -> "";
        drain(alice);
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

    void grant(PlayerMock p, String... nodes) { for (String n : nodes) p.addAttachment(plugin, n, true); }

    void travelPage(PlayerMock p) { plugin.menu.open(p); click(p, 38); assertEquals("Travel", title(p)); }

    @Test void hubShowsTravelOutsideAndInsideACityAndHidesItWithoutEssentials() {
        plugin.menu.open(alice);
        assertEquals("Travel", text(alice, 38));
        assertEquals(Material.ENDER_EYE, top(alice).getItem(38).getType());
        alice.performCommand("c create Northmark");
        plugin.menu.open(alice);
        assertEquals("Travel", text(alice, 38), "also inside a city");
        travel.folder = () -> null;
        plugin.menu.open(alice);
        assertNull(top(alice).getItem(38), "no Essentials, no button");
    }

    @Test void travelPageShowsCountsAndSendsTheFirstVisitTip() {
        grant(alice, ALL);
        travelPage(alice);
        assertTrue(lore(alice, 10).contains("2 homes"), lore(alice, 10));
        assertTrue(lore(alice, 12).contains("2 warps"), lore(alice, 12));
        String m = String.join("\n", messages(alice));
        assertTrue(m.contains("your homes, the server warps and teleport requests"), m);
        click(alice, 16);
        assertEquals(List.of("Alice: /back"), sent);
        travelPage(alice);
        click(alice, 18);
        assertEquals("V Cities", title(alice), "Back returns to the hub");
    }

    List<String> messages(PlayerMock p) { List<String> out = new ArrayList<>(); String m; while ((m = p.nextMessage()) != null) out.add(m); return out; }

    @Test void homesListReadsTheUserdataAndClickTeleports() {
        grant(alice, ALL);
        travelPage(alice);
        click(alice, 10);
        assertEquals("Your homes", title(alice));
        assertEquals("base", text(alice, 0));
        assertEquals("farm", text(alice, 1));
        assertEquals("Delete base", text(alice, 9));
        assertTrue(lore(alice, 0).contains("world, x 120 y 64 z -31"), lore(alice, 0));
        assertTrue(lore(alice, 1).contains("world_nether"), lore(alice, 1));
        click(alice, 1);
        assertEquals(List.of("Alice: /home farm"), sent);
    }

    @Test void deletingAHomeAsksFirst() {
        grant(alice, ALL);
        travel.homes(alice, 0);
        click(alice, slotNamed(alice, "Delete base"));
        assertEquals("Confirm", title(alice));
        assertTrue(sent.isEmpty(), "nothing deleted before the confirm");
        click(alice, 15);
        assertEquals("Your homes", title(alice), "Back returns to the homes");
        click(alice, slotNamed(alice, "Delete base"));
        click(alice, 11);
        assertEquals(List.of("Alice: /delhome base"), sent);
    }

    @Test void setAHomeTakesTheNameFromChat() {
        grant(alice, ALL);
        travel.homes(alice, 0);
        click(alice, slotNamed(alice, "Set a home here"));
        assertTrue(plugin.menu.pages.prompt.waiting(alice));
        assertTrue(plugin.menu.pages.prompt.offer(alice, "mine  extra words"));
        server.getScheduler().performOneTick();
        assertEquals(List.of("Alice: /sethome mine"), sent);
        travel.homes(alice, 0);
        click(alice, slotNamed(alice, "Set a home here"));
        drain(alice);
        plugin.menu.pages.prompt.offer(alice, "bad!name");
        server.getScheduler().performOneTick();
        assertEquals(1, sent.size(), "a bad name sends nothing");
        assertTrue(String.join("\n", messages(alice)).contains("one word of letters"));
    }

    @Test void aPlayerWithNoHomesSeesTheEmptyNote() {
        grant(bob, ALL);
        travel.homes(bob, 0);
        assertEquals("No homes yet", text(bob, 22));
        assertNull(top(bob).getItem(0));
    }

    @Test void manyHomesArePaged() throws Exception {
        StringBuilder y = new StringBuilder("homes:\n");
        for (int i = 0; i < 20; i++) y.append("  h").append(String.format("%02d", i)).append(":\n    world-name: world\n    x: 1.0\n    y: 2.0\n    z: 3.0\n");
        Files.writeString(ess.resolve("userdata").resolve(bob.getUniqueId() + ".yml"), y.toString());
        grant(bob, ALL);
        travel.homes(bob, 0);
        assertEquals("h00", text(bob, 0));
        assertEquals("h09", text(bob, 18), "second home row");
        assertEquals("Delete h09", text(bob, 27));
        click(bob, 50);
        assertEquals("h18", text(bob, 0));
        assertEquals("h19", text(bob, 1));
        assertNull(top(bob).getItem(2));
        click(bob, 48);
        assertEquals("h00", text(bob, 0));
    }

    @Test void withoutPermissionsButtonsAreLockedWithTheReason() {
        travelPage(alice);
        assertTrue(lore(alice, 10).contains("essentials.home"), lore(alice, 10));
        assertTrue(lore(alice, 12).contains("essentials.warp"), lore(alice, 12));
        assertTrue(lore(alice, 16).contains("essentials.back"), lore(alice, 16));
        click(alice, 10);
        click(alice, 16);
        assertEquals("Travel", title(alice), "locked buttons do nothing");
        assertTrue(sent.isEmpty());
        grant(alice, "essentials.home");
        travel.homes(alice, 0);
        assertTrue(lore(alice, slotNamed(alice, "Delete base")).contains("essentials.delhome"));
        assertTrue(lore(alice, slotNamed(alice, "Set a home here")).contains("essentials.sethome"));
        click(alice, slotNamed(alice, "Delete base"));
        assertEquals("Your homes", title(alice));
        click(alice, 0);
        assertEquals(List.of("Alice: /home base"), sent);
    }

    @Test void warpsListReadsTheWarpsFolderAndClickWarps() {
        grant(alice, ALL);
        travelPage(alice);
        click(alice, 12);
        assertEquals("Warps", title(alice));
        assertEquals("market", text(alice, 0), "file name when the file has no name");
        assertEquals("Spawn", text(alice, 1), "the name inside the file");
        assertNull(top(alice).getItem(2), "only .yml files");
        click(alice, 1);
        assertEquals(List.of("Alice: /warp Spawn"), sent);
    }

    @Test void perWarpPermissionLocksWarpsTheMemberCannotUse() throws Exception {
        Files.writeString(ess.resolve("config.yml"), "per-warp-permission: true\n");
        grant(alice, "essentials.warp", "essentials.warps.market");
        travel.warps(alice, 0);
        assertTrue(lore(alice, slotNamed(alice, "Spawn")).contains("essentials.warps.Spawn"), lore(alice, 1));
        click(alice, slotNamed(alice, "Spawn"));
        assertTrue(sent.isEmpty());
        click(alice, slotNamed(alice, "market"));
        assertEquals(List.of("Alice: /warp market"), sent);
    }

    @Test void turnedOffCommandsAreLockedWithTheReason() throws Exception {
        Files.writeString(ess.resolve("config.yml"), "disabled-commands:\n  - back\n  - tpahere\n");
        grant(alice, ALL);
        travelPage(alice);
        assertTrue(lore(alice, 16).contains("turned off"), lore(alice, 16));
        click(alice, 14);
        assertTrue(lore(alice, 11).contains("turned off"), lore(alice, 11));
        assertEquals("Go to a player", text(alice, 10));
        assertFalse(lore(alice, 10).contains("turned off"));
    }

    @Test void teleportRequestPickerSendsTpaAndTpahere() {
        grant(alice, ALL);
        travelPage(alice);
        click(alice, 14);
        assertEquals("Teleport requests", title(alice));
        click(alice, 10);
        assertEquals("Go to which player", title(alice));
        assertEquals("Bob", text(alice, 0));
        assertEquals("Cara", text(alice, 1));
        assertNull(top(alice).getItem(2), "not yourself");
        assertEquals(Material.PLAYER_HEAD, top(alice).getItem(0).getType());
        click(alice, 1);
        assertEquals(List.of("Alice: /tpa Cara"), sent);
        travel.requests(alice);
        click(alice, 11);
        assertEquals("Bring which player", title(alice));
        click(alice, 0);
        assertEquals("Alice: /tpahere Bob", sent.getLast());
        travel.requests(alice);
        click(alice, 10);
        click(alice, 45);
        assertEquals("Teleport requests", title(alice), "Back returns to the requests page");
    }

    @Test void acceptAndDenyNameTheSender() {
        grant(alice, ALL);
        travel.requests(alice);
        assertTrue(lore(alice, 14).contains("No request waiting"), lore(alice, 14));
        travel.pendingFrom = p -> "Bob";
        travel.requests(alice);
        assertTrue(lore(alice, 14).contains("Request from Bob"), lore(alice, 14));
        click(alice, 14);
        travel.requests(alice);
        click(alice, 15);
        assertEquals(List.of("Alice: /tpaccept", "Alice: /tpdeny"), sent);
        travel.pendingFrom = p -> null;
        travel.requests(bob);
        assertTrue(lore(bob, 14).contains("essentials.tpaccept"), "bob has no permission: " + lore(bob, 14));
    }

    @Test void withoutEssentialsTheListsAreEmpty() {
        TravelPages fresh = new TravelPages(plugin.menu, plugin.menu.pages);
        assertFalse(fresh.installed(), "no Essentials plugin in the test server");
        assertNull(fresh.pendingFrom.apply(alice));
        assertTrue(fresh.homes(alice.getUniqueId()).isEmpty());
        assertTrue(fresh.warps().isEmpty());
    }
}
