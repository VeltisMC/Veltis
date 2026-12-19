#include "redstone_components.h"
#include "redstone_signals.h"

#include <string.h>

static int32_t emit_mut(rs_exec_ctx_t *ctx, rs_mutation_t mut) {
    if (*ctx->out_count >= ctx->out_cap) {
        return RS_ERR_BUFFER_FULL;
    }
    ctx->out_muts[(*ctx->out_count)++] = mut;
    return RS_OK;
}

static void queue_neighbors_around(rs_exec_ctx_t *ctx, int32_t x, int32_t y, int32_t z, uint32_t source_kind) {
    for (rs_dir_t d = RS_DIR_DOWN; d <= RS_DIR_EAST; ++d) {
        int32_t dx, dy, dz;
        rs_dir_step(d, &dx, &dy, &dz);
        rs_queue_push(ctx->notify_queue, (rs_neighbor_update_t){
            .x = x + dx, .y = y + dy, .z = z + dz,
            .source_kind = source_kind,
            .moved_by_piston = 0
        });
    }
}

static int32_t set_block_and_notify(rs_exec_ctx_t *ctx, int32_t x, int32_t y, int32_t z, uint32_t new_st, uint32_t update_flags) {
    int32_t rc = rs_world_set_block(ctx->world, x, y, z, new_st);
    if (rc != RS_OK) {
        return rc;
    }
    rc = emit_mut(ctx, (rs_mutation_t){
        .x = x, .y = y, .z = z,
        .packed = new_st,
        .type = RS_MUT_SET_BLOCK,
        .param0 = (uint8_t)update_flags,
        .param1 = 0,
        .reserved = 0,
        .extra = (int32_t)update_flags
    });
    if (rc != RS_OK) {
        return rc;
    }
    queue_neighbors_around(ctx, x, y, z, (uint32_t)rs_block_kind(new_st));
    return RS_OK;
}

static bool is_diode_kind(rs_block_kind_t k) {
    return k == RS_BLOCK_REPEATER || k == RS_BLOCK_COMPARATOR;
}

static bool diode_should_prioritize(rs_world_t *w, int32_t x, int32_t y, int32_t z, uint32_t state) {
    rs_dir_t opp = rs_dir_opposite(rs_block_facing(state));
    int32_t dx, dy, dz;
    rs_dir_step(opp, &dx, &dy, &dz);
    uint32_t front = rs_world_get_block(w, x + dx, y + dy, z + dz);
    if (!is_diode_kind(rs_block_kind(front))) {
        return false;
    }
    return rs_block_facing(front) != opp;
}

static uint32_t diode_get_input_signal(rs_world_t *w, int32_t x, int32_t y, int32_t z, uint32_t state) {
    rs_dir_t dir = rs_block_facing(state);
    int32_t dx, dy, dz;
    rs_dir_step(dir, &dx, &dy, &dz);
    int32_t tx = x + dx;
    int32_t ty = y + dy;
    int32_t tz = z + dz;
    uint32_t input = rs_level_get_signal(w, tx, ty, tz, dir);
    if (input >= 15u) {
        return 15u;
    }
    uint32_t target = rs_world_get_block(w, tx, ty, tz);
    if (rs_block_kind(target) == RS_BLOCK_WIRE) {
        uint32_t wp = rs_block_power(target);
        if (wp > input) {
            input = wp;
        }
    }
    return input;
}

static uint32_t diode_get_alternate_signal(rs_world_t *w, int32_t x, int32_t y, int32_t z, uint32_t state, bool only_diodes) {
    rs_dir_t facing = rs_block_facing(state);
    rs_dir_t left = rs_dir_clock_wise(facing);
    rs_dir_t right = rs_dir_counter_clock_wise(facing);

    int32_t dx, dy, dz;
    rs_dir_step(left, &dx, &dy, &dz);
    uint32_t s1 = rs_level_get_control_input_signal(w, x + dx, y + dy, z + dz, left, only_diodes);

    rs_dir_step(right, &dx, &dy, &dz);
    uint32_t s2 = rs_level_get_control_input_signal(w, x + dx, y + dy, z + dz, right, only_diodes);

    return s1 > s2 ? s1 : s2;
}

