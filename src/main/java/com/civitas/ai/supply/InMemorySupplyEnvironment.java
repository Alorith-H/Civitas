package com.civitas.ai.supply;

import java.util.LinkedHashSet;
import java.util.Set;

/** Test/prototype workstation and tool inventory. */
public final class InMemorySupplyEnvironment implements SupplyEnvironment {
    private final Set<String> stations = new LinkedHashSet<>();
    private final Set<String> tools = new LinkedHashSet<>();

    public synchronized InMemorySupplyEnvironment addStation(String stationId) {
        requireText(stationId, "stationId");
        stations.add(stationId);
        return this;
    }

    public synchronized InMemorySupplyEnvironment removeStation(String stationId) {
        stations.remove(stationId);
        return this;
    }

    public synchronized InMemorySupplyEnvironment addTool(String toolId) {
        requireText(toolId, "toolId");
        tools.add(toolId);
        return this;
    }

    public synchronized InMemorySupplyEnvironment removeTool(String toolId) {
        tools.remove(toolId);
        return this;
    }

    @Override
    public synchronized boolean hasStation(String stationId) {
        return stationId != null && stations.contains(stationId);
    }

    @Override
    public synchronized boolean hasTool(String toolId) {
        return toolId != null && tools.contains(toolId);
    }

    public synchronized Set<String> stations() {
        return Set.copyOf(stations);
    }

    public synchronized Set<String> tools() {
        return Set.copyOf(tools);
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
