#ifndef VELTIS_REDSTONE_WIRE_H
#define VELTIS_REDSTONE_WIRE_H

#include "redstone_world.h"
#include "redstone_queue.h"

typedef struct rs_wire_node {
    int32_t x;
    int32_t y;
    int32_t z;
    uint32_t old_state;
    uint8_t new_power;
    uint8_t visited;
} rs_wire_node_t;

typedef struct rs_wire_scratch {
    rs_wire_node_t *nodes;
    size_t node_count;
    size_t node_cap;

    /* Simple open-addressed hash map from (x, y, z) -> index in nodes */
    int32_t *hash_slots;
    size_t hash_cap;

    /* 16 power-level queues (0..15) for O(N) bucketed propagation */
    uint32_t *buckets[16];
    size_t bucket_count[16];
    size_t bucket_cap[16];
} rs_wire_scratch_t;

int32_t rs_wire_scratch_init(rs_wire_scratch_t *s);
void rs_wire_scratch_free(rs_wire_scratch_t *s);

/*
 * Evaluates a redstone wire network starting at (x, y, z) and emits
 * RS_MUT_SET_BLOCK for every wire whose power changed, plus pushes affected
 * non-wire neighbors into `notify_queue`.
 */
int32_t rs_wire_propagate(
        rs_world_t *w,
        rs_wire_scratch_t *s,
        int32_t x,
        int32_t y,
        int32_t z,
        rs_wire_event_t event_type,
        rs_update_queue_t *notify_queue,
        rs_mutation_t *out_muts,
        size_t out_cap,
        size_t *out_count,
        uint32_t *wire_updates_counter);

#endif
