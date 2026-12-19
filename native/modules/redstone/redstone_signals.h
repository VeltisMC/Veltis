#ifndef VELTIS_REDSTONE_SIGNALS_H
#define VELTIS_REDSTONE_SIGNALS_H

#include "redstone_world.h"

/* Block-level signal queries (equivalent to BlockBehaviour.getSignal / getDirectSignal) */
uint32_t rs_state_get_signal(rs_world_t *w, int32_t x, int32_t y, int32_t z, uint32_t state, rs_dir_t dir);
uint32_t rs_state_get_direct_signal(rs_world_t *w, int32_t x, int32_t y, int32_t z, uint32_t state, rs_dir_t dir);
bool rs_state_is_signal_source(uint32_t state);

/* Level-level signal queries (equivalent to SignalGetter) */
uint32_t rs_level_get_direct_signal(rs_world_t *w, int32_t x, int32_t y, int32_t z, rs_dir_t dir);
uint32_t rs_level_get_direct_signal_to(rs_world_t *w, int32_t x, int32_t y, int32_t z);
uint32_t rs_level_get_signal(rs_world_t *w, int32_t x, int32_t y, int32_t z, rs_dir_t dir);
bool rs_level_has_signal(rs_world_t *w, int32_t x, int32_t y, int32_t z, rs_dir_t dir);
uint32_t rs_level_get_best_neighbor_signal(rs_world_t *w, int32_t x, int32_t y, int32_t z);
bool rs_level_has_neighbor_signal(rs_world_t *w, int32_t x, int32_t y, int32_t z);
uint32_t rs_level_get_control_input_signal(rs_world_t *w, int32_t x, int32_t y, int32_t z, rs_dir_t dir, bool only_diodes);

/* Wire connection calculation (exact vanilla RedstoneWireBlock.getConnectionState) */
bool rs_wire_should_connect_to(uint32_t state, rs_dir_t dir_from_wire);
uint32_t rs_wire_compute_connections(rs_world_t *w, int32_t x, int32_t y, int32_t z, uint32_t state);

#endif
