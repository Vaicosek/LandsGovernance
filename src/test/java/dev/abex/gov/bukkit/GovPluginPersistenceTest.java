package dev.abex.gov.bukkit;

import dev.abex.gov.core.*;
import java.nio.file.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.mockbukkit.mockbukkit.*;
import static org.junit.jupiter.api.Assertions.*;

class GovPluginPersistenceTest {
    ServerMock server;
    GovPlugin plugin;
    GovData data;
    Path file;
    JsonStore store;

    @BeforeEach void setup() throws Exception {
        server = MockBukkit.mock();
        plugin = MockBukkit.load(GovPlugin.class);
        plugin.settlements.settings(plugin.settlements.settings().withStart("city"));
        var field = GovPlugin.class.getDeclaredField("data");
        field.setAccessible(true);
        data = (GovData) field.get(plugin);
        file = plugin.getDataFolder().toPath().resolve("data.json");
        store = new JsonStore(file);
    }

    @AfterEach void cleanup() { MockBukkit.unmock(); }

    ExecutorService writer() throws Exception {
        var field = GovPlugin.class.getDeclaredField("writer");
        field.setAccessible(true);
        return (ExecutorService) field.get(plugin);
    }

    void awaitWriter() throws Exception {
        writer().submit(() -> {}).get(5, TimeUnit.SECONDS);
    }

    @Test void manySavesWait100TicksThenWriteCurrentDataExactlyOnce() throws Exception {
        data.salt = "baseline";
        assertTrue(plugin.saveForEdits());
        data.salt = "early";
        for (int i = 0; i < 100; i++) plugin.save();
        server.getScheduler().performTicks(99);
        assertEquals("baseline", store.load().salt);
        assertFalse(Files.exists(file.resolveSibling("data.json.bak")));
        data.salt = "at-flush";
        server.getScheduler().performTicks(1);
        awaitWriter();
        assertEquals("at-flush", store.load().salt);
        server.getScheduler().performTicks(100);
        awaitWriter();
        assertEquals("baseline", new JsonStore(file.resolveSibling("data.json.bak")).load().salt);
    }

    @Test void journaledMoneyEditsAreCoalescedIntoOneWriteWithinFiveTicks() throws Exception {
        data.salt = "baseline";
        assertTrue(plugin.saveForEdits());
        data.salt = "after-deposits";
        for (int i = 0; i < 40; i++) plugin.saveSoon();
        assertEquals("baseline", store.load().salt, "saveSoon must not write synchronously");
        server.getScheduler().performTicks(4);
        awaitWriter();
        assertEquals("baseline", store.load().salt);
        server.getScheduler().performTicks(1);
        awaitWriter();
        assertEquals("after-deposits", store.load().salt);
    }

    @Test void nothingIsWrittenBeforeFirstFlush() {
        plugin.save();
        server.getScheduler().performTicks(99);
        assertFalse(Files.exists(file));
    }

    @Test void failedWriteRefusesBadFileAndRetriesWithoutAnotherSaveCall() throws Exception {
        Files.writeString(file, "{broken");
        data.salt = "retry";
        plugin.save();
        server.getScheduler().performTicks(100);
        awaitWriter();
        assertEquals("{broken", Files.readString(file));
        Files.writeString(file, "{}");
        server.getScheduler().performTicks(100);
        awaitWriter();
        assertEquals("retry", store.load().salt);
    }

    @Test void pendingFlushDoesNotDelayDurableEditSave() throws Exception {
        data.salt = "edit";
        plugin.save();
        assertTrue(plugin.saveForEdits());
        assertEquals("edit", store.load().salt);
        server.getScheduler().performTicks(100);
        awaitWriter();
        assertFalse(Files.exists(file.resolveSibling("data.json.bak")));
    }

