package org.veltismc.nativeengine;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Reads {@code <home>/Config/native.yml} safely without an external YAML framework.
 *
 * <p>Missing files are created with safe defaults ({@code redstone.enabled: false}).
 * Existing user files are never overwritten. Invalid YAML logs a warning and falls
 * back to safe defaults so server startup is never blocked.
 */
public record NativeYamlConfig(boolean redstoneEnabled, boolean valid, String parseWarning) {

    public static final String REDSTONE_ENABLED_PROPERTY = "veltis.native.redstone.enabled";
    public static final String CONFIG_DIR = "Config";
    public static final String CONFIG_FILE = "native.yml";

    private static final String DEFAULT_YAML = """
            redstone:
              enabled: false
            """;

    private static final System.Logger LOG = System.getLogger(NativeYamlConfig.class.getName());

    public static NativeYamlConfig defaults() {
        return new NativeYamlConfig(false, true, null);
    }

    public static NativeYamlConfig loadOrCreate(Path home) {
        Path configDir = home.resolve(CONFIG_DIR);
        Path file = configDir.resolve(CONFIG_FILE);

        if (!Files.exists(file)) {
            try {
                Files.createDirectories(configDir);
                Files.writeString(file, DEFAULT_YAML, StandardCharsets.UTF_8);
            } catch (IOException e) {
                LOG.log(System.Logger.Level.WARNING,
                        "Could not create default " + file + "; using safe defaults", e);
                return applySystemPropertyOverride(new NativeYamlConfig(false, false, e.getMessage()));
            }
        }

        List<String> lines;
        try {
            lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            LOG.log(System.Logger.Level.WARNING,
                    "Could not read " + file + "; using safe defaults", e);
            return applySystemPropertyOverride(new NativeYamlConfig(false, false, e.getMessage()));
        }

        NativeYamlConfig parsed = parse(lines, file);
        return applySystemPropertyOverride(parsed);
    }

    static NativeYamlConfig parse(List<String> lines, Path source) {
        boolean inRedstone = false;
        int redstoneIndent = -1;
        boolean redstoneEnabled = false;
        boolean valid = true;
        String warning = null;

        for (int lineNo = 0; lineNo < lines.size(); lineNo++) {
            String raw = lines.get(lineNo);
            String stripped = stripComment(raw);
            if (stripped.isBlank()) {
                continue;
            }
            if (raw.indexOf('\t') >= 0) {
                valid = false;
                warning = "tab indentation in " + source + " at line " + (lineNo + 1);
                LOG.log(System.Logger.Level.WARNING,
                        "Invalid YAML in " + source + " (line " + (lineNo + 1) + "): tabs are not allowed; using safe defaults");
                return new NativeYamlConfig(false, false, warning);
            }

            int indent = countLeadingSpaces(stripped);
            String content = stripped.trim();
            int colon = content.indexOf(':');
            if (colon <= 0) {
                valid = false;
                warning = "expected 'key: value' in " + source + " at line " + (lineNo + 1);
                LOG.log(System.Logger.Level.WARNING,
                        "Invalid YAML in " + source + " (line " + (lineNo + 1) + "): " + content + "; using safe defaults");
                return new NativeYamlConfig(false, false, warning);
            }

            String key = content.substring(0, colon).trim();
            String value = content.substring(colon + 1).trim();

            if (indent == 0) {
                inRedstone = "redstone".equals(key);
                redstoneIndent = indent;
                if (inRedstone && !value.isEmpty()) {
                    valid = false;
                    warning = "redstone section must be a mapping in " + source;
                    LOG.log(System.Logger.Level.WARNING,
                            "Invalid YAML in " + source + ": 'redstone' must be a mapping; using safe defaults");
                    return new NativeYamlConfig(false, false, warning);
                }
            } else if (inRedstone && indent > redstoneIndent) {
                if ("enabled".equals(key)) {
                    if ("true".equalsIgnoreCase(value)) {
                        redstoneEnabled = true;
                    } else if ("false".equalsIgnoreCase(value)) {
                        redstoneEnabled = false;
                    } else {
                        valid = false;
                        warning = "invalid boolean for redstone.enabled: " + value;
                        LOG.log(System.Logger.Level.WARNING,
                                "Invalid YAML in " + source + " (line " + (lineNo + 1)
                                        + "): invalid boolean '" + value + "' for redstone.enabled; using false");
                        return new NativeYamlConfig(false, false, warning);
                    }
                }
            }
        }
        return new NativeYamlConfig(redstoneEnabled, valid, warning);
    }

    private static NativeYamlConfig applySystemPropertyOverride(NativeYamlConfig base) {
        String prop = System.getProperty(REDSTONE_ENABLED_PROPERTY);
        if (prop == null || prop.isBlank()) {
            return base;
        }
        if ("true".equalsIgnoreCase(prop.trim())) {
            return new NativeYamlConfig(true, base.valid(), base.parseWarning());
        }
        if ("false".equalsIgnoreCase(prop.trim())) {
            return new NativeYamlConfig(false, base.valid(), base.parseWarning());
        }
        LOG.log(System.Logger.Level.WARNING,
                "Ignoring invalid boolean " + REDSTONE_ENABLED_PROPERTY + "=" + prop);
        return base;
    }

    private static String stripComment(String line) {
        int hash = line.indexOf('#');
        return hash >= 0 ? line.substring(0, hash) : line;
    }

    private static int countLeadingSpaces(String s) {
        int i = 0;
        while (i < s.length() && s.charAt(i) == ' ') {
            i++;
        }
        return i;
    }
}
