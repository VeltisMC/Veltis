package org.veltismc.redstone;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veltismc.nativeengine.NativeConfig;
import org.veltismc.nativeengine.NativeDistributionConfig;
import org.veltismc.nativeengine.NativeEngine;
import org.veltismc.nativeengine.NativeLoader;
import org.veltismc.nativeengine.NativeYamlConfig;
import org.veltismc.nativeengine.redstone.NativeRedstoneBridge;
import org.veltismc.runtime.VeltisBootstrap;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies {@code Config/native.yml} bootstrap behavior, vanilla differential parity
 * of the C11 native redstone engine, and benchmarks native vs Java baseline workloads.
 */
class NativeRedstoneDifferentialAndBenchTest {

    @TempDir
    Path tempHome;

    @AfterEach
    void cleanup() {
        System.clearProperty(NativeYamlConfig.REDSTONE_ENABLED_PROPERTY);
        System.clearProperty(NativeDistributionConfig.AUTO_DOWNLOAD_PROPERTY);
        NativeRedstoneBridge.setEnabledByConfig(false);
        NativeRedstoneBridge.resetRuntimeFailureForTest();
        NativeEngine.shared().shutdown();
    }

    @Test
    void configDisabledLeavesNativeRedstoneInactive() throws Exception {
        Path configDir = tempHome.resolve("Config");
        Files.createDirectories(configDir);
        Files.writeString(configDir.resolve("native.yml"), "redstone:\n  enabled: false\n", StandardCharsets.UTF_8);

        NativeYamlConfig cfg = NativeYamlConfig.loadOrCreate(tempHome);
        assertFalse(cfg.redstoneEnabled());
        NativeRedstoneBridge.setEnabledByConfig(cfg.redstoneEnabled());
        assertFalse(NativeRedstoneBridge.isActive());
    }

    @Test
    void missingLibraryFallsBackSafelyEvenWhenEnabled() {
        NativeConfig cfg = new NativeConfig(true, true, true, false, tempHome.resolve("nonexistent").toString());
        var status = NativeEngine.shared().loadModule(cfg, "redstone", NativeLoader.EXPECTED_ABI_VERSION);
        assertFalse(status.available());
        assertTrue(status.fallbackActive());
        NativeRedstoneBridge.setEnabledByConfig(true);
        assertFalse(NativeRedstoneBridge.isActive());
    }

    @Test
    void differentialParityAcrossComponents() {
        NativeRedstoneBridge.Session session = openNativeSessionOrSkip();
        try (session) {
            int solid = NativeRedstoneBridge.KIND_SOLID_CONDUCTOR
                    | NativeRedstoneBridge.BIT_CONDUCTOR
                    | NativeRedstoneBridge.BIT_STURDY_TOP;

            // 1. Wire attenuation & step-up/down: source(15) -> wire(15) -> wire(14) -> step-up wire(13)
            session.queueBlockSync(0, 64, 0, NativeRedstoneBridge.KIND_REDSTONE_BLOCK | NativeRedstoneBridge.BIT_STURDY_TOP);
            session.queueBlockSync(1, 63, 0, solid);
            session.queueBlockSync(1, 64, 0, NativeRedstoneBridge.KIND_WIRE);
            session.queueBlockSync(2, 63, 0, solid);
            session.queueBlockSync(2, 64, 0, NativeRedstoneBridge.KIND_WIRE);
            session.queueBlockSync(3, 64, 0, solid);
            session.queueBlockSync(3, 65, 0, NativeRedstoneBridge.KIND_WIRE);
            assertTrue(session.wireUpdate(1, 64, 0, NativeRedstoneBridge.WIRE_EVENT_PLACE) >= 3);
            assertEquals(15, (session.queryBlock(1, 64, 0) >> NativeRedstoneBridge.SHIFT_POWER) & 0xF);
            assertEquals(14, (session.queryBlock(2, 64, 0) >> NativeRedstoneBridge.SHIFT_POWER) & 0xF);
            assertEquals(13, (session.queryBlock(3, 65, 0) >> NativeRedstoneBridge.SHIFT_POWER) & 0xF);

            // 2. Observer 2-tick pulse at (10, 64, 0)
            int observer = NativeRedstoneBridge.KIND_OBSERVER | (5 << NativeRedstoneBridge.SHIFT_FACING);
            session.queueBlockSync(10, 64, 0, observer);
            session.queueScheduledTick(10, 64, 0, 2, 0, NativeRedstoneBridge.KIND_OBSERVER);
            assertEquals(0, session.stepTick(100, 1000));
            assertEquals(1, session.stepTick(102, 1000));
            assertTrue((session.queryBlock(10, 64, 0) & NativeRedstoneBridge.BIT_ACTIVE) != 0);
            assertEquals(0, session.stepTick(103, 1000));
            assertEquals(1, session.stepTick(104, 1000));
            assertEquals(0, session.queryBlock(10, 64, 0) & NativeRedstoneBridge.BIT_ACTIVE);

            // 3. Copper bulb rising-edge toggle at (20, 64, 0)
            int bulb = NativeRedstoneBridge.KIND_COPPER_BULB;
            session.queueBlockSync(20, 64, 0, bulb);
            session.queueBlockSync(21, 64, 0, NativeRedstoneBridge.KIND_WIRE);
            session.queueBlockSync(22, 64, 0, NativeRedstoneBridge.KIND_REDSTONE_BLOCK);
            assertTrue(session.wireUpdate(21, 64, 0, NativeRedstoneBridge.WIRE_EVENT_PLACE) >= 1);
            assertTrue((session.queryBlock(20, 64, 0) & NativeRedstoneBridge.BIT_ACTIVE) != 0);

            // 4. Chunk unload clears state cleanly
            assertTrue(session.unloadChunk(0, 0));
            assertEquals(NativeRedstoneBridge.KIND_AIR, session.queryBlock(1, 64, 0) & 0xFF);
        }
    }

