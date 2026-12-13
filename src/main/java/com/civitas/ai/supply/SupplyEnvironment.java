package com.civitas.ai.supply;

/** Pure environment probe for workstations and tools. */
public interface SupplyEnvironment {
    boolean hasStation(String stationId);

    boolean hasTool(String toolId);
}
