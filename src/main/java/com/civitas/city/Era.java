package com.civitas.city;

import java.util.Locale;

/** Settlement development era; persisted as lowercase {@link #saveId()}. */
public enum Era {
    PRIMITIVE("原始时代", 0),
    TRADITIONAL("传统时代", 1),
    INDUSTRIAL("工业时代", 2),
    MODERN("现代时代", 3);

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