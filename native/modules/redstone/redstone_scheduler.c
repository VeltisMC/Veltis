#include "redstone_scheduler.h"

#include <stdlib.h>

static bool tick_less(const rs_sched_tick_t *a, const rs_sched_tick_t *b) {
    if (a->trigger_tick != b->trigger_tick) {
        return a->trigger_tick < b->trigger_tick;
    }
    if (a->priority != b->priority) {
        return a->priority < b->priority;
    }
    return a->sub_tick_order < b->sub_tick_order;
}

static void sift_up(rs_sched_tick_t *heap, size_t idx) {
    while (idx > 0) {
        size_t parent = (idx - 1u) >> 1u;
        if (tick_less(&heap[idx], &heap[parent])) {
            rs_sched_tick_t tmp = heap[idx];
            heap[idx] = heap[parent];
            heap[parent] = tmp;
            idx = parent;
        } else {
            break;
        }
    }
}

static void sift_down(rs_sched_tick_t *heap, size_t count, size_t idx) {
    for (;;) {
        size_t left = (idx << 1u) + 1u;
        if (left >= count) {
            break;
        }
        size_t best = left;
        size_t right = left + 1u;
        if (right < count && tick_less(&heap[right], &heap[left])) {
            best = right;
        }
        if (tick_less(&heap[best], &heap[idx])) {
            rs_sched_tick_t tmp = heap[idx];
            heap[idx] = heap[best];
            heap[best] = tmp;
            idx = best;
        } else {
            break;
        }
    }
}

int32_t rs_scheduler_init(rs_scheduler_t *sched, size_t initial_cap) {
    if (sched == NULL || initial_cap == 0) {
        return RS_ERR_INVALID_ARG;
    }
    sched->heap = (rs_sched_tick_t *)malloc(initial_cap * sizeof(rs_sched_tick_t));
    if (sched->heap == NULL) {
        return RS_ERR_ALLOC;
    }
    sched->count = 0;
    sched->capacity = initial_cap;
    sched->next_sub_tick_order = 1u;
    return RS_OK;
}

void rs_scheduler_free(rs_scheduler_t *sched) {
    if (sched == NULL) {
        return;
    }
    free(sched->heap);
    sched->heap = NULL;
    sched->count = 0;
    sched->capacity = 0;
}

int32_t rs_scheduler_schedule(
        rs_scheduler_t *sched,
        int32_t x,
        int32_t y,
        int32_t z,
        int64_t trigger_tick,
        int32_t priority,
        uint32_t block_kind) {
    if (sched == NULL) {
        return RS_ERR_INVALID_ARG;
    }

    /* Deduplicate matching (x, y, z, block_kind, trigger_tick) */
    for (size_t i = 0; i < sched->count; ++i) {
        const rs_sched_tick_t *t = &sched->heap[i];
        if (t->trigger_tick == trigger_tick &&
            t->x == x && t->y == y && t->z == z &&
            t->block_kind == block_kind) {
            return RS_OK;
        }
    }

    if (sched->count == sched->capacity) {
        size_t new_cap = sched->capacity * 2u;
        if (new_cap > (size_t)1u << 22u) {
            return RS_ERR_BUFFER_FULL;
        }
        rs_sched_tick_t *grown = (rs_sched_tick_t *)realloc(
                sched->heap, new_cap * sizeof(rs_sched_tick_t));
        if (grown == NULL) {
            return RS_ERR_ALLOC;
        }
        sched->heap = grown;
        sched->capacity = new_cap;
    }

    rs_sched_tick_t entry = {
        .trigger_tick = trigger_tick,
        .sub_tick_order = sched->next_sub_tick_order++,
        .x = x,
        .y = y,
        .z = z,
        .priority = priority,
        .block_kind = block_kind
    };
    sched->heap[sched->count] = entry;
    sift_up(sched->heap, sched->count);
    sched->count++;
    return RS_OK;
}

bool rs_scheduler_has_scheduled_this_tick(
        const rs_scheduler_t *sched,
        int32_t x,
        int32_t y,
        int32_t z,
        int64_t game_time) {
    for (size_t i = 0; i < sched->count; ++i) {
        const rs_sched_tick_t *t = &sched->heap[i];
        if (t->trigger_tick == game_time && t->x == x && t->y == y && t->z == z) {
            return true;
        }
    }
    return false;
}

bool rs_scheduler_pop_due(
        rs_scheduler_t *sched,
        int64_t game_time,
        rs_sched_tick_t *out) {
    if (sched->count == 0) {
        return false;
    }
    if (sched->heap[0].trigger_tick > game_time) {
        return false;
    }
    *out = sched->heap[0];
    sched->count--;
    if (sched->count > 0) {
        sched->heap[0] = sched->heap[sched->count];
        sift_down(sched->heap, sched->count, 0);
    }
    return true;
}

void rs_scheduler_purge_chunk(rs_scheduler_t *sched, int32_t cx, int32_t cz) {
    if (sched == NULL || sched->count == 0) {
        return;
    }
    size_t write_idx = 0;
    for (size_t i = 0; i < sched->count; ++i) {
        rs_sched_tick_t t = sched->heap[i];
        if ((t.x >> 4) == cx && (t.z >> 4) == cz) {
            continue;
        }
        sched->heap[write_idx++] = t;
    }
    if (write_idx != sched->count) {
        sched->count = write_idx;
        /* Re-heapify bottom-up in O(N) */
        for (size_t i = sched->count / 2u; i > 0; --i) {
            sift_down(sched->heap, sched->count, i - 1u);
        }
    }
}
