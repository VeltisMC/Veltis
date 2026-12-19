#include "redstone_wire.h"
#include "redstone_signals.h"

#include <stdlib.h>
#include <string.h>

static uint64_t hash_pos(int32_t x, int32_t y, int32_t z) {
    uint64_t h = ((uint64_t)(uint32_t)x * UINT64_C(0x9E3779B97F4A7C15)) ^
                 ((uint64_t)(uint32_t)y * UINT64_C(0xBF58476D1CE4E5B9)) ^
                 ((uint64_t)(uint32_t)z * UINT64_C(0x94D049BB133111EB));
    h ^= h >> 30;
    h *= UINT64_C(0xBF58476D1CE4E5B9);
    h ^= h >> 27;
    return h;
}

int32_t rs_wire_scratch_init(rs_wire_scratch_t *s) {
    memset(s, 0, sizeof(*s));
    s->node_cap = 256u;
    s->nodes = (rs_wire_node_t *)malloc(s->node_cap * sizeof(rs_wire_node_t));
    s->hash_cap = 512u;
    s->hash_slots = (int32_t *)malloc(s->hash_cap * sizeof(int32_t));
    if (s->nodes == NULL || s->hash_slots == NULL) {
        rs_wire_scratch_free(s);
        return RS_ERR_ALLOC;
    }
    for (int p = 0; p < 16; ++p) {
        s->bucket_cap[p] = 64u;
        s->buckets[p] = (uint32_t *)malloc(s->bucket_cap[p] * sizeof(uint32_t));
        if (s->buckets[p] == NULL) {
            rs_wire_scratch_free(s);
            return RS_ERR_ALLOC;
        }
    }
    return RS_OK;
}

void rs_wire_scratch_free(rs_wire_scratch_t *s) {
    if (s == NULL) {
        return;
    }
    free(s->nodes);
    free(s->hash_slots);
    for (int p = 0; p < 16; ++p) {
        free(s->buckets[p]);
    }
    memset(s, 0, sizeof(*s));
}

static void reset_scratch(rs_wire_scratch_t *s) {
    s->node_count = 0;
    memset(s->hash_slots, -1, s->hash_cap * sizeof(int32_t));
    for (int p = 0; p < 16; ++p) {
        s->bucket_count[p] = 0;
    }
}

static int32_t rehash_nodes(rs_wire_scratch_t *s, size_t new_hash_cap) {
    int32_t *slots = (int32_t *)malloc(new_hash_cap * sizeof(int32_t));
    if (slots == NULL) {
        return RS_ERR_ALLOC;
    }
    memset(slots, -1, new_hash_cap * sizeof(int32_t));
    size_t mask = new_hash_cap - 1u;
    for (size_t i = 0; i < s->node_count; ++i) {
        size_t idx = (size_t)(hash_pos(s->nodes[i].x, s->nodes[i].y, s->nodes[i].z) & mask);
        while (slots[idx] >= 0) {
            idx = (idx + 1u) & mask;
        }
        slots[idx] = (int32_t)i;
    }
    free(s->hash_slots);
    s->hash_slots = slots;
    s->hash_cap = new_hash_cap;
    return RS_OK;
}

static int32_t find_or_add_wire(rs_wire_scratch_t *s, int32_t x, int32_t y, int32_t z, uint32_t state, bool *added) {
    if ((s->node_count + 1u) * 2u >= s->hash_cap) {
        if (rehash_nodes(s, s->hash_cap * 2u) != RS_OK) {
            return -1;
        }
    }
    size_t mask = s->hash_cap - 1u;
    size_t idx = (size_t)(hash_pos(x, y, z) & mask);
    while (s->hash_slots[idx] >= 0) {
        int32_t ni = s->hash_slots[idx];
        if (s->nodes[ni].x == x && s->nodes[ni].y == y && s->nodes[ni].z == z) {
            *added = false;
            return ni;
        }
        idx = (idx + 1u) & mask;
    }

    if (s->node_count == s->node_cap) {
        size_t new_cap = s->node_cap * 2u;
        rs_wire_node_t *grown = (rs_wire_node_t *)realloc(s->nodes, new_cap * sizeof(rs_wire_node_t));
        if (grown == NULL) {
            return -1;
        }
        s->nodes = grown;
        s->node_cap = new_cap;
    }

    int32_t ni = (int32_t)s->node_count++;
    s->nodes[ni] = (rs_wire_node_t){
        .x = x, .y = y, .z = z,
        .old_state = state,
        .new_power = 0,
        .visited = 0
    };
    s->hash_slots[idx] = ni;
    *added = true;
    return ni;
}

