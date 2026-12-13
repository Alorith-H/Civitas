package com.civitas.ai.nav;

import com.civitas.ai.core.ClaimToken;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Explicit bidirectional climb state machine. It only borrows a registered
 * {@link TemporaryAccess}: it never adds/removes references or blocks and never
 * changes the corridor state.
 *
 * <p>Every phase validates control ownership, channel availability, direction,
 * collision/occupancy and the next exit. Any failure performs a safe exit back
 * to the nearest safe stand; repeated recovery is bounded.</p>
 */
public final class ClimbController {

    public enum Direction {
        ASCEND,
        DESCEND
    }

    public enum Phase {
        ENTRY,
        ALIGN,
        ASCEND,
        DESCEND,
        EXIT,
        INTERACT_STAND,
        SAFE_EXIT,
        COMPLETE
    }

    public enum Outcome {
        ADVANCED,
        COMPLETE,
        SAFE_EXITED,
        TERMINAL
    }

    public enum RejectReason {
        CONTROL_NOT_OWNED,
        CHANNEL_UNAVAILABLE,
        DIMENSION_MISMATCH,
        BAD_DIRECTION,
        INVALID_PLAN,
        RECOVERY_BUDGET_EXHAUSTED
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

    public record Plan(
            String dimensionId,
            GridPos entryStand,
            GridPos alignCell,
            GridPos bottom,
            GridPos top,
            GridPos exitStand,
            GridPos interactionStand) {
        public Plan {
            if (dimensionId == null || dimensionId.isBlank()) {
                throw new IllegalArgumentException("dimensionId must not be blank");
            }
            Objects.requireNonNull(entryStand, "entryStand");
            Objects.requireNonNull(alignCell, "alignCell");
            Objects.requireNonNull(bottom, "bottom");
            Objects.requireNonNull(top, "top");
            Objects.requireNonNull(exitStand, "exitStand");
            Objects.requireNonNull(interactionStand, "interactionStand");
            if (top.y() <= bottom.y()) {
                throw new IllegalArgumentException("top must be above bottom");
            }
        }
    }

    public interface Probe {
        /** No solid collision would trap the entity at this stand/alignment cell. */
        boolean isStandClear(GridPos cell);

        /** Another citizen or task currently occupies this corridor cell. */
        boolean isOccupiedByOther(String accessId, GridPos cell);
    }

    public record Step(Phase phase, Outcome outcome, String detail) {
        public Step {
            Objects.requireNonNull(phase, "phase");
            Objects.requireNonNull(outcome, "outcome");
            detail = detail == null ? "" : detail;
        }
    }

    public static final class Session {
        private final ClaimToken token;
        private final Plan plan;
        private final Direction direction;
        private final TemporaryAccess access;
        private final Probe probe;
        private Phase phase = Phase.ENTRY;
        private boolean complete;
        private boolean safeExited;
        private int safeExits;
        private NavVec safePosition;
        private String failure = "";

        private Session(ClaimToken token, Plan plan, Direction direction,
                        TemporaryAccess access, Probe probe) {
            this.token = token;
            this.plan = plan;
            this.direction = direction;
            this.access = access;
            this.probe = probe;
        }

        public ClaimToken token() {
            return token;
        }

        public Plan plan() {
            return plan;
        }

        public Direction direction() {
            return direction;
        }

        public TemporaryAccess access() {
            return access;
        }

        public Phase phase() {
            return phase;
        }

        public boolean isComplete() {
            return complete;
        }

        public boolean isSafeExited() {
            return safeExited;
        }

        public boolean isTerminal() {
            return complete || safeExited;
        }

        public int safeExitCount() {
            return safeExits;
        }

        public NavVec safePosition() {
            return safePosition;
        }

        public String failureReason() {
            return failure;
        }
    }

    private final ControlArbiter control;
    private final int maxSafeRecoveries;
    private final Map<String, Integer> safeExitsByTaskAndAccess = new HashMap<>();

    public ClimbController(ControlArbiter control) {
        this(control, 2);
    }

    public ClimbController(ControlArbiter control, int maxSafeRecoveries) {
        this.control = Objects.requireNonNull(control, "control");
        if (maxSafeRecoveries < 1) {
            throw new IllegalArgumentException("maxSafeRecoveries must be positive");
        }
        this.maxSafeRecoveries = maxSafeRecoveries;
    }

    public int maxSafeRecoveries() {
        return maxSafeRecoveries;
    }

    public boolean canRetry(Session session) {
        if (session == null) {
            return false;
        }
        return safeExitsByTaskAndAccess.getOrDefault(
                recoveryKey(session.token, session.access), 0) < maxSafeRecoveries;
    }

    public Session begin(
            ClaimToken token,
            Plan plan,
            Direction direction,
            TemporaryAccess access,
            Probe probe) {
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(direction, "direction");
        Objects.requireNonNull(access, "access");
        Objects.requireNonNull(probe, "probe");
        if (token == null || !control.isOwner(token, ControlArbiter.Kind.MOVE)) {
            throw new RejectedException(RejectReason.CONTROL_NOT_OWNED,
                    "climb requires MOVE ownership acquired by NavigationAdapter");
        }
        if (!access.dimensionId().equals(plan.dimensionId())) {
            throw new RejectedException(RejectReason.DIMENSION_MISMATCH,
                    "corridor dimension " + access.dimensionId()
                            + " != plan dimension " + plan.dimensionId());
        }
        if (!access.isAvailable()) {
            throw new RejectedException(RejectReason.CHANNEL_UNAVAILABLE,
                    "climb channel must be AVAILABLE, was " + access.state());
        }
        if (safeExitsByTaskAndAccess.getOrDefault(recoveryKey(token, access), 0)
                >= maxSafeRecoveries) {
            throw new RejectedException(RejectReason.RECOVERY_BUDGET_EXHAUSTED,
                    "safe-exit recovery budget exhausted for task " + token.taskId()
                            + " on access " + access.accessId());
        }
        validateDirection(plan, direction);
        return new Session(token, plan, direction, access, probe);
    }

