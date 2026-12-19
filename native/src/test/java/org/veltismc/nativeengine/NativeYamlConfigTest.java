package org.veltismc.nativeengine;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class NativeYamlConfigTest {

    @TempDir
    Path tempDir;

    @Test
    void createsDefaultConfigWhenMissing() throws Exception {
        NativeYamlConfig cfg = NativeYamlConfig.loadOrCreate(tempDir);
        assertFalse(cfg.redstoneEnabled());
        assertTrue(cfg.valid());
        Path file = tempDir.resolve("Config/native.yml");
        assertTrue(Files.isRegularFile(file));
        String content = Files.readString(file, StandardCharsets.UTF_8);
        assertTrue(content.contains("redstone:"));
        assertTrue(content.contains("enabled: false"));
    }

    @Test
    void parsesEnabledTrueWithoutOverwriting() throws Exception {
        Path configDir = tempDir.resolve("Config");
        Files.createDirectories(configDir);
        Path file = configDir.resolve("native.yml");
        String userYaml = "# custom comment\nredstone:\n  enabled: true\n";
        Files.writeString(file, userYaml, StandardCharsets.UTF_8);

        NativeYamlConfig cfg = NativeYamlConfig.loadOrCreate(tempDir);
        assertTrue(cfg.redstoneEnabled());
        assertTrue(cfg.valid());
        assertEquals(userYaml, Files.readString(file, StandardCharsets.UTF_8));
    }

    @Test
    void invalidYamlFallsBackSafely() throws Exception {
        Path configDir = tempDir.resolve("Config");
        Files.createDirectories(configDir);
        Path file = configDir.resolve("native.yml");
        Files.writeString(file, "redstone:\n\tenabled: maybe\n", StandardCharsets.UTF_8);

        NativeYamlConfig cfg = NativeYamlConfig.loadOrCreate(tempDir);
        assertFalse(cfg.redstoneEnabled());
        assertFalse(cfg.valid());
        assertNotNull(cfg.parseWarning());
    }
}
