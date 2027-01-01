package com.civitas.town;

import com.civitas.city.BuildTask;
import com.civitas.city.BuildingHistoryEntry;
import com.civitas.city.Era;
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
    // Transient so reopening a world can remind the mayor about unresolved shortages.
    final Map<String, Long> shortageReminderAt = new LinkedHashMap<>();
    final FoundingRations.Reminder rationReminder = new FoundingRations.Reminder();
    int flowerNoticeStep = -1;
    // A lantern can still be in the furnace when the founding world is closed.
    int lanternNoticeStep = -1;
    /** True after land fee paid (or municipal starter). */
    public boolean landPaid;
    /** Primary owner citizen UUID when land was bought; null for municipal. */
    public UUID ownerId;
    /**
     * MineColonies-style work-order claim: the citizen currently assigned to
     * build/upgrade this site. Other builders skip claimed sites.
     */
    public UUID workClaimCitizen;
    /** Citizen-crafted chest outside the hoarding. Absent on old saves. */
    public boolean hasSiteChest;
    public int siteChestX;
    public int siteChestY;
    public int siteChestZ;
    /** One citizen at a time may craft the shared work station. */
    public UUID stationLock;
    public long stationLockUntil;
    public transient boolean planterPhasesChecked;
    public final WorkRamp ramp = new WorkRamp();
    public final List<BuildTask> buildTasks = new ArrayList<>();
    /** Hoarding / border posts, fixed when the site is marked out. Never recomputed from the heightmap. */
    public final List<BlockPos> ringPosts = new ArrayList<>();
    /** One NPC per site task key (make_table, saw, gather:item, …). */
    public final Map<String, UUID> taskOwner = new LinkedHashMap<>();
    public final Map<String, Long> taskUntil = new LinkedHashMap<>();

    /** District this building belongs to (city evolution). */
    public UUID districtId;
    /** Era style the blueprint was built under. */
    public Era builtEra = Era.PRIMITIVE;
    /** Blueprint schema version for migration compatibility. */
    public int blueprintVersion = 1;
    // Keep an unresolved save unmarked until its physical prefix is checked.
    int hallRecheckFrom = -1;

    private boolean usesHallOrder() {
        return blueprintVersion == 27 && status == BuildingStatus.CONSTRUCTION
                && BuildingType.isKind(typeId, "town_hall");
    }
    /** Player-facing custom name; empty uses type name. */
    public String customName = "";
    /** Historical protection — cannot be auto-demolished. */
    public boolean historical;
    /** Target type id while relocation is pending. */
    public ResourceLocation relocateTypeId;
    public int relocateOriginX;
    public int relocateOriginY;
    public int relocateOriginZ;
    public int relocateFacing = -1;
    public final List<BuildingHistoryEntry> history = new ArrayList<>();

    public BuildingInstance(UUID id, ResourceLocation typeId, int originX, int originY, int originZ,
                            int facing, BuildingStatus status) {
        this.id = id;
        this.typeId = typeId;
        this.originX = originX;
        this.originY = originY;
        this.originZ = originZ;
        this.facing = facing;
        this.status = status;
        // Select current layouts for new sites. load() restores the saved version before resolving levels.
        BuildingType selected = CivitasData.buildingOrNull(typeId);
        if (selected != null) blueprintVersion = selected.blueprintVersion();
    }

    // Version 25 moved the workbench and stairs. Never reinterpret paid
    // v17 cells as missing pieces of a new building on load.
    private static final class OldHut {
        private static final java.util.Map<ResourceLocation, BuildingType> TYPES =
                new java.util.concurrent.ConcurrentHashMap<>();

        static BuildingType read(ResourceLocation id) {
            String asset = switch (id.getPath()) {
                case "builder_hut", "styles/medieval_oak/builder_hut" -> "builder_hut_v17";
                case "eras/traditional/builder_hut", "styles/medieval_oak/eras/traditional/builder_hut" -> "base_traditional";
                case "styles/colonial/builder_hut" -> "colonial";
                case "styles/colonial/eras/traditional/builder_hut" -> "colonial_traditional";
                case "styles/nordic/builder_hut" -> "nordic";
                case "styles/nordic/eras/traditional/builder_hut" -> "nordic_traditional";
                default -> null;
            };
            if (asset == null) return null;
            try (var stream = BuildingInstance.class.getResourceAsStream("/civitas-legacy/" + asset + ".json")) {
                if (stream == null) throw new IllegalStateException("Missing historical builder hut");
                var json = com.google.gson.JsonParser.parseReader(new java.io.InputStreamReader(stream,
                        java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
                return BuildingType.parse(id, json);
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }
    }

    public BuildingType type() {
        if ((blueprintVersion == 17 || blueprintVersion == 1 && totalSteps == 246)
                && typeId.getNamespace().equals("civitas") && BuildingType.isKind(typeId, "builder_hut")) {
            var old = OldHut.TYPES.computeIfAbsent(typeId, OldHut::read);
            if (old != null) return old;
        }
        return versionedType(typeId, blueprintVersion);
    }

    // R230 instances may carry version 1 if they were saved while under construction.
    // Do not change their paid prefix or an upgrade already in progress.
    private static final java.util.Map<ResourceLocation, BuildingType> R230 =
            new java.util.concurrent.ConcurrentHashMap<>();

    static BuildingType versionedType(ResourceLocation id, int version) {
        BuildingType current = CivitasData.buildingOrNull(id);
        if (current == null || current.blueprintVersion() < 27 || version >= 27
                || !id.getNamespace().equals("civitas")) return current;
        BuildingType previous = R230.computeIfAbsent(id, key -> {
            String path = key.getPath();
            if (!path.startsWith("styles/")) path = "buildings/" + path;
            try (var stream = BuildingInstance.class.getResourceAsStream("/civitas-legacy/r230/" + path + ".json")) {
                if (stream == null) return null; // Third-party data pack.
                var reader = new java.io.InputStreamReader(stream, java.nio.charset.StandardCharsets.UTF_8);
                return BuildingType.parse(key, com.google.gson.JsonParser.parseReader(reader).getAsJsonObject());
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
        return previous == null ? current : previous;
    }

    public String typeName() {
        if (customName != null && !customName.isBlank()) {
            return customName;
        }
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

    /** Physical functional block used to identify and interact with this building. */
    public BlockPos anchorPos() {
        BuildingType type = type();
        if (type == null) {
            return new BlockPos(originX, originY, originZ);
        }
        return type.rotateAnchor(originX, originY, originZ, facing);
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

    public boolean isOperational() {
        return status != null && status.operational();
    }

    public double progress() {
        if (isOperational() && status != BuildingStatus.UPGRADING
                && status != BuildingStatus.UNDER_RENOVATION) {
            return 1.0D;
        }
        if (status == BuildingStatus.UPGRADING || status == BuildingStatus.UNDER_RENOVATION) {
            return upgradeTotal <= 0 ? 0.0D : Math.min(1.0D, upgradePlaced / (double) upgradeTotal);
        }
        return totalSteps <= 0 ? 0.0D : Math.min(1.0D, placedSteps / (double) totalSteps);
    }

    public boolean canUpgrade() {
        BuildingType type = type();
        return isOperational() && !historical && type != null && level < type.maxLevel();
    }

    public void recordHistory(long tick, String event, String detail) {
        history.add(new BuildingHistoryEntry(tick, event, detail == null ? "" : detail));
        if (history.size() > 64) {
            history.remove(0);
        }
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
        if (lanternNoticeStep >= 0) tag.putInt("lanternNoticeStep", lanternNoticeStep);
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
        if (workClaimCitizen != null) {
            tag.putUUID("workClaim", workClaimCitizen);
        }
        if (hasSiteChest) {
            tag.putBoolean("hasSiteChest", true);
            tag.putInt("siteChestX", siteChestX);
            tag.putInt("siteChestY", siteChestY);
            tag.putInt("siteChestZ", siteChestZ);
        }
        if (stationLock != null) {
            tag.putUUID("stationLock", stationLock);
            tag.putLong("stationLockUntil", stationLockUntil);
        }
        ListTag taskList = new ListTag();
        for (BuildTask task : buildTasks) {
            taskList.add(task.save());
        }
        tag.put("buildTasks", taskList);
        ramp.save(tag);
        if (!ringPosts.isEmpty()) {
            ListTag posts = new ListTag();
            for (BlockPos pos : ringPosts) {
                CompoundTag one = new CompoundTag();
                one.putInt("x", pos.getX());
                one.putInt("y", pos.getY());
                one.putInt("z", pos.getZ());
                posts.add(one);
            }
            tag.put("ringPosts", posts);
        }
        if (!taskOwner.isEmpty()) {
            ListTag claims = new ListTag();
            for (Map.Entry<String, UUID> entry : taskOwner.entrySet()) {
                CompoundTag one = new CompoundTag();
                one.putString("k", entry.getKey());
                one.putUUID("id", entry.getValue());
                one.putLong("until", taskUntil.getOrDefault(entry.getKey(), 0L));
                claims.add(one);
            }
            tag.put("taskClaims", claims);
        }
        if (districtId != null) {
            tag.putUUID("districtId", districtId);
        }
        tag.putString("builtEra", builtEra == null ? Era.PRIMITIVE.saveId() : builtEra.saveId());
        tag.putInt("blueprintVersion", blueprintVersion);
        if (usesHallOrder() && hallRecheckFrom < 0) tag.putInt("hallStepOrder", 2);
        tag.putString("customName", customName == null ? "" : customName);
        tag.putBoolean("historical", historical);
        if (relocateTypeId != null) {
            tag.putString("relocateType", relocateTypeId.toString());
            tag.putInt("relocateX", relocateOriginX);
            tag.putInt("relocateY", relocateOriginY);
            tag.putInt("relocateZ", relocateOriginZ);
            tag.putInt("relocateFacing", relocateFacing);
        }
        CompoundTag bufferTag = new CompoundTag();
        buffer.forEach(bufferTag::putInt);
        tag.put("buffer", bufferTag);
        CompoundTag paidTag = new CompoundTag();
        paidMaterials.forEach(paidTag::putInt);
        tag.put("paid", paidTag);
        ListTag historyList = new ListTag();
        for (BuildingHistoryEntry entry : history) {
            historyList.add(entry.save());
        }
        tag.put("history", historyList);
        return tag;
    }

    public static BuildingInstance load(CompoundTag tag) {
        ResourceLocation typeId = ResourceLocation.tryParse(tag.getString("type"));
        BuildingStatus status = BuildingStatus.fromSaved(tag.getString("status"));
        BuildingInstance building = new BuildingInstance(tag.getUUID("id"),
                typeId == null ? ResourceLocation.fromNamespaceAndPath("civitas", "house") : typeId,
                tag.getInt("x"), tag.getInt("y"), tag.getInt("z"), tag.getInt("facing"), status);
        building.ramp.load(tag, building.corePos());
        building.placedSteps = tag.getInt("placed");
        if (tag.contains("lanternNoticeStep")) building.lanternNoticeStep = tag.getInt("lanternNoticeStep");
        building.totalSteps = tag.getInt("total");
        building.workTicks = tag.getInt("work");
        building.createdTick = tag.getLong("created");
        building.level = Math.max(1, tag.getInt("level"));
        building.blueprintVersion = tag.contains("blueprintVersion") ? tag.getInt("blueprintVersion") : 1;
        BuildingType loadedType = building.type();
        if (loadedType != null) {
            building.level = Math.min(building.level, loadedType.maxLevel());
        }
        building.upgradeTarget = tag.getInt("upgradeTarget");
        building.upgradePlaced = tag.getInt("upgradePlaced");
        building.upgradeTotal = tag.getInt("upgradeTotal");
        building.containersReady = tag.getBoolean("containersReady");
        building.landPaid = tag.getBoolean("landPaid");
        building.ownerId = tag.contains("ownerId") ? tag.getUUID("ownerId") : null;
        building.workClaimCitizen = tag.contains("workClaim") ? tag.getUUID("workClaim") : null;
        building.hasSiteChest = tag.getBoolean("hasSiteChest");
        if (building.hasSiteChest) {
            building.siteChestX = tag.getInt("siteChestX");
            building.siteChestY = tag.getInt("siteChestY");
            building.siteChestZ = tag.getInt("siteChestZ");
        }
        if (tag.contains("stationLock")) {
            building.stationLock = tag.getUUID("stationLock");
            building.stationLockUntil = tag.getLong("stationLockUntil");
        }
        if (tag.contains("buildTasks")) {
            for (var element : tag.getList("buildTasks", 10)) {
                building.buildTasks.add(BuildTask.load((CompoundTag) element));
            }
        }
        if (tag.contains("ringPosts")) {
            for (var element : tag.getList("ringPosts", 10)) {
                CompoundTag one = (CompoundTag) element;
                building.ringPosts.add(new BlockPos(one.getInt("x"), one.getInt("y"), one.getInt("z")));
            }
        }
        if (tag.contains("taskClaims")) {
            for (var element : tag.getList("taskClaims", 10)) {
                CompoundTag one = (CompoundTag) element;
                building.taskOwner.put(one.getString("k"), one.getUUID("id"));
                building.taskUntil.put(one.getString("k"), one.getLong("until"));
            }
        }
        building.districtId = tag.contains("districtId") ? tag.getUUID("districtId") : null;
        building.builtEra = Era.parse(tag.getString("builtEra"));

        building.customName = tag.getString("customName");
        building.historical = tag.getBoolean("historical");
        if (tag.contains("relocateType")) {
            building.relocateTypeId = ResourceLocation.tryParse(tag.getString("relocateType"));
            building.relocateOriginX = tag.getInt("relocateX");
            building.relocateOriginY = tag.getInt("relocateY");
            building.relocateOriginZ = tag.getInt("relocateZ");
            building.relocateFacing = tag.getInt("relocateFacing");
        }
        CompoundTag bufferTag = tag.getCompound("buffer");
        for (String key : bufferTag.getAllKeys()) {
            building.buffer.put(key, bufferTag.getInt(key));
        }
        CompoundTag paidTag = tag.getCompound("paid");
        for (String key : paidTag.getAllKeys()) {
            building.paidMaterials.put(key, paidTag.getInt(key));
        }
        for (var element : tag.getList("history", 10)) {
            building.history.add(BuildingHistoryEntry.load((CompoundTag) element));
        }
        if (building.usesHallOrder() && !tag.contains("hallStepOrder") && loadedType != null
                && loadedType.blueprintVersion() == 27) {
            building.hallRecheckFrom = com.civitas.city.ConstructionManager.restoreHallOrder(
                    building, loadedType.buildSteps(building.level));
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
