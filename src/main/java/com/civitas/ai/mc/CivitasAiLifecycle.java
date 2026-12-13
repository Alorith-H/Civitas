package com.civitas.ai.mc;

import net.minecraft.server.level.ServerLevel;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;

/**
 * Server lifecycle hooks for the AI bridge.
 *
 * <p>The listeners are registered from {@code Civitas}. On LEGACY they do not
 * call into town, goal, ramp, or supply code. Unload and shutdown flush the
 * AI {@code SavedData} when it is dirty.</p>
 */
public final class CivitasAiLifecycle {
    private CivitasAiLifecycle() {
    }

    public static void onLevelTick(LevelTickEvent.Post event) {
        if (!(event.getLevel() instanceof ServerLevel level)) {
            return;
        }
        CivitasAiRuntime.get(level).tick();
    }

    public static void onLevelUnload(LevelEvent.Unload event) {
        if (!(event.getLevel() instanceof ServerLevel level)) {
            return;
        }
        CivitasAiRuntime.onLevelUnloaded(level);
    }

    public static void onServerStopping(ServerStoppingEvent event) {
        CivitasAiRuntime.onServerStopping(event.getServer());
    }
}
