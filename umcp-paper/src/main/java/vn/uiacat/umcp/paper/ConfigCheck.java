package vn.uiacat.umcp.paper;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import vn.uiacat.umcp.core.config.ConfigSource;
import vn.uiacat.umcp.core.config.UmcpSettings;

/**
 * Notices what a typo in config.yml looks like. The settings code ignores every key it does not know, which is safe
 * (a misspelled limit falls back to its default) but silent: an admin who wrote {@code requre-confirmation} or
 * {@code api_key} would never find out. Everything here is free of Minecraft types, so it is unit-tested.
 * The findings name keys, never values, because a value may be a secret.
 */
final class ConfigCheck {
    private ConfigCheck() {
    }

    /** A source that remembers which paths the settings code asked for, so the rest can be called unused. */
    static final class Tracker implements ConfigSource {
        private final ConfigSource inner;
        private final Set<String> read = new TreeSet<>();
        private final Set<String> sections = new TreeSet<>();

        Tracker(ConfigSource inner) {
            this.inner = inner;
        }

        Set<String> read() {
            return Collections.unmodifiableSet(read);
        }

        /** Paths whose children were listed (the dynamic parts of the file: tool groups, AI providers). */
        Set<String> sections() {
            return Collections.unmodifiableSet(sections);
        }

        @Override
        public String getString(String path, String def) {
            read.add(path);
            return inner.getString(path, def);
        }

        @Override
        public int getInt(String path, int def) {
            read.add(path);
            return inner.getInt(path, def);
        }

        @Override
        public boolean getBoolean(String path, boolean def) {
            read.add(path);
            return inner.getBoolean(path, def);
        }

        @Override
        public List<String> getStringList(String path) {
            read.add(path);
            return inner.getStringList(path);
        }

        @Override
        public Set<String> getKeys(String path) {
            sections.add(path);
            return inner.getKeys(path);
        }

        @Override
        public boolean contains(String path) {
            read.add(path);
            return inner.contains(path);
        }
    }

    /** Dotted path of every value in the file. A list is one value; so is a section that has no children. */
    static Set<String> leaves(ConfigSource file) {
        Set<String> out = new TreeSet<>();
        walk(file, "", out);
        return out;
    }

    private static void walk(ConfigSource file, String path, Set<String> out) {
        for (String child : file.getKeys(path)) {
            String p = path.isEmpty() ? child : path + "." + child;
            if (!file.getKeys(p).isEmpty()) {
                walk(file, p, out);
            } else if (file.contains(p)) {
                out.add(p);
            }
        }
    }

    /**
     * Problems the settings code did not report because it simply ignored them. {@code tracker} must be the source
     * the settings were parsed from, and {@code knownGroups} every tool group that exists.
     */
    static List<String> findings(ConfigSource file, Tracker tracker, UmcpSettings core, Collection<String> knownGroups) {
        List<String> out = new ArrayList<>();
        Set<String> unused = new TreeSet<>(leaves(file));
        unused.removeAll(tracker.read());
        for (String key : unused) {
            out.add("config.yml: '" + key + "' is not a setting of this plugin (typo?), so it is ignored");
        }
        for (String group : core.toolPolicy.groups().keySet()) {
            if (!knownGroups.contains(group)) {
                out.add("tools.groups." + group + ": no tool belongs to this group (typo?), so it has no effect");
            }
        }
        for (String group : core.chat.allowedGroups) {
            if (!knownGroups.contains(group)) {
                out.add("chat.allowed-groups: '" + group + "' is not a tool group (typo?), so it has no effect");
            }
        }
        return out;
    }
}