static uint32_t comparator_get_input_signal(rs_world_t *w, int32_t x, int32_t y, int32_t z, uint32_t state) {
    uint32_t sig = diode_get_input_signal(w, x, y, z, state);
    if (sig >= 15u) {
        return 15u;
    }
    rs_dir_t dir = rs_block_facing(state);
    int32_t dx, dy, dz;
    rs_dir_step(dir, &dx, &dy, &dz);
    int32_t tx = x + dx;
    int32_t ty = y + dy;
    int32_t tz = z + dz;
    uint32_t target = rs_world_get_block(w, tx, ty, tz);
    rs_block_kind_t tk = rs_block_kind(target);
    if (tk == RS_BLOCK_CONTAINER || tk == RS_BLOCK_CAULDRON_ANALOG || tk == RS_BLOCK_LECTERN) {
        uint32_t analog = rs_block_analog(target);
        if (analog > sig) {
            sig = analog;
        }
    } else if (rs_block_is_conductor(target)) {
        uint32_t behind = rs_world_get_block(w, tx + dx, ty + dy, tz + dz);
        rs_block_kind_t bk = rs_block_kind(behind);
        if (bk == RS_BLOCK_CONTAINER || bk == RS_BLOCK_CAULDRON_ANALOG || bk == RS_BLOCK_LECTERN) {
            uint32_t analog = rs_block_analog(behind);
            if (analog > sig) {
                sig = analog;
            }
        }
    }
    return sig;
}

static uint32_t comparator_calculate_output(rs_world_t *w, int32_t x, int32_t y, int32_t z, uint32_t state) {
    uint32_t input = comparator_get_input_signal(w, x, y, z, state);
    uint32_t side = diode_get_alternate_signal(w, x, y, z, state, false);
    if (rs_block_aux2(state) == 1u) { /* SUBTRACT */
        return (input > side) ? (input - side) : 0u;
    }
    return (input >= side) ? input : 0u;
}

static bool torch_has_neighbor_signal(rs_world_t *w, int32_t x, int32_t y, int32_t z, uint32_t state) {
    if (rs_block_kind(state) == RS_BLOCK_WALL_TORCH) {
        rs_dir_t opp = rs_dir_opposite(rs_block_facing(state));
        int32_t dx, dy, dz;
        rs_dir_step(opp, &dx, &dy, &dz);
        return rs_level_has_signal(w, x + dx, y + dy, z + dz, opp);
    }
    return rs_level_has_signal(w, x, y - 1, z, RS_DIR_DOWN);
}

static bool piston_has_neighbor_signal(rs_world_t *w, int32_t x, int32_t y, int32_t z, rs_dir_t facing) {
    for (rs_dir_t d = RS_DIR_DOWN; d <= RS_DIR_EAST; ++d) {
        if (d == facing) {
            continue;
        }
        int32_t dx, dy, dz;
        rs_dir_step(d, &dx, &dy, &dz);
        if (rs_level_has_signal(w, x + dx, y + dy, z + dz, d)) {
            return true;
        }
    }
    if (rs_level_has_signal(w, x, y, z, RS_DIR_DOWN)) {
        return true;
    }
    /* Quasi-connectivity at pos.above() */
    for (rs_dir_t d = RS_DIR_DOWN; d <= RS_DIR_EAST; ++d) {
        if (d == RS_DIR_DOWN) {
            continue;
        }
        int32_t dx, dy, dz;
        rs_dir_step(d, &dx, &dy, &dz);
        if (rs_level_has_signal(w, x + dx, y + 1 + dy, z + dz, d)) {
            return true;
        }
    }
    return false;
}

bool rs_piston_can_push(rs_world_t *w, int32_t x, int32_t y, int32_t z, rs_dir_t facing, bool extending) {
    if (!extending) {
        return true;
    }
    int32_t dx, dy, dz;
    rs_dir_step(facing, &dx, &dy, &dz);

    int32_t count = 0;
    int32_t cx = x + dx;
    int32_t cy = y + dy;
    int32_t cz = z + dz;
    while (count < 12) {
        if (cy < w->min_y || cy > w->max_y) {
            return false;
        }
        uint32_t st = rs_world_get_block(w, cx, cy, cz);
        rs_block_kind_t k = rs_block_kind(st);
        if (k == RS_BLOCK_AIR) {
            return true;
        }
        if ((st & (RS_BIT_IMMOVABLE | RS_BIT_BLOCK_ENTITY)) != 0 || k == RS_BLOCK_IMMOVABLE) {
            return false;
        }
        if ((k == RS_BLOCK_PISTON || k == RS_BLOCK_STICKY_PISTON) && rs_block_active(st)) {
            return false;
        }
        count++;
        cx += dx;
        cy += dy;
        cz += dz;
    }
    /* 13th block must be air */
    if (cy < w->min_y || cy > w->max_y) {
        return false;
    }
    return rs_block_kind(rs_world_get_block(w, cx, cy, cz)) == RS_BLOCK_AIR;
}