static int32_t push_bucket(rs_wire_scratch_t *s, uint32_t power, uint32_t node_idx) {
    if (power > 15u) {
        power = 15u;
    }
    if (s->bucket_count[power] == s->bucket_cap[power]) {
        size_t new_cap = s->bucket_cap[power] * 2u;
        uint32_t *grown = (uint32_t *)realloc(s->buckets[power], new_cap * sizeof(uint32_t));
        if (grown == NULL) {
            return RS_ERR_ALLOC;
        }
        s->buckets[power] = grown;
        s->bucket_cap[power] = new_cap;
    }
    s->buckets[power][s->bucket_count[power]++] = node_idx;
    return RS_OK;
}

/* Computes external (non-wire) block signal entering a wire at (x, y, z) */
static uint32_t get_external_signal(rs_world_t *w, int32_t x, int32_t y, int32_t z) {
    uint32_t best = 0;
    for (rs_dir_t d = RS_DIR_DOWN; d <= RS_DIR_EAST; ++d) {
        int32_t dx, dy, dz;
        rs_dir_step(d, &dx, &dy, &dz);
        int32_t nx = x + dx;
        int32_t ny = y + dy;
        int32_t nz = z + dz;
        uint32_t nst = rs_world_get_block(w, nx, ny, nz);
        if (rs_block_kind(nst) == RS_BLOCK_WIRE) {
            continue;
        }
        uint32_t sig = rs_state_get_signal(w, nx, ny, nz, nst, d);
        if (rs_block_is_conductor(nst)) {
            /* A solid conductor can be strongly powered by non-wire components */
            for (rs_dir_t sd = RS_DIR_DOWN; sd <= RS_DIR_EAST; ++sd) {
                int32_t sdx, sdy, sdz;
                rs_dir_step(sd, &sdx, &sdy, &sdz);
                uint32_t sst = rs_world_get_block(w, nx + sdx, ny + sdy, nz + sdz);
                if (rs_block_kind(sst) == RS_BLOCK_WIRE) {
                    continue;
                }
                uint32_t dsig = rs_state_get_direct_signal(w, nx + sdx, ny + sdy, nz + sdz, sst, sd);
                if (dsig > sig) {
                    sig = dsig;
                }
            }
        }
        if (sig > best) {
            best = sig;
            if (best >= 15u) {
                return 15u;
            }
        }
    }
    return best;
}

static void collect_wire_neighbors(rs_world_t *w, rs_wire_scratch_t *s, int32_t x, int32_t y, int32_t z, size_t *bfs_queue_end) {
    (void)bfs_queue_end;
    bool above_conductor = rs_block_is_conductor(rs_world_get_block(w, x, y + 1, z));

    for (rs_dir_t d = RS_DIR_NORTH; d <= RS_DIR_EAST; ++d) {
        int32_t dx, dy, dz;
        rs_dir_step(d, &dx, &dy, &dz);
        int32_t nx = x + dx;
        int32_t ny = y + dy;
        int32_t nz = z + dz;
        uint32_t nst = rs_world_get_block(w, nx, ny, nz);

        if (rs_block_kind(nst) == RS_BLOCK_WIRE) {
            bool added = false;
            find_or_add_wire(s, nx, ny, nz, nst, &added);
        } else {
            /* Step up? */
            if (!above_conductor) {
                uint32_t up_st = rs_world_get_block(w, nx, ny + 1, nz);
                if (rs_block_kind(up_st) == RS_BLOCK_WIRE) {
                    bool added = false;
                    find_or_add_wire(s, nx, ny + 1, nz, up_st, &added);
                }
            }
            /* Step down? */
            if (!rs_block_is_conductor(nst)) {
                uint32_t down_st = rs_world_get_block(w, nx, ny - 1, nz);
                if (rs_block_kind(down_st) == RS_BLOCK_WIRE) {
                    bool added = false;
                    find_or_add_wire(s, nx, ny - 1, nz, down_st, &added);
                }
            }
        }
    }
}

