package dev.abex.gov.bukkit.menu;

import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** Asks a menu user for one line of text (a city name or an amount). The next chat line is the answer, not a chat message. */
public final class ChatPrompt implements Listener {
    static final long TIMEOUT_MS = 60_000;

    private record Pending(Consumer<String> answer, long expires) {}

    private final Plugin plugin;
    private final BiConsumer<Player, String> say;
    private final Map<UUID, Pending> pending = new ConcurrentHashMap<>();

    /** say: sends an info line with the plugin's chat prefix. */
    public ChatPrompt(Plugin plugin, BiConsumer<Player, String> say) { this.plugin = plugin; this.say = say; }

    public void ask(Player p, String question, Consumer<String> answer) {
        p.closeInventory();
        pending.put(p.getUniqueId(), new Pending(answer, System.currentTimeMillis() + TIMEOUT_MS));
        say.accept(p, question + " Type it in chat, or type cancel.");
    }

    public boolean waiting(Player p) {
        Pending w = pending.get(p.getUniqueId());
        return w != null && w.expires > System.currentTimeMillis();
    }

    /** The player's chat line; returns true when it was taken as an answer. Runs the answer on the main thread. */
    public boolean offer(Player p, String text) {
        Pending w = pending.remove(p.getUniqueId());
        if (w == null || w.expires <= System.currentTimeMillis()) return false;
        String line = text.trim();
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (line.isEmpty() || line.equalsIgnoreCase("cancel")) say.accept(p, "Cancelled.");
            else w.answer.accept(line);
        });
        return true;
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void chat(AsyncChatEvent e) {
        if (!pending.containsKey(e.getPlayer().getUniqueId())) return;
        if (offer(e.getPlayer(), PlainTextComponentSerializer.plainText().serialize(e.message()))) e.setCancelled(true);
    }

    @EventHandler public void quit(PlayerQuitEvent e) { pending.remove(e.getPlayer().getUniqueId()); }
}
