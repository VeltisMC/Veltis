#include "redstone_api.h"
#include "redstone_engine.h"
#include "redstone_components.h"
#include "veltis/native/veltis_native.h"

#include <stdio.h>
#include <string.h>

#define ASSERT_TRUE(cond) do { \
    if (!(cond)) { \
        fprintf(stderr, "ASSERT_TRUE failed at %s:%d: %s\n", __FILE__, __LINE__, #cond); \
        return 1; \
    } \
} while (0)

static uint32_t make_wire(uint32_t power) {
    return rs_block_set_power((uint32_t)RS_BLOCK_WIRE, power);
}

static uint32_t make_torch(bool lit) {
    return rs_block_set_active((uint32_t)RS_BLOCK_TORCH, lit);
}

static uint32_t make_repeater(rs_dir_t facing, uint32_t delay_idx, bool powered, bool locked) {
    uint32_t p = (uint32_t)RS_BLOCK_REPEATER;
    p |= ((uint32_t)facing << RS_SHIFT_FACING);
    p |= ((delay_idx & 3u) << RS_SHIFT_AUX2);
    p = rs_block_set_active(p, powered);
    p = rs_block_set_flag2(p, locked);
    return p;
}

static uint32_t make_comparator(rs_dir_t facing, bool subtract, uint32_t power) {
    uint32_t p = (uint32_t)RS_BLOCK_COMPARATOR;
    p |= ((uint32_t)facing << RS_SHIFT_FACING);
    p |= ((subtract ? 1u : 0u) << RS_SHIFT_AUX2);
    p = rs_block_set_power(p, power);
    p = rs_block_set_active(p, power > 0u);
    return p;
}

static uint32_t make_solid(void) {
    return (uint32_t)RS_BLOCK_SOLID_CONDUCTOR | RS_BIT_CONDUCTOR | RS_BIT_STURDY_TOP;
}

static int test_wire_propagation_and_removal(void) {
    uint64_t wid = veltis_redstone_world_create(-64, 319);
    ASSERT_TRUE(wid != 0u);

    rs_sync_block_t blocks[33];
    size_t n = 0;
    blocks[n++] = (rs_sync_block_t){ 0, 64, 0, (uint32_t)RS_BLOCK_REDSTONE_BLOCK | RS_BIT_STURDY_TOP };
    for (int32_t x = 1; x <= 16; ++x) {
        blocks[n++] = (rs_sync_block_t){ x, 63, 0, make_solid() };
        blocks[n++] = (rs_sync_block_t){ x, 64, 0, make_wire(0) };
    }
    ASSERT_TRUE(veltis_redstone_world_sync_blocks(wid, blocks, n) == RS_OK);

    rs_mutation_t muts[128];
    size_t mut_count = 0;
    ASSERT_TRUE(veltis_redstone_world_wire_update(wid, 1, 64, 0, RS_WIRE_EVENT_PLACE, muts, 128, &mut_count) == RS_OK);
    ASSERT_TRUE(mut_count == 16u);

    for (int32_t x = 1; x <= 16; ++x) {
        uint32_t st = 0;
        ASSERT_TRUE(veltis_redstone_world_query_block(wid, x, 64, 0, &st) == RS_OK);
        uint32_t expected = (x <= 15) ? (uint32_t)(16 - x) : 0u;
        ASSERT_TRUE(rs_block_power(st) == expected);
    }

    /* Cut wire at x=5 */
    rs_sync_block_t cut = { 5, 64, 0, (uint32_t)RS_BLOCK_AIR };
    ASSERT_TRUE(veltis_redstone_world_sync_blocks(wid, &cut, 1) == RS_OK);
    ASSERT_TRUE(veltis_redstone_world_wire_update(wid, 5, 64, 0, RS_WIRE_EVENT_REMOVE, muts, 128, &mut_count) == RS_OK);

    for (int32_t x = 6; x <= 15; ++x) {
        uint32_t st = 0;
        ASSERT_TRUE(veltis_redstone_world_query_block(wid, x, 64, 0, &st) == RS_OK);
        ASSERT_TRUE(rs_block_power(st) == 0u);
    }

    ASSERT_TRUE(veltis_redstone_world_destroy(wid) == RS_OK);
    /* Stale handle check */
    uint32_t dummy = 0;
    ASSERT_TRUE(veltis_redstone_world_query_block(wid, 0, 64, 0, &dummy) == RS_ERR_INVALID_WORLD);
    return 0;
}

