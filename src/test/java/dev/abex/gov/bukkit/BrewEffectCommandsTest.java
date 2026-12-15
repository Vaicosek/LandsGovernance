package dev.abex.gov.bukkit;

import org.bukkit.command.BlockCommandSender;
import org.bukkit.entity.ElderGuardian;
import org.bukkit.permissions.PermissionDefault;
import org.junit.jupiter.api.*;
import org.mockbukkit.mockbukkit.*;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class BrewEffectCommandsTest {
    ServerMock server;
    GovPlugin plugin;
    PlayerMock player;
    BrewEffectCommands commands;

    @BeforeEach void setup() {
        server = MockBukkit.mock();
        server.addSimpleWorld("world");
        player = TestPlayers.add(server);
        plugin = MockBukkit.load(GovPlugin.class);
        commands = (BrewEffectCommands) plugin.getCommand("brewxp").getExecutor();
        while (player.nextMessage() != null) { }
        while (server.getConsoleSender().nextMessage() != null) { }
    }

    @AfterEach void cleanup() { MockBukkit.unmock(); }

    void run(String command) { assertTrue(server.dispatchCommand(server.getConsoleSender(), command)); }

    @Test void eachBrewKindTipsOnceWhenItsCommandFires() {
        run("brewxp " + player.getName() + " 0");
        assertNull(player.nextMessage());
        run("brewxp " + player.getName() + " 1");
        assertTrue(player.nextMessage().contains("XP brews give you experience toward new levels."));
        run("brewxp " + player.getName() + " 1");
        assertNull(player.nextMessage());
        // Exercise the real command hook without MockBukkit's unsupported guardian spawn.
        plugin.getConfig().set("brew-effects.max-guardians", 1);
        commands.track(player.getUniqueId(), guardian(new AtomicBoolean()));
        run("brewguardian " + player.getName());
        assertTrue(player.nextMessage().contains("A guardian brew summons an Elder Guardian near you."));
        run("brewguardian " + player.getName());
        assertNull(player.nextMessage());
    }

    @Test void consoleGrantsPointsAndPermissionDefaultsToNobody() {
        assertEquals(PermissionDefault.FALSE,
                server.getPluginManager().getPermission("cities.brew-effects").getDefault());
        int before = player.getTotalExperience();
        run("brewxp " + player.getName() + " 1395");
        assertEquals(before + 1395, player.getTotalExperience());
        assertEquals("Added 1395 XP points to " + player.getName() + ".", server.getConsoleSender().nextMessage());
    }

    @Test void evenOperatorsWithExplicitPermissionAreRefusedBeforeParsing() {
        for (boolean op : List.of(false, true)) {
            player.setOp(op);
            player.addAttachment(plugin, "cities.brew-effects", true);
            for (String name : List.of("brewxp", "brewguardian")) {
                assertTrue(server.dispatchCommand(player, name));
                assertEquals("You do not have permission.", player.nextMessage());
            }
        }
        assertEquals(0, player.getTotalExperience());
    }

    @Test void commandBlockDoesNotNeedPermission() {
        List<String> messages = new ArrayList<>();
        BlockCommandSender block = (BlockCommandSender) Proxy.newProxyInstance(
                BlockCommandSender.class.getClassLoader(), new Class<?>[]{BlockCommandSender.class}, (proxy, method, args) -> {
                    if (method.getName().equals("sendMessage")) { messages.add((String) args[0]); return null; }
                    if (method.getReturnType() == boolean.class) return false;
                    return null;
                });
        assertTrue(plugin.getCommand("brewxp").execute(block, "brewxp", new String[]{player.getName(), "1"}));
        assertEquals(1, player.getTotalExperience());
        assertEquals(List.of("Added 1 XP points to " + player.getName() + "."), messages);
    }

    @Test void invalidAndOverCapAmountsNeverGrantPartialXp() {
        for (String amount : List.of("0", "-1", "5001", "100001", "2147483648", "1.5", "oops"))
            run("brewxp " + player.getName() + " " + amount);
        assertEquals(0, player.getTotalExperience());
        run("brewxp " + player.getName() + " 5000");
        assertEquals(5000, player.getTotalExperience());
        plugin.getConfig().set("brew-effects.max-xp", 100);
        run("brewxp " + player.getName() + " 101");
        assertEquals(5000, player.getTotalExperience());
        run("brewxp " + player.getName() + " 100");
        assertEquals(5100, player.getTotalExperience());
        plugin.getConfig().set("brew-effects.max-xp", 200000);
        run("brewxp " + player.getName() + " 100001");
        assertEquals(5100, player.getTotalExperience());
        run("brewxp " + player.getName() + " 100000");
        assertEquals(105100, player.getTotalExperience());
    }

    @Test void offlineTargetsAndMissingArgumentsAreRefused() {
        run("brewxp NobodyOnline 1395");
        assertEquals("Player is offline.", server.getConsoleSender().nextMessage());
        run("brewguardian NobodyOnline");
        assertEquals("Player is offline.", server.getConsoleSender().nextMessage());
        run("brewxp");
        assertEquals("Usage: /brewxp <player> <amount>", server.getConsoleSender().nextMessage());
        run("brewguardian");
        assertEquals("Usage: /brewguardian <player>", server.getConsoleSender().nextMessage());
        assertEquals(0, player.getTotalExperience());
    }

    // MockBukkit does not implement every ElderGuardian/world-spawn operation.
    // Exercise the actual scheduler and command duplicate gate with a minimal entity double.
    ElderGuardian guardian(AtomicBoolean removed) {
        return (ElderGuardian) Proxy.newProxyInstance(ElderGuardian.class.getClassLoader(),
                new Class<?>[]{ElderGuardian.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "remove" -> { removed.set(true); yield null; }
                    case "isDead" -> removed.get();
                    case "isValid" -> !removed.get();
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    @Test void everyDrinkAddsAGuardianAndDefaultTimerExpiresAt600Seconds() {
        var first = new AtomicBoolean();
        var second = new AtomicBoolean();
        commands.track(player.getUniqueId(), guardian(first));
        commands.track(player.getUniqueId(), guardian(second));
        server.getScheduler().performTicks(11999);
        assertFalse(first.get());
        assertFalse(second.get());
        server.getScheduler().performTicks(1);
        assertTrue(first.get());
        assertTrue(second.get());
    }

    @Test void maxGuardiansConfigRefusesAboveTheCap() {
        plugin.getConfig().set("brew-effects.max-guardians", 1);
        commands.track(player.getUniqueId(), guardian(new AtomicBoolean()));
        run("brewguardian " + player.getName());
        assertEquals("Player already has 1 brew guardians alive.", server.getConsoleSender().nextMessage());
    }

    @Test void configuredTimerAndDisableCleanupRemoveSummons() {
        plugin.getConfig().set("brew-effects.guardian-seconds", 2);
        var first = new AtomicBoolean();
        commands.track(player.getUniqueId(), guardian(first));
        server.getScheduler().performTicks(39);
        assertFalse(first.get());
        server.getScheduler().performTicks(1);
        assertTrue(first.get());
        var second = new AtomicBoolean();
        commands.track(player.getUniqueId(), guardian(second));
        server.getPluginManager().disablePlugin(plugin);
        assertTrue(second.get());
    }
}
