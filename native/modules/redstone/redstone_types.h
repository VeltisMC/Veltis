#ifndef VELTIS_REDSTONE_TYPES_H
#define VELTIS_REDSTONE_TYPES_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

/*
 * Direction indices matching net.minecraft.core.Direction:
 *   0 = DOWN  (0, -1, 0)
 *   1 = UP    (0, +1, 0)
 *   2 = NORTH (0, 0, -1)
 *   3 = SOUTH (0, 0, +1)
 *   4 = WEST  (-1, 0, 0)
 *   5 = EAST  (+1, 0, 0)
 */
typedef enum rs_dir {
    RS_DIR_DOWN  = 0,
    RS_DIR_UP    = 1,
    RS_DIR_NORTH = 2,
    RS_DIR_SOUTH = 3,
    RS_DIR_WEST  = 4,
    RS_DIR_EAST  = 5
} rs_dir_t;

/* RedstoneSide values for wire connections */
typedef enum rs_wire_side {
    RS_SIDE_NONE = 0,
    RS_SIDE_SIDE = 1,
    RS_SIDE_UP   = 2
} rs_wire_side_t;

/* Compact block kinds (0..255) */
typedef enum rs_block_kind {
    RS_BLOCK_AIR              = 0,
    RS_BLOCK_SOLID_CONDUCTOR  = 1,
    RS_BLOCK_NON_CONDUCTOR    = 2,
    RS_BLOCK_WIRE             = 3,
    RS_BLOCK_TORCH            = 4,
    RS_BLOCK_WALL_TORCH       = 5,
    RS_BLOCK_REPEATER         = 6,
    RS_BLOCK_COMPARATOR       = 7,
    RS_BLOCK_OBSERVER         = 8,
    RS_BLOCK_REDSTONE_BLOCK   = 9,
    RS_BLOCK_LEVER            = 10,
    RS_BLOCK_BUTTON           = 11,
    RS_BLOCK_PRESSURE_PLATE   = 12,
    RS_BLOCK_TARGET           = 13,
    RS_BLOCK_DAYLIGHT         = 14,
    RS_BLOCK_LAMP             = 15,
    RS_BLOCK_DOOR             = 16,
    RS_BLOCK_TRAPDOOR         = 17,
    RS_BLOCK_FENCE_GATE       = 18,
    RS_BLOCK_RAIL             = 19,
    RS_BLOCK_POWERED_RAIL     = 20,
    RS_BLOCK_ACTIVATOR_RAIL   = 21,
    RS_BLOCK_DETECTOR_RAIL    = 22,
    RS_BLOCK_DISPENSER        = 23,
    RS_BLOCK_DROPPER          = 24,
    RS_BLOCK_HOPPER           = 25,
    RS_BLOCK_NOTE_BLOCK       = 26,
    RS_BLOCK_PISTON           = 27,
    RS_BLOCK_STICKY_PISTON    = 28,
    RS_BLOCK_PISTON_HEAD      = 29,
    RS_BLOCK_MOVING_PISTON    = 30,
    RS_BLOCK_SLIME            = 31,
    RS_BLOCK_HONEY            = 32,
    RS_BLOCK_IMMOVABLE        = 33,
    RS_BLOCK_TNT              = 34,
    RS_BLOCK_TRIPWIRE         = 35,
    RS_BLOCK_TRIPWIRE_HOOK    = 36,
    RS_BLOCK_COPPER_BULB      = 37,
    RS_BLOCK_CRAFTER          = 38,
    RS_BLOCK_LECTERN          = 39,
    RS_BLOCK_CONTAINER        = 40,
    RS_BLOCK_BELL             = 41,
    RS_BLOCK_LIGHTNING_ROD    = 42,
    RS_BLOCK_SCULK_SENSOR     = 43,
    RS_BLOCK_CAULDRON_ANALOG  = 44
} rs_block_kind_t;

/* AttachFace for levers / buttons */
typedef enum rs_attach_face {
    RS_FACE_FLOOR   = 0,
    RS_FACE_WALL    = 1,
    RS_FACE_CEILING = 2
} rs_attach_face_t;

/* Vanilla TickPriority values (-3..3) */
typedef enum rs_tick_priority {
    RS_PRIO_EXTREMELY_HIGH = -3,
    RS_PRIO_VERY_HIGH      = -2,
    RS_PRIO_HIGH           = -1,
    RS_PRIO_NORMAL         =  0,
    RS_PRIO_LOW            =  1,
    RS_PRIO_VERY_LOW       =  2,
    RS_PRIO_EXTREMELY_LOW  =  3
} rs_tick_priority_t;

/* Immediate wire event types */
typedef enum rs_wire_event {
    RS_WIRE_EVENT_NEIGHBOR = 0,
    RS_WIRE_EVENT_PLACE    = 1,
    RS_WIRE_EVENT_REMOVE   = 2
} rs_wire_event_t;

