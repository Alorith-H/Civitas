package com.civitas.ai.core;

import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Explicit schema version for persisted logic data.
 *
 * <p>Only the exact version this build understands is accepted. Unknown or
 * newer versions must be rejected before any overwrite or migration.</p>
 */
public final class SchemaVersion implements Comparable<SchemaVersion> {
    public static final int CURRENT_MAJOR = 1;
    public static final int CURRENT_MINOR = 0;
    public static final SchemaVersion CURRENT = new SchemaVersion(CURRENT_MAJOR, CURRENT_MINOR);

    private static final Pattern TOKEN = Pattern.compile("^(\\d+)\\.(\\d+)$");

    private final int major;
    private final int minor;

    public SchemaVersion(int major, int minor) {
        if (major < 0 || minor < 0) {
            throw new IllegalArgumentException("schema components must not be negative");
        }
        this.major = major;
        this.minor = minor;
    }

    public int major() {
        return major;
    }

    public int minor() {
        return minor;
    }

    public String toToken() {
        return major + "." + minor;
    }

    /** Parses any syntactically valid version without deciding support. */
    public static SchemaVersion parse(String token) {
        Objects.requireNonNull(token, "token");
        Matcher matcher = TOKEN.matcher(token.trim());
        if (!matcher.matches()) {
            throw new IllegalArgumentException("invalid schema version: " + token);
        }
        try {
            return new SchemaVersion(Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2)));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("invalid schema version: " + token, e);
        }
    }

    /** Parses a version and rejects anything this build does not support. */
    public static SchemaVersion parseSupported(String token) {
        SchemaVersion parsed = parse(token);
        parsed.requireSupported();
        return parsed;
    }

    public boolean isSupported() {
        return equals(CURRENT);
    }

    public void requireSupported() {
        if (!isSupported()) {
            throw new UnsupportedSchemaVersionException(toToken(), CURRENT);
        }
    }

    @Override
    public int compareTo(SchemaVersion other) {
        int byMajor = Integer.compare(major, other.major);
        return byMajor != 0 ? byMajor : Integer.compare(minor, other.minor);
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof SchemaVersion other)) {
            return false;
        }
        return major == other.major && minor == other.minor;
    }

    @Override
    public int hashCode() {
        return Objects.hash(major, minor);
    }

    @Override
    public String toString() {
        return toToken();
    }
}
