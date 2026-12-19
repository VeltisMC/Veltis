#include "redstone_signals.h"

bool rs_state_is_signal_source(uint32_t state) {
    switch (rs_block_kind(state)) {
        case RS_BLOCK_WIRE:
        case RS_BLOCK_TORCH:
        case RS_BLOCK_WALL_TORCH:
        case RS_BLOCK_REPEATER:
        case RS_BLOCK_COMPARATOR:
        case RS_BLOCK_OBSERVER:
        case RS_BLOCK_REDSTONE_BLOCK:
        case RS_BLOCK_LEVER:
        case RS_BLOCK_BUTTON:
        case RS_BLOCK_PRESSURE_PLATE:
        case RS_BLOCK_TARGET:
        case RS_BLOCK_DAYLIGHT:
        case RS_BLOCK_DETECTOR_RAIL:
        case RS_BLOCK_TRIPWIRE_HOOK:
        case RS_BLOCK_LECTERN:
        case RS_BLOCK_LIGHTNING_ROD:
        case RS_BLOCK_SCULK_SENSOR:
            return true;
        default:
            return false;
    }
}

bool rs_wire_should_connect_to(uint32_t state, rs_dir_t dir_from_wire) {
    rs_block_kind_t k = rs_block_kind(state);
    switch (k) {
        case RS_BLOCK_WIRE:
        case RS_BLOCK_TARGET:
        case RS_BLOCK_REDSTONE_BLOCK:
        case RS_BLOCK_TORCH:
        case RS_BLOCK_WALL_TORCH:
        case RS_BLOCK_LEVER:
        case RS_BLOCK_BUTTON:
        case RS_BLOCK_PRESSURE_PLATE:
        case RS_BLOCK_DAYLIGHT:
        case RS_BLOCK_DETECTOR_RAIL:
        case RS_BLOCK_TRIPWIRE_HOOK:
        case RS_BLOCK_LECTERN:
        case RS_BLOCK_LIGHTNING_ROD:
        case RS_BLOCK_SCULK_SENSOR:
            return true;
        case RS_BLOCK_REPEATER:
        case RS_BLOCK_COMPARATOR: {
            rs_dir_t facing = rs_block_facing(state);
            return dir_from_wire == facing || dir_from_wire == rs_dir_opposite(facing);
        }
        case RS_BLOCK_OBSERVER:
            return dir_from_wire == rs_block_facing(state);
        default:
            return false;
    }
}

static rs_wire_side_t get_connecting_side(rs_world_t *w, int32_t x, int32_t y, int32_t z, rs_dir_t dir, bool can_connect_up) {
    int32_t dx, dy, dz;
    rs_dir_step(dir, &dx, &dy, &dz);
    int32_t rx = x + dx;
    int32_t ry = y + dy;
    int32_t rz = z + dz;
    uint32_t rel = rs_world_get_block(w, rx, ry, rz);

    if (can_connect_up) {
        bool placeable_above = (rs_block_kind(rel) == RS_BLOCK_TRAPDOOR) || rs_block_is_sturdy_top(rel);
        if (placeable_above) {
            uint32_t above_rel = rs_world_get_block(w, rx, ry + 1, rz);
            if (rs_wire_should_connect_to(above_rel, RS_DIR_DOWN)) {
                /* Sturdy face toward wire (dir_opposite) yields UP, else SIDE */
                if (rs_block_is_conductor(rel) || rs_block_is_sturdy_top(rel)) {
                    return RS_SIDE_UP;
                }
                return RS_SIDE_SIDE;
            }
        }
    }

    if (!rs_wire_should_connect_to(rel, dir)) {
        if (!rs_block_is_conductor(rel)) {
            uint32_t below_rel = rs_world_get_block(w, rx, ry - 1, rz);
            if (rs_wire_should_connect_to(below_rel, RS_DIR_DOWN)) {
                return RS_SIDE_SIDE;
            }
        }
        return RS_SIDE_NONE;
    }
    return RS_SIDE_SIDE;
}

