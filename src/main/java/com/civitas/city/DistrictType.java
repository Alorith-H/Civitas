package com.civitas.city;

import java.util.Locale;

public enum DistrictType {
    OLD_TOWN("老城", 90, UpgradeMode.IN_PLACE.name()),
    RESIDENTIAL("居住区", 50, UpgradeMode.IN_PLACE.name()),
    INDUSTRIAL("工业区", 20, UpgradeMode.REBUILD.name()),
    COMMERCIAL("商业区", 40, UpgradeMode.IN_PLACE.name()),
    AGRICULTURAL("农业区", 30, UpgradeMode.REBUILD.name()),
    CIVIC("市政区", 80, UpgradeMode.IN_PLACE.name()),
    NEW_DEVELOPMENT("新区", 10, UpgradeMode.RELOCATE.name());

    private final String display;
    private final int defaultProtectionLevel;
    private final String defaultUpgradeMode;

    DistrictType(String display, int defaultProtectionLevel, String defaultUpgradeMode) {
        this.display = display;
        this.defaultProtectionLevel = defaultProtectionLevel;
        this.defaultUpgradeMode = defaultUpgradeMode;
    }

    public String display() {
        return display;
    }

    public int defaultProtectionLevel() {
        return defaultProtectionLevel;
    }

    public String defaultUpgradeModePreference() {
        return defaultUpgradeMode;
    }

    public UpgradeMode preferredMode() {
        try {
            return UpgradeMode.valueOf(defaultUpgradeMode.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return UpgradeMode.IN_PLACE;
        }
    }
}