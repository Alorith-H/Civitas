package com.civitas.ai.supply;

/** Supply task types migrated from V2 section 7.2. */
public enum SupplyTaskType {
    HAUL_ITEM,
    FETCH_MATERIAL,
    DEPOSIT_ITEM,
    GATHER_RESOURCE,
    CHOP_TREE,
    CRAFT_ITEM,
    SMELT_ITEM;

    public boolean isTransfer() {
        return this == HAUL_ITEM || this == FETCH_MATERIAL || this == DEPOSIT_ITEM;
    }

    public boolean isGathering() {
        return this == GATHER_RESOURCE || this == CHOP_TREE;
    }

    public boolean isCrafting() {
        return this == CRAFT_ITEM || this == SMELT_ITEM;
    }

    public boolean usesWorldResource() {
        return isGathering();
    }

    public boolean usesRecipe() {
        return isCrafting();
    }
}
