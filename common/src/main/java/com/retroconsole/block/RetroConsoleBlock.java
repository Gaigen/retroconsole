package com.retroconsole.block;

import com.mojang.serialization.MapCodec;
import com.retroconsole.library.RomLibrary;
import com.retroconsole.network.NetAccess;
import com.retroconsole.network.RetroOpenScreenPacket;
import com.retroconsole.network.payload.RetroPayloads;
import com.retroconsole.server.ServerConsoles;
import com.retroconsole.style.RetroTone;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.ItemInteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jetbrains.annotations.Nullable;

import java.util.EnumMap;
import java.util.Map;
import java.util.UUID;

public class RetroConsoleBlock extends BaseEntityBlock {

    public static final EnumProperty<Direction> FACING = BlockStateProperties.HORIZONTAL_FACING;
    public static final EnumProperty<ConsoleStyle> STYLE = EnumProperty.create("style", ConsoleStyle.class);
    public static final EnumProperty<ConsoleState> CONSOLE_STATE = EnumProperty.create("state", ConsoleState.class);
    public static final EnumProperty<RetroTone> TONE = EnumProperty.create("tone", RetroTone.class);
    public static final MapCodec<RetroConsoleBlock> CODEC = simpleCodec(RetroConsoleBlock::new);

    private static final Map<ConsoleStyle, Map<Direction, VoxelShape>> CHASSIS = createShapes();
    private static final Map<ConsoleStyle, Map<Direction, VoxelShape>> OUTLINE = createOutlines();

    public RetroConsoleBlock(Properties properties) {
        super(properties);
        this.registerDefaultState(this.stateDefinition.any()
                .setValue(FACING, Direction.NORTH)
                .setValue(STYLE, ConsoleStyle.FULLBLOCK)
                .setValue(CONSOLE_STATE, ConsoleState.OFF)
                .setValue(TONE, RetroTone.CREAM));
    }

    private static Map<ConsoleStyle, Map<Direction, VoxelShape>> createShapes() {
        var shapes = new EnumMap<ConsoleStyle, Map<Direction, VoxelShape>>(ConsoleStyle.class);
        for (ConsoleStyle style : ConsoleStyle.values()) {
            shapes.put(style, rotated(ConsoleShapes.boxes(style, ConsoleState.OFF)));
        }
        return shapes;
    }

    private static Map<ConsoleStyle, Map<Direction, VoxelShape>> createOutlines() {
        var outlines = new EnumMap<ConsoleStyle, Map<Direction, VoxelShape>>(ConsoleStyle.class);
        for (var entry : CHASSIS.entrySet()) {
            var directions = new EnumMap<Direction, VoxelShape>(Direction.class);
            entry.getValue().forEach((facing, shape) -> directions.put(facing, Shapes.create(shape.bounds())));
            outlines.put(entry.getKey(), directions);
        }
        return outlines;
    }

    private static Map<Direction, VoxelShape> rotated(double[][] boxes) {
        VoxelShape shape = Shapes.empty();
        for (double[] box : boxes) {
            shape = Shapes.or(shape, Block.box(box[0], box[1], box[2], box[3], box[4], box[5]));
        }
        return ChassisShapes.horizontal(shape);
    }

