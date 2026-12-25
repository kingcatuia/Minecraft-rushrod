package vn.uiacat.umcp.paper.tools;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Decides whether the {@code run_command} tool may dispatch a command to the console.
 *
 * <p>The model is an allow-list, not a deny-list: with the default (empty) list nothing is allowed. An entry is a
 * sequence of whole words and matches commands that start with those words ("time set" allows "time set day" but
 * neither "time add 5" nor "time setx"). There are no wildcards, so "*" is just a word no command has. On top of the
 * allow-list sits a short hard-deny list for commands that would bypass it or hand out privileges (execute, function
 * and "return run" run arbitrary commands, op grants everything, stop shuts the server down). An admin who writes
 * "execute" into the allow-list by mistake still does not get it.
 *
 * <p>A command must also not be a way around the block and item deny-lists of {@link BlockPolicy}: outside pure chat
 * commands, one that names a forbidden block or item (a command block, for instance), or uses a string escape that
 * could hide such a name, is refused. This is a check on the text, not a sandbox; the allow-list is the boundary.
 *
 * <p>Matching ignores case and any "namespace:" prefix of the command name; the command that is dispatched keeps
 * exactly the case the model wrote (player names and message texts are case-sensitive).
 */
public final class CommandPolicy {
    /** First words (without any "namespace:" prefix) that are refused whatever the allow-list says. */
    public static final Set<String> HARD_DENIED = Set.of(
            "umcp", "op", "deop", "stop", "restart", "reload", "rl", "execute", "function", "datapack",
            "whitelist", "ban", "ban-ip", "pardon", "pardon-ip",
            // these run other commands or functions too
            "return", "schedule", "debug", "sudo", "esudo");

    /**
     * Commands that show the sender's name to players ("[name] hi", "* name waves", "name whispers to you: hi").
     * The sender the server offers for capturing output is always called "FeedbackForwardingSender", so these run
     * as the console ("Server") even when capture is on.
     */
    private static final Set<String> NAMES_THE_SENDER = Set.of("say", "me", "msg", "tell", "w", "teammsg", "tm");

    /** Commands that only show text, so naming a forbidden block in them does no harm. */
    private static final Set<String> TEXT_ONLY = Set.of(
            "say", "me", "msg", "tell", "w", "teammsg", "tm", "tellraw", "title");

    private static final Pattern WORD = Pattern.compile("[a-z0-9_]+");
    /** Unicode, hex and named escapes inside quoted NBT strings can spell a name without showing it. */
    private static final Pattern STRING_ESCAPE = Pattern.compile("\\\\[uUxN]");

    public static final int MAX_LENGTH = 256;

    /** The verdict. {@code command} is what to dispatch (no leading slash, single spaces, original case). */
    public record Decision(boolean allowed, String command, String reason) {
        static Decision no(String reason) {
            return new Decision(false, null, reason);
        }
    }

    private final List<String[]> allowed = new ArrayList<>();
    private final Set<String> forbiddenNames = new HashSet<>(BlockPolicy.BASE_DENIED);

    public CommandPolicy(List<String> allowList) {
        this(allowList, Set.of());
    }

    /** {@code extraDenied}: the blocks and items the configuration adds to the built-in deny-list. */
    public CommandPolicy(List<String> allowList, Set<String> extraDenied) {
        for (String name : extraDenied) {
            forbiddenNames.add(name.substring(name.lastIndexOf(':') + 1).toLowerCase(Locale.ROOT));
        }
        for (String entry : allowList) {
            String[] words = lowerWords(split(entry));
            if (words.length > 0) {
                allowed.add(words);
            }
        }
    }

    public boolean isEmpty() {
        return allowed.isEmpty();
    }

    public Decision check(String raw) {
        if (raw == null || raw.isBlank()) {
            return Decision.no("the command is empty");
        }
        if (raw.length() > MAX_LENGTH) {
            return Decision.no("the command is longer than " + MAX_LENGTH + " characters");
        }
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c != ' ' && (Character.isISOControl(c) || Character.isWhitespace(c) || Character.isSpaceChar(c))) {
                return Decision.no("the command contains a control, line-break or unusual space character");
            }
        }
        String[] original = split(raw);
        if (original.length == 0) {
            return Decision.no("the command is empty");
        }
        String[] lower = lowerWords(original);
        String root = lower[0];
        if (root.isEmpty()) {
            return Decision.no("the command name is empty");
        }
        if (HARD_DENIED.contains(root)) {
            return Decision.no("'" + root + "' can never be run through this tool");
        }
        if (!TEXT_ONLY.contains(root)) {
            if (STRING_ESCAPE.matcher(raw).find()) {
                return Decision.no("string escapes such as \\u or \\x can never be used through this tool");
            }
            Matcher word = WORD.matcher(raw.toLowerCase(Locale.ROOT));
            while (word.find()) {
                if (forbiddenNames.contains(word.group())) {
                    return Decision.no("a command naming '" + word.group() + "' can never be run through this tool");
                }
            }
        }
        if (allowed.isEmpty()) {
            return Decision.no("no commands are allowed: an admin must list them in tools.run-command.allowed");
        }
        for (String[] entry : allowed) {
            if (startsWith(lower, entry)) {
                return new Decision(true, String.join(" ", original), null);
            }
        }
        return Decision.no("this command is not in tools.run-command.allowed");
    }

    /** Whether players would see the sender's name in what {@code command} (as approved by {@link #check}) says. */
    public static boolean namesTheSender(String command) {
        String[] words = lowerWords(split(command));
        return words.length > 0 && NAMES_THE_SENDER.contains(words[0]);
    }

    private static boolean startsWith(String[] command, String[] prefix) {
        if (command.length < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if (!command[i].equals(prefix[i])) {
                return false;
            }
        }
        return true;
    }

    /** The words as written, without the leading slash and with runs of spaces collapsed. */
    static String[] split(String text) {
        String t = text == null ? "" : text.strip();
        if (t.startsWith("/")) {
            t = t.substring(1).stripLeading();
        }
        return t.isEmpty() ? new String[0] : t.split(" +");
    }

    /** Lower-case copy; the command name loses its "namespace:" part ("minecraft:execute" is "execute"). */
    static String[] lowerWords(String[] original) {
        String[] out = new String[original.length];
        for (int i = 0; i < original.length; i++) {
            out[i] = original[i].toLowerCase(Locale.ROOT);
        }
        if (out.length > 0) {
            int colon = out[0].lastIndexOf(':');
            if (colon >= 0) {
                out[0] = out[0].substring(colon + 1);
            }
        }
        return out;
    }
}
