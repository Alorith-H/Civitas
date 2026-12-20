package com.civitas.ai.mc;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Pure multi-site demand and haul-route bookkeeping for the NEW executor.
 *
 * <p>This board never creates, reserves or moves real items. World containers
 * remain authoritative: the live layer extracts an item only when a dedicated
 * hauler reaches a warehouse container, and deposits only into the site chest
 * named by the active route. The board supplies deterministic site ordering,
 * fair round-robin choice during shortages, restart route recovery, and bounded
 * diagnostics for the real-client acceptance fixture.</p>
 */
public final class NewTownLogistics {
    public static final int MAX_EVENTS = 512;
    /** High-volume mine diagnostics use a separate bounded queue and never evict site route evidence. */
    public static final int MAX_MINE_EVENTS = 4096;

    public record Need(String siteId, String itemId, int count) {
        public Need {
            siteId = siteId == null ? "" : siteId;
            itemId = itemId == null ? "" : itemId;
            count = Math.max(0, count);
        }

        public boolean valid() {
            return !siteId.isBlank() && !itemId.isBlank() && count > 0;
        }
    }

    public record Route(String siteId, String itemId, int count) {
        public Route {
            siteId = siteId == null ? "" : siteId;
            itemId = itemId == null ? "" : itemId;
            count = Math.max(0, count);
        }

        public boolean valid() {
            return !siteId.isBlank() && !itemId.isBlank() && count > 0;
        }
    }

    public record Event(long tick, String action, String siteId, String actorId,
                        String itemId, int count, int x, int y, int z, String detail) {
        public Event {
            action = action == null ? "" : action;
            siteId = siteId == null ? "" : siteId;
            actorId = actorId == null ? "" : actorId;
            itemId = itemId == null ? "" : itemId;
            count = Math.max(0, count);
            detail = detail == null ? "" : detail;
        }
    }

    public static final class Board {
        private final String townId;
        private String lastSiteId = "";
        private final Map<String, Route> routes = new LinkedHashMap<>();
        private final Map<String, Long> routeBlockedSince = new LinkedHashMap<>();
        private final Map<String, RouteProgress> routeProgress = new LinkedHashMap<>();
        private final Map<String, String> siteBuilders = new LinkedHashMap<>();
        private final Set<String> openRequests = new LinkedHashSet<>();
        private final Set<String> shortageNotified = new LinkedHashSet<>();
        private final Deque<Event> events = new ArrayDeque<>();
        private final Deque<Event> mineEvents = new ArrayDeque<>();

        private static final class RouteProgress {
            int x;
            int y;
            int z;
            long lastProgress;

            RouteProgress(int x, int y, int z, long lastProgress) {
                this.x = x;
                this.y = y;
                this.z = z;
                this.lastProgress = lastProgress;
            }
        }

        public Board(String townId) {
            this.townId = townId == null ? "" : townId;
        }

        public String townId() {
            return townId;
        }

        /**
         * Chooses one demand for the next haul, cycling past previously served
         * sites. The returned count is still only a request; the caller must
         * extract the real items before recording a pickup route.
         */
        public synchronized Need choose(Collection<Need> needs, Map<String, Integer> stock, int unit) {
            if (needs == null || needs.isEmpty()) {
                return null;
            }
            int needUnit = Math.max(1, unit);
            Map<String, Need> eligible = new TreeMap<>();
            for (Need need : needs) {
                if (need == null || !need.valid() || need.count() < needUnit) {
                    continue;
                }
                if (stock == null || stock.getOrDefault(need.itemId(), 0) < needUnit) {
                    continue;
                }
                eligible.putIfAbsent(need.siteId(), need);
            }
            if (eligible.isEmpty()) {
                return null;
            }
            String chosen = null;
            String after = lastSiteId == null ? "" : lastSiteId;
            if (!after.isBlank()) {
                for (String siteId : eligible.keySet()) {
                    if (siteId.compareTo(after) > 0) {
                        chosen = siteId;
                        break;
                    }
                }
            }
            if (chosen == null) {
                chosen = eligible.keySet().iterator().next();
            }
            return eligible.get(chosen);
        }