/* Mutation types emitted back to Java */
typedef enum rs_mutation_type {
    RS_MUT_SET_BLOCK        = 1,
    RS_MUT_BLOCK_EVENT      = 2,
    RS_MUT_NEIGHBOR_NOTIFY  = 3,
    RS_MUT_DROP_AND_REMOVE  = 4
} rs_mutation_type_t;

/*
 * Packed 32-bit block representation:
 *   bits  0..7 : kind (rs_block_kind_t)
 *   bits  8..11: power / signal (0..15)
 *   bits 12..14: facing (rs_dir_t, 0..5)
 *   bits 15..16: aux2 (repeater delay 0..3; comparator mode 0/1; attach face 0..2)
 *   bit  17    : active (lit / powered / extended)
 *   bit  18    : flag2 (locked / inverted / sticky / open / triggered)
 *   bit  19    : is_conductor
 *   bit  20    : is_sturdy_top
 *   bits 21..28: wire_sides (N:21-22, E:23-24, S:25-26, W:27-28) OR analog_signal (21..24)
 *   bit  29    : has_block_entity
 *   bit  30    : immovable
 *   bit  31    : reserved
 */
#define RS_MASK_KIND        UINT32_C(0x000000FF)
#define RS_SHIFT_POWER      8
#define RS_MASK_POWER       (UINT32_C(0x0F) << RS_SHIFT_POWER)
#define RS_SHIFT_FACING     12
#define RS_MASK_FACING      (UINT32_C(0x07) << RS_SHIFT_FACING)
#define RS_SHIFT_AUX2       15
#define RS_MASK_AUX2        (UINT32_C(0x03) << RS_SHIFT_AUX2)
#define RS_BIT_ACTIVE       (UINT32_C(1) << 17)
#define RS_BIT_FLAG2        (UINT32_C(1) << 18)
#define RS_BIT_CONDUCTOR    (UINT32_C(1) << 19)
#define RS_BIT_STURDY_TOP   (UINT32_C(1) << 20)
#define RS_SHIFT_WIRE_N     21
#define RS_SHIFT_WIRE_E     23
#define RS_SHIFT_WIRE_S     25
#define RS_SHIFT_WIRE_W     27
#define RS_MASK_WIRE_SIDES  (UINT32_C(0xFF) << 21)
#define RS_SHIFT_ANALOG     21
#define RS_MASK_ANALOG      (UINT32_C(0x0F) << RS_SHIFT_ANALOG)
#define RS_BIT_BLOCK_ENTITY (UINT32_C(1) << 29)
#define RS_BIT_IMMOVABLE    (UINT32_C(1) << 30)

static inline rs_block_kind_t rs_block_kind(uint32_t p) {
    return (rs_block_kind_t)(p & RS_MASK_KIND);
}

static inline uint32_t rs_block_power(uint32_t p) {
    return (p & RS_MASK_POWER) >> RS_SHIFT_POWER;
}

static inline uint32_t rs_block_set_power(uint32_t p, uint32_t power) {
    return (p & ~RS_MASK_POWER) | ((power & UINT32_C(0x0F)) << RS_SHIFT_POWER);
}

static inline rs_dir_t rs_block_facing(uint32_t p) {
    return (rs_dir_t)((p & RS_MASK_FACING) >> RS_SHIFT_FACING);
}

static inline uint32_t rs_block_aux2(uint32_t p) {
    return (p & RS_MASK_AUX2) >> RS_SHIFT_AUX2;
}

static inline bool rs_block_active(uint32_t p) {
    return (p & RS_BIT_ACTIVE) != 0;
}

static inline uint32_t rs_block_set_active(uint32_t p, bool active) {
    return active ? (p | RS_BIT_ACTIVE) : (p & ~RS_BIT_ACTIVE);
}

static inline bool rs_block_flag2(uint32_t p) {
    return (p & RS_BIT_FLAG2) != 0;
}

static inline uint32_t rs_block_set_flag2(uint32_t p, bool f) {
    return f ? (p | RS_BIT_FLAG2) : (p & ~RS_BIT_FLAG2);
}

static inline bool rs_block_is_conductor(uint32_t p) {
    return (p & RS_BIT_CONDUCTOR) != 0;
}

static inline bool rs_block_is_sturdy_top(uint32_t p) {
    return (p & RS_BIT_STURDY_TOP) != 0;
}

static inline uint32_t rs_block_analog(uint32_t p) {
    return (p & RS_MASK_ANALOG) >> RS_SHIFT_ANALOG;
}

static inline rs_wire_side_t rs_wire_get_side(uint32_t p, rs_dir_t dir) {
    switch (dir) {
        case RS_DIR_NORTH: return (rs_wire_side_t)((p >> RS_SHIFT_WIRE_N) & 3u);
        case RS_DIR_EAST:  return (rs_wire_side_t)((p >> RS_SHIFT_WIRE_E) & 3u);
        case RS_DIR_SOUTH: return (rs_wire_side_t)((p >> RS_SHIFT_WIRE_S) & 3u);
        case RS_DIR_WEST:  return (rs_wire_side_t)((p >> RS_SHIFT_WIRE_W) & 3u);
        default:           return RS_SIDE_NONE;
    }
}

