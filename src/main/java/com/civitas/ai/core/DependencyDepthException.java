package com.civitas.ai.core;

/** Raised when a dependency chain would exceed the configured depth budget. */
public class DependencyDepthException extends IllegalStateException {
    private final int maxDepth;
    private final int actualDepth;

    public DependencyDepthException(int maxDepth, int actualDepth) {
        super("dependency depth " + actualDepth + " exceeds limit " + maxDepth);
        this.maxDepth = maxDepth;
        this.actualDepth = actualDepth;
    }

    public int maxDepth() {
        return maxDepth;
    }

    public int actualDepth() {
        return actualDepth;
    }
}
