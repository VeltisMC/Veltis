#ifndef VELTIS_REDSTONE_ENGINE_H
#define VELTIS_REDSTONE_ENGINE_H

#include "redstone_world.h"
#include "redstone_scheduler.h"
#include "redstone_queue.h"
#include "redstone_wire.h"

#define RS_MAX_WORLDS 64u

typedef struct rs_session {
    uint64_t handle;
    rs_world_t *world;
    rs_scheduler_t sched;
    rs_update_queue_t notify_queue;
    rs_wire_scratch_t wire_scratch;
    bool active;
} rs_session_t;

void rs_engine_init_all(void);
void rs_engine_shutdown_all(void);
int32_t rs_engine_self_test(void);

uint64_t rs_engine_world_create(int32_t min_y, int32_t max_y);
int32_t rs_engine_world_destroy(uint64_t world_id);
int32_t rs_engine_world_unload_chunk(uint64_t world_id, int32_t cx, int32_t cz);
int32_t rs_engine_world_sync_blocks(uint64_t world_id, const rs_sync_block_t *blocks, size_t count);
int32_t rs_engine_world_sync_section(uint64_t world_id, int32_t cx, int32_t cy, int32_t cz, const uint32_t *blocks_4096);
int32_t rs_engine_world_schedule_ticks(uint64_t world_id, int64_t game_time, const rs_scheduled_tick_in_t *ticks, size_t count);
int32_t rs_engine_world_wire_update(
        uint64_t world_id, int32_t x, int32_t y, int32_t z, int32_t event_type,
        rs_mutation_t *out_muts, size_t out_cap, size_t *out_count);
int32_t rs_engine_world_step_tick(
        uint64_t world_id, int64_t game_time, uint32_t max_ticks,
        rs_mutation_t *out_muts, size_t out_cap, size_t *out_count, rs_step_stats_t *out_stats);
int32_t rs_engine_world_query_block(uint64_t world_id, int32_t x, int32_t y, int32_t z, uint32_t *out_packed);

#endif
