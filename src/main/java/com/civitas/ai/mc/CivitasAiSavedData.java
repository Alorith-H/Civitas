package com.civitas.ai.mc;

import com.civitas.Civitas;
import com.civitas.ai.core.ControlMode;
import com.civitas.ai.core.VersionedDocument;
import com.civitas.ai.supply.ControlRouter;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.datafix.DataFixTypes;
import net.minecraft.world.level.saveddata.SavedData;

/**
 * Overworld {@link SavedData} for the AI bridge.
 *
 * <p>The file is {@code civitas_ai}. It stores the NEW-only control mode,
 * one mode per town UUID, the pure-logic {@code PersistStore} snapshot text,
 * and an empty compound for each of modules 2–6. A damaged file never throws
 * out of {@link #load}; unreadable mode entries are normalized to NEW, other
 * unreadable pieces fall back to empty, and {@link #recovered()} becomes
 * true.</p>
 */
public final class CivitasAiSavedData extends SavedData {
    public static final String DATA_NAME = "civitas_ai";
    public static final int SCHEMA = 1;
    static final String SNAPSHOT_FORMAT = "FORMAT|settle-snapshot-v1\n";
    private static final int MAX_AUDIT = 128;

    private static final SavedData.Factory<CivitasAiSavedData> FACTORY = new SavedData.Factory<>(
            CivitasAiSavedData::new, CivitasAiSavedData::load, DataFixTypes.SAVED_DATA_MAP_DATA);

    private int revision;
    private boolean recovered;
    private final ControlMode defaultMode = ControlMode.NEW;
    private final Map<UUID, ControlMode> townModes = new LinkedHashMap<>();
    private final Map<UUID, String> dimensions = new LinkedHashMap<>();
    private final Map<String, ControlMode> citizens = new LinkedHashMap<>();
    private final Map<String, ControlMode> targets = new LinkedHashMap<>();
    private final List<ControlRouter.SwitchRecord> audit = new ArrayList<>();
    private final Map<AiModuleSlot, CompoundTag> slots = new LinkedHashMap<>();
    private String persistSnapshot = "";
    private long lastSaveTick = -1L;
    private String lastSaveReason = "";

    public CivitasAiSavedData() {
        for (AiModuleSlot slot : AiModuleSlot.values()) {
            slots.put(slot, new CompoundTag());
        }
    }

    /**
     * Compatibility constructor. NEW-only save data ignores any old requested
     * default and records that the caller supplied a retired mode.
     */
    public CivitasAiSavedData(ControlMode initialDefault) {
        this();
        if (Objects.requireNonNull(initialDefault, "initialDefault") != ControlMode.NEW) {
            recovered = true;
        }
    }

    public static CivitasAiSavedData getOrCreate(MinecraftServer server) {
        return getOrCreate(server, ControlMode.NEW);
    }

    public static CivitasAiSavedData getOrCreate(MinecraftServer server, ControlMode defaultIfAbsent) {
        Objects.requireNonNull(defaultIfAbsent, "defaultIfAbsent");
        SavedData.Factory<CivitasAiSavedData> factory = new SavedData.Factory<>(
                CivitasAiSavedData::new, CivitasAiSavedData::load, DataFixTypes.SAVED_DATA_MAP_DATA);
        return server.overworld().getDataStorage().computeIfAbsent(factory, DATA_NAME);
    }

    public static CivitasAiSavedData getIfPresent(MinecraftServer server) {
        return server.overworld().getDataStorage().get(FACTORY, DATA_NAME);
    }

    public static CivitasAiSavedData load(CompoundTag tag, HolderLookup.Provider provider) {
        CivitasAiSavedData data = new CivitasAiSavedData();
        if (tag == null) {
            data.recovered = true;
            return data;
        }
        try {
            data.read(tag);
        } catch (RuntimeException failure) {
            Civitas.LOGGER.warn("Civitas AI save was unreadable; falling back to NEW defaults", failure);
            CivitasAiSavedData fresh = new CivitasAiSavedData();
            fresh.recovered = true;
            return fresh;
        }
        if (data.recovered) {
            Civitas.LOGGER.warn("Civitas AI save had damaged or retired mode entries; normalized to NEW");
        }
        return data;
    }

    public boolean recovered() {
        return recovered;
    }

    public int revision() {
        return revision;
    }

    /** NEW-only storage: the default can never be LEGACY or SHADOW. */
    public ControlMode defaultMode() {
        return defaultMode;
    }