static int32_t emit_mutation(rs_mutation_t *out_muts, size_t out_cap, size_t *out_count, rs_mutation_t mut) {
    if (*out_count >= out_cap) {
        return RS_ERR_BUFFER_FULL;
    }
    out_muts[(*out_count)++] = mut;
    return RS_OK;
}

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
        uint32_t *wire_updates_counter) {
    reset_scratch(s);

    uint32_t start_st = rs_world_get_block(w, x, y, z);
    if (event_type == RS_WIRE_EVENT_REMOVE) {
        /* Start from all neighboring wires around the removed position */
        collect_wire_neighbors(w, s, x, y, z, NULL);
    } else if (rs_block_kind(start_st) == RS_BLOCK_WIRE) {
        bool added = false;
        if (find_or_add_wire(s, x, y, z, start_st, &added) < 0) {
            return RS_ERR_ALLOC;
        }
    } else {
        /* Non-wire block changed adjacent to wires: seed adjacent wires */
        for (rs_dir_t d = RS_DIR_DOWN; d <= RS_DIR_EAST; ++d) {
            int32_t dx, dy, dz;
            rs_dir_step(d, &dx, &dy, &dz);
            uint32_t nst = rs_world_get_block(w, x + dx, y + dy, z + dz);
            if (rs_block_kind(nst) == RS_BLOCK_WIRE) {
                bool added = false;
                find_or_add_wire(s, x + dx, y + dy, z + dz, nst, &added);
            }
        }
    }

    if (s->node_count == 0) {
        return RS_OK;
    }

    /* Discover the full connected wire network via BFS */
    for (size_t i = 0; i < s->node_count; ++i) {
        rs_wire_node_t n = s->nodes[i];
        collect_wire_neighbors(w, s, n.x, n.y, n.z, NULL);
    }

    /* Seed external signals into level buckets */
    for (size_t i = 0; i < s->node_count; ++i) {
        uint32_t ext = get_external_signal(w, s->nodes[i].x, s->nodes[i].y, s->nodes[i].z);
        if (ext > 0u) {
            s->nodes[i].new_power = (uint8_t)ext;
            if (push_bucket(s, ext, (uint32_t)i) != RS_OK) {
                return RS_ERR_ALLOC;
            }
        }
    }

    /* Propagate from highest power (15) down to 1 */
    for (int p = 15; p >= 2; --p) {
        for (size_t bi = 0; bi < s->bucket_count[p]; ++bi) {
            uint32_t ni = s->buckets[p][bi];
            rs_wire_node_t *node = &s->nodes[ni];
            if (node->visited || node->new_power != (uint8_t)p) {
                continue;
            }
            node->visited = 1;
            uint8_t next_power = (uint8_t)(p - 1);

            bool above_conductor = rs_block_is_conductor(rs_world_get_block(w, node->x, node->y + 1, node->z));
            for (rs_dir_t d = RS_DIR_NORTH; d <= RS_DIR_EAST; ++d) {
                int32_t dx, dy, dz;
                rs_dir_step(d, &dx, &dy, &dz);
                int32_t nx = node->x + dx;
                int32_t ny = node->y + dy;
                int32_t nz = node->z + dz;
                uint32_t nst = rs_world_get_block(w, nx, ny, nz);

                int32_t targets[3][3];
                int tcount = 0;
                if (rs_block_kind(nst) == RS_BLOCK_WIRE) {
                    targets[tcount][0] = nx;
                    targets[tcount][1] = ny;
                    targets[tcount][2] = nz;
                    tcount++;
                } else {
                    if (!above_conductor && rs_block_kind(rs_world_get_block(w, nx, ny + 1, nz)) == RS_BLOCK_WIRE) {
                        targets[tcount][0] = nx;
                        targets[tcount][1] = ny + 1;
                        targets[tcount][2] = nz;
                        tcount++;
                    }
                    if (!rs_block_is_conductor(nst) && rs_block_kind(rs_world_get_block(w, nx, ny - 1, nz)) == RS_BLOCK_WIRE) {
                        targets[tcount][0] = nx;
                        targets[tcount][1] = ny - 1;
                        targets[tcount][2] = nz;
                        tcount++;
                    }
                }

                for (int ti = 0; ti < tcount; ++ti) {
                    bool added = false;
                    int32_t tni = find_or_add_wire(s, targets[ti][0], targets[ti][1], targets[ti][2], 0, &added);
                    if (tni >= 0 && !added && s->nodes[tni].new_power < next_power) {
                        s->nodes[tni].new_power = next_power;
                        if (push_bucket(s, next_power, (uint32_t)tni) != RS_OK) {
                            return RS_ERR_ALLOC;
                        }
                    }
                }
            }
        }
    }

    /* Commit changed wire powers and queue neighbor notifications */
    for (size_t i = 0; i < s->node_count; ++i) {
        rs_wire_node_t node = s->nodes[i];
        uint32_t old_power = rs_block_power(node.old_state);
        uint32_t updated = rs_block_set_power(node.old_state, node.new_power);
        updated = rs_wire_compute_connections(w, node.x, node.y, node.z, updated);

        if (updated != node.old_state) {
            int32_t rc = rs_world_set_block(w, node.x, node.y, node.z, updated);
            if (rc != RS_OK) {
                return rc;
            }
            rc = emit_mutation(out_muts, out_cap, out_count, (rs_mutation_t){
                .x = node.x, .y = node.y, .z = node.z,
                .packed = updated,
                .type = RS_MUT_SET_BLOCK,
                .param0 = 2, /* UPDATE_CLIENTS */
                .param1 = 0,
                .reserved = 0,
                .extra = 2
            });
            if (rc != RS_OK) {
                return rc;
            }
            if (wire_updates_counter != NULL) {
                (*wire_updates_counter)++;
            }

            if (old_power != node.new_power && notify_queue != NULL) {
                for (rs_dir_t d = RS_DIR_DOWN; d <= RS_DIR_EAST; ++d) {
                    int32_t dx, dy, dz;
                    rs_dir_step(d, &dx, &dy, &dz);
                    int32_t nx = node.x + dx;
                    int32_t ny = node.y + dy;
                    int32_t nz = node.z + dz;
                    uint32_t nst = rs_world_get_block(w, nx, ny, nz);
                    if (rs_block_kind(nst) != RS_BLOCK_AIR && rs_block_kind(nst) != RS_BLOCK_WIRE) {
                        rs_queue_push(notify_queue, (rs_neighbor_update_t){
                            .x = nx, .y = ny, .z = nz,
                            .source_kind = RS_BLOCK_WIRE,
                            .moved_by_piston = 0
                        });
                        /* If neighbor is a solid conductor, also notify blocks around it */
                        if (rs_block_is_conductor(nst)) {
                            for (rs_dir_t sd = RS_DIR_DOWN; sd <= RS_DIR_EAST; ++sd) {
                                int32_t sdx, sdy, sdz;
                                rs_dir_step(sd, &sdx, &sdy, &sdz);
                                uint32_t sst = rs_world_get_block(w, nx + sdx, ny + sdy, nz + sdz);
                                if (rs_block_kind(sst) != RS_BLOCK_AIR && rs_block_kind(sst) != RS_BLOCK_WIRE) {
                                    rs_queue_push(notify_queue, (rs_neighbor_update_t){
                                        .x = nx + sdx, .y = ny + sdy, .z = nz + sdz,
                                        .source_kind = RS_BLOCK_SOLID_CONDUCTOR,
                                        .moved_by_piston = 0
                                    });
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    return RS_OK;
}
