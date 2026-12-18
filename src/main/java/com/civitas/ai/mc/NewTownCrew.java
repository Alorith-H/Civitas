package com.civitas.ai.mc;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Small, pure NEW crew work board for one construction site.
 *
 * <p>The first stage-3 slice coordinates at most two builders on mutually
 * independent direct-reachable steps of the current layer, plus one supplier
 * that responds to explicit material requests. Claims are exclusive per worker
 * and per step, carry a lease for unreachable workers, and are released when an
 * owner exits. No item is created here; material movement stays in the live
 * container adapter.</p>
 */
public final class NewTownCrew {
    public static final int MAX_BUILDERS = 2;
    public static final int MAX_DIRECT_STEP_Y = 3;
    public static final int CLAIM_LEASE_TICKS = 400;
    public static final int MAX_EVENTS = 256;

    public record StepView(int index, int x, int y, int z, boolean built) {
        public StepView {
            if (index < 0) {
                throw new IllegalArgumentException("step index must not be negative");
            }
        }
    }

    public record Event(long tick, String action, String actorId, int stepIndex,
                        int x, int y, int z, String itemId, int count, String detail) {
        public Event {
            action = action == null ? "" : action;
            actorId = actorId == null ? "" : actorId;
            itemId = itemId == null ? "" : itemId;
            detail = detail == null ? "" : detail;
        }
    }

    public static final class Claim {
        private final String workerId;
        private final int stepIndex;
        private final String itemId;
        private final int x;
        private final int y;
        private final int z;
        private final long claimedAt;
        private long leaseUntil;
        private int lastX;
        private int lastY;
        private int lastZ;

        private Claim(String workerId, int stepIndex, String itemId, int x, int y, int z,
                      long now, long leaseTicks) {
            this.workerId = workerId;
            this.stepIndex = stepIndex;
            this.itemId = itemId;
            this.x = x;
            this.y = y;
            this.z = z;
            this.claimedAt = now;
            this.leaseUntil = now + leaseTicks;
            this.lastX = x;
            this.lastY = y;
            this.lastZ = z;
        }

        public String workerId() {
            return workerId;
        }

        public int stepIndex() {
            return stepIndex;
        }

        public String itemId() {
            return itemId;
        }

        public int x() {
            return x;
        }

        public int y() {
            return y;
        }

        public int z() {
            return z;
        }

        public long claimedAt() {
            return claimedAt;
        }

        public long leaseUntil() {
            return leaseUntil;
        }
    }

    public static final class Board {
        private final String buildingId;
        private final Map<String, Claim> byWorker = new LinkedHashMap<>();
        private final Map<Integer, Claim> byStep = new LinkedHashMap<>();
        private final Map<String, Map<String, Integer>> requests = new LinkedHashMap<>();
        private final Set<String> knownItems = new LinkedHashSet<>();
        private final Set<String> shortageNotified = new LinkedHashSet<>();
        private final Deque<Event> events = new ArrayDeque<>();
        private long now;

        public Board(String buildingId) {
            this.buildingId = Objects.requireNonNull(buildingId, "buildingId");
        }

        public String buildingId() {
            return buildingId;
        }

        public synchronized void advanceTo(long tick) {
            now = Math.max(now, tick);
        }

        public synchronized Claim claim(String workerId, int stepIndex, String itemId,
                                        int x, int y, int z, long atTick, long leaseTicks) {
            if (workerId == null || workerId.isBlank() || stepIndex < 0
                    || itemId == null || itemId.isBlank()) {
                return null;
            }
            if (byWorker.containsKey(workerId) || byStep.containsKey(stepIndex)) {
                return null;
            }
            long lease = Math.max(1L, leaseTicks);
            Claim claim = new Claim(workerId, stepIndex, itemId, x, y, z, atTick, lease);
            byWorker.put(workerId, claim);
            byStep.put(stepIndex, claim);
            addEvent(new Event(atTick, "claimed", workerId, stepIndex, x, y, z,
                    itemId, 1, "lease=" + lease));
            return claim;
        }

        public synchronized Claim claimOf(String workerId) {
            return workerId == null ? null : byWorker.get(workerId);
        }

        public synchronized Claim ownerOf(int stepIndex) {
            return byStep.get(stepIndex);
        }

        public synchronized Set<Integer> claimedSteps() {
            return Set.copyOf(byStep.keySet());
        }

        public synchronized Set<String> workers() {
            return Set.copyOf(byWorker.keySet());
        }

        public synchronized int activeClaims() {
            return byWorker.size();
        }

