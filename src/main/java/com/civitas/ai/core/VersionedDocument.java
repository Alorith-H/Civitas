package com.civitas.ai.core;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Objects;

/**
 * Minimal versioned text envelope used to prove read/write round-tripping.
 * An unknown version is rejected before the caller can replace any old data.
 */
public final class VersionedDocument {
    private final SchemaVersion version;
    private final String payload;

    public VersionedDocument(SchemaVersion version, String payload) {
        this.version = Objects.requireNonNull(version, "version");
        this.payload = Objects.requireNonNull(payload, "payload");
    }

    public static VersionedDocument ofCurrent(String payload) {
        return new VersionedDocument(SchemaVersion.CURRENT, payload);
    }

    public SchemaVersion version() {
        return version;
    }

    public String payload() {
        return payload;
    }

    public String write() {
        String encoded = Base64.getEncoder().encodeToString(payload.getBytes(StandardCharsets.UTF_8));
        return version.toToken() + "\n" + encoded;
    }

    public static VersionedDocument read(String text) {
        Objects.requireNonNull(text, "text");
        int split = text.indexOf('\n');
        if (split < 0) {
            throw new IllegalArgumentException("versioned document is missing its payload line");
        }
        SchemaVersion version = SchemaVersion.parseSupported(text.substring(0, split));
        String encoded = text.substring(split + 1);
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(encoded);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("invalid base64 payload", e);
        }
        return new VersionedDocument(version, new String(bytes, StandardCharsets.UTF_8));
    }
}
