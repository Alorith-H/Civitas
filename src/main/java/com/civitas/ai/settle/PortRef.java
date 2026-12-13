package com.civitas.ai.settle;

import java.util.Objects;

/**
 * A pure-logic reference to one inventory participant. CUSTODY is the
 * settlement-owned escrow account; it is never treated as usable town stock.
 */
public record PortRef(Kind kind, String id) {
    public enum Kind {
        CONTAINER,
        BACKPACK,
        CUSTODY
    }

    public static final String CUSTODY_ID = "custody";

    public PortRef {
        Objects.requireNonNull(kind, "kind");
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("port id must not be blank");
        }
        if (kind == Kind.CUSTODY && !CUSTODY_ID.equals(id)) {
            throw new IllegalArgumentException("custody port id must be '" + CUSTODY_ID + "'");
        }
    }

    public static PortRef container(String id) {
        return new PortRef(Kind.CONTAINER, id);
    }

    public static PortRef backpack(String id) {
        return new PortRef(Kind.BACKPACK, id);
    }

    public static PortRef custody() {
        return new PortRef(Kind.CUSTODY, CUSTODY_ID);
    }

    public boolean isCustody() {
        return kind == Kind.CUSTODY;
    }

    @Override
    public String toString() {
        return kind.name().toLowerCase(java.util.Locale.ROOT) + ":" + id;
    }
}
