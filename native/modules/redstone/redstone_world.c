#include "redstone_world.h"

#include <stdlib.h>
#include <string.h>

static uint64_t hash_chunk(int32_t cx, int32_t cz) {
    uint64_t k = ((uint64_t)(uint32_t)cx << 32) | (uint64_t)(uint32_t)cz;
    k ^= k >> 33;
    k *= UINT64_C(0xff51afd7ed558ccd);
    k ^= k >> 33;
    k *= UINT64_C(0xc4ceb9fe1a85ec53);
    k ^= k >> 33;
    return k;
}

static size_t cache_slot(int32_t cx, int32_t cz) {
    return (size_t)(((uint32_t)cx * 31u + (uint32_t)cz) & (RS_CHUNK_CACHE_SIZE - 1u));
}

static void invalidate_cache(rs_world_t *world) {
    for (size_t i = 0; i < RS_CHUNK_CACHE_SIZE; ++i) {
        world->cache[i] = NULL;
    }
}

static void free_chunk_sections(rs_world_t *world, rs_chunk_t *chunk) {
    if (chunk->sections != NULL) {
        for (int32_t i = 0; i < world->sec_count; ++i) {
            free(chunk->sections[i]);
        }
        free(chunk->sections);
        chunk->sections = NULL;
    }
    chunk->occupied = false;
}

static int32_t rehash_chunks(rs_world_t *world, size_t new_cap) {
    rs_chunk_t *new_chunks = (rs_chunk_t *)calloc(new_cap, sizeof(rs_chunk_t));
    if (new_chunks == NULL) {
        return RS_ERR_ALLOC;
    }

    size_t mask = new_cap - 1u;
    for (size_t i = 0; i < world->chunk_cap; ++i) {
        if (!world->chunks[i].occupied) {
            continue;
        }
        size_t idx = (size_t)(hash_chunk(world->chunks[i].cx, world->chunks[i].cz) & mask);
        while (new_chunks[idx].occupied) {
            idx = (idx + 1u) & mask;
        }
        new_chunks[idx] = world->chunks[i];
    }

    free(world->chunks);
    world->chunks = new_chunks;
    world->chunk_cap = new_cap;
    invalidate_cache(world);
    return RS_OK;
}

rs_world_t *rs_world_create(int32_t min_y, int32_t max_y) {
    if (max_y < min_y) {
        return NULL;
    }
    rs_world_t *world = (rs_world_t *)calloc(1, sizeof(rs_world_t));
    if (world == NULL) {
        return NULL;
    }

    world->min_y = min_y;
    world->max_y = max_y;
    world->min_sec_y = min_y >> 4;
    int32_t max_sec_y = max_y >> 4;
    world->sec_count = (max_sec_y - world->min_sec_y) + 1;
    if (world->sec_count <= 0 || world->sec_count > 256) {
        free(world);
        return NULL;
    }

    world->chunk_cap = 128u;
    world->chunks = (rs_chunk_t *)calloc(world->chunk_cap, sizeof(rs_chunk_t));
    if (world->chunks == NULL) {
        free(world);
        return NULL;
    }

    world->torch_toggle_cap = 256u;
    world->torch_toggles = (rs_torch_toggle_t *)calloc(world->torch_toggle_cap, sizeof(rs_torch_toggle_t));
    if (world->torch_toggles == NULL) {
        free(world->chunks);
        free(world);
        return NULL;
    }

    return world;
}

void rs_world_destroy(rs_world_t *world) {
    if (world == NULL) {
        return;
    }
    if (world->chunks != NULL) {
        for (size_t i = 0; i < world->chunk_cap; ++i) {
            if (world->chunks[i].occupied) {
                free_chunk_sections(world, &world->chunks[i]);
            }
        }
        free(world->chunks);
    }
    free(world->torch_toggles);
    free(world);
}

