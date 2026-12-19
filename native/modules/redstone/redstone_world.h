#ifndef VELTIS_REDSTONE_WORLD_H
#define VELTIS_REDSTONE_WORLD_H

#include "redstone_types.h"

#define RS_SECTION_VOLUME 4096u
#define RS_CHUNK_CACHE_SIZE 4u
#define RS_TORCH_BURNOUT_WINDOW 60
#define RS_TORCH_MAX_TOGGLES 8u

typedef struct rs_torch_toggle {
    int32_t x;
    int32_t y;
    int32_t z;
    int64_t game_time;
} rs_torch_toggle_t;

typedef struct rs_chunk {
    int32_t cx;
    int32_t cz;
    uint32_t **sections; /* sec_count pointers, each NULL or RS_SECTION_VOLUME uint32_t */
    bool occupied;
} rs_chunk_t;

typedef struct rs_world {
    int32_t min_y;
    int32_t max_y;
    int32_t min_sec_y;
    int32_t sec_count;
    int64_t current_game_time;

    /* Open-addressed chunk hash table */
    rs_chunk_t *chunks;
    size_t chunk_cap;
    size_t chunk_count;

    /* Direct-mapped 4-entry chunk cache */
    rs_chunk_t *cache[RS_CHUNK_CACHE_SIZE];

    /* Torch burnout recent toggles ring/array */
    rs_torch_toggle_t *torch_toggles;
    size_t torch_toggle_count;
    size_t torch_toggle_cap;
} rs_world_t;

rs_world_t *rs_world_create(int32_t min_y, int32_t max_y);
void rs_world_destroy(rs_world_t *world);

rs_chunk_t *rs_world_get_chunk(rs_world_t *world, int32_t cx, int32_t cz);
rs_chunk_t *rs_world_get_or_create_chunk(rs_world_t *world, int32_t cx, int32_t cz);
int32_t rs_world_unload_chunk(rs_world_t *world, int32_t cx, int32_t cz);

uint32_t rs_world_get_block(rs_world_t *world, int32_t x, int32_t y, int32_t z);
int32_t rs_world_set_block(rs_world_t *world, int32_t x, int32_t y, int32_t z, uint32_t packed);
int32_t rs_world_sync_section(rs_world_t *world, int32_t cx, int32_t cy, int32_t cz, const uint32_t *blocks_4096);

bool rs_world_is_chunk_loaded(rs_world_t *world, int32_t x, int32_t z);

/* Torch burnout tracking: returns true if torch has toggled >= 8 times in last 60 ticks */
bool rs_world_check_torch_burnout(rs_world_t *world, int32_t x, int32_t y, int32_t z, int64_t game_time, bool add_toggle);

static inline size_t rs_section_index(int32_t x, int32_t y, int32_t z) {
    return (size_t)(((y & 15) << 8) | ((z & 15) << 4) | (x & 15));
}

#endif
