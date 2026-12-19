package org.veltismc.nativeengine.redstone;

import org.veltismc.nativeengine.NativeEngine;
import org.veltismc.nativeengine.NativeLoader;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.StructLayout;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Java FFM binding to the optional C11 {@code redstone} native module.
 *
 * <p>Uses batched off-heap buffers (sync blocks, scheduled ticks, mutation outputs)
 * to avoid per-block or per-signal FFM transitions. Any native failure disables
 * native redstone safely and allows Java fallback.
 */
public final class NativeRedstoneBridge {

    /* Block kind constants matching redstone_types.h */
    public static final int KIND_AIR = 0;
    public static final int KIND_SOLID_CONDUCTOR = 1;
    public static final int KIND_NON_CONDUCTOR = 2;
    public static final int KIND_WIRE = 3;
    public static final int KIND_TORCH = 4;
    public static final int KIND_WALL_TORCH = 5;
    public static final int KIND_REPEATER = 6;
    public static final int KIND_COMPARATOR = 7;
    public static final int KIND_OBSERVER = 8;
    public static final int KIND_REDSTONE_BLOCK = 9;
    public static final int KIND_LEVER = 10;
    public static final int KIND_BUTTON = 11;
    public static final int KIND_PRESSURE_PLATE = 12;
    public static final int KIND_TARGET = 13;
    public static final int KIND_DAYLIGHT = 14;
    public static final int KIND_LAMP = 15;
    public static final int KIND_DOOR = 16;
    public static final int KIND_TRAPDOOR = 17;
    public static final int KIND_FENCE_GATE = 18;
    public static final int KIND_RAIL = 19;
    public static final int KIND_POWERED_RAIL = 20;
    public static final int KIND_ACTIVATOR_RAIL = 21;
    public static final int KIND_DETECTOR_RAIL = 22;
    public static final int KIND_DISPENSER = 23;
    public static final int KIND_DROPPER = 24;
    public static final int KIND_HOPPER = 25;
    public static final int KIND_NOTE_BLOCK = 26;
    public static final int KIND_PISTON = 27;
    public static final int KIND_STICKY_PISTON = 28;
    public static final int KIND_PISTON_HEAD = 29;
    public static final int KIND_MOVING_PISTON = 30;
    public static final int KIND_SLIME = 31;
    public static final int KIND_HONEY = 32;
    public static final int KIND_IMMOVABLE = 33;
    public static final int KIND_TNT = 34;
    public static final int KIND_TRIPWIRE = 35;
    public static final int KIND_TRIPWIRE_HOOK = 36;
    public static final int KIND_COPPER_BULB = 37;
    public static final int KIND_CRAFTER = 38;
    public static final int KIND_LECTERN = 39;
    public static final int KIND_CONTAINER = 40;
    public static final int KIND_BELL = 41;
    public static final int KIND_LIGHTNING_ROD = 42;
    public static final int KIND_SCULK_SENSOR = 43;
    public static final int KIND_CAULDRON_ANALOG = 44;

    /* Packed block bitfields matching redstone_types.h */
    public static final int SHIFT_POWER = 8;
    public static final int SHIFT_FACING = 12;
    public static final int SHIFT_AUX2 = 15;
    public static final int BIT_ACTIVE = 1 << 17;
    public static final int BIT_FLAG2 = 1 << 18;
    public static final int BIT_CONDUCTOR = 1 << 19;
    public static final int BIT_STURDY_TOP = 1 << 20;
    public static final int SHIFT_WIRE_N = 21;
    public static final int SHIFT_WIRE_E = 23;
    public static final int SHIFT_WIRE_S = 25;
    public static final int SHIFT_WIRE_W = 27;
    public static final int SHIFT_ANALOG = 21;
    public static final int BIT_BLOCK_ENTITY = 1 << 29;
    public static final int BIT_IMMOVABLE = 1 << 30;

    /* Mutation types matching rs_mutation_type_t */
    public static final int MUT_SET_BLOCK = 1;
    public static final int MUT_BLOCK_EVENT = 2;
    public static final int MUT_NEIGHBOR_NOTIFY = 3;
    public static final int MUT_DROP_AND_REMOVE = 4;

