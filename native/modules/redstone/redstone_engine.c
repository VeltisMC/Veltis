#include "redstone_engine.h"
#include "redstone_components.h"

#include <stdlib.h>
#include <string.h>

static rs_session_t g_sessions[RS_MAX_WORLDS];
static uint64_t g_next_generation = 1u;

static rs_session_t *lookup_session(uint64_t world_id) {
    if (world_id == 0u) {
        return NULL;
    }
    uint32_t slot = (uint32_t)(world_id & 0xFFFFFFFFu);
    if (slot >= RS_MAX_WORLDS) {
        return NULL;
    }
    rs_session_t *s = &g_sessions[slot];
    if (!s->active || s->handle != world_id || s->world == NULL) {
        return NULL;
    }
    return s;
}

void rs_engine_init_all(void) {
    memset(g_sessions, 0, sizeof(g_sessions));
}

void rs_engine_shutdown_all(void) {
    for (size_t i = 0; i < RS_MAX_WORLDS; ++i) {
        if (g_sessions[i].active) {
            rs_world_destroy(g_sessions[i].world);
            rs_scheduler_free(&g_sessions[i].sched);
            rs_queue_free(&g_sessions[i].notify_queue);
            rs_wire_scratch_free(&g_sessions[i].wire_scratch);
            memset(&g_sessions[i], 0, sizeof(g_sessions[i]));
        }
    }
}

uint64_t rs_engine_world_create(int32_t min_y, int32_t max_y) {
    for (uint32_t i = 0; i < RS_MAX_WORLDS; ++i) {
        if (!g_sessions[i].active) {
            rs_session_t *s = &g_sessions[i];
            memset(s, 0, sizeof(*s));
            s->world = rs_world_create(min_y, max_y);
            if (s->world == NULL) {
                return 0u;
            }
            if (rs_scheduler_init(&s->sched, 256u) != RS_OK ||
                rs_queue_init(&s->notify_queue, 256u) != RS_OK ||
                rs_wire_scratch_init(&s->wire_scratch) != RS_OK) {
                rs_world_destroy(s->world);
                rs_scheduler_free(&s->sched);
                rs_queue_free(&s->notify_queue);
                rs_wire_scratch_free(&s->wire_scratch);
                memset(s, 0, sizeof(*s));
                return 0u;
            }
            uint64_t gen = g_next_generation++;
            if (gen == 0u) {
                gen = g_next_generation++;
            }
            s->handle = (gen << 32) | (uint64_t)i;
            s->active = true;
            return s->handle;
        }
    }
    return 0u;
}

int32_t rs_engine_world_destroy(uint64_t world_id) {
    rs_session_t *s = lookup_session(world_id);
    if (s == NULL) {
        return RS_ERR_INVALID_WORLD;
    }
    rs_world_destroy(s->world);
    rs_scheduler_free(&s->sched);
    rs_queue_free(&s->notify_queue);
    rs_wire_scratch_free(&s->wire_scratch);
    memset(s, 0, sizeof(*s));
    return RS_OK;
}

int32_t rs_engine_world_unload_chunk(uint64_t world_id, int32_t cx, int32_t cz) {
    rs_session_t *s = lookup_session(world_id);
    if (s == NULL) {
        return RS_ERR_INVALID_WORLD;
    }
    rs_scheduler_purge_chunk(&s->sched, cx, cz);
    return rs_world_unload_chunk(s->world, cx, cz);
}

int32_t rs_engine_world_sync_blocks(uint64_t world_id, const rs_sync_block_t *blocks, size_t count) {
    rs_session_t *s = lookup_session(world_id);
    if (s == NULL) {
        return RS_ERR_INVALID_WORLD;
    }
    if (count > 0 && blocks == NULL) {
        return RS_ERR_INVALID_ARG;
    }
    for (size_t i = 0; i < count; ++i) {
        int32_t rc = rs_world_set_block(s->world, blocks[i].x, blocks[i].y, blocks[i].z, blocks[i].packed);
        if (rc != RS_OK) {
            return rc;
        }
    }
    return RS_OK;
}

