package com.civitas.town;

import com.civitas.data.BuildingType;
import com.civitas.data.CivitasData;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.resources.ResourceLocation;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

public final class BuildingInstance {
    public UUID id;
    public ResourceLocation typeId;
    public int originX;
    public int originY;
    public int originZ;
    public int facing;
    public BuildingStatus status;
    public int placedSteps;
    public int totalSteps;
    public int workTicks;
    public long createdTick;
    public int level = 1;
    public int upgradeTarget;
    public int upgradePlaced;
    public int upgradeTotal;
    public boolean containersReady;
    public final Map<String, Integer> buffer = new LinkedHashMap<>();
    public final Map<String, Integer> paidMaterials = new LinkedHashMap<>();
    /** True after land fee paid (or municipal starter). */
    public boolean landPaid;
    /** Primary owner citizen UUID when land was bought; null for municipal. */
    public UUID ownerId;

    public BuildingInstance(UUID id, ResourceLocation typeId, int originX, int originY, int originZ,
                            int facing, BuildingStatus status) {
        this.id = id;
        this.typeId = typeId;
        this.originX = originX;
        this.originY = originY;
        this.originZ = originZ;
        this.facing = facing;
        this.status = status;
    }

    public BuildingType type() {
        return CivitasData.buildingOrNull(typeId);
    }

    public String typeName() {
        BuildingType type = type();
        return type == null ? typeId.toString() : type.name();
    }

    public BlockPos corePos() {
        BuildingType type = type();
        if (type == null) {
            return new BlockPos(originX, originY, originZ);
        }
        return type.rotateCore(originX, originY, originZ, facing);
    }

    public BlockPos centerPos() {
        BuildingType type = type();
        if (type == null) {
            return new BlockPos(originX, originY, originZ);
        }
        int[] size = type.rotateSize(facing);
        return new BlockPos(originX + size[0] / 2, originY + type.sizeY() / 2, originZ + size[1] / 2);
    }

    public int[] footprint() {
        BuildingType type = type();
        if (type == null) {
            return new int[]{1, 1};
        }
        return type.rotateSize(facing);
    }

    public boolean contains(BlockPos pos) {
        BuildingType type = type();
        if (type == null) {
            return false;
        }
        int[] size = footprint();
        return pos.getX() >= originX && pos.getX() < originX + size[0]
                && pos.getZ() >= originZ && pos.getZ() < originZ + size[1]
                && pos.getY() >= originY && pos.getY() < originY + type.sizeY();
    }

    public double progress() {
        if (status == BuildingStatus.COMPLETE) {
            return 1.0D;
        }
        if (status == BuildingStatus.UPGRADING) {
            return upgradeTotal <= 0 ? 0.0D : Math.min(1.0D, upgradePlaced / (double) upgradeTotal);
        }
        return totalSteps <= 0 ? 0.0D : Math.min(1.0D, placedSteps / (double) totalSteps);
    }

    public boolean canUpgrade() {
        BuildingType type = type();
        return status == BuildingStatus.COMPLETE && type != null && level < type.maxLevel();
    }

    public void addBuffer(String itemId, int count) {
        buffer.merge(itemId, count, Integer::sum);
    }

    public int takeBuffer(String itemId) {
        Integer count = buffer.remove(itemId);
        return count == null ? 0 : count;
    }

    public Map<String, Integer> drainBuffer() {
        Map<String, Integer> copy = new LinkedHashMap<>(buffer);
        buffer.clear();
        return copy;
    }

    public CompoundTag save() {
        CompoundTag tag = new CompoundTag();
        tag.putUUID("id", id);
        tag.putString("type", typeId.toString());
        tag.putInt("x", originX);
        tag.putInt("y", originY);
        tag.putInt("z", originZ);
        tag.putInt("facing", facing);
        tag.putString("status", status.name());
        tag.putInt("placed", placedSteps);
        tag.putInt("total", totalSteps);
        tag.putInt("work", workTicks);
        tag.putLong("created", createdTick);
        tag.putInt("level", level);
        tag.putInt("upgradeTarget", upgradeTarget);
        tag.putInt("upgradePlaced", upgradePlaced);
        tag.putInt("upgradeTotal", upgradeTotal);
        tag.putBoolean("containersReady", containersReady);
        tag.putBoolean("landPaid", landPaid);
        if (ownerId != null) {
            tag.putUUID("ownerId", ownerId);
        }
        CompoundTag bufferTag = new CompoundTag();
        buffer.forEach(bufferTag::putInt);
        tag.put("buffer", bufferTag);
        CompoundTag paidTag = new CompoundTag();
        paidMaterials.forEach(paidTag::putInt);
        tag.put("paid", paidTag);
        return tag;
    }

    public static BuildingInstance load(CompoundTag tag) {
        ResourceLocation typeId = ResourceLocation.tryParse(tag.getString("type"));
        BuildingStatus status;
        try {
            status = BuildingStatus.valueOf(tag.getString("status"));
        } catch (IllegalArgumentException ex) {
            status = BuildingStatus.AWAITING_MATERIALS;
        }
        BuildingInstance building = new BuildingInstance(tag.getUUID("id"),
                typeId == null ? ResourceLocation.fromNamespaceAndPath("civitas", "house") : typeId,
                tag.getInt("x"), tag.getInt("y"), tag.getInt("z"), tag.getInt("facing"), status);
        building.placedSteps = tag.getInt("placed");
        building.totalSteps = tag.getInt("total");
        building.workTicks = tag.getInt("work");
        building.createdTick = tag.getLong("created");
        building.level = Math.max(1, tag.getInt("level"));
        building.upgradeTarget = tag.getInt("upgradeTarget");
        building.upgradePlaced = tag.getInt("upgradePlaced");
        building.upgradeTotal = tag.getInt("upgradeTotal");
        building.containersReady = tag.getBoolean("containersReady");
        building.landPaid = tag.getBoolean("landPaid");
        building.ownerId = tag.contains("ownerId") ? tag.getUUID("ownerId") : null;
        CompoundTag bufferTag = tag.getCompound("buffer");
        for (String key : bufferTag.getAllKeys()) {
            building.buffer.put(key, bufferTag.getInt(key));
        }
        CompoundTag paidTag = tag.getCompound("paid");
        for (String key : paidTag.getAllKeys()) {
            building.paidMaterials.put(key, paidTag.getInt(key));
        }
        return building;
    }

    public ListTag bufferList() {
        ListTag list = new ListTag();
        buffer.forEach((item, count) -> {
            CompoundTag tag = new CompoundTag();
            tag.putString("item", item);
            tag.putInt("count", count);
            list.add(tag);
        });
        return list;
    }
}
