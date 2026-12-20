package com.civitas.town;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.datafix.DataFixTypes;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** World-scoped persistence for every Civitas town. */
public final class TownSavedData extends SavedData {
    private static final String DATA_NAME = "civitas_towns";
    private static final SavedData.Factory<TownSavedData> FACTORY = new SavedData.Factory<>(
            TownSavedData::new, TownSavedData::load, DataFixTypes.SAVED_DATA_MAP_DATA);

    private final Map<UUID, Town> towns = new LinkedHashMap<>();

    public static TownSavedData get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(FACTORY, DATA_NAME);
    }

    /** Reads already-saved towns without creating the SavedData file. */
    public static TownSavedData getIfPresent(MinecraftServer server) {
        return server.overworld().getDataStorage().get(FACTORY, DATA_NAME);
    }

    private static TownSavedData load(CompoundTag tag, HolderLookup.Provider provider) {
        TownSavedData data = new TownSavedData();
        for (var element : tag.getList("towns", 10)) {
            Town town = Town.load((CompoundTag) element);
            data.towns.put(town.id, town);
        }
        return data;
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider provider) {
        ListTag list = new ListTag();
        for (Town town : towns.values()) {
            VaultManager.beforeWorldSave(town);
            list.add(town.save());
        }
        tag.put("towns", list);
        return tag;
    }

    public Collection<Town> all() {
        return towns.values();
    }

    public List<Town> towns() {
        return new ArrayList<>(towns.values());
    }

    public Town byId(UUID id) {
        return towns.get(id);
    }

    public void add(Town town) {
        towns.put(town.id, town);
        setDirty();
    }

    public void remove(UUID id) {
        if (towns.remove(id) != null) {
            setDirty();
        }
    }

    public Town findTownAt(ResourceKey<Level> dimension, BlockPos pos, double padding) {
        for (Town town : towns.values()) {
            if (!town.dimension.equals(dimension)) {
                continue;
            }
            double reach = town.radius + padding;
            if (town.center.distSqr(pos) <= reach * reach) {
                return town;
            }
        }
        return null;
    }

    public Town findTownOfPlayer(UUID playerId) {
        for (Town town : towns.values()) {
            if (town.members.containsKey(playerId)) {
                return town;
            }
        }
        return null;
    }

    public Town findNear(ResourceKey<Level> dimension, double x, double z, double maxDistance) {
        Town best = null;
        double bestDistance = maxDistance * maxDistance;
        for (Town town : towns.values()) {
            if (!town.dimension.equals(dimension)) {
                continue;
            }
            double dx = town.center.getX() + 0.5 - x;
            double dz = town.center.getZ() + 0.5 - z;
            double distance = dx * dx + dz * dz;
            if (distance <= bestDistance) {
                bestDistance = distance;
                best = town;
            }
        }
        return best;
    }

    public int count() {
        return towns.size();
    }

    public static void saveNow(MinecraftServer server) {
        TownSavedData data = get(server);
        data.setDirty();
        server.overworld().getDataStorage().save();
    }
}