int32_t rs_engine_world_sync_section(uint64_t world_id, int32_t cx, int32_t cy, int32_t cz, const uint32_t *blocks_4096) {
    rs_session_t *s = lookup_session(world_id);
    if (s == NULL) {
        return RS_ERR_INVALID_WORLD;
    }
    return rs_world_sync_section(s->world, cx, cy, cz, blocks_4096);
}

int32_t rs_engine_world_schedule_ticks(uint64_t world_id, int64_t game_time, const rs_scheduled_tick_in_t *ticks, size_t count) {
    rs_session_t *s = lookup_session(world_id);
    if (s == NULL) {
        return RS_ERR_INVALID_WORLD;
    }
    if (count > 0 && ticks == NULL) {
        return RS_ERR_INVALID_ARG;
    }
    s->world->current_game_time = game_time;
    for (size_t i = 0; i < count; ++i) {
        int32_t rc = rs_scheduler_schedule(
                &s->sched,
                ticks[i].x, ticks[i].y, ticks[i].z,
                game_time + (int64_t)ticks[i].delay,
                ticks[i].priority,
                ticks[i].block_kind);
        if (rc != RS_OK) {
            return rc;
        }
    }
    return RS_OK;
}

static int32_t drain_notify_queue(
        rs_session_t *s,
        rs_exec_ctx_t *ctx,
        uint32_t *wire_updates_counter) {
    rs_neighbor_update_t u;
    uint32_t guard = 0;
    const uint32_t max_updates = 65536u;

    while (rs_queue_pop(&s->notify_queue, &u)) {
        if (++guard > max_updates) {
            return RS_ERR_BUFFER_FULL;
        }
        if (!rs_world_is_chunk_loaded(s->world, u.x, u.z)) {
            continue;
        }
        uint32_t st = rs_world_get_block(s->world, u.x, u.y, u.z);
        rs_block_kind_t k = rs_block_kind(st);
        if (k == RS_BLOCK_WIRE) {
            int32_t rc = rs_wire_propagate(
                    s->world, &s->wire_scratch,
                    u.x, u.y, u.z, RS_WIRE_EVENT_NEIGHBOR,
                    &s->notify_queue,
                    ctx->out_muts, ctx->out_cap, ctx->out_count,
                    wire_updates_counter);
            if (rc != RS_OK) {
                return rc;
            }
        } else if (k != RS_BLOCK_AIR) {
            int32_t rc = rs_component_on_neighbor_update(ctx, u.x, u.y, u.z, u.source_kind);
            if (rc != RS_OK) {
                return rc;
            }
        }
    }
    return RS_OK;
}

int32_t rs_engine_world_wire_update(
        uint64_t world_id, int32_t x, int32_t y, int32_t z, int32_t event_type,
        rs_mutation_t *out_muts, size_t out_cap, size_t *out_count) {
    rs_session_t *s = lookup_session(world_id);
    if (s == NULL) {
        return RS_ERR_INVALID_WORLD;
    }
    if (out_count == NULL || (out_cap > 0 && out_muts == NULL)) {
        return RS_ERR_INVALID_ARG;
    }
    *out_count = 0;
    rs_queue_clear(&s->notify_queue);

    uint32_t wire_updates = 0;
    uint32_t neighbor_updates = 0;
    rs_exec_ctx_t ctx = {
        .world = s->world,
        .sched = &s->sched,
        .notify_queue = &s->notify_queue,
        .out_muts = out_muts,
        .out_cap = out_cap,
        .out_count = out_count,
        .neighbor_updates_counter = &neighbor_updates
    };

    int32_t rc = rs_wire_propagate(
            s->world, &s->wire_scratch,
            x, y, z, (rs_wire_event_t)event_type,
            &s->notify_queue,
            out_muts, out_cap, out_count, &wire_updates);
    if (rc != RS_OK) {
        return rc;
    }
    return drain_notify_queue(s, &ctx, &wire_updates);
}

