package com.civitas.town;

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
        for (int distance = min; distance <= max; distance += 4) {
            for (int step = 0; step < 16; step++) {
                double angle = (Math.PI * 2.0D * step / 16.0D) + random.nextDouble() * 0.15D;
                int cx = town.center.getX() + (int) Math.round(Math.cos(angle) * distance);
                int cz = town.center.getZ() + (int) Math.round(Math.sin(angle) * distance);
                if (!level.hasChunkAt(new BlockPos(cx, town.center.getY(), cz))) {
                    continue;
                }
                int facing = facingTowards(town, cx, cz);
                for (int turn = 0; turn < 4; turn++) {
                    int useFacing = (facing + turn) & 3;
                    int[] size = type.rotateSize(useFacing);
                    int originX = cx - size[0] / 2;
                    int originZ = cz - size[1] / 2;
                    int originY = TownStructures.groundY(level, cx, cz);
                    if (!TownStructures.siteUsable(level, town, type, originX, originY, originZ, useFacing)) {
                        continue;
                    }
                    double score = distance;
                    if (type.storage()) {
                        score += Math.abs(distance - 10) * 0.7D;
                    }
                    if (type.housing() > 0) {
                        score += Math.abs(distance - 14) * 0.4D;
                    }
                    // Prefer sites near existing buildings without overlapping them.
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

    private static int facingTowards(Town town, int x, int z) {
        int dx = town.center.getX() - x;
        int dz = town.center.getZ() - z;
        if (Math.abs(dx) >= Math.abs(dz)) {
            return dx >= 0 ? 1 : 3;
        }
        return dz >= 0 ? 0 : 2;
    }

    private record Candidate(int x, int y, int z, int facing, double score) {
    }
}
