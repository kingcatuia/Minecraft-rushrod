package vn.uiacat.umcp.paper;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;
import vn.uiacat.umcp.core.auth.RotateScope;

/**
 * Parsing, permission rules and tab completion of the {@code /umcp} command, free of any Minecraft type so that all
 * of it is unit-tested. The Bukkit side only turns a parsed command into actions.
 */
public final class Cmd {
    public enum Sub {
        HELP, STATUS, CREDENTIALS, REGENERATE, REVOKE, RESTART, TOOLS, TEST, SESSIONS, EXPORT, PENDING, CONFIRM, DENY,
        CHAT
    }

    public enum ChatAction { INFO, STATUS, ON, OFF, CLEAR, PROVIDER }

    /**
     * A parsed command line. {@code arg} is the approval id, the player to clear or the provider id, where one was
     * given. If {@code error} is set, nothing else is meaningful and {@code errorArg} fills its placeholder.
     */
    public record Parsed(Sub sub, RotateScope scope, boolean confirm, String arg, ChatAction chat, Msg error,
                         String errorArg) {
        public boolean ok() {
            return error == null;
        }
    }

    /** Where tab completion gets live values from. Called on the main thread. */
    public interface Suggestions {
        List<String> pendingIds();

        List<String> providerIds();

        List<String> playerNames();
    }

    private static final List<String> SCOPE_WORDS = List.of("token", "endpoint", "all");

    private Cmd() {
    }

    public static Parsed parse(String[] args) {
        if (args == null || args.length == 0) {
            return of(Sub.HELP);
        }
        String word = args[0].toLowerCase(Locale.ROOT);
        switch (word) {
            case "help":
            case "?":
                return args.length == 1 ? of(Sub.HELP) : extra(args, 1);
            case "status":
                return noArguments(Sub.STATUS, args);
            case "credentials":
                return noArguments(Sub.CREDENTIALS, args);
            case "restart":
            case "reload":
                return noArguments(Sub.RESTART, args);
            case "tools":
                return noArguments(Sub.TOOLS, args);
            case "test":
                return noArguments(Sub.TEST, args);
            case "sessions":
                return noArguments(Sub.SESSIONS, args);
            case "export":
                return noArguments(Sub.EXPORT, args);
            case "pending":
                return noArguments(Sub.PENDING, args);
            case "regenerate":
                return rotation(Sub.REGENERATE, args);
            case "revoke":
                return rotation(Sub.REVOKE, args);
            case "confirm":
                return decision(Sub.CONFIRM, Msg.CONFIRM_USAGE, args);
            case "deny":
                return decision(Sub.DENY, Msg.DENY_USAGE, args);
            case "chat":
                return chat(args);
            default:
                return error(Msg.UNKNOWN_SUBCOMMAND, args[0]);
        }
    }

    /** May a sender with these permissions run this command? */
    public static boolean allowed(Parsed p, Predicate<String> has) {
        switch (p.sub()) {
            case HELP:
                return true;
            case STATUS:
            case RESTART:
            case TOOLS:
            case TEST:
            case SESSIONS:
                return has.test(Perm.ADMIN);
            case CREDENTIALS:
            case REGENERATE:
            case REVOKE:
            case EXPORT:
                return has.test(Perm.CREDENTIALS);
            case PENDING:
            case CONFIRM:
            case DENY:
                return has.test(Perm.CONFIRM);
            case CHAT:
                switch (p.chat()) {
                    case INFO:
                        return has.test(Perm.CHAT_USE) || has.test(Perm.CHAT_ADMIN);
                    case CLEAR:
                        return p.arg() == null ? has.test(Perm.CHAT_USE) || has.test(Perm.CHAT_ADMIN)
                                : has.test(Perm.CHAT_ADMIN);
                    default:
                        return has.test(Perm.CHAT_ADMIN);
                }
            default:
                return false;
        }
    }

    /** The sub-commands a sender with these permissions may run, in help order. */
    public static List<Sub> visible(Predicate<String> has) {
        List<Sub> out = new ArrayList<>();
        for (Sub s : Sub.values()) {
            if (s == Sub.HELP) {
                continue;
            }
            Parsed probe = new Parsed(s, RotateScope.ALL, false, null, s == Sub.CHAT ? ChatAction.INFO : null, null, null);
            if (allowed(probe, has)) {
                out.add(s);
            }
        }
        return out;
    }

    /** The help lines a sender with these permissions should see, in order, without repeats. */
    public static List<Msg> help(Predicate<String> has) {
        List<Msg> out = new ArrayList<>();
        for (Sub s : visible(has)) {
            Msg line = helpOf(s);
            if (!out.contains(line)) {
                out.add(line);
            }
        }
        return out;
    }

    private static Msg helpOf(Sub sub) {
        switch (sub) {
            case STATUS:
                return Msg.HELP_STATUS;
            case CREDENTIALS:
                return Msg.HELP_CREDENTIALS;
            case REGENERATE:
                return Msg.HELP_REGENERATE;
            case REVOKE:
                return Msg.HELP_REVOKE;
            case RESTART:
                return Msg.HELP_RESTART;
            case TOOLS:
                return Msg.HELP_TOOLS;
            case TEST:
                return Msg.HELP_TEST;
            case SESSIONS:
                return Msg.HELP_SESSIONS;
            case EXPORT:
                return Msg.HELP_EXPORT;
            case PENDING:
            case CONFIRM:
            case DENY:
                return Msg.HELP_APPROVALS;
            case CHAT:
                return Msg.HELP_CHAT;
            default:
                return Msg.HELP_NONE;
        }
    }

