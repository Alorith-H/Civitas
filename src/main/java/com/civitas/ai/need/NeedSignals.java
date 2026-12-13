package com.civitas.ai.need;

import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/**
 * Read-only inputs for one need evaluation. They come from authoritative
 * state (world safety, hunger, sleep, weather, work board) and never from a
 * desire to make a test pass.
 *
 * @param immediateDanger hostile/void/fire/other urgent threat
 * @param hunger          0 (starving) .. 20 (full), Minecraft-like scale
 * @param sleepiness      0 (rested) .. 100 (exhausted)
 * @param weatherExposure true when rain/storm exposure is currently unsafe
 * @param social          0 .. 100 social deficit
 * @param workPending     an OPEN eligible production task exists
 * @param idle            no work and no need currently occupies the citizen
 * @param missingTools    missing tool/workstation ids; dependencies, not needs
 */
public record NeedSignals(
        boolean immediateDanger,
        int hunger,
        int sleepiness,
        boolean weatherExposure,
        int social,
        boolean workPending,
        boolean idle,
        Set<String> missingTools) {

    public NeedSignals {
        if (hunger < 0 || hunger > 20) {
            throw new IllegalArgumentException("hunger must be within 0..20");
        }
        if (sleepiness < 0 || sleepiness > 100) {
            throw new IllegalArgumentException("sleepiness must be within 0..100");
        }
        if (social < 0 || social > 100) {
            throw new IllegalArgumentException("social must be within 0..100");
        }
        Objects.requireNonNull(missingTools, "missingTools");
        LinkedHashSet<String> tools = new LinkedHashSet<>();
        for (String tool : missingTools) {
            if (tool == null || tool.isBlank()) {
                throw new IllegalArgumentException("missing tool id must not be blank");
            }
            tools.add(tool);
        }
        missingTools = Set.copyOf(tools);
    }

    public static NeedSignals calm() {
        return new NeedSignals(false, 20, 0, false, 0, false, true, Set.of());
    }

    public static NeedSignals hungry(int hunger) {
        return new NeedSignals(false, hunger, 0, false, 0, true, false, Set.of());
    }
}
