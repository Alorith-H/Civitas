package com.civitas.ai.mc;

import com.civitas.Civitas;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.datafix.DataFixTypes;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Ownership record for NEW-only temporary construction access blocks.
 *
 * <p>Only blocks listed under {@code owned} were placed by the worker. A
 * restart can therefore resume the same staircase or dismantle those exact
 * blocks without claiming a player's replacement. Materials are not stored
 * here: the real world blocks and the worker inventory remain authoritative.</p>
 */
public final class NewTownAccessSavedData extends SavedData {
    public static final String DATA_NAME = "civitas_new_access";
    private static final SavedData.Factory<NewTownAccessSavedData> FACTORY =
            new SavedData.Factory<>(NewTownAccessSavedData::new,
                    NewTownAccessSavedData::load, DataFixTypes.SAVED_DATA_MAP_DATA);

    /** Absent for older stair records. Only navigation state, never an inventory credit. */
    public record Column(String phase, boolean persistent, boolean fetching, int nextY, int lastPlaced) {
        private CompoundTag save() {
            var tag = new CompoundTag();
            tag.putString("phase", phase);
            tag.putBoolean("persistent", persistent);
            tag.putBoolean("fetching", fetching);
            tag.putInt("nextY", nextY);
            tag.putInt("lastPlaced", lastPlaced);
            return tag;
        }

        private static Column read(CompoundTag tag) {
            return new Column(tag.getString("phase"), tag.getBoolean("persistent"), tag.getBoolean("fetching"),
                    tag.getInt("nextY"), tag.getInt("lastPlaced"));
        }
    }

    public record Entry(UUID buildingId, UUID builderId, String dimension, BlockPos target,
                        BlockPos baseStand, String itemId, List<BlockPos> planned, List<BlockPos> owned,
                        Column column) {
        public Entry(UUID buildingId, UUID builderId, String dimension, BlockPos target,
                     BlockPos baseStand, String itemId, List<BlockPos> planned, List<BlockPos> owned) {
            this(buildingId, builderId, dimension, target, baseStand, itemId, planned, owned, null);
        }

        public Entry {
            buildingId = buildingId == null ? new UUID(0L, 0L) : buildingId;
            builderId = builderId == null ? new UUID(0L, 0L) : builderId;
            dimension = dimension == null ? "" : dimension;
            target = target == null ? BlockPos.ZERO : target.immutable();
            baseStand = baseStand == null ? BlockPos.ZERO : baseStand.immutable();
            itemId = itemId == null ? "" : itemId;
            planned = planned == null ? List.of() : List.copyOf(planned);
            owned = owned == null ? List.of() : List.copyOf(owned);
        }
    }

    private final Map<UUID, Entry> entries = new LinkedHashMap<>();

    public static NewTownAccessSavedData get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(FACTORY, DATA_NAME);
    }

    public static NewTownAccessSavedData load(CompoundTag tag, HolderLookup.Provider provider) {
        NewTownAccessSavedData data = new NewTownAccessSavedData();
        for (int i = 0; i < tag.getList("entries", 10).size(); i++) {
            CompoundTag one = tag.getList("entries", 10).getCompound(i);
            try {
                UUID building = one.getUUID("building");
                UUID builder = one.getUUID("builder");
                String dimension = one.getString("dimension");
                BlockPos target = readPos(one.getCompound("target"));
                BlockPos baseStand = readPos(one.getCompound("base"));
                String itemId = one.getString("item");
                List<BlockPos> planned = readPositions(one.getList("planned", 10));
                List<BlockPos> owned = readPositions(one.getList("owned", 10));
                if (!planned.isEmpty()) {
                    data.entries.put(building,
                            new Entry(building, builder, dimension, target, baseStand, itemId, planned, owned,
                                    one.contains("column", 10) ? Column.read(one.getCompound("column")) : null));
                }
            } catch (RuntimeException failure) {
                Civitas.LOGGER.warn("Ignoring unreadable NEW temporary access record", failure);
            }
        }
        return data;
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider provider) {
        ListTag list = new ListTag();
        for (Entry entry : entries.values()) {
            CompoundTag one = new CompoundTag();
            one.putUUID("building", entry.buildingId());
            one.putUUID("builder", entry.builderId());
            one.putString("dimension", entry.dimension());
            one.put("target", writePos(entry.target()));
            one.put("base", writePos(entry.baseStand()));
            one.putString("item", entry.itemId());
            one.put("planned", writePositions(entry.planned()));
            one.put("owned", writePositions(entry.owned()));
            if (entry.column() != null) one.put("column", entry.column().save());
            list.add(one);
        }
        tag.put("entries", list);
        return tag;
    }

    public Entry find(UUID buildingId) {
        return buildingId == null ? null : entries.get(buildingId);
    }

    public List<Entry> entries() {
        return List.copyOf(entries.values());
    }

    public void put(Entry entry) {
        if (entry == null) {
            return;
        }
        entries.put(entry.buildingId(), entry);
        setDirty();
    }

    public void remove(UUID buildingId) {
        if (buildingId != null && entries.remove(buildingId) != null) {
            setDirty();
        }
    }

    private static CompoundTag writePos(BlockPos pos) {
        CompoundTag tag = new CompoundTag();
        tag.putInt("x", pos.getX());
        tag.putInt("y", pos.getY());
        tag.putInt("z", pos.getZ());
        return tag;
    }

    private static BlockPos readPos(CompoundTag tag) {
        return new BlockPos(tag.getInt("x"), tag.getInt("y"), tag.getInt("z"));
    }

    private static ListTag writePositions(List<BlockPos> positions) {
        ListTag list = new ListTag();
        for (BlockPos pos : positions) {
            list.add(writePos(pos));
        }
        return list;
    }

    private static List<BlockPos> readPositions(ListTag list) {
        List<BlockPos> out = new ArrayList<>(list.size());
        for (int i = 0; i < list.size(); i++) {
            out.add(readPos(list.getCompound(i)));
        }
        return out;
    }
}