    public boolean hasTown(UUID townId) {
        return townId != null && townModes.containsKey(townId);
    }

    public ControlMode townMode(UUID townId) {
        if (townId == null) {
            return defaultMode;
        }
        return townModes.getOrDefault(townId, defaultMode);
    }

    public String townDimension(UUID townId) {
        if (townId == null) {
            return "";
        }
        return dimensions.getOrDefault(townId, "");
    }

    public List<TownControl> towns() {
        List<TownControl> list = new ArrayList<>();
        for (Map.Entry<UUID, ControlMode> entry : townModes.entrySet()) {
            list.add(new TownControl(entry.getKey(), entry.getValue(),
                    dimensions.getOrDefault(entry.getKey(), "")));
        }
        return List.copyOf(list);
    }

    public ControlRouter.State routerState() {
        Map<String, ControlMode> townIds = new LinkedHashMap<>();
        for (UUID id : townModes.keySet()) {
            townIds.put(id.toString(), ControlMode.NEW);
        }
        return new ControlRouter.State(defaultMode, townIds,
                newOnlyModes(citizens), newOnlyModes(targets), audit);
    }

    /**
     * Replaces the pure-logic switch maps from a router snapshot. Town
     * dimensions already stored for surviving ids are kept.
     */
    public void replaceControlState(ControlRouter.State state) {
        if (state == null) {
            throw new IllegalArgumentException("state must not be null");
        }
        boolean retired = state.defaultMode() != ControlMode.NEW
                || state.towns().values().stream().anyMatch(mode -> mode != ControlMode.NEW)
                || state.citizens().values().stream().anyMatch(mode -> mode != ControlMode.NEW)
                || state.targets().values().stream().anyMatch(mode -> mode != ControlMode.NEW);
        if (retired) {
            recovered = true;
        }
        townModes.clear();
        for (String rawId : state.towns().keySet()) {
            try {
                townModes.put(UUID.fromString(rawId), ControlMode.NEW);
            } catch (IllegalArgumentException failure) {
                recovered = true;
            }
        }
        dimensions.keySet().retainAll(townModes.keySet());
        citizens.clear();
        for (String id : state.citizens().keySet()) {
            if (id != null && !id.isBlank()) {
                citizens.put(id, ControlMode.NEW);
            }
        }
        targets.clear();
        for (String id : state.targets().keySet()) {
            if (id != null && !id.isBlank()) {
                targets.put(id, ControlMode.NEW);
            }
        }
        audit.clear();
        audit.addAll(state.audit());
        trimAudit();
        touchControl();
    }

    public void recordTownMode(UUID townId, String dimensionId, ControlMode mode,
                               String actor, long tick, String reason) {
        if (townId == null || mode == null) {
            throw new IllegalArgumentException("town and mode are required");
        }
        if (mode != ControlMode.NEW) {
            throw new IllegalArgumentException("only NEW control mode is supported");
        }
        ControlMode from = townMode(townId);
        townModes.put(townId, mode);
        if (dimensionId != null && !dimensionId.isBlank()) {
            dimensions.put(townId, dimensionId);
        }
        if (from != mode) {
            audit.add(new ControlRouter.SwitchRecord(
                    ControlRouter.Scope.TOWN, townId.toString(), from, mode, actor, tick, reason));
            trimAudit();
        }
        touchControl();
    }

    public String persistSnapshot() {
        return persistSnapshot;
    }

    public int persistSnapshotBytes() {
        return persistSnapshot.getBytes(StandardCharsets.UTF_8).length;
    }

    /**
     * Stores a {@code PersistStore} snapshot. Blank clears it. Anything that is
     * not a current versioned {@code settle-snapshot-v1} document is refused
     * and the previous value stays.
     */
    public boolean setPersistSnapshot(String snapshot) {
        String next = snapshot == null ? "" : snapshot;
        if (next.equals(persistSnapshot)) {
            return true;
        }
        if (!next.isEmpty() && !acceptableSnapshot(next)) {
            return false;
        }
        persistSnapshot = next;
        touchPayload();
        return true;
    }

    public CompoundTag moduleSlot(AiModuleSlot slot) {
        CompoundTag stored = slots.get(slot);
        return stored == null ? new CompoundTag() : stored.copy();
    }

