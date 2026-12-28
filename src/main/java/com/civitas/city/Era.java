package com.civitas.city;

import java.util.Locale;

/** Medieval settlement tier (historic wire names); persisted as lowercase {@link #saveId()}. */
public enum Era {
    PRIMITIVE("I 级 · 朴素实用", 0),
    TRADITIONAL("II 级 · 成熟乡镇", 1),
    INDUSTRIAL("III 级 · 精工繁荣", 2),
    MODERN("IV 级 · 华丽高等级", 3);

    private final String display;
    private final int rank;

    Era(String display, int rank) {
        this.display = display;
        this.rank = rank;
    }

    public String display() {
        return display;
    }

    public int rank() {
        return rank;
    }

    public String saveId() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static Era parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return PRIMITIVE;
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        for (Era era : values()) {
            if (era.name().equals(normalized) || era.saveId().equalsIgnoreCase(raw.trim())) {
                return era;
            }
        }
        return PRIMITIVE;
    }
}