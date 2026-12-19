#include "redstone_api.h"
#include "redstone_engine.h"
#include "veltis/native/veltis_native.h"
#include "veltis/native/veltis_module.h"

#include <stdatomic.h>
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>

static atomic_bool initialized = ATOMIC_VAR_INIT(false);
#if defined(_MSC_VER)
static __declspec(thread) char last_error[256];
#else
static _Thread_local char last_error[256];
#endif

static void set_error(const char *message) {
    if (message == NULL) {
        last_error[0] = '\0';
    } else {
        (void)snprintf(last_error, sizeof(last_error), "%s", message);
    }
}

VELTIS_MODULE_API const char *VELTIS_MODULE_CALL veltis_native_module_name(void) {
    return "redstone";
}

VELTIS_MODULE_API int32_t VELTIS_MODULE_CALL veltis_native_abi_version(void) {
    return VELTIS_NATIVE_ABI_VERSION;
}

VELTIS_MODULE_API int32_t VELTIS_MODULE_CALL veltis_native_version_major(void) {
    return VELTIS_NATIVE_VERSION_MAJOR;
}

VELTIS_MODULE_API int32_t VELTIS_MODULE_CALL veltis_native_version_minor(void) {
    return VELTIS_NATIVE_VERSION_MINOR;
}

VELTIS_MODULE_API int32_t VELTIS_MODULE_CALL veltis_native_version_patch(void) {
    return VELTIS_NATIVE_VERSION_PATCH;
}

VELTIS_MODULE_API const char *VELTIS_MODULE_CALL veltis_native_version_string(void) {
    return VELTIS_NATIVE_VERSION_STRING;
}

VELTIS_MODULE_API int32_t VELTIS_MODULE_CALL veltis_native_init(void) {
    rs_engine_init_all();
    atomic_store_explicit(&initialized, true, memory_order_release);
    set_error(NULL);
    return RS_OK;
}

VELTIS_MODULE_API void VELTIS_MODULE_CALL veltis_native_shutdown(void) {
    rs_engine_shutdown_all();
    atomic_store_explicit(&initialized, false, memory_order_release);
    set_error(NULL);
}

VELTIS_MODULE_API int32_t VELTIS_MODULE_CALL veltis_native_is_initialized(void) {
    return atomic_load_explicit(&initialized, memory_order_acquire) ? 1 : 0;
}

VELTIS_MODULE_API uint32_t VELTIS_MODULE_CALL veltis_native_capabilities(void) {
    return VELTIS_MODULE_CAPABILITY_SELF_TEST |
           VELTIS_REDSTONE_CAP_WORLD_SIM |
           VELTIS_REDSTONE_CAP_WIRE_NET |
           VELTIS_REDSTONE_CAP_COMPONENTS |
           VELTIS_REDSTONE_CAP_PISTONS;
}

VELTIS_MODULE_API int32_t VELTIS_MODULE_CALL veltis_native_self_test(void) {
    if (!veltis_native_is_initialized()) {
        set_error("self-test requires initialization");
        return RS_ERR_NOT_INITIALIZED;
    }
    int32_t rc = rs_engine_self_test();
    set_error(rc == RS_OK ? NULL : "redstone self-test failed");
    return rc;
}

VELTIS_MODULE_API const char *VELTIS_MODULE_CALL veltis_native_status_string(int32_t status) {
    switch (status) {
        case RS_OK: return "ok";
        case RS_ERR_INVALID_ARG: return "invalid argument";
        case RS_ERR_ALLOC: return "allocation failed";
        case RS_ERR_NOT_INITIALIZED: return "not initialized";
        case RS_ERR_INVALID_WORLD: return "invalid world handle";
        case RS_ERR_INTERNAL: return "internal error";
        case RS_ERR_LENGTH_MISMATCH: return "input/output length mismatch";
        case RS_ERR_BUFFER_FULL: return "output buffer full";
        default: return "unknown status";
    }
}

VELTIS_MODULE_API const char *VELTIS_MODULE_CALL veltis_native_last_error(void) {
    return last_error;
}

VELTIS_MODULE_API int32_t VELTIS_MODULE_CALL veltis_native_transform_i32(
        const int32_t *input,
        size_t input_length,
        int32_t salt,
        int32_t *output,
        size_t output_length) {
    (void)input;
    (void)input_length;
    (void)salt;
    (void)output;
    (void)output_length;
    set_error("transform_i32 is not implemented by the redstone module");
    return RS_ERR_INVALID_ARG;
}

VELTIS_MODULE_API uint64_t VELTIS_MODULE_CALL veltis_redstone_world_create(int32_t min_y, int32_t max_y) {
    if (!veltis_native_is_initialized()) {
        set_error("redstone module is not initialized");
        return 0u;
    }
    uint64_t id = rs_engine_world_create(min_y, max_y);
    if (id == 0u) {
        set_error("failed to create native redstone world");
    } else {
        set_error(NULL);
    }
    return id;
}