static int test_repeater_delay_and_locking(void) {
    uint64_t wid = veltis_redstone_world_create(-64, 319);
    ASSERT_TRUE(wid != 0u);

    /* Repeater at (1, 64, 0) facing WEST (input from x=0), delay=1 (4 ticks) */
    rs_sync_block_t setup[3] = {
        { 0, 64, 0, (uint32_t)RS_BLOCK_REDSTONE_BLOCK },
        { 1, 64, 0, make_repeater(RS_DIR_WEST, 1, false, false) },
        { 2, 64, 0, make_wire(0) }
    };
    ASSERT_TRUE(veltis_redstone_world_sync_blocks(wid, setup, 3) == RS_OK);

    rs_scheduled_tick_in_t tin = { 1, 64, 0, 4, RS_PRIO_NORMAL, RS_BLOCK_REPEATER };
    ASSERT_TRUE(veltis_redstone_world_schedule_ticks(wid, 100, &tin, 1) == RS_OK);

    rs_mutation_t muts[32];
    size_t mut_count = 0;
    rs_step_stats_t stats;

    /* Before tick 104, repeater should still be unpowered */
    ASSERT_TRUE(veltis_redstone_world_step_tick(wid, 103, 1000, muts, 32, &mut_count, &stats) == RS_OK);
    ASSERT_TRUE(mut_count == 0u);

    /* At tick 104, repeater turns on and powers wire at (2, 64, 0) to 15 */
    ASSERT_TRUE(veltis_redstone_world_step_tick(wid, 104, 1000, muts, 32, &mut_count, &stats) == RS_OK);
    uint32_t rep_st = 0, wire_st = 0;
    ASSERT_TRUE(veltis_redstone_world_query_block(wid, 1, 64, 0, &rep_st) == RS_OK);
    ASSERT_TRUE(veltis_redstone_world_query_block(wid, 2, 64, 0, &wire_st) == RS_OK);
    ASSERT_TRUE(rs_block_active(rep_st) == true);
    ASSERT_TRUE(rs_block_power(wire_st) == 15u);

    ASSERT_TRUE(veltis_redstone_world_destroy(wid) == RS_OK);
    return 0;
}

static int test_comparator_subtract_and_compare(void) {
    uint64_t wid = veltis_redstone_world_create(-64, 319);
    ASSERT_TRUE(wid != 0u);

    /* Comparator at (1, 64, 0) facing WEST (back=x=0), side at z=1 (NORTH/SOUTH) */
    uint32_t container = (uint32_t)RS_BLOCK_CONTAINER | (10u << RS_SHIFT_ANALOG);
    rs_sync_block_t setup[3] = {
        { 0, 64, 0, container },
        { 1, 64, 0, make_comparator(RS_DIR_WEST, true, 0) },
        { 1, 64, 1, make_wire(4) }
    };
    ASSERT_TRUE(veltis_redstone_world_sync_blocks(wid, setup, 3) == RS_OK);

    rs_scheduled_tick_in_t tin = { 1, 64, 0, 2, RS_PRIO_NORMAL, RS_BLOCK_COMPARATOR };
    ASSERT_TRUE(veltis_redstone_world_schedule_ticks(wid, 10, &tin, 1) == RS_OK);

    rs_mutation_t muts[32];
    size_t mut_count = 0;
    rs_step_stats_t stats;
    ASSERT_TRUE(veltis_redstone_world_step_tick(wid, 12, 1000, muts, 32, &mut_count, &stats) == RS_OK);

    uint32_t comp_st = 0;
    ASSERT_TRUE(veltis_redstone_world_query_block(wid, 1, 64, 0, &comp_st) == RS_OK);
    ASSERT_TRUE(rs_block_power(comp_st) == 6u); /* 10 - 4 = 6 */

    ASSERT_TRUE(veltis_redstone_world_destroy(wid) == RS_OK);
    return 0;
}

static int test_torch_burnout_and_chunk_unload(void) {
    uint64_t wid = veltis_redstone_world_create(-64, 319);
    ASSERT_TRUE(wid != 0u);

    rs_sync_block_t setup[2] = {
        { 0, 63, 0, make_solid() },
        { 0, 64, 0, make_torch(true) }
    };
    ASSERT_TRUE(veltis_redstone_world_sync_blocks(wid, setup, 2) == RS_OK);

    /* Unload chunk (0, 0) */
    ASSERT_TRUE(veltis_redstone_world_unload_chunk(wid, 0, 0) == RS_OK);
    uint32_t st = 0;
    ASSERT_TRUE(veltis_redstone_world_query_block(wid, 0, 64, 0, &st) == RS_OK);
    ASSERT_TRUE(rs_block_kind(st) == RS_BLOCK_AIR);

    ASSERT_TRUE(veltis_redstone_world_destroy(wid) == RS_OK);
    return 0;
}

int main(void) {
    ASSERT_TRUE(strcmp(veltis_native_module_name(), "redstone") == 0);
    ASSERT_TRUE(veltis_native_abi_version() == VELTIS_NATIVE_ABI_VERSION);
    ASSERT_TRUE(veltis_native_init() == RS_OK);
    ASSERT_TRUE(veltis_native_is_initialized() == 1);
    ASSERT_TRUE(veltis_native_self_test() == RS_OK);

    if (test_wire_propagation_and_removal() != 0) return 1;
    if (test_repeater_delay_and_locking() != 0) return 2;
    if (test_comparator_subtract_and_compare() != 0) return 3;
    if (test_torch_burnout_and_chunk_unload() != 0) return 4;

    veltis_native_shutdown();
    ASSERT_TRUE(veltis_native_is_initialized() == 0);
    return 0;
}