int32_t rs_engine_world_step_tick(
        uint64_t world_id, int64_t game_time, uint32_t max_ticks,
        rs_mutation_t *out_muts, size_t out_cap, size_t *out_count, rs_step_stats_t *out_stats) {
    rs_session_t *s = lookup_session(world_id);
    if (s == NULL) {
        return RS_ERR_INVALID_WORLD;
    }
    if (out_count == NULL || (out_cap > 0 && out_muts == NULL)) {
        return RS_ERR_INVALID_ARG;
    }

    *out_count = 0;
    s->world->current_game_time = game_time;
    rs_queue_clear(&s->notify_queue);

    uint32_t ticks_executed = 0;
    uint32_t wire_updates = 0;
    uint32_t neighbor_updates = 0;

    rs_exec_ctx_t ctx = {
        .world = s->world,
        .sched = &s->sched,
        .notify_queue = &s->notify_queue,
        .out_muts = out_muts,
        .out_cap = out_cap,
        .out_count = out_count,
        .neighbor_updates_counter = &neighbor_updates
    };

    rs_sched_tick_t tick;
    while (ticks_executed < max_ticks && rs_scheduler_pop_due(&s->sched, game_time, &tick)) {
        ticks_executed++;
        int32_t rc = rs_component_on_scheduled_tick(&ctx, &tick);
        if (rc != RS_OK) {
            return rc;
        }
        rc = drain_notify_queue(s, &ctx, &wire_updates);
        if (rc != RS_OK) {
            return rc;
        }
    }

    if (out_stats != NULL) {
        out_stats->ticks_executed = ticks_executed;
        out_stats->wire_updates = wire_updates;
        out_stats->neighbor_updates = neighbor_updates;
        out_stats->mutations_emitted = (uint32_t)(*out_count);
        out_stats->pending_ticks = (uint32_t)s->sched.count;
        out_stats->active_chunks = (uint32_t)s->world->chunk_count;
        out_stats->status_flags = 0;
        out_stats->reserved = 0;
    }
    return RS_OK;
}

int32_t rs_engine_world_query_block(uint64_t world_id, int32_t x, int32_t y, int32_t z, uint32_t *out_packed) {
    rs_session_t *s = lookup_session(world_id);
    if (s == NULL || out_packed == NULL) {
        return s == NULL ? RS_ERR_INVALID_WORLD : RS_ERR_INVALID_ARG;
    }
    *out_packed = rs_world_get_block(s->world, x, y, z);
    return RS_OK;
}

int32_t rs_engine_self_test(void) {
    uint64_t wid = rs_engine_world_create(-64, 319);
    if (wid == 0u) {
        return RS_ERR_ALLOC;
    }

    /* Place a redstone block at (0, 64, 0) and 3 wires at x=1..3 */
    rs_sync_block_t blocks[4] = {
        { 0, 64, 0, (uint32_t)RS_BLOCK_REDSTONE_BLOCK | RS_BIT_STURDY_TOP },
        { 1, 64, 0, (uint32_t)RS_BLOCK_WIRE },
        { 2, 64, 0, (uint32_t)RS_BLOCK_WIRE },
        { 3, 64, 0, (uint32_t)RS_BLOCK_WIRE }
    };
    if (rs_engine_world_sync_blocks(wid, blocks, 4u) != RS_OK) {
        rs_engine_world_destroy(wid);
        return RS_ERR_INTERNAL;
    }

    rs_mutation_t muts[16];
    size_t mut_count = 0;
    if (rs_engine_world_wire_update(wid, 1, 64, 0, RS_WIRE_EVENT_PLACE, muts, 16u, &mut_count) != RS_OK) {
        rs_engine_world_destroy(wid);
        return RS_ERR_INTERNAL;
    }

    uint32_t p1 = 0, p2 = 0, p3 = 0;
    rs_engine_world_query_block(wid, 1, 64, 0, &p1);
    rs_engine_world_query_block(wid, 2, 64, 0, &p2);
    rs_engine_world_query_block(wid, 3, 64, 0, &p3);
    rs_engine_world_destroy(wid);

    if (rs_block_power(p1) != 15u || rs_block_power(p2) != 14u || rs_block_power(p3) != 13u) {
        return RS_ERR_INTERNAL;
    }
    return RS_OK;
}