    public void putModuleSlot(AiModuleSlot slot, CompoundTag tag) {
        if (slot == null) {
            throw new IllegalArgumentException("slot must not be null");
        }
        slots.put(slot, tag == null ? new CompoundTag() : tag.copy());
        touchPayload();
    }

    public long lastSaveTick() {
        return lastSaveTick;
    }

    public String lastSaveReason() {
        return lastSaveReason;
    }

    public void noteSave(long tick, String reason) {
        lastSaveTick = Math.max(0L, tick);
        lastSaveReason = reason == null || reason.isBlank() ? "save" : reason;
        touchPayload();
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider provider) {
        tag.putInt("schema", SCHEMA);
        tag.putString("defaultMode", defaultMode.name());
        ListTag towns = new ListTag();
        for (Map.Entry<UUID, ControlMode> entry : townModes.entrySet()) {
            CompoundTag town = new CompoundTag();
            town.putUUID("id", entry.getKey());
            town.putString("mode", entry.getValue().name());
            town.putString("dimension", dimensions.getOrDefault(entry.getKey(), ""));
            towns.add(town);
        }
        tag.put("towns", towns);
        tag.put("citizens", writeModes(citizens));
        tag.put("targets", writeModes(targets));
        ListTag auditList = new ListTag();
        for (ControlRouter.SwitchRecord record : audit) {
            CompoundTag row = new CompoundTag();
            row.putString("scope", record.scope().name());
            row.putString("ownerId", record.ownerId());
            row.putString("from", record.from().name());
            row.putString("to", record.to().name());
            row.putString("actor", record.actor());
            row.putLong("tick", record.tick());
            row.putString("reason", record.reason());
            auditList.add(row);
        }
        tag.put("audit", auditList);
        tag.putByteArray("snapshot", persistSnapshot.getBytes(StandardCharsets.UTF_8));
        CompoundTag slotTag = new CompoundTag();
        for (AiModuleSlot slot : AiModuleSlot.values()) {
            CompoundTag stored = slots.get(slot);
            slotTag.put(slot.id(), stored == null ? new CompoundTag() : stored.copy());
        }
        tag.put("slots", slotTag);
        tag.putLong("lastSaveTick", lastSaveTick);
        tag.putString("lastSaveReason", lastSaveReason);
        return tag;
    }

    private void read(CompoundTag tag) {
        if (tag.contains("schema") && tag.getInt("schema") != SCHEMA) {
            recovered = true;
        }
        if (tag.contains("defaultMode")) {
            parseMode(tag.getString("defaultMode"), true);
        }
        readTowns(tag);
        readModeMap(tag, "citizens", citizens);
        readModeMap(tag, "targets", targets);
        readAudit(tag);
        readSnapshot(tag);
        readSlots(tag);
        if (tag.contains("lastSaveTick", Tag.TAG_LONG) || tag.contains("lastSaveTick", Tag.TAG_INT)) {
            lastSaveTick = tag.getLong("lastSaveTick");
        }
        if (tag.contains("lastSaveReason", Tag.TAG_STRING)) {
            lastSaveReason = tag.getString("lastSaveReason");
        }
    }

    private void readTowns(CompoundTag tag) {
        if (!tag.contains("towns")) {
            return;
        }
        if (tag.getTagType("towns") != Tag.TAG_LIST) {
            recovered = true;
            return;
        }
        ListTag list = tag.getList("towns", Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            CompoundTag entry = list.getCompound(i);
            if (!entry.hasUUID("id")) {
                recovered = true;
                continue;
            }
            UUID id;
            try {
                id = entry.getUUID("id");
            } catch (RuntimeException failure) {
                recovered = true;
                continue;
            }
            ControlMode mode = parseMode(entry.getString("mode"), true);
            townModes.put(id, mode);
            String dimension = entry.getString("dimension");
            if (dimension != null && !dimension.isBlank()) {
                dimensions.put(id, dimension);
            }
        }
    }

    private void readModeMap(CompoundTag tag, String key, Map<String, ControlMode> into) {
        if (!tag.contains(key)) {
            return;
        }
        if (tag.getTagType(key) != Tag.TAG_LIST) {
            recovered = true;
            return;
        }
        ListTag list = tag.getList(key, Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            CompoundTag entry = list.getCompound(i);
            String id = entry.getString("id");
            if (id == null || id.isBlank()) {
                recovered = true;
                continue;
            }
            into.put(id, parseMode(entry.getString("mode"), true));
        }
    }

