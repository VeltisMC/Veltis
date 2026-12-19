# Veltis Native Redstone Engine (C11)

## Overview

The `redstone` native module (`native/modules/redstone/`) implements a C11 redstone simulation engine that runs redstone signal evaluation, wire network propagation, component state transitions, and scheduled tick ordering in native memory while keeping Java (`ServerLevel`) authoritative for world/chunk ownership, block storage, block entities, entities, and plugin events.

## Configuration

Server root configuration lives at `Config/native.yml`:

```yaml
redstone:
  enabled: false
```

- When `false` (default), Veltis uses the Java redstone implementation.
- When `true`, `VeltisBootstrap` loads the `redstone` native module and `NativeRedstoneIntegration` opens a per-`ServerLevel` native session.
- If the native library is missing, fails ABI/initialization checks, or encounters a runtime error, `NativeRedstoneBridge` disables native redstone and falls back to Java cleanly.
- Missing `Config/native.yml` files are created with `redstone.enabled: false`. Invalid YAML logs a warning and falls back to `false` without blocking server startup.

## Architecture & ABI

- **Module identity**: `redstone` (`libredstone.dylib` / `libredstone.so` / `redstone.dll`).
- **ABI v1 compatibility**: Preserves all 13 `veltis_native_*` exports from `native/include/veltis/native/veltis_native.h`.
- **Redstone exports** (`redstone_api.h`):
  - `veltis_redstone_world_create` / `veltis_redstone_world_destroy`
  - `veltis_redstone_world_unload_chunk`
  - `veltis_redstone_world_sync_blocks` / `veltis_redstone_world_sync_section`
  - `veltis_redstone_world_schedule_ticks`
  - `veltis_redstone_world_wire_update`
  - `veltis_redstone_world_step_tick`
  - `veltis_redstone_world_query_block`
- **Batched FFM transitions**: Uses reusable off-heap `Arena.ofShared()` buffers (`rs_sync_block_t`, `rs_scheduled_tick_in_t`, `rs_mutation_t`, `rs_step_stats_t`) with zero per-block FFM calls.

## Build & Test Commands

```bash
# Build native modules (Release) and run :veltis-native Java+FFM tests
./gradlew :veltis-native:buildNative :veltis-native:test -PveltisNativeTest=true

# Run C11 unit tests via CTest
ctest --test-dir native/build/native/cmake/macos-aarch64 --output-on-failure

# Run Java-only server bootstrap tests
./gradlew :server:test --tests org.veltismc.runtime.NativeBootstrapTest

# Run server native bootstrap, differential, and benchmark tests
./gradlew :server:test --tests org.veltismc.runtime.NativeBootstrapTest --tests org.veltismc.redstone.NativeRedstoneDifferentialAndBenchTest -Dveltis.native.path=native/build/native/macos-aarch64
```
