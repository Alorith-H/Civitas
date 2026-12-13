package com.civitas.ai.stress;

import java.util.Locale;

/**
 * Entry point for the step-8 pure-logic multi-NPC stress baseline.
 *
 * <p>This is an in-memory simulation only. The printed per-tick numbers are
 * wall-clock timings of JDK code, not Minecraft MSPT/TPS. No client, server,
 * real world, real entity, real container or real save file is touched.</p>
 */
public final class StressTests {
    private static int checks;
    private static int passedGroups;
    private static int failedGroups;

    private StressTests() {
    }

    public static void main(String[] args) {
        System.out.println("Civitas pure-logic multi-NPC long-run stress baseline (step 8)");
        System.out.println("NOT Minecraft MSPT/TPS: every timing below is in-memory JDK simulation only.");
        System.out.printf("JVM: %s %s, processors=%d, maxHeap=%.1f MiB%n",
                System.getProperty("java.vm.name"),
                System.getProperty("java.version"),
                Runtime.getRuntime().availableProcessors(),
                Runtime.getRuntime().maxMemory() / 1048576.0D);
        System.out.println();

        StressTierResult ten = runTier("1. 10 NPC long-run stress baseline",
                new StressConfig(10, 40_000, 0x5EED_0010L));
        StressTierResult fifty = runTier("2. 50 NPC long-run stress baseline",
                new StressConfig(50, 30_000, 0x5EED_0032L));
        StressTierResult hundred = runTier("3. 100 NPC long-run stress baseline",
                new StressConfig(100, 24_000, 0x5EED_0064L));

        run("4. fixed random seed reproduces the same deterministic result",
                () -> reproducibility(ten, fifty, hundred));

        printBaselineTable(ten, fifty, hundred);
        System.out.printf("RESULT: %d groups passed, %d failed, %d assertions%n",
                passedGroups, failedGroups, checks);
        if (failedGroups > 0) {
            System.exit(1);
        }
    }

    private static StressTierResult runTier(String name, StressConfig config) {
        final StressTierResult[] holder = new StressTierResult[1];
        run(name, () -> {
            System.out.println("=== " + name + " ===");
            System.out.println("  config: " + config.label());
            long started = System.nanoTime();
            StressTierResult result = StressSimulation.run(config);
            long wallMillis = (System.nanoTime() - started) / 1_000_000L;
            holder[0] = result;
            checks += result.assertions();
            System.out.printf(Locale.ROOT, "  tier wall time including setup/scenarios: %d ms%n",
                    wallMillis);
            result.print();
            System.out.println();
        });
        if (holder[0] == null) {
            throw new IllegalStateException("tier did not produce a result: " + name);
        }
        return holder[0];
    }

    private static void reproducibility(StressTierResult ten, StressTierResult fifty,
                                        StressTierResult hundred) {
        StressConfig config = new StressConfig(10, 2_000, 0x5EED_0F11L);
        StressTierResult first = StressSimulation.run(config);
        StressTierResult second = StressSimulation.run(config);
        checks += first.assertions() + second.assertions();
        check(first.deterministicSignature().equals(second.deterministicSignature()),
                "same fixed seed produced the same deterministic signature");
        check(first.navigationRequests() == second.navigationRequests(),
                "same fixed seed produced the same navigation request count");
        check(first.workload().equals(second.workload()),
                "same fixed seed produced the same workload counters");
        check(ten.seed() != fifty.seed() && fifty.seed() != hundred.seed(),
                "the three tiers use explicitly different seeds");

        StressTierResult repeatedHundred = StressSimulation.run(
                new StressConfig(100, 24_000, 0x5EED_0064L));
        checks += repeatedHundred.assertions();
        check(repeatedHundred.deterministicSignature()
                        .equals(hundred.deterministicSignature()),
                "the 100 NPC tier reproduces the same signature on a second full run");
        System.out.println("  reproducible signature: " + first.deterministicSignature());
        System.out.println("  mini-run assertions: " + (first.assertions()
                + second.assertions() + repeatedHundred.assertions()));
    }

    private static void printBaselineTable(StressTierResult... results) {
        System.out.println("=== Recorded pure-logic baseline (NOT Minecraft MSPT/TPS) ===");
        System.out.println("| NPC | ticks | tick avg us | tick p95 us | tick max us | nav req | "
                + "wait avg | wait max | heap before/peak/after MiB | snapshot first/last/max B |");
        System.out.println("|---:|---:|---:|---:|---:|---:|---:|---:|---|---|");
        for (StressTierResult result : results) {
            System.out.printf(Locale.ROOT,
                    "| %d | %d | %.3f | %.3f | %.3f | %d | %.2f | %d | %.1f/%.1f/%.1f | "
                            + "%d/%d/%d |%n",
                    result.npcCount(), result.ticks(),
                    result.averageTickMicros(), result.p95TickMicros(), result.maxTickMicros(),
                    result.navigationRequests(),
                    result.averageTaskWaitTicks(), result.maxTaskWaitTicks(),
                    result.heapBeforeBytes() / 1048576.0D,
                    result.heapPeakBytes() / 1048576.0D,
                    result.heapAfterBytes() / 1048576.0D,
                    result.snapshotFirst(), result.snapshotLast(), result.snapshotMaximum());
        }
        System.out.println();
    }

    private static void run(String name, Runnable body) {
        int start = checks;
        try {
            body.run();
            passedGroups++;
            System.out.printf("[PASS] %-78s (%d checks)%n", name, checks - start);
        } catch (Throwable failure) {
            failedGroups++;
            System.out.printf("[FAIL] %-78s (%d checks)%n", name, checks - start);
            failure.printStackTrace(System.out);
        }
    }

    private static void check(boolean condition, String message) {
        checks++;
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
