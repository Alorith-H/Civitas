package com.civitas.entity;

import java.util.LinkedHashMap;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.level.block.state.BlockState;

/** One entry per stump, including while the worker waits for leaves to decay. */
final class ReplantQueue {
    private static final int LIMIT = 32;
    private static final Set<String> SPECIES = Set.of("oak_sapling", "birch_sapling", "spruce_sapling",
            "jungle_sapling", "dark_oak_sapling", "acacia_sapling", "cherry_sapling",
            "mangrove_propagule", "warped_fungus", "crimson_fungus");
    record Task(BlockPos pos, String item, long retryAt) {
        BlockState plant() {
            return ((BlockItem) BuiltInRegistries.ITEM.get(ResourceLocation.parse(item))).getBlock().defaultBlockState();
        }
    }
    private final LinkedHashMap<BlockPos, Task> tasks = new LinkedHashMap<>();

    private static boolean valid(String item) {
        return item.startsWith("minecraft:") && SPECIES.contains(item.substring(10))
                && BuiltInRegistries.ITEM.get(ResourceLocation.parse(item)) instanceof BlockItem;
    }

    void remember(ServerLevel level, BlockPos pos, String item) {
        if (!valid(item)) return;
        Task task = new Task(pos.immutable(), item, 0);
        if (!task.plant().canSurvive(level, pos)) return;
        tasks.put(task.pos(), task);
        if (tasks.size() > LIMIT) tasks.pollFirstEntry();
    }

    List<Task> nearby(ServerLevel level, BlockPos feet) {
        return tasks.values().stream().filter(t -> t.retryAt() <= level.getGameTime()
                && feet.distSqr(t.pos()) <= 32 * 32 && level.hasChunkAt(t.pos()))
                .sorted(Comparator.comparingDouble(t -> feet.distSqr(t.pos()))).toList();
    }

    void defer(Task t, long now) {
        tasks.put(t.pos(), new Task(t.pos(), t.item(), now + 100));
    }

    void done(Task t) { tasks.remove(t.pos()); }

    void save(CompoundTag tag) {
        ListTag list = new ListTag();
        for (Task task : tasks.values()) {
            CompoundTag row = new CompoundTag();
            row.putLong("Pos", task.pos().asLong());
            row.putString("Item", task.item());
            list.add(row);
        }
        tag.put("CivitasReplants", list);
    }

    void load(CompoundTag tag) {
        tasks.clear();
        ListTag list = tag.getList("CivitasReplants", Tag.TAG_COMPOUND);
        for (int i = 0; i < Math.min(list.size(), LIMIT); i++) {
            CompoundTag row = list.getCompound(i);
            String item = row.getString("Item");
            if (!row.contains("Pos", Tag.TAG_LONG) || !valid(item)) continue;
            BlockPos pos = BlockPos.of(row.getLong("Pos"));
            tasks.put(pos, new Task(pos, item, 0));
        }
    }
}
