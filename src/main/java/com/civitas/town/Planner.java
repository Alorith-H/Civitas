package com.civitas.town;

import com.civitas.city.District;
import com.civitas.city.DistrictManager;
import com.civitas.data.BuildingType;
import com.civitas.data.CivitasData;
import com.civitas.data.PlanningRules;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/** Finds a legal site for a requested building type. */
public final class Planner {
    private Planner() {
    }

    public static Proposal propose(ServerLevel level, Town town, BuildingType type, String reason) {
        PlanningRules rules = CivitasData.rules();
        int min = Math.max(rules.minDistanceFromHall(), 8);
        int max = Math.max(min + 4, town.radius - 3);
        List<Candidate> candidates = new ArrayList<>();
        // World reads are shared only within this synchronous search.
        var heights = new java.util.HashMap<Long, Integer>();
        long started = System.nanoTime();
        RandomSource random = level.getRandom();
        if (BuildingType.isKind(type.id(), "farm")) return findField(level, town, type, reason, heights);
        // Denser rings and angles so outer-ring gaps still get tried.
        for (int distance = min; distance <= max; distance += 2) {
            int steps = 12 + Math.min(24, distance);
            for (int step = 0; step < steps; step++) {
                double angle = (Math.PI * 2.0D * step / steps) + random.nextDouble() * 0.12D;
                int cx = town.center.getX() + (int) Math.round(Math.cos(angle) * distance);
                int cz = town.center.getZ() + (int) Math.round(Math.sin(angle) * distance);
                if (!level.hasChunkAt(new BlockPos(cx, town.center.getY(), cz))) {
                    continue;
                }
                // Every rotation is centered on the same district coordinate.
                District district = DistrictManager.findDistrict(town, cx, cz);
                if (!DistrictManager.policyAllows(town, type, district)) continue;
                int facing = facingStreet(town, cx, cz, type);
                for (int turn = 0; turn < 4; turn++) {
                    int useFacing = (facing + turn) & 3;
                    int[] size = type.rotateSize(useFacing);
                    int originX = cx - size[0] / 2;
                    int originZ = cz - size[1] / 2;
                    if (!TownStructures.insideTerritory(town, type, originX, originZ, useFacing)) {
                        continue;
                    }
                    if (!TownStructures.surfaceFits(level, type, originX, null, originZ, useFacing,
                            rules.flatnessTolerance())) continue;
                    int originY = TownStructures.resolveFloorY(level, type, originX, originZ, useFacing,
                                TownStructures.groundY(level, cx, cz), heights);
                    if (originY == Integer.MIN_VALUE) continue;
                    if (!TownStructures.flatEnough(level, type, originX, originY, originZ, useFacing,
                            rules.flatnessTolerance())) continue;
                    if (!TownStructures.siteClear(town, type, originX, originY, originZ, useFacing)) {
                        continue;
                    }
                    double score = zoneScore(town, type, cx, cz, distance);
                    BuildingInstance anchor = type.storage() ? town.townHall()
                            : type.foodSource() ? town.warehouse() : town.townHall();
                    if (anchor != null) {
                        score += Math.sqrt(anchor.corePos().distSqr(new BlockPos(cx, originY, cz))) * 0.15D;
                    }
                    score += random.nextDouble() * 2.0D;
                    candidates.add(new Candidate(originX, originY, originZ, useFacing, score));
                }
            }
        }
        com.civitas.Civitas.LOGGER.debug("Planning {} columns={} candidates={} ms={}", type.id(), heights.size(),
                candidates.size(), (System.nanoTime() - started) / 1e6);
        if (candidates.isEmpty()) {
            return null;
        }
        candidates.sort(Comparator.comparingDouble(c -> c.score));
        Candidate best = candidates.stream().filter(c -> TownStructures.gradeable(level, type, c.x, c.z, c.facing))
                .findFirst().orElse(null);
        if (best == null) return null;
        Proposal proposal = new Proposal(UUID.randomUUID(), type.id(), best.x, best.y, best.z,
                best.facing, reason, level.getGameTime());
        proposal.materials.putAll(type.buildMaterials());
        return proposal;
    }