int32_t rs_component_on_neighbor_update(rs_exec_ctx_t *ctx, int32_t x, int32_t y, int32_t z, uint32_t source_kind) {
    (void)source_kind;
    if (!rs_world_is_chunk_loaded(ctx->world, x, z)) {
        return RS_OK;
    }
    uint32_t st = rs_world_get_block(ctx->world, x, y, z);
    rs_block_kind_t k = rs_block_kind(st);
    int64_t gt = ctx->world->current_game_time;

    if (ctx->neighbor_updates_counter != NULL) {
        (*ctx->neighbor_updates_counter)++;
    }

    switch (k) {
        case RS_BLOCK_TORCH:
        case RS_BLOCK_WALL_TORCH: {
            bool lit = rs_block_active(st);
            bool has_sig = torch_has_neighbor_signal(ctx->world, x, y, z, st);
            if (lit == has_sig && !rs_scheduler_has_scheduled_this_tick(ctx->sched, x, y, z, gt)) {
                return rs_scheduler_schedule(ctx->sched, x, y, z, gt + 2, RS_PRIO_NORMAL, (uint32_t)k);
            }
            return RS_OK;
        }

        case RS_BLOCK_REPEATER: {
            bool locked = diode_get_alternate_signal(ctx->world, x, y, z, st, true) > 0u;
            uint32_t new_st = rs_block_set_flag2(st, locked);
            if (new_st != st) {
                int32_t rc = rs_world_set_block(ctx->world, x, y, z, new_st);
                if (rc != RS_OK) return rc;
                rc = emit_mut(ctx, (rs_mutation_t){
                    .x = x, .y = y, .z = z, .packed = new_st,
                    .type = RS_MUT_SET_BLOCK, .param0 = 2, .extra = 2
                });
                if (rc != RS_OK) return rc;
            }
            if (!locked) {
                bool powered = rs_block_active(new_st);
                bool should_power = diode_get_input_signal(ctx->world, x, y, z, new_st) > 0u;
                if (powered != should_power && !rs_scheduler_has_scheduled_this_tick(ctx->sched, x, y, z, gt)) {
                    int32_t prio = RS_PRIO_HIGH;
                    if (diode_should_prioritize(ctx->world, x, y, z, new_st)) {
                        prio = RS_PRIO_EXTREMELY_HIGH;
                    } else if (!should_power) {
                        prio = RS_PRIO_VERY_HIGH;
                    }
                    int32_t delay = (int32_t)(rs_block_aux2(new_st) + 1u) * 2;
                    return rs_scheduler_schedule(ctx->sched, x, y, z, gt + delay, prio, (uint32_t)k);
                }
            }
            return RS_OK;
        }

        case RS_BLOCK_COMPARATOR: {
            if (!rs_scheduler_has_scheduled_this_tick(ctx->sched, x, y, z, gt)) {
                uint32_t new_out = comparator_calculate_output(ctx->world, x, y, z, st);
                uint32_t old_out = rs_block_power(st);
                if (new_out != old_out || rs_block_active(st) != (new_out > 0u)) {
                    int32_t prio = diode_should_prioritize(ctx->world, x, y, z, st) ? RS_PRIO_HIGH : RS_PRIO_NORMAL;
                    return rs_scheduler_schedule(ctx->sched, x, y, z, gt + 2, prio, (uint32_t)k);
                }
            }
            return RS_OK;
        }

        case RS_BLOCK_LAMP: {
            bool lit = rs_block_active(st);
            bool has_sig = rs_level_has_neighbor_signal(ctx->world, x, y, z);
            if (lit != has_sig) {
                if (lit) {
                    return rs_scheduler_schedule(ctx->sched, x, y, z, gt + 4, RS_PRIO_NORMAL, (uint32_t)k);
                }
                return set_block_and_notify(ctx, x, y, z, rs_block_set_active(st, true), 2);
            }
            return RS_OK;
        }

        case RS_BLOCK_COPPER_BULB: {
            bool was_powered = rs_block_flag2(st);
            bool has_sig = rs_level_has_neighbor_signal(ctx->world, x, y, z);
            if (has_sig != was_powered) {
                uint32_t next = rs_block_set_flag2(st, has_sig);
                if (has_sig) {
                    next = rs_block_set_active(next, !rs_block_active(st));
                }
                return set_block_and_notify(ctx, x, y, z, next, 3);
            }
            return RS_OK;
        }

        case RS_BLOCK_HOPPER: {
            bool should_enable = !rs_level_has_neighbor_signal(ctx->world, x, y, z);
            if (should_enable != rs_block_active(st)) {
                return set_block_and_notify(ctx, x, y, z, rs_block_set_active(st, should_enable), 2);
            }
            return RS_OK;
        }

        case RS_BLOCK_DOOR:
        case RS_BLOCK_TRAPDOOR:
        case RS_BLOCK_FENCE_GATE: {
            bool has_sig = rs_level_has_neighbor_signal(ctx->world, x, y, z);
            if (has_sig != rs_block_active(st)) {
                uint32_t next = rs_block_set_active(st, has_sig);
                next = rs_block_set_flag2(next, has_sig);
                return set_block_and_notify(ctx, x, y, z, next, 2);
            }
            return RS_OK;
        }

        case RS_BLOCK_POWERED_RAIL:
        case RS_BLOCK_ACTIVATOR_RAIL: {
            bool has_sig = rs_level_has_neighbor_signal(ctx->world, x, y, z);
            if (has_sig != rs_block_active(st)) {
                return set_block_and_notify(ctx, x, y, z, rs_block_set_active(st, has_sig), 3);
            }
            return RS_OK;
        }

        case RS_BLOCK_DISPENSER:
        case RS_BLOCK_DROPPER:
        case RS_BLOCK_CRAFTER: {
            bool has_sig = rs_level_has_neighbor_signal(ctx->world, x, y, z) ||
                           rs_level_has_neighbor_signal(ctx->world, x, y + 1, z);
            bool triggered = rs_block_flag2(st);
            if (has_sig && !triggered) {
                int32_t rc = rs_world_set_block(ctx->world, x, y, z, rs_block_set_flag2(st, true));
                if (rc != RS_OK) return rc;
                rc = emit_mut(ctx, (rs_mutation_t){
                    .x = x, .y = y, .z = z, .packed = rs_block_set_flag2(st, true),
                    .type = RS_MUT_SET_BLOCK, .param0 = 2, .extra = 2
                });
                if (rc != RS_OK) return rc;
                return rs_scheduler_schedule(ctx->sched, x, y, z, gt + 4, RS_PRIO_NORMAL, (uint32_t)k);
            } else if (!has_sig && triggered) {
                uint32_t next = rs_block_set_flag2(st, false);
                int32_t rc = rs_world_set_block(ctx->world, x, y, z, next);
                if (rc != RS_OK) return rc;
                return emit_mut(ctx, (rs_mutation_t){
                    .x = x, .y = y, .z = z, .packed = next,
                    .type = RS_MUT_SET_BLOCK, .param0 = 2, .extra = 2
                });
            }
            return RS_OK;
        }

        case RS_BLOCK_NOTE_BLOCK:
        case RS_BLOCK_BELL:
        case RS_BLOCK_TNT: {
            bool has_sig = rs_level_has_neighbor_signal(ctx->world, x, y, z);
            if (has_sig != rs_block_active(st)) {
                uint32_t next = rs_block_set_active(st, has_sig);
                int32_t rc = set_block_and_notify(ctx, x, y, z, next, 3);
                if (rc != RS_OK) return rc;
                if (has_sig) {
                    return emit_mut(ctx, (rs_mutation_t){
                        .x = x, .y = y, .z = z, .packed = next,
                        .type = RS_MUT_NEIGHBOR_NOTIFY,
                        .param0 = (uint8_t)k, .param1 = 0, .extra = 1
                    });
                }
            }
            return RS_OK;
        }

        case RS_BLOCK_PISTON:
        case RS_BLOCK_STICKY_PISTON: {
            rs_dir_t facing = rs_block_facing(st);
            bool extended = rs_block_active(st);
            bool has_sig = piston_has_neighbor_signal(ctx->world, x, y, z, facing);
            if (has_sig && !extended) {
                if (rs_piston_can_push(ctx->world, x, y, z, facing, true)) {
                    return emit_mut(ctx, (rs_mutation_t){
                        .x = x, .y = y, .z = z, .packed = st,
                        .type = RS_MUT_BLOCK_EVENT,
                        .param0 = 0, /* TRIGGER_EXTEND */
                        .param1 = (uint8_t)facing,
                        .extra = 0
                    });
                }
            } else if (!has_sig && extended) {
                return emit_mut(ctx, (rs_mutation_t){
                    .x = x, .y = y, .z = z, .packed = st,
                    .type = RS_MUT_BLOCK_EVENT,
                    .param0 = 1, /* TRIGGER_CONTRACT */
                    .param1 = (uint8_t)facing,
                    .extra = 0
                });
            }
            return RS_OK;
        }

        default:
            return RS_OK;
    }
}