    private void readAudit(CompoundTag tag) {
        if (!tag.contains("audit")) {
            return;
        }
        if (tag.getTagType("audit") != Tag.TAG_LIST) {
            recovered = true;
            return;
        }
        ListTag list = tag.getList("audit", Tag.TAG_COMPOUND);
        if (list.size() > MAX_AUDIT) {
            recovered = true;
        }
        int start = Math.max(0, list.size() - MAX_AUDIT);
        for (int i = start; i < list.size(); i++) {
            CompoundTag entry = list.getCompound(i);
            try {
                ControlRouter.Scope scope = ControlRouter.Scope.valueOf(entry.getString("scope"));
                ControlMode from = ControlMode.valueOf(entry.getString("from"));
                ControlMode to = ControlMode.valueOf(entry.getString("to"));
                audit.add(new ControlRouter.SwitchRecord(
                        scope,
                        entry.getString("ownerId"),
                        from,
                        to,
                        entry.getString("actor"),
                        entry.getLong("tick"),
                        entry.getString("reason")));
            } catch (RuntimeException failure) {
                recovered = true;
            }
        }
    }

    private void readSnapshot(CompoundTag tag) {
        if (!tag.contains("snapshot")) {
            return;
        }
        if (tag.getTagType("snapshot") != Tag.TAG_BYTE_ARRAY) {
            recovered = true;
            persistSnapshot = "";
            return;
        }
        String text = decodeUtf8(tag.getByteArray("snapshot"));
        if (text == null) {
            recovered = true;
            persistSnapshot = "";
            return;
        }
        if (text.isEmpty()) {
            persistSnapshot = "";
            return;
        }
        if (!acceptableSnapshot(text)) {
            recovered = true;
            persistSnapshot = "";
            return;
        }
        persistSnapshot = text;
    }

    private void readSlots(CompoundTag tag) {
        if (!tag.contains("slots")) {
            return;
        }
        if (tag.getTagType("slots") != Tag.TAG_COMPOUND) {
            recovered = true;
            return;
        }
        CompoundTag stored = tag.getCompound("slots");
        for (AiModuleSlot slot : AiModuleSlot.values()) {
            if (!stored.contains(slot.id())) {
                slots.put(slot, new CompoundTag());
                continue;
            }
            if (stored.getTagType(slot.id()) != Tag.TAG_COMPOUND) {
                recovered = true;
                slots.put(slot, new CompoundTag());
                continue;
            }
            slots.put(slot, stored.getCompound(slot.id()).copy());
        }
    }

    private ControlMode parseMode(String raw, boolean rememberDamage) {
        if (raw != null && ControlMode.NEW.name().equals(raw.trim())) {
            return ControlMode.NEW;
        }
        if (rememberDamage) {
            recovered = true;
        }
        return ControlMode.NEW;
    }

    private static Map<String, ControlMode> newOnlyModes(Map<String, ControlMode> modes) {
        Map<String, ControlMode> normalized = new LinkedHashMap<>();
        for (String id : modes.keySet()) {
            if (id != null && !id.isBlank()) {
                normalized.put(id, ControlMode.NEW);
            }
        }
        return normalized;
    }

    private static ListTag writeModes(Map<String, ControlMode> modes) {
        ListTag list = new ListTag();
        for (Map.Entry<String, ControlMode> entry : modes.entrySet()) {
            CompoundTag row = new CompoundTag();
            row.putString("id", entry.getKey());
            row.putString("mode", entry.getValue().name());
            list.add(row);
        }
        return list;
    }

    private void trimAudit() {
        if (audit.size() > MAX_AUDIT) {
            audit.subList(0, audit.size() - MAX_AUDIT).clear();
        }
    }

    private void touchControl() {
        revision++;
        setDirty();
    }

    private void touchPayload() {
        setDirty();
    }

    static boolean acceptableSnapshot(String text) {
        try {
            VersionedDocument document = VersionedDocument.read(text);
            return document.payload().startsWith(SNAPSHOT_FORMAT);
        } catch (RuntimeException failure) {
            return false;
        }
    }

    private static String decodeUtf8(byte[] raw) {
        try {
            CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT);
            return decoder.decode(ByteBuffer.wrap(raw)).toString();
        } catch (CharacterCodingException failure) {
            return null;
        }
    }

    public record TownControl(UUID id, ControlMode mode, String dimensionId) {
    }
}
