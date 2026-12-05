package com.civitas.block;

import com.civitas.Civitas;
import com.civitas.town.Town;
import com.civitas.town.TownManager;
import com.civitas.town.TownSavedData;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;

/** Interactive heart of every Civitas building. The actual town data lives in SavedData. */
public final class TownCoreBlock extends Block {
    public TownCoreBlock(Properties properties) {
        super(properties);
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos,
                                               Player player, BlockHitResult hit) {
        if (level instanceof ServerLevel serverLevel && player instanceof ServerPlayer serverPlayer) {
            Town town = TownSavedData.get(serverLevel.getServer())
                    .findTownAt(serverLevel.dimension(), pos, 3.0D);
            if (town == null) {
                serverPlayer.sendSystemMessage(Component.literal("§c这个核心没有登记到任何城镇。"));
            } else {
                TownManager.openOverview(serverPlayer, town);
            }
            return InteractionResult.CONSUME;
        }
        return InteractionResult.SUCCESS;
    }

    @Override
    public BlockState playerWillDestroy(Level level, BlockPos pos, BlockState state, Player player) {
        if (!level.isClientSide) {
            Civitas.LOGGER.info("Town core at {} was protected from destruction by {}", pos, player.getName().getString());
            if (player instanceof ServerPlayer serverPlayer) {
                serverPlayer.sendSystemMessage(Component.literal("§c城镇核心受到保护，不能破坏。"));
            }
        }
        return state;
    }

    @Override
    protected float getDestroyProgress(BlockState state, Player player, net.minecraft.world.level.BlockGetter level,
                                       BlockPos pos) {
        return 0.0F;
    }
}
