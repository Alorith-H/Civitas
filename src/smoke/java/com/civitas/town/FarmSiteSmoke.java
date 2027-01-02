package com.civitas.town;

import com.civitas.data.BuildingType;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

/** Flat isolated world. Only the completed hall and empty warehouse are fixtures. */
public final class FarmSiteSmoke {
    private FarmSiteSmoke() {}

    public static void run(ServerLevel level, Town town, ServerPlayer player) {
        check(town.buildings.size() == 2 && TownManager.foodCount(level, town) == 0, "prerequisites");
        check(!CitizenMigration.immigrationEligible(level, town), "immigration without food");
        int treasury = town.treasuryYuan;
        TownManager.maybePlan(level, town);
        check(town.proposals.size() == 1, "no proposal: " + town.plannerStatus);
        var original = town.proposalList().getFirst();
        check(BuildingType.isKind(original.typeId, "farm"), "unexpected priority " + original.typeId);
        int radius = town.radius;
        town.radius = 8; // No farm fits. The old approval must not commit.
        check(!TownManager.approveProposal(town, original.id, player, false, level)
                && town.proposals.get(original.id) == original && town.findingFarmSite()
                && town.buildings.size() == 2 && town.treasuryYuan == treasury, "lost blocked proposal");
        town.radius = radius;
        TownStructures.removePreview(level, original);
        original.originY++; // Simulate a stale survey, without editing any terrain.
        TownStructures.placePreview(level, original);
        check(!TownManager.approveProposal(town, original.id, player, false, level)
                && town.proposals.size() == 1 && town.buildings.size() == 2
                && town.treasuryYuan == treasury, "changed site auto-approved");
        var revised = town.proposalList().getFirst();
        check(!original.id.equals(revised.id) && revised.typeId.equals(original.typeId)
                && revised.materials.equals(original.materials), "not re-surveyed");
        check(!TownManager.approveProposal(town, original.id, player, false, level), "stale approval");
        check(TownManager.approveProposal(town, revised.id, player, false, level), "fresh approval");
        check(!TownManager.approveProposal(town, revised.id, player, false, level), "duplicate approval");
        var field = town.buildings.values().stream().filter(b -> b.typeId.equals(revised.typeId)).findFirst().orElseThrow();
        check(town.buildings.size() == 3 && town.proposals.isEmpty() && field.placedSteps == 0
                && field.paidMaterials.isEmpty() && !field.isOperational() && town.treasuryYuan == treasury
                && TownManager.foodCount(level, town) == 0, "phantom food or materials");
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
