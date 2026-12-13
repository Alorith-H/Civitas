package com.civitas.ai.stress;

/**
 * One pure-logic stress tier: a fixed NPC population, a fixed number of
 * simulated ticks, and a fixed random seed. No Minecraft or NeoForge type is
 * involved.
 */
public record StressConfig(int npcCount, int ticks, long seed) {
    public StressConfig {
        if (npcCount <= 0) {
            throw new IllegalArgumentException("npcCount must be positive");
        }
        if (ticks <= 0) {
            throw new IllegalArgumentException("ticks must be positive");
        }
    }

    public String label() {
        return npcCount + " NPC / " + ticks + " ticks / seed=" + seed;
    }
}