VELTIS_MODULE_API int32_t VELTIS_MODULE_CALL veltis_redstone_world_destroy(uint64_t world_id) {
    if (!veltis_native_is_initialized()) {
        set_error("redstone module is not initialized");
        return RS_ERR_NOT_INITIALIZED;
    }
    int32_t rc = rs_engine_world_destroy(world_id);
    set_error(rc == RS_OK ? NULL : veltis_native_status_string(rc));
    return rc;
}

VELTIS_MODULE_API int32_t VELTIS_MODULE_CALL veltis_redstone_world_unload_chunk(uint64_t world_id, int32_t cx, int32_t cz) {
    if (!veltis_native_is_initialized()) {
        set_error("redstone module is not initialized");
        return RS_ERR_NOT_INITIALIZED;
    }
    int32_t rc = rs_engine_world_unload_chunk(world_id, cx, cz);
    set_error(rc == RS_OK ? NULL : veltis_native_status_string(rc));
    return rc;
}

VELTIS_MODULE_API int32_t VELTIS_MODULE_CALL veltis_redstone_world_sync_blocks(
        uint64_t world_id, const rs_sync_block_t *blocks, size_t count) {
    if (!veltis_native_is_initialized()) {
        set_error("redstone module is not initialized");
        return RS_ERR_NOT_INITIALIZED;
    }
    int32_t rc = rs_engine_world_sync_blocks(world_id, blocks, count);
    set_error(rc == RS_OK ? NULL : veltis_native_status_string(rc));
    return rc;
}

VELTIS_MODULE_API int32_t VELTIS_MODULE_CALL veltis_redstone_world_sync_section(
        uint64_t world_id, int32_t cx, int32_t cy, int32_t cz, const uint32_t *blocks_4096) {
    if (!veltis_native_is_initialized()) {
        set_error("redstone module is not initialized");
        return RS_ERR_NOT_INITIALIZED;
    }
    int32_t rc = rs_engine_world_sync_section(world_id, cx, cy, cz, blocks_4096);
    set_error(rc == RS_OK ? NULL : veltis_native_status_string(rc));
    return rc;
}

VELTIS_MODULE_API int32_t VELTIS_MODULE_CALL veltis_redstone_world_schedule_ticks(
        uint64_t world_id, int64_t game_time, const rs_scheduled_tick_in_t *ticks, size_t count) {
    if (!veltis_native_is_initialized()) {
        set_error("redstone module is not initialized");
        return RS_ERR_NOT_INITIALIZED;
    }
    int32_t rc = rs_engine_world_schedule_ticks(world_id, game_time, ticks, count);
    set_error(rc == RS_OK ? NULL : veltis_native_status_string(rc));
    return rc;
}

VELTIS_MODULE_API int32_t VELTIS_MODULE_CALL veltis_redstone_world_wire_update(
        uint64_t world_id, int32_t x, int32_t y, int32_t z, int32_t event_type,
        rs_mutation_t *out_muts, size_t out_cap, size_t *out_count) {
    if (!veltis_native_is_initialized()) {
        set_error("redstone module is not initialized");
        return RS_ERR_NOT_INITIALIZED;
    }
    int32_t rc = rs_engine_world_wire_update(world_id, x, y, z, event_type, out_muts, out_cap, out_count);
    set_error(rc == RS_OK ? NULL : veltis_native_status_string(rc));
    return rc;
}

VELTIS_MODULE_API int32_t VELTIS_MODULE_CALL veltis_redstone_world_step_tick(
        uint64_t world_id, int64_t game_time, uint32_t max_ticks,
        rs_mutation_t *out_muts, size_t out_cap, size_t *out_count, rs_step_stats_t *out_stats) {
    if (!veltis_native_is_initialized()) {
        set_error("redstone module is not initialized");
        return RS_ERR_NOT_INITIALIZED;
    }
    int32_t rc = rs_engine_world_step_tick(world_id, game_time, max_ticks, out_muts, out_cap, out_count, out_stats);
    set_error(rc == RS_OK ? NULL : veltis_native_status_string(rc));
    return rc;
}

VELTIS_MODULE_API int32_t VELTIS_MODULE_CALL veltis_redstone_world_query_block(
        uint64_t world_id, int32_t x, int32_t y, int32_t z, uint32_t *out_packed) {
    if (!veltis_native_is_initialized()) {
        set_error("redstone module is not initialized");
        return RS_ERR_NOT_INITIALIZED;
    }
    int32_t rc = rs_engine_world_query_block(world_id, x, y, z, out_packed);
    set_error(rc == RS_OK ? NULL : veltis_native_status_string(rc));
    return rc;
}
