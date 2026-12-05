package com.civitas.town;

public enum BuildingStatus {
    AWAITING_MATERIALS("等待材料"),
    CONSTRUCTION("建设中"),
    UPGRADING("升级中"),
    COMPLETE("已完工");

    private final String display;

    BuildingStatus(String display) {
        this.display = display;
    }

    public String display() {
        return display;
    }
}
