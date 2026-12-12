package com.retroconsole.block;

import com.retroconsole.bridge.LibretroCore;
import com.retroconsole.platform.RetroConsolePaths;
import com.retroconsole.reg.ModBlockEntities;
import com.retroconsole.server.ServerConsoles;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.UUIDUtil;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

import net.minecraft.util.Mth;

import java.util.UUID;

public class RetroConsoleBlockEntity extends BlockEntity {

    private UUID consoleId;
    private BlockPos lastTrackedPos;
    private String romId = "";
    private String coreName = "";
    private UUID ownerId;
    private ConsoleAccess access = ConsoleAccess.OPEN;
    private static final long LOADING_POSE_TICKS = 60;

    private boolean pendingLoadAuto;
    private long loadingPoseUntil;

    public RetroConsoleBlockEntity(BlockPos pos, BlockState state) {
        super(ModBlockEntities.RETRO_CONSOLE_BE, pos, state);
    }

    /** Synced id; null on client until chunk/BE packet arrives. */
    public UUID getConsoleId() {
        return consoleId;
    }

    /** Server: return id, creating and persisting one if needed. */
    public UUID getOrAssignConsoleId() {
        if (level != null && level.isClientSide()) {
            return consoleId;
        }
        if (consoleId == null) {
            consoleId = UUID.randomUUID();
            setChanged();
            syncBlockEntityToClients();
        }
        return consoleId;
    }

    /** Server tick: track moving contraptions for frame distance checks only. */
    static void serverTick(RetroConsoleBlockEntity be) {
        if (be.level == null || be.level.isClientSide() || be.consoleId == null) return;
        BlockPos pos = be.getBlockPos();
        if (be.lastTrackedPos != null && be.lastTrackedPos.equals(pos)) return;
        be.lastTrackedPos = pos.immutable();
        ServerConsoles.updatePosition(be.consoleId, pos);
    }

    private void syncBlockEntityToClients() {
        if (!(level instanceof ServerLevel serverLevel)) return;
        ClientboundBlockEntityDataPacket packet = ClientboundBlockEntityDataPacket.create(this);
        BlockPos pos = worldPosition;
        for (ServerPlayer player : serverLevel.getServer().getPlayerList().getPlayers()) {
            if (player.level() != serverLevel || player.connection == null) continue;
            if (!player.getChunkTrackingView().contains(ChunkPos.containing(pos))) continue;
            player.connection.send(packet);
        }
    }

    public String getRomId() {
        return romId;
    }

    public void setRomId(String romId) {
        String old = this.romId;
        this.romId = romId;
        if (romId.isEmpty()) loadingPoseUntil = 0;
        setChanged();
        if (level != null && !level.isClientSide()) {
            syncBlockEntityToClients();
            if (!romId.isEmpty() && !romId.equals(old)) {
                startEmulator();
            } else if (romId.isEmpty()) {
                stopEmulator();
            }
        }
    }

    public String getCoreName() {
        return coreName;
    }

    public void setCoreName(String coreName) {
        this.coreName = coreName;
        setChanged();
        if (level != null && !level.isClientSide()) {
            syncBlockEntityToClients();
        }
    }

    public UUID getOwnerId() {
        return ownerId;
    }

    public void setOwnerId(UUID ownerId) {
        this.ownerId = ownerId;
        setChanged();
    }

    public ConsoleAccess access() {
        return access;
    }

    public void setAccess(ConsoleAccess access) {
        if (!(level instanceof ServerLevel) || this.access.equals(access)) return;
        this.access = access;
        setChanged();
        if (!romId.isEmpty() && !isLaunchAllowed(coreName, romId)) {
            powerOff();
        } else {
            syncBlockEntityToClients();
        }
    }

    public boolean isLaunchAllowed(String coreName, String romId) {
        return access.allowsCore(coreName) && RetroConsolePaths.matchesAccess(access, romId);
    }

    public void selectGame(String coreName, String romId, UUID ownerId, boolean loadAuto) {
        if (level == null || level.isClientSide()) return;
        if (!romId.isEmpty() && !isLaunchAllowed(coreName, romId)) return;
        this.ownerId = ownerId;
        this.coreName = coreName;
        this.pendingLoadAuto = loadAuto;
        this.romId = romId;
        if (romId.isEmpty()) loadingPoseUntil = 0;
        setChanged();
        syncBlockEntityToClients();
        if (romId.isEmpty()) {
            stopEmulator();
        } else {
            stopEmulator();
            startEmulator();
        }
    }

