package com.civitas.ai.stress;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.StringJoiner;
import java.util.TreeMap;

/**
 * Measured result of one pure-logic stress tier.
 *
 * <p>The tick timings are wall-clock times of the in-memory simulation only.
 * They are intentionally <strong>not</strong> Minecraft MSPT/TPS and must not be
 * reported as such.</p>
 */
public record StressTierResult(
        int npcCount,
        int ticks,
        long seed,
        double averageTickMicros,
        double p95TickMicros,
        double maxTickMicros,
        double totalSimulationMillis,
        int navigationRequests,
        int pathComputations,
        double averageTaskWaitTicks,
        long maxTaskWaitTicks,
        int taskWaitSamples,
        long heapBeforeBytes,
        long heapAfterBytes,
        long heapPeakBytes,
        List<Integer> snapshotSizes,
        int mainLedgerMaximum,
        int mainLedgerCapacity,
        int buildLedgerMaximum,
        int buildLedgerCapacity,
        Map<String, Integer> workload,
        Map<String, Integer> materialTotals,
        List<String> invariants,
        int assertions) {

    public StressTierResult {
        if (snapshotSizes == null) {
            throw new IllegalArgumentException("snapshotSizes must not be null");
        }
        snapshotSizes = List.copyOf(snapshotSizes);
        workload = Map.copyOf(new TreeMap<>(Objects.requireNonNull(workload, "workload")));
        materialTotals = Map.copyOf(
                new TreeMap<>(Objects.requireNonNull(materialTotals, "materialTotals")));
        invariants = List.copyOf(Objects.requireNonNull(invariants, "invariants"));
    }

    public int snapshotFirst() {
        return snapshotSizes.isEmpty() ? 0 : snapshotSizes.get(0);
    }

    public int snapshotLast() {
        return snapshotSizes.isEmpty() ? 0 : snapshotSizes.get(snapshotSizes.size() - 1);
    }

    public int snapshotMinimum() {
        return snapshotSizes.stream().mapToInt(Integer::intValue).min().orElse(0);
    }

    public int snapshotMaximum() {
        return snapshotSizes.stream().mapToInt(Integer::intValue).max().orElse(0);
    }

    public double snapshotGrowthRatio() {
        int first = snapshotFirst();
        return first == 0 ? 0.0D : (double) snapshotLast() / (double) first;
    }

    /** Deterministic subset used by the fixed-seed reproducibility check. */
    public String deterministicSignature() {
        StringJoiner workloadText = new StringJoiner(",", "{", "}");
        for (Map.Entry<String, Integer> entry : new TreeMap<>(workload).entrySet()) {
            workloadText.add(entry.getKey() + "=" + entry.getValue());
        }
        StringJoiner materialText = new StringJoiner(",", "{", "}");
        for (Map.Entry<String, Integer> entry : new TreeMap<>(materialTotals).entrySet()) {
            materialText.add(entry.getKey() + "=" + entry.getValue());
        }
        return npcCount + "|" + ticks + "|" + seed
                + "|nav=" + navigationRequests + "/" + pathComputations
                + "|wait=" + String.format(java.util.Locale.ROOT, "%.3f", averageTaskWaitTicks)
                + "/" + maxTaskWaitTicks + "/" + taskWaitSamples
                + "|snap=" + snapshotSizes
                + "|work=" + workloadText
                + "|mat=" + materialText;
    }

    public void print() {
        System.out.printf("  pure-logic tick time (NOT Minecraft MSPT/TPS): avg=%.3f us, "
                        + "p95=%.3f us, max=%.3f us, wall=%.1f ms%n",
                averageTickMicros, p95TickMicros, maxTickMicros, totalSimulationMillis);
        System.out.printf("  navigation: requests=%d, pathComputations=%d%n",
                navigationRequests, pathComputations);
        System.out.printf("  task wait: avg=%.2f ticks, max=%d ticks, samples=%d%n",
                averageTaskWaitTicks, maxTaskWaitTicks, taskWaitSamples);
        System.out.printf("  heap: before=%.2f MiB, peak=%.2f MiB, after=%.2f MiB%n",
                heapBeforeBytes / 1048576.0D, heapPeakBytes / 1048576.0D,
                heapAfterBytes / 1048576.0D);
        System.out.printf("  persist snapshots: %s bytes (first=%d, last=%d, max=%d, "
                        + "growth=%.2fx)%n",
                snapshotSizes, snapshotFirst(), snapshotLast(), snapshotMaximum(),
                snapshotGrowthRatio());
        System.out.printf("  ledger rings: main=%d/%d, build=%d/%d%n",
                mainLedgerMaximum, mainLedgerCapacity,
                buildLedgerMaximum, buildLedgerCapacity);
        System.out.println("  workload: " + new TreeMap<>(workload));
        System.out.println("  material totals: " + new TreeMap<>(materialTotals));
        for (String invariant : invariants) {
            System.out.println("  [INVARIANT] " + invariant);
        }
    }
}
