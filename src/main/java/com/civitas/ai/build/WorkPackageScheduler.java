package com.civitas.ai.build;

import com.civitas.ai.core.TargetKey;
import com.civitas.ai.core.WorkPackage;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Cuts a job into adjacent, phase-compatible work packages.
 *
 * <p>The default package size is 8. Tests may configure smaller packages, but
 * the production range is capped at 32. A package remains the claim and cursor
 * unit; every cell still carries its own operation, target lock and verify.</p>
 */
public final class WorkPackageScheduler {
    public static final int DEFAULT_PACKAGE_SIZE = 8;
    public static final int MAX_PACKAGE_SIZE = 32;

    private static final Comparator<TargetKey> CELL_ORDER =
            Comparator.comparingInt(TargetKey::y)
                    .thenComparingInt(TargetKey::x)
                    .thenComparingInt(TargetKey::z);

    private final int maxPackageSize;
    private final Map<String, Set<String>> scheduledByJob = new LinkedHashMap<>();
    private int packageSequence;

    public WorkPackageScheduler() {
        this(DEFAULT_PACKAGE_SIZE);
    }

    public WorkPackageScheduler(int maxPackageSize) {
        if (maxPackageSize < 1 || maxPackageSize > MAX_PACKAGE_SIZE) {
            throw new IllegalArgumentException("maxPackageSize must be between 1 and "
                    + MAX_PACKAGE_SIZE);
        }
        this.maxPackageSize = maxPackageSize;
    }

    public int maxPackageSize() {
        return maxPackageSize;
    }

    /**
     * Returns only newly cut packages. Repeated calls never assign a cell twice.
     */
    public synchronized List<WorkPackage> cut(ConstructionJob job) {
        Objects.requireNonNull(job, "job");
        Set<String> scheduled = scheduledByJob.computeIfAbsent(
                job.jobId(), ignored -> new LinkedHashSet<>());
        List<WorkPackage> packages = new ArrayList<>();

        for (String phase : job.phaseOrder()) {
            Map<TargetKey, BuildOperationSpec> pending = new LinkedHashMap<>();
            for (BuildOperationSpec operation : job.operations()) {
                if (operation.phase().equals(phase)
                        && !scheduled.contains(operation.operationId())) {
                    pending.put(operation.targetKey(), operation);
                }
            }
            if (pending.isEmpty()) {
                continue;
            }

            Set<TargetKey> remaining = new LinkedHashSet<>(pending.keySet());
            while (!remaining.isEmpty()) {
                TargetKey start = remaining.stream().min(CELL_ORDER).orElseThrow();
                LinkedHashSet<TargetKey> component = new LinkedHashSet<>();
                Deque<TargetKey> queue = new ArrayDeque<>();
                queue.add(start);
                remaining.remove(start);
                component.add(start);
                while (!queue.isEmpty()) {
                    TargetKey current = queue.removeFirst();
                    for (TargetKey neighbour : neighbours(current)) {
                        if (remaining.remove(neighbour)) {
                            component.add(neighbour);
                            queue.addLast(neighbour);
                        }
                    }
                }

                List<TargetKey> ordered = component.stream().sorted(CELL_ORDER).toList();
                List<TargetKey> remainingCells = new ArrayList<>(ordered);
                while (!remainingCells.isEmpty()) {
                    List<TargetKey> chunk = new ArrayList<>();
                    chunk.add(remainingCells.remove(0));
                    while (chunk.size() < maxPackageSize) {
                        TargetKey next = null;
                        for (TargetKey candidate : remainingCells) {
                            if (adjacentToChunk(candidate, chunk)) {
                                next = candidate;
                                break;
                            }
                        }
                        if (next == null) {
                            break;
                        }
                        chunk.add(next);
                        remainingCells.remove(next);
                    }
                    chunk.sort(CELL_ORDER);
                    String packageId = job.jobId() + ":wp:" + (++packageSequence);
                    WorkPackage workPackage = new WorkPackage(packageId, job.jobId(),
                            job.dimensionId(), phase, 0, Set.of(), job.schemaVersion(), 3);
                    for (TargetKey target : chunk) {
                        BuildOperationSpec spec = pending.get(target);
                        workPackage.addOperation(spec.toOperation(packageId, packageId, 3));
                        scheduled.add(spec.operationId());
                    }
                    packages.add(workPackage);
                }
            }
        }
        return List.copyOf(packages);
    }

    public synchronized int scheduledOperationCount(String jobId) {
        return scheduledByJob.getOrDefault(jobId, Set.of()).size();
    }

    private static boolean adjacentToChunk(TargetKey candidate, List<TargetKey> chunk) {
        for (TargetKey existing : chunk) {
            if (manhattan(existing, candidate) == 1) {
                return true;
            }
        }
        return false;
    }

    private static int manhattan(TargetKey left, TargetKey right) {
        if (!left.dimensionId().equals(right.dimensionId())) {
            return Integer.MAX_VALUE;
        }
        return Math.abs(left.x() - right.x())
                + Math.abs(left.y() - right.y())
                + Math.abs(left.z() - right.z());
    }

    private static List<TargetKey> neighbours(TargetKey key) {
        return List.of(
                new TargetKey(key.dimensionId(), key.x() + 1, key.y(), key.z()),
                new TargetKey(key.dimensionId(), key.x() - 1, key.y(), key.z()),
                new TargetKey(key.dimensionId(), key.x(), key.y(), key.z() + 1),
                new TargetKey(key.dimensionId(), key.x(), key.y(), key.z() - 1),
                new TargetKey(key.dimensionId(), key.x(), key.y() + 1, key.z()),
                new TargetKey(key.dimensionId(), key.x(), key.y() - 1, key.z()));
    }
}