    public void powerOff() {
        if (level == null || level.isClientSide()) return;
        setRomId("");
    }

    public boolean isControlledBy(ServerPlayer player) {
        return ownerId != null && ownerId.equals(player.getUUID());
    }

    public LibretroCore getCore() {
        if (level == null || level.isClientSide()) return null;
        UUID id = consoleId;
        return id != null ? ServerConsoles.getCore(id) : null;
    }

    /** Show the loading pose independently of how quickly the native core boots. */
    void showLoadingPose() {
        if (level != null && !level.isClientSide()
                && getBlockState().getValue(RetroConsoleBlock.STYLE).hasLoadingPose()) {
            loadingPoseUntil = level.getGameTime() + LOADING_POSE_TICKS;
            syncBlockEntityToClients();
        }
    }

    boolean isShowingLoadingPose() {
        return level != null && level.getGameTime() < loadingPoseUntil
                && getBlockState().getValue(RetroConsoleBlock.STYLE).hasLoadingPose();
    }

    public float loadingProgress(float partialTick) {
        if (level == null || loadingPoseUntil == 0) return 1.0f;
        float remaining = loadingPoseUntil - level.getGameTime() - partialTick;
        return Mth.clamp(1.0f - remaining / LOADING_POSE_TICKS, 0.0f, 1.0f);
    }

    private void startEmulator() {
        if (level instanceof ServerLevel && !coreName.isEmpty() && !romId.isEmpty()
                && isLaunchAllowed(coreName, romId)) {
            UUID id = getOrAssignConsoleId();
            showLoadingPose();
            ServerConsoles.startEmulator(id, worldPosition, coreName, romId, ownerId, pendingLoadAuto);
            pendingLoadAuto = false;
        }
    }

    private void stopEmulator() {
        if (level instanceof ServerLevel && consoleId != null) {
            ServerConsoles.stopEmulator(consoleId);
        }
    }

    /**
     * Runs once the level is attached, which is the loader-neutral equivalent of
     * the load hook the console registration needs. Vanilla may call this twice
     * while unpacking a chunk, so the previous level is compared first.
     */
    @Override
    public void setLevel(Level level) {
        Level previous = this.level;
        super.setLevel(level);
        if (level == previous) return;
        if (level instanceof ServerLevel serverLevel) {
            serverLevel.getServer().execute(() -> {
                if (!isRemoved() && serverLevel.isLoaded(worldPosition)) {
                    UUID id = getOrAssignConsoleId();
                    lastTrackedPos = worldPosition.immutable();
                    ServerConsoles.updatePosition(id, worldPosition);
                }
            });
        }
    }

    @Override
    public void setRemoved() {
        super.setRemoved();
        if (level != null && !level.isClientSide()) {
            stopEmulator();
        }
    }

    @Override
    protected void saveAdditional(ValueOutput output) {
        super.saveAdditional(output);
        UUID id = level != null && !level.isClientSide() ? getOrAssignConsoleId() : consoleId;
        if (id != null) {
            output.store("ConsoleId", UUIDUtil.CODEC, id);
        }
        output.putString("RomId", romId);
        output.putString("CoreName", coreName);
        access.save(output);
        if (ownerId != null) {
            output.store("OwnerId", UUIDUtil.CODEC, ownerId);
        }
    }

    @Override
    protected void loadAdditional(ValueInput input) {
        super.loadAdditional(input);
        consoleId = input.read("ConsoleId", UUIDUtil.CODEC).orElse(null);
        romId = input.getStringOr("RomId", "");
        coreName = input.getStringOr("CoreName", "");
        access = ConsoleAccess.load(input);
        ownerId = input.read("OwnerId", UUIDUtil.CODEC).orElse(null);
        if (level == null || level.isClientSide()) {
            loadingPoseUntil = input.getLongOr("LoadingPoseUntil", 0);
        }
    }

    @Override
    public CompoundTag getUpdateTag(HolderLookup.Provider registries) {
        CompoundTag tag = saveCustomOnly(registries);
        if (isShowingLoadingPose()) tag.putLong("LoadingPoseUntil", loadingPoseUntil);
        return tag;
    }

    @Override
    public ClientboundBlockEntityDataPacket getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }
}
