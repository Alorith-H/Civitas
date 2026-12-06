package com.civitas.entity;

import com.civitas.registry.CivitasRegistry;
import com.civitas.town.TownManager;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.FenceBlock;
import net.minecraft.world.level.block.state.BlockState;

/**
 * The yellow-black hoarding as a marker. It has a click box and no collision,
 * so people, citizens and drops walk straight through it.
 */
public final class SiteFenceEntity extends Entity {
    private static final EntityDataAccessor<Byte> CONNECTIONS =
            SynchedEntityData.defineId(SiteFenceEntity.class, EntityDataSerializers.BYTE);

    public SiteFenceEntity(EntityType<? extends SiteFenceEntity> type, Level level) {
        super(type, level);
        this.noPhysics = true;
        this.setInvulnerable(true);
        this.setNoGravity(true);
    }

    public void setConnections(boolean north, boolean east, boolean south, boolean west) {
        byte bits = 0;
        if (north) {
            bits |= 1;
        }
        if (east) {
            bits |= 2;
        }
        if (south) {
            bits |= 4;
        }
        if (west) {
            bits |= 8;
        }
        this.entityData.set(CONNECTIONS, bits);
    }

    public BlockState fenceState() {
        byte bits = this.entityData.get(CONNECTIONS);
        return CivitasRegistry.SITE_FENCE.get().defaultBlockState()
                .setValue(FenceBlock.NORTH, (bits & 1) != 0)
                .setValue(FenceBlock.EAST, (bits & 2) != 0)
                .setValue(FenceBlock.SOUTH, (bits & 4) != 0)
                .setValue(FenceBlock.WEST, (bits & 8) != 0);
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        builder.define(CONNECTIONS, (byte) 0);
    }

    @Override
    public void tick() {
        this.noPhysics = true;
        super.tick();
        this.setDeltaMovement(0, 0, 0);
    }

    @Override
    public boolean isPickable() {
        return true;
    }

    @Override
    public boolean canBeCollidedWith() {
        return false;
    }

    @Override
    public boolean isPushable() {
        return false;
    }

    @Override
    public boolean isAttackable() {
        return false;
    }

    @Override
    public InteractionResult interact(Player player, InteractionHand hand) {
        if (level().isClientSide) {
            return InteractionResult.SUCCESS;
        }
        if (player instanceof ServerPlayer serverPlayer) {
            TownManager.hintSiteAt(serverPlayer, blockPosition());
        }
        return InteractionResult.CONSUME;
    }

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {
        this.entityData.set(CONNECTIONS, tag.getByte("connections"));
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
        tag.putByte("connections", this.entityData.get(CONNECTIONS));
    }
}
