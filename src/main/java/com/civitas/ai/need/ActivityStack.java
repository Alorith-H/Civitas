package com.civitas.ai.need;

import com.civitas.ai.core.TargetKey;
import com.civitas.ai.core.TaskStatus;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Bounded recovery stack, for example {@code WORK -> EAT -> SHELTER}.
 *
 * <p>The stack stores context only. It never creates a production lease and
 * never consumes items. A new frame is accepted only when its need kind is not
 * already present, the depth limit is not exceeded, and its priority strictly
 * outranks the current top.</p>
 */
public final class ActivityStack {
    public static final int DEFAULT_MAX_DEPTH = 3;
    public static final long DEFAULT_SUSPENSION_LIMIT_TICKS = 100L;

    public enum PushStatus {
        ACCEPTED,
        REJECTED_DUPLICATE,
        REJECTED_DEPTH,
        REJECTED_PRIORITY
    }

    public record PushResult(PushStatus status, String reason, ActivityFrame frame) {
        public PushResult {
            Objects.requireNonNull(status, "status");
            if (reason == null || reason.isBlank()) {
                throw new IllegalArgumentException("push reason must not be blank");
            }
        }

        public boolean accepted() {
            return status == PushStatus.ACCEPTED;
        }
    }

    private final int maxDepth;
    private final long suspensionLimitTicks;
    private final List<ActivityFrame> frames = new ArrayList<>();
    private long nextFrameId = 1L;

    public ActivityStack() {
        this(DEFAULT_MAX_DEPTH, DEFAULT_SUSPENSION_LIMIT_TICKS);
    }

    public ActivityStack(int maxDepth, long suspensionLimitTicks) {
        if (maxDepth <= 0) {
            throw new IllegalArgumentException("maxDepth must be positive");
        }
        if (suspensionLimitTicks <= 0L) {
            throw new IllegalArgumentException("suspensionLimitTicks must be positive");
        }
        this.maxDepth = maxDepth;
        this.suspensionLimitTicks = suspensionLimitTicks;
    }

    public int maxDepth() {
        return maxDepth;
    }

    public long suspensionLimitTicks() {
        return suspensionLimitTicks;
    }

    public int depth() {
        return frames.size();
    }

    public boolean isEmpty() {
        return frames.isEmpty();
    }

    public List<ActivityFrame> frames() {
        return List.copyOf(frames);
    }

    public Optional<ActivityFrame> peek() {
        return frames.isEmpty() ? Optional.empty() : Optional.of(frames.get(frames.size() - 1));
    }

    public Optional<ActivityFrame> frame(String frameId) {
        if (frameId == null) {
            return Optional.empty();
        }
        for (ActivityFrame frame : frames) {
            if (frame.frameId().equals(frameId)) {
                return Optional.of(frame);
            }
        }
        return Optional.empty();
    }

    public boolean containsNeed(NeedKind need) {
        Objects.requireNonNull(need, "need");
        for (ActivityFrame frame : frames) {
            if (frame.need() == need) {
                return true;
            }
        }
        return false;
    }

    public Optional<NeedPriority> topPriority() {
        return frames.isEmpty() ? Optional.empty()
                : Optional.of(frames.get(frames.size() - 1).priority());
    }

    public PushResult pushWork(String taskId, TargetKey targetKey, long taskRevision,
                               long claimEpoch, long leaseExpireTick,
                               TaskStatus resumeStatus, long nowTick,
                               Map<String, Integer> retainedMaterials) {
        if (resumeStatus != TaskStatus.RUNNING && resumeStatus != TaskStatus.WAITING) {
            throw new IllegalArgumentException("WORK can only be suspended from RUNNING or WAITING");
        }
        long limit = safeAdd(nowTick, suspensionLimitTicks);
        long suspensionExpire = Math.min(limit, leaseExpireTick);
        ActivityFrame frame = new ActivityFrame(nextFrameId(), NeedKind.WORK.mode(),
                NeedKind.WORK, NeedKind.WORK.priority(), taskId, targetKey, taskRevision,
                claimEpoch, leaseExpireTick, resumeStatus, nowTick, suspensionExpire,
                retainedMaterials);
        return push(frame);
    }