        public synchronized String assignedBuilder(String siteId) {
            return siteId == null ? null : siteBuilders.get(siteId);
        }

        public synchronized void assignBuilder(String siteId, String builderId) {
            if (siteId == null || siteId.isBlank() || builderId == null || builderId.isBlank()) {
                return;
            }
            siteBuilders.put(siteId, builderId);
        }

        public synchronized void clearBuilderAssignment(String siteId) {
            if (siteId != null) {
                siteBuilders.remove(siteId);
            }
        }

        public synchronized Route route(String actorId) {
            return actorId == null ? null : routes.get(actorId);
        }

        public synchronized Map<String, Route> activeRoutes() {
            return Map.copyOf(routes);
        }

        /** Reattaches a persisted hauler inventory item to a real active site need after restart. */
        public synchronized Route recoverRoute(String actorId, String itemId, Collection<Need> needs) {
            if (actorId == null || actorId.isBlank() || itemId == null || itemId.isBlank() || needs == null) {
                return null;
            }
            List<Need> matching = new ArrayList<>();
            for (Need need : needs) {
                if (need != null && need.valid() && itemId.equals(need.itemId())) {
                    matching.add(need);
                }
            }
            Need chosen = choose(matching, Map.of(itemId, 1), 1);
            if (chosen == null) {
                return null;
            }
            Route route = new Route(chosen.siteId(), itemId, 1);
            routes.put(actorId, route);
            routeBlockedSince.remove(actorId);
            routeProgress.remove(actorId);
            lastSiteId = route.siteId();
            addEvent(new Event(0L, "carry-recovered", chosen.siteId(), actorId, itemId, 1,
                    0, 0, 0, "restored-from-real-inventory"));
            return route;
        }

        public synchronized void pickedUp(String actorId, String siteId, String itemId, int count,
                                           long tick, int x, int y, int z, String detail) {
            Route route = new Route(siteId, itemId, count);
            if (actorId == null || actorId.isBlank() || !route.valid()) {
                return;
            }
            routes.put(actorId, route);
            routeBlockedSince.remove(actorId);
            routeProgress.remove(actorId);
            lastSiteId = route.siteId();
            addEvent(new Event(tick, "picked-up", route.siteId(), actorId, route.itemId(), route.count(),
                    x, y, z, detail));
        }

        public synchronized void delivered(String actorId, String siteId, String itemId, int count,
                                           long tick, int x, int y, int z, String detail) {
            if (actorId != null) {
                routes.remove(actorId);
                routeBlockedSince.remove(actorId);
                routeProgress.remove(actorId);
            }
            addEvent(new Event(tick, "delivered", siteId, actorId, itemId, count, x, y, z, detail));
        }

        public synchronized void clearRoute(String actorId) {
            if (actorId != null) {
                routes.remove(actorId);
                routeBlockedSince.remove(actorId);
                routeProgress.remove(actorId);
            }
        }

        /** Advances arrival-progress tracking while a real route is making its way to its chest. */
        public synchronized boolean routeProgressStalled(String actorId, int x, int y, int z,
                                                         long tick, long stallTicks) {
            if (actorId == null || actorId.isBlank()) {
                return false;
            }
            RouteProgress progress = routeProgress.get(actorId);
            if (progress == null) {
                routeProgress.put(actorId, new RouteProgress(x, y, z, tick));
                return false;
            }
            if (progress.x != x || progress.y != y || progress.z != z) {
                progress.x = x;
                progress.y = y;
                progress.z = z;
                progress.lastProgress = tick;
                return false;
            }
            return tick - progress.lastProgress >= Math.max(1L, stallTicks);
        }

        /** Tracks a real route whose destination became inaccessible; returns true after the grace lease. */
        public synchronized boolean routeBlocked(String actorId, String siteId, String itemId, long tick,
                                                 int x, int y, int z, long graceTicks) {
            if (actorId == null || actorId.isBlank()) {
                return false;
            }
            Long since = routeBlockedSince.get(actorId);
            if (since == null) {
                routeBlockedSince.put(actorId, tick);
                addEvent(new Event(tick, "delivery-blocked", siteId, actorId, itemId, 1,
                        x, y, z, "grace=" + Math.max(1L, graceTicks)));
                return false;
            }
            return tick - since >= Math.max(1L, graceTicks);
        }