uint32_t rs_wire_compute_connections(rs_world_t *w, int32_t x, int32_t y, int32_t z, uint32_t state) {
    bool was_dot = ((state & RS_MASK_WIRE_SIDES) == 0);
    bool can_connect_up = !rs_block_is_conductor(rs_world_get_block(w, x, y + 1, z));

    uint32_t res = state & ~RS_MASK_WIRE_SIDES;
    for (rs_dir_t d = RS_DIR_NORTH; d <= RS_DIR_EAST; ++d) {
        rs_wire_side_t side = get_connecting_side(w, x, y, z, d, can_connect_up);
        res = rs_wire_set_side(res, d, side);
    }

    if (was_dot && ((res & RS_MASK_WIRE_SIDES) == 0)) {
        return res;
    }

    bool n = rs_wire_get_side(res, RS_DIR_NORTH) != RS_SIDE_NONE;
    bool s = rs_wire_get_side(res, RS_DIR_SOUTH) != RS_SIDE_NONE;
    bool e = rs_wire_get_side(res, RS_DIR_EAST) != RS_SIDE_NONE;
    bool west = rs_wire_get_side(res, RS_DIR_WEST) != RS_SIDE_NONE;
    bool ns_empty = !n && !s;
    bool ew_empty = !e && !west;

    if (!west && ns_empty) {
        res = rs_wire_set_side(res, RS_DIR_WEST, RS_SIDE_SIDE);
    }
    if (!e && ns_empty) {
        res = rs_wire_set_side(res, RS_DIR_EAST, RS_SIDE_SIDE);
    }
    if (!n && ew_empty) {
        res = rs_wire_set_side(res, RS_DIR_NORTH, RS_SIDE_SIDE);
    }
    if (!s && ew_empty) {
        res = rs_wire_set_side(res, RS_DIR_SOUTH, RS_SIDE_SIDE);
    }
    return res;
}

uint32_t rs_state_get_signal(rs_world_t *w, int32_t x, int32_t y, int32_t z, uint32_t state, rs_dir_t dir) {
    rs_block_kind_t k = rs_block_kind(state);
    switch (k) {
        case RS_BLOCK_WIRE: {
            if (dir == RS_DIR_DOWN) {
                return 0;
            }
            uint32_t power = rs_block_power(state);
            if (power == 0) {
                return 0;
            }
            if (dir == RS_DIR_UP) {
                return power;
            }
            uint32_t conn = rs_wire_compute_connections(w, x, y, z, state);
            return rs_wire_get_side(conn, rs_dir_opposite(dir)) != RS_SIDE_NONE ? power : 0;
        }
        case RS_BLOCK_TORCH:
            return (rs_block_active(state) && dir != RS_DIR_UP) ? 15u : 0u;
        case RS_BLOCK_WALL_TORCH:
            return (rs_block_active(state) && rs_block_facing(state) != dir) ? 15u : 0u;
        case RS_BLOCK_REPEATER:
            return (rs_block_active(state) && rs_block_facing(state) == dir) ? 15u : 0u;
        case RS_BLOCK_COMPARATOR:
            return (rs_block_active(state) && rs_block_facing(state) == dir) ? rs_block_power(state) : 0u;
        case RS_BLOCK_OBSERVER:
            return (rs_block_active(state) && rs_block_facing(state) == dir) ? 15u : 0u;
        case RS_BLOCK_REDSTONE_BLOCK:
            return 15u;
        case RS_BLOCK_LEVER:
        case RS_BLOCK_BUTTON:
            return rs_block_active(state) ? 15u : 0u;
        case RS_BLOCK_PRESSURE_PLATE:
        case RS_BLOCK_TARGET:
        case RS_BLOCK_DAYLIGHT:
            return rs_block_power(state);
        case RS_BLOCK_DETECTOR_RAIL:
        case RS_BLOCK_TRIPWIRE_HOOK:
        case RS_BLOCK_LECTERN:
        case RS_BLOCK_LIGHTNING_ROD:
        case RS_BLOCK_SCULK_SENSOR:
            return rs_block_active(state) ? (rs_block_power(state) > 0 ? rs_block_power(state) : 15u) : 0u;
        default:
            return 0u;
    }
}