    @Test void queuedSnapshotIsImmutableAndEditSaveWaitsForWriter() throws Exception {
        CountDownLatch blocked = new CountDownLatch(1), release = new CountDownLatch(1);
        writer().submit(() -> {
            blocked.countDown();
            try { release.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        });
        assertTrue(blocked.await(5, TimeUnit.SECONDS));
        try {
            data.salt = "snapshot";
            server.getScheduler().performTicks(100);
            data.salt = "edit";
            // Release from another thread while saveForEdits waits on the calling/main thread.
            CompletableFuture<Void> unblock = CompletableFuture.runAsync(() -> release.countDown());
            assertTrue(plugin.saveForEdits());
            unblock.get(5, TimeUnit.SECONDS);
            assertEquals("edit", store.load().salt);
            assertEquals("snapshot", new JsonStore(file.resolveSibling("data.json.bak")).load().salt);
        } finally { release.countDown(); }
    }

    @Test void disableDrainsQueuedSnapshotAndSavesLastMomentChange() throws Exception {
        data.salt = "queued";
        server.getScheduler().performTicks(100);
        data.salt = "just-before-stop";
        plugin.save();
        server.getPluginManager().disablePlugin(plugin);
        assertEquals("just-before-stop", store.load().salt);
        assertEquals("queued", new JsonStore(file.resolveSibling("data.json.bak")).load().salt);
        assertTrue(writer().isTerminated());
    }

    @Test void failedSynchronousSaveReturnsFalseAndRetries() throws Exception {
        Files.writeString(file, "null");
        data.salt = "edit-retry";
        assertFalse(plugin.saveForEdits());
        assertEquals("null", Files.readString(file));
        Files.writeString(file, "{}");
        server.getScheduler().performTicks(100);
        awaitWriter();
        assertEquals("edit-retry", store.load().salt);
    }

    @Test void saleWatermarkPublishesOnlySuccessfulSnapshotNotLiveCounter() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        writer().submit(() -> { try { release.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } });
        try {
            data.nextSaleId = 3; plugin.save(); server.getScheduler().performTicks(100);
            data.nextSaleId = 4; plugin.save();
            assertEquals(0, plugin.durableSaleId());
        } finally { release.countDown(); }
        awaitWriter(); assertEquals(2, plugin.durableSaleId());
        assertEquals(3, store.load().nextSaleId);
        assertTrue(plugin.saveForEdits()); assertEquals(3, plugin.durableSaleId());
    }
    @Test void failedWriteDoesNotPublishSaleWatermark() throws Exception {
        Files.writeString(file, "null"); data.nextSaleId = 7;
        assertFalse(plugin.saveForEdits()); assertEquals(0, plugin.durableSaleId());
        Files.writeString(file, "{}"); server.getScheduler().performTicks(100); awaitWriter();
        assertEquals(6, plugin.durableSaleId());
    }
    @Test void createAndMoneyCommandsSaveImmediately() throws Exception {
        var player = TestPlayers.add(server);
        var world = server.addSimpleWorld("commands");
        player.teleport(new org.bukkit.Location(world, 1, 70, 1));
        assertTrue(player.performCommand("c create Home"));
        assertTrue(Files.exists(file)); assertTrue(store.load().lands.containsKey("home"), "a new city is durable at once so a deposit into it is never orphaned");
        assertTrue(player.performCommand("c delete"));
        assertTrue(Files.exists(file)); assertTrue(store.load().lands.isEmpty());
    }


    /** Deposits and withdrawals are coalesced (the money journal covers the gap): data.json follows within 5 ticks. */
    void settle() throws Exception { server.getScheduler().performTicks(5); awaitWriter(); }

    @Test void cityEstateAndRealmMoneyCommandsAreDurableBeforeReturning() throws Exception {
        var world = server.addSimpleWorld("money"); var player = TestPlayers.add(server);
        player.teleport(new org.bukkit.Location(world,1,70,1));
        var bookField = GovPlugin.class.getDeclaredField("book"); bookField.setAccessible(true);
        LandBook book = (LandBook)bookField.get(plugin);
        var govField = GovPlugin.class.getDeclaredField("gov"); govField.setAccessible(true);
        ElectionService gov = (ElectionService)govField.get(plugin);
        EconomyPort money = new EconomyPort() {
            double balance = 1000;
            public double balance(java.util.UUID id) { return balance; }
            public boolean withdraw(java.util.UUID id,double amount) { balance -= amount; return true; }
            public void deposit(java.util.UUID id,double amount) { balance += amount; }
        };
        NativeLands lands = new NativeLands(book,java.util.UUID::toString,(n,m)->{});
        plugin.realms = new RealmService(data,book,gov,money,GovPlugin.realmSettings(plugin.getConfig()),
                RealmService.defaultRoles(),java.util.UUID::toString,(n,m)->{},m->{});
        plugin.realmCommands = new RealmCommands(plugin,book,plugin.realms);
        plugin.features = new Phase1(plugin,book,gov,lands,money);
        assertTrue(player.performCommand("c create Home"));
        assertTrue(player.performCommand("c deposit 10")); settle(); assertEquals(10,store.load().lands.get("home").balance);
        assertTrue(player.performCommand("c withdraw 1")); settle(); assertEquals(9,store.load().lands.get("home").balance);
        assertTrue(player.performCommand("c tax 2")); assertEquals(2,store.load().lands.get("home").tax);
        assertTrue(book.createEstate(player.getUniqueId(),"Estate",player.getUniqueId(),new Spot("money",1,70,1,0,0),0).ok());
        assertTrue(player.performCommand("c estate deposit 3")); settle(); assertEquals(3,store.load().lands.get("home").estates.get("estate").balance);
        assertTrue(player.performCommand("c estate withdraw 1")); settle(); assertEquals(2,store.load().lands.get("home").estates.get("estate").balance);
        assertTrue(player.performCommand("c estate delete")); assertTrue(store.load().lands.get("home").estates.isEmpty());
        Realm realm = new Realm(); realm.name="Union";realm.capital="Home";realm.ruler=player.getUniqueId();
        realm.cities.put("home",0L);data.realms.put("union",realm);
        assertTrue(player.performCommand("c realm deposit 4")); settle(); assertEquals(4,store.load().realms.get("union").balance);
        assertTrue(player.performCommand("c realm withdraw 1")); settle(); assertEquals(3,store.load().realms.get("union").balance);
        assertTrue(player.performCommand("c realm tax 2")); assertEquals(2,store.load().realms.get("union").pendingTax,"an increase waits 24 h and is saved as pending");
        assertTrue(player.performCommand("c realm delete")); assertTrue(store.load().realms.isEmpty());
        assertEquals(12,store.load().lands.get("home").balance);
        assertTrue(player.performCommand("c delete")); assertTrue(store.load().lands.isEmpty());
    }

}
