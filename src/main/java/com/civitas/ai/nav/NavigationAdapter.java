package com.civitas.ai.nav;

import com.civitas.ai.core.ClaimToken;
import com.civitas.ai.core.ControlMode;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.LongSupplier;

/**
 * The single pure-logic movement entry for one citizen. It is intentionally
 * disconnected from {@code CitizenGoal}, construction, claims and world state:
 * callers must supply a current {@link ClaimToken} through {@link Authority}.
 *
 * <p>No method here can toggle an entity collision box or edit physics state.
 * Collision/occupancy is only inspected by {@link ClimbController.Probe}.</p>
 */
public final class NavigationAdapter {

    public enum Speed {
        SNEAK(0.35D),
        WALK(0.60D),
        SPRINT(0.90D);

        private final double speed;

        Speed(double speed) {
            this.speed = speed;
        }

        public double value() {
            return speed;
        }
    }

    public enum MoveKind {
        PATH,
        DIRECT_DRIVE,
        JUMP,
        CLIMB
    }

    public enum Status {
        IDLE,
        PATHING,
        DIRECT_DRIVING,
        JUMPING,
        CLIMBING,
        STOPPED,
        TIMED_OUT,
        COMPLETED,
        FAILED
    }

    public enum Outcome {
        ACCEPTED,
        EXISTING_PATH,
        STOPPED,
        NOOP
    }

    public enum RejectReason {
        NO_TOKEN,
        STALE_TOKEN,
        STALE_SEQUENCE,
        LEASE_EXPIRED,
        WRONG_OWNER_SYSTEM,
        CITIZEN_MISMATCH,
        CONTROL_CONFLICT,
        JUMP_WHILE_MOVING,
        ACCESS_REQUIRED,
        CLIMB_STATE,
        ILLEGAL_REQUEST
    }

    public record ArrivalCondition(
            boolean requireInteraction, boolean requireLineOfSight, double tolerance) {
        public ArrivalCondition {
            if (!Double.isFinite(tolerance) || tolerance < 0.0D) {
                throw new IllegalArgumentException("tolerance must be finite and >= 0");
            }
        }

        public static ArrivalCondition standard() {
            return new ArrivalCondition(true, false, 0.75D);
        }
    }

    public record Request(
            ClaimToken claim,
            StandPoint targetStand,
            Speed speed,
            ArrivalCondition arrival,
            String accessRef,
            long sequence,
            long timeoutTicks,
            long issuedAtTick,
            MoveKind kind) {
        public Request {
            Objects.requireNonNull(claim, "claim");
            Objects.requireNonNull(targetStand, "targetStand");
            Objects.requireNonNull(speed, "speed");
            Objects.requireNonNull(arrival, "arrival");
            Objects.requireNonNull(kind, "kind");
            if (accessRef != null && accessRef.isBlank()) {
                throw new IllegalArgumentException("accessRef must not be blank when present");
            }
            if (sequence <= 0L) {
                throw new IllegalArgumentException("sequence must be positive");
            }
            if (timeoutTicks <= 0L) {
                throw new IllegalArgumentException("timeoutTicks must be positive");
            }
            if (issuedAtTick < 0L) {
                throw new IllegalArgumentException("issuedAtTick must not be negative");
            }
        }
    }

    public record Result(Outcome outcome, Status status, long activeSequence, String detail) {
        public Result {
            Objects.requireNonNull(outcome, "outcome");
            Objects.requireNonNull(status, "status");
            detail = detail == null ? "" : detail;
        }
    }

    public interface Authority {
        boolean isCurrent(ClaimToken token);

        static Authority denyAll() {
            return token -> false;
        }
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

    private final String citizenId;
    private final Authority authority;
    private final ControlArbiter control;
    private final LongSupplier clock;
    private final ClimbController climbController;
    private final List<String> events = new ArrayList<>();

    private Request active;
    private Status status = Status.IDLE;
    private long lastAcceptedSequence;
    private int stopCount;
    private int pathComputeCount;
    private boolean progressing;
    private ClimbController.Session climbSession;

    public NavigationAdapter(
            String citizenId, Authority authority, ControlArbiter control, LongSupplier clock) {
        if (citizenId == null || citizenId.isBlank()) {
            throw new IllegalArgumentException("citizenId must not be blank");
        }
        this.citizenId = citizenId;
        this.authority = Objects.requireNonNull(authority, "authority");
        this.control = Objects.requireNonNull(control, "control");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.climbController = new ClimbController(control);
    }

    public Result requestPath(Request request) {
        return accept(request, MoveKind.PATH, EnumSet.of(ControlArbiter.Kind.MOVE,
                ControlArbiter.Kind.LOOK));
    }

    public Result directDrive(Request request) {
        return accept(request, MoveKind.DIRECT_DRIVE, EnumSet.of(ControlArbiter.Kind.MOVE,
                ControlArbiter.Kind.LOOK));
    }

