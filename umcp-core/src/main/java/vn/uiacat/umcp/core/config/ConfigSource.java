package vn.uiacat.umcp.core.config;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Read-only view of a hierarchical configuration ({@code a.b.c} paths). The Paper adapter implements it over YAML. */
public interface ConfigSource {
    String getString(String path, String def);

    int getInt(String path, int def);

    boolean getBoolean(String path, boolean def);

    List<String> getStringList(String path);

    /** Names of the direct children of a section (empty if the path is missing or not a section). */
    Set<String> getKeys(String path);

    boolean contains(String path);

    /** A source over nested maps (tests and the stand-alone harness). */
    static ConfigSource ofMap(Map<String, Object> root) {
        return new MapConfigSource(root);
    }

    final class MapConfigSource implements ConfigSource {
        private final Map<String, Object> root;

        MapConfigSource(Map<String, Object> root) {
            this.root = root;
        }

        private Object find(String path) {
            Object cur = root;
            for (String part : path.split("\\.")) {
                if (!(cur instanceof Map)) {
                    return null;
                }
                cur = ((Map<?, ?>) cur).get(part);
            }
            return cur;
        }

        @Override
        public String getString(String path, String def) {
            Object v = find(path);
            return v == null ? def : String.valueOf(v);
        }

        @Override
        public int getInt(String path, int def) {
            Object v = find(path);
            if (v instanceof Number) {
                return ((Number) v).intValue();
            }
            if (v instanceof String) {
                try {
                    return Integer.parseInt(((String) v).trim());
                } catch (NumberFormatException ignored) {
                    return def;
                }
            }
            return def;
        }

        @Override
        public boolean getBoolean(String path, boolean def) {
            Object v = find(path);
            if (v instanceof Boolean) {
                return (Boolean) v;
            }
            if (v instanceof String) {
                String s = ((String) v).trim();
                if (s.equalsIgnoreCase("true")) {
                    return true;
                }
                if (s.equalsIgnoreCase("false")) {
                    return false;
                }
            }
            return def;
        }

        @Override
        public List<String> getStringList(String path) {
            Object v = find(path);
            if (!(v instanceof List)) {
                return Collections.emptyList();
            }
            List<String> out = new ArrayList<>();
            for (Object o : (List<?>) v) {
                if (o != null) {
                    out.add(String.valueOf(o));
                }
            }
            return out;
        }

        @Override
        public Set<String> getKeys(String path) {
            Object v = path.isEmpty() ? root : find(path);
            if (!(v instanceof Map)) {
                return Collections.emptySet();
            }
            Set<String> keys = new LinkedHashSet<>();
            for (Object k : ((Map<?, ?>) v).keySet()) {
                keys.add(String.valueOf(k));
            }
            return keys;
        }

        @Override
        public boolean contains(String path) {
            return find(path) != null;
        }
    }
}