    // Each row of the scan is a shifted permutation of all x coordinates.
    // Spread successive samples across the territory, including narrow gaps between rings.
    static int fieldIndex(int cursor, int width) {
        int x = cursor % width;
        int z = (cursor / width + x * 17) % width;
        return z * width + x;
    }

    private static Proposal findField(ServerLevel level, Town town, BuildingType type, String reason,
                                      java.util.Map<Long, Integer> heights) {
        int width = 2 * town.radius + 1;
        int total = width * width;
        int start = town.farmSearchCursor % total;
        int end = Math.min(total, start + 384);
        town.farmSearchCursor = end % total;
        boolean allowed = false, loaded = false, dry = false;
        Candidate best = null;
        int options = 0;
        for (int i = start; i < end && options < 8; i++) {
            int index = fieldIndex(i, width);
            int x = town.center.getX() + index % width - town.radius;
            int z = town.center.getZ() + index / width - town.radius;
            if (!DistrictManager.policyAllows(town, type, DistrictManager.findDistrict(town, x, z))) continue;
            int facing = facingStreet(town, x, z, type);
            for (int turn = 0; turn < 4; turn++) {
                int f = (facing + turn) & 3;
                int[] size = type.rotateSize(f);
                int ox = x - size[0] / 2, oz = z - size[1] / 2;
                if (!TownStructures.insideTerritory(town, type, ox, oz, f)) continue;
                allowed = true;
                if (!level.hasChunksAt(ox, oz, ox + size[0] - 1, oz + size[1] - 1)) continue;
                loaded = true;
                int y = TownStructures.farmFloor(level, type, ox, oz, f, heights);
                if (y == Integer.MIN_VALUE) continue;
                dry = true;
                if (!TownStructures.siteClear(town, type, ox, y, oz, f)) continue;
                int distance = (int) Math.hypot(x - town.center.getX(), z - town.center.getZ());
                double score = zoneScore(town, type, x, z, distance);
                if (town.warehouse() != null)
                    score += Math.sqrt(town.warehouse().corePos().distSqr(new BlockPos(x, y, z))) * 0.15;
                if (best == null || score < best.score) best = new Candidate(ox, y, oz, f, score);
                options++;
                break;
            }
        }
        if (best == null) {
            town.farmSearchHint = "农场本批未选中，" + (!allowed ? "检查生产分区与边界"
                    : !loaded ? "请靠近地块加载区块" : !dry ? "请留干燥缓坡，清除障碍"
                    : "请避开入口和建筑，留足间距") + "，将继续找地";
            return null;
        }
        town.farmSearchHint = "";
        Proposal proposal = new Proposal(UUID.randomUUID(), type.id(), best.x, best.y, best.z,
                best.facing, reason, level.getGameTime());
        proposal.materials.putAll(type.buildMaterials());
        return proposal;
    }

    /** Doors face the east-west main street in front of the hall. */
    private static int facingStreet(Town town, int x, int z, BuildingType type) {
        int[] street = TownStructures.mainStreet(town);
        String kind = type.kind();
        if ("mine".equals(kind) || "lumber_camp".equals(kind)) {
            return z <= town.center.getZ() ? 0 : 2;
        }
        return z >= street[1] ? 2 : 0;
    }

    private static double zoneScore(Town town, BuildingType type, int x, int z, int distance) {
        int[] street = TownStructures.mainStreet(town);
        String kind = type.kind();
        double score = Math.abs(z - street[1]);
        if (type.housing() > 0 || "housing".equals(type.category()) || "lodging".equals(type.category())) {
            // Row of houses on the far side of the street.
            score += Math.abs(z - (street[1] + 8)) * 0.8D;
            score += Math.abs(x - town.center.getX()) * 0.05D;
        } else if (type.storage() || "market".equals(kind) || "town_hall".equals(kind)) {
            score += distance * 0.4D;
        } else if (type.foodSource() || "farm".equals(kind)) {
            score += Math.abs(distance - 28) * 0.3D;
        } else if ("mine".equals(kind) || "lumber_camp".equals(kind)) {
            // Noisy work stays north of the hall, away from the house row.
            score += z < town.center.getZ() ? distance * 0.15D : 40.0D + distance;
        } else {
            score += distance * 0.2D;
        }
        return score;
    }

    private record Candidate(int x, int y, int z, int facing, double score) {
    }
}