    /**
     * A jump is a separate physical action. It is rejected while a move owns the
     * entity instead of silently replacing the path. The caller must stop first.
     */
    public Result requestJump(Request request) {
        validate(request, MoveKind.JUMP);
        if (active != null) {
            throw new RejectedException(RejectReason.JUMP_WHILE_MOVING,
                    "cannot jump while " + active.kind() + " sequence "
                            + active.sequence() + " owns movement");
        }
        acquire(request.claim(), EnumSet.of(ControlArbiter.Kind.MOVE, ControlArbiter.Kind.JUMP));
        install(request);
        status = Status.JUMPING;
        return new Result(Outcome.ACCEPTED, status, request.sequence(),
                "jump request accepted");
    }

    /**
     * Starts a climb only after this adapter has validated the token and taken
     * MOVE/LOOK/JUMP control. The plan is executed by {@link ClimbController}.
     */
    public ClimbController.Session beginClimb(
            Request moveRequest,
            TemporaryAccess access,
            ClimbController.Plan plan,
            ClimbController.Direction direction,
            ClimbController.Probe probe) {
        if (moveRequest == null) {
            throw new RejectedException(RejectReason.NO_TOKEN,
                    "climb requires a move request with a claim token");
        }
        if (moveRequest.kind() != MoveKind.CLIMB) {
            throw new RejectedException(RejectReason.ILLEGAL_REQUEST,
                    "beginClimb requires MoveKind.CLIMB");
        }
        if (access == null) {
            throw new RejectedException(RejectReason.ACCESS_REQUIRED,
                    "climb requires a registered temporary access corridor");
        }
        if (moveRequest.accessRef() == null
                || !moveRequest.accessRef().equals(access.accessId())) {
            throw new RejectedException(RejectReason.ACCESS_REQUIRED,
                    "request accessRef must equal corridor id " + access.accessId());
        }

        accept(moveRequest, MoveKind.CLIMB, EnumSet.of(ControlArbiter.Kind.MOVE,
                ControlArbiter.Kind.LOOK, ControlArbiter.Kind.JUMP));
        try {
            climbSession = climbController.begin(moveRequest.claim(), plan,
                    direction, access, probe);
        } catch (RuntimeException failure) {
            stopInternal("climb begin rejected: " + failure.getMessage());
            throw failure;
        }
        status = Status.CLIMBING;
        return climbSession;
    }

    public ClimbController.Step stepClimb() {
        if (climbSession == null || active == null || active.kind() != MoveKind.CLIMB) {
            throw new RejectedException(RejectReason.CLIMB_STATE,
                    "no active climb to advance");
        }
        ClimbController.Step step = climbController.step(climbSession);
        if (climbSession.isTerminal()) {
            ClaimToken token = active.claim();
            control.release(token);
            status = climbSession.isComplete() ? Status.COMPLETED : Status.FAILED;
            events.add((climbSession.isComplete() ? "CLIMB_COMPLETE " : "CLIMB_SAFE_EXIT ")
                    + "seq=" + active.sequence());
            active = null;
            progressing = false;
            climbSession = null;
        }
        return step;
    }

    /**
     * Cancels the current request. A stale or mismatched cancellation is a
     * deliberate no-op; repeating the same valid cancellation is idempotent.
     */
    public Result stop(ClaimToken token, long sequence, String reason) {
        if (token == null) {
            throw new RejectedException(RejectReason.NO_TOKEN,
                    "stop requires the claim token");
        }
        if (active == null) {
            return new Result(Outcome.NOOP, status, 0L, "already stopped");
        }
        if (!token.equals(active.claim()) || sequence < active.sequence()) {
            return new Result(Outcome.NOOP, status, active.sequence(),
                    "stale cancellation ignored; newer request remains active");
        }
        stopInternal(reason == null || reason.isBlank() ? "stop requested" : reason);
        lastAcceptedSequence = Math.max(lastAcceptedSequence, sequence);
        return new Result(Outcome.STOPPED, status, sequence, "request stopped");
    }

    /** Expires the active request when its timeout has elapsed. */
    public Status tick() {
        if (active == null) {
            return status;
        }
        long deadline = safeAdd(active.issuedAtTick(), active.timeoutTicks());
        if (clock.getAsLong() >= deadline) {
            stopInternal("request timeout at tick " + clock.getAsLong());
            status = Status.TIMED_OUT;
        }
        return status;
    }

    public void markProgress() {
        if (active != null) {
            progressing = true;
        }
    }

    public Request activeRequest() {
        return active;
    }

    public Status status() {
        return status;
    }

    public int stopCount() {
        return stopCount;
    }

    public int pathComputeCount() {
        return pathComputeCount;
    }

    public List<String> events() {
        return List.copyOf(events);
    }

    public String citizenId() {
        return citizenId;
    }