uint32_t rs_state_get_direct_signal(rs_world_t *w, int32_t x, int32_t y, int32_t z, uint32_t state, rs_dir_t dir) {
    rs_block_kind_t k = rs_block_kind(state);
    switch (k) {
        case RS_BLOCK_WIRE:
        case RS_BLOCK_REPEATER:
        case RS_BLOCK_COMPARATOR:
            return rs_state_get_signal(w, x, y, z, state, dir);
        case RS_BLOCK_TORCH:
        case RS_BLOCK_WALL_TORCH:
            return (dir == RS_DIR_DOWN) ? rs_state_get_signal(w, x, y, z, state, dir) : 0u;
        case RS_BLOCK_OBSERVER:
            return (rs_block_active(state) && rs_block_facing(state) == dir) ? 15u : 0u;
        case RS_BLOCK_LEVER:
        case RS_BLOCK_BUTTON: {
            if (!rs_block_active(state)) {
                return 0u;
            }
            rs_attach_face_t face = (rs_attach_face_t)rs_block_aux2(state);
            rs_dir_t connected;
            if (face == RS_FACE_FLOOR) {
                connected = RS_DIR_DOWN;
            } else if (face == RS_FACE_CEILING) {
                connected = RS_DIR_UP;
            } else {
                connected = rs_dir_opposite(rs_block_facing(state));
            }
            return (connected == rs_dir_opposite(dir)) ? 15u : 0u;
        }
        case RS_BLOCK_PRESSURE_PLATE:
            return (dir == RS_DIR_UP) ? rs_block_power(state) : 0u;
        case RS_BLOCK_DETECTOR_RAIL:
            return (dir == RS_DIR_UP && rs_block_active(state)) ? 15u : 0u;
        case RS_BLOCK_TRIPWIRE_HOOK:
            return (rs_block_active(state) && rs_block_facing(state) == dir) ? 15u : 0u;
        case RS_BLOCK_LECTERN:
            return (dir == RS_DIR_UP && rs_block_active(state)) ? 15u : 0u;
        case RS_BLOCK_LIGHTNING_ROD:
            return (rs_block_active(state) && rs_block_facing(state) == dir) ? 15u : 0u;
        default:
            return 0u;
    }
}

uint32_t rs_level_get_direct_signal(rs_world_t *w, int32_t x, int32_t y, int32_t z, rs_dir_t dir) {
    uint32_t st = rs_world_get_block(w, x, y, z);
    return rs_state_get_direct_signal(w, x, y, z, st, dir);
}

uint32_t rs_level_get_direct_signal_to(rs_world_t *w, int32_t x, int32_t y, int32_t z) {
    uint32_t best = 0;
    for (rs_dir_t d = RS_DIR_DOWN; d <= RS_DIR_EAST; ++d) {
        int32_t dx, dy, dz;
        rs_dir_step(d, &dx, &dy, &dz);
        uint32_t s = rs_level_get_direct_signal(w, x + dx, y + dy, z + dz, d);
        if (s > best) {
            best = s;
            if (best >= 15u) {
                return 15u;
            }
        }
    }
    return best;
}

uint32_t rs_level_get_signal(rs_world_t *w, int32_t x, int32_t y, int32_t z, rs_dir_t dir) {
    uint32_t st = rs_world_get_block(w, x, y, z);
    uint32_t sig = rs_state_get_signal(w, x, y, z, st, dir);
    if (rs_block_is_conductor(st)) {
        uint32_t direct = rs_level_get_direct_signal_to(w, x, y, z);
        if (direct > sig) {
            sig = direct;
        }
    }
    return sig;
}

bool rs_level_has_signal(rs_world_t *w, int32_t x, int32_t y, int32_t z, rs_dir_t dir) {
    return rs_level_get_signal(w, x, y, z, dir) > 0u;
}

uint32_t rs_level_get_best_neighbor_signal(rs_world_t *w, int32_t x, int32_t y, int32_t z) {
    uint32_t best = 0;
    for (rs_dir_t d = RS_DIR_DOWN; d <= RS_DIR_EAST; ++d) {
        int32_t dx, dy, dz;
        rs_dir_step(d, &dx, &dy, &dz);
        uint32_t s = rs_level_get_signal(w, x + dx, y + dy, z + dz, d);
        if (s > best) {
            best = s;
            if (best >= 15u) {
                return 15u;
            }
        }
    }
    return best;
}

bool rs_level_has_neighbor_signal(rs_world_t *w, int32_t x, int32_t y, int32_t z) {
    for (rs_dir_t d = RS_DIR_DOWN; d <= RS_DIR_EAST; ++d) {
        int32_t dx, dy, dz;
        rs_dir_step(d, &dx, &dy, &dz);
        if (rs_level_get_signal(w, x + dx, y + dy, z + dz, d) > 0u) {
            return true;
        }
    }
    return false;
}

uint32_t rs_level_get_control_input_signal(rs_world_t *w, int32_t x, int32_t y, int32_t z, rs_dir_t dir, bool only_diodes) {
    uint32_t st = rs_world_get_block(w, x, y, z);
    rs_block_kind_t k = rs_block_kind(st);
    if (k == RS_BLOCK_REPEATER || k == RS_BLOCK_COMPARATOR) {
        return rs_state_get_direct_signal(w, x, y, z, st, dir);
    }
    if (only_diodes) {
        return 0u;
    }
    if (k == RS_BLOCK_REDSTONE_BLOCK) {
        return 15u;
    }
    if (k == RS_BLOCK_WIRE) {
        return rs_block_power(st);
    }
    return rs_state_get_direct_signal(w, x, y, z, st, dir);
}