    public PushResult pushWork(String taskId, TargetKey targetKey, long taskRevision,
                               long claimEpoch, long leaseExpireTick,
                               TaskStatus resumeStatus, long nowTick) {
        return pushWork(taskId, targetKey, taskRevision, claimEpoch, leaseExpireTick,
                resumeStatus, nowTick, Map.of());
    }

    public PushResult pushNeed(NeedKind need, long nowTick) {
        return pushNeed(need, null, null, nowTick);
    }

    /**
     * Pushes an auxiliary need frame. The optional task/target is reference
     * context only; it never grants a lease.
     */
    public PushResult pushNeed(NeedKind need, String referenceTaskId, TargetKey referenceTarget,
                               long nowTick) {
        Objects.requireNonNull(need, "need");
        if (need == NeedKind.WORK) {
            throw new IllegalArgumentException("use pushWork for the production context");
        }
        ActivityFrame frame = new ActivityFrame(nextFrameId(), need.mode(), need,
                need.priority(), referenceTaskId, referenceTarget, 0L, 0L, 0L, null,
                nowTick, safeAdd(nowTick, suspensionLimitTicks), Map.of());
        return push(frame);
    }

    public PushStatus preview(NeedKind need) {
        Objects.requireNonNull(need, "need");
        if (containsNeed(need)) {
            return PushStatus.REJECTED_DUPLICATE;
        }
        if (frames.size() >= maxDepth) {
            return PushStatus.REJECTED_DEPTH;
        }
        if (!frames.isEmpty()
                && !need.priority().outranks(frames.get(frames.size() - 1).priority())) {
            return PushStatus.REJECTED_PRIORITY;
        }
        return PushStatus.ACCEPTED;
    }

    public Optional<ActivityFrame> pop() {
        if (frames.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(frames.remove(frames.size() - 1));
    }

    public boolean removeFrame(String frameId) {
        if (frameId == null) {
            return false;
        }
        return frames.removeIf(frame -> frame.frameId().equals(frameId));
    }

    /** Removes an auxiliary frame only; production frames need the restore path. */
    public boolean removeNeed(NeedKind need) {
        Objects.requireNonNull(need, "need");
        if (need == NeedKind.WORK) {
            throw new IllegalArgumentException("WORK frames can only be restored or handed over");
        }
        for (int i = frames.size() - 1; i >= 0; i--) {
            if (frames.get(i).need() == need) {
                frames.remove(i);
                return true;
            }
        }
        return false;
    }

    /** Production frames whose suspension deadline has elapsed. */
    public List<ActivityFrame> expiredSuspensions(long nowTick) {
        List<ActivityFrame> expired = new ArrayList<>();
        for (ActivityFrame frame : frames) {
            if (frame.productionFrame() && nowTick >= frame.suspensionExpireTick()) {
                expired.add(frame);
            }
        }
        return List.copyOf(expired);
    }

    public void clear() {
        frames.clear();
    }

    private PushResult push(ActivityFrame frame) {
        PushStatus status = preview(frame.need());
        if (status != PushStatus.ACCEPTED) {
            return new PushResult(status, reason(status, frame.need()), null);
        }
        frames.add(frame);
        return new PushResult(PushStatus.ACCEPTED,
                "accepted " + frame.need().name().toLowerCase() + " frame", frame);
    }

    private String reason(PushStatus status, NeedKind need) {
        return switch (status) {
            case REJECTED_DUPLICATE -> "need " + need.name().toLowerCase()
                    + " is already on the activity stack";
            case REJECTED_DEPTH -> "activity stack depth limit " + maxDepth + " reached";
            case REJECTED_PRIORITY -> {
                String top = frames.isEmpty() ? "none"
                        : frames.get(frames.size() - 1).need().name().toLowerCase();
                yield "only a strictly higher priority may interrupt " + top;
            }
            case ACCEPTED -> "accepted";
        };
    }

    private String nextFrameId() {
        return "frame-" + nextFrameId++;
    }

    private static long safeAdd(long left, long right) {
        if (left > Long.MAX_VALUE - right) {
            return Long.MAX_VALUE;
        }
        return left + right;
    }
}