        /** Keeps a moving worker's claim alive; a stationary unreachable worker is not renewed. */
        public synchronized void touch(String workerId, int x, int y, int z, long atTick, long leaseTicks) {
            Claim claim = byWorker.get(workerId);
            if (claim == null) {
                return;
            }
            if (claim.lastX != x || claim.lastY != y || claim.lastZ != z) {
                claim.lastX = x;
                claim.lastY = y;
                claim.lastZ = z;
                claim.leaseUntil = atTick + Math.max(1L, leaseTicks);
            }
        }

        /** Renews a claim while the worker is legitimately waiting for real supply. */
        public synchronized void hold(String workerId, long atTick, long leaseTicks) {
            Claim claim = byWorker.get(workerId);
            if (claim != null) {
                claim.leaseUntil = atTick + Math.max(1L, leaseTicks);
            }
        }

        public synchronized int expire(Collection<String> liveWorkers, long atTick) {
            Set<String> live = liveWorkers == null ? Set.of() : Set.copyOf(liveWorkers);
            List<Claim> expired = new ArrayList<>();
            for (Claim claim : byWorker.values()) {
                if (!live.contains(claim.workerId)) {
                    expired.add(claim);
                } else if (atTick >= claim.leaseUntil) {
                    expired.add(claim);
                }
            }
            for (Claim claim : expired) {
                releaseLocked(claim, live.contains(claim.workerId) ? "lease-expired" : "owner-exit", atTick);
            }
            return expired.size();
        }

        public synchronized Claim release(String workerId, String reason, long atTick) {
            Claim claim = byWorker.get(workerId);
            if (claim != null) {
                releaseLocked(claim, reason == null ? "released" : reason, atTick);
            }
            clearRequestsLocked(workerId);
            return claim;
        }

        public synchronized int releaseAll(String reason, long atTick) {
            List<Claim> claims = new ArrayList<>(byWorker.values());
            for (Claim claim : claims) {
                releaseLocked(claim, reason == null ? "released" : reason, atTick);
            }
            return claims.size();
        }

        public synchronized Claim completeStep(int stepIndex, String detail, long atTick) {
            Claim claim = byStep.get(stepIndex);
            if (claim == null) {
                return null;
            }
            return complete(claim.workerId, detail, atTick);
        }

        public synchronized Claim complete(String workerId, String detail, long atTick) {
            Claim claim = byWorker.get(workerId);
            if (claim == null) {
                return null;
            }
            byWorker.remove(workerId);
            byStep.remove(claim.stepIndex);
            clearRequestsLocked(workerId);
            addEvent(new Event(atTick, "placed", workerId, claim.stepIndex, claim.x, claim.y, claim.z,
                    claim.itemId, 1, detail == null ? "step-complete" : detail));
            return claim;
        }

        public synchronized void request(String workerId, String itemId, int count, long atTick) {
            if (workerId == null || workerId.isBlank() || itemId == null || itemId.isBlank() || count <= 0) {
                return;
            }
            knownItems.add(itemId);
            Map<String, Integer> byItem = requests.computeIfAbsent(itemId, ignored -> new LinkedHashMap<>());
            Integer previous = byItem.put(workerId, count);
            if (previous == null) {
                addEvent(new Event(atTick, "requested", workerId, claimStep(workerId), 0, 0, 0,
                        itemId, count, "demand=" + demandLocked(itemId)));
            }
        }

        public synchronized void clearRequest(String workerId, String itemId) {
            Map<String, Integer> byItem = requests.get(itemId);
            if (byItem == null) {
                return;
            }
            byItem.remove(workerId);
            if (byItem.isEmpty()) {
                requests.remove(itemId);
                shortageNotified.remove(itemId);
            }
        }

        /** True while the aggregate request for this item has not produced a mayor-facing notice. */
        public synchronized boolean shortageNoticePending(String itemId) {
            return itemId != null && !itemId.isBlank() && requests.containsKey(itemId)
                    && !shortageNotified.contains(itemId);
        }

        /** Records one deduplicated mayor-facing notice for the current aggregate item demand. */
        public synchronized boolean recordShortageNotice(String actorId, String itemId, int count, long atTick,
                                                          String detail) {
            if (itemId == null || itemId.isBlank() || !requests.containsKey(itemId)
                    || !shortageNotified.add(itemId)) {
                return false;
            }
            addEvent(new Event(atTick, "shortage-notice", actorId, -1, 0, 0, 0,
                    itemId, count, detail));
            return true;
        }

        public synchronized int demand(String itemId) {
            return demandLocked(itemId);
        }