    public Step step(Session session) {
        Objects.requireNonNull(session, "session");
        if (session.isTerminal()) {
            return new Step(session.phase, Outcome.TERMINAL,
                    session.isComplete() ? "climb complete" : "safe exit already performed");
        }
        if (!control.isOwner(session.token, ControlArbiter.Kind.MOVE)) {
            return safeExit(session, "MOVE ownership lost");
        }
        if (!session.access.isAvailable()) {
            return safeExit(session, "channel is no longer AVAILABLE: "
                    + session.access.state());
        }

        return switch (session.phase) {
            case ENTRY -> enter(session);
            case ALIGN -> align(session);
            case ASCEND, DESCEND -> traverse(session);
            case EXIT -> exit(session);
            case INTERACT_STAND -> interactionStand(session);
            case SAFE_EXIT, COMPLETE -> new Step(session.phase, Outcome.TERMINAL,
                    "terminal climb phase");
        };
    }

    private Step enter(Session session) {
        if (!session.probe.isStandClear(session.plan.entryStand())
                || session.probe.isOccupiedByOther(
                        session.access.accessId(), session.plan.entryStand())) {
            return safeExit(session, "entry stand collision/occupancy");
        }
        if (corridorOccupied(session)) {
            return safeExit(session, "corridor entry is occupied by another user");
        }
        session.phase = Phase.ALIGN;
        return new Step(session.phase, Outcome.ADVANCED, "entered corridor; aligning");
    }

    private Step align(Session session) {
        if (!session.probe.isStandClear(session.plan.alignCell())
                || session.probe.isOccupiedByOther(
                        session.access.accessId(), session.plan.alignCell())) {
            return safeExit(session, "alignment collision/occupancy");
        }
        session.phase = session.direction == Direction.ASCEND
                ? Phase.ASCEND : Phase.DESCEND;
        return new Step(session.phase, Outcome.ADVANCED,
                "aligned; starting " + session.direction);
    }

    private Step traverse(Session session) {
        if (corridorOccupied(session)) {
            return safeExit(session, "corridor became occupied during traversal");
        }
        GridPos destination = session.direction == Direction.ASCEND
                ? session.plan.top() : session.plan.bottom();
        if (session.probe.isOccupiedByOther(session.access.accessId(), destination)) {
            return safeExit(session, "destination occupied during traversal");
        }
        session.phase = Phase.EXIT;
        return new Step(session.phase, Outcome.ADVANCED,
                "vertical traversal done; reaching exit");
    }

    private Step exit(Session session) {
        if (!session.probe.isStandClear(session.plan.exitStand())
                || session.probe.isOccupiedByOther(
                        session.access.accessId(), session.plan.exitStand())) {
            return safeExit(session, "exit stand collision/occupancy");
        }
        session.phase = Phase.INTERACT_STAND;
        return new Step(session.phase, Outcome.ADVANCED, "exit stand reached");
    }

    private Step interactionStand(Session session) {
        if (!session.probe.isStandClear(session.plan.interactionStand())
                || session.probe.isOccupiedByOther(
                        session.access.accessId(), session.plan.interactionStand())) {
            return safeExit(session, "interaction stand collision/occupancy");
        }
        session.phase = Phase.COMPLETE;
        session.complete = true;
        safeExitsByTaskAndAccess.remove(recoveryKey(session.token, session.access));
        return new Step(session.phase, Outcome.COMPLETE, "interaction stand reached");
    }

    private Step safeExit(Session session, String reason) {
        int safeExits = safeExitsByTaskAndAccess.merge(
                recoveryKey(session.token, session.access), 1, Integer::sum);
        session.safeExits = safeExits;
        session.safeExited = true;
        session.failure = reason;
        session.phase = Phase.SAFE_EXIT;
        session.safePosition = NavVec.centerOf(session.plan.entryStand());
        return new Step(session.phase, Outcome.SAFE_EXITED,
                reason + "; returned to safe stand " + session.plan.entryStand()
                        + " (safe exit " + safeExits + "/" + maxSafeRecoveries + ")");
    }

    private static String recoveryKey(ClaimToken token, TemporaryAccess access) {
        return token.taskId() + "|" + access.accessId();
    }

    private boolean corridorOccupied(Session session) {
        for (TemporaryAccess.Cell cell : session.access.cells()) {
            if (session.probe.isOccupiedByOther(session.access.accessId(), cell.pos())) {
                return true;
            }
        }
        return false;
    }

    private static void validateDirection(Plan plan, Direction direction) {
        if (direction == Direction.ASCEND) {
            if (plan.entryStand().y() > plan.bottom().y() + 1
                    || plan.exitStand().y() < plan.top().y() - 1) {
                throw new RejectedException(RejectReason.BAD_DIRECTION,
                        "ASCEND entry must be at the bottom and exit at the top");
            }
        } else {
            if (plan.entryStand().y() < plan.top().y() - 1
                    || plan.exitStand().y() > plan.bottom().y() + 1) {
                throw new RejectedException(RejectReason.BAD_DIRECTION,
                        "DESCEND entry must be at the top and exit at the bottom");
            }
        }
    }
}
