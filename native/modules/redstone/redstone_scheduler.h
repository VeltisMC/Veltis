#ifndef VELTIS_REDSTONE_SCHEDULER_H
#define VELTIS_REDSTONE_SCHEDULER_H

#include "redstone_types.h"

typedef struct rs_sched_tick {
    int64_t trigger_tick;
    uint64_t sub_tick_order;
    int32_t x;
    int32_t y;
    int32_t z;
    int32_t priority;
    uint32_t block_kind;
} rs_sched_tick_t;

typedef struct rs_scheduler {
    rs_sched_tick_t *heap;
    size_t count;
    size_t capacity;
    uint64_t next_sub_tick_order;
} rs_scheduler_t;

int32_t rs_scheduler_init(rs_scheduler_t *sched, size_t initial_cap);
void rs_scheduler_free(rs_scheduler_t *sched);

/* Schedules a tick; deduplicates if (x, y, z, block_kind, trigger_tick) already exists */
int32_t rs_scheduler_schedule(
        rs_scheduler_t *sched,
        int32_t x,
        int32_t y,
        int32_t z,
        int64_t trigger_tick,
        int32_t priority,
        uint32_t block_kind);

bool rs_scheduler_has_scheduled_this_tick(
        const rs_scheduler_t *sched,
        int32_t x,
        int32_t y,
        int32_t z,
        int64_t game_time);

bool rs_scheduler_pop_due(
        rs_scheduler_t *sched,
        int64_t game_time,
        rs_sched_tick_t *out);

void rs_scheduler_purge_chunk(rs_scheduler_t *sched, int32_t cx, int32_t cz);

#endif
