package com.civitas.ai.mc;

/**
 * NBT slots reserved for the later real-world modules.
 *
 * <p>Module 1 is the bridge itself and has no slot. Indexes 2 through 6 match
 * the integration plan: navigation, settlement, supply, construction, need.</p>
 */
public enum AiModuleSlot {
    NAV(2, "nav", "寻路与攀爬"),
    SETTLE(3, "settle", "容器与事务落盘"),
    SUPPLY(4, "supply", "供应链"),
    BUILD(5, "build", "施工协议"),
    NEED(6, "need", "需求活动栈");

    private final int index;
    private final String id;
    private final String displayName;

    AiModuleSlot(int index, String id, String displayName) {
        this.index = index;
        this.id = id;
        this.displayName = displayName;
    }

    public int index() {
        return index;
    }

    public String id() {
        return id;
    }

    public String displayName() {
        return displayName;
    }

    public static AiModuleSlot byIndex(int index) {
        for (AiModuleSlot slot : values()) {
            if (slot.index == index) {
                return slot;
            }
        }
        return null;
    }

    public static AiModuleSlot byId(String id) {
        if (id == null) {
            return null;
        }
        for (AiModuleSlot slot : values()) {
            if (slot.id.equals(id)) {
                return slot;
            }
        }
        return null;
    }
}