    public ControlArbiter control() {
        return control;
    }

    private Result accept(Request request, MoveKind expected, Set<ControlArbiter.Kind> kinds) {
        validate(request, expected);
        if (active != null && isReusablePath(request)) {
            active = request;
            lastAcceptedSequence = request.sequence();
            events.add("REUSE_PATH seq=" + request.sequence() + " target=" + request.targetStand());
            return new Result(Outcome.EXISTING_PATH, status, request.sequence(),
                    "valid path still progressing; no path recalculation");
        }
        if (active != null) {
            stopInternal("superseded by sequence " + request.sequence());
        }
        acquire(request.claim(), kinds);
        install(request);
        status = request.kind() == MoveKind.DIRECT_DRIVE
                ? Status.DIRECT_DRIVING : request.kind() == MoveKind.CLIMB
                ? Status.CLIMBING : Status.PATHING;
        return new Result(Outcome.ACCEPTED, status, request.sequence(),
                request.kind() + " accepted after stopping old path");
    }

    private void validate(Request request, MoveKind expected) {
        if (request == null) {
            throw new RejectedException(RejectReason.NO_TOKEN,
                    "movement request and claim token are required");
        }
        ClaimToken token = request.claim();
        if (token == null) {
            throw new RejectedException(RejectReason.NO_TOKEN,
                    "movement request has no claim token");
        }
        if (!citizenId.equals(token.citizenId())) {
            throw new RejectedException(RejectReason.CITIZEN_MISMATCH,
                    "token belongs to " + token.citizenId() + ", adapter serves " + citizenId);
        }
        if (token.ownerSystem() != ControlMode.NEW) {
            throw new RejectedException(RejectReason.WRONG_OWNER_SYSTEM,
                    "navigation prototype only accepts NEW control tokens, was "
                            + token.ownerSystem());
        }
        long now = clock.getAsLong();
        if (now >= token.leaseExpireTick()) {
            throw new RejectedException(RejectReason.LEASE_EXPIRED,
                    "claim lease expired at " + token.leaseExpireTick() + ", now=" + now);
        }
        if (!authority.isCurrent(token)) {
            throw new RejectedException(RejectReason.STALE_TOKEN,
                    "claim epoch/revision/lease is no longer current");
        }
        if (request.kind() != expected) {
            throw new RejectedException(RejectReason.ILLEGAL_REQUEST,
                    "request kind " + request.kind() + " must be " + expected);
        }
        if (request.sequence() <= lastAcceptedSequence
                || (active != null && request.sequence() <= active.sequence())) {
            throw new RejectedException(RejectReason.STALE_SEQUENCE,
                    "sequence " + request.sequence() + " is not newer than accepted "
                            + lastAcceptedSequence);
        }
        if (expected == MoveKind.CLIMB && request.accessRef() == null) {
            throw new RejectedException(RejectReason.ACCESS_REQUIRED,
                    "climb request must reference an AVAILABLE temporary access corridor");
        }
    }

    private boolean isReusablePath(Request request) {
        if (!progressing || active == null || !active.claim().equals(request.claim())) {
            return false;
        }
        if (status != Status.PATHING && status != Status.DIRECT_DRIVING) {
            return false;
        }
        if (active.kind() != request.kind()
                || active.kind() == MoveKind.JUMP
                || active.kind() == MoveKind.CLIMB) {
            return false;
        }
        return active.targetStand().equals(request.targetStand())
                && Objects.equals(active.accessRef(), request.accessRef());
    }

    private void acquire(ClaimToken token, Set<ControlArbiter.Kind> kinds) {
        try {
            control.acquire(token, kinds);
        } catch (ControlArbiter.RejectedException conflict) {
            if (conflict.reason() == ControlArbiter.RejectReason.NO_TOKEN) {
                throw new RejectedException(RejectReason.NO_TOKEN, conflict.getMessage());
            }
            throw new RejectedException(RejectReason.CONTROL_CONFLICT, conflict.getMessage());
        }
    }

    private void install(Request request) {
        active = request;
        lastAcceptedSequence = request.sequence();
        progressing = false;
        pathComputeCount++;
        events.add("ACCEPT " + request.kind() + " seq=" + request.sequence()
                + " target=" + request.targetStand()
                + " access=" + (request.accessRef() == null ? "-" : request.accessRef()));
    }

    private void stopInternal(String reason) {
        Request stopped = active;
        if (stopped == null) {
            return;
        }
        control.release(stopped.claim());
        events.add("STOP seq=" + stopped.sequence() + " reason=" + reason);
        active = null;
        status = Status.STOPPED;
        progressing = false;
        climbSession = null;
        stopCount++;
    }

    private static long safeAdd(long left, long right) {
        if (left > Long.MAX_VALUE - right) {
            return Long.MAX_VALUE;
        }
        return left + right;
    }
}
