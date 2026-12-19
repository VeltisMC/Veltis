#ifndef VELTIS_REDSTONE_QUEUE_H
#define VELTIS_REDSTONE_QUEUE_H

#include "redstone_types.h"

typedef struct rs_neighbor_update {
    int32_t x;
    int32_t y;
    int32_t z;
    uint32_t source_kind;
    uint8_t moved_by_piston;
} rs_neighbor_update_t;

typedef struct rs_update_queue {
    rs_neighbor_update_t *items;
    size_t head;
    size_t tail;
    size_t count;
    size_t capacity;
} rs_update_queue_t;

int32_t rs_queue_init(rs_update_queue_t *q, size_t initial_cap);
void rs_queue_free(rs_update_queue_t *q);
void rs_queue_clear(rs_update_queue_t *q);
int32_t rs_queue_push(rs_update_queue_t *q, rs_neighbor_update_t item);
bool rs_queue_pop(rs_update_queue_t *q, rs_neighbor_update_t *out);

#endif
