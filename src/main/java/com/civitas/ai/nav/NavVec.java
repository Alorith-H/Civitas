package com.civitas.ai.nav;

/** Immutable continuous position used for arrival and stall sampling. */
public record NavVec(double x, double y, double z) {

    public NavVec {
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
            throw new IllegalArgumentException("position components must be finite");
        }
    }

    public static NavVec centerOf(GridPos cell) {
        if (cell == null) {
            throw new IllegalArgumentException("cell must not be null");
        }
        return new NavVec(cell.x() + 0.5D, cell.y(), cell.z() + 0.5D);
    }

    public double distanceTo(NavVec other) {
        return Math.sqrt(distanceSquared(other));
    }

    public double distanceSquared(NavVec other) {
        if (other == null) {
            throw new IllegalArgumentException("other must not be null");
        }
        double dx = x - other.x;
        double dy = y - other.y;
        double dz = z - other.z;
        return dx * dx + dy * dy + dz * dz;
    }

    public double horizontalDistanceTo(NavVec other) {
        if (other == null) {
            throw new IllegalArgumentException("other must not be null");
        }
        double dx = x - other.x;
        double dz = z - other.z;
        return Math.sqrt(dx * dx + dz * dz);
    }

    @Override
    public String toString() {
        return "(" + x + "," + y + "," + z + ")";
    }
}
