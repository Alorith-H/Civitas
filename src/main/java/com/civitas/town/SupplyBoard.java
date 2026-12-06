package com.civitas.town;

import com.civitas.data.BuildingType;
import com.civitas.data.CivitasData;
import com.civitas.data.JobType;
import com.civitas.entity.MaterialGatherer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;

import java.util.Iterator;
import java.util.UUID;

/**
 * Posts construction shortages to specialists when those jobs exist; otherwise
 * callers fall back to self-forage / field craft.
 */
public final class SupplyBoard {
    private SupplyBoard() {
    }

    public static boolean hasSpecialist(Town town, SupplyRequest.Kind kind) {
        String jobId = SupplyRequest.specialistJob(kind);
        if (jobId == null || town == null) {
            return false;
        }
        if (town.npcWorkers(jobId) <= 0) {
            return false;
        }
        return !town.completedWithJob(jobId).isEmpty();
    }

    public static BuildingInstance workplaceFor(Town town, SupplyRequest.Kind kind) {
        String jobId = SupplyRequest.specialistJob(kind);
        if (jobId == null) {
            return town.warehouse() != null ? town.warehouse() : town.townHall();
        }
        var list = town.completedWithJob(jobId);
        if (!list.isEmpty()) {
            return list.get(0);
        }
        JobType job = CivitasData.jobOrNull(jobId);
        if (job != null && job.building() != null) {
            BuildingInstance b = town.firstCompleted(job.building());
            if (b == null) {
                b = town.firstCompletedKind(BuildingType.kindOf(job.building()));
            }
            if (b != null) {
                return b;
            }
        }
        return town.warehouse() != null ? town.warehouse() : town.townHall();
    }

    /**
     * Ensure a live request exists for {@code itemId}. Returns true if a specialist
     * was available and the caller should wait (not DIY).
     */
    public static boolean requestIfSpecialist(ServerLevel level, Town town, String itemId, int amount,
                                             BuildingInstance site) {
        if (town == null || itemId == null || itemId.isBlank()) {
            return false;
        }
        SupplyRequest.Kind kind = SupplyRequest.kindForItem(itemId);
        if (!hasSpecialist(town, kind)) {
            return false;
        }
        // Already have an open request for this output?
        for (SupplyRequest existing : town.supplyRequests) {
            if (existing.status == SupplyRequest.Status.DONE) {
                continue;
            }
            if (itemId.equals(existing.outputItem)
                    || (kind == SupplyRequest.Kind.CHOP && isWoodChain(existing.outputItem, itemId))) {
                return true;
            }
        }
        String output = itemId;
        String input = MaterialGatherer.smeltInputOf(itemId);
        if (kind == SupplyRequest.Kind.CHOP) {
            // Specialists deliver logs; crafted goods are finished by DIY craft afterward.
            output = logForWoodItem(itemId);
            input = null;
        } else if (kind == SupplyRequest.Kind.MINE && input == null) {
            input = null;
        } else if (kind == SupplyRequest.Kind.SMELT) {
            input = MaterialGatherer.smeltInputOf(itemId);
        }
        SupplyRequest req = new SupplyRequest(UUID.randomUUID(), kind, output, input,
                Math.max(8, amount), site == null ? null : site.id);
        req.createdTick = level.getGameTime();
        BuildingInstance workplace = workplaceFor(town, kind);
        if (workplace != null) {
            req.workplaceId = workplace.id;
        }
        if (kind == SupplyRequest.Kind.SMELT) {
            req.status = SupplyRequest.Status.NEED_INPUT;
        } else {
            req.status = SupplyRequest.Status.OPEN;
        }
        town.supplyRequests.add(req);
        TownManager.markDirty(level);
        com.civitas.Civitas.LOGGER.info("Town {} supply request {} x{} -> {}",
                town.name, output, req.amount, label(kind));
        return true;
    }