int32_t rs_component_on_scheduled_tick(rs_exec_ctx_t *ctx, const rs_sched_tick_t *tick) {
    int32_t x = tick->x;
    int32_t y = tick->y;
    int32_t z = tick->z;
    if (!rs_world_is_chunk_loaded(ctx->world, x, z)) {
        return RS_OK;
    }
    uint32_t st = rs_world_get_block(ctx->world, x, y, z);
    rs_block_kind_t k = rs_block_kind(st);
    if ((uint32_t)k != tick->block_kind) {
        return RS_OK;
    }
    int64_t gt = ctx->world->current_game_time;

    switch (k) {
        case RS_BLOCK_TORCH:
        case RS_BLOCK_WALL_TORCH: {
            bool lit = rs_block_active(st);
            bool has_sig = torch_has_neighbor_signal(ctx->world, x, y, z, st);
            if (lit) {
                if (has_sig) {
                    uint32_t next = rs_block_set_active(st, false);
                    int32_t rc = set_block_and_notify(ctx, x, y, z, next, 3);
                    if (rc != RS_OK) return rc;
                    if (rs_world_check_torch_burnout(ctx->world, x, y, z, gt, true)) {
                        rc = rs_scheduler_schedule(ctx->sched, x, y, z, gt + 160, RS_PRIO_NORMAL, (uint32_t)k);
                        if (rc != RS_OK) return rc;
                    }
                }
            } else if (!has_sig && !rs_world_check_torch_burnout(ctx->world, x, y, z, gt, false)) {
                return set_block_and_notify(ctx, x, y, z, rs_block_set_active(st, true), 3);
            }
            return RS_OK;
        }

        case RS_BLOCK_REPEATER: {
            if (rs_block_flag2(st)) { /* locked */
                return RS_OK;
            }
            bool powered = rs_block_active(st);
            bool should_power = diode_get_input_signal(ctx->world, x, y, z, st) > 0u;
            if (powered && !should_power) {
                return set_block_and_notify(ctx, x, y, z, rs_block_set_active(st, false), 2);
            } else if (!powered) {
                uint32_t next = rs_block_set_active(st, true);
                int32_t rc = set_block_and_notify(ctx, x, y, z, next, 2);
                if (rc != RS_OK) return rc;
                if (!should_power) {
                    int32_t delay = (int32_t)(rs_block_aux2(next) + 1u) * 2;
                    return rs_scheduler_schedule(ctx->sched, x, y, z, gt + delay, RS_PRIO_VERY_HIGH, (uint32_t)k);
                }
            }
            return RS_OK;
        }

        case RS_BLOCK_COMPARATOR: {
            uint32_t new_out = comparator_calculate_output(ctx->world, x, y, z, st);
            uint32_t old_out = rs_block_power(st);
            if (new_out != old_out || rs_block_active(st) != (new_out > 0u)) {
                uint32_t next = rs_block_set_power(st, new_out);
                next = rs_block_set_active(next, new_out > 0u);
                return set_block_and_notify(ctx, x, y, z, next, 2);
            }
            return RS_OK;
        }

        case RS_BLOCK_OBSERVER: {
            if (rs_block_active(st)) {
                return set_block_and_notify(ctx, x, y, z, rs_block_set_active(st, false), 2);
            } else {
                uint32_t next = rs_block_set_active(st, true);
                int32_t rc = set_block_and_notify(ctx, x, y, z, next, 2);
                if (rc != RS_OK) return rc;
                return rs_scheduler_schedule(ctx->sched, x, y, z, gt + 2, RS_PRIO_NORMAL, (uint32_t)k);
            }
        }

        case RS_BLOCK_LAMP: {
            if (rs_block_active(st) && !rs_level_has_neighbor_signal(ctx->world, x, y, z)) {
                return set_block_and_notify(ctx, x, y, z, rs_block_set_active(st, false), 2);
            }
            return RS_OK;
        }

        case RS_BLOCK_DISPENSER:
        case RS_BLOCK_DROPPER:
        case RS_BLOCK_CRAFTER: {
            return emit_mut(ctx, (rs_mutation_t){
                .x = x, .y = y, .z = z, .packed = st,
                .type = RS_MUT_BLOCK_EVENT,
                .param0 = 1,
                .param1 = (uint8_t)k,
                .extra = 0
            });
        }

        case RS_BLOCK_BUTTON:
        case RS_BLOCK_PRESSURE_PLATE:
        case RS_BLOCK_TARGET:
        case RS_BLOCK_TRIPWIRE_HOOK: {
            if (rs_block_active(st) || rs_block_power(st) > 0u) {
                uint32_t next = rs_block_set_power(rs_block_set_active(st, false), 0u);
                return set_block_and_notify(ctx, x, y, z, next, 3);
            }
            return RS_OK;
        }

        default:
            return RS_OK;
    }
}
