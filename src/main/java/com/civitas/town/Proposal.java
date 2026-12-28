package com.civitas.town;

import com.civitas.data.BuildingType;
import com.civitas.data.CivitasData;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** A pending building proposal. It owns a world-space origin, facing and bill of materials. */
public final class Proposal {
    public UUID id;
    public ResourceLocation typeId;
    public int originX;
    public int originY;
    public int originZ;
    public int facing;
    public String reason;
    public long createdTick;
    private int blueprintVersion;
    public final Map<String, Integer> materials = new LinkedHashMap<>();

    public Proposal(UUID id, ResourceLocation typeId, int originX, int originY, int originZ,
                    int facing, String reason, long createdTick) {
        this.id = id;
        this.typeId = typeId;
        var selected = CivitasData.buildingOrNull(typeId);
        blueprintVersion = selected == null ? 1 : selected.blueprintVersion();
        this.originX = originX;
        this.originY = originY;
        this.originZ = originZ;
        this.facing = facing;
        this.reason = reason;
        this.createdTick = createdTick;
    }

    public BuildingType type() {
        return BuildingInstance.versionedType(typeId, blueprintVersion);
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

    public List<BlockPos> previewPositions() {
        BuildingType type = type();
        List<BlockPos> positions = new ArrayList<>();
        if (type == null) {
            return positions;
        }
        int[] size = type.rotateSize(facing);
        int y = originY;
        positions.add(new BlockPos(originX, y, originZ));
        positions.add(new BlockPos(originX + size[0] - 1, y, originZ));
        positions.add(new BlockPos(originX, y, originZ + size[1] - 1));
        positions.add(new BlockPos(originX + size[0] - 1, y, originZ + size[1] - 1));
        positions.add(new BlockPos(corePos().getX(), originY, corePos().getZ()));
        return positions;
    }

    public String facingName() {
        return switch (facing & 3) {
            case 1 -> "东";
            case 2 -> "北";
            case 3 -> "西";
            default -> "南";
        };
    }

    public CompoundTag save() {
        CompoundTag tag = new CompoundTag();
        tag.putUUID("id", id);
        tag.putString("type", typeId.toString());
        tag.putInt("x", originX);
        tag.putInt("y", originY);
        tag.putInt("z", originZ);
        tag.putInt("facing", facing);
        tag.putString("reason", reason == null ? "" : reason);
        tag.putLong("created", createdTick);
        tag.putInt("blueprintVersion", blueprintVersion);
        CompoundTag mats = new CompoundTag();
        materials.forEach(mats::putInt);
        tag.put("materials", mats);
        return tag;
    }

    public static Proposal load(CompoundTag tag) {
        ResourceLocation typeId = ResourceLocation.tryParse(tag.getString("type"));
        if (typeId == null) {
            typeId = ResourceLocation.fromNamespaceAndPath("civitas", "house");
        }
        Proposal proposal = new Proposal(tag.getUUID("id"), typeId,
                tag.getInt("x"), tag.getInt("y"), tag.getInt("z"), tag.getInt("facing"),
                tag.getString("reason"), tag.getLong("created"));
        proposal.blueprintVersion = tag.contains("blueprintVersion") ? tag.getInt("blueprintVersion") : 1;
        CompoundTag mats = tag.getCompound("materials");
        for (String key : mats.getAllKeys()) {
            proposal.materials.put(key, mats.getInt(key));
        }
        return proposal;
    }
}