rs_chunk_t *rs_world_get_chunk(rs_world_t *world, int32_t cx, int32_t cz) {
    size_t slot = cache_slot(cx, cz);
    rs_chunk_t *cached = world->cache[slot];
    if (cached != NULL && cached->occupied && cached->cx == cx && cached->cz == cz) {
        return cached;
    }

    size_t mask = world->chunk_cap - 1u;
    size_t idx = (size_t)(hash_chunk(cx, cz) & mask);
    while (world->chunks[idx].occupied) {
        if (world->chunks[idx].cx == cx && world->chunks[idx].cz == cz) {
            world->cache[slot] = &world->chunks[idx];
            return &world->chunks[idx];
        }
        idx = (idx + 1u) & mask;
    }
    return NULL;
}

rs_chunk_t *rs_world_get_or_create_chunk(rs_world_t *world, int32_t cx, int32_t cz) {
    rs_chunk_t *existing = rs_world_get_chunk(world, cx, cz);
    if (existing != NULL) {
        return existing;
    }

    if ((world->chunk_count + 1u) * 2u >= world->chunk_cap) {
        if (rehash_chunks(world, world->chunk_cap * 2u) != RS_OK) {
            return NULL;
        }
    }

    size_t mask = world->chunk_cap - 1u;
    size_t idx = (size_t)(hash_chunk(cx, cz) & mask);
    while (world->chunks[idx].occupied) {
        idx = (idx + 1u) & mask;
    }

    rs_chunk_t *chunk = &world->chunks[idx];
    chunk->cx = cx;
    chunk->cz = cz;
    chunk->sections = (uint32_t **)calloc((size_t)world->sec_count, sizeof(uint32_t *));
    if (chunk->sections == NULL) {
        return NULL;
    }
    chunk->occupied = true;
    world->chunk_count++;
    world->cache[cache_slot(cx, cz)] = chunk;
    return chunk;
}

int32_t rs_world_unload_chunk(rs_world_t *world, int32_t cx, int32_t cz) {
    if (world == NULL) {
        return RS_ERR_INVALID_ARG;
    }

    size_t mask = world->chunk_cap - 1u;
    size_t idx = (size_t)(hash_chunk(cx, cz) & mask);
    while (world->chunks[idx].occupied) {
        if (world->chunks[idx].cx == cx && world->chunks[idx].cz == cz) {
            free_chunk_sections(world, &world->chunks[idx]);
            world->chunk_count--;
            invalidate_cache(world);

            /* Backward-shift deletion for open-addressed table */
            size_t hole = idx;
            size_t cur = (idx + 1u) & mask;
            while (world->chunks[cur].occupied) {
                size_t ideal = (size_t)(hash_chunk(world->chunks[cur].cx, world->chunks[cur].cz) & mask);
                if (((cur - ideal) & mask) >= ((cur - hole) & mask)) {
                    world->chunks[hole] = world->chunks[cur];
                    world->chunks[cur].occupied = false;
                    world->chunks[cur].sections = NULL;
                    hole = cur;
                }
                cur = (cur + 1u) & mask;
            }
            return RS_OK;
        }
        idx = (idx + 1u) & mask;
    }
    return RS_OK;
}

uint32_t rs_world_get_block(rs_world_t *world, int32_t x, int32_t y, int32_t z) {
    if (y < world->min_y || y > world->max_y) {
        return (uint32_t)RS_BLOCK_AIR;
    }
    int32_t cx = x >> 4;
    int32_t cz = z >> 4;
    rs_chunk_t *chunk = rs_world_get_chunk(world, cx, cz);
    if (chunk == NULL || chunk->sections == NULL) {
        return (uint32_t)RS_BLOCK_AIR;
    }
    int32_t sec_idx = (y >> 4) - world->min_sec_y;
    if (sec_idx < 0 || sec_idx >= world->sec_count) {
        return (uint32_t)RS_BLOCK_AIR;
    }
    uint32_t *sec = chunk->sections[sec_idx];
    if (sec == NULL) {
        return (uint32_t)RS_BLOCK_AIR;
    }
    return sec[rs_section_index(x, y, z)];
}

