#ifndef VELTIS_REDSTONE_API_H
#define VELTIS_REDSTONE_API_H

#include "veltis/native/veltis_module.h"
#include "redstone_types.h"

/*
 * Capability bits for the redstone module (bits 2+ are module-specific;
 * bits 0..1 are reserved by veltis_module.h).
 */
#define VELTIS_REDSTONE_CAP_WORLD_SIM     (UINT32_C(1) << 2)
#define VELTIS_REDSTONE_CAP_WIRE_NET      (UINT32_C(1) << 3)
#define VELTIS_REDSTONE_CAP_COMPONENTS    (UINT32_C(1) << 4)
#define VELTIS_REDSTONE_CAP_PISTONS       (UINT32_C(1) << 5)

VELTIS_MODULE_API uint64_t VELTIS_MODULE_CALL veltis_redstone_world_create(
        int32_t min_y,
        int32_t max_y);

VELTIS_MODULE_API int32_t VELTIS_MODULE_CALL veltis_redstone_world_destroy(
        uint64_t world_id);

VELTIS_MODULE_API int32_t VELTIS_MODULE_CALL veltis_redstone_world_unload_chunk(
        uint64_t world_id,
        int32_t cx,
        int32_t cz);

VELTIS_MODULE_API int32_t VELTIS_MODULE_CALL veltis_redstone_world_sync_blocks(
        uint64_t world_id,
        const rs_sync_block_t *blocks,
        size_t count);

VELTIS_MODULE_API int32_t VELTIS_MODULE_CALL veltis_redstone_world_sync_section(
        uint64_t world_id,
        int32_t cx,
        int32_t cy,
        int32_t cz,
        const uint32_t *blocks_4096);

VELTIS_MODULE_API int32_t VELTIS_MODULE_CALL veltis_redstone_world_schedule_ticks(
        uint64_t world_id,
        int64_t game_time,
        const rs_scheduled_tick_in_t *ticks,
        size_t count);

VELTIS_MODULE_API int32_t VELTIS_MODULE_CALL veltis_redstone_world_wire_update(
        uint64_t world_id,
        int32_t x,
        int32_t y,
        int32_t z,
        int32_t event_type,
        rs_mutation_t *out_muts,
        size_t out_cap,
        size_t *out_count);

VELTIS_MODULE_API int32_t VELTIS_MODULE_CALL veltis_redstone_world_step_tick(
        uint64_t world_id,
        int64_t game_time,
        uint32_t max_ticks,
        rs_mutation_t *out_muts,
        size_t out_cap,
        size_t *out_count,
        rs_step_stats_t *out_stats);

VELTIS_MODULE_API int32_t VELTIS_MODULE_CALL veltis_redstone_world_query_block(
        uint64_t world_id,
        int32_t x,
        int32_t y,
        int32_t z,
        uint32_t *out_packed);

#endif
