package com.civitas.ai.supply;

import com.civitas.ai.core.DependencyGraph;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Dependency graph for supply consumers. An edge {@code consumer -> dependency}
 * means the consumer needs that supply or prerequisite before it may run.
 *
 * <p>The graph supports shared dependencies and multi-consumer reference
 * counts. Cancelling one consumer returns only the dependencies whose reference
 * count reached zero; the pipeline decides whether an orphaned shared supply
 * task may be cancelled.</p>
 */
public final class SupplyDependencyManager {
    public record Dependency(String consumerTaskId, String dependencyTaskId,
                             String kind, String detail, long createdTick) {
        public Dependency {
            requireText(consumerTaskId, "consumerTaskId");
            requireText(dependencyTaskId, "dependencyTaskId");
            requireText(kind, "kind");
            detail = detail == null ? "" : detail;
            if (createdTick < 0L) {
                throw new IllegalArgumentException("createdTick must not be negative");
            }
        }
    }

    private final DependencyGraph graph = new DependencyGraph();
    private final Map<String, Dependency> records = new LinkedHashMap<>();

    public synchronized Dependency add(String consumerTaskId, String dependencyTaskId,
                                       String kind, String detail, long tick) {
        requireText(consumerTaskId, "consumerTaskId");
        requireText(dependencyTaskId, "dependencyTaskId");
        requireText(kind, "kind");
        if (consumerTaskId.equals(dependencyTaskId)) {
            throw new IllegalArgumentException("a task cannot depend on itself");
        }
        String key = key(consumerTaskId, dependencyTaskId);
        Dependency existing = records.get(key);
        if (existing != null) {
            return existing;
        }
        graph.addDependency(consumerTaskId, dependencyTaskId);
        Dependency dependency = new Dependency(consumerTaskId, dependencyTaskId,
                kind, detail, tick);
        records.put(key, dependency);
        return dependency;
    }

    public synchronized boolean remove(String consumerTaskId, String dependencyTaskId) {
        boolean removed = graph.removeDependency(consumerTaskId, dependencyTaskId);
        records.remove(key(consumerTaskId, dependencyTaskId));
        return removed;
    }

    /**
     * Removes all edges leaving a consumer and reports dependencies that no
     * longer have any consumer.
     */
    public synchronized List<String> removeConsumer(String consumerTaskId) {
        requireText(consumerTaskId, "consumerTaskId");
        List<String> outgoing = new ArrayList<>(graph.dependenciesOf(consumerTaskId));
        for (String dependencyTaskId : outgoing) {
            records.remove(key(consumerTaskId, dependencyTaskId));
        }
        return graph.removeConsumer(consumerTaskId).orphanedDependencies();
    }

    public synchronized Set<String> dependenciesOf(String consumerTaskId) {
        return graph.dependenciesOf(consumerTaskId);
    }

    public synchronized Set<String> consumersOf(String dependencyTaskId) {
        return graph.consumersOf(dependencyTaskId);
    }

    public synchronized int refCount(String dependencyTaskId) {
        return graph.refCount(dependencyTaskId);
    }

    public synchronized boolean isOrphan(String dependencyTaskId) {
        return graph.isOrphan(dependencyTaskId);
    }

    public synchronized List<Dependency> records() {
        return List.copyOf(records.values());
    }

    public synchronized List<Dependency> dependenciesWithKind(String kind) {
        List<Dependency> result = new ArrayList<>();
        for (Dependency dependency : records.values()) {
            if (dependency.kind().equals(kind)) {
                result.add(dependency);
            }
        }
        return List.copyOf(result);
    }

    public synchronized int edgeCount() {
        return records.size();
    }

    private static String key(String consumerTaskId, String dependencyTaskId) {
        return consumerTaskId + "->" + dependencyTaskId;
    }

    private static void requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
