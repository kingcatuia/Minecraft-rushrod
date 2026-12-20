package vn.uiacat.umcp.paper;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.bukkit.configuration.ConfigurationSection;
import vn.uiacat.umcp.core.config.ConfigSource;

/**
 * Reads the core's settings from a Bukkit YAML section. The section must come from a freshly loaded file without
 * attached defaults: a missing key then means "use the documented default of the code", never a value from some
 * other copy of config.yml. Numbers and booleans written as quoted strings are accepted too.
 */
final class BukkitConfigSource implements ConfigSource {
    private final ConfigurationSection root;

    BukkitConfigSource(ConfigurationSection root) {
        this.root = root;
    }

    @Override
    public String getString(String path, String def) {
        Object v = root.get(path);
        return v == null ? def : String.valueOf(v);
    }

    @Override
    public int getInt(String path, int def) {
        Object v = root.get(path);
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
        Object v = root.get(path);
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
        Object v = root.get(path);
        if (v instanceof String) {
            return List.of((String) v); // "allowed-groups: read" is a list of one
        }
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
        ConfigurationSection section = path.isEmpty() ? root : root.getConfigurationSection(path);
        if (section == null) {
            return Collections.emptySet();
        }
        return new LinkedHashSet<>(section.getKeys(false));
    }

    @Override
    public boolean contains(String path) {
        return root.get(path) != null;
    }
}
