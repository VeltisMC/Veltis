#include "redstone_queue.h"

#include <stdlib.h>
#include <string.h>

int32_t rs_queue_init(rs_update_queue_t *q, size_t initial_cap) {
    if (q == NULL || initial_cap == 0) {
        return RS_ERR_INVALID_ARG;
    }
    /* Round up to power of two */
    size_t cap = 64u;
    while (cap < initial_cap) {
        cap <<= 1u;
    }
    q->items = (rs_neighbor_update_t *)malloc(cap * sizeof(rs_neighbor_update_t));
    if (q->items == NULL) {
        return RS_ERR_ALLOC;
    }
    q->head = 0;
    q->tail = 0;
    q->count = 0;
    q->capacity = cap;
    return RS_OK;
}

void rs_queue_free(rs_update_queue_t *q) {
    if (q == NULL) {
        return;
    }
    free(q->items);
    q->items = NULL;
    q->head = 0;
    q->tail = 0;
    q->count = 0;
    q->capacity = 0;
}

void rs_queue_clear(rs_update_queue_t *q) {
    if (q == NULL) {
        return;
    }
    q->head = 0;
    q->tail = 0;
    q->count = 0;
}

int32_t rs_queue_push(rs_update_queue_t *q, rs_neighbor_update_t item) {
    if (q->count == q->capacity) {
        size_t new_cap = q->capacity * 2u;
        if (new_cap > (size_t)1u << 22u) {
            return RS_ERR_BUFFER_FULL;
        }
        rs_neighbor_update_t *grown = (rs_neighbor_update_t *)malloc(new_cap * sizeof(rs_neighbor_update_t));
        if (grown == NULL) {
            return RS_ERR_ALLOC;
        }
        for (size_t i = 0; i < q->count; ++i) {
            grown[i] = q->items[(q->head + i) & (q->capacity - 1u)];
        }
        free(q->items);
        q->items = grown;
        q->head = 0;
        q->tail = q->count;
        q->capacity = new_cap;
    }
    q->items[q->tail] = item;
    q->tail = (q->tail + 1u) & (q->capacity - 1u);
    q->count++;
    return RS_OK;
}

bool rs_queue_pop(rs_update_queue_t *q, rs_neighbor_update_t *out) {
    if (q->count == 0) {
        return false;
    }
    *out = q->items[q->head];
    q->head = (q->head + 1u) & (q->capacity - 1u);
    q->count--;
    return true;
}
