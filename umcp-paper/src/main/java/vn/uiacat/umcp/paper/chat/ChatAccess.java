package vn.uiacat.umcp.paper.chat;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.function.Predicate;
import vn.uiacat.umcp.core.chat.ChatFailure;
import vn.uiacat.umcp.core.chat.ChatService;
import vn.uiacat.umcp.core.chat.ChatSettings;
import vn.uiacat.umcp.core.mcp.McpEngine;
import vn.uiacat.umcp.core.mcp.Tool;
import vn.uiacat.umcp.core.mcp.ToolPolicy;
import vn.uiacat.umcp.core.mcp.ToolRegistry;
import vn.uiacat.umcp.paper.Msg;
import vn.uiacat.umcp.paper.Perm;

/**
 * What a player may let the AI do, and how chat outcomes are worded. Free of Minecraft types, so it is unit-tested.
 * The permission nodes are {@code umcp.chat.tools.<group>}; they are only a ceiling for the AI. The groups switched on
 * in {@code tools.groups}, {@code chat.allowed-groups} and the tools' own hard limits still apply on top.
 */
public final class ChatAccess {
    private ChatAccess() {
    }

    /** Every group id that exists now: the built-in ones and the groups of whatever tools are registered. */
    public static Set<String> knownGroups(ToolRegistry tools) {
        Set<String> groups = new LinkedHashSet<>(ToolPolicy.BUILTIN_GROUPS);
        for (Tool t : tools.all()) {
            groups.add(t.group());
        }
        return groups;
    }

    /**
     * A frozen copy of what this player may use through the AI at this moment. Later changes of the player's
     * permissions apply to their next request, never to one that is already running. The console group is never
     * included, whatever the permission says.
     */
    public static McpEngine.ToolAccess snapshot(Collection<String> knownGroups, Predicate<String> hasPermission) {
        Set<String> allowed = new LinkedHashSet<>();
        for (String group : knownGroups) {
            if (group != null && !ChatSettings.NEVER_FROM_CHAT.equals(group)
                    && hasPermission.test(Perm.CHAT_TOOLS_PREFIX + group)) {
                allowed.add(group);
            }
        }
        Set<String> frozen = Set.copyOf(allowed);
        // Set.copyOf(...).contains(null) throws; a tool without a group must simply be refused.
        return group -> group != null && frozen.contains(group);
    }

    /** The message for a request that was not accepted. {@code NOT_CONFIGURED} and {@code ACCEPTED} are handled by the caller. */
    public static Msg rejection(ChatService.Outcome outcome) {
        switch (outcome) {
            case DISABLED:
                return Msg.CHAT_DISABLED;
            case EMPTY:
                return Msg.CHAT_EMPTY;
            case TOO_LONG:
                return Msg.CHAT_TOO_LONG;
            case ALREADY_RUNNING:
                return Msg.CHAT_ALREADY_RUNNING;
            case COOLDOWN:
                return Msg.CHAT_COOLDOWN;
            case RATE_LIMITED:
                return Msg.CHAT_RATE_LIMITED;
            case BUSY:
                return Msg.CHAT_BUSY;
            case NOT_CONFIGURED:
                return Msg.CHAT_NOT_READY;
            default:
                return Msg.INTERNAL_ERROR;
        }
    }

    /** What a player is told when an accepted request ends without an answer. */
    public static Msg failure(ChatFailure failure) {
        switch (failure) {
            case PROVIDER_AUTH:
                return Msg.FAIL_PROVIDER_AUTH;
            case PROVIDER_RATE_LIMIT:
                return Msg.FAIL_PROVIDER_RATE_LIMIT;
            case PROVIDER_TIMEOUT:
                return Msg.FAIL_PROVIDER_TIMEOUT;
            case PROVIDER_NETWORK:
                return Msg.FAIL_PROVIDER_NETWORK;
            case PROVIDER_ERROR:
                return Msg.FAIL_PROVIDER_ERROR;
            case PROVIDER_BLOCKED:
                return Msg.FAIL_PROVIDER_BLOCKED;
            case PROVIDER_CONFIG:
                return Msg.FAIL_PROVIDER_CONFIG;
            case TOTAL_TIMEOUT:
                return Msg.FAIL_TOTAL_TIMEOUT;
            case STEP_LIMIT:
                return Msg.FAIL_STEP_LIMIT;
            case EMPTY_ANSWER:
                return Msg.FAIL_EMPTY_ANSWER;
            default:
                return Msg.FAIL_INTERNAL;
        }
    }
}
