package com.civitas.ai.core;

/** Thrown when a stored schema version is unknown or newer than this build. */
public class UnsupportedSchemaVersionException extends RuntimeException {
    private final String found;
    private final SchemaVersion supported;

    public UnsupportedSchemaVersionException(String found, SchemaVersion supported) {
        super("unsupported schema version " + found + "; this build supports " + supported.toToken());
        this.found = found;
        this.supported = supported;
    }

    public String found() {
        return found;
    }

    public SchemaVersion supported() {
        return supported;
    }
}
