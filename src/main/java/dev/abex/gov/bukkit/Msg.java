package dev.abex.gov.bukkit;

import dev.abex.gov.core.Result;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.CommandSender;

final class Msg {
    private static final Component PREFIX = Component.text("V Cities ", NamedTextColor.GOLD);

    private Msg() {
    }

    static Component prefix() {
        return PREFIX;
    }

    static java.util.UUID testPlayer;
    static java.util.function.Consumer<String> testEcho;

    /** Set by the plugin: lets every message show the display names of renamed cities and realms. */
    static dev.abex.gov.core.LandBook names;
    static dev.abex.gov.core.RealmService nameRealms;

    static Component renamed(Component message) {
        if (names == null) return message;
        var swap = dev.abex.gov.core.Names.swaps(names, nameRealms);
        if (swap.isEmpty()) return message;
        return message.replaceText(net.kyori.adventure.text.TextReplacementConfig.builder().match(dev.abex.gov.core.Names.pattern(swap))
                .replacement((result, builder) -> builder.content(swap.get(result.group()))).build());
    }

    static void send(CommandSender recipient, Component message) {
        message = renamed(message);
        recipient.sendMessage(message);
        if (testEcho != null && recipient instanceof org.bukkit.entity.Player player
                && player.getUniqueId().equals(testPlayer))
            testEcho.accept(net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(message)
                    + links(message));
    }

    // Click targets aren't in the plain text, so the test echo appends them (the web link is one).
    private static String links(Component c) {
        StringBuilder out = new StringBuilder();
        ClickEvent click = c.clickEvent();
        if (click != null && click.action() == ClickEvent.Action.OPEN_URL) out.append(" <").append(((ClickEvent.Payload.Text) click.payload()).value()).append(">");
        for (Component child : c.children()) out.append(links(child));
        return out.toString();
    }

    static void send(CommandSender recipient, String message) {
        if (names != null) message = dev.abex.gov.core.Names.display(names, nameRealms, message);
        recipient.sendMessage(message);
        if (testEcho != null && recipient instanceof org.bukkit.entity.Player player
                && player.getUniqueId().equals(testPlayer)) testEcho.accept(message);
    }

    static Component info(String text) {
        return PREFIX.append(Component.text(text, NamedTextColor.GRAY));
    }

    /** Set during /c admin as: results are also shown to the staff member who ran it. */
    static CommandSender echo;

    static Component of(Result r) {
        Component c = PREFIX.append(Component.text(r.message(), r.ok() ? NamedTextColor.GREEN : NamedTextColor.RED));
        if (echo != null) send(echo, Component.text(r.ok() ? "  ok: " : "  NO: ").append(c));
        return c;
    }

    /** A clickable chat button that runs a command. */
    static Component button(String label, String command, String hover) {
        return Component.text("[" + label + "]", NamedTextColor.AQUA)
                .clickEvent(ClickEvent.runCommand(command))
                .hoverEvent(HoverEvent.showText(Component.text(hover)));
    }
}
