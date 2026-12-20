package vn.uiacat.umcp.paper;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;

/**
 * Builds the components the plugin shows. Only plain text goes in: nothing here parses markup, so text that came from
 * outside (an AI answer, a tool name, a client name) can never add colours, click actions or hover text of its own.
 */
public final class Say {
    private static final Component PREFIX = Component.text("[UMCP] ", NamedTextColor.GOLD);
    private static final Component AI_PREFIX = Component.text("[AI] ", NamedTextColor.AQUA);

    private Say() {
    }

    /** A line of the plugin's own output. */
    public static Component line(NamedTextColor color, String text) {
        return Component.text().append(PREFIX).append(Component.text(text, color)).build();
    }

    /** A line that copies {@code value} to the clipboard when it is clicked. */
    public static Component copyable(NamedTextColor color, String text, String value, String hover) {
        return line(color, text)
                .clickEvent(ClickEvent.copyToClipboard(value))
                .hoverEvent(HoverEvent.showText(Component.text(hover, NamedTextColor.GRAY)));
    }

    /**
     * A button that puts a command into the player's chat box. It only suggests: nothing runs until the player
     * presses Enter, so a stray click can never approve anything.
     */
    public static Component suggestButton(String label, NamedTextColor color, String command, String hover) {
        return Component.text(label, color)
                .clickEvent(ClickEvent.suggestCommand(command))
                .hoverEvent(HoverEvent.showText(Component.text(hover, NamedTextColor.GRAY)));
    }

    /** One line of an AI answer. */
    public static Component aiLine(String text) {
        return Component.text().append(AI_PREFIX).append(Component.text(text, NamedTextColor.WHITE)).build();
    }

    /** A note about an AI answer (tools used, shortened, stopped). */
    public static Component aiNote(String text) {
        return Component.text().append(AI_PREFIX).append(Component.text(text, NamedTextColor.GRAY)).build();
    }

    /** Why an AI request did not produce an answer. */
    public static Component aiProblem(String text) {
        return Component.text().append(AI_PREFIX).append(Component.text(text, NamedTextColor.RED)).build();
    }

    /** The player's own question as the chat would have shown it. */
    public static Component echo(String playerName, String message) {
        return Component.text("<" + playerName + "> ", NamedTextColor.GRAY)
                .append(Component.text(message, NamedTextColor.WHITE));
    }

    /** A plain line for the action bar. */
    public static Component bar(String text) {
        return Component.text(text, NamedTextColor.AQUA);
    }

    /** One plugin line made of two parts, for example two buttons. */
    public static Component row(Component a, Component b) {
        return Component.text().append(PREFIX).append(a).append(Component.text(" ")).append(b).build();
    }
}
