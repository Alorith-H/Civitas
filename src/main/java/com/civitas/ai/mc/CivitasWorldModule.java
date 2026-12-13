package com.civitas.ai.mc;

import java.util.UUID;
import net.minecraft.server.level.ServerLevel;

/**
 * Real-world tick adapter for one later integration module (indexes 2–6).
 *
 * <p>Register an implementation with
 * {@link CivitasAiRuntime#registerModule(CivitasWorldModule)} during mod
 * setup. {@link #tick} is invoked only when this level is allowed to drive
 * {@code NEW} control. The implementation must still skip every town for which
 * {@link CivitasAiRuntime#isNewAiEnabled(UUID)} is false, so a NEW town cannot
 * make a LEGACY town run both paths.</p>
 */
public interface CivitasWorldModule {
    /** Stable id, matching {@link AiModuleSlot#id()}. */
    String id();

    /** Plan index, 2 through 6. */
    int index();

    String displayName();

    void tick(ServerLevel level, CivitasAiRuntime runtime);
}