    /** Tab completion for the arguments typed so far (the last element is the word being typed). */
    public static List<String> complete(String[] args, Predicate<String> has, Suggestions live) {
        List<String> candidates = new ArrayList<>();
        if (args.length <= 1) {
            for (Sub s : visible(has)) {
                candidates.add(s.name().toLowerCase(Locale.ROOT));
            }
            return filter(candidates, args.length == 0 ? "" : args[0]);
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        String typing = args[args.length - 1];
        switch (sub) {
            case "regenerate":
            case "revoke":
                if (!has.test(Perm.CREDENTIALS)) {
                    return List.of();
                }
                boolean scopeGiven = false;
                boolean confirmGiven = false;
                for (int i = 1; i < args.length - 1; i++) {
                    String earlier = args[i].toLowerCase(Locale.ROOT);
                    scopeGiven |= SCOPE_WORDS.contains(earlier);
                    confirmGiven |= earlier.equals("confirm");
                }
                if (!scopeGiven) {
                    candidates.addAll(SCOPE_WORDS);
                }
                if (!confirmGiven) {
                    candidates.add("confirm");
                }
                return filter(candidates, typing);
            case "confirm":
            case "deny":
                if (args.length != 2 || !has.test(Perm.CONFIRM)) {
                    return List.of();
                }
                return filter(live.pendingIds(), typing);
            case "chat":
                return completeChat(args, has, live, typing);
            default:
                return List.of();
        }
    }

    // ------------------------------------------------------------------------------------------ helpers

    private static List<String> completeChat(String[] args, Predicate<String> has, Suggestions live, String typing) {
        if (args.length == 2) {
            // Offer exactly what this sender may run, decided by the same rule that refuses the command.
            List<String> actions = new ArrayList<>();
            for (ChatAction a : List.of(ChatAction.STATUS, ChatAction.CLEAR, ChatAction.ON, ChatAction.OFF,
                    ChatAction.PROVIDER)) {
                if (allowed(new Parsed(Sub.CHAT, RotateScope.ALL, false, null, a, null, null), has)) {
                    actions.add(a.name().toLowerCase(Locale.ROOT));
                }
            }
            return filter(actions, typing);
        }
        if (args.length == 3 && has.test(Perm.CHAT_ADMIN)) {
            String action = args[1].toLowerCase(Locale.ROOT);
            if (action.equals("clear")) {
                List<String> names = new ArrayList<>(live.playerNames());
                names.add("all");
                return filter(names, typing);
            }
            if (action.equals("provider")) {
                return filter(live.providerIds(), typing);
            }
        }
        return List.of();
    }

    private static List<String> filter(List<String> candidates, String prefix) {
        String p = prefix == null ? "" : prefix.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String c : candidates) {
            if (c.toLowerCase(Locale.ROOT).startsWith(p)) {
                out.add(c);
            }
        }
        return out;
    }

    private static Parsed of(Sub sub) {
        return new Parsed(sub, RotateScope.ALL, false, null, null, null, null);
    }

    private static Parsed error(Msg msg, String arg) {
        return new Parsed(Sub.HELP, RotateScope.ALL, false, null, null, msg, arg);
    }

    private static Parsed extra(String[] args, int from) {
        return error(Msg.BAD_ARGUMENT, args[from]);
    }

    private static Parsed noArguments(Sub sub, String[] args) {
        return args.length == 1 ? of(sub) : extra(args, 1);
    }

    private static Parsed rotation(Sub sub, String[] args) {
        RotateScope scope = null;
        boolean confirm = false;
        for (int i = 1; i < args.length; i++) {
            String token = args[i].toLowerCase(Locale.ROOT);
            if (token.equals("confirm")) {
                if (confirm) {
                    return extra(args, i);
                }
                confirm = true;
                continue;
            }
            RotateScope parsed = SCOPE_WORDS.contains(token) ? RotateScope.parse(token, null) : null;
            if (parsed == null || scope != null) {
                return extra(args, i);
            }
            scope = parsed;
        }
        return new Parsed(sub, scope == null ? RotateScope.ALL : scope, confirm, null, null, null, null);
    }

    private static Parsed decision(Sub sub, Msg usage, String[] args) {
        if (args.length < 2 || args[1].isBlank()) {
            return error(usage, null);
        }
        if (args.length > 2) {
            return extra(args, 2);
        }
        return new Parsed(sub, RotateScope.ALL, false, args[1].strip(), null, null, null);
    }

    private static Parsed chat(String[] args) {
        if (args.length == 1) {
            return new Parsed(Sub.CHAT, RotateScope.ALL, false, null, ChatAction.INFO, null, null);
        }
        ChatAction action;
        switch (args[1].toLowerCase(Locale.ROOT)) {
            case "status":
                action = ChatAction.STATUS;
                break;
            case "on":
                action = ChatAction.ON;
                break;
            case "off":
                action = ChatAction.OFF;
                break;
            case "clear":
                action = ChatAction.CLEAR;
                break;
            case "provider":
                action = ChatAction.PROVIDER;
                break;
            default:
                return error(Msg.CHAT_USAGE, null);
        }
        boolean takesArgument = action == ChatAction.CLEAR || action == ChatAction.PROVIDER;
        if (args.length > (takesArgument ? 3 : 2)) {
            return extra(args, takesArgument ? 3 : 2);
        }
        String arg = takesArgument && args.length == 3 && !args[2].isBlank() ? args[2].strip() : null;
        return new Parsed(Sub.CHAT, RotateScope.ALL, false, arg, action, null, null);
    }
}
