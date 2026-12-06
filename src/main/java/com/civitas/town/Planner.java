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
        RandomSource random = level.getRandom();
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
                int facing = facingStreet(town, cx, cz, type);
                for (int turn = 0; turn < 4; turn++) {
                    int useFacing = (facing + turn) & 3;
                    int[] size = type.rotateSize(useFacing);
                    int originX = cx - size[0] / 2;
                    int originZ = cz - size[1] / 2;
                    int originY = TownStructures.resolveFloorY(level, type, originX, originZ, useFacing,
                            TownStructures.groundY(level, cx, cz));
                    if (!TownStructures.insideTerritory(town, type, originX, originZ, useFacing)) {
                        continue;
                    }
                    if (TownStructures.overlaps(town, type, originX, originY, originZ, useFacing,
                            rules.minDistanceBetweenBuildings(), null)) {
                        continue;
                    }
                    if (TownStructures.doorBlocked(town, type, originX, originY, originZ, useFacing)) {
                        continue;
                    }
                    double dx = originX + size[0] / 2.0 - town.center.getX();
                    double dz = originZ + size[1] / 2.0 - town.center.getZ();
                    double minHall = rules.minDistanceFromHall();
                    if (dx * dx + dz * dz < minHall * minHall) {
                        continue;
                    }
                    District district = DistrictManager.findDistrict(town,
                            originX + size[0] / 2, originZ + size[1] / 2);
                    if (!DistrictManager.policyAllows(town, type, district)) {
                        continue;
                    }
                    if (!TownStructures.flatEnough(level, type, originX, originY, originZ, useFacing,
                            rules.flatnessTolerance())) {
                        int graded = TownStructures.gradeBuildingPad(level, type, originX, originY, originZ, useFacing);
                        if (graded < 0) {
                            continue;
                        }
                        if (graded > 0) {
                            int again = TownStructures.groundY(level, cx, cz);
                            if (again > originY) {
                                originY = again;
                            }
                        }
                        if (!TownStructures.flatEnough(level, type, originX, originY, originZ, useFacing,
                                rules.flatnessTolerance())) {
                            continue;
                        }
                    }
                    if (!TownStructures.siteUsable(level, town, type, originX, originY, originZ, useFacing)) {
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
        if (candidates.isEmpty()) {
            return null;
        }
        candidates.sort(Comparator.comparingDouble(c -> c.score));
        Candidate best = candidates.get(0);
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
