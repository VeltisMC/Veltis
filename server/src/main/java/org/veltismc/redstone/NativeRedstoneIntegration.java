package org.veltismc.redstone;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.level.block.BasePressurePlateBlock;
import net.minecraft.world.level.block.BellBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ButtonBlock;
import net.minecraft.world.level.block.ComparatorBlock;
import net.minecraft.world.level.block.CopperBulbBlock;
import net.minecraft.world.level.block.CrafterBlock;
import net.minecraft.world.level.block.DaylightDetectorBlock;
import net.minecraft.world.level.block.DetectorRailBlock;
import net.minecraft.world.level.block.DispenserBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.DropperBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.HopperBlock;
import net.minecraft.world.level.block.LecternBlock;
import net.minecraft.world.level.block.LeverBlock;
import net.minecraft.world.level.block.LightningRodBlock;
import net.minecraft.world.level.block.NoteBlock;
import net.minecraft.world.level.block.ObserverBlock;
import net.minecraft.world.level.block.PoweredRailBlock;
import net.minecraft.world.level.block.RailBlock;
import net.minecraft.world.level.block.RedstoneLampBlock;
import net.minecraft.world.level.block.RedstoneTorchBlock;
import net.minecraft.world.level.block.RedstoneWallTorchBlock;
import net.minecraft.world.level.block.RedstoneWireBlock;
import net.minecraft.world.level.block.RepeaterBlock;
import net.minecraft.world.level.block.SculkSensorBlock;
import net.minecraft.world.level.block.TargetBlock;
import net.minecraft.world.level.block.TntBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.TripWireBlock;
import net.minecraft.world.level.block.TripWireHookBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.piston.MovingPistonBlock;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.piston.PistonHeadBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.AttachFace;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.ComparatorMode;
import net.minecraft.world.level.block.state.properties.RedstoneSide;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.veltismc.nativeengine.redstone.NativeRedstoneBridge;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Bridges Minecraft's {@link ServerLevel} and the C11 {@link NativeRedstoneBridge}.
 *
 * <p>Java remains authoritative for chunk ownership, block storage, block entities,
 * entities, and plugin events. Native C computes wire propagation, signal evaluation,
 * component state transitions, and scheduled tick ordering in bulk off-heap batches.
 */
public final class NativeRedstoneIntegration {

    private static final Logger LOG = LogManager.getLogger(NativeRedstoneIntegration.class);
    private static final Map<ServerLevel, NativeRedstoneBridge.Session> SESSIONS = new ConcurrentHashMap<>();
    private static volatile NativeRedstoneBridge bridge;

    private NativeRedstoneIntegration() {}

    public static void install(MinecraftServer server) {
        if (!NativeRedstoneBridge.isActive()) {
            return;
        }
        var opt = NativeRedstoneBridge.tryBind();
        if (opt.isEmpty()) {
            return;
        }
        bridge = opt.get();
        for (ServerLevel level : server.getAllLevels()) {
            getOrOpenSession(level);
        }
        LOG.info("Installed native redstone sessions for {} level(s)", SESSIONS.size());
    }

    public static void shutdown() {
        bridge = null;
        for (var session : SESSIONS.values()) {
            session.close();
        }
        SESSIONS.clear();
    }

    public static NativeRedstoneBridge.Session getOrOpenSession(ServerLevel level) {
        if (!NativeRedstoneBridge.isActive()) {
            return null;
        }
        var b = bridge;
        if (b == null) {
            b = NativeRedstoneBridge.tryBind().orElse(null);
            if (b == null) return null;
            bridge = b;
        }
        final NativeRedstoneBridge activeBridge = b;
        return SESSIONS.computeIfAbsent(level, lvl -> activeBridge.openSession(lvl.getMinY(), lvl.getMaxY()));
    }

    public static void onChunkUnload(ServerLevel level, int cx, int cz) {
        var session = SESSIONS.get(level);
        if (session != null && session.isOpen()) {
            session.unloadChunk(cx, cz);
        }
    }

    public static void onBlockChanged(ServerLevel level, BlockPos pos, BlockState newState) {
        var session = SESSIONS.get(level);
        if (session != null && session.isOpen()) {
            session.queueBlockSync(pos.getX(), pos.getY(), pos.getZ(), encodeBlockState(level, pos, newState));
        }
    }