static inline uint32_t rs_wire_set_side(uint32_t p, rs_dir_t dir, rs_wire_side_t side) {
    uint32_t shift;
    switch (dir) {
        case RS_DIR_NORTH: shift = RS_SHIFT_WIRE_N; break;
        case RS_DIR_EAST:  shift = RS_SHIFT_WIRE_E; break;
        case RS_DIR_SOUTH: shift = RS_SHIFT_WIRE_S; break;
        case RS_DIR_WEST:  shift = RS_SHIFT_WIRE_W; break;
        default:           return p;
    }
    return (p & ~(UINT32_C(3) << shift)) | (((uint32_t)side & UINT32_C(3)) << shift);
}

static inline rs_dir_t rs_dir_opposite(rs_dir_t d) {
    static const rs_dir_t opp[6] = {
        RS_DIR_UP, RS_DIR_DOWN, RS_DIR_SOUTH, RS_DIR_NORTH, RS_DIR_EAST, RS_DIR_WEST
    };
    return ((unsigned)d < 6u) ? opp[d] : RS_DIR_DOWN;
}

static inline rs_dir_t rs_dir_clock_wise(rs_dir_t d) {
    switch (d) {
        case RS_DIR_NORTH: return RS_DIR_EAST;
        case RS_DIR_EAST:  return RS_DIR_SOUTH;
        case RS_DIR_SOUTH: return RS_DIR_WEST;
        case RS_DIR_WEST:  return RS_DIR_NORTH;
        default:           return d;
    }
}

static inline rs_dir_t rs_dir_counter_clock_wise(rs_dir_t d) {
    switch (d) {
        case RS_DIR_NORTH: return RS_DIR_WEST;
        case RS_DIR_WEST:  return RS_DIR_SOUTH;
        case RS_DIR_SOUTH: return RS_DIR_EAST;
        case RS_DIR_EAST:  return RS_DIR_NORTH;
        default:           return d;
    }
}

static inline void rs_dir_step(rs_dir_t d, int32_t *dx, int32_t *dy, int32_t *dz) {
    static const int8_t sx[6] = {  0,  0,  0,  0, -1,  1 };
    static const int8_t sy[6] = { -1,  1,  0,  0,  0,  0 };
    static const int8_t sz[6] = {  0,  0, -1,  1,  0,  0 };
    unsigned idx = (unsigned)d;
    if (idx < 6u) {
        *dx = sx[idx];
        *dy = sy[idx];
        *dz = sz[idx];
    } else {
        *dx = 0;
        *dy = 0;
        *dz = 0;
    }
}

/* FFM-compatible bulk sync entry (16 bytes) */
typedef struct rs_sync_block {
    int32_t x;
    int32_t y;
    int32_t z;
    uint32_t packed;
} rs_sync_block_t;

/* FFM-compatible scheduled tick input (24 bytes) */
typedef struct rs_scheduled_tick_in {
    int32_t x;
    int32_t y;
    int32_t z;
    int32_t delay;
    int32_t priority;
    uint32_t block_kind;
} rs_scheduled_tick_in_t;

/* FFM-compatible mutation output (24 bytes) */
typedef struct rs_mutation {
    int32_t x;
    int32_t y;
    int32_t z;
    uint32_t packed;
    uint8_t type;
    uint8_t param0;
    uint8_t param1;
    uint8_t reserved;
    int32_t extra;
} rs_mutation_t;

/* FFM-compatible step statistics (32 bytes) */
typedef struct rs_step_stats {
    uint32_t ticks_executed;
    uint32_t wire_updates;
    uint32_t neighbor_updates;
    uint32_t mutations_emitted;
    uint32_t pending_ticks;
    uint32_t active_chunks;
    uint32_t status_flags;
    uint32_t reserved;
} rs_step_stats_t;

#if defined(__STDC_VERSION__) && __STDC_VERSION__ >= 201112L
_Static_assert(sizeof(rs_sync_block_t) == 16, "rs_sync_block_t must be 16 bytes");
_Static_assert(sizeof(rs_scheduled_tick_in_t) == 24, "rs_scheduled_tick_in_t must be 24 bytes");
_Static_assert(sizeof(rs_mutation_t) == 24, "rs_mutation_t must be 24 bytes");
_Static_assert(sizeof(rs_step_stats_t) == 32, "rs_step_stats_t must be 32 bytes");
#endif

/* Status codes (compatible with veltis_native_status_string) */
#define RS_OK                    0
#define RS_ERR_INVALID_ARG      -1
#define RS_ERR_ALLOC            -2
#define RS_ERR_NOT_INITIALIZED  -3
#define RS_ERR_INVALID_WORLD    -4
#define RS_ERR_INTERNAL         -5
#define RS_ERR_LENGTH_MISMATCH  -6
#define RS_ERR_BUFFER_FULL      -7

#endif
