package com.civitas.ai.core;

import java.util.List;

/** Raised before adding an edge that would make the dependency graph cyclic. */
public class DependencyCycleException extends IllegalStateException {
    private final List<String> cyclePath;

    public DependencyCycleException(List<String> cyclePath) {
        super("dependency cycle: " + String.join(" -> ", cyclePath));
        this.cyclePath = List.copyOf(cyclePath);
    }

    public List<String> cyclePath() {
        return cyclePath;
    }
}
