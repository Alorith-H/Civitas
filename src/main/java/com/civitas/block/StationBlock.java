package com.civitas.block;

import com.civitas.data.BuildingType;
import com.civitas.town.BakeryProduction;
import com.civitas.town.BuildingInstance;
import com.civitas.town.Town;
import com.civitas.town.TownManager;
import com.civitas.town.TownSavedData;
import com.mojang.serialization.MapCodec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.Map;

/**
 * Building-specific workstation (desk, counter, ledger…). One block per building kind,
 * placed by blueprints through the {@code $} palette key. The model's front faces
 * {@link #FACING}; right-clicking shows the owning building, the town hall station
 * opens the town overview.
 */
public final class StationBlock extends HorizontalDirectionalBlock {
    public static final MapCodec<StationBlock> CODEC = simpleCodec(props -> new StationBlock(props, "station", 16));

    private final String kind;
    private final VoxelShape shape;

    public StationBlock(Properties properties, String kind, int heightPixels) {
        super(properties);
        this.kind = kind;
        this.shape = Block.box(0.0D, 0.0D, 0.0D, 16.0D, Math.max(1, Math.min(16, heightPixels)), 16.0D);
        this.registerDefaultState(this.stateDefinition.any().setValue(FACING, Direction.NORTH));
    }

    public static boolean isStation(BlockState state) {
        return state.getBlock() instanceof StationBlock;
    }

    /** Building kind this station belongs to ({@code town_hall}, {@code house_double}, …). */
    public String kind() {
        return kind;
    }

    @Override
    protected MapCodec<? extends HorizontalDirectionalBlock> codec() {
        return CODEC;
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING);
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        return this.defaultBlockState().setValue(FACING, context.getHorizontalDirection().getOpposite());
    }

    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return shape;
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos,
                                               Player player, BlockHitResult hit) {
        if (!(level instanceof ServerLevel serverLevel) || !(player instanceof ServerPlayer serverPlayer)) {
            return InteractionResult.SUCCESS;
        }
        Town town = TownSavedData.get(serverLevel.getServer()).findTownAt(serverLevel.dimension(), pos, 3.0D);
        if (town == null) {
            serverPlayer.sendSystemMessage(Component.literal("§7这张工作台不在任何城镇范围内。"));
            return InteractionResult.CONSUME;
        }
        BuildingInstance building = null;
        for (BuildingInstance candidate : town.buildings.values()) {
            if (candidate.contains(pos) && BuildingType.isKind(candidate.typeId, kind)) {
                building = candidate;
                break;
            }
        }
        if (building == null) {
            for (BuildingInstance candidate : town.buildings.values()) {
                if (candidate.contains(pos)) {
                    building = candidate;
                    break;
                }
            }
        }
        if (building == null) {
            serverPlayer.sendSystemMessage(Component.literal("§7这张工作台没有登记到任何建筑。"));
            return InteractionResult.CONSUME;
        }
        if (BuildingType.isKind(building.typeId, "town_hall") && building.isOperational()) {
            TownManager.openOverview(serverPlayer, town);
            return InteractionResult.CONSUME;
        }
        if (BuildingType.isKind(building.typeId, "market") && building.isOperational()) {
            town.guiTab = 4;
            TownManager.openOverview(serverPlayer, town);
            return InteractionResult.CONSUME;
        }
        BuildingType type = building.type();
        String name = building.typeName();
        StringBuilder head = new StringBuilder("§6").append(name).append("§r");
        if (type != null) {
            head.append("  Lv.").append(building.level).append('/').append(type.maxLevel());
        }
        head.append("  ").append(building.status == null ? "" : building.status.display());
        serverPlayer.sendSystemMessage(Component.literal(head.toString()));
        if (type != null) {
            int beds = type.effectiveHousing(building.level);
            if (beds > 0) {
                serverPlayer.sendSystemMessage(Component.literal("§7床位 " + beds + " 个"));
            }
            for (Map.Entry<ResourceLocation, Integer> job : type.effectiveJobs(building.level).entrySet()) {
                serverPlayer.sendSystemMessage(Component.literal(
                        "§7岗位 " + job.getKey().getPath() + " × " + job.getValue()));
            }
        }
        if (building.status != null && building.status.underWorks()) {
            serverPlayer.sendSystemMessage(Component.literal("§7施工进度 " + Math.round(building.progress() * 100) + "%"));
        }
        if (BuildingType.isKind(building.typeId, "police_station") && serverLevel != null) {
            com.civitas.town.PoliceDuty.reconcile(serverLevel, town, serverLevel.getGameTime());
            serverPlayer.sendSystemMessage(Component.literal(
                    com.civitas.town.PoliceDuty.stationStatus(serverLevel, town, building)));
        }
        if (BuildingType.isKind(building.typeId, "bakery") && serverLevel != null) {
            String status = BakeryProduction.status(serverLevel, building);
            if (!status.isBlank()) {
                serverPlayer.sendSystemMessage(Component.literal(status));
            }
        }
        return InteractionResult.CONSUME;
    }
}
