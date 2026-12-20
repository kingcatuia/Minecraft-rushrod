package vn.uiacat.umcp.core.mcp;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Which tool groups AI clients may use, and which of them need an in-game admin approval for every call.
 * Immutable; changes produce a new policy. A group nobody configured is disabled and requires confirmation.
 */
public final class ToolPolicy {
    public static final List<String> BUILTIN_GROUPS = List.of("read", "chat", "admin", "player", "world", "console");

    public record Group(boolean enabled, boolean requireConfirmation) {
    }

    private static final Group UNKNOWN = new Group(false, true);

    private final Map<String, Group> groups;

    public ToolPolicy(Map<String, Group> groups) {
        this.groups = Collections.unmodifiableMap(new LinkedHashMap<>(groups));
    }

    /** Safe defaults: only the read-only group is on; everything else is off and would need approval. */
    public static ToolPolicy defaults() {
        Map<String, Group> m = new LinkedHashMap<>();
        for (String g : BUILTIN_GROUPS) {
            m.put(g, "read".equals(g) ? new Group(true, false) : new Group(false, true));
        }
        return new ToolPolicy(m);
    }

    public Group group(String id) {
        return groups.getOrDefault(id, UNKNOWN);
    }

    public boolean enabled(String id) {
        return group(id).enabled();
    }

    public boolean requiresConfirmation(String id) {
        return group(id).requireConfirmation();
    }

    public Map<String, Group> groups() {
        return groups;
    }

    public ToolPolicy withEnabled(String id, boolean enabled) {
        Map<String, Group> m = new LinkedHashMap<>(groups);
        Group old = group(id);
        m.put(id, new Group(enabled, old.requireConfirmation()));
        return new ToolPolicy(m);
    }

    public ToolPolicy withConfirmation(String id, boolean required) {
        Map<String, Group> m = new LinkedHashMap<>(groups);
        Group old = group(id);
        m.put(id, new Group(old.enabled(), required));
        return new ToolPolicy(m);
    }
}