        public synchronized void clearBlocked(String actorId) {
            if (actorId != null) {
                routeBlockedSince.remove(actorId);
            }
        }

        /** Clears a route after its real carried item was returned to a real warehouse container. */
        public synchronized void returned(String actorId, String siteId, String itemId, int count,
                                          long tick, int x, int y, int z, String detail) {
            if (actorId != null) {
                routes.remove(actorId);
                routeBlockedSince.remove(actorId);
                routeProgress.remove(actorId);
            }
            addEvent(new Event(tick, "returned", siteId, actorId, itemId, count, x, y, z, detail));
        }

        public synchronized void request(String actorId, String siteId, String itemId, int count,
                                         long tick, int x, int y, int z, String detail) {
            String key = (siteId == null ? "" : siteId) + "|" + (itemId == null ? "" : itemId);
            if (count <= 0 || !openRequests.add(key)) {
                return;
            }
            addEvent(new Event(tick, "requested", siteId, actorId, itemId, count, x, y, z, detail));
        }

        public synchronized void clearRequest(String siteId, String itemId) {
            String key = (siteId == null ? "" : siteId) + "|" + (itemId == null ? "" : itemId);
            openRequests.remove(key);
            shortageNotified.remove(key);
        }

        /** True while this exact site item request has not yet produced a mayor-facing notice. */
        public synchronized boolean shortageNoticePending(String siteId, String itemId) {
            if (siteId == null || siteId.isBlank() || itemId == null || itemId.isBlank()) {
                return false;
            }
            String key = siteId + "|" + itemId;
            return openRequests.contains(key) && !shortageNotified.contains(key);
        }

        /** Records one deduplicated mayor-facing notice for an already open site request. */
        public synchronized boolean recordShortageNotice(String siteId, String actorId, String itemId,
                                                          int count, long tick, int x, int y, int z,
                                                          String detail) {
            if (siteId == null || siteId.isBlank() || itemId == null || itemId.isBlank()) {
                return false;
            }
            String key = siteId + "|" + itemId;
            if (!openRequests.contains(key) || !shortageNotified.add(key)) {
                return false;
            }
            addEvent(new Event(tick, "shortage-notice", siteId, actorId, itemId, count, x, y, z, detail));
            return true;
        }

        public synchronized void note(String action, String siteId, String actorId, String itemId,
                                      int count, long tick, int x, int y, int z, String detail) {
            if (action == null || action.isBlank()) {
                return;
            }
            addEvent(new Event(tick, action, siteId, actorId, itemId, count, x, y, z, detail));
        }

        /** Records the dedicated mine production leg without consuming the site board's bounded event history. */
        public synchronized void noteMine(String action, String actorId, String itemId, int count,
                                          long tick, int x, int y, int z, String detail) {
            if (action == null || action.isBlank()) {
                return;
            }
            mineEvents.addLast(new Event(tick, action, "", actorId, itemId, count, x, y, z, detail));
            while (mineEvents.size() > MAX_MINE_EVENTS) {
                mineEvents.removeFirst();
            }
        }

        public synchronized List<Event> mineEvents() {
            return List.copyOf(mineEvents);
        }

        public synchronized List<Event> drainMineEvents() {
            if (mineEvents.isEmpty()) {
                return List.of();
            }
            List<Event> copy = List.copyOf(mineEvents);
            mineEvents.clear();
            return copy;
        }

        public synchronized List<Event> events() {
            return List.copyOf(events);
        }

        public synchronized List<Event> drainEvents() {
            if (events.isEmpty()) {
                return List.of();
            }
            List<Event> copy = List.copyOf(events);
            events.clear();
            return copy;
        }

        private void addEvent(Event event) {
            events.addLast(event);
            while (events.size() > MAX_EVENTS) {
                events.removeFirst();
            }
        }
    }

    private NewTownLogistics() {
    }
}