    @Override
    protected MapCodec<? extends BaseEntityBlock> codec() { return CODEC; }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING, STYLE, CONSOLE_STATE, TONE);
    }

    @Nullable
    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        return this.defaultBlockState().setValue(FACING, context.getHorizontalDirection().getOpposite());
    }

    @Override
    public RenderShape getRenderShape(BlockState state) {
        return RenderShape.MODEL;
    }

    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return OUTLINE.get(state.getValue(STYLE)).get(state.getValue(FACING));
    }

    @Override
    protected VoxelShape getCollisionShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return CHASSIS.get(state.getValue(STYLE)).get(state.getValue(FACING));
    }

    @Nullable
    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new RetroConsoleBlockEntity(pos, state);
    }

    @Nullable
    @Override
    public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level level, BlockState state,
                                                                   BlockEntityType<T> type) {
        if (level.isClientSide()) return null;
        return (lvl, pos, st, be) -> {
            if (be instanceof RetroConsoleBlockEntity console) {
                RetroConsoleBlockEntity.serverTick(console);
                updateVisualState(console);
            }
        };
    }

    /** Mirrors the emulator runtime into the blockstate; the model set is picked from it. */
    static void updateVisualState(RetroConsoleBlockEntity console) {
        if (!(console.getLevel() instanceof ServerLevel level)) return;
        BlockState state = console.getBlockState();
        if (!state.hasProperty(CONSOLE_STATE)) return;
        ConsoleState visual = ConsoleState.of(console);
        if (state.getValue(CONSOLE_STATE) != visual) {
            level.setBlock(console.getBlockPos(), state.setValue(CONSOLE_STATE, visual), Block.UPDATE_CLIENTS);
        }
    }

    @Override
    protected ItemInteractionResult useItemOn(ItemStack stack, BlockState state, Level level,
                                          BlockPos pos, Player player, InteractionHand hand,
                                          BlockHitResult hitResult) {
        // A chassis dye repaints the finish; the tone never changes the shape.
        RetroTone painted = RetroTone.ofStack(stack);
        if (painted != null) {
            if (!level.isClientSide() && state.getValue(TONE) != painted) {
                level.setBlock(pos, state.setValue(TONE, painted), Block.UPDATE_ALL);
                player.displayClientMessage(Component.translatable("retroconsole.tone.painted",
                        Component.translatable(painted.translationKey())), true);
            }
            return ItemInteractionResult.SUCCESS;
        }
        if (!player.getItemInHand(hand).isEmpty()) {
            return ItemInteractionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION;
        }
        if (player.isShiftKeyDown()) {
            // Sneak-use cycles the cosmetic chassis without opening the screen.
            if (!level.isClientSide()) {
                level.setBlock(pos, state.setValue(STYLE, state.getValue(STYLE).next()), Block.UPDATE_ALL);
                if (level.getBlockEntity(pos) instanceof RetroConsoleBlockEntity console) {
                    console.showLoadingPose();
                    updateVisualState(console);
                }
            }
            return ItemInteractionResult.SUCCESS;
        }
        if (level.isClientSide()) {
            return ItemInteractionResult.SUCCESS;
        }
        if (!(level.getBlockEntity(pos) instanceof RetroConsoleBlockEntity console)
                || !(player instanceof ServerPlayer serverPlayer)) {
            return ItemInteractionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION;
        }

        String romId = console.getRomId();
        if (!romId.isEmpty() && console.getConsoleId() != null
                && !ServerConsoles.hasEmulator(console.getConsoleId())
                // A boot in flight has no Entry yet — do not restart it on every click.
                && !ServerConsoles.isBooting(console.getConsoleId())) {
            if (!console.getCoreName().isEmpty() && console.isLaunchAllowed(console.getCoreName(), romId)) {
                UUID owner = console.getOwnerId() != null ? console.getOwnerId() : serverPlayer.getUUID();
                console.selectGame(console.getCoreName(), romId, owner, true);
            } else {
                console.powerOff();
            }
        }

        NetAccess.sendToPlayer(serverPlayer, RetroPayloads.OPEN_SCREEN,
                new RetroOpenScreenPacket(
                        pos, console.getOrAssignConsoleId(), console.getRomId(),
                        RomLibrary.systemIdForRomPath(console.getRomId())));
        return ItemInteractionResult.SUCCESS;
    }

    @Override
    public void onPlace(BlockState state, Level level, BlockPos pos, BlockState oldState, boolean movedByPiston) {
        super.onPlace(state, level, pos, oldState, movedByPiston);
        if (!level.isClientSide() && !oldState.is(this)) {
            ScreenMultiblocks.onConsoleChanged(level, pos);
        }
    }

    @Override
    public void onRemove(BlockState state, Level level, BlockPos pos, BlockState newState, boolean movedByPiston) {
        super.onRemove(state, level, pos, newState, movedByPiston);
        if (!level.isClientSide() && !newState.is(this)) {
            ScreenMultiblocks.onConsoleChanged(level, pos);
        }
    }

    @Override
    protected boolean propagatesSkylightDown(BlockState state, BlockGetter reader, BlockPos pos) {
        return false;
    }
}
