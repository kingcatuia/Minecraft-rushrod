package vn.uiacat.umcp.core.chat.provider;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Maps MCP tool names (up to 128 characters of {@code A-Za-z0-9_-.}) to names every provider accepts, and back.
 * Providers differ in what they allow, so the common subset is used: letters, digits, underscore and dash, at most
 * 64 characters, starting with a letter or underscore. Names that already fit are left unchanged.
 */
public final class ToolNames {
    private static final int MAX = 64;

    private final Map<String, String> toAlias = new LinkedHashMap<>();
    private final Map<String, String> toOriginal = new HashMap<>();

    public static ToolNames of(Collection<String> originals) {
        ToolNames n = new ToolNames();
        Set<String> used = new HashSet<>();
        // A name that already fits keeps exactly its own name, whatever the order of the list: a rewritten name
        // (a.b -> a_b) must never take the name of a tool that fits (a_b).
        for (String original : originals) {
            if (!n.toAlias.containsKey(original) && base(original).equals(original)) {
                n.toAlias.put(original, original);
                n.toOriginal.put(original, original);
                used.add(original);
            }
        }
        for (String original : originals) {
            if (n.toAlias.containsKey(original)) {
                continue;
            }
            String base = base(original);
            String alias = base;
            for (int i = 2; used.contains(alias); i++) {
                String suffix = "_" + i;
                alias = base.substring(0, Math.min(base.length(), MAX - suffix.length())) + suffix;
            }
            used.add(alias);
            n.toAlias.put(original, alias);
            n.toOriginal.put(alias, original);
        }
        return n;
    }

    private static String base(String original) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < original.length(); i++) {
            char c = original.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_'
                    || c == '-';
            sb.append(ok ? c : '_');
        }
        if (sb.length() == 0) {
            sb.append("tool");
        }
        char first = sb.charAt(0);
        if (!((first >= 'a' && first <= 'z') || (first >= 'A' && first <= 'Z') || first == '_')) {
            sb.insert(0, "t_");
        }
        return sb.length() > MAX ? sb.substring(0, MAX) : sb.toString();
    }

    public String alias(String original) {
        return toAlias.get(original);
    }

    /** The MCP tool name for an alias the model used, or {@code null} if the model invented one. */
    public String original(String alias) {
        return alias == null ? null : toOriginal.get(alias);
    }

    public int size() {
        return toAlias.size();
    }
}