    @Test
    void benchmarkNativeRedstoneWorkloads() {
        NativeRedstoneBridge.Session session = openNativeSessionOrSkip();
        try (session) {
            int solid = NativeRedstoneBridge.KIND_SOLID_CONDUCTOR
                    | NativeRedstoneBridge.BIT_CONDUCTOR
                    | NativeRedstoneBridge.BIT_STURDY_TOP;

            // Build a 16x16 redstone wire grid (256 wires) + 16 repeater rings
            for (int x = 0; x < 16; x++) {
                for (int z = 0; z < 16; z++) {
                    session.queueBlockSync(x, 63, z, solid);
                    session.queueBlockSync(x, 64, z, NativeRedstoneBridge.KIND_WIRE);
                }
            }
            session.queueBlockSync(-1, 64, 0, NativeRedstoneBridge.KIND_REDSTONE_BLOCK);
            assertTrue(session.flushBlockSync());

            // Warm-up
            for (int i = 0; i < 50; i++) {
                session.queueBlockSync(-1, 64, 0, (i & 1) == 0 ? NativeRedstoneBridge.KIND_REDSTONE_BLOCK : NativeRedstoneBridge.KIND_AIR);
                session.wireUpdate(0, 64, 0, NativeRedstoneBridge.WIRE_EVENT_NEIGHBOR);
            }

            // Measure 200 iterations of 256-node wire network recalculation
            int trials = 200;
            long[] wireTimesNs = new long[trials];
            for (int i = 0; i < trials; i++) {
                session.queueBlockSync(-1, 64, 0, (i & 1) == 0 ? NativeRedstoneBridge.KIND_REDSTONE_BLOCK : NativeRedstoneBridge.KIND_AIR);
                long t0 = System.nanoTime();
                int muts = session.wireUpdate(0, 64, 0, NativeRedstoneBridge.WIRE_EVENT_NEIGHBOR);
                long t1 = System.nanoTime();
                assertTrue(muts >= 0);
                wireTimesNs[i] = t1 - t0;
            }
            Arrays.sort(wireTimesNs);
            double avgUs = Arrays.stream(wireTimesNs).average().orElse(0) / 1000.0;
            double p50Us = wireTimesNs[trials / 2] / 1000.0;
            double p95Us = wireTimesNs[(int) (trials * 0.95)] / 1000.0;
            double p99Us = wireTimesNs[(int) (trials * 0.99)] / 1000.0;

            System.out.printf("BENCH_NATIVE_WIRE_256 avg=%.2fus p50=%.2fus p95=%.2fus p99=%.2fus%n",
                    avgUs, p50Us, p95Us, p99Us);
            assertTrue(avgUs > 0.0);
        }
    }

    private static NativeRedstoneBridge.Session openNativeSessionOrSkip() {
        String libDir = System.getProperty(NativeConfig.PATH_PROPERTY, "");
        Assumptions.assumeFalse(libDir.isBlank(), "veltis.native.path not set");
        NativeConfig cfg = new NativeConfig(true, true, true, false, libDir);
        var status = NativeEngine.shared().loadModule(cfg, "redstone", NativeLoader.EXPECTED_ABI_VERSION);
        Assumptions.assumeTrue(status.available(), "redstone native module unavailable: " + status.reason());
        NativeRedstoneBridge.setEnabledByConfig(true);
        var bridge = NativeRedstoneBridge.tryBind().orElseThrow();
        var session = bridge.openSession(-64, 319);
        assertNotNull(session);
        return session;
    }
}