    /* Wire events */
    public static final int WIRE_EVENT_NEIGHBOR = 0;
    public static final int WIRE_EVENT_PLACE = 1;
    public static final int WIRE_EVENT_REMOVE = 2;

    /* Struct layouts matching _Static_assert in redstone_types.h */
    public static final StructLayout SYNC_BLOCK_LAYOUT = MemoryLayout.structLayout(
            ValueLayout.JAVA_INT.withName("x"),
            ValueLayout.JAVA_INT.withName("y"),
            ValueLayout.JAVA_INT.withName("z"),
            ValueLayout.JAVA_INT.withName("packed")
    );

    public static final StructLayout SCHEDULED_TICK_LAYOUT = MemoryLayout.structLayout(
            ValueLayout.JAVA_INT.withName("x"),
            ValueLayout.JAVA_INT.withName("y"),
            ValueLayout.JAVA_INT.withName("z"),
            ValueLayout.JAVA_INT.withName("delay"),
            ValueLayout.JAVA_INT.withName("priority"),
            ValueLayout.JAVA_INT.withName("block_kind")
    );

    public static final StructLayout MUTATION_LAYOUT = MemoryLayout.structLayout(
            ValueLayout.JAVA_INT.withName("x"),
            ValueLayout.JAVA_INT.withName("y"),
            ValueLayout.JAVA_INT.withName("z"),
            ValueLayout.JAVA_INT.withName("packed"),
            ValueLayout.JAVA_BYTE.withName("type"),
            ValueLayout.JAVA_BYTE.withName("param0"),
            ValueLayout.JAVA_BYTE.withName("param1"),
            ValueLayout.JAVA_BYTE.withName("reserved"),
            ValueLayout.JAVA_INT.withName("extra")
    );

    public static final StructLayout STEP_STATS_LAYOUT = MemoryLayout.structLayout(
            ValueLayout.JAVA_INT.withName("ticks_executed"),
            ValueLayout.JAVA_INT.withName("wire_updates"),
            ValueLayout.JAVA_INT.withName("neighbor_updates"),
            ValueLayout.JAVA_INT.withName("mutations_emitted"),
            ValueLayout.JAVA_INT.withName("pending_ticks"),
            ValueLayout.JAVA_INT.withName("active_chunks"),
            ValueLayout.JAVA_INT.withName("status_flags"),
            ValueLayout.JAVA_INT.withName("reserved")
    );

    private static final System.Logger LOG = System.getLogger(NativeRedstoneBridge.class.getName());
    private static final AtomicBoolean RUNTIME_FAILED = new AtomicBoolean(false);
    private static volatile boolean enabledByConfig;

    private final NativeLoader.LoadedLibrary library;
    private final MethodHandle worldCreate;
    private final MethodHandle worldDestroy;
    private final MethodHandle worldUnloadChunk;
    private final MethodHandle worldSyncBlocks;
    private final MethodHandle worldSyncSection;
    private final MethodHandle worldScheduleTicks;
    private final MethodHandle worldWireUpdate;
    private final MethodHandle worldStepTick;
    private final MethodHandle worldQueryBlock;

    private NativeRedstoneBridge(
            NativeLoader.LoadedLibrary library,
            MethodHandle worldCreate,
            MethodHandle worldDestroy,
            MethodHandle worldUnloadChunk,
            MethodHandle worldSyncBlocks,
            MethodHandle worldSyncSection,
            MethodHandle worldScheduleTicks,
            MethodHandle worldWireUpdate,
            MethodHandle worldStepTick,
            MethodHandle worldQueryBlock) {
        this.library = library;
        this.worldCreate = worldCreate;
        this.worldDestroy = worldDestroy;
        this.worldUnloadChunk = worldUnloadChunk;
        this.worldSyncBlocks = worldSyncBlocks;
        this.worldSyncSection = worldSyncSection;
        this.worldScheduleTicks = worldScheduleTicks;
        this.worldWireUpdate = worldWireUpdate;
        this.worldStepTick = worldStepTick;
        this.worldQueryBlock = worldQueryBlock;
    }