int32_t rs_world_set_block(rs_world_t *world, int32_t x, int32_t y, int32_t z, uint32_t packed) {
    if (y < world->min_y || y > world->max_y) {
        return RS_OK;
    }
    int32_t cx = x >> 4;
    int32_t cz = z >> 4;
    int32_t sec_idx = (y >> 4) - world->min_sec_y;
    if (sec_idx < 0 || sec_idx >= world->sec_count) {
        return RS_OK;
    }

    rs_chunk_t *chunk = rs_world_get_chunk(world, cx, cz);
    if (chunk == NULL) {
        if (rs_block_kind(packed) == RS_BLOCK_AIR) {
            return RS_OK;
        }
        chunk = rs_world_get_or_create_chunk(world, cx, cz);
        if (chunk == NULL) {
            return RS_ERR_ALLOC;
        }
    }

    uint32_t *sec = chunk->sections[sec_idx];
    if (sec == NULL) {
        if (rs_block_kind(packed) == RS_BLOCK_AIR) {
            return RS_OK;
        }
        sec = (uint32_t *)calloc(RS_SECTION_VOLUME, sizeof(uint32_t));
        if (sec == NULL) {
            return RS_ERR_ALLOC;
        }
        chunk->sections[sec_idx] = sec;
    }

    sec[rs_section_index(x, y, z)] = packed;
    return RS_OK;
}

int32_t rs_world_sync_section(rs_world_t *world, int32_t cx, int32_t cy, int32_t cz, const uint32_t *blocks_4096) {
    if (world == NULL || blocks_4096 == NULL) {
        return RS_ERR_INVALID_ARG;
    }
    int32_t sec_idx = cy - world->min_sec_y;
    if (sec_idx < 0 || sec_idx >= world->sec_count) {
        return RS_ERR_INVALID_ARG;
    }
    rs_chunk_t *chunk = rs_world_get_or_create_chunk(world, cx, cz);
    if (chunk == NULL) {
        return RS_ERR_ALLOC;
    }
    if (chunk->sections[sec_idx] == NULL) {
        chunk->sections[sec_idx] = (uint32_t *)malloc(RS_SECTION_VOLUME * sizeof(uint32_t));
        if (chunk->sections[sec_idx] == NULL) {
            return RS_ERR_ALLOC;
        }
    }
    memcpy(chunk->sections[sec_idx], blocks_4096, RS_SECTION_VOLUME * sizeof(uint32_t));
    return RS_OK;
}

bool rs_world_is_chunk_loaded(rs_world_t *world, int32_t x, int32_t z) {
    return rs_world_get_chunk(world, x >> 4, z >> 4) != NULL;
}

bool rs_world_check_torch_burnout(rs_world_t *world, int32_t x, int32_t y, int32_t z, int64_t game_time, bool add_toggle) {
    /* Prune entries older than 60 ticks */
    size_t write_idx = 0;
    size_t matches = 0;
    for (size_t i = 0; i < world->torch_toggle_count; ++i) {
        rs_torch_toggle_t t = world->torch_toggles[i];
        if (game_time - t.game_time <= RS_TORCH_BURNOUT_WINDOW) {
            world->torch_toggles[write_idx++] = t;
            if (t.x == x && t.y == y && t.z == z) {
                matches++;
            }
        }
    }
    world->torch_toggle_count = write_idx;

    if (add_toggle) {
        if (world->torch_toggle_count >= world->torch_toggle_cap) {
            size_t new_cap = world->torch_toggle_cap * 2u;
            rs_torch_toggle_t *grown = (rs_torch_toggle_t *)realloc(
                    world->torch_toggles, new_cap * sizeof(rs_torch_toggle_t));
            if (grown != NULL) {
                world->torch_toggles = grown;
                world->torch_toggle_cap = new_cap;
            }
        }
        if (world->torch_toggle_count < world->torch_toggle_cap) {
            world->torch_toggles[world->torch_toggle_count++] = (rs_torch_toggle_t){
                .x = x, .y = y, .z = z, .game_time = game_time
            };
            matches++;
        }
    }

    return matches >= RS_TORCH_MAX_TOGGLES;
}
