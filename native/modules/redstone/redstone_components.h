#ifndef VELTIS_REDSTONE_COMPONENTS_H
#define VELTIS_REDSTONE_COMPONENTS_H

#include "redstone_world.h"
#include "redstone_queue.h"
#include "redstone_scheduler.h"

typedef struct rs_exec_ctx {
    rs_world_t *world;
    rs_scheduler_t *sched;
    rs_update_queue_t *notify_queue;
    rs_mutation_t *out_muts;
    size_t out_cap;
    size_t *out_count;
    uint32_t *neighbor_updates_counter;
} rs_exec_ctx_t;

int32_t rs_component_on_neighbor_update(rs_exec_ctx_t *ctx, int32_t x, int32_t y, int32_t z, uint32_t source_kind);
int32_t rs_component_on_scheduled_tick(rs_exec_ctx_t *ctx, const rs_sched_tick_t *tick);

/* Pure helper: checks if piston at (x, y, z) facing `facing` can extend/push <= 12 blocks */
bool rs_piston_can_push(rs_world_t *w, int32_t x, int32_t y, int32_t z, rs_dir_t facing, bool extending);

#endif
