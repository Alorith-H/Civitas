package com.civitas.town;

import com.civitas.Civitas;
import com.civitas.block.StationBlock;
import com.civitas.data.BuildingType;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The small NEW-economy bakery loop. An operational bakery's own station and
 * two real chests are the whole production boundary: 3 real wheat are removed
 * from the input chest and 1 real bread is placed in the output chest. Nothing
 * is produced when the building is unfinished/disabled, either chest is
 * missing, the input lacks wheat, or the output has no unreserved room.
 */
public final class BakeryProduction {
    /** An active site keeps its carriers except for an empty-handed emergency grain run. */
    public static boolean allowGrainRun(boolean idleSites, boolean urgent, boolean empty) {
        return idleSites || urgent && empty;
    }

    public static final String WHEAT = "minecraft:wheat";
    public static final String BREAD = "minecraft:bread";
    public static final int WHEAT_PER_BREAD = 3;
    public static final int INPUT_X = 1;
    public static final int INPUT_Y = 1;
    public static final int INPUT_Z = 4;
    public static final int OUTPUT_X = 5;
    public static final int OUTPUT_Y = 1;
    public static final int OUTPUT_Z = 7;

    private static final long TICK_INTERVAL = 20L;
    private static final Map<UUID, Long> NEXT_TICK = new ConcurrentHashMap<>();
    private static final Map<String, Long> LAST_NOTICE = new ConcurrentHashMap<>();
    private static final long NOTICE_INTERVAL = 600L;

    private BakeryProduction() {
    }

    public static BlockPos inputPos(BuildingInstance building) {
        return TownStructures.worldPos(building, INPUT_X, INPUT_Y, INPUT_Z);
    }

    public static BlockPos outputPos(BuildingInstance building) {
        return TownStructures.worldPos(building, OUTPUT_X, OUTPUT_Y, OUTPUT_Z);
    }

    /** Complete and operational, with its own bakery station still in the world. */
    public static boolean isEnabled(ServerLevel level, BuildingInstance building) {
        if (level == null || building == null || building.type() == null
                || !BuildingType.isKind(building.typeId, "bakery")) {
            return false;
        }
        if (!building.isOperational() || building.status == null
                || building.status == BuildingStatus.ABANDONED
                || building.status == BuildingStatus.DESTROYED) {
            return false;
        }
        BlockState anchor = level.getBlockState(building.anchorPos());
        return anchor.getBlock() instanceof StationBlock station && "bakery".equals(station.kind());
    }

    /** Human-readable status for the bakery station and the player-facing town UI. */
    public static String status(ServerLevel level, BuildingInstance building) {
        if (building == null || !BuildingType.isKind(building.typeId, "bakery")) {
            return "";
        }
        if (!isEnabled(level, building)) {
            return building.status == null || !building.status.operational()
                    ? "§7烘焙台：等待建筑完工并启用"
                    : "§7烘焙台：等待有效烘焙台方块";
        }
        Container input = TownStorage.containerAt(level, inputPos(building));
        Container output = TownStorage.containerAt(level, outputPos(building));
        if (input == null || output == null) {
            return "§7烘焙台：等待小麦入料箱和成品箱";
        }
        int wheat = TownStorage.count(List.of(input), WHEAT);
        if (wheat < WHEAT_PER_BREAD) {
            return "§7烘焙台：缺小麦（还需 " + (WHEAT_PER_BREAD - wheat) + " 个）";
        }
        if (!TownStorage.fitsUnreserved(output, new ItemStack(Items.BREAD))) {
            return "§7烘焙台：成品箱已满，等待清空";
        }
        return "§a烘焙台：可生产（3 小麦 → 1 面包）";
    }

    /** Runs one throttled production pass for every bakery in this town. */
    public static void tick(ServerLevel level, Town town, long now) {
        if (level == null || town == null || town.dimension == null
                || !town.dimension.equals(level.dimension())) {
            return;
        }
        for (BuildingInstance building : new ArrayList<>(town.buildings.values())) {
            if (building == null || building.type() == null
                    || !BuildingType.isKind(building.typeId, "bakery")) {
                continue;
            }
            if (!isEnabled(level, building)) {
                continue;
            }
            long next = NEXT_TICK.getOrDefault(building.id, 0L);
            if (now < next) {
                continue;
            }
            NEXT_TICK.put(building.id, now + TICK_INTERVAL);
            produce(level, town, building, now);
        }
    }