        public synchronized Map<String, Integer> demand() {
            Map<String, Integer> result = new LinkedHashMap<>();
            for (String itemId : requests.keySet()) {
                result.put(itemId, demandLocked(itemId));
            }
            return Collections.unmodifiableMap(result);
        }

        public synchronized List<String> knownItems() {
            return List.copyOf(knownItems);
        }

        public synchronized void recordPickup(String actorId, String itemId, int count, long atTick) {
            addEvent(new Event(atTick, "source-picked", actorId, -1, 0, 0, 0,
                    itemId, count, "container->carry"));
        }

        public synchronized void recordSupply(String actorId, String itemId, int count, long atTick) {
            addEvent(new Event(atTick, "supplied", actorId, -1, 0, 0, 0,
                    itemId, count, "carry->site-chest"));
        }

        public synchronized List<Event> events() {
            return List.copyOf(events);
        }

        /** Returns and clears the diagnostic event queue for high-volume fixtures. */
        public synchronized List<Event> drainEvents() {
            if (events.isEmpty()) {
                return List.of();
            }
            List<Event> drained = List.copyOf(events);
            events.clear();
            return drained;
        }

        public synchronized String summary() {
            StringBuilder text = new StringBuilder("claims=").append(byWorker.size());
            text.append(" demand=").append(demand());
            text.append(" events=").append(events.size());
            return text.toString();
        }

        private int claimStep(String workerId) {
            Claim claim = byWorker.get(workerId);
            return claim == null ? -1 : claim.stepIndex;
        }

        private int demandLocked(String itemId) {
            Map<String, Integer> byItem = requests.get(itemId);
            if (byItem == null) {
                return 0;
            }
            int total = 0;
            for (int count : byItem.values()) {
                total += count;
            }
            return total;
        }

        private void releaseLocked(Claim claim, String reason, long atTick) {
            byWorker.remove(claim.workerId);
            byStep.remove(claim.stepIndex);
            clearRequestsLocked(claim.workerId);
            addEvent(new Event(atTick, "released", claim.workerId, claim.stepIndex, claim.x, claim.y, claim.z,
                    claim.itemId, 1, reason));
        }

        private void clearRequestsLocked(String workerId) {
            if (workerId == null) {
                return;
            }
            List<String> empty = new ArrayList<>();
            for (Map.Entry<String, Map<String, Integer>> entry : requests.entrySet()) {
                entry.getValue().remove(workerId);
                if (entry.getValue().isEmpty()) {
                    empty.add(entry.getKey());
                }
            }
            for (String itemId : empty) {
                requests.remove(itemId);
                shortageNotified.remove(itemId);
            }
        }

        private void addEvent(Event event) {
            events.addLast(event);
            while (events.size() > MAX_EVENTS) {
                events.removeFirst();
            }
        }
    }

    private NewTownCrew() {
    }

    /**
     * Returns up to {@code limit} unbuilt, unclaimed, support-ready steps in the
     * current layer. Steps are already ordered by increasing Y, so a layer
     * boundary ends the concurrent slice. Vertical dependencies are checked
     * against the whole blueprint rather than assumed from list adjacency.
     */
    public static List<Integer> availableSteps(List<StepView> steps, int placedIndex,
                                               Set<Integer> excluded, int limit) {
        if (steps == null || steps.isEmpty() || limit <= 0) {
            return List.of();
        }
        int start = Math.max(0, Math.min(placedIndex, steps.size() - 1));
        int layerY = steps.get(start).y();
        List<Integer> out = new ArrayList<>();
        for (int i = start; i < steps.size() && out.size() < limit; i++) {
            StepView step = steps.get(i);
            if (step.index() != i) {
                throw new IllegalArgumentException("step views must be indexed in build order");
            }
            if (step.y() != layerY) {
                break;
            }
            if (step.built() || (excluded != null && excluded.contains(step.index()))) {
                continue;
            }
            if (!supportReady(steps, i)) {
                continue;
            }
            out.add(step.index());
        }
        return List.copyOf(out);
    }

    /** A vertical support dependency is any lower unbuilt step in the same column. */
    public static boolean supportReady(List<StepView> steps, int index) {
        if (steps == null || index < 0 || index >= steps.size()) {
            return false;
        }
        StepView target = steps.get(index);
        for (StepView other : steps) {
            if (other.index() == target.index()) {
                continue;
            }
            if (other.x() == target.x() && other.z() == target.z()
                    && other.y() < target.y() && !other.built()) {
                return false;
            }
        }
        return true;
    }
}