    public static boolean syncSection(ServerLevel level, LevelChunk chunk, int sectionIndex) {
        var session = getOrOpenSession(level);
        if (session == null || !session.isOpen()) {
            return false;
        }
        LevelChunkSection section = chunk.getSection(sectionIndex);
        if (section == null || section.hasOnlyAir()) {
            return true;
        }
        int[] packed = new int[4096];
        int baseX = chunk.getPos().getMinBlockX();
        int baseY = chunk.getSectionYFromSectionIndex(sectionIndex) << 4;
        int baseZ = chunk.getPos().getMinBlockZ();
        BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    BlockState bs = section.getBlockState(x, y, z);
                    mpos.set(baseX + x, baseY + y, baseZ + z);
                    packed[(y << 8) | (z << 4) | x] = encodeBlockState(level, mpos, bs);
                }
            }
        }
        return session.syncSection(chunk.getPos().x(), chunk.getSectionYFromSectionIndex(sectionIndex), chunk.getPos().z(), packed);
    }

    public static boolean runWireUpdate(ServerLevel level, BlockPos pos, int eventType) {
        var session = getOrOpenSession(level);
        if (session == null || !session.isOpen()) {
            return false;
        }
        int mutCount = session.wireUpdate(pos.getX(), pos.getY(), pos.getZ(), eventType);
        if (mutCount < 0) {
            return false;
        }
        commitMutations(level, session, mutCount);
        return true;
    }

    public static boolean stepTicks(ServerLevel level, long gameTime, int maxTicks) {
        var session = getOrOpenSession(level);
        if (session == null || !session.isOpen()) {
            return false;
        }
        int mutCount = session.stepTick(gameTime, maxTicks);
        if (mutCount < 0) {
            return false;
        }
        commitMutations(level, session, mutCount);
        return true;
    }

    private static void commitMutations(ServerLevel level, NativeRedstoneBridge.Session session, int count) {
        BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();
        for (int i = 0; i < count; i++) {
            int x = session.mutationX(i);
            int y = session.mutationY(i);
            int z = session.mutationZ(i);
            int packed = session.mutationPacked(i);
            int type = session.mutationType(i);
            int param0 = session.mutationParam0(i);
            int param1 = session.mutationParam1(i);
            mpos.set(x, y, z);

            if (!level.isLoaded(mpos)) {
                continue;
            }
            BlockState current = level.getBlockState(mpos);
            switch (type) {
                case NativeRedstoneBridge.MUT_SET_BLOCK -> {
                    BlockState updated = applyPackedToBlockState(current, packed);
                    if (updated != current) {
                        level.setBlock(mpos, updated, param0 == 0 ? 2 : param0);
                    }
                }
                case NativeRedstoneBridge.MUT_BLOCK_EVENT -> {
                    level.blockEvent(mpos.immutable(), current.getBlock(), param0, param1);
                }
                case NativeRedstoneBridge.MUT_NEIGHBOR_NOTIFY -> {
                    level.updateNeighborsAt(mpos, current.getBlock());
                }
                default -> { }
            }
        }
    }

    public static int encodeBlockState(ServerLevel level, BlockPos pos, BlockState state) {
        if (state.isAir()) {
            return NativeRedstoneBridge.KIND_AIR;
        }
        Block block = state.getBlock();
        int kind = classifyBlock(state, block);
        int packed = kind;

        if (state.isRedstoneConductor(level, pos)) {
            packed |= NativeRedstoneBridge.BIT_CONDUCTOR;
        }
        if (state.isFaceSturdy(level, pos, Direction.UP) || block == Blocks.HOPPER) {
            packed |= NativeRedstoneBridge.BIT_STURDY_TOP;
        }
        if (state.hasBlockEntity()) {
            packed |= NativeRedstoneBridge.BIT_BLOCK_ENTITY;
        }
        if (kind == NativeRedstoneBridge.KIND_IMMOVABLE) {
            packed |= NativeRedstoneBridge.BIT_IMMOVABLE;
        }

        if (state.hasProperty(BlockStateProperties.POWER)) {
            packed |= (state.getValue(BlockStateProperties.POWER) & 0xF) << NativeRedstoneBridge.SHIFT_POWER;
        }
        if (state.hasProperty(BlockStateProperties.FACING)) {
            packed |= (encodeDir(state.getValue(BlockStateProperties.FACING)) & 0x7) << NativeRedstoneBridge.SHIFT_FACING;
        } else if (state.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
            packed |= (encodeDir(state.getValue(BlockStateProperties.HORIZONTAL_FACING)) & 0x7) << NativeRedstoneBridge.SHIFT_FACING;
        }

        if (block instanceof RepeaterBlock) {
            int delay = state.getValue(RepeaterBlock.DELAY) - 1;
            packed |= (delay & 0x3) << NativeRedstoneBridge.SHIFT_AUX2;
            if (state.getValue(RepeaterBlock.POWERED)) packed |= NativeRedstoneBridge.BIT_ACTIVE;
            if (state.getValue(RepeaterBlock.LOCKED)) packed |= NativeRedstoneBridge.BIT_FLAG2;
        } else if (block instanceof ComparatorBlock) {
            int mode = state.getValue(ComparatorBlock.MODE) == ComparatorMode.SUBTRACT ? 1 : 0;
            packed |= (mode & 0x3) << NativeRedstoneBridge.SHIFT_AUX2;
            if (state.getValue(ComparatorBlock.POWERED)) packed |= NativeRedstoneBridge.BIT_ACTIVE;
            BlockEntity be = level.getBlockEntity(pos);
            if (be instanceof net.minecraft.world.level.block.entity.ComparatorBlockEntity cbe) {
                packed |= (cbe.getOutputSignal() & 0xF) << NativeRedstoneBridge.SHIFT_POWER;
            }
        } else if (block instanceof RedstoneWireBlock) {
            packed |= encodeWireSide(state.getValue(RedstoneWireBlock.NORTH)) << NativeRedstoneBridge.SHIFT_WIRE_N;
            packed |= encodeWireSide(state.getValue(RedstoneWireBlock.EAST)) << NativeRedstoneBridge.SHIFT_WIRE_E;
            packed |= encodeWireSide(state.getValue(RedstoneWireBlock.SOUTH)) << NativeRedstoneBridge.SHIFT_WIRE_S;
            packed |= encodeWireSide(state.getValue(RedstoneWireBlock.WEST)) << NativeRedstoneBridge.SHIFT_WIRE_W;
        } else if (block instanceof RedstoneTorchBlock) {
            if (state.getValue(RedstoneTorchBlock.LIT)) packed |= NativeRedstoneBridge.BIT_ACTIVE;
        } else if (block instanceof ObserverBlock) {
            if (state.getValue(ObserverBlock.POWERED)) packed |= NativeRedstoneBridge.BIT_ACTIVE;
        } else if (block instanceof RedstoneLampBlock) {
            if (state.getValue(RedstoneLampBlock.LIT)) packed |= NativeRedstoneBridge.BIT_ACTIVE;
        } else if (block instanceof CopperBulbBlock) {
            if (state.getValue(CopperBulbBlock.LIT)) packed |= NativeRedstoneBridge.BIT_ACTIVE;
            if (state.getValue(CopperBulbBlock.POWERED)) packed |= NativeRedstoneBridge.BIT_FLAG2;
        } else if (block instanceof HopperBlock) {
            if (state.getValue(HopperBlock.ENABLED)) packed |= NativeRedstoneBridge.BIT_ACTIVE;
        } else if (block instanceof PistonBaseBlock) {
            if (state.getValue(PistonBaseBlock.EXTENDED)) packed |= NativeRedstoneBridge.BIT_ACTIVE;
        } else if (block instanceof LeverBlock || block instanceof ButtonBlock) {
            AttachFace face = state.getValue(BlockStateProperties.ATTACH_FACE);
            packed |= (face.ordinal() & 0x3) << NativeRedstoneBridge.SHIFT_AUX2;
            if (state.getValue(BlockStateProperties.POWERED)) packed |= NativeRedstoneBridge.BIT_ACTIVE;
        } else {
            if (state.hasProperty(BlockStateProperties.POWERED) && state.getValue(BlockStateProperties.POWERED)) {
                packed |= NativeRedstoneBridge.BIT_ACTIVE;
            } else if (state.hasProperty(BlockStateProperties.LIT) && state.getValue(BlockStateProperties.LIT)) {
                packed |= NativeRedstoneBridge.BIT_ACTIVE;
            }
            if (state.hasProperty(BlockStateProperties.OPEN) && state.getValue(BlockStateProperties.OPEN)) {
                packed |= NativeRedstoneBridge.BIT_FLAG2;
            } else if (state.hasProperty(BlockStateProperties.TRIGGERED) && state.getValue(BlockStateProperties.TRIGGERED)) {
                packed |= NativeRedstoneBridge.BIT_FLAG2;
            }
        }

        if (kind == NativeRedstoneBridge.KIND_CONTAINER) {
            int analog = AbstractContainerMenu.getRedstoneSignalFromBlockEntity(level.getBlockEntity(pos));
            packed |= (analog & 0xF) << NativeRedstoneBridge.SHIFT_ANALOG;
        } else if (state.hasAnalogOutputSignal()) {
            int analog = state.getAnalogOutputSignal(level, pos, Direction.UP);
            packed |= (analog & 0xF) << NativeRedstoneBridge.SHIFT_ANALOG;
        }
        return packed;
    }

    private static BlockState applyPackedToBlockState(BlockState current, int packed) {
        Block block = current.getBlock();
        boolean active = (packed & NativeRedstoneBridge.BIT_ACTIVE) != 0;
        boolean flag2 = (packed & NativeRedstoneBridge.BIT_FLAG2) != 0;
        int power = (packed >> NativeRedstoneBridge.SHIFT_POWER) & 0xF;

        if (block instanceof RedstoneWireBlock) {
            return current
                    .setValue(RedstoneWireBlock.POWER, power)
                    .setValue(RedstoneWireBlock.NORTH, decodeWireSide((packed >> NativeRedstoneBridge.SHIFT_WIRE_N) & 3))
                    .setValue(RedstoneWireBlock.EAST, decodeWireSide((packed >> NativeRedstoneBridge.SHIFT_WIRE_E) & 3))
                    .setValue(RedstoneWireBlock.SOUTH, decodeWireSide((packed >> NativeRedstoneBridge.SHIFT_WIRE_S) & 3))
                    .setValue(RedstoneWireBlock.WEST, decodeWireSide((packed >> NativeRedstoneBridge.SHIFT_WIRE_W) & 3));
        }
        if (block instanceof RepeaterBlock) {
            return current
                    .setValue(RepeaterBlock.POWERED, active)
                    .setValue(RepeaterBlock.LOCKED, flag2);
        }
        if (block instanceof ComparatorBlock) {
            return current.setValue(ComparatorBlock.POWERED, active);
        }
        if (block instanceof RedstoneTorchBlock) {
            return current.setValue(RedstoneTorchBlock.LIT, active);
        }
        if (block instanceof ObserverBlock) {
            return current.setValue(ObserverBlock.POWERED, active);
        }
        if (block instanceof RedstoneLampBlock) {
            return current.setValue(RedstoneLampBlock.LIT, active);
        }
        if (block instanceof CopperBulbBlock) {
            return current.setValue(CopperBulbBlock.LIT, active).setValue(CopperBulbBlock.POWERED, flag2);
        }
        if (block instanceof HopperBlock) {
            return current.setValue(HopperBlock.ENABLED, active);
        }
        if (current.hasProperty(BlockStateProperties.POWERED)) {
            current = current.setValue(BlockStateProperties.POWERED, active);
        }
        if (current.hasProperty(BlockStateProperties.OPEN)) {
            current = current.setValue(BlockStateProperties.OPEN, flag2);
        }
        if (current.hasProperty(BlockStateProperties.TRIGGERED)) {
            current = current.setValue(BlockStateProperties.TRIGGERED, flag2);
        }
        return current;
    }

    private static int classifyBlock(BlockState state, Block block) {
        if (block instanceof RedstoneWireBlock) return NativeRedstoneBridge.KIND_WIRE;
        if (block instanceof RedstoneWallTorchBlock) return NativeRedstoneBridge.KIND_WALL_TORCH;
        if (block instanceof RedstoneTorchBlock) return NativeRedstoneBridge.KIND_TORCH;
        if (block instanceof RepeaterBlock) return NativeRedstoneBridge.KIND_REPEATER;
        if (block instanceof ComparatorBlock) return NativeRedstoneBridge.KIND_COMPARATOR;
        if (block instanceof ObserverBlock) return NativeRedstoneBridge.KIND_OBSERVER;
        if (block == Blocks.REDSTONE_BLOCK) return NativeRedstoneBridge.KIND_REDSTONE_BLOCK;
        if (block instanceof LeverBlock) return NativeRedstoneBridge.KIND_LEVER;
        if (block instanceof ButtonBlock) return NativeRedstoneBridge.KIND_BUTTON;
        if (block instanceof BasePressurePlateBlock) return NativeRedstoneBridge.KIND_PRESSURE_PLATE;
        if (block instanceof TargetBlock) return NativeRedstoneBridge.KIND_TARGET;
        if (block instanceof DaylightDetectorBlock) return NativeRedstoneBridge.KIND_DAYLIGHT;
        if (block instanceof RedstoneLampBlock) return NativeRedstoneBridge.KIND_LAMP;
        if (block instanceof DoorBlock) return NativeRedstoneBridge.KIND_DOOR;
        if (block instanceof TrapDoorBlock) return NativeRedstoneBridge.KIND_TRAPDOOR;
        if (block instanceof FenceGateBlock) return NativeRedstoneBridge.KIND_FENCE_GATE;
        if (block == Blocks.ACTIVATOR_RAIL) return NativeRedstoneBridge.KIND_ACTIVATOR_RAIL;
        if (block instanceof PoweredRailBlock) return NativeRedstoneBridge.KIND_POWERED_RAIL;
        if (block instanceof DetectorRailBlock) return NativeRedstoneBridge.KIND_DETECTOR_RAIL;
        if (block instanceof RailBlock) return NativeRedstoneBridge.KIND_RAIL;
        if (block instanceof DropperBlock) return NativeRedstoneBridge.KIND_DROPPER;
        if (block instanceof DispenserBlock) return NativeRedstoneBridge.KIND_DISPENSER;
        if (block instanceof HopperBlock) return NativeRedstoneBridge.KIND_HOPPER;
        if (block instanceof NoteBlock) return NativeRedstoneBridge.KIND_NOTE_BLOCK;
        if (block instanceof PistonBaseBlock) {
            return block == Blocks.STICKY_PISTON
                    ? NativeRedstoneBridge.KIND_STICKY_PISTON
                    : NativeRedstoneBridge.KIND_PISTON;
        }
        if (block instanceof PistonHeadBlock) return NativeRedstoneBridge.KIND_PISTON_HEAD;
        if (block instanceof MovingPistonBlock) return NativeRedstoneBridge.KIND_MOVING_PISTON;
        if (block == Blocks.SLIME_BLOCK) return NativeRedstoneBridge.KIND_SLIME;
        if (block == Blocks.HONEY_BLOCK) return NativeRedstoneBridge.KIND_HONEY;
        if (block == Blocks.OBSIDIAN || block == Blocks.CRYING_OBSIDIAN || block == Blocks.BEDROCK
                || block == Blocks.REINFORCED_DEEPSLATE || block == Blocks.RESPAWN_ANCHOR
                || block == Blocks.LODESTONE || block == Blocks.END_PORTAL_FRAME) {
            return NativeRedstoneBridge.KIND_IMMOVABLE;
        }
        if (block instanceof TntBlock) return NativeRedstoneBridge.KIND_TNT;
        if (block instanceof TripWireBlock) return NativeRedstoneBridge.KIND_TRIPWIRE;
        if (block instanceof TripWireHookBlock) return NativeRedstoneBridge.KIND_TRIPWIRE_HOOK;
        if (block instanceof CopperBulbBlock) return NativeRedstoneBridge.KIND_COPPER_BULB;
        if (block instanceof CrafterBlock) return NativeRedstoneBridge.KIND_CRAFTER;
        if (block instanceof LecternBlock) return NativeRedstoneBridge.KIND_LECTERN;
        if (block instanceof BellBlock) return NativeRedstoneBridge.KIND_BELL;
        if (block instanceof LightningRodBlock) return NativeRedstoneBridge.KIND_LIGHTNING_ROD;
        if (block instanceof SculkSensorBlock) return NativeRedstoneBridge.KIND_SCULK_SENSOR;
        if (state.hasBlockEntity() && state.hasAnalogOutputSignal()) return NativeRedstoneBridge.KIND_CONTAINER;
        if (state.hasAnalogOutputSignal()) return NativeRedstoneBridge.KIND_CAULDRON_ANALOG;
        return NativeRedstoneBridge.KIND_SOLID_CONDUCTOR;
    }

    private static int encodeDir(Direction d) {
        return switch (d) {
            case DOWN -> 0;
            case UP -> 1;
            case NORTH -> 2;
            case SOUTH -> 3;
            case WEST -> 4;
            case EAST -> 5;
        };
    }

    private static int encodeWireSide(RedstoneSide side) {
        return switch (side) {
            case NONE -> 0;
            case SIDE -> 1;
            case UP -> 2;
        };
    }

    private static RedstoneSide decodeWireSide(int code) {
        return switch (code) {
            case 1 -> RedstoneSide.SIDE;
            case 2 -> RedstoneSide.UP;
            default -> RedstoneSide.NONE;
        };
    }
}
