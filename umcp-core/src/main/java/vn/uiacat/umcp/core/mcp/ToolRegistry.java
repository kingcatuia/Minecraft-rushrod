package vn.uiacat.umcp.core.mcp;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.regex.Pattern;
import vn.uiacat.umcp.core.json.Json;

/**
 * The live set of tools. Tools can be added and removed while the server runs (other plugins may register their
 * own); {@code tools/list} is always computed from this registry plus the current {@link ToolPolicy}, never from a
 * hard-coded list. Iteration order is by name, so listings are deterministic.
 */
public final class ToolRegistry {
    public static final String CONFIRMATION_ARGUMENT = "confirmation_id";
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_.-]{1,128}");

    private final ConcurrentSkipListMap<String, Tool> tools = new ConcurrentSkipListMap<>();
    private volatile ToolPolicy policy = ToolPolicy.defaults();

    public void register(Tool tool) {
        String name = tool.name();
        if (name == null || !NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("Invalid tool name: " + name);
        }
        if (tool.description() == null) {
            throw new IllegalArgumentException("Tool " + name + " needs a description");
        }
        if (tool.group() == null || tool.group().isBlank()) {
            throw new IllegalArgumentException("Tool " + name + " needs a group");
        }
        Map<String, Object> schema = tool.inputSchema();
        if (schema == null || !"object".equals(schema.get("type"))) {
            throw new IllegalArgumentException("Tool " + name + " needs an object input schema");
        }
        if (tools.putIfAbsent(name, tool) != null) {
            throw new IllegalArgumentException("A tool named " + name + " is already registered");
        }
    }

    public boolean unregister(String name) {
        return tools.remove(name) != null;
    }

    public Optional<Tool> find(String name) {
        return Optional.ofNullable(tools.get(name));
    }

    /** Every registered tool, enabled or not. */
    public List<Tool> all() {
        return new ArrayList<>(tools.values());
    }

    /** Tools whose group is currently enabled. */
    public List<Tool> visible() {
        ToolPolicy p = policy;
        List<Tool> out = new ArrayList<>();
        for (Tool t : tools.values()) {
            if (p.enabled(t.group())) {
                out.add(t);
            }
        }
        return out;
    }

    public ToolPolicy policy() {
        return policy;
    }

    public void policy(ToolPolicy newPolicy) {
        this.policy = newPolicy;
    }

    /** The MCP {@code Tool} object for {@code tools/list}. */
    public Map<String, Object> describe(Tool tool) {
        boolean confirm = policy.requiresConfirmation(tool.group());
        Map<String, Object> schema = deepCopy(tool.inputSchema());
        String description = tool.description();
        if (confirm) {
            @SuppressWarnings("unchecked")
            Map<String, Object> props = (Map<String, Object>) schema.computeIfAbsent("properties",
                    k -> new LinkedHashMap<String, Object>());
            props.put(CONFIRMATION_ARGUMENT, Json.obj("type", "string", "description",
                    "Approval id. Leave empty on the first call; the server then returns an id and asks an admin to "
                            + "approve it in-game. After approval, call again with the same arguments and this id."));
            description = description + " [Needs approval from a server admin before it runs.]";
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", tool.name());
        if (tool.title() != null) {
            out.put("title", tool.title());
        }
        out.put("description", description);
        out.put("inputSchema", schema);
        Map<String, Object> ann = tool.annotations();
        if (ann != null) {
            out.put("annotations", new LinkedHashMap<>(ann));
        }
        return out;
    }

    public List<Object> describeVisible() {
        List<Object> list = new ArrayList<>();
        for (Tool t : visible()) {
            list.add(describe(t));
        }
        return list;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> deepCopy(Map<String, Object> source) {
        Map<String, Object> copy = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : source.entrySet()) {
            copy.put(e.getKey(), deepCopyValue(e.getValue()));
        }
        return copy;
    }

    @SuppressWarnings("unchecked")
    private static Object deepCopyValue(Object v) {
        if (v instanceof Map) {
            return deepCopy((Map<String, Object>) v);
        }
        if (v instanceof List) {
            List<Object> out = new ArrayList<>();
            for (Object o : (List<Object>) v) {
                out.add(deepCopyValue(o));
            }
            return out;
        }
        return v;
    }
}
