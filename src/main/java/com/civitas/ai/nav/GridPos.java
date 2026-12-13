package com.civitas.ai.nav;

/**
 * Immutable block-grid coordinate used by the pure navigation prototype.
 * This is deliberately not a Minecraft BlockPos: the prototype must compile
 * and run without any game or loader classes.
 */
public record GridPos(int x, int y, int z) {

    public GridPos above(int delta) {
        return new GridPos(x, y + delta, z);
    }

    public GridPos offset(int dx, int dy, int dz) {
        return new GridPos(x + dx, y + dy, z + dz);
    }

    public double distanceTo(GridPos other) {
        return Math.sqrt(distanceSquared(other));
    }

    public double distanceSquared(GridPos other) {
        if (other == null) {
            throw new IllegalArgumentException("other must not be null");
        }
        long dx = (long) x - other.x;
        long dy = (long) y - other.y;
        long dz = (long) z - other.z;
        return (double) dx * dx + (double) dy * dy + (double) dz * dz;
    }

    public int manhattanDistance(GridPos other) {
        if (other == null) {
            throw new IllegalArgumentException("other must not be null");
        }
        return Math.abs(x - other.x) + Math.abs(y - other.y) + Math.abs(z - other.z);
    }

    @Override
    public String toString() {
        return "(" + x + "," + y + "," + z + ")";
    }
}
