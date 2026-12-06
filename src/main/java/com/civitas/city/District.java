package com.civitas.city;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

public final class District {
    public UUID id;
    public DistrictType type;
    public String name;
    public BlockPos center;
    public int radius;
    public int protectionLevel;
    public boolean allowDemolition;
    public boolean preferInPlace;
    public Era stylePreference;
    public final LinkedHashSet<String> allowedCategories = new LinkedHashSet<>();

    public District(UUID id, DistrictType type, String name, BlockPos center, int radius) {
        this.id = id;
        this.type = type;
        this.name = name;
        this.center = center;
        this.radius = radius;
        this.protectionLevel = type.defaultProtectionLevel();
        this.allowDemolition = type.defaultProtectionLevel() < 70;
        this.preferInPlace = type.preferredMode() == UpgradeMode.IN_PLACE;
        this.stylePreference = Era.PRIMITIVE;
    }

    public boolean contains(int x, int z) {
        if (center == null) {
            return false;
        }
        int dx = x - center.getX();
        int dz = z - center.getZ();
        return dx * dx + dz * dz <= (long) radius * radius;
    }

    public CompoundTag save() {
        CompoundTag tag = new CompoundTag();
        tag.putUUID("id", id);
        tag.putString("type", type.name());
        tag.putString("name", name);
        tag.putInt("centerX", center.getX());
        tag.putInt("centerY", center.getY());
        tag.putInt("centerZ", center.getZ());
        tag.putInt("radius", radius);
        tag.putInt("protection", protectionLevel);
        tag.putBoolean("demolition", allowDemolition);
        tag.putBoolean("preferInPlace", preferInPlace);
        tag.putString("style", stylePreference.saveId());
        ListTag categories = new ListTag();
        for (String category : allowedCategories) {
            categories.add(StringTag.valueOf(category));
        }
        tag.put("categories", categories);
        return tag;
    }

    public static District load(CompoundTag tag) {
        DistrictType type;
        try {
            type = DistrictType.valueOf(tag.getString("type"));
        } catch (IllegalArgumentException ex) {
            type = DistrictType.RESIDENTIAL;
        }
        BlockPos center = new BlockPos(tag.getInt("centerX"), tag.getInt("centerY"), tag.getInt("centerZ"));
        District district = new District(tag.getUUID("id"), type,
                tag.getString("name"), center, tag.getInt("radius"));
        district.protectionLevel = tag.getInt("protection");
        district.allowDemolition = tag.getBoolean("demolition");
        district.preferInPlace = tag.getBoolean("preferInPlace");
        district.stylePreference = Era.parse(tag.getString("style"));
        for (var element : tag.getList("categories", 8)) {
            district.allowedCategories.add(element.getAsString());
        }
        return district;
    }

    public static void seedDefaultCategories(District district) {
        Set<String> defaults = switch (district.type) {
            case CIVIC -> Set.of("civic", "construction", "logistics");
            case RESIDENTIAL -> Set.of("housing", "lodging");
            case INDUSTRIAL -> Set.of("production", "logistics", "industrial", "transport");
            case COMMERCIAL -> Set.of("commercial", "lodging");
            case AGRICULTURAL -> Set.of("production", "food", "logistics");
            case OLD_TOWN -> Set.of("civic", "housing", "commercial", "lodging");
            case NEW_DEVELOPMENT -> Set.of("housing", "commercial", "construction", "civic", "logistics");
        };
        district.allowedCategories.addAll(defaults);
    }
}