    public static void setEnabledByConfig(boolean enabled) {
        enabledByConfig = enabled;
    }

    public static boolean isEnabledByConfig() {
        return enabledByConfig;
    }

    public static boolean isActive() {
        return enabledByConfig && !RUNTIME_FAILED.get()
                && NativeEngine.shared().loadedModule("redstone").isPresent();
    }

    public static void markRuntimeFailure(String reason, Throwable cause) {
        if (RUNTIME_FAILED.compareAndSet(false, true)) {
            LOG.log(System.Logger.Level.WARNING,
                    "Native redstone encountered a runtime error and is falling back to Java: " + reason, cause);
        }
    }

    public static void resetRuntimeFailureForTest() {
        RUNTIME_FAILED.set(false);
    }

    public static Optional<NativeRedstoneBridge> tryBind() {
        if (!isActive()) {
            return Optional.empty();
        }
        var opt = NativeEngine.shared().loadedModule("redstone");
        if (opt.isEmpty()) {
            return Optional.empty();
        }
        var lib = opt.get();
        var linker = Linker.nativeLinker();
        try {
            MethodHandle wc = downcall(linker, lib, "veltis_redstone_world_create",
                    FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));
            MethodHandle wd = downcall(linker, lib, "veltis_redstone_world_destroy",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_LONG));
            MethodHandle wuc = downcall(linker, lib, "veltis_redstone_world_unload_chunk",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_LONG, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));
            MethodHandle wsb = downcall(linker, lib, "veltis_redstone_world_sync_blocks",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_LONG, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG));
            MethodHandle wss = downcall(linker, lib, "veltis_redstone_world_sync_section",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_LONG,
                            ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
            MethodHandle wst = downcall(linker, lib, "veltis_redstone_world_schedule_ticks",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_LONG,
                            ValueLayout.JAVA_LONG, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG));
            MethodHandle wwu = downcall(linker, lib, "veltis_redstone_world_wire_update",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_LONG,
                            ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT,
                            ValueLayout.ADDRESS, ValueLayout.JAVA_LONG, ValueLayout.ADDRESS));
            MethodHandle wstep = downcall(linker, lib, "veltis_redstone_world_step_tick",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_LONG,
                            ValueLayout.JAVA_LONG, ValueLayout.JAVA_INT,
                            ValueLayout.ADDRESS, ValueLayout.JAVA_LONG, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            MethodHandle wqb = downcall(linker, lib, "veltis_redstone_world_query_block",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_LONG,
                            ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
            return Optional.of(new NativeRedstoneBridge(lib, wc, wd, wuc, wsb, wss, wst, wwu, wstep, wqb));
        } catch (Throwable t) {
            markRuntimeFailure("failed to bind redstone FFM symbols", t);
            return Optional.empty();
        }
    }

    private static MethodHandle downcall(Linker linker, NativeLoader.LoadedLibrary lib, String name, FunctionDescriptor desc) {
        var sym = lib.findSymbol(name).orElseThrow(() -> new IllegalStateException("missing symbol: " + name));
        return linker.downcallHandle(sym, desc);
    }

    public Session openSession(int minY, int maxY) {
        try {
            long worldId = (long) worldCreate.invokeExact(minY, maxY);
            if (worldId == 0L) {
                markRuntimeFailure("veltis_redstone_world_create returned 0: " + library.lastError(), null);
                return null;
            }
            return new Session(this, worldId);
        } catch (Throwable t) {
            markRuntimeFailure("veltis_redstone_world_create threw", t);
            return null;
        }
    }

    /**
     * Per-world native redstone session with reusable off-heap batch buffers.
     */
    public static final class Session implements AutoCloseable {
        public static final int SYNC_CAP = 8192;
        public static final int TICK_CAP = 4096;
        public static final int MUT_CAP = 16384;

        private final NativeRedstoneBridge bridge;
        private final long worldId;
        private final Arena arena;
        private final MemorySegment syncBuf;
        private final MemorySegment tickBuf;
        private final MemorySegment mutBuf;
        private final MemorySegment mutCountOut;
        private final MemorySegment statsOut;
        private final MemorySegment queryOut;
        private final MemorySegment sectionBuf;
        private int pendingSyncCount;
        private int pendingTickCount;
        private volatile boolean closed;

        private Session(NativeRedstoneBridge bridge, long worldId) {
            this.bridge = bridge;
            this.worldId = worldId;
            this.arena = Arena.ofShared();
            this.syncBuf = arena.allocate(SYNC_BLOCK_LAYOUT, SYNC_CAP);
            this.tickBuf = arena.allocate(SCHEDULED_TICK_LAYOUT, TICK_CAP);
            this.mutBuf = arena.allocate(MUTATION_LAYOUT, MUT_CAP);
            this.mutCountOut = arena.allocate(ValueLayout.JAVA_LONG);
            this.statsOut = arena.allocate(STEP_STATS_LAYOUT);
            this.queryOut = arena.allocate(ValueLayout.JAVA_INT);
            this.sectionBuf = arena.allocate(ValueLayout.JAVA_INT, 4096);
        }

        public boolean isOpen() {
            return !closed && !RUNTIME_FAILED.get();
        }

        public void queueBlockSync(int x, int y, int z, int packed) {
            if (!isOpen()) return;
            if (pendingSyncCount >= SYNC_CAP) {
                flushBlockSync();
            }
            long off = (long) pendingSyncCount * SYNC_BLOCK_LAYOUT.byteSize();
            syncBuf.set(ValueLayout.JAVA_INT, off, x);
            syncBuf.set(ValueLayout.JAVA_INT, off + 4, y);
            syncBuf.set(ValueLayout.JAVA_INT, off + 8, z);
            syncBuf.set(ValueLayout.JAVA_INT, off + 12, packed);
            pendingSyncCount++;
        }

        public boolean flushBlockSync() {
            if (!isOpen()) return false;
            if (pendingSyncCount == 0) return true;
            int count = pendingSyncCount;
            pendingSyncCount = 0;
            try {
                int rc = (int) bridge.worldSyncBlocks.invokeExact(worldId, syncBuf, (long) count);
                if (rc != 0) {
                    markRuntimeFailure("sync_blocks status " + rc + ": " + bridge.library.lastError(), null);
                    return false;
                }
                return true;
            } catch (Throwable t) {
                markRuntimeFailure("sync_blocks threw", t);
                return false;
            }
        }

        public boolean syncSection(int cx, int cy, int cz, int[] blocks4096) {
            if (!isOpen() || blocks4096.length != 4096) return false;
            MemorySegment.copy(blocks4096, 0, sectionBuf, ValueLayout.JAVA_INT, 0, 4096);
            try {
                int rc = (int) bridge.worldSyncSection.invokeExact(worldId, cx, cy, cz, sectionBuf);
                if (rc != 0) {
                    markRuntimeFailure("sync_section status " + rc, null);
                    return false;
                }
                return true;
            } catch (Throwable t) {
                markRuntimeFailure("sync_section threw", t);
                return false;
            }
        }

        public boolean unloadChunk(int cx, int cz) {
            if (!isOpen()) return false;
            try {
                int rc = (int) bridge.worldUnloadChunk.invokeExact(worldId, cx, cz);
                return rc == 0;
            } catch (Throwable t) {
                markRuntimeFailure("unload_chunk threw", t);
                return false;
            }
        }

        public void queueScheduledTick(int x, int y, int z, int delay, int priority, int blockKind) {
            if (!isOpen()) return;
            if (pendingTickCount >= TICK_CAP) {
                flushScheduledTicks(0L);
            }
            long off = (long) pendingTickCount * SCHEDULED_TICK_LAYOUT.byteSize();
            tickBuf.set(ValueLayout.JAVA_INT, off, x);
            tickBuf.set(ValueLayout.JAVA_INT, off + 4, y);
            tickBuf.set(ValueLayout.JAVA_INT, off + 8, z);
            tickBuf.set(ValueLayout.JAVA_INT, off + 12, delay);
            tickBuf.set(ValueLayout.JAVA_INT, off + 16, priority);
            tickBuf.set(ValueLayout.JAVA_INT, off + 20, blockKind);
            pendingTickCount++;
        }

        public boolean flushScheduledTicks(long gameTime) {
            if (!isOpen()) return false;
            if (pendingTickCount == 0) return true;
            int count = pendingTickCount;
            pendingTickCount = 0;
            try {
                int rc = (int) bridge.worldScheduleTicks.invokeExact(worldId, gameTime, tickBuf, (long) count);
                if (rc != 0) {
                    markRuntimeFailure("schedule_ticks status " + rc, null);
                    return false;
                }
                return true;
            } catch (Throwable t) {
                markRuntimeFailure("schedule_ticks threw", t);
                return false;
            }
        }

        public int wireUpdate(int x, int y, int z, int eventType) {
            if (!isOpen() || !flushBlockSync()) return -1;
            try {
                int rc = (int) bridge.worldWireUpdate.invokeExact(
                        worldId, x, y, z, eventType, mutBuf, (long) MUT_CAP, mutCountOut);
                if (rc != 0) {
                    markRuntimeFailure("wire_update status " + rc + ": " + bridge.library.lastError(), null);
                    return -1;
                }
                return (int) mutCountOut.get(ValueLayout.JAVA_LONG, 0);
            } catch (Throwable t) {
                markRuntimeFailure("wire_update threw", t);
                return -1;
            }
        }

        public int stepTick(long gameTime, int maxTicks) {
            if (!isOpen() || !flushBlockSync() || !flushScheduledTicks(gameTime)) return -1;
            try {
                int rc = (int) bridge.worldStepTick.invokeExact(
                        worldId, gameTime, maxTicks, mutBuf, (long) MUT_CAP, mutCountOut, statsOut);
                if (rc != 0) {
                    markRuntimeFailure("step_tick status " + rc + ": " + bridge.library.lastError(), null);
                    return -1;
                }
                return (int) mutCountOut.get(ValueLayout.JAVA_LONG, 0);
            } catch (Throwable t) {
                markRuntimeFailure("step_tick threw", t);
                return -1;
            }
        }

        public int mutationX(int idx) { return mutBuf.get(ValueLayout.JAVA_INT, (long) idx * 24L); }
        public int mutationY(int idx) { return mutBuf.get(ValueLayout.JAVA_INT, (long) idx * 24L + 4L); }
        public int mutationZ(int idx) { return mutBuf.get(ValueLayout.JAVA_INT, (long) idx * 24L + 8L); }
        public int mutationPacked(int idx) { return mutBuf.get(ValueLayout.JAVA_INT, (long) idx * 24L + 12L); }
        public int mutationType(int idx) { return mutBuf.get(ValueLayout.JAVA_BYTE, (long) idx * 24L + 16L) & 0xFF; }
        public int mutationParam0(int idx) { return mutBuf.get(ValueLayout.JAVA_BYTE, (long) idx * 24L + 17L) & 0xFF; }
        public int mutationParam1(int idx) { return mutBuf.get(ValueLayout.JAVA_BYTE, (long) idx * 24L + 18L) & 0xFF; }
        public int mutationExtra(int idx) { return mutBuf.get(ValueLayout.JAVA_INT, (long) idx * 24L + 20L); }

        public int queryBlock(int x, int y, int z) {
            if (!isOpen()) return 0;
            try {
                int rc = (int) bridge.worldQueryBlock.invokeExact(worldId, x, y, z, queryOut);
                if (rc != 0) return 0;
                return queryOut.get(ValueLayout.JAVA_INT, 0);
            } catch (Throwable t) {
                return 0;
            }
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            try {
                bridge.worldDestroy.invokeExact(worldId);
            } catch (Throwable ignored) {
            } finally {
                arena.close();
            }
        }
    }
}