    private static void produce(ServerLevel level, Town town, BuildingInstance building, long now) {
        Container input = TownStorage.containerAt(level, inputPos(building));
        Container output = TownStorage.containerAt(level, outputPos(building));
        if (input == null || output == null) {
            notice(level, town, building, "container", "面包房缺少真实的小麦入料箱或成品箱，等待恢复。");
            return;
        }
        int wheat = TownStorage.count(List.of(input), WHEAT);
        if (wheat < WHEAT_PER_BREAD) {
            int missing = WHEAT_PER_BREAD - wheat;
            notice(level, town, building, "wheat",
                    "面包房 " + building.typeName() + " 缺小麦 " + missing
                            + " 个；请把小麦放入入料箱 " + inputPos(building).toShortString() + "。");
            return;
        }
        if (!TownStorage.fitsUnreserved(output, new ItemStack(Items.BREAD))) {
            notice(level, town, building, "output",
                    "面包房 " + building.typeName() + " 的成品箱已满，请清空 "
                            + outputPos(building).toShortString() + " 后再生产。");
            return;
        }

        List<ItemStack> inputBefore = snapshot(input);
        List<ItemStack> outputBefore = snapshot(output);
        ItemStack taken = TownStorage.extract(List.of(input), WHEAT, WHEAT_PER_BREAD);
        boolean ok = taken.getCount() == WHEAT_PER_BREAD;
        if (ok) {
            ok = TownStorage.insertUnreserved(List.of(output), new ItemStack(Items.BREAD)) == 0;
        }
        if (!ok) {
            restore(input, inputBefore);
            restore(output, outputBefore);
            notice(level, town, building, "failed", "面包房生产未提交，原料和成品箱保持不变。");
            return;
        }
        clearNotice(building, "wheat");
        clearNotice(building, "output");
        clearNotice(building, "failed");
        TownManager.markDirty(level);
        Civitas.LOGGER.info("BAKERY produce building={} input={} output={} wheat={}->{} bread={}->{}",
                building.id, inputPos(building).toShortString(), outputPos(building).toShortString(),
                wheat, TownStorage.count(List.of(input), WHEAT),
                TownStorage.count(List.of(output), BREAD) - 1,
                TownStorage.count(List.of(output), BREAD));
    }

    private static void notice(ServerLevel level, Town town, BuildingInstance building,
                               String kind, String text) {
        String key = building.id + ":" + kind;
        long now = level.getGameTime();
        long last = LAST_NOTICE.getOrDefault(key, Long.MIN_VALUE);
        if (last != Long.MIN_VALUE && now - last < NOTICE_INTERVAL) {
            return;
        }
        LAST_NOTICE.put(key, now);
        Civitas.LOGGER.info("BAKERY wait building={} kind={} {}", building.id, kind, text);
        if (town.founder == null) {
            return;
        }
        ServerPlayer player = level.getServer().getPlayerList().getPlayer(town.founder);
        if (player != null) {
            TownManager.msg(player, "§e[Civitas] 镇长补给请求：" + text);
        }
    }

    private static void clearNotice(BuildingInstance building, String kind) {
        LAST_NOTICE.remove(building.id + ":" + kind);
    }

    private static List<ItemStack> snapshot(Container container) {
        List<ItemStack> result = new ArrayList<>(container.getContainerSize());
        for (int i = 0; i < container.getContainerSize(); i++) {
            result.add(container.getItem(i).copy());
        }
        return result;
    }

    private static void restore(Container container, List<ItemStack> snapshot) {
        for (int i = 0; i < container.getContainerSize() && i < snapshot.size(); i++) {
            container.setItem(i, snapshot.get(i).copy());
        }
        container.setChanged();
    }
}
