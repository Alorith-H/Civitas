package com.civitas.town;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;

import java.util.UUID;

/**
 * MineColonies-lite production request: builders post shortages; specialists
 * (smelter / miner / lumberjack) claim them; haulers move inputs and outputs.
 */
public final class SupplyRequest {
    public enum Kind {
        SMELT,
        CHOP,
        MINE,
        CRAFT
    }

    public enum Status {
        OPEN,
        NEED_INPUT,
        PRODUCING,
        READY,
        DONE
    }

    public UUID id;
    public Kind kind;
    public Status status;
    public String outputItem;
    public String inputItem;
    public int amount;
    public UUID siteId;
    public UUID workplaceId;
    public UUID claimedBy;
    public long createdTick;

    public SupplyRequest(UUID id, Kind kind, String outputItem, String inputItem, int amount, UUID siteId) {
        this.id = id;
        this.kind = kind;
        this.status = Status.OPEN;
        this.outputItem = outputItem;
        this.inputItem = inputItem;
        this.amount = Math.max(1, amount);
        this.siteId = siteId;
    }

    public CompoundTag save() {
        CompoundTag tag = new CompoundTag();
        tag.putUUID("id", id);
        tag.putString("kind", kind.name());
        tag.putString("status", status.name());
        tag.putString("out", outputItem == null ? "" : outputItem);
        tag.putString("in", inputItem == null ? "" : inputItem);
        tag.putInt("amount", amount);
        if (siteId != null) {
            tag.putUUID("site", siteId);
        }
        if (workplaceId != null) {
            tag.putUUID("work", workplaceId);
        }
        if (claimedBy != null) {
            tag.putUUID("claim", claimedBy);
        }
        tag.putLong("tick", createdTick);
        return tag;
    }

    public static SupplyRequest load(CompoundTag tag) {
        Kind kind;
        Status status;
        try {
            kind = Kind.valueOf(tag.getString("kind"));
        } catch (Exception ex) {
            kind = Kind.CRAFT;
        }
        try {
            status = Status.valueOf(tag.getString("status"));
        } catch (Exception ex) {
            status = Status.OPEN;
        }
        SupplyRequest req = new SupplyRequest(tag.getUUID("id"), kind, tag.getString("out"),
                tag.getString("in"), tag.getInt("amount"),
                tag.contains("site") ? tag.getUUID("site") : null);
        req.status = status;
        req.workplaceId = tag.contains("work") ? tag.getUUID("work") : null;
        req.claimedBy = tag.contains("claim") ? tag.getUUID("claim") : null;
        req.createdTick = tag.getLong("tick");
        return req;
    }

    public static String specialistJob(Kind kind) {
        return switch (kind) {
            case SMELT -> "civitas:smelter";
            case CHOP -> "civitas:lumberjack";
            case MINE -> "civitas:miner";
            case CRAFT -> null;
        };
    }

    public static Kind kindForItem(String itemId) {
        if (itemId == null || itemId.isBlank()) {
            return Kind.CRAFT;
        }
        if (com.civitas.entity.MaterialGatherer.smeltInputOf(itemId) != null) {
            return Kind.SMELT;
        }
        ResourceLocation id = ResourceLocation.tryParse(itemId);
        String path = id == null ? itemId : id.getPath();
        if (path.endsWith("_log") || path.endsWith("_stem")) {
            return Kind.CHOP;
        }
        if (path.equals("raw_iron") || path.equals("raw_copper") || path.equals("raw_gold")
                || path.equals("coal") || path.equals("cobblestone") || path.equals("stone")
                || path.contains("ore") || path.equals("iron_ore") || path.equals("deepslate_iron_ore")) {
            return Kind.MINE;
        }
        if (!com.civitas.entity.MaterialGatherer.craftIngredients(itemId).isEmpty()) {
            // Craftable wood goods: request logs via lumber if possible, else DIY craft.
            String woodNeed = path.endsWith("_planks") || path.endsWith("_fence") || path.endsWith("_stairs")
                    || path.endsWith("_slab") || path.endsWith("_door") || path.endsWith("_trapdoor")
                    || path.endsWith("_fence_gate") || path.equals("stick")
                    ? "minecraft:" + woodPrefix(path) + "_log" : null;
            if (woodNeed != null) {
                return Kind.CHOP;
            }
            return Kind.CRAFT;
        }
        return Kind.MINE;
    }

    /** For CHOP requests posted for crafted wood goods, the posted output may be the finished item;
     * specialists chop the corresponding log — see {@link SupplyBoard}. */
    private static String woodPrefix(String path) {
        if (path.startsWith("dark_oak")) {
            return "dark_oak";
        }
        if (path.equals("stick")) {
            return "oak";
        }
        int cut = path.indexOf('_');
        if (cut <= 0) {
            return "oak";
        }
        String prefix = path.substring(0, cut);
        return switch (prefix) {
            case "oak", "spruce", "birch", "jungle", "acacia", "mangrove", "cherry" -> prefix;
            default -> "oak";
        };
    }
}
