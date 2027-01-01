package com.civitas.ai.mc;

import java.util.ArrayList;
import java.util.List;

/**
 * Near, mid, then far search for logs and stone. A ring that already contains
 * a hit is not followed by a wider ring for that resource. Results are cached
 * so a town does not rescan every tick.
 */
public final class NewTownScan {
    public static final int NEAR = 24;
    public static final int MID = 56;
    public static final int FAR = 96;
    public static final int[] RINGS = {NEAR, MID, FAR};
    public static final int Y_SPAN = 8;
    public static final int CACHE_TICKS = 40;
    static final int EMPTY_FORAGE_TICKS = 400;
    public static final int EMPTY_RETRY_TICKS = 10;
    public static final int CAP = 24;

    public record Pos(int x, int y, int z) {
    }

    public interface Probe {
        boolean loaded(int x, int y, int z);

        boolean wood(int x, int y, int z);

        boolean rock(int x, int y, int z);
    }

    public static final class Memory {
        private final int emptyWoodHold;
        private final List<Pos> wood = new ArrayList<>();
        private final List<Pos> rock = new ArrayList<>();
        private long scannedAt = Long.MIN_VALUE;
        private int scans;
        private int woodRing;
        private int rockRing;
        private long woodHold = Long.MIN_VALUE;
        private long rockHold = Long.MIN_VALUE;

        public Memory() {
            this(CACHE_TICKS);
        }

        private Memory(int emptyWoodHold) {
            this.emptyWoodHold = emptyWoodHold;
        }

        // Only an exhausted near/mid/far search backs off. Held items,
        // depot stock and invalidated positive hits remain live every tick.
        static Memory forage() {
            return new Memory(EMPTY_FORAGE_TICKS);
        }

        public int scans() {
            return scans;
        }

        /** Drop cached misses so a later demand can walk the rings again. */
        public void reset() {
            wood.clear();
            rock.clear();
            scannedAt = Long.MIN_VALUE;
            scans = 0;
            woodRing = 0;
            rockRing = 0;
            woodHold = Long.MIN_VALUE;
            rockHold = Long.MIN_VALUE;
        }

        public Pos nearestWood(long now, int x, int y, int z, Probe probe) {
            refresh(now, x, y, z, probe);
            return nearest(wood, x, y, z);
        }

        public Pos nearestRock(long now, int x, int y, int z, Probe probe) {
            refresh(now, x, y, z, probe);
            return nearest(rock, x, y, z);
        }

        // Private to one worker and one requested species. Search around town but
        // rank by worker distance. A wood-only request never scans underground.
        Pos timber(long now, Pos center, Pos worker, Probe probe) {
            refresh(now, center.x(), center.y(), center.z(), probe, false);
            return nearest(wood, worker.x(), worker.y(), worker.z());
        }

        // Read-only species lookup over the shared wood cache. Refresh uses the
        // full probe so other species stay cached; only the match is filtered.
        Pos timberOf(long now, Pos center, Pos worker, Probe probe, java.util.function.Predicate<Pos> accept) {
            refresh(now, center.x(), center.y(), center.z(), probe, false);
            Pos best = null;
            int bestDistance = Integer.MAX_VALUE;
            for (Pos pos : wood) {
                if (!accept.test(pos)) continue;
                int distance = Math.max(Math.abs(pos.x() - worker.x()),
                        Math.max(Math.abs(pos.y() - worker.y()), Math.abs(pos.z() - worker.z())));
                if (distance < bestDistance) {
                    bestDistance = distance;
                    best = pos;
                }
            }
            return best;
        }

        private void refresh(long now, int x, int y, int z, Probe probe) {
            refresh(now, x, y, z, probe, true);
        }

        private void refresh(long now, int x, int y, int z, Probe probe, boolean includeRock) {
            if (scannedAt != Long.MIN_VALUE) {
                wood.removeIf(pos -> !probe.loaded(pos.x(), pos.y(), pos.z())
                        || !probe.wood(pos.x(), pos.y(), pos.z()));
                rock.removeIf(pos -> !probe.loaded(pos.x(), pos.y(), pos.z())
                        || !probe.rock(pos.x(), pos.y(), pos.z()));
            }
            boolean did = false;
            if (wood.isEmpty() && now >= woodHold) {
                search(x, y, z, probe, true, false);
                did = true;
                if (wood.isEmpty()) {
                    woodRing = (woodRing + 1) % RINGS.length;
                    woodHold = now + (woodRing == 0 ? emptyWoodHold : EMPTY_RETRY_TICKS);
                } else {
                    woodRing = 0;
                    woodHold = now;
                }
            }
            if (includeRock && rock.isEmpty() && now >= rockHold) {
                search(x, y, z, probe, false, true);
                did = true;
                if (rock.isEmpty()) {
                    rockRing = (rockRing + 1) % RINGS.length;
                    rockHold = now + (rockRing == 0 ? CACHE_TICKS : EMPTY_RETRY_TICKS);
                } else {
                    rockRing = 0;
                    rockHold = now;
                }
            }
            if (did) {
                scannedAt = now;
                scans++;
            }
        }

        private void search(int x, int y, int z, Probe probe, boolean needWood, boolean needRock) {
            int index = needWood ? woodRing : rockRing;
            int inner = index == 0 ? 0 : RINGS[index - 1];
            scan(x, y, z, inner, RINGS[index], probe, wood, rock, needWood, needRock);
        }
    }

    private NewTownScan() {
    }

    public static void collect(int ox, int oy, int oz, Probe probe, List<Pos> wood, List<Pos> rock) {
        int inner = 0;
        for (int ring : RINGS) {
            boolean needWood = wood.isEmpty();
            boolean needRock = rock.isEmpty();
            if (!needWood && !needRock) {
                return;
            }
            scan(ox, oy, oz, inner, ring, probe, wood, rock, needWood, needRock);
            inner = ring;
        }
    }

    private static void scan(int ox, int oy, int oz, int inner, int outer, Probe probe,
                             List<Pos> wood, List<Pos> rock, boolean needWood, boolean needRock) {
        for (int dx = -outer; dx <= outer; dx++) {
            for (int dz = -outer; dz <= outer; dz++) {
                int horizontal = Math.max(Math.abs(dx), Math.abs(dz));
                if (horizontal <= inner || horizontal > outer) {
                    continue;
                }
                for (int dy = -Y_SPAN; dy <= Y_SPAN; dy++) {
                    int x = ox + dx;
                    int y = oy + dy;
                    int z = oz + dz;
                    if (!probe.loaded(x, y, z)) {
                        continue;
                    }
                    if (needWood && wood.size() < CAP && probe.wood(x, y, z)) {
                        wood.add(new Pos(x, y, z));
                    }
                    if (needRock && rock.size() < CAP && probe.rock(x, y, z)) {
                        rock.add(new Pos(x, y, z));
                    }
                }
            }
        }
    }

    private static Pos nearest(List<Pos> cells, int x, int y, int z) {
        Pos best = null;
        int bestDistance = Integer.MAX_VALUE;
        for (Pos pos : cells) {
            int distance = Math.max(Math.abs(pos.x() - x),
                    Math.max(Math.abs(pos.y() - y), Math.abs(pos.z() - z)));
            if (distance < bestDistance) {
                bestDistance = distance;
                best = pos;
            }
        }
        return best;
    }
}
