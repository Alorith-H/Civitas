package com.civitas.ai.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Directed dependency graph where an edge {@code consumer -> dependency} means
 * the consumer needs the dependency before it may run.
 *
 * <p>Shared dependencies are represented by the consumer set, which is also the
 * reference count. Adding the same edge twice is idempotent. Removing a
 * consumer reports exactly which dependencies became orphaned so a caller can
 * cancel only tasks that no longer have any consumer.</p>
 */
public final class DependencyGraph {
    public static final int DEFAULT_MAX_DEPTH = 64;

    public record RemovalResult(int removedEdges, List<String> orphanedDependencies) {
        public RemovalResult {
            if (removedEdges < 0) {
                throw new IllegalArgumentException("removedEdges must not be negative");
            }
            orphanedDependencies = List.copyOf(orphanedDependencies);
        }

        public boolean hasOrphans() {
            return !orphanedDependencies.isEmpty();
        }
    }

    private final int maxDepth;
    private final Map<String, Set<String>> dependencies = new LinkedHashMap<>();
    private final Map<String, Set<String>> consumers = new LinkedHashMap<>();

    public DependencyGraph() {
        this(DEFAULT_MAX_DEPTH);
    }

    public DependencyGraph(int maxDepth) {
        if (maxDepth < 1) {
            throw new IllegalArgumentException("maxDepth must be positive");
        }
        this.maxDepth = maxDepth;
    }

    /**
     * Adds a dependency edge, rejecting self-dependencies, cycles, and chains
     * beyond the configured depth. The graph is unchanged when validation fails.
     *
     * @return true when a new edge was added, false for an already-present edge
     */
    public boolean addDependency(String consumerTaskId, String dependencyTaskId) {
        requireId(consumerTaskId, "consumerTaskId");
        requireId(dependencyTaskId, "dependencyTaskId");
        if (consumerTaskId.equals(dependencyTaskId)) {
            throw new IllegalArgumentException("a task cannot depend on itself: " + consumerTaskId);
        }
        Set<String> direct = dependencies.computeIfAbsent(consumerTaskId, key -> new LinkedHashSet<>());
        if (direct.contains(dependencyTaskId)) {
            return false;
        }

        List<String> path = findPath(dependencyTaskId, consumerTaskId, new LinkedHashSet<>());
        if (path != null) {
            List<String> cycle = new ArrayList<>();
            cycle.add(consumerTaskId);
            cycle.addAll(path);
            throw new DependencyCycleException(cycle);
        }

        direct.add(dependencyTaskId);
        consumers.computeIfAbsent(dependencyTaskId, key -> new LinkedHashSet<>())
                .add(consumerTaskId);
        int actualDepth = maxDepth();
        if (actualDepth > maxDepth) {
            direct.remove(dependencyTaskId);
            removeEmpty(dependencies, consumerTaskId);
            Set<String> reverse = consumers.get(dependencyTaskId);
            if (reverse != null) {
                reverse.remove(consumerTaskId);
                removeEmpty(consumers, dependencyTaskId);
            }
            throw new DependencyDepthException(maxDepth, actualDepth);
        }
        return true;
    }

    public boolean removeDependency(String consumerTaskId, String dependencyTaskId) {
        Set<String> direct = dependencies.get(consumerTaskId);
        if (direct == null || !direct.remove(dependencyTaskId)) {
            return false;
        }
        removeEmpty(dependencies, consumerTaskId);
        Set<String> reverse = consumers.get(dependencyTaskId);
        if (reverse != null) {
            reverse.remove(consumerTaskId);
            removeEmpty(consumers, dependencyTaskId);
        }
        return true;
    }

    /**
     * Removes every outgoing dependency of a cancelled consumer and reports the
     * dependencies whose reference count just reached zero.
     */
    public RemovalResult removeConsumer(String consumerTaskId) {
        requireId(consumerTaskId, "consumerTaskId");
        Set<String> direct = dependencies.remove(consumerTaskId);
        if (direct == null || direct.isEmpty()) {
            return new RemovalResult(0, List.of());
        }
        List<String> orphaned = new ArrayList<>();
        int removed = 0;
        for (String dependencyTaskId : direct) {
            Set<String> reverse = consumers.get(dependencyTaskId);
            if (reverse != null) {
                reverse.remove(consumerTaskId);
                removed++;
                if (reverse.isEmpty()) {
                    consumers.remove(dependencyTaskId);
                    orphaned.add(dependencyTaskId);
                }
            }
        }
        return new RemovalResult(removed, orphaned);
    }

    public Set<String> dependenciesOf(String taskId) {
        Set<String> direct = dependencies.get(taskId);
        return direct == null ? Set.of() : Collections.unmodifiableSet(new LinkedHashSet<>(direct));
    }

    public Set<String> consumersOf(String dependencyTaskId) {
        Set<String> reverse = consumers.get(dependencyTaskId);
        return reverse == null ? Set.of() : Collections.unmodifiableSet(new LinkedHashSet<>(reverse));
    }

    public int refCount(String dependencyTaskId) {
        Set<String> reverse = consumers.get(dependencyTaskId);
        return reverse == null ? 0 : reverse.size();
    }

    public boolean isOrphan(String dependencyTaskId) {
        return refCount(dependencyTaskId) == 0;
    }

    public int maxDepth() {
        Map<String, Integer> memo = new HashMap<>();
        int max = 0;
        for (String node : dependencies.keySet()) {
            max = Math.max(max, depth(node, memo, new LinkedHashSet<>()));
        }
        return max;
    }

    private int depth(String node, Map<String, Integer> memo, Set<String> visiting) {
        if (!visiting.add(node)) {
            return Integer.MAX_VALUE / 2; // defensive; addDependency prevents cycles
        }
        Integer cached = memo.get(node);
        if (cached != null) {
            visiting.remove(node);
            return cached;
        }
        int best = 0;
        for (String dependency : dependencies.getOrDefault(node, Set.of())) {
            best = Math.max(best, 1 + depth(dependency, memo, visiting));
        }
        visiting.remove(node);
        memo.put(node, best);
        return best;
    }

    private List<String> findPath(String start, String target, Set<String> visiting) {
        if (start.equals(target)) {
            List<String> path = new ArrayList<>();
            path.add(start);
            return path;
        }
        if (!visiting.add(start)) {
            return null;
        }
        for (String next : dependencies.getOrDefault(start, Set.of())) {
            List<String> suffix = findPath(next, target, visiting);
            if (suffix != null) {
                visiting.remove(start);
                List<String> path = new ArrayList<>();
                path.add(start);
                path.addAll(suffix);
                return path;
            }
        }
        visiting.remove(start);
        return null;
    }

    private static void removeEmpty(Map<String, Set<String>> map, String key) {
        Set<String> value = map.get(key);
        if (value != null && value.isEmpty()) {
            map.remove(key);
        }
    }

    private static void requireId(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
