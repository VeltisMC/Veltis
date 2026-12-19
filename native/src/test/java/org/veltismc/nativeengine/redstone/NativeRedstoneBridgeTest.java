package org.veltismc.nativeengine.redstone;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.veltismc.nativeengine.NativeCapabilities;
import org.veltismc.nativeengine.NativeConfig;
import org.veltismc.nativeengine.NativeEngine;
import org.veltismc.nativeengine.NativeLoader;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class NativeRedstoneBridgeTest {

    private final NativeEngine engine = new NativeEngine();

    @AfterEach
    void cleanup() {
        NativeRedstoneBridge.setEnabledByConfig(false);
        NativeRedstoneBridge.resetRuntimeFailureForTest();
        NativeEngine.shared().shutdown();
        engine.shutdown();
    }

    @Test
    void bindsAndSimulatesWireAndRepeaterWhenNativeLibraryPresent() {
        String testLibrary = System.getProperty("veltis.native.test.library", "");
        Assumptions.assumeFalse(testLibrary.isBlank(), "veltis.native.test.library not set");

        Path library = Path.of(testLibrary);
        Path libDir = Files.isDirectory(library)
                ? library
                : library.getParent();
        Assumptions.assumeTrue(libDir != null, "native library has no parent directory");
        NativeConfig cfg = new NativeConfig(true, true, true, false, libDir.toString());
        var status = NativeEngine.shared().loadModule(cfg, "redstone", NativeLoader.EXPECTED_ABI_VERSION);
        Assumptions.assumeTrue(status.available(), "redstone native module not built: " + status.reason());

        assertTrue(status.capabilities().contains(NativeCapabilities.REDSTONE_WORLD_SIM));
        assertTrue(status.capabilities().contains(NativeCapabilities.REDSTONE_WIRE_NET));

        NativeRedstoneBridge.setEnabledByConfig(true);
        var bridge = NativeRedstoneBridge.tryBind().orElseThrow();
        try (var session = bridge.openSession(-64, 319)) {
            assertNotNull(session);
            session.queueBlockSync(0, 64, 0, NativeRedstoneBridge.KIND_REDSTONE_BLOCK | NativeRedstoneBridge.BIT_STURDY_TOP);
            session.queueBlockSync(1, 64, 0, NativeRedstoneBridge.KIND_WIRE);
            session.queueBlockSync(2, 64, 0, NativeRedstoneBridge.KIND_WIRE);
            int muts = session.wireUpdate(1, 64, 0, NativeRedstoneBridge.WIRE_EVENT_PLACE);
            assertEquals(2, muts);

            int p1 = (session.queryBlock(1, 64, 0) >> NativeRedstoneBridge.SHIFT_POWER) & 0xF;
            int p2 = (session.queryBlock(2, 64, 0) >> NativeRedstoneBridge.SHIFT_POWER) & 0xF;
            assertEquals(15, p1);
            assertEquals(14, p2);
        }
    }
}
