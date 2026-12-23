package com.civitas.town;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.server.level.ServerLevel;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * R101 persisted town chronicle. Newest 100 entries are kept; stable event keys
 * survive cap eviction so reloads and retries cannot write the same event twice.
 */
public final class TownChronicle {
    public static final int CAP = 100;
    public static final int PAGE_SIZE = 5;
    public static final int MAX_KEYS = 512;

    private TownChronicle() {
    }

    public static boolean record(ServerLevel level, Town town, String type, String key, String text) {
        if (town == null || type == null || type.isBlank() || key == null || key.isBlank()) {
            return false;
        }
        long tick = level == null ? 0L : level.getGameTime();
        long day = level == null ? 0L : CitizenMigration.minecraftDay(level.getDayTime());
        boolean added = record(town, day, tick, type, key, text);
        if (added && level != null) {
            TownManager.markDirty(level);
        }
        return added;
    }

    public static boolean record(Town town, long day, long tick, String type, String key, String text) {
        if (town == null || key == null || key.isBlank()) {
            return false;
        }
        if (!town.chronicleKeys.add(key)) {
            return false;
        }
        while (town.chronicleKeys.size() > MAX_KEYS) {
            String oldest = town.chronicleKeys.iterator().next();
            town.chronicleKeys.remove(oldest);
        }
        town.chronicle.add(new Entry(day, tick, type == null ? "" : type, key, text == null ? "" : text));
        while (town.chronicle.size() > CAP) {
            town.chronicle.remove(0);
        }
        return true;
    }

    public static int pageCount(Town town) {
        int size = town == null ? 0 : town.chronicle.size();
        return Math.max(1, (size + PAGE_SIZE - 1) / PAGE_SIZE);
    }

    public static List<Entry> newestFirst(Town town) {
        List<Entry> list = new ArrayList<>();
        if (town == null) {
            return list;
        }
        for (int i = town.chronicle.size() - 1; i >= 0; i--) {
            list.add(town.chronicle.get(i));
        }
        return list;
    }

    public static List<Entry> page(Town town, int page) {
        List<Entry> newest = newestFirst(town);
        int pages = pageCount(town);
        int safe = Math.max(1, Math.min(page, pages));
        int from = (safe - 1) * PAGE_SIZE;
        int to = Math.min(newest.size(), from + PAGE_SIZE);
        if (from >= newest.size()) {
            return List.of();
        }
        return newest.subList(from, to);
    }

    public static List<Entry> latest(Town town, int count) {
        List<Entry> newest = newestFirst(town);
        if (newest.size() <= count) {
            return newest;
        }
        return newest.subList(0, count);
    }

    public static void save(Town town, CompoundTag tag) {
        ListTag entries = new ListTag();
        for (Entry entry : town.chronicle) {
            entries.add(entry.save());
        }
        tag.put("chronicle", entries);
        ListTag keys = new ListTag();
        for (String key : town.chronicleKeys) {
            CompoundTag one = new CompoundTag();
            one.putString("key", key);
            keys.add(one);
        }
        tag.put("chronicleKeys", keys);
    }

    public static void load(Town town, CompoundTag tag) {
        town.chronicle.clear();
        town.chronicleKeys.clear();
        if (tag.contains("chronicleKeys")) {
            for (var element : tag.getList("chronicleKeys", 10)) {
                String key = ((CompoundTag) element).getString("key");
                if (key != null && !key.isBlank()) {
                    town.chronicleKeys.add(key);
                }
            }
        }
        if (tag.contains("chronicle")) {
            for (var element : tag.getList("chronicle", 10)) {
                Entry entry = Entry.load((CompoundTag) element);
                town.chronicle.add(entry);
                if (entry.key != null && !entry.key.isBlank()) {
                    town.chronicleKeys.add(entry.key);
                }
            }
        }
        while (town.chronicle.size() > CAP) {
            town.chronicle.remove(0);
        }
    }

    public static final class Entry {
        public final long day;
        public final long tick;
        public final String type;
        public final String key;
        public final String text;

        public Entry(long day, long tick, String type, String key, String text) {
            this.day = day;
            this.tick = tick;
            this.type = type;
            this.key = key;
            this.text = text;
        }

        public CompoundTag save() {
            CompoundTag tag = new CompoundTag();
            tag.putLong("day", day);
            tag.putLong("tick", tick);
            tag.putString("type", type == null ? "" : type);
            tag.putString("key", key == null ? "" : key);
            tag.putString("text", text == null ? "" : text);
            return tag;
        }

        public static Entry load(CompoundTag tag) {
            return new Entry(tag.getLong("day"), tag.getLong("tick"),
                    tag.getString("type"), tag.getString("key"), tag.getString("text"));
        }

        public String line() {
            return "第" + day + "日 " + text;
        }
    }
}
