package br.com.wdc.framework.domain.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import br.com.wdc.framework.commons.log.Log;

/**
 * Application configuration loaded from a TOML file, at the path the application gives ({@link #load(Path)}): the
 * framework does not guess where it is. If the file does not exist, the application fails to start.
 * <p>
 * After loading the main file, {@code application.local.toml} in the same directory is
 * loaded if present and its keys override the main config. Use this file for secrets
 * (passwords, tokens) that must not be committed to version control — add it to
 * {@code .gitignore}.
 */
public final class AppConfig {

    private static final Log LOG = Log.getLogger(AppConfig.class);

    /** Name of the optional, version-control-ignored override file loaded alongside the main config. */
    private static final String LOCAL_OVERRIDE_FILE = "application.local.toml";

    private final Map<String, String> properties;
    private final Path configFilePath;

    private AppConfig(Map<String, String> properties, Path configFilePath) {
        this.properties = properties;
        this.configFilePath = configFilePath;
    }

    /**
     * Returns the absolute path of the loaded configuration file.
     */
    public Path getConfigFilePath() {
        return configFilePath;
    }

    /**
     * Returns the directory containing the configuration file.
     */
    public Path getConfigFileDir() {
        return configFilePath.getParent();
    }

    /**
     * Loads the configuration from a TOML file, then the {@code application.local.toml} next to it, if present.
     *
     * @param configFile the configuration file; it must exist
     */
    public static AppConfig load(Path configFile) {
        var configPath = configFile.toAbsolutePath().normalize();
        if (!Files.exists(configPath)) {
            throw new IllegalStateException("Configuration file not found: " + configPath);
        }
        LOG.info("Loading configuration from {}", configPath);
        try {
            var content = Files.readString(configPath);
            var props = new LinkedHashMap<>(parseToml(content));

            // Load optional local override file (not tracked by version control)
            var localPath = configPath.resolveSibling(LOCAL_OVERRIDE_FILE);
            if (Files.exists(localPath)) {
                LOG.info("Loading local overrides from {}", localPath);
                props.putAll(parseToml(Files.readString(localPath)));
            }

            return new AppConfig(props, configPath);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read config file: " + configPath, e);
        }
    }

    public String get(String key) {
        return properties.get(key);
    }

    public AppConfig withOverride(String key, String value) {
        var copy = new LinkedHashMap<>(this.properties);
        copy.put(key, value);
        return new AppConfig(copy, this.configFilePath);
    }

    public String get(String key, String defaultValue) {
        var value = properties.get(key);
        return value != null ? value : defaultValue;
    }

    public int getInt(String key, int defaultValue) {
        var value = properties.get(key);
        if (value == null) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            LOG.warn("Invalid integer value for key '{}': '{}'", key, value);
            return defaultValue;
        }
    }

    public boolean getBoolean(String key, boolean defaultValue) {
        var value = properties.get(key);
        if (value == null) {
            return defaultValue;
        }
        return "true".equalsIgnoreCase(value);
    }

    /**
     * A list of strings, written on one line as a TOML array ({@code peers = ["ws://a:8080", "ws://b:8080"]}) or as
     * one string of comma-separated items; empty when the key is missing.
     */
    public List<String> getList(String key) {
        var value = properties.get(key);
        if (value == null) {
            return List.of();
        }
        var items = value.strip();
        if (items.startsWith("[") && items.endsWith("]")) {
            items = items.substring(1, items.length() - 1);
        }
        var list = new ArrayList<String>();
        for (var item : items.split(",")) {
            var text = item.strip();
            if (text.length() >= 2 && (text.startsWith("\"") && text.endsWith("\"")
                    || text.startsWith("'") && text.endsWith("'"))) {
                text = text.substring(1, text.length() - 1).strip();
            }
            if (!text.isEmpty()) {
                list.add(text);
            }
        }
        return List.copyOf(list);
    }

    /**
     * Minimal TOML parser supporting:
     * <ul>
     * <li>Sections: [section]</li>
     * <li>Key-value pairs: key = value / key = "value"</li>
     * <li>Comments: # ...</li>
     * <li>Arrays on one line: key = ["a", "b"], read with {@link #getList}</li>
     * <li>Nested sections: [section.subsection]</li>
     * </ul>
     * Keys are flattened as "section.key".
     */
    static Map<String, String> parseToml(String content) {
        var result = new LinkedHashMap<String, String>();
        var currentSection = "";
        if (content.startsWith("\uFEFF")) {
            content = content.substring(1); // the byte order mark some editors put at the start of a UTF-8 file
        }

        for (var rawLine : content.split("\n")) {
            var line = rawLine.strip();

            if (line.isEmpty() || line.startsWith("#")) {
                // skip comments and blank lines
            } else if (line.startsWith("[") && line.endsWith("]")) {
                currentSection = line.substring(1, line.length() - 1).strip();
            } else {
                var eqIdx = line.indexOf('=');
                if (eqIdx > 0) {
                    var key = line.substring(0, eqIdx).strip();
                    var value = line.substring(eqIdx + 1).strip();

                    // Remove surrounding quotes (double or single)
                    if (value.length() >= 2
                            && ((value.startsWith("\"") && value.endsWith("\""))
                                    || (value.startsWith("'") && value.endsWith("'")))) {
                        value = value.substring(1, value.length() - 1);
                    }

                    var fullKey = currentSection.isEmpty() ? key : currentSection + "." + key;
                    result.put(fullKey, value);
                }
            }
        }

        return result;
    }
}
