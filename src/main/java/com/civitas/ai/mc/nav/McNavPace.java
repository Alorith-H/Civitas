package com.civitas.ai.mc.nav;

/**
 * Walk versus sprint for a NEW citizen. Long trips use the same speed the
 * legacy goal used when a citizen still had energy; close work, climbing,
 * liquid, hunger and exhaustion stay at a walk.
 */
public final class McNavPace {
    public static final int SPRINT_BLOCKS = 6;
    public static final double WALK_SPEED = 0.85D;
    public static final double SPRINT_SPEED = 1.12D;
    public static final int MIN_HUNGER = 30;
    public static final int MIN_ENERGY = 20;

    private McNavPace() {
    }

    public static boolean sprint(int horizontalBlocks, boolean climbing, boolean liquid,
                                 int hunger, int energy) {
        return horizontalBlocks > SPRINT_BLOCKS && !climbing && !liquid
                && hunger > MIN_HUNGER && energy > MIN_ENERGY;
    }

    public static double speed(int horizontalBlocks, boolean climbing, boolean liquid,
                               int hunger, int energy) {
        return sprint(horizontalBlocks, climbing, liquid, hunger, energy) ? SPRINT_SPEED : WALK_SPEED;
    }
}
