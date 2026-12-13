package com.civitas.ai.nav;

import com.civitas.ai.core.ClaimToken;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Pure control-ownership table for the single entity served by a
 * {@link NavigationAdapter}. A control channel has exactly one owner, all
 * MOVE/LOOK/JUMP channels are serialized by the same token, and control cannot
 * be acquired without a token. Collision boxes are intentionally absent: only
 * collision <em>checks</em> belong to the climb prototype.
 */
public final class ControlArbiter {

    public enum Kind {
        MOVE,
        LOOK,
        JUMP
    }

    public enum RejectReason {
        NO_TOKEN,
        CONFLICT,
        INVALID_CHANNEL
    }

    public static final class RejectedException extends RuntimeException {
        private final RejectReason reason;

        public RejectedException(RejectReason reason, String message) {
            super(message);
            this.reason = Objects.requireNonNull(reason, "reason");
        }

        public RejectReason reason() {
            return reason;
        }
    }

    private final Map<Kind, ClaimToken> owners = new EnumMap<>(Kind.class);

    /**
     * Acquires every requested channel atomically. If any channel is owned by a
     * different token, nothing is changed. Re-acquiring a channel with the same
     * token is idempotent.
     */
    public synchronized void acquire(ClaimToken token, Set<Kind> kinds) {
        if (token == null) {
            throw new RejectedException(RejectReason.NO_TOKEN, "control requires a claim token");
        }
        if (kinds == null || kinds.isEmpty()) {
            throw new RejectedException(RejectReason.INVALID_CHANNEL, "no control channel requested");
        }
        for (Kind kind : kinds) {
            if (kind == null) {
                throw new RejectedException(RejectReason.INVALID_CHANNEL, "null control channel");
            }
        }
        // One entity has one control owner at a time, across MOVE/LOOK/JUMP.
        // A different token cannot take a free JUMP channel while MOVE is held.
        for (Map.Entry<Kind, ClaimToken> entry : owners.entrySet()) {
            if (!entry.getValue().equals(token)) {
                throw new RejectedException(RejectReason.CONFLICT,
                        entry.getKey() + " already owned by task "
                                + entry.getValue().taskId()
                                + " epoch=" + entry.getValue().claimEpoch()
                                + " revision=" + entry.getValue().taskRevision());
            }
        }
        for (Kind kind : kinds) {
            owners.put(kind, token);
        }
    }

    public synchronized boolean isOwner(ClaimToken token, Kind kind) {
        if (token == null || kind == null) {
            return false;
        }
        return token.equals(owners.get(kind));
    }

    public synchronized ClaimToken ownerOf(Kind kind) {
        return kind == null ? null : owners.get(kind);
    }

    /** Releases each channel held by exactly this token. Idempotent. */
    public synchronized void release(ClaimToken token) {
        if (token == null) {
            return;
        }
        owners.entrySet().removeIf(entry -> token.equals(entry.getValue()));
    }

    public synchronized boolean release(ClaimToken token, Kind kind) {
        if (token == null || kind == null) {
            return false;
        }
        if (!token.equals(owners.get(kind))) {
            return false;
        }
        owners.remove(kind);
        return true;
    }

    public synchronized int activeChannels() {
        return owners.size();
    }

    public synchronized boolean isIdle() {
        return owners.isEmpty();
    }
}
