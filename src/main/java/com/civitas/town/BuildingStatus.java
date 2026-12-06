package com.civitas.town;

/**
 * Full building lifecycle. Legacy names ({@link #AWAITING_MATERIALS}, {@link #CONSTRUCTION},
 * {@link #UPGRADING}, {@link #COMPLETE}) remain for old saves and call sites; prefer the
 * plan names ({@link #PLANNED}, {@link #UNDER_CONSTRUCTION}, {@link #UNDER_RENOVATION},
 * {@link #ACTIVE}) in new code. {@link #fromSaved(String)} maps both.
 */
public enum BuildingStatus {
    PLANNED("已规划"),
    AWAITING_MATERIALS("等待材料"),
    UNDER_CONSTRUCTION("建设中"),
    CONSTRUCTION("建设中"),
    ACTIVE("运营中"),
    COMPLETE("已完工"),
    UPGRADE_PENDING("待升级"),
    UNDER_RENOVATION("改造中"),
    UPGRADING("升级中"),
    RELOCATION_PENDING("待迁移"),
    DEMOLITION_PENDING("待拆除"),
    ABANDONED("废弃"),
    HISTORICAL("历史保护"),
    DESTROYED("已摧毁");

    private final String display;

    BuildingStatus(String display) {
        this.display = display;
    }

    public String display() {
        return display;
    }

    /** Finished enough to provide beds/jobs/storage. */
    public boolean operational() {
        return this == ACTIVE || this == COMPLETE || this == HISTORICAL || this == UPGRADE_PENDING
                || this == RELOCATION_PENDING;
    }

    public boolean underWorks() {
        return this == PLANNED || this == AWAITING_MATERIALS || this == UNDER_CONSTRUCTION
                || this == CONSTRUCTION || this == UPGRADING || this == UNDER_RENOVATION
                || this == DEMOLITION_PENDING;
    }

    public static BuildingStatus fromSaved(String raw) {
        if (raw == null || raw.isBlank()) {
            return AWAITING_MATERIALS;
        }
        try {
            return BuildingStatus.valueOf(raw);
        } catch (IllegalArgumentException ex) {
            return AWAITING_MATERIALS;
        }
    }

    /** Normalize legacy synonyms to plan-facing names for UI/history. */
    public BuildingStatus canonical() {
        return switch (this) {
            case AWAITING_MATERIALS -> PLANNED;
            case CONSTRUCTION -> UNDER_CONSTRUCTION;
            case COMPLETE -> ACTIVE;
            case UPGRADING -> UNDER_RENOVATION;
            default -> this;
        };
    }
}
