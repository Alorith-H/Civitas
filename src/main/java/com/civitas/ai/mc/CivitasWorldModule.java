package com.civitas.ai.mc;

import java.util.UUID;
import net.minecraft.server.level.ServerLevel;

/**
 * Real-world tick adapter for one later integration module (indexes 2–6).
 *
 * <p>Register an implementation with
 * {@link CivitasAiRuntime#registerModule(CivitasWorldModule)} during mod
 * setup. The bridge is NEW-only, so {@link #tick} runs on each loaded level;
 * implementations must still filter towns by dimension and verify
 * {@link CivitasAiRuntime#isNewAiEnabled(UUID)} for the town id they touch.</p>
 */
public interface CivitasWorldModule {
    /** Stable id, matching {@link AiModuleSlot#id()}. */
    String id();

    /** Plan index, 2 through 6. */
    int index();

    String displayName();

    void tick(ServerLevel level, CivitasAiRuntime runtime);
}