    public static SupplyRequest claimNext(Town town, UUID citizenId, SupplyRequest.Kind kind) {
        if (town == null || citizenId == null) {
            return null;
        }
        for (SupplyRequest req : town.supplyRequests) {
            if (req.status == SupplyRequest.Status.DONE) {
                continue;
            }
            if (req.kind != kind) {
                continue;
            }
            if (req.claimedBy != null && !req.claimedBy.equals(citizenId)) {
                // Allow reclaim if claimer is gone.
                boolean alive = false;
                for (CitizenRecord record : town.citizens.values()) {
                    if (req.claimedBy.equals(record.entityId) && record.alive) {
                        alive = true;
                        break;
                    }
                }
                if (alive) {
                    continue;
                }
            }
            req.claimedBy = citizenId;
            if (req.status == SupplyRequest.Status.OPEN) {
                req.status = kind == SupplyRequest.Kind.SMELT
                        ? SupplyRequest.Status.NEED_INPUT : SupplyRequest.Status.PRODUCING;
            }
            return req;
        }
        return null;
    }

    public static SupplyRequest findClaimed(Town town, UUID citizenId) {
        if (town == null || citizenId == null) {
            return null;
        }
        for (SupplyRequest req : town.supplyRequests) {
            if (req.status != SupplyRequest.Status.DONE && citizenId.equals(req.claimedBy)) {
                return req;
            }
        }
        return null;
    }

    public static SupplyRequest nextHaulDelivery(Town town, ServerLevel level) {
        for (SupplyRequest req : town.supplyRequests) {
            if (req.status != SupplyRequest.Status.NEED_INPUT) {
                continue;
            }
            if (req.inputItem == null || req.inputItem.isBlank()) {
                continue;
            }
            if (TownStorage.countWarehouse(level, town, req.inputItem) > 0) {
                return req;
            }
        }
        return null;
    }

    public static SupplyRequest nextHaulPickup(Town town, ServerLevel level) {
        for (SupplyRequest req : town.supplyRequests) {
            if (req.status != SupplyRequest.Status.READY) {
                continue;
            }
            BuildingInstance workplace = req.workplaceId == null ? null : town.buildings.get(req.workplaceId);
            if (workplace == null) {
                workplace = workplaceFor(town, req.kind);
            }
            if (req.siteId != null) {
                BuildingInstance site = town.buildings.get(req.siteId);
                if (site != null && TownStorage.countSite(level, site, req.outputItem) >= req.amount) {
                    req.status = SupplyRequest.Status.DONE;
                    continue;
                }
            }
            if (workplace != null && TownStorage.countBuilding(level, workplace, req.outputItem) > 0) {
                return req;
            }
            if (req.siteId == null && TownStorage.countWarehouse(level, town, req.outputItem) >= req.amount) {
                req.status = SupplyRequest.Status.DONE;
            }
        }
        return null;
    }

    public static void pruneDone(Town town) {
        if (town == null) {
            return;
        }
        Iterator<SupplyRequest> it = town.supplyRequests.iterator();
        int kept = 0;
        while (it.hasNext()) {
            SupplyRequest req = it.next();
            if (req.status == SupplyRequest.Status.DONE) {
                it.remove();
            } else if (++kept > 32) {
                it.remove();
            }
        }
    }

    private static boolean isWoodChain(String a, String b) {
        return logForWoodItem(a).equals(logForWoodItem(b));
    }

    public static String logForWoodItem(String itemId) {
        if (itemId == null) {
            return "minecraft:oak_log";
        }
        ResourceLocation id = ResourceLocation.tryParse(itemId);
        String path = id == null ? itemId : id.getPath();
        if (path.endsWith("_log") || path.endsWith("_stem")) {
            return itemId;
        }
        if (path.equals("stick")) {
            return "minecraft:oak_log";
        }
        String wood = "oak";
        if (path.startsWith("dark_oak")) {
            wood = "dark_oak";
        } else {
            int cut = path.indexOf('_');
            if (cut > 0) {
                String prefix = path.substring(0, cut);
                if (prefix.equals("oak") || prefix.equals("spruce") || prefix.equals("birch")
                        || prefix.equals("jungle") || prefix.equals("acacia") || prefix.equals("mangrove")
                        || prefix.equals("cherry")) {
                    wood = prefix;
                }
            }
        }
        return "minecraft:" + wood + "_log";
    }

    private static String label(SupplyRequest.Kind kind) {
        return switch (kind) {
            case SMELT -> "熔炼工";
            case CHOP -> "伐木工";
            case MINE -> "矿工";
            case CRAFT -> "自行合成";
        };
    }

    private static String shortName(String itemId) {
        ResourceLocation id = ResourceLocation.tryParse(itemId);
        return id == null ? itemId : id.getPath();
    }
}
