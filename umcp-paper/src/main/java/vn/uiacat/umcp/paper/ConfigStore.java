package vn.uiacat.umcp.paper;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * config.yml on disk. Loading never silently falls back to defaults: a file that is not valid YAML is an error the
 * admin must see, because starting a security-relevant service with settings other than the ones they wrote is worse
 * than not starting it. Writes (the few runtime switches such as {@code /umcp chat on}) go through a temporary file
 * and an atomic move, so a crash cannot leave a half-written config.
 */
final class ConfigStore {
    private final File file;

    ConfigStore(File dataFolder) {
        this.file = new File(dataFolder, "config.yml");
    }

    File file() {
        return file;
    }

    /** A fresh configuration without defaults attached. */
    YamlConfiguration load() throws IOException, InvalidConfigurationException {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.load(file);
        return yaml;
    }

    /** Sets the given paths in the file on disk and keeps everything else (and, where the platform keeps them, comments). */
    synchronized void update(Map<String, Object> values) throws IOException, InvalidConfigurationException {
        YamlConfiguration yaml = load();
        for (Map.Entry<String, Object> e : values.entrySet()) {
            yaml.set(e.getKey(), e.getValue());
        }
        AtomicWrite.replace(file.toPath(), yaml.saveToString().getBytes(StandardCharsets.UTF_8));
    }
}
