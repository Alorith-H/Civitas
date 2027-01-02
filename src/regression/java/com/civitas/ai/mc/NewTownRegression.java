package com.civitas.ai.mc;

import com.civitas.ai.build.TargetKeyLockTable;
import com.civitas.ai.core.ControlMode;
import com.civitas.ai.core.TargetKey;
import com.civitas.ai.mc.build.McBuildLedger;
import com.civitas.ai.mc.build.McBuildPhases;
import com.civitas.ai.mc.nav.McNavPace;
import com.civitas.ai.mc.need.McNeedLedger;
import com.civitas.ai.mc.settle.McSettleSession;
import com.civitas.ai.supply.OwnerRegistry;
import com.civitas.entity.CitizenBlocks;
import com.civitas.town.TownStructures;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;

/**
 * A freshly founded town has empty chests. Switching it to NEW and ticking
 * must claim citizens, open the site on the activity stack, walk someone to a
 * tree, craft the missing planks, and place one block. No place or haul API
 * is called from this test.
 */
public final class NewTownRegression {
    private NewTownRegression() {
    }

    public static void run() {
        scaffoldColumnAvoidsBlueprintHeadConflict();
        legacyTickLeavesTheTownAlone();
        dedicatedLumberjackGate();
        newTickBuildsFromABareSite();
        farTreesAreFoundPastTheOldRadius();
        groundIsClearedAndFilledBeforePlacement();
        unassignedResidentsRemainAvailable();
        clearingUsesLiveReach();
        rawBatchReachesBuilder();
        builderKeepsShopBatchOnReload();
        shopBuilderClearsHallPerimeter();
        decorativeStoneYardRotatesWithTheHut();
        spruceNurseryConsumesBothSpecies();
        splitSpruceStock();
        suppliedBoardsPreserveBuildingLogs();
        stairBatchWithoutDepot();
        oneBenchWithoutDepot();
        String cutter = "minecraft:stonecutter";
        assert NewTownLive.mayYieldForIron(cutter, true, false, false, false);
        assert !NewTownLive.mayYieldForIron(cutter, false, false, false, false);
        assert !NewTownLive.mayYieldForIron(cutter, true, true, false, false);
        assert !NewTownLive.mayYieldForIron(cutter, true, false, true, false);
        assert !NewTownLive.mayYieldForIron(cutter, true, false, false, true);
        assert !NewTownLive.mayYieldForIron("minecraft:torch", true, false, false, false);
        var kilnCrew = Fixture.founded();
        var kilnWorker = kilnCrew.builder("lin");
        var spare = kilnCrew.builder("su");
        kilnWorker.give(NewTownBrain.COBBLE, 3);
        kilnWorker.give("minecraft:oak_log", 1);
        assert NewTownBrain.cutterStock(kilnWorker) > NewTownBrain.cutterStock(spare);
        spare.give("minecraft:stone", 3);
        assert NewTownBrain.cutterStock(spare) > NewTownBrain.cutterStock(kilnWorker);
        assert NewTownBrain.COBBLE.equals(NewTownBrain.stairInput("minecraft:cobblestone_stairs"));
        assert "minecraft:oak_planks".equals(NewTownBrain.stairInput("minecraft:oak_stairs"));
        assert NewTownBrain.stairInput("minecraft:stone_stairs") == null;
        assert NewTownBrain.stickFuel(200, 100, 2) == 2;
        assert NewTownBrain.stickFuel(201, 100, 3) == 3;
        assert NewTownBrain.stickFuel(200, 100, 1) == 0;
        assert NewTownBrain.stickFuel(200, 0, 64) == 0;
        entranceRepairAccounting();
        assert NewTownBrain.canPrune(false, 3, true, true);
        assert NewTownBrain.canPrune(false, 2, true, true);
        assert !NewTownBrain.canPrune(true, 7, true, true);
        assert !NewTownBrain.canPrune(false, 1, true, true);
        assert !NewTownBrain.canPrune(false, 4, false, true);
        assert !NewTownBrain.canPrune(false, 4, true, false);
        wildPatchKeepsNeighbours();
        kelpCompostTracksHarvestedItems();
        flowerReminderRequiresAnIngredientShortage();
        glassPaneRequiresFullBatch();
        charterGlassUsesOneSmelter();
        charterGlassSharesOnlyMissingSand();
        charterGlassMealDelayIsBounded();
        charterTimberTripIsBounded();
        lanternHandoffDoesNotStarveRelief();
        charterLanternRetainsRawIronCarrier();
        charterLanternReceivesIronFromNonMaker();
        charterLanternUsesOnlyMissingNuggets();
        charterLanternSharesOneTorch();
        charterLanternWaitsForPeerTorch();
        oakWaitIsLocalToActiveSearch();
        surplusNeedsPhysicalPickup();
        var turf = Fixture.founded();
        assert NewTownLive.useDirtForTurf(0, turf.people);
        assert !NewTownLive.useDirtForTurf(1, turf.people);
        turf.builder("su").give("minecraft:grass_block", 1);
        assert !NewTownLive.useDirtForTurf(0, turf.people);
        assert com.civitas.town.CitizenGathering.working("去整地");
        assert com.civitas.town.CitizenGathering.working("去填坑");
        assert com.civitas.town.CitizenGathering.working("去仓库领取住宅木料");
        assert com.civitas.town.CitizenGathering.working("去仓库领烘焙用小麦");
        assert com.civitas.town.CitizenGathering.working("送小麦到烘焙坊");
        assert com.civitas.town.CitizenGathering.working("去面包房取面包");
        assert com.civitas.town.CitizenGathering.working("把面包运到市场");
        assert !com.civitas.town.CitizenGathering.working("在大厅集会");
        stoneBatchConservesInputs();
        slabTransferOnlyOnDemand();
        var start = new BlockPos(201, 67, 246);
        var kiln = new BlockPos(121, 71, 162);
        assert NewTownLive.returnLeg(start, kiln, start.north(20));
        assert !NewTownLive.returnLeg(start, kiln, start.south(20));
        assert !NewTownLive.returnLeg(kiln.east(12), kiln, kiln.east(6));
        Fixture harvest = Fixture.oneBuilder(new SiteStub());
        var logger = harvest.builder("lin");
        var actual = new BatchGrove(2, 64, 0) {
            @Override public boolean harvestLog(NewTownBrain.Body worker, NewTownBrain.Pos pos, String log) {
                if (left-- != 3) return false;
                worker.give(log, 1);
                return true;
            }
        };
        NewTownBrain.tick(true, harvest.people, List.of(new SiteStub()), actual,
                harvest.owners, harvest.ledger, harvest.session, "dev");
        assert logger.count("minecraft:oak_log") == 1 : "real loot must not be credited twice";
        coarseDirtRequiresBothInputs();
        accessOwnershipNormalizesAndDeduplicates();
        var base = new BlockPos(121,72,158);
        var stairs = List.of(base.south(), base.south(2).above());
        // Same-Y first placement beside the worker ignores packed headroom in the
        // stand column; it still needs clearance above the step cell itself.
        assert NewTownLive.jumpSpace(base, stairs, p -> !p.equals(base.above(2)));
        assert !NewTownLive.jumpSpace(base, stairs, p -> !p.equals(base.south().above(2)));
        assert !NewTownLive.jumpSpace(base, stairs, p -> !p.equals(base.south().above(3)));
        assert NewTownLive.jumpSpace(base, stairs, p -> !p.equals(base.above(3)));
        var edge = base.east().below();
        assert NewTownLive.aboveSitePost(List.of(base), base.above(7));
        assert !NewTownLive.aboveSitePost(List.of(base), base);
        assert !NewTownLive.aboveSitePost(List.of(base), base.above(8));
        assert !NewTownLive.aboveSitePost(List.of(base), base.east().above());
        assert !NewTownLive.safeToRemoveStep(75, 73, true);
        assert !NewTownLive.safeToRemoveStep(74, 73, false);
        assert NewTownLive.safeToRemoveStep(74, 73, true);
        assert NewTownLive.safeToRemoveStep(71, 73, true);
        assert NewTownLive.canStepOffEdge(base, edge, p -> !p.equals(base.above()), base.below(2)::equals);
        assert !NewTownLive.canStepOffEdge(base, edge, p -> !p.equals(base.above()), p -> false);
        assert !NewTownLive.canStepOffEdge(base, edge, p -> true, p -> true);
        assert !NewTownLive.canStepOffEdge(base, edge.east(), p -> !p.equals(base.above()), p -> true);
        accessMaterialPreservesTargetBlock();
        accessSavedDataRoundTrip();
        depotReachSkipsLongWalk();
        woolTransferOnlyOnDemand();
        redFeltBorrowsBoneForPoppy();
        flowerCompostUsesRealSurplus(NewTownBrain.POPPY);
        flowerCompostUsesRealSurplus("minecraft:dandelion");
        leafBundlesShareOnlyMissingSticks();
        haulerSeedHandoffRechecksStock();
        haulerCompostsThePlantersSurplus();
        nurserySurplusAfterSeedHandoff();
        assert NewTownBrain.seedReserve(0) == 4;
        assert NewTownBrain.seedReserve(1) == 3;
        assert NewTownBrain.seedReserve(2) == 2;
        assert NewTownBrain.seedReserve(3) == 1;
        assert NewTownBrain.seedReserve(4) == 1;
        foundingBreadCostsWholeWheat();
        assert FoundingCampfire.portions(2, 6, 6, 64) == 2;
        assert FoundingCampfire.portions(1, 6, 6, 64) == 1;
        assert FoundingCampfire.portions(2, 1, 1, 64) == 1;
        assert FoundingCampfire.portions(2, 3, 3, 1) == 1;
        assert FoundingCampfire.portions(2, 3, 3, 0) == 0;
        assert FoundingCampfire.portions(0, 3, 3, 3) == 0;
        assert FoundingCampfire.portions(2, 3, 1, 3) == 0;
        assert FoundingCampfire.portions(2, 1, 0, 3) == 0;
        assert FoundingCampfire.pickupWindow(600, 680, 0);
        assert FoundingCampfire.pickupWindow(610, 680, 11);
        assert FoundingCampfire.pickupWindow(679, 680, 79);
        assert !FoundingCampfire.pickupWindow(680, 680, 80);
        assert !FoundingCampfire.pickupWindow(610, 0, 1);
        assert !FoundingCampfire.pickupWindow(400, 680, 1);
        assert !FoundingCampfire.pickupWindow(610, 680, 20);
        assert !FoundingCampfire.pickupWindow(610, 680, -1);
        assert FoundingCampfire.canCollect(610, 680, 10);
        assert !FoundingCampfire.canCollect(610, 680, 91);
        assert !FoundingCampfire.canCollect(610, 0, 80);
        assert FoundingCampfire.canCollect(610, 0, 81);
        assert FoundingCampfire.canCollect(611, 610, 1684);
        assert FoundingCampfire.canServeFirst(10620, 51824, 2, 2, 2, false);
        assert !FoundingCampfire.canServeFirst(-1, 51824, 2, 2, 2, false);
        assert !FoundingCampfire.canServeFirst(51824, 10620, 2, 2, 2, false);
        assert !FoundingCampfire.canServeFirst(10620, 51824, 2, 1, 2, false);
        assert !FoundingCampfire.canServeFirst(10620, 51824, 2, 2, 1, false);
        assert !FoundingCampfire.canServeFirst(10620, 51824, 2, 2, 2, true);
        assert FoundingCampfire.reliefPortions(62, 2, 2, false) == 2;
        assert FoundingCampfire.reliefPortions(30, 29, 1, false) == 1;
        assert FoundingCampfire.reliefPortions(62, 30, 1, false) == 0;
        assert FoundingCampfire.reliefPortions(29, 2, 2, false) == 0;
        assert FoundingCampfire.reliefPortions(62, 2, 2, true) == 0;
        assert FoundingCampfire.reliefPortions(62, 2, 3, false) == 0;
        assert FoundingCampfire.reliefPortions(62, 2, 0, false) == 0;
        whiteFeltRequiresStick();
        assert !NewTownBrain.surplusApples(6, 100);
        assert !NewTownBrain.surplusApples(10, 59);
        assert NewTownBrain.surplusApples(7, 60);
        Fixture kit = Fixture.founded();
        var grower = kit.builder("zhou");
        var bill = Map.of("minecraft:oak_sapling", 2, "minecraft:bone_meal", 1);
        grower.give("minecraft:oak_sapling", 2);
        assert !NewTownBrain.craftBatch(kit.session, grower, bill, "minecraft:poppy", 3);
        assert grower.count("minecraft:oak_sapling") == 2 && grower.count("minecraft:poppy") == 0;
        grower.give("minecraft:bone_meal", 1);
        assert NewTownBrain.flowerScore(grower, "minecraft:poppy") == 6;
        assert NewTownBrain.craftBatch(kit.session, grower, bill, "minecraft:poppy", 3);
        assert grower.count("minecraft:oak_sapling") == 0 && grower.count("minecraft:bone_meal") == 0;
        assert !NewTownBrain.craftBatch(kit.session, grower, bill, "minecraft:poppy", 3);
        assert grower.count("minecraft:poppy") == 3;
        String yellow = "minecraft:dandelion";
        var yellowBill = Map.of(NewTownBrain.SAPLING, 1, "minecraft:bone_meal", 1);
        grower.give(NewTownBrain.SAPLING, 1);
        assert !NewTownBrain.craftBatch(kit.session, grower, yellowBill, yellow, 2);
        assert grower.count(NewTownBrain.SAPLING) == 1 && grower.count(yellow) == 0;
        grower.give("minecraft:bone_meal", 1);
        assert NewTownBrain.flowerScore(grower, yellow) == 6;
        assert NewTownBrain.craftBatch(kit.session, grower, yellowBill, yellow, 2);
        assert grower.count(NewTownBrain.SAPLING) == 0 && grower.count("minecraft:bone_meal") == 0;
        assert !NewTownBrain.craftBatch(kit.session, grower, yellowBill, yellow, 2) && grower.count(yellow) == 2;
        var maker = kit.builder("lin");
        String plank = "minecraft:birch_planks";
        maker.give(plank, 7);
        assert !NewTownBrain.consumeForSite(kit.session, maker, plank, 8, () -> { throw new AssertionError(); });
        assert maker.count(plank) == 7;
        maker.give(plank, 1);
        assert !NewTownBrain.consumeForSite(kit.session, maker, plank, 8, () -> false);
        assert maker.count(plank) == 8 && kit.session.service().backpack("lin").quantity(plank) == 8;
        String sticks = "minecraft:stick", fence = "minecraft:oak_fence", boards = "minecraft:oak_planks";
        maker.give(boards, 4);
        maker.give(sticks, 1);
        var cost = Map.of(boards, 4, sticks, 2);
        assert !NewTownBrain.craftBatch(kit.session, maker, cost, fence, 3);
        assert maker.count(boards) == 4 && maker.count(sticks) == 1 && maker.count(fence) == 0;
        maker.give(sticks, 1);
        assert NewTownBrain.craftBatch(kit.session, maker, cost, fence, 3);
        assert maker.count(boards) == 0 && maker.count(sticks) == 0 && maker.count(fence) == 3;
        assert !NewTownBrain.craftBatch(kit.session, maker, cost, fence, 3);
        assert kit.session.service().backpack("lin").quantity(fence) == 3;
        assert NewTownBrain.consumeForSite(kit.session, maker, plank, 8, () -> true);
        assert maker.count(plank) == 0 && kit.session.service().backpack("lin").quantity(plank) == 0;
        maker.give("minecraft:paper", 3);
        assert !NewTownBrain.consumeForSite(kit.session, maker, "minecraft:paper", 3,
                () -> NewTownBrain.consumeForSite(kit.session, maker, "minecraft:leather", 1, () -> true));
        assert maker.count("minecraft:paper") == 3 && kit.session.service().backpack("lin").quantity("minecraft:paper") == 3;
        String birch = "minecraft:birch_log", oak = "minecraft:oak_log";
        maker.give(birch, 1);
        maker.give(oak, 3);
        assert !NewTownBrain.consumeForSite(kit.session, maker, birch, 1,
                () -> NewTownBrain.consumeForSite(kit.session, maker, oak, 4, () -> { throw new AssertionError(); }));
        assert maker.count(birch) == 1 && maker.count(oak) == 3;
        assert kit.session.service().backpack("lin").quantity(birch) == 1;
        assert !NewTownBrain.consumeForSite(kit.session, maker, birch, 2, () -> { throw new AssertionError(); });
        assert maker.count(birch) == 1;
        maker.give(plank, 8);
        assert !NewTownBrain.consumeForSite(kit.session, maker, plank, 8,
                () -> NewTownBrain.consumeForSite(kit.session, maker, "minecraft:charcoal", 1, () -> true));
        assert maker.count(plank) == 8 && kit.session.service().backpack("lin").quantity(plank) == 8;
        for (String item : List.of("minecraft:gravel", "minecraft:sand", NewTownBrain.DIRT, NewTownBrain.COBBLE,
                "minecraft:crafting_table", "minecraft:chest", "minecraft:barrel", "minecraft:lectern", "minecraft:furnace",
                "minecraft:spruce_slab", "minecraft:spruce_planks", "minecraft:poppy", "minecraft:dandelion",
                "minecraft:red_wool", "minecraft:glass")) {
            var site = new SiteStub() {
                @Override public String itemId() { return item; }
            };
            Fixture world = Fixture.oneBuilder(site);
            NewTownBrain.tick(true, world.people, List.of(site), world.grove,
                    world.owners, world.ledger, world.session, "dev");
            assert world.moves == 0 && world.grove.standing && !site.placed;
            assert world.builder("lin").count(item) == 0;
        }
        var grove = new NewTownScan.Memory();
        var center = new NewTownScan.Pos(0, 64, 0);
        var worker = new NewTownScan.Pos(10, 64, 0);
        var trees = new MapProbe();
        trees.wood.add(pack(1, 64, 0));
        trees.wood.add(pack(9, 64, 0));
        assert grove.timber(1, center, worker, trees).x() == 9;
        trees.wood.remove(pack(9, 64, 0));
        assert grove.timber(2, center, worker, trees).x() == 1;
        irrigationReturnsOnlySpentBuckets();
        buildersPoolRecipeInputs();
        blockedCellIsDugBeforeItIsPlaced();
        sprintTurnsOffBesideTheWork();
        batchesCraftAndHandOff();
        crewBoardExclusivityDependenciesAndRequests();
        multiSiteLogisticsBoardIsFairAndRecoverable();
        stockedPlanksPreserveLogs();
        depotPerformsFetchAndHaul();
        soleBuilderSourcesFoundation();
        soleBuilderReservesPosts();
        sharedCrewReservesPostsOnce();
        sharedCrewBanksPostsBeforeMilling();
        hallMillsOnlyMissingBoards();
        builderCanRoundTheHallDoor();
        playerLockExpires();
        McBuildLedger orders = new McBuildLedger();
        assert orders.noteSite("hall", "minecraft:oak_planks");
        assert orders.openOrders() == 1;
        assert !orders.noteSite("hall", "minecraft:oak_planks");
        System.out.println("new town tick regression passed");
    }

    private static void scaffoldColumnAvoidsBlueprintHeadConflict() {
        assert !NewTownLive.ScaffoldAccess.reuseRoofColumn(5, true);
        assert NewTownLive.ScaffoldAccess.reuseRoofColumn(6, true)
                : "the solo hall must keep a safe approach across the roof at step 1030";
        assert !NewTownLive.ScaffoldAccess.reuseRoofColumn(6, false);
        assert NewTownLive.ScaffoldAccess.reuseRoofColumn(7, false);
        Set<BlockPos> pending = new HashSet<>();
        pending.add(new BlockPos(0, -54, -17));
        pending.add(new BlockPos(1, -54, -17));
        BlockPos oldBase = new BlockPos(1, -61, -17);
        BlockPos oldTop = new BlockPos(0, -55, -17);
        assert NewTownLive.ScaffoldAccess.scaffoldColumnCollides(
                pending, 0, -17, -61, -56, oldBase, oldTop)
                : "the r44 roof column overlaps a future blueprint block above the worker";
        BlockPos altBase = new BlockPos(1, -61, -18);
        BlockPos altTop = new BlockPos(1, -55, -18);
        assert CitizenBlocks.couldReach(altBase, altBase.above(5).east(), 0.6D);
        assert !CitizenBlocks.couldReach(altBase, altBase.above(6), 0.6D);
        assert !NewTownLive.ScaffoldAccess.scaffoldColumnCollides(
                pending, 1, -18, -61, -56, altBase, altTop)
                : "outside-edge column must stay available";
        assert CitizenBlocks.couldReach(altTop, new BlockPos(1, -54, -17), 0.6D)
                : "outside-edge top stand cannot reach the roof target";
        assert NewTownLive.ScaffoldAccess.scaffoldColumnCollides(
                Set.of(new BlockPos(1, -59, -18)), 1, -18, -61, -56, altBase, altTop)
                : "a future blueprint block inside the column must reject it";
    }
    private static void dedicatedLumberjackGate() {
        assert NewTownLive.dedicatedLumberjackEligible("civitas:lumberjack", true, 2, true);
        assert !NewTownLive.dedicatedLumberjackEligible("civitas:builder", true, 2, true);
        assert !NewTownLive.dedicatedLumberjackEligible(null, true, 2, true);
        assert !NewTownLive.dedicatedLumberjackEligible("civitas:lumberjack", false, 2, true);
        assert !NewTownLive.dedicatedLumberjackEligible("civitas:lumberjack", true, 0, true);
        assert !NewTownLive.dedicatedLumberjackEligible("civitas:lumberjack", true, 2, false);
    }
    private static void legacyTickLeavesTheTownAlone() {
        Fixture world = Fixture.founded();
        NewTownBrain.tick(false, world.people, List.of(world.site), world.grove,
                world.owners, world.ledger, world.session, "dev");
        assert world.owners.holders().isEmpty() : "LEGACY tick claimed a citizen";
        assert world.ledger.stack().isEmpty() : "LEGACY tick pushed a frame";
        assert world.grove.standing : "LEGACY tick chopped the tree";
        assert !world.site.placed : "LEGACY tick placed a block";
        assert world.moves == 0 : "LEGACY tick walked a citizen";
    }

    private static void newTickBuildsFromABareSite() {
        Fixture world = Fixture.founded();
        for (int tick = 0; tick < 8 && !world.site.placed; tick++) {
            NewTownBrain.tick(true, world.people, List.of(world.site), world.grove,
                    world.owners, world.ledger, world.session, "dev");
        }
        assert world.owners.holders().size() == 3 : "owners=" + world.owners.holders().size();
        for (OwnerRegistry.Holder holder : world.owners.holders()) {
            assert holder.ownerSystem() == ControlMode.NEW;
            assert holder.taskId().equals("new-town-dev");
        }
        assert world.ledger.stack().depth() >= 1 : "activity stack stayed empty";
        assert world.ledger.stack().frames().get(0).taskId().equals(world.site.id());
        assert world.moves > 0 : "nobody walked";
        assert !world.grove.standing : "the nearby tree was never chopped";
        assert world.site.placed : "the site block was never placed";
        assert world.site.placements == 1 : "placements=" + world.site.placements;
        assert world.builder("lin").count("minecraft:oak_planks") == 3;
        assert world.builder("zhou").count("minecraft:oak_planks") == 0;
        assert world.session.service().backpack("lin").quantity("minecraft:oak_planks") == 3;
        assert world.ledger.activeWorkers() == 3;
        int completes = world.site.placements;
        int moves = world.moves;
        NewTownBrain.tick(false, world.people, List.of(world.site), world.grove,
                world.owners, world.ledger, world.session, "dev");
        assert world.site.placements == completes : "LEGACY tick placed another block";
        assert world.moves == moves : "LEGACY tick walked after the switch";
        assert "砌筑".equals(world.builder("lin").activity) : world.builder("lin").activity;
        NewTownBrain.tick(true, world.people, List.of(world.site), world.grove,
                world.owners, world.ledger, world.session, "dev");
        assert world.site.placements == 1 : "a second tick placed the same cell again";
        assert "核对已有方块".equals(world.builder("lin").activity);
    }

    private static void stockedPlanksPreserveLogs() {
        Fixture world = Fixture.founded();
        FakeDepot depot = new FakeDepot(1, 64, 10);
        depot.stock.put("minecraft:oak_planks", 4);
        var builder = world.people.getFirst();
        builder.give("minecraft:oak_log", 2);
        for (int tick = 0; tick < 60 && !world.site.placed; tick++)
            NewTownBrain.tick(true, world.people, List.of(world.site), world.grove,
                    world.owners, world.ledger, world.session, "dev", depot);
        assert world.site.placed && depot.withdrawn > 0;
        assert builder.count("minecraft:oak_log") == 2;
    }

    private static void soleBuilderSourcesFoundation() {
        for (String material : List.of("minecraft:gravel", NewTownBrain.DIRT, "minecraft:sand", NewTownBrain.COBBLE)) {
            var site = new SiteStub() {
                @Override public String itemId() { return material; }
            };
            Fixture world = Fixture.oneBuilder(site);
            FakeDepot depot = new FakeDepot(2, 64, 0);
            var grove = new FakeGrove() {
                int collected;
                @Override public void gatherLoose(NewTownBrain.Body worker, String item) {
                    assert material.equals(item) : item;
                    collected++;
                    worker.give(item, 1);
                }
                @Override public void gatherRock(NewTownBrain.Body worker, McSettleSession session, String item) {
                    throw new AssertionError("mining without a usable pick");
                }
            };
            var builder = world.builder("lin");
            builder.give("minecraft:oak_log", 2);
            boolean stone = NewTownBrain.COBBLE.equals(material);
            for (int tick = 0; tick < 30 && !site.placed; tick++) {
                if (stone && tick == 5) {
                    assert builder.activity.contains("等待圆石") : builder.activity;
                    depot.stock.put(material, 1);
                }
                NewTownBrain.tick(true, world.people, List.of(site), grove,
                        world.owners, world.ledger, world.session, "dev", depot);
            }
            assert site.placements == 1 && builder.count(material) == 0 && depot.count(material) == 0;
            assert grove.collected == (stone ? 0 : 1) && depot.withdrawn == (stone ? 1 : 0);
            assert builder.count("minecraft:oak_log") == 2;
        }
        soleHaulerContinuesWarehouseDirt();
    }

    /** After the last builder emigrates, a leftover hauler must still turf the warehouse. */
    private static void soleHaulerContinuesWarehouseDirt() {
        String dirt = NewTownBrain.DIRT;
        var site = new SiteStub() {
            @Override public String id() { return "warehouse"; }
            @Override public String itemId() { return dirt; }
        };
        Fixture world = new Fixture();
        world.people.add(world.body("zhou", "civitas:hauler", 2, 64, 0));
        FakeDepot depot = new FakeDepot(2, 64, 0);
        var grove = new FakeGrove() {
            int collected;
            @Override public void gatherLoose(NewTownBrain.Body worker, String item) {
                assert dirt.equals(item) : item;
                collected++;
                worker.give(item, 1);
            }
        };
        var hauler = world.builder("zhou");
        for (int tick = 0; tick < 30 && !site.placed; tick++) {
            NewTownBrain.tick(true, world.people, List.of(site), grove,
                    world.owners, world.ledger, world.session, "dev", depot);
        }
        assert site.placements == 1 && grove.collected == 1 : "solo hauler must gather dirt then place";
        assert hauler.count(dirt) == 0 && depot.count(dirt) == 0;
        soleHaulerContinuesWarehouseSmoothStone();
    }

    /** Warehouse step after the turf strip is smooth stone; solo must fire it. */
    private static void soleHaulerContinuesWarehouseSmoothStone() {
        String stone = "minecraft:smooth_stone";
        var site = new SiteStub() {
            @Override public String id() { return "warehouse"; }
            @Override public String itemId() { return stone; }
        };
        Fixture world = new Fixture();
        world.people.add(world.body("zhou", "civitas:hauler", 2, 64, 0));
        FakeDepot depot = new FakeDepot(2, 64, 0);
        var grove = new FakeGrove() {
            int fired;
            @Override public void furnish(NewTownBrain.Body worker, McSettleSession session, String item) {
                assert stone.equals(item) : item;
                fired++;
                worker.give(item, 1);
            }
        };
        for (int tick = 0; tick < 30 && !site.placed; tick++) {
            NewTownBrain.tick(true, world.people, List.of(site), grove,
                    world.owners, world.ledger, world.session, "dev", depot);
        }
        assert site.placements == 1 && grove.fired == 1 : "solo hauler must furnish smooth stone";
        assert world.builder("zhou").count(stone) == 0 && depot.count(stone) == 0;
        soleHaulerContinuesWarehouseGlass();
    }

    /** Warehouse windows bill plain glass; solo must smelt it like other fittings. */
    private static void soleHaulerContinuesWarehouseGlass() {
        String glass = "minecraft:glass";
        var site = new SiteStub() {
            @Override public String id() { return "warehouse"; }
            @Override public String itemId() { return glass; }
        };
        Fixture world = new Fixture();
        world.people.add(world.body("zhou", "civitas:hauler", 2, 64, 0));
        FakeDepot depot = new FakeDepot(2, 64, 0);
        var grove = new FakeGrove() {
            int fired;
            @Override public void furnish(NewTownBrain.Body worker, McSettleSession session, String item) {
                assert glass.equals(item) : item;
                fired++;
                worker.give(item, 1);
            }
        };
        for (int tick = 0; tick < 30 && !site.placed; tick++) {
            NewTownBrain.tick(true, world.people, List.of(site), grove,
                    world.owners, world.ledger, world.session, "dev", depot);
        }
        assert site.placements == 1 && grove.fired == 1 : "solo hauler must furnish warehouse glass";
        assert world.builder("zhou").count(glass) == 0 && depot.count(glass) == 0;
        warehouseCrewSmeltsWindowGlass();
        soleHaulerContinuesWarehouseWhiteWool();
    }

    /** With two workers the warehouse glass goes through the shared kiln route, not raw gather. */
    private static void warehouseCrewSmeltsWindowGlass() {
        String glass = "minecraft:glass";
        var site = new SiteStub() {
            @Override public String id() { return "warehouse"; }
            @Override public String itemId() { return glass; }
            @Override public boolean smeltsGlassBatch() { return true; }
        };
        Fixture world = new Fixture();
        world.people.add(world.body("lin", "builder", 0, 64, 0));
        world.people.add(world.body("zhou", "civitas:hauler", 2, 64, 0));
        var depot = new FakeDepot(1, 64, 0);
        var calls = new ArrayList<String>();
        var grove = new FakeGrove() {
            @Override public void furnish(NewTownBrain.Body body, McSettleSession session, String item) {
                assert glass.equals(item) : item;
                calls.add(body.id());
            }
        };
        var helper = world.builder("zhou");
        var builder = world.builder("lin");
        for (var b : world.people) ((Fixture.FakeBody) b).depotReach = true;
        Runnable tick = () -> NewTownBrain.tick(true, world.people, List.of(site), grove,
                world.owners, world.ledger, world.session, "dev", depot);
        tick.run();
        assert calls.equals(List.of("zhou")) && !site.placed && depot.deposited == 0
                : "warehouse helper must fire the window batch: " + calls + " " + builder.activity;
        assert !builder.activity.contains("工地箱待补材料") : builder.activity;
        helper.give(glass, 6);
        for (int i = 0; i < 6 && !site.placed; i++) tick.run();
        assert site.placements == 1 && calls.size() == 1 && depot.deposited == 6
                : "warehouse glass must pass through the site chest";
        assert depot.withdrawn == 6 && builder.count(glass) == 5;
        assert depot.count(glass) == 0 && helper.count(glass) == 0;
    }

    /** Warehouse roof bills white felt; solo must weave it like other nursery goods. */
    private static void soleHaulerContinuesWarehouseWhiteWool() {
        String wool = "minecraft:white_wool";
        var site = new SiteStub() {
            @Override public String id() { return "warehouse"; }
            @Override public String itemId() { return wool; }
        };
        Fixture world = new Fixture();
        world.people.add(world.body("zhou", "civitas:hauler", 2, 64, 0));
        FakeDepot depot = new FakeDepot(2, 64, 0);
        var grove = new FakeGrove() {
            int flowered;
            @Override public void flowers(NewTownBrain.Body worker, McSettleSession session, String item) {
                assert wool.equals(item) : item;
                flowered++;
                worker.give(item, 1);
            }
        };
        for (int tick = 0; tick < 30 && !site.placed; tick++) {
            NewTownBrain.tick(true, world.people, List.of(site), grove,
                    world.owners, world.ledger, world.session, "dev", depot);
        }
        assert site.placements == 1 && grove.flowered == 1 : "solo hauler must weave warehouse white wool";
        assert world.builder("zhou").count(wool) == 0 && depot.count(wool) == 0;
    }

    private static void sharedCrewReservesPostsOnce() {
        assert !NewTownLive.fetchShopLog(6, 0, 6);
        assert !NewTownLive.fetchShopLog(6, 2, 8);
        assert NewTownLive.fetchShopLog(6, 3, 8);
        assert !NewTownLive.fetchShopLog(9, 3, 8);
        String log = "minecraft:oak_log";
        for (int extra : List.of(0, 1, 3)) {
            Fixture world = Fixture.founded();
            world.grove.standing = false;
            var depot = new FakeDepot(1, 64, 0);
            var site = new SiteStub() {
                @Override public int reservedLogs(String id) { return log.equals(id) ? 5 : 0; }
            };
            world.builder("lin").give(log, 2);
            world.builder("su").give(log, 3 + extra);
            NewTownBrain.tick(true, world.people, List.of(site), world.grove,
                    world.owners, world.ledger, world.session, "dev", depot);
            int kept = depot.count(log) + world.people.stream().mapToInt(b -> b.count(log)).sum();
            int boards = depot.count(site.itemId()) + site.placements
                    + world.people.stream().mapToInt(b -> b.count(site.itemId())).sum();
            assert kept == 5 && boards == 4 * extra : "posts=" + kept + ", boards=" + boards;
        }
    }

    private static void sharedCrewBanksPostsBeforeMilling() {
        String log = "minecraft:oak_log";
        int batch = NewTownBrain.GATHER_BATCH;
        for (boolean inBox : List.of(false, true)) {
            var site = new SiteStub() {
                @Override public boolean requestsFinishedItems() { return true; }
                @Override public int reservedLogs(String item) { return item.equals(log) ? batch : 0; }
            };
            var world = Fixture.founded();
            world.grove.standing = false;
            var depot = new FakeDepot(1, 64, 0);
            if (inBox) depot.stock.put(log, batch + 1);
            else world.builder("su").give(log, batch);
            NewTownBrain.tick(true, world.people, List.of(site), world.grove,
                    world.owners, world.ledger, world.session, "dev", depot);
            assert depot.count(log) == batch && depot.withdrawn == (inBox ? 1 : 0);
            assert depot.deposited == (inBox ? 0 : batch);
            assert !site.placed && world.people.stream().noneMatch(b -> b.count(site.itemId()) > 0);
            if (!inBox) world.builder("su").give(log, 1);
            for (int tick = 0; tick < 20 && !site.placed; tick++)
                NewTownBrain.tick(true, world.people, List.of(site), world.grove,
                        world.owners, world.ledger, world.session, "dev", depot);
            int boards = depot.count(site.itemId()) + world.people.stream().mapToInt(b -> b.count(site.itemId())).sum();
            assert site.placements == 1 && boards == 3;
            assert depot.count(log) == batch && world.people.stream().noneMatch(b -> b.count(log) > 0);
        }
    }

    private static void hallMillsOnlyMissingBoards() {
        String log = "minecraft:oak_log";
        for (int missing : List.of(0, 1, 4, 5, 16, 17, 64)) {
            for (boolean alone : List.of(true, false)) {
                for (boolean inBox : List.of(true, false)) {
                    var site = new SiteStub() {
                        @Override public boolean requestsFinishedItems() { return true; }
                        @Override public int reservedLogs(String item) { return log.equals(item) ? 36 : 0; }
                        @Override public int remainingPlanks() { return missing; }
                    };
                    Fixture world = alone ? Fixture.oneBuilder(site) : Fixture.founded();
                    world.grove.standing = false;
                    FakeDepot depot = new FakeDepot(1, 64, 0);
                    if (inBox) depot.stock.put(log, 53);
                    else if (alone) world.builder("lin").give(log, 53);
                    else {
                        depot.stock.put(log, 36);
                        world.builder("lin").give(log, 1);
                        world.builder("su").give(log, 16);
                    }
                    int input = Math.ceilDiv(missing, 4);
                    for (int tick = 0; tick < 20 && !site.placed; tick++) {
                        NewTownBrain.tick(true, world.people, List.of(site), world.grove,
                                world.owners, world.ledger, world.session, "dev", depot);
                        if (inBox && tick == 0) assert depot.withdrawn == input : "withdrew " + depot.withdrawn;
                    }
                    int logs = depot.count(log) + world.people.stream().mapToInt(b -> b.count(log)).sum();
                    int boards = depot.count(site.itemId()) + site.placements
                            + world.people.stream().mapToInt(b -> b.count(site.itemId())).sum();
                    assert site.placements == (missing == 0 ? 0 : 1);
                    assert logs == 53 - input && boards == input * 4 : "need=" + missing + " logs=" + logs + " boards=" + boards;
                }
            }
        }
    }

    private static void soleBuilderReservesPosts() {
        String log = "minecraft:oak_log";
        for (int carried : List.of(0, 2, 3)) {
            var site = new SiteStub() {
                @Override public boolean requestsFinishedItems() { return true; }
                @Override public int reservedLogs(String item) { return log.equals(item) ? 2 : 0; }
            };
            Fixture world = Fixture.oneBuilder(site);
            world.grove.standing = false;
            FakeDepot depot = new FakeDepot(2, 64, 0);
            var builder = world.builder("lin");
            if (carried == 0) depot.stock.put(log, 3);
            else builder.give(log, carried);
            for (int tick = 0; tick < 12 && !site.placed; tick++) {
                if (tick == 4 && carried == 2) {
                    assert builder.count(log) == 2 && builder.count(site.itemId()) == 0;
                    depot.stock.put(site.itemId(), 1);
                }
                NewTownBrain.tick(true, world.people, List.of(site), world.grove,
                        world.owners, world.ledger, world.session, "dev", depot);
            }
            assert site.placements == 1 && builder.count(log) + depot.count(log) == 2;
            assert builder.count(site.itemId()) == (carried == 2 ? 0 : 3);
            assert depot.withdrawn == (carried == 3 ? 0 : 1);
        }
        var site = new SiteStub() {
            @Override public boolean requestsFinishedItems() { return true; }
            @Override public int reservedLogs(String item) { return NewTownBrain.GATHER_BATCH; }
        };
        var world = Fixture.oneBuilder(site);
        var builder = world.builder("lin");
        builder.give(log, NewTownBrain.GATHER_BATCH);
        var depot = new FakeDepot(2, 64, 0);
        var grove = new BatchGrove(2, 64, 1);
        for (int tick = 0; tick < 15 && !site.placed; tick++)
            NewTownBrain.tick(true, world.people, List.of(site), grove,
                    world.owners, world.ledger, world.session, "dev", depot);
        assert site.placements == 1 && depot.count(log) == NewTownBrain.GATHER_BATCH;
        assert grove.chopped == 3 && builder.count(site.itemId()) == 11 && builder.count(log) == 0;
    }

    private static void builderCanRoundTheHallDoor() {
        // First eave in the flat-world failure. Reaching its exposed face
        // requires going out the door on the other side of the hall.
        var wait = new NewTownLive.ApproachWait(new BlockPos(2, -56, 3), 730);
        var inside = new BlockPos(5, -60, 6);
        var outside = new BlockPos(2, -61, 3);
        wait.startBeamTrip(outside, inside, 100);
        wait.noteBeamProgress(inside.above(), 160);
        assert wait.standUntil == 220;
        wait.noteBeamProgress(inside.south(6), 208);
        assert wait.standUntil == 328 && wait.triedBeamStands.contains(outside);
        wait.noteBeamProgress(inside.south(6), 300);
        assert wait.standUntil == 328;
        wait.noteBeamProgress(inside, 329);
        assert wait.standUntil == 328 : "an expired trip cannot resume";
        wait.startBeamTrip(outside.west(), inside, 400);
        for (int i = 1; i <= 10; i++)
            wait.noteBeamProgress(i % 2 == 1 ? inside.south(6) : inside, 400 + 55L * i);
        assert wait.standUntil == 1000 : "circling should time out";
    }

    private static void depotPerformsFetchAndHaul() {
        Fixture world = Fixture.founded();
        BatchGrove grove = new BatchGrove(12, 64, 10);
        FakeDepot depot = new FakeDepot(1, 64, 10);
        for (int tick = 0; tick < 60 && !world.site.placed; tick++) {
            NewTownBrain.tick(true, world.people, List.of(world.site), grove,
                    world.owners, world.ledger, world.session, "dev", depot);
        }
        assert world.site.placed && world.site.placements == 1 : "depot path did not place";
        assert grove.chopped == 3 : "fixture logs chopped=" + grove.chopped;
        assert depot.deposited > 0 && depot.withdrawn > 0
                : "expected real depot deposit and fetch, deposited=" + depot.deposited + " withdrawn=" + depot.withdrawn;
        int planks = depot.count("minecraft:oak_planks") + world.site.placements;
        for (NewTownBrain.Body body : world.people) {
            planks += body.count("minecraft:oak_planks");
            planks += body.count("minecraft:oak_log") * 4;
        }
        assert planks == grove.chopped * 4 : "planks conserved=" + planks + " expected=" + (grove.chopped * 4);
        NewTownBrain.tick(true, world.people, List.of(world.site), grove,
                world.owners, world.ledger, world.session, "dev", depot);
        assert world.site.placements == 1 : "depot path settled the completed block twice";
    }

    private static final class FakeDepot implements NewTownBrain.Depot {
        final int x;
        final int y;
        final int z;
        final Map<String, Integer> stock = new LinkedHashMap<>();
        int deposited;
        int withdrawn;

        FakeDepot(int x, int y, int z) {
            this.x = x;
            this.y = y;
            this.z = z;
        }

        @Override
        public int x() {
            return x;
        }

        @Override
        public int y() {
            return y;
        }

        @Override
        public int z() {
            return z;
        }

        @Override
        public int count(String itemId) {
            return stock.getOrDefault(itemId, 0);
        }

        @Override
        public int deposit(NewTownBrain.Body body, String itemId, int requested) {
            int amount = Math.min(requested, body.count(itemId));
            if (amount <= 0 || !body.take(itemId, amount)) {
                return 0;
            }
            stock.merge(itemId, amount, Integer::sum);
            deposited += amount;
            return amount;
        }

        @Override
        public int withdraw(NewTownBrain.Body body, String itemId, int requested) {
            int amount = Math.min(requested, count(itemId));
            if (amount <= 0) {
                return 0;
            }
            stock.put(itemId, count(itemId) - amount);
            if (stock.get(itemId) == 0) {
                stock.remove(itemId);
            }
            body.give(itemId, amount);
            withdrawn += amount;
            return amount;
        }
    }

    private static void farTreesAreFoundPastTheOldRadius() {
        assert NewTownScan.RINGS[0] == 24 && NewTownScan.RINGS[1] == 56 && NewTownScan.RINGS[2] == 96;
        assert NewTownScan.FAR >= 80;
        MapProbe probe = new MapProbe();
        probe.wood.add(pack(8, 64, 0));
        probe.wood.add(pack(80, 64, 0));
        probe.wood.add(pack(120, 64, 0));
        probe.unloaded.add(pack(4, 64, 0));
        probe.wood.add(pack(4, 64, 0));
        NewTownScan.Memory memory = new NewTownScan.Memory();
        NewTownScan.Pos near = memory.nearestWood(0L, 0, 64, 0, probe);
        assert near != null && near.x() == 8 : "near tree should win inside the first ring";
        assert memory.scans() == 1;
        NewTownScan.Pos cached = memory.nearestWood(5L, 0, 64, 0, probe);
        assert cached != null && cached.x() == 8;
        assert memory.scans() == 1 : "a fresh scan must be cached";

        MapProbe distant = new MapProbe();
        distant.wood.add(pack(80, 64, 0));
        NewTownScan.Memory far = new NewTownScan.Memory();
        assert far.nearestWood(0L, 0, 64, 0, distant) == null;
        assert far.nearestWood(5L, 0, 64, 0, distant) == null;
        assert far.scans() == 1 : "an empty ring waits before the next ring";
        assert far.nearestWood(10L, 0, 64, 0, distant) == null;
        NewTownScan.Pos found = far.nearestWood(20L, 0, 64, 0, distant);
        assert found != null && found.x() == 80 : "a tree 80 blocks out is inside the far ring";
        List<NewTownScan.Pos> onlyFar = new ArrayList<>();
        NewTownScan.collect(0, 64, 0, distant, onlyFar, new ArrayList<>());
        assert onlyFar.size() == 1 && onlyFar.get(0).x() == 80;

        var plants = NewTownScan.Memory.forage();
        var empty = new MapProbe();
        var center = new NewTownScan.Pos(0, 64, 0);
        for (int tick = 0; tick < 20 + NewTownScan.EMPTY_FORAGE_TICKS; tick++) {
            assert plants.timber(tick, center, center, empty) == null;
            assert plants.scans() == Math.min(3, tick / 10 + 1);
        }
        int retry = 20 + NewTownScan.EMPTY_FORAGE_TICKS;
        empty.wood.add(pack(8, 64, 0));
        assert plants.timber(retry, center, center, empty).x() == 8;
        empty.wood.clear();
        empty.wood.add(pack(36, 64, 0));
        assert plants.timber(retry + 1, center, center, empty) == null;
        assert plants.timber(retry + 11, center, center, empty).x() == 36;
    }

    private static void coarseDirtRequiresBothInputs() {
        var site = new SiteStub() {
            @Override public String itemId() { return "minecraft:coarse_dirt"; }
        };
        Fixture world = Fixture.oneBuilder(site);
        var worker = world.builder("lin");
        worker.give(NewTownBrain.DIRT, 2);
        worker.give("minecraft:gravel", 1);
        NewTownBrain.tick(true, world.people, List.of(site), world.grove,
                world.owners, world.ledger, world.session, "dev");
        assert worker.count(NewTownBrain.DIRT) == 2 && worker.count("minecraft:gravel") == 1;
        assert worker.count(site.itemId()) == 0 && world.grove.standing;
        worker.give("minecraft:gravel", 1);
        NewTownBrain.tick(true, world.people, List.of(site), world.grove,
                world.owners, world.ledger, world.session, "dev");
        assert worker.count(NewTownBrain.DIRT) == 0 && worker.count("minecraft:gravel") == 0;
        assert worker.count(site.itemId()) == 4 && world.grove.standing;
    }

    private static void stoneBatchConservesInputs() {
        var world = Fixture.founded();
        var worker = world.builder("su");
        String stone = "minecraft:stone", brick = "minecraft:stone_bricks", slab = "minecraft:stone_brick_slab";
        assert NewTownBrain.fittings(slab);
        assert NewTownBrain.fittings("minecraft:smooth_stone");
        assert !NewTownBrain.fittings("minecraft:smooth_stone_slab");
        assert com.civitas.town.CitizenGathering.working("等待石料出炉");
        worker.give(stone, 3);
        assert !NewTownBrain.craftBatch(world.session, worker, Map.of(stone, 4), brick, 4);
        assert worker.count(stone) == 3 && worker.count(brick) == 0;
        worker.give(stone, 1);
        assert NewTownBrain.craftBatch(world.session, worker, Map.of(stone, 4), brick, 4);
        assert NewTownBrain.craftBatch(world.session, worker, Map.of(brick, 3), slab, 6);
        assert !NewTownBrain.craftBatch(world.session, worker, Map.of(brick, 3), slab, 6);
        assert worker.count(stone) == 0 && worker.count(brick) == 1 && worker.count(slab) == 6;
    }

    private static void surplusNeedsPhysicalPickup() {
        var world = Fixture.founded();
        var source = new FakeDepot(20, 64, 20);
        var site = new SiteStub() {
            @Override public NewTownBrain.Depot surplus(String item) { return source; }
        };
        var depot = new FakeDepot(1, 64, 0);
        source.stock.put(site.itemId(), 32);
        Runnable tick = () -> NewTownBrain.tick(true, world.people, List.of(site), world.grove,
                world.owners, world.ledger, world.session, "dev", depot);
        tick.run();
        assert source.withdrawn == 0 && depot.deposited == 0;
        for (var worker : world.people) ((Fixture.FakeBody) worker).depotReach = true;
        tick.run();
        assert source.withdrawn == 16 && depot.deposited == 0;
        tick.run();
        assert depot.deposited == 16 && source.withdrawn == 16;
    }

    private static void charterLanternRetainsRawIronCarrier() {
        var site = new SiteStub() {
            @Override public String itemId() { return NewTownBrain.LANTERN; }
            @Override public boolean requestsFinishedItems() { return true; }
        };
        var world = Fixture.founded();
        var depot = new FakeDepot(1, 64, 0);
        var calls = new ArrayList<String>();
        var grove = new FakeGrove() {
            @Override public void furnish(NewTownBrain.Body body, McSettleSession session, String item) {
                assert item.equals(NewTownBrain.LANTERN);
                calls.add(body.id());
            }
        };
        for (var b : world.people) ((Fixture.FakeBody) b).depotReach = true;
        Runnable tick = () -> NewTownBrain.tick(true, world.people, List.of(site), grove,
                world.owners, world.ledger, world.session, "dev", depot);
        var carrier = world.builder("su");
        carrier.give("minecraft:raw_iron", 1);
        tick.run();
        assert calls.equals(List.of("su")) && !site.placed && carrier.count("minecraft:raw_iron") == 1;
        world.builder("zhou").give("minecraft:iron_ingot", 1);
        tick.run();
        assert calls.equals(List.of("su", "zhou")) && carrier.count("minecraft:raw_iron") == 1;
    }

    private static void charterLanternSharesOneTorch() {
        String torch = "minecraft:torch", nugget = "minecraft:iron_nugget";
        for (String mode : List.of("builder", "other", "stock", "pending", "blocked", "locked",
                "supplied", "incomplete", "already", "other-site", "no-torch")) {
            var world = Fixture.founded();
            var depot = new FakeDepot(1, 64, 0);
            var site = new SiteStub() {
                @Override public String itemId() { return NewTownBrain.LANTERN; }
                @Override public boolean requestsFinishedItems() { return !mode.equals("other-site"); }
                @Override public boolean lanternBatchPending() { return mode.equals("pending"); }
                @Override public boolean cellLocked() { return mode.equals("locked"); }
                @Override public boolean obstructed() { return mode.equals("blocked"); }
            };
            for (var b : world.people) ((Fixture.FakeBody) b).depotReach = true;
            var donor = world.builder(mode.equals("other") ? "su" : "lin");
            var maker = world.builder("zhou");
            maker.give(nugget, mode.equals("incomplete") ? 7 : 8);
            if (!mode.equals("no-torch")) donor.give(torch, 2);
            if (mode.equals("already")) maker.give(torch, 1);
            if (mode.equals("supplied")) depot.stock.put(NewTownBrain.LANTERN, 1);
            if (mode.equals("stock")) depot.stock.put(torch, 2);
            var calls = new ArrayList<String>();
            var grove = new FakeGrove() {
                @Override public void furnish(NewTownBrain.Body worker, McSettleSession session, String item) {
                    calls.add(worker.id());
                }
            };
            Runnable tick = () -> NewTownBrain.tick(true, world.people, List.of(site), grove,
                    world.owners, world.ledger, world.session, "dev", depot);
            tick.run();
            if (mode.equals("builder") || mode.equals("other")) {
                assert donor.count(torch) == 1 && depot.count(torch) == 1 && maker.count(torch) == 0 : mode;
                assert calls.isEmpty();
                tick.run();
                assert donor.count(torch) == 1 && depot.count(torch) == 0 && maker.count(torch) == 1;
                tick.run();
                assert calls.equals(List.of("zhou")) && depot.deposited == 1 && depot.withdrawn == 1;
                assert world.session.service().backpack(maker.id()).quantity(torch) == 1;
                assert world.session.service().backpack(donor.id()).quantity(torch) == 1;
            } else if (mode.equals("stock")) {
                assert donor.count(torch) == 2 && depot.count(torch) == 1 && maker.count(torch) == 1;
            } else {
                assert depot.count(torch) == 0 && donor.count(torch) == (mode.equals("no-torch") ? 0 : 2) : mode;
                if (mode.equals("pending") || mode.equals("no-torch")) assert calls.equals(List.of("zhou"));
            }
        }
    }

    private static void charterLanternWaitsForPeerTorch() {
        assert NewTownLive.holdGrowerForLantern(NewTownBrain.LANTERN, true, false);
        assert NewTownLive.holdGrowerForLantern(NewTownBrain.LANTERN, false, true);
        assert NewTownLive.holdGrowerForLantern(NewTownBrain.LANTERN, true, true);
        assert !NewTownLive.holdGrowerForLantern(NewTownBrain.LANTERN, false, false);
        assert !NewTownLive.holdGrowerForLantern("minecraft:torch", true, true);
        assert !NewTownLive.holdGrowerForLantern("minecraft:iron_ingot", true, false);
        assert !NewTownLive.holdGrowerForLantern(null, true, true);
        assert NewTownLive.waitForLanternTorch(false, true);
        assert !NewTownLive.waitForLanternTorch(true, true);
        assert !NewTownLive.waitForLanternTorch(false, false);
        assert !NewTownLive.waitForLanternTorch(true, false);
    }

    private static void charterLanternUsesOnlyMissingNuggets() {
        String nugget = "minecraft:iron_nugget";
        for (int held = 0; held <= 8; held++) {
            var world = Fixture.founded();
            var depot = new FakeDepot(1, 64, 0);
            var maker = world.builder("zhou");
            maker.depotReach = true;
            if (held > 0) maker.give(nugget, held);
            int need = 8 - held;
            if (need > 0) {
                depot.stock.put(nugget, need - 1);
                assert !NewTownBrain.supplyBatch(world.session, world.people, maker, depot, nugget, need);
                assert depot.withdrawn == 0 && maker.count(nugget) == held;
            }
            depot.stock.put(nugget, need + 1);
            assert NewTownBrain.supplyBatch(world.session, world.people, maker, depot, nugget, need) == (need > 0);
            assert maker.count(nugget) == 8 && depot.withdrawn == need && depot.count(nugget) == 1;
            assert NewTownBrain.lanternIron(maker) == 2;
        }
    }

    private static void charterLanternReceivesIronFromNonMaker() {
        String raw = "minecraft:raw_iron";
        for (String id : List.of("lin", "su")) {
            var world = Fixture.founded();
            var depot = new FakeDepot(1, 64, 0);
            var site = new SiteStub() {
                boolean pending;
                @Override public String itemId() { return NewTownBrain.LANTERN; }
                @Override public boolean requestsFinishedItems() { return true; }
                @Override public boolean lanternInKiln() { return pending; }
            };
            List<String> calls = new ArrayList<>();
            var grove = new FakeGrove() {
                @Override public void furnish(NewTownBrain.Body maker, McSettleSession session, String item) {
                    calls.add(maker.id());
                }
            };
            for (var b : world.people) ((Fixture.FakeBody) b).depotReach = true;
            var donor = world.builder(id);
            donor.give(raw, 2);
            if (id.equals("su")) donor.lanternSpace = 0;
            assert NewTownBrain.lanternIron(donor) == 1;
            var maker = world.builder("zhou");
            maker.give("minecraft:iron_nugget", 1);
            Runnable tick = () -> NewTownBrain.tick(true, world.people, List.of(site), grove,
                    world.owners, world.ledger, world.session, "dev", depot);
            site.pending = true;
            tick.run();
            assert calls.equals(List.of("zhou")) && donor.count(raw) == 2 && depot.deposited == 0;
            site.pending = false;
            tick.run();
            assert donor.count(raw) == 1 && depot.count(raw) == 1 && maker.count(raw) == 0;
            tick.run();
            assert maker.count(raw) == 1 && donor.count(raw) == 1 && depot.count(raw) == 0;
            tick.run();
            assert depot.deposited == 1 && depot.withdrawn == 1 && calls.equals(List.of("zhou", "zhou"));
            assert world.session.service().backpack(maker.id()).quantity(raw) == 1;
            assert world.session.service().backpack(donor.id()).quantity(raw) == 1;
        }
    }

    private static void oakWaitIsLocalToActiveSearch() {
        var window = new NewTownLive.OakWait();
        UUID farm = new UUID(4, 7);
        for (int i = 0; i < 399; i++) assert window.search(farm, 42, i) == i;
        assert window.search(farm, 42, 5000) == 399;
        assert window.search(farm, 42, 5000) == 399;
        assert window.search(farm, 42, 5001) == 400;
        assert window.search(farm, 43, 5002) == 0;
        assert window.search(farm, 43, 5003) == 1;
        assert window.search(new UUID(4, 8), 43, 5004) == 0;
        window.clear();
        assert window.search(new UUID(4, 8), 43, 5010) == 0;
    }

    private static void lanternHandoffDoesNotStarveRelief() {
        var order = new NewTownLive.LanternHandoff();
        UUID hall = new UUID(1, 1);
        assert !order.active(hall, 490, 0, false, false, false);
        assert !order.active(hall, 490, 20, true, true, false);
        assert order.active(hall, 490, 100, true, false, false);
        assert !order.active(hall, 490, 200, true, true, false);
        assert !order.active(hall, 490, 250, false, false, false);
        assert order.active(hall, 490, 699, true, false, false);
        assert !order.active(hall, 490, 700, true, false, false);
        assert !order.active(hall, 490, 1800, true, false, false);
        assert order.active(hall, 491, 1900, true, false, false);
        assert order.active(new UUID(2, 2), 491, 2900, true, false, false);
        // Waiting on the hall's iron or charcoal kiln freezes the clock: a slow
        // furnace must not expire the handoff and pull the maker off the lantern.
        var paused = new NewTownLive.LanternHandoff();
        UUID site = new UUID(3, 3);
        assert paused.active(site, 490, 0, true, false, true);
        assert paused.active(site, 490, 5000, true, false, true);
        assert paused.active(site, 490, 5000, true, false, false);
        assert paused.active(site, 490, 5599, true, false, false);
        assert !paused.active(site, 490, 5600, true, false, false);
        // Several waits all pause; a new step or site starts a fresh budget.
        var two = new NewTownLive.LanternHandoff();
        assert two.active(site, 491, 0, true, false, false);
        assert two.active(site, 491, 100, true, false, true);
        assert two.active(site, 491, 300, true, false, false);
        assert two.active(site, 491, 500, true, false, true);
        assert two.active(site, 491, 800, true, false, false);
        assert two.active(site, 491, 1000, true, false, false);
        assert !two.active(site, 491, 1100, true, false, false);
        assert two.active(site, 492, 1101, true, false, true);
        assert two.active(site, 492, 9000, true, false, true);
        assert two.active(site, 492, 9000, true, false, false);
        assert two.active(site, 492, 9599, true, false, false);
        assert !two.active(site, 492, 9600, true, false, false);
        // Gathering kelp or handing off the iron still ends the priority at once.
        assert !two.active(site, 493, 0, true, true, true);
        assert !two.active(site, 493, 1, false, false, true);
        // The finished lantern in hand is still the hauler's handoff and pauses the
        // clock, so a hungry maker finishes walking it to the builder before kelp.
        assert two.active(site, 494, 0, true, false, true);
        assert two.active(site, 494, 9000, true, false, true);
        // The 600-tick budget is per handoff stage: waiting for the furnace or
        // hauling an oak log cannot expire it, and every stage change restarts it.
        var staged = new NewTownLive.LanternHandoff();
        UUID hall2 = new UUID(4, 4);
        int raw = NewTownLive.LanternHandoff.STAGE_IRON, ingot = NewTownLive.LanternHandoff.STAGE_INGOT;
        int nugget = NewTownLive.LanternHandoff.STAGE_NUGGETS, lantern = NewTownLive.LanternHandoff.STAGE_LANTERN;
        int placing = NewTownLive.LanternHandoff.STAGE_PLACING;
        assert staged.active(hall2, 1, 0, true, false, true, raw);
        assert staged.active(hall2, 1, 5000, true, false, true, raw);
        assert staged.active(hall2, 1, 5000, true, false, false, raw);
        assert staged.active(hall2, 1, 5599, true, false, false, raw);
        assert !staged.active(hall2, 1, 5600, true, false, false, raw);
        // Staying in the same stage cannot renew the budget, even after a pause.
        assert staged.active(hall2, 4, 0, true, false, false, raw);
        assert staged.active(hall2, 4, 500, true, false, true, raw);
        assert staged.active(hall2, 4, 700, true, false, false, raw);
        assert staged.active(hall2, 4, 799, true, false, false, raw);
        assert !staged.active(hall2, 4, 800, true, false, false, raw);
        // Reaching the ingot stage starts one fresh 600-tick budget.
        assert staged.active(hall2, 1, 10000, true, false, false, ingot);
        assert staged.active(hall2, 1, 10599, true, false, false, ingot);
        assert !staged.active(hall2, 1, 10600, true, false, false, ingot);
        assert staged.active(hall2, 1, 11000, true, false, false, nugget);
        assert staged.active(hall2, 1, 11599, true, false, false, nugget);
        assert !staged.active(hall2, 1, 11600, true, false, false, nugget);
        assert staged.active(hall2, 1, 12000, true, false, false, lantern);
        assert staged.active(hall2, 1, 12599, true, false, false, lantern);
        assert !staged.active(hall2, 1, 12600, true, false, false, lantern);
        assert staged.active(hall2, 1, 13000, true, false, false, placing);
        assert staged.active(hall2, 1, 13599, true, false, false, placing);
        assert !staged.active(hall2, 1, 13600, true, false, false, placing);
        // A stage change seen while paused starts a fresh budget, paused from that moment.
        assert staged.active(hall2, 2, 0, true, false, true, raw);
        assert staged.active(hall2, 2, 5000, true, false, true, placing);
        assert staged.active(hall2, 2, 5000, true, false, false, placing);
        assert staged.active(hall2, 2, 5599, true, false, false, placing);
        assert !staged.active(hall2, 2, 5600, true, false, false, placing);
        // Falling back to a lower stage (a placing flag that clears) also renews
        // the budget instead of locking the handoff into a stale high-water stage.
        assert staged.active(hall2, 2, 5600, true, false, false, lantern);
        assert staged.active(hall2, 2, 6199, true, false, false, lantern);
        assert !staged.active(hall2, 2, 6200, true, false, false, lantern);
        // Revisiting either of two known stages cannot grant a third window.
        assert staged.active(hall2, 8, 0, true, false, false, raw);
        assert staged.active(hall2, 8, 500, true, false, false, ingot);
        for (int i = 501; i < 1100; i++)
            assert staged.active(hall2, 8, i, true, false, false, i % 2);
        assert !staged.active(hall2, 8, 1100, true, false, false, raw);
        assert !staged.active(hall2, 8, 1101, true, false, false, ingot);
        assert staged.active(hall2, 8, 1102, true, false, false, nugget);
        // The finished lantern in hand still pauses the clock at its own stage.
        assert staged.active(hall2, 3, 0, true, false, true, lantern);
        assert staged.active(hall2, 3, 9000, true, false, true, lantern);
        // Progress mapping: placed step only counts once the lantern left the hands.
        assert NewTownLive.lanternHandoffStage(true, true, 0, 0) == lantern;
        assert NewTownLive.lanternHandoffStage(false, true, 0, 0) == placing;
        assert NewTownLive.lanternHandoffStage(false, false, 0, 8) == nugget;
        assert NewTownLive.lanternHandoffStage(false, false, 1, 0) == ingot;
        assert NewTownLive.lanternHandoffStage(false, false, 0, 0) == raw;
        // What counts as iron still for the lantern: ingots, eight nuggets, raw
        // iron with a free furnace, or a batch already smelting in the hall's kiln.
        assert NewTownLive.lanternHandoffInHand(1, 0, 0, false, false);
        assert NewTownLive.lanternHandoffInHand(0, 8, 0, false, false);
        assert !NewTownLive.lanternHandoffInHand(0, 7, 0, false, false);
        assert NewTownLive.lanternHandoffInHand(0, 0, 1, true, false);
        assert !NewTownLive.lanternHandoffInHand(0, 0, 1, false, false);
        assert NewTownLive.lanternHandoffInHand(0, 0, 0, false, true);
        assert !NewTownLive.lanternHandoffInHand(0, 0, 0, true, false);
        // The charcoal batch stays ours while it burns even after the fuel slot
        // empties (log fuel is consumed at ignition, sticks halfway through), and
        // a lone charcoal in the output is collected whatever sits in the fuel slot.
        assert NewTownLive.charcoalBatchOwned(true, 1, true, true, true, true, false, 0);
        assert NewTownLive.charcoalBatchOwned(true, 1, true, false, true, false, false, 0);
        assert !NewTownLive.charcoalBatchOwned(true, 1, true, true, true, false, false, 0);
        assert !NewTownLive.charcoalBatchOwned(true, 1, true, false, false, false, false, 0);
        assert !NewTownLive.charcoalBatchOwned(true, 2, true, false, true, true, false, 0);
        assert !NewTownLive.charcoalBatchOwned(true, 1, false, false, true, true, false, 0);
        assert NewTownLive.charcoalBatchOwned(false, 0, false, false, false, false, true, 1);
        assert NewTownLive.charcoalBatchOwned(false, 0, false, true, true, false, true, 1);
        assert !NewTownLive.charcoalBatchOwned(false, 0, false, false, false, false, true, 2);
    }

    private static void charterTimberTripIsBounded() {
        String oak = "minecraft:oak_log", pine = "minecraft:spruce_log";
        assert NewTownLive.timberTripCovers(oak, Set.of(oak), 25);
        assert NewTownLive.timberTripCovers("minecraft:oak_planks", Set.of(oak), 399);
        assert NewTownLive.timberTripCovers(pine, Set.of(oak, pine), 100);
        assert !NewTownLive.timberTripCovers(oak, Set.of(oak), 400);
        assert !NewTownLive.timberTripCovers(oak, Set.of(oak), -1);
        assert !NewTownLive.timberTripCovers(oak, Set.of(), 26);
        assert !NewTownLive.timberTripCovers(oak, Set.of(pine), 50);
        assert !NewTownLive.timberTripCovers("minecraft:oak_planks", Set.of(pine), 50);
        assert !NewTownLive.timberTripCovers("minecraft:glass", Set.of("minecraft:glass"), 25);
    }

    private static void charterGlassMealDelayIsBounded() {
        var people = Fixture.founded();
        var maker = people.builder("zhou");
        var meal = Set.of(maker.id());
        String sand = "minecraft:sand", fuel = "minecraft:oak_planks";
        maker.give(sand, 5);
        maker.give(fuel, 3);
        people.builder("lin").give(sand, 1);
        people.builder("lin").give(fuel, 1);
        assert !NewTownLive.glassBatchAtMeal(people.people, meal, 30);
        maker.give(sand, 1);
        assert !NewTownLive.glassBatchAtMeal(people.people, meal, 30);
        maker.give(fuel, 1);
        assert NewTownLive.glassBatchAtMeal(people.people, meal, 30);
        assert NewTownLive.glassBatchAtMeal(people.people, meal, 1199);
        assert !NewTownLive.glassBatchAtMeal(people.people, meal, 1200);
        assert !NewTownLive.glassBatchAtMeal(people.people, Set.of("lin"), 30);
        assert !NewTownLive.glassBatchAtMeal(people.people, Set.of(), 30);
        assert !NewTownLive.glassBatchAtMeal(List.of(maker), meal, 30);
        assert maker.count(sand) == 6 && maker.count(fuel) == 4 && maker.count(NewTownBrain.GLASS) == 0;
        var other = people.body("farmer", "civitas:farmer", 0, 64, 0);
        other.give(sand, 6);
        other.give(fuel, 4);
        assert !NewTownLive.glassBatchAtMeal(List.of(maker, other), Set.of("farmer"), 30);
        maker.give(NewTownBrain.GLASS, 59);
        assert !NewTownLive.glassBatchAtMeal(people.people, meal, 30);
    }

    private static void charterGlassSharesOnlyMissingSand() {
        assert NewTownLive.mealCarriesFitting("minecraft:barrel", "civitas:builder", true, 1);
        assert NewTownLive.mealCarriesFitting("minecraft:torch", "civitas:hauler", true, 1);
        assert !NewTownLive.mealCarriesFitting("minecraft:barrel", "civitas:builder", false, 1);
        assert !NewTownLive.mealCarriesFitting("minecraft:barrel", "civitas:builder", true, 0);
        assert !NewTownLive.mealCarriesFitting("minecraft:barrel", "civitas:farmer", true, 1);
        assert !NewTownLive.mealCarriesFitting("minecraft:oak_log", "civitas:builder", true, 10);
        String sand = "minecraft:sand";
        var site = new SiteStub() {
            boolean pending;
            @Override public String itemId() { return NewTownBrain.GLASS; }
            @Override public boolean requestsFinishedItems() { return true; }
            @Override public boolean glassInKiln() { return pending; }
        };
        var world = Fixture.founded();
        var depot = new FakeDepot(1, 64, 0);
        var calls = new ArrayList<String>();
        var grove = new FakeGrove() {
            @Override public void furnish(NewTownBrain.Body body, McSettleSession session, String item) {
                assert NewTownBrain.GLASS.equals(item);
                calls.add(body.id());
            }
        };
        var maker = world.builder("zhou");
        var donor = world.builder("lin");
        for (var b : world.people) ((Fixture.FakeBody) b).depotReach = true;
        maker.give(sand, 4);
        donor.give(sand, 4);
        assert NewTownBrain.settleGive(world.session, maker, sand, 4, "initial-smelter-sand");
        assert NewTownBrain.settleGive(world.session, donor, sand, 4, "initial-donor-sand");
        Runnable tick = () -> NewTownBrain.tick(true, world.people, List.of(site), grove,
                world.owners, world.ledger, world.session, "dev", depot);
        site.pending = true;
        tick.run();
        assert depot.deposited == 0 && calls.equals(List.of("zhou"));
        site.pending = false;
        tick.run();
        assert depot.count(sand) == 2 && donor.count(sand) == 2 && maker.count(sand) == 4;
        tick.run();
        assert maker.count(sand) == 6 && depot.count(sand) == 0 && depot.withdrawn == 2;
        tick.run();
        assert calls.equals(List.of("zhou", "zhou")) && depot.deposited == 2;
        assert world.session.service().backpack("zhou").quantity(sand) == 6;
        assert world.session.service().backpack("lin").quantity(sand) == 2;
    }

    private static void charterGlassUsesOneSmelter() {
        var site = new SiteStub() {
            @Override public String itemId() { return NewTownBrain.GLASS; }
            @Override public boolean requestsFinishedItems() { return true; }
        };
        var world = Fixture.founded();
        var depot = new FakeDepot(1, 64, 0);
        var calls = new ArrayList<String>();
        var grove = new FakeGrove() {
            @Override public void furnish(NewTownBrain.Body body, McSettleSession session, String item) {
                assert item.equals(NewTownBrain.GLASS);
                calls.add(body.id());
            }
        };
        var helper = world.builder("zhou");
        var builder = world.builder("lin");
        world.builder("su").give("minecraft:sand", 10);
        helper.give("minecraft:sand", 17);
        helper.give("minecraft:oak_planks", 1);
        for (var b : world.people) ((Fixture.FakeBody) b).depotReach = true;
        Runnable tick = () -> NewTownBrain.tick(true, world.people, List.of(site), grove,
                world.owners, world.ledger, world.session, "dev", depot);
        tick.run();
        assert calls.equals(List.of("zhou")) && !site.placed && depot.deposited == 0;
        assert helper.count("minecraft:sand") == 17 && helper.count(NewTownBrain.GLASS) == 0;
        // Completed product in another worker's bag must go through the box.
        helper.give(NewTownBrain.GLASS, 6);
        for (int i = 0; i < 4 && !site.placed; i++) tick.run();
        assert site.placements == 1 && calls.size() == 1 && depot.deposited == 6;
        assert depot.withdrawn == 6 && builder.count(NewTownBrain.GLASS) == 5;
        assert depot.count(NewTownBrain.GLASS) == 0 && helper.count(NewTownBrain.GLASS) == 0;
        var supplied = Fixture.founded();
        site.placed = false;
        depot.stock.put(NewTownBrain.GLASS, 1);
        supplied.builder("lin").depotReach = true;
        NewTownBrain.tick(true, supplied.people, List.of(site), grove,
                supplied.owners, supplied.ledger, supplied.session, "dev", depot);
        assert supplied.builder("lin").count(NewTownBrain.GLASS) == 1 && calls.size() == 1;
        var solo = Fixture.oneBuilder(site);
        NewTownBrain.tick(true, solo.people, List.of(site), grove,
                solo.owners, solo.ledger, solo.session, "dev", depot);
        assert calls.size() == 1 && !site.placed && solo.builder("lin").activity.contains("等待工地箱补入");
    }

    private static void glassPaneRequiresFullBatch() {
        var world = Fixture.founded();
        var worker = world.builder("zhou");
        String glass = "minecraft:glass", pane = "minecraft:glass_pane";
        assert NewTownBrain.fittings(pane);
        worker.give(glass, 5);
        var bill = Map.of(glass, 6);
        assert !NewTownBrain.craftBatch(world.session, worker, bill, pane, 16);
        assert worker.count(glass) == 5 && worker.count(pane) == 0;
        worker.give(glass, 1);
        assert NewTownBrain.craftBatch(world.session, worker, bill, pane, 16);
        assert !NewTownBrain.craftBatch(world.session, worker, bill, pane, 16);
        assert worker.count(glass) == 0 && worker.count(pane) == 16;
    }

    private static void entranceRepairAccounting() {
        var world = Fixture.founded();
        var worker = world.builder("lin");
        String dirt = "minecraft:coarse_dirt";
        worker.give(dirt, 1);
        assert !NewTownBrain.consumeForSite(world.session, worker, dirt, 1, () -> false);
        assert worker.count(dirt) == 1;
        assert NewTownBrain.consumeForSite(world.session, worker, dirt, 1, () -> true);
        assert !NewTownBrain.consumeForSite(world.session, worker, dirt, 1, () -> { throw new AssertionError(); });
        assert worker.count(dirt) == 0 && world.session.service().backpack("lin").quantity(dirt) == 0;
    }

    private static void suppliedBoardsPreserveBuildingLogs() {
        String boards = "minecraft:spruce_planks", log = "minecraft:spruce_log";
        for (boolean inTransit : new boolean[]{true, false}) {
            var site = new SiteStub() { @Override public String itemId() { return boards; } };
            Fixture world = Fixture.oneBuilder(site);
            var builder = world.builder("lin");
            var porter = world.body("porter", "hauler", 1, 64, 0);
            world.people.add(porter);
            builder.give(log, 6);
            (inTransit ? porter : builder).give(boards, 2);
            for (int i = 0; i < 3 && !site.placed; i++)
                NewTownBrain.tick(true, world.people, List.of(site), world.grove,
                        world.owners, world.ledger, world.session, "dev");
            assert site.placed && builder.count(log) == 6 : "a stocked plank must not cost a roof post";
            assert builder.count(boards) + porter.count(boards) == 1;
        }
    }

    private static void oneBenchWithoutDepot() {
        var world = Fixture.founded();
        String bench = "minecraft:crafting_table", wood = "minecraft:oak_planks";
        var target = new SiteStub() { @Override public String itemId() { return bench; } };
        var grove = new FakeGrove() {
            int calls;
            @Override public void furnish(NewTownBrain.Body maker, McSettleSession session, String item) {
                calls++;
                assert NewTownBrain.craftBatch(session, maker, Map.of(wood, 4), bench, 1);
            }
        };
        world.builder("lin").give(wood, 4);
        world.builder("su").give(wood, 8);
        for (int i = 0; i < 3; i++) NewTownBrain.tick(true, world.people, List.of(target), grove,
                world.owners, world.ledger, world.session, "dev");
        assert grove.calls == 1 && target.placed;
        assert world.builder("lin").count(wood) == 4 && world.builder("su").count(wood) == 4;
        assert world.people.stream().noneMatch(b -> b.count(bench) > 0);
    }

    private static void stairBatchWithoutDepot() {
        var world = Fixture.founded();
        String stairs = "minecraft:cobblestone_stairs";
        var target = new SiteStub() { @Override public String itemId() { return stairs; } };
        var grove = new FakeGrove() {
            @Override public void furnish(NewTownBrain.Body maker, McSettleSession session, String item) {
                assert item.equals(stairs);
                assert NewTownBrain.craftBatch(session, maker, Map.of(NewTownBrain.COBBLE, 6), stairs, 4);
            }
        };
        var mason = world.builder("su");
        var builder = world.builder("lin");
        mason.give(NewTownBrain.COBBLE, 5);
        Runnable tick = () -> NewTownBrain.tick(true, world.people, List.of(target), grove,
                world.owners, world.ledger, world.session, "dev");
        tick.run();
        assert !target.placed && mason.count(stairs) == 0 && mason.count(NewTownBrain.COBBLE) == 5;
        builder.give(NewTownBrain.COBBLE, 3);
        tick.run();
        assert builder.count(NewTownBrain.COBBLE) == 2 && mason.count(NewTownBrain.COBBLE) == 6;
        tick.run();
        assert mason.count(stairs) == 4 && mason.count(NewTownBrain.COBBLE) == 0;
        tick.run();
        assert builder.count(stairs) == 4 && mason.count(stairs) == 0;
        tick.run();
        assert target.placed && builder.count(stairs) == 3;
    }

    private static void splitSpruceStock() {
        var world = Fixture.founded();
        var depot = new FakeDepot(1, 64, 0);
        var donor = world.builder("lin");
        var maker = world.builder("su");
        var builder = world.builder("zhou");
        String birch = "minecraft:birch_sapling";
        maker.depotReach = donor.depotReach = true;
        donor.give(birch, 2);
        donor.give(NewTownBrain.SAPLING, 2);
        maker.give(NewTownBrain.SAPLING, 4);
        assert !NewTownBrain.supplySpruce(world.session, world.people, builder, depot);
        maker.seeking = true;
        assert NewTownBrain.supplySpruce(world.session, world.people, builder, depot);
        assert depot.count(birch) == 1 && donor.count(birch) == 1;
        assert NewTownBrain.supplySpruce(world.session, world.people, builder, depot);
        assert !NewTownBrain.supplySpruce(world.session, world.people, builder, depot);
        assert maker.count(birch) == 1 && depot.count(birch) == 0 && depot.deposited == 1;

        var split = Fixture.founded();
        var carrier = split.builder("lin");
        var grower = split.builder("su");
        carrier.depotReach = grower.depotReach = grower.seeking = true;
        carrier.give(NewTownBrain.SAPLING, 2);
        grower.give(birch, 1);
        assert !NewTownBrain.supplySpruce(split.session, split.people, carrier, depot);
        assert carrier.count(NewTownBrain.SAPLING) == 2 && depot.count(NewTownBrain.SAPLING) == 0;
        carrier.give(NewTownBrain.SAPLING, 2);
        assert NewTownBrain.supplySpruce(split.session, split.people, carrier, depot);
        assert carrier.count(NewTownBrain.SAPLING) == 1 && depot.count(NewTownBrain.SAPLING) == 3;
        assert NewTownBrain.supplySpruce(split.session, split.people, carrier, depot);
        assert !NewTownBrain.supplySpruce(split.session, split.people, carrier, depot);
        assert grower.count(NewTownBrain.SAPLING) == 3 && depot.count(NewTownBrain.SAPLING) == 0;
        grower.give("minecraft:oak_planks", 8);
        grower.give("minecraft:oak_log", 1);
        assert NewTownBrain.spruceStock(grower) > NewTownBrain.spruceStock(carrier);
        carrier.give("minecraft:spruce_log", 1);
        assert NewTownBrain.spruceStock(carrier) > NewTownBrain.spruceStock(grower);
        var kiln = Fixture.founded();
        var source = kiln.builder("lin");
        var burner = kiln.builder("su");
        source.depotReach = burner.depotReach = true;
        String wood = "minecraft:birch_log";
        assert !NewTownBrain.supplyBirch(kiln.session, kiln.people, burner, depot);
        source.give(wood, 5);
        assert NewTownBrain.supplyBirch(kiln.session, kiln.people, burner, depot);
        assert !NewTownBrain.supplyBirch(kiln.session, kiln.people, burner, depot);
        assert source.count(wood) == 4 && depot.count(wood) == 1;
        assert NewTownBrain.fetchExactFromDepot(kiln.session, burner, depot, wood, 1) == 1;
        assert !NewTownBrain.supplyBirch(kiln.session, kiln.people, burner, depot);
        String stick = "minecraft:stick";
        source.give(stick, 1);
        assert !NewTownBrain.supplySticks(kiln.session, kiln.people, burner, depot, 2);
        source.give(stick, 6);
        assert NewTownBrain.supplySticks(kiln.session, kiln.people, burner, depot, 2);
        assert source.count(stick) == 5 && depot.count(stick) == 2;
        assert NewTownBrain.supplySticks(kiln.session, kiln.people, burner, depot, 2);
        assert burner.count(stick) == 2 && depot.count(stick) == 0;
        assert !NewTownBrain.supplySticks(kiln.session, kiln.people, burner, depot, 0);
        String oak = "minecraft:oak_planks";
        source.give(oak, 10);
        burner.give(oak, 2);
        assert NewTownBrain.supplyBatch(kiln.session, kiln.people, burner, depot, oak, 6);
        assert NewTownBrain.supplyBatch(kiln.session, kiln.people, burner, depot, oak, 6);
        assert burner.count(oak) == 8 && source.count(oak) == 4 && depot.count(oak) == 0;
    }

    private static void spruceNurseryConsumesBothSpecies() {
        var world = Fixture.founded();
        var worker = world.builder("zhou");
        String oak = "minecraft:oak_sapling", birch = "minecraft:birch_sapling", spruce = "minecraft:spruce_sapling";
        var bill = Map.of(oak, 2, birch, 1);
        worker.give(oak, 2);
        assert !NewTownBrain.craftBatch(world.session, worker, bill, spruce, 2);
        assert worker.count(oak) == 2 && worker.count(spruce) == 0;
        worker.give(birch, 1);
        assert NewTownBrain.craftBatch(world.session, worker, bill, spruce, 2);
        assert !NewTownBrain.craftBatch(world.session, worker, bill, spruce, 2);
        assert worker.count(oak) == 0 && worker.count(birch) == 0 && worker.count(spruce) == 2;
    }

    private static void rawBatchReachesBuilder() {
        var site = new SiteStub() {
            @Override public String itemId() { return "minecraft:oak_log"; }
        };
        Fixture world = Fixture.founded();
        world.builder("lin").give(site.itemId(), 2);
        world.builder("su").give(site.itemId(), NewTownBrain.GATHER_BATCH);
        NewTownBrain.tick(true, world.people, List.of(site), world.grove,
                world.owners, world.ledger, world.session, "dev");
        assert site.placed && world.builder("su").count(site.itemId()) == 0;
        assert world.builder("lin").count(site.itemId()) == 1 + NewTownBrain.GATHER_BATCH;
    }

    private static void accessOwnershipNormalizesAndDeduplicates() {
        BlockPos a = new BlockPos(1, 70, 1);
        BlockPos b = new BlockPos(2, 71, 1);
        BlockPos c = new BlockPos(3, 72, 1);
        BlockPos outside = new BlockPos(9, 70, 9);
        List<BlockPos> planned = List.of(a, b, c, b);
        assert NewTownLive.normalizeAccessPlanned(planned).equals(List.of(a, b, c));
        assert NewTownLive.normalizeAccessOwned(planned, List.of(c, a, c, outside))
                .equals(List.of(a, c));
        assert NewTownLive.normalizeAccessOwned(planned, List.of(outside)).isEmpty();
    }

    private static void accessMaterialPreservesTargetBlock() {
        String cobble = "minecraft:cobblestone";
        String dirt = "minecraft:dirt";
        assert NewTownLive.scaffoldShortage(5, 0, 0) == 5;
        assert NewTownLive.scaffoldShortage(6, 2, 3) == 1;
        assert NewTownLive.scaffoldShortage(4, 2, 2) == 0;
        assert NewTownLive.scaffoldShortage(3, 5, 0) == 0;
        assert NewTownLive.selectAccessMaterial(cobble, 1, 0, 0, 0, 1) == null;
        assert NewTownLive.selectAccessMaterial(cobble, 0, 5, 0, 0, 5) == null;
        assert cobble.equals(NewTownLive.selectAccessMaterial(cobble, 1, 5, 0, 0, 5));
        assert cobble.equals(NewTownLive.selectAccessMaterial(cobble, 2, 0, 0, 0, 1));
        assert cobble.equals(NewTownLive.selectAccessMaterial(cobble, 1, 1, 0, 0, 1));
        assert dirt.equals(NewTownLive.selectAccessMaterial("minecraft:spruce_planks", 0, 0, 2, 0, 2));
        assert NewTownLive.selectAccessMaterial("minecraft:spruce_planks", 0, 0, 1, 0, 2) == null;
        assert dirt.equals(NewTownLive.selectAccessMaterial(cobble, 0, 1, 2, 0, 2));
    }

    private static void accessSavedDataRoundTrip() {
        UUID building = UUID.fromString("743978f8-f7e4-4318-82fa-5571d392b1f7");
        UUID builder = UUID.fromString("492ee4a5-fff2-4548-9a37-d5c23250e314");
        BlockPos target = new BlockPos(119, 74, 156);
        BlockPos base = new BlockPos(121, 72, 158);
        List<BlockPos> planned = List.of(new BlockPos(121, 72, 159), new BlockPos(121, 73, 158));
        List<BlockPos> owned = List.of(planned.getFirst());
        NewTownAccessSavedData original = new NewTownAccessSavedData();
        original.put(new NewTownAccessSavedData.Entry(building, builder, "minecraft:overworld",
                target, base, "minecraft:cobblestone", planned, owned));
        var tag = original.save(new net.minecraft.nbt.CompoundTag(), null);
        NewTownAccessSavedData restored = NewTownAccessSavedData.load(tag, null);
        assert restored.entries().size() == 1;
        assert original.find(building).equals(restored.find(building));
        restored.remove(building);
        assert restored.find(building) == null && restored.entries().isEmpty();
        var bottom = base.south();
        var plan = java.util.stream.IntStream.range(0, 6).mapToObj(bottom::above).toList();
        var state = new NewTownAccessSavedData.Column("RETURN_TO_TOP", true, false, 77, 1092);
        var scaffold = new NewTownAccessSavedData.Entry(building, builder, "minecraft:overworld",
                target, base, "minecraft:scaffolding", plan, plan, state);
        original.put(scaffold);
        var saved = original.save(new net.minecraft.nbt.CompoundTag(), null);
        assert scaffold.equals(NewTownAccessSavedData.load(saved, null).find(building));
        assert NewTownLive.ScaffoldAccess.validColumn(plan, plan, base);
        assert NewTownLive.ScaffoldAccess.validColumn(plan, plan.subList(0, 3), base);
        assert !NewTownLive.ScaffoldAccess.validColumn(plan, List.of(), base);
        assert !NewTownLive.ScaffoldAccess.validColumn(plan, List.of(base), base);
        assert !NewTownLive.ScaffoldAccess.validColumn(plan, List.of(bottom, bottom), base);
        assert !NewTownLive.ScaffoldAccess.validColumn(plan, plan, base.north());
        assert !NewTownLive.ScaffoldAccess.validColumn(List.of(bottom, bottom.above(2)), List.of(bottom), base);
        assert !NewTownLive.ScaffoldAccess.validColumn(
                java.util.stream.IntStream.range(0, 7).mapToObj(bottom::above).toList(), plan, base);
    }

    private static void slabTransferOnlyOnDemand() {
        var world = Fixture.founded();
        var depot = new FakeDepot(1, 64, 0);
        var builder = world.builder("lin");
        var slab = new SiteStub() {
            @Override public String itemId() { return "minecraft:spruce_slab"; }
        };
        String pine = "minecraft:spruce_planks";
        Runnable tick = () -> NewTownBrain.tick(true, world.people, List.of(slab), world.grove,
                world.owners, world.ledger, world.session, "dev", depot);
        builder.give(pine, 2);
        tick.run();
        assert depot.deposited == 0;
        depot.stock.put(pine, 2);
        tick.run();
        assert builder.count(pine) == 1 && depot.count(pine) == 3 && depot.deposited == 1;
        tick.run();
        assert depot.deposited == 1;
    }

    private static void whiteFeltRequiresStick() {
        var world = Fixture.founded();
        var maker = world.builder("su");
        String white = "minecraft:white_wool", stick = "minecraft:stick";
        assert stick.equals(NewTownBrain.feltBinder(white));
        assert NewTownBrain.POPPY.equals(NewTownBrain.feltBinder(NewTownBrain.RED_WOOL));
        var bill = Map.of(NewTownBrain.SAPLING, 4, stick, 1);
        maker.give(NewTownBrain.SAPLING, 4);
        maker.give(NewTownBrain.POPPY, 1);
        assert !NewTownBrain.craftBatch(world.session, maker, bill, white, 2);
        assert maker.count(NewTownBrain.SAPLING) == 4 && maker.count(white) == 0;
        maker.give(stick, 1);
        assert NewTownBrain.craftBatch(world.session, maker, bill, white, 2);
        assert maker.count(NewTownBrain.POPPY) == 1 && maker.count(white) == 2 && maker.count(stick) == 0;
    }

    private static void leafBundlesShareOnlyMissingSticks() {
        var world = Fixture.founded();
        var depot = new FakeDepot(1, 64, 0);
        var builder = world.builder("lin");
        var maker = world.builder("su");
        var donor = world.builder("zhou");
        String leaves = NewTownBrain.OAK_LEAVES, stick = NewTownBrain.STICK, seed = NewTownBrain.SAPLING;
        var hall = new SiteStub() {
            @Override public String itemId() { return leaves; }
            @Override public boolean requestsFinishedItems() { return true; }
        };
        var other = new SiteStub() { @Override public String itemId() { return leaves; } };
        donor.give(stick, 4);
        assert !NewTownBrain.shareLeafStick(world.session, hall, world.people, maker, depot);
        maker.give(seed, 1);
        assert NewTownBrain.gardener(world.people, builder, leaves, hall) == maker;
        assert !NewTownBrain.shareLeafStick(world.session, other, world.people, maker, depot);
        assert NewTownBrain.shareLeafStick(world.session, hall, world.people, maker, depot);
        assert donor.count(stick) == 4 && depot.deposited == 0 && world.moves == 1;
        donor.depotReach = true;
        depot.stock.put(leaves, 2);
        assert !NewTownBrain.shareLeafStick(world.session, hall, world.people, maker, depot);
        depot.stock.clear();
        builder.give(leaves, 1);
        assert !NewTownBrain.shareLeafStick(world.session, hall, world.people, maker, depot);
        assert builder.take(leaves, 1);
        depot.stock.put(stick, 1);
        assert !NewTownBrain.shareLeafStick(world.session, hall, world.people, maker, depot);
        depot.stock.clear();
        assert NewTownBrain.shareLeafStick(world.session, hall, world.people, maker, depot);
        assert !NewTownBrain.shareLeafStick(world.session, hall, world.people, maker, depot);
        assert donor.count(stick) == 3 && depot.deposited == 1 && depot.count(stick) == 1;
        assert NewTownBrain.fetchExactFromDepot(world.session, maker, depot, stick, 1) == 1;
        assert !NewTownBrain.shareLeafStick(world.session, hall, world.people, maker, depot);
        var bill = Map.of(seed, 1, stick, 1);
        assert NewTownBrain.craftBatch(world.session, maker, bill, leaves, 2);
        assert !NewTownBrain.craftBatch(world.session, maker, bill, leaves, 2);
        assert maker.count(seed) == 0 && maker.count(stick) == 0 && maker.count(leaves) == 2;
        assert depot.count(stick) == 0 && donor.count(stick) == 3;
    }

    private static void flowerCompostUsesRealSurplus(String flower) {
        var world = Fixture.founded();
        var depot = new FakeDepot(1, 64, 0);
        var donor = world.builder("lin");
        var grower = world.builder("su");
        var sapling = NewTownBrain.SAPLING;
        donor.give(sapling, 17);
        grower.give(sapling, 4);
        var pot = new SiteStub() {
            @Override public String itemId() { return flower; }
        };
        Runnable tick = () -> NewTownBrain.tick(true, world.people, List.of(pot), world.grove,
                world.owners, world.ledger, world.session, "dev", depot);
        tick.run();
        assert donor.count(sapling) == 17 && depot.deposited == 0;
        grower.compostShort = true;
        tick.run();
        assert depot.count(sapling) == 8 && donor.count(sapling) == 9;
        tick.run();
        assert depot.deposited == 8;
        assert NewTownBrain.fetchExactFromDepot(world.session, grower, depot, sapling, 8) == 8;
        assert grower.take(sapling, 8);
        tick.run();
        assert donor.count(sapling) == 7 && depot.count(sapling) == 2 && depot.deposited == 10;
        assert NewTownBrain.fetchExactFromDepot(world.session, grower, depot, sapling, 2) == 2;
        tick.run();
        assert depot.deposited == 10 && donor.count(sapling) == 7 && !pot.placed;
        String grain = NewTownBrain.WHEAT_SEEDS;
        donor.give(grain, 5);
        tick.run();
        assert depot.count(grain) == 0 && donor.count(grain) == 5;
        donor.planted = 3;
        grower.compostShort = false;
        tick.run();
        assert depot.count(grain) == 0 && donor.count(grain) == 5;
        grower.compostShort = true;
        tick.run();
        assert depot.count(grain) == 4 && donor.count(grain) == 1;
        tick.run();
        assert depot.count(grain) == 4 && depot.deposited == 14;
        assert NewTownBrain.fetchExactFromDepot(world.session, grower, depot, grain, 4) == 4;
        tick.run();
        assert grower.count(grain) == 4 && depot.count(grain) == 0 && donor.count(grain) == 1;
    }

    private static void haulerCompostsThePlantersSurplus() {
        var world = Fixture.founded();
        var grower = world.builder("su");
        var helper = world.builder("zhou");
        String grain = NewTownBrain.WHEAT_SEEDS;
        grower.planted = 3;
        grower.give(grain, 3);
        helper.give(grain, 1);
        var hall = new SiteStub() {
            @Override public String itemId() { return NewTownBrain.POPPY; }
            @Override public boolean requestsFinishedItems() { return true; }
        };
        String site = hall.id();
        int offered = NewTownBrain.sparePlotSeeds(hall, helper, grower);
        assert offered == 2 && grower.take(grain, offered);
        helper.give(grain, offered);
        assert NewTownBrain.compostSeedReserve(site, helper, null) == 4;
        assert NewTownBrain.compostSeedReserve(site, helper, helper) == 4;
        assert NewTownBrain.compostSeedReserve(site, world.builder("lin"), grower) == 4;
        var outsider = world.body("other", "other:hauler", 1, 64, 0);
        assert NewTownBrain.compostSeedReserve(site, outsider, grower) == 4;
        assert NewTownBrain.compostSeedReserve(site, helper, grower) == 1;
        assert NewTownBrain.consumeForSite(world.session, helper, grain, 1, () -> true);
        grower.planted = 2;
        assert NewTownBrain.compostSeedReserve(site, helper, grower) == 4;
        assert NewTownBrain.compostSeedReserve(site, grower, grower) == 2;
        grower.planted = 3;
        assert grower.take(grain, 1);
        assert NewTownBrain.compostSeedReserve(site, helper, grower) == 4;
        grower.give(grain, 1);
        helper.planted = 1;
        assert NewTownBrain.compostSeedReserve(site, helper, grower) == 3;
        helper.planted = 0;
        assert NewTownBrain.compostSeedReserve(site, helper, grower) == 1;
        assert !NewTownBrain.consumeForSite(world.session, helper, grain, 1, () -> false);
        assert helper.count(grain) == 2;
        assert NewTownBrain.consumeForSite(world.session, helper, grain, 1, () -> true);
        assert helper.count(grain) == NewTownBrain.compostSeedReserve(site, helper, grower);
        assert grower.count(grain) == 1 && grower.planted == 3;
    }

    private static void haulerSeedHandoffRechecksStock() {
        var world = Fixture.founded();
        var depot = new FakeDepot(1, 64, 0);
        var hauler = world.builder("zhou");
        var grower = world.builder("su");
        var seeds = NewTownBrain.WHEAT_SEEDS;
        String flower = "minecraft:dandelion";
        grower.give(NewTownBrain.SAPLING, 3);
        grower.give(seeds, 1);
        grower.compostShort = true;
        hauler.give(seeds, 6);
        var hall = new SiteStub() {
            @Override public String itemId() { return flower; }
            @Override public boolean requestsFinishedItems() { return true; }
        };
        Runnable tick = () -> NewTownBrain.tick(true, world.people, List.of(hall), world.grove,
                world.owners, world.ledger, world.session, "dev", depot);
        for (int crops = 0; crops < 3; crops++) {
            grower.planted = crops;
            tick.run();
            assert depot.deposited == 0 && hauler.count(seeds) == 6;
        }
        grower.planted = 3;
        var builder = world.builder("lin");
        hauler.give(NewTownBrain.SAPLING, 4);
        List<NewTownBrain.Body> reversed = List.of(builder, hauler, grower);
        assert NewTownBrain.gardener(reversed, builder, flower, hall) == grower;
        assert NewTownBrain.gardener(reversed, builder, flower, new SiteStub()) == hauler;
        hauler.siteCompost = true;
        assert NewTownBrain.gardener(reversed, builder, flower, hall) == hauler;
        hauler.siteCompost = false;
        hauler.give("minecraft:bone_meal", 1);
        assert NewTownBrain.gardener(reversed, builder, flower, hall) == hauler;
        assert hauler.take("minecraft:bone_meal", 1);
        assert NewTownBrain.sparePlotSeeds(new SiteStub(), grower, hauler) == 0;
        var other = world.body("extra", "civitas:hauler", 0, 64, 0);
        other.give(seeds, 9);
        assert NewTownBrain.sparePlotSeeds(hall, grower, other) == 8;
        var unrelated = world.body("outsider", "other:hauler", 0, 64, 0);
        unrelated.give(seeds, 9);
        assert NewTownBrain.sparePlotSeeds(hall, grower, unrelated) == 0;
        grower.seedSpace = 0;
        tick.run();
        assert depot.deposited == 0 && hauler.count(seeds) == 6;
        grower.seedSpace = 2;
        hauler.x = 25;
        tick.run();
        assert hauler.x == depot.x && depot.deposited == 0 && hauler.count(seeds) == 6;
        // The trip did not reserve anything. Re-evaluate each dependency on arrival.
        grower.planted = 2;
        tick.run();
        grower.planted = 3;
        world.people.remove(grower);
        tick.run();
        world.people.add(1, grower);
        world.people.remove(hauler);
        tick.run();
        world.people.add(hauler);
        depot.stock.put(seeds, 1);
        tick.run();
        assert depot.deposited == 0 && depot.count(seeds) == 1 && hauler.count(seeds) == 6;
        depot.stock.clear();
        assert hauler.take(seeds, 4);
        tick.run();
        assert depot.deposited == 1 && depot.count(seeds) == 1 && hauler.count(seeds) == 1;
        tick.run();
        assert depot.deposited == 1;
        assert NewTownBrain.fetchExactFromDepot(world.session, grower, depot, seeds, 1) == 1;
        assert NewTownBrain.fetchExactFromDepot(world.session, grower, depot, seeds, 1) == 0;
        assert grower.count(seeds) == 2 && depot.count(seeds) == 0 && depot.withdrawn == 1;
        hauler.give(seeds, 5);
        tick.run();
        assert depot.deposited == 1 && hauler.count(seeds) == 6;
        assert grower.take(seeds, 1);
        tick.run();
        assert depot.deposited == 3 && hauler.count(seeds) == 4 && depot.count(seeds) == 2;
        assert grower.count(seeds) == 1 && !hall.placed;
    }

    private static void nurserySurplusAfterSeedHandoff() {
        var world = Fixture.founded();
        var depot = new FakeDepot(1, 64, 0);
        var hauler = world.builder("zhou");
        var grower = world.builder("su");
        String sapling = NewTownBrain.SAPLING, seeds = NewTownBrain.WHEAT_SEEDS;
        var hall = new SiteStub() {
            @Override public String itemId() { return "minecraft:dandelion"; }
            @Override public boolean requestsFinishedItems() { return true; }
        };
        grower.give(sapling, 3);
        grower.give(seeds, 1);
        hauler.give(sapling, 4);
        hauler.give(seeds, 1);
        grower.planted = 3;
        assert NewTownBrain.nurserySaplings(hall, grower, hauler) == 0;
        grower.compostShort = true;
        assert NewTownBrain.nurserySaplings(hall, grower, hauler) == 2;
        grower.saplingSpace = 1;
        assert NewTownBrain.nurserySaplings(hall, grower, hauler) == 0;
        grower.saplingSpace = 64;
        assert grower.take(sapling, 1);
        assert NewTownBrain.nurserySaplings(hall, grower, hauler) == 0;
        grower.give(sapling, 1);
        hauler.planted = 1;
        assert NewTownBrain.nurserySaplings(hall, grower, hauler) == 0;
        hauler.planted = 0;
        assert hauler.take(seeds, 1);
        assert NewTownBrain.nurserySaplings(hall, grower, hauler) == 0;
        hauler.give(seeds, 1);
        assert NewTownBrain.nurserySaplings(new SiteStub(), grower, hauler) == 0;
        assert NewTownBrain.nurserySaplings(hall, grower, world.builder("lin")) == 0;
        hauler.siteCompost = true;
        assert NewTownBrain.nurserySaplings(hall, grower, hauler) == 0;
        hauler.siteCompost = false;
        hauler.give(seeds, 1);
        assert NewTownBrain.nurserySaplings(hall, grower, hauler) == 0;
        assert hauler.take(seeds, 1);
        Runnable tick = () -> NewTownBrain.tick(true, world.people, List.of(hall), world.grove,
                world.owners, world.ledger, world.session, "dev", depot);
        hauler.x = 24;
        tick.run();
        assert hauler.x == depot.x && depot.deposited == 0;
        grower.planted = 2;
        tick.run();
        grower.planted = 3;
        depot.stock.put(seeds, 1);
        tick.run();
        depot.stock.clear();
        hauler.give("minecraft:bone", 1);
        tick.run();
        assert hauler.take("minecraft:bone", 1);
        assert hauler.take(sapling, 1);
        tick.run();
        assert depot.deposited == 0 && hauler.count(sapling) == 3;
        hauler.give(sapling, 1);
        var second = world.body("second", "civitas:hauler", depot.x, 64, 0);
        second.give(sapling, 4);
        second.give(seeds, 1);
        world.people.add(second);
        tick.run();
        tick.run();
        assert depot.deposited == 2 && depot.count(sapling) == 2 && hauler.count(sapling) == 2;
        assert second.count(sapling) == 4 && second.count(seeds) == 1;
        assert NewTownBrain.fetchExactFromDepot(world.session, grower, depot, sapling, 2) == 2;
        assert grower.count(sapling) == 5 && depot.count(sapling) == 0;
        tick.run();
        assert depot.deposited == 2 && depot.withdrawn == 2;
        assert hauler.count(seeds) == 1 && grower.count(seeds) == 1;
    }

    private static void woolTransferOnlyOnDemand() {
        var world = Fixture.founded();
        var depot = new FakeDepot(1, 64, 0);
        var donor = world.builder("lin");
        var maker = world.builder("su");
        donor.give(NewTownBrain.POPPY, 2);
        maker.give(NewTownBrain.SAPLING, 3);
        var wool = new SiteStub() {
            @Override public String itemId() { return NewTownBrain.RED_WOOL; }
        };
        Runnable tick = () -> NewTownBrain.tick(true, world.people, List.of(wool), world.grove,
                world.owners, world.ledger, world.session, "dev", depot);
        tick.run();
        assert donor.count(NewTownBrain.POPPY) == 2 && depot.deposited == 0;
        maker.give(NewTownBrain.SAPLING, 1);
        tick.run();
        tick.run();
        assert donor.count(NewTownBrain.POPPY) == 1 && depot.count(NewTownBrain.POPPY) == 1;
        assert depot.deposited == 1 && maker.count(NewTownBrain.SAPLING) == 4 && !wool.placed;
    }

    private static void redFeltBorrowsBoneForPoppy() {
        // Stalled warehouse at step 625: the gardener held only four saplings and no
        // poppy, bone or bone meal; the builder carried a bone that never moved.
        var world = Fixture.founded();
        var depot = new FakeDepot(1, 64, 0);
        var donor = world.builder("lin");
        var maker = world.builder("su");
        String bone = "minecraft:bone", meal = "minecraft:bone_meal", sapling = NewTownBrain.SAPLING;
        donor.x = 10;
        donor.give(bone, 1);
        maker.give(sapling, 4);
        var wool = new SiteStub() {
            @Override public String itemId() { return NewTownBrain.RED_WOOL; }
        };
        Runnable tick = () -> NewTownBrain.tick(true, world.people, List.of(wool), world.grove,
                world.owners, world.ledger, world.session, "dev", depot);
        tick.run();
        assert donor.count(bone) == 1 && depot.deposited == 0;
        tick.run();
        assert donor.count(bone) == 0 && depot.count(bone) == 1 && depot.deposited == 1;
        tick.run();
        assert depot.deposited == 1 && depot.count(bone) == 1;
        assert NewTownBrain.fetchExactFromDepot(world.session, maker, depot, bone, 1) == 1;
        assert maker.take(bone, 1);
        tick.run();
        assert depot.deposited == 1;
        maker.give(meal, 3);
        tick.run();
        assert depot.deposited == 1;
        assert maker.take(meal, 3);
        donor.give(bone, 1);
        donor.give(meal, 1);
        tick.run();
        assert donor.count(meal) == 0 && donor.count(bone) == 1;
        assert depot.count(meal) == 1 && depot.deposited == 2;
        // White felt binds with a stick: a helper's bone must not be borrowed.
        var whiteWorld = Fixture.founded();
        var whiteDepot = new FakeDepot(1, 64, 0);
        var whiteDonor = whiteWorld.builder("lin");
        var whiteMaker = whiteWorld.builder("su");
        whiteDonor.give(bone, 1);
        whiteMaker.give(sapling, 4);
        var white = new SiteStub() {
            @Override public String itemId() { return "minecraft:white_wool"; }
        };
        Runnable whiteTick = () -> NewTownBrain.tick(true, whiteWorld.people, List.of(white), whiteWorld.grove,
                whiteWorld.owners, whiteWorld.ledger, whiteWorld.session, "dev", whiteDepot);
        whiteTick.run();
        whiteTick.run();
        assert whiteDonor.count(bone) == 1 && whiteDepot.deposited == 0;
    }

    private static void depotReachSkipsLongWalk() {
        Fixture world = Fixture.founded();
        FakeDepot depot = new FakeDepot(20, 64, 20);
        Fixture.FakeBody body = world.builder("lin");
        body.x = 0;
        body.y = 64;
        body.z = 0;
        body.depotReach = true;
        body.give(NewTownBrain.COBBLE, 3);
        int moves = world.moves;
        assert NewTownBrain.depositToDepot(world.session, body, depot, NewTownBrain.COBBLE);
        assert world.moves == moves && body.count(NewTownBrain.COBBLE) == 0 && depot.count(NewTownBrain.COBBLE) == 3;
        assert NewTownBrain.fetchExactFromDepot(world.session, body, depot, NewTownBrain.COBBLE, 2) == 2;
        assert world.moves == moves && body.count(NewTownBrain.COBBLE) == 2 && depot.count(NewTownBrain.COBBLE) == 1;
        assert NewTownBrain.fetchFromDepot(world.session, body, depot, NewTownBrain.COBBLE);
        assert world.moves == moves && body.count(NewTownBrain.COBBLE) == 3 && depot.count(NewTownBrain.COBBLE) == 0;
        body.depotReach = false;
        assert NewTownBrain.depositToDepot(world.session, body, depot, NewTownBrain.COBBLE);
        assert world.moves == moves + 1 && body.count(NewTownBrain.COBBLE) == 3 && depot.count(NewTownBrain.COBBLE) == 0;
    }

    private static void clearingUsesLiveReach() {
        for (boolean visible : new boolean[]{false, true}) {
            var site = new PrepSite() {
                @Override
                public NewTownBrain.Pos clutter() {
                    return dug ? null : new NewTownBrain.Pos(2, visible ? 68 : 65, 0);
                }

                @Override
                public boolean canClear(NewTownBrain.Body body, NewTownBrain.Pos cell) {
                    return visible;
                }
            };
            Fixture world = Fixture.oneBuilder(site);
            NewTownBrain.tick(true, world.people, List.of(site), world.grove,
                    world.owners, world.ledger, world.session, "dev");
            assert site.dug == visible;
            assert world.moves == (visible ? 0 : 1);
            assert world.builder("lin").count(NewTownBrain.DIRT) == (visible ? 1 : 0);
        }
    }

    private static void unassignedResidentsRemainAvailable() {
        for (boolean approaching : new boolean[]{true, false}) {
            PrepSite site = new PrepSite() {
                @Override public boolean approachPlot(NewTownBrain.Body body) { return approaching; }
            };
            Fixture world = Fixture.oneBuilder(site);
            var visitor = world.body("visitor", "", 1, 64, 0);
            world.people.add(visitor);
            NewTownBrain.tick(true, world.people, List.of(site), world.grove,
                    world.owners, world.ledger, world.session, "dev");
            assert "待命".equals(visitor.activity);
            assert site.dug != approaching;
            var worker = world.builder("lin");
            NewTownBrain.standBySite(visitor, "等待工地设施");
            NewTownBrain.standBySite(worker, "等待工地设施");
            assert "待命".equals(visitor.activity);
            assert "等待工地设施".equals(worker.activity);
        }
    }

    private static void groundIsClearedAndFilledBeforePlacement() {
        assert McBuildPhases.withPrepare().get(0).equals("prepare");
        assert McBuildPhases.withPrepare().get(1).equals("foundation");
        PrepSite site = new PrepSite();
        Fixture world = Fixture.oneBuilder(site);
        NewTownBrain.tick(true, world.people, List.of(site), world.grove,
                world.owners, world.ledger, world.session, "dev");
        assert site.dug && !site.filled && !site.placed;
        assert world.builder("lin").count(NewTownBrain.DIRT) == 1;
        NewTownBrain.tick(true, world.people, List.of(site), world.grove,
                world.owners, world.ledger, world.session, "dev");
        assert site.filled && world.builder("lin").count(NewTownBrain.DIRT) == 0;
        assert !site.placed : "the blueprint cell waits until the hole is filled";
        assert site.filledWithDirt;
    }

    private static void buildersPoolRecipeInputs() {
        for (boolean binding : new boolean[]{true, false}) {
            var site = new SiteStub() {
                @Override public String itemId() { return binding ? "minecraft:lectern" : "minecraft:furnace"; }
            };
            Fixture world = Fixture.oneBuilder(site);
            var maker = world.builder("lin");
            var donor = world.body("su", "builder", 1, 64, 0);
            world.people.add(donor);
            String input = binding ? "minecraft:leather" : NewTownBrain.COBBLE;
            int cost = binding ? 3 : 8;
            maker.give(input, cost - 1);
            donor.give(input, 1);
            donor.give("minecraft:oak_log", 4);
            NewTownBrain.tick(true, world.people, List.of(site), world.grove,
                    world.owners, world.ledger, world.session, "dev");
            assert donor.count(input) == 0 && maker.count(input) == cost;
            assert !site.placed && donor.count("minecraft:oak_log") == 4;
        }
    }

    private static void irrigationReturnsOnlySpentBuckets() {
        var blocked = new BlockedSite() {
            @Override public String itemId() { return "minecraft:water_bucket"; }
        };
        var crew = Fixture.oneBuilder(blocked);
        var equipped = crew.builder("lin");
        crew.people.add(crew.body("porter", "hauler", 1, 64, 0));
        equipped.give(blocked.itemId(), 2);
        var supply = new FakeGrove() {
            @Override public void furnish(NewTownBrain.Body maker, McSettleSession session, String item) {
                throw new AssertionError("requested a second bucket while clearing or already supplied");
            }
        };
        NewTownBrain.tick(true, crew.people, List.of(blocked), supply,
                crew.owners, crew.ledger, crew.session, "dev");
        assert blocked.dug && !blocked.placed && equipped.count(blocked.itemId()) == 2;
        NewTownBrain.tick(true, crew.people, List.of(blocked), supply,
                crew.owners, crew.ledger, crew.session, "dev");
        assert blocked.placed && equipped.count(blocked.itemId()) == 1 && equipped.count("minecraft:bucket") == 1;
        for (boolean allowed : new boolean[]{false, true}) {
            var site = new SiteStub() {
                @Override public String itemId() { return "minecraft:water_bucket"; }
                @Override public boolean complete() { return allowed && super.complete(); }
            };
            Fixture world = Fixture.oneBuilder(site);
            var builder = world.builder("lin");
            builder.give(site.itemId(), 1);
            for (int tick = 0; tick < 2; tick++) {
                NewTownBrain.tick(true, world.people, List.of(site), world.grove,
                        world.owners, world.ledger, world.session, "dev");
                assert builder.count(site.itemId()) == (allowed ? 0 : 1);
                assert builder.count("minecraft:bucket") == (allowed ? 1 : 0);
                assert site.placements == (allowed ? 1 : 0);
            }
        }
    }

    private static void blockedCellIsDugBeforeItIsPlaced() {
        BlockedSite site = new BlockedSite();
        Fixture world = Fixture.oneBuilder(site);
        world.builder("lin").give("minecraft:oak_planks", 1);
        NewTownBrain.tick(true, world.people, List.of(site), world.grove,
                world.owners, world.ledger, world.session, "dev");
        assert site.dug && !site.placed;
        assert world.builder("lin").count(NewTownBrain.COBBLE) == 1;
        assert world.builder("lin").count("minecraft:oak_planks") == 1;
        assert "挖掉阻挡".equals(world.builder("lin").activity);
        NewTownBrain.tick(true, world.people, List.of(site), world.grove,
                world.owners, world.ledger, world.session, "dev");
        assert site.placed;
        assert world.builder("lin").count("minecraft:oak_planks") == 0;

        // A valid visible approach may be farther than two cells, and a close
        // approach may still be occluded. Use the live clearing contract for both.
        for (boolean visible : new boolean[]{false, true}) {
            var obstruction = new BlockedSite() {
                @Override public int x() { return visible ? 3 : 1; }
                @Override public boolean canClear(NewTownBrain.Body body, NewTownBrain.Pos cell) {
                    assert cell.equals(new NewTownBrain.Pos(x(), y(), z()));
                    return visible;
                }
            };
            Fixture probe = Fixture.oneBuilder(obstruction);
            var actor = probe.builder("lin");
            NewTownBrain.workSite(actor, obstruction, probe.session);
            assert obstruction.dug == visible && !obstruction.placed;
            assert actor.count(NewTownBrain.COBBLE) == (visible ? 1 : 0);
            assert probe.moves == (visible ? 0 : 1);
        }

        BlockedSite locked = new BlockedSite();
        locked.locked = true;
        Fixture held = Fixture.oneBuilder(locked);
        held.builder("lin").give("minecraft:oak_planks", 1);
        NewTownBrain.tick(true, held.people, List.of(locked), held.grove,
                held.owners, held.ledger, held.session, "dev");
        assert !locked.dug && !locked.placed;
        assert "这一格玩家占用".equals(held.builder("lin").activity);
    }

    private static void sprintTurnsOffBesideTheWork() {
        assert McNavPace.sprint(7, false, false, 80, 80);
        assert McNavPace.speed(7, false, false, 80, 80) == McNavPace.SPRINT_SPEED;
        assert !McNavPace.sprint(6, false, false, 80, 80);
        assert McNavPace.speed(6, false, false, 80, 80) == McNavPace.WALK_SPEED;
        assert !McNavPace.sprint(20, true, false, 80, 80);
        assert !McNavPace.sprint(20, false, true, 80, 80);
        assert !McNavPace.sprint(20, false, false, McNavPace.MIN_HUNGER, 80);
        assert !McNavPace.sprint(20, false, false, 80, McNavPace.MIN_ENERGY);
    }

    private static void flowerReminderRequiresAnIngredientShortage() {
        var grower = Fixture.founded().builder("su");
        var red = NewTownBrain.POPPY;
        String yellow = "minecraft:dandelion";
        grower.give(NewTownBrain.SAPLING, 1);
        assert !NewTownLive.needsFlowerHelp(yellow, 1200, grower, 0, 0, 0);
        grower.compostShort = true;
        assert NewTownLive.needsFlowerHelp(yellow, 1200, grower, 0, 0, 0);
        assert !NewTownLive.needsFlowerHelp(red, 1200, grower, 0, 0, 0);
        grower.give(NewTownBrain.SAPLING, 1);
        assert !NewTownLive.needsFlowerHelp(red, 1199, grower, 0, 0, 0);
        assert !NewTownLive.needsFlowerHelp(red, 1200, null, 0, 0, 0);
        assert !NewTownLive.needsFlowerHelp("minecraft:oak_leaves", 1200, grower, 0, 0, 0);
        assert NewTownLive.needsFlowerHelp(red, 1200, grower, 0, 0, 0);
        assert !NewTownLive.needsFlowerHelp(red, 1200, grower, 1, 0, 0);
        assert !NewTownLive.needsFlowerHelp(red, 1200, grower, 0, 1, 0);
        assert !NewTownLive.needsFlowerHelp(red, 1200, grower, 0, 0, 1);
        for (var item : List.of(red, "minecraft:bone", "minecraft:bone_meal")) {
            grower.give(item, 1);
            assert !NewTownLive.needsFlowerHelp(red, 1200, grower, 0, 0, 0);
            assert grower.take(item, 1);
        }
    }

    private static void kelpCompostTracksHarvestedItems() {
        var cells = new HashSet<Integer>();
        for (int i = 0; i < 129; i++) assert cells.add(FoundingKelp.offset(i));
        assert cells.size() == 129 && cells.contains(-64) && cells.contains(64);
        assert FoundingKelp.limit(0) == 12 && FoundingKelp.limit(6) == 3;
        assert FoundingKelp.mealLimit(-1, 90000, 2, 64, false) == 0;
        assert FoundingKelp.mealLimit(1000, 24999, 2, 64, false) == 0;
        assert FoundingKelp.mealLimit(1000, 25000, 2, 64, false) == 2;
        assert FoundingKelp.mealLimit(1000, 25000, 1, 64, false) == 1;
        assert FoundingKelp.mealLimit(1000, 25000, 2, 1, false) == 0;
        assert FoundingKelp.mealLimit(1000, 25000, 2, 64, true) == 0;
        assert FoundingKelp.resumeMeal(1, 1, 2, true, 275);
        assert !FoundingKelp.resumeMeal(1, 1, 2, true, 274);
        assert !FoundingKelp.resumeMeal(1, 1, 2, false, 300);
        assert !FoundingKelp.resumeMeal(1, 0, 2, true, 300);
        assert !FoundingKelp.resumeMeal(2, 1, 2, true, 300);
        assert !FoundingKelp.resumeMeal(1, 1, 1, true, 300);
        assert !FoundingKelp.resumeMeal(1, 1, 0, true, 300);
        assert FoundingKelp.limit(7) == 0 && FoundingKelp.limit(8) == 0;
        var bin = new BlockPos(134, 69, 176);
        assert !FoundingKelp.distant(bin, bin.below(12).east(NewTownScan.NEAR));
        assert FoundingKelp.distant(bin, bin.west(NewTownScan.NEAR).south());
        assert FoundingKelp.distant(bin, new BlockPos(67, 58, 190));
        var offshore = new net.minecraft.world.phys.Vec3(45.5, 62, 192.5);
        var stroke = FoundingKelp.heading(offshore, bin);
        assert stroke.x > 0 && stroke.z < 0 && stroke.y == 0 && Math.abs(stroke.length() - 1) < 1e-8;
        assert FoundingKelp.heading(offshore, new BlockPos(39, 57, 195)).x < 0;
        assert FoundingKelp.heading(offshore, new BlockPos(46, 57, 193)).lengthSqr() == 0;
        assert FoundingKelp.heading(offshore, new BlockPos(45, 57, 192)).lengthSqr() == 0;
        int[] distant = {12, 12, 12, 12, 12, 10, 6, 0, 0};
        for (int stage = 0; stage < distant.length; stage++) {
            assert FoundingKelp.tripLimit(stage, false) == FoundingKelp.limit(stage);
            assert FoundingKelp.tripLimit(stage, true) == distant[stage];
            assert FoundingKelp.tripLimit(stage, true) <= FoundingKelp.BATCH;
        }
        var cut = new BlockPos(5, 61, -4);
        var tips = new LinkedHashMap<BlockPos, BlockPos>();
        tips.put(cut.north(8), cut.north(8));
        assert FoundingKelp.nearby(cut, tips::get) == null;
        tips.put(cut.east(7), cut.east(7));
        assert FoundingKelp.nearby(cut, tips::get).equals(cut.east(7));
        tips.put(cut.south(), cut.south().below(4));
        tips.put(cut.west(3), cut.west(3));
        assert FoundingKelp.nearby(cut, tips::get).equals(cut.west(3));
        tips.put(cut, cut.below());
        assert FoundingKelp.nearby(cut, tips::get).equals(cut.below());
        var bag = new net.minecraft.nbt.CompoundTag();
        assert FoundingKelp.held(bag, "hall", 8) == 0;
        FoundingKelp.mark(bag, "hall", 3);
        assert FoundingKelp.held(bag, "other", 8) == 0;
        var copy = bag.copy();
        assert FoundingKelp.held(copy, "hall", 5) == 3;
        assert FoundingKelp.held(copy, "hall", 2) == 2;
        FoundingKelp.mark(copy, "hall", 1);
        assert FoundingKelp.held(copy, "hall", 0) == 0;
        FoundingKelp.mark(copy, "hall", 0);
        assert copy.isEmpty() && FoundingKelp.held(copy, "hall", 5) == 0;
        var crew = Fixture.founded();
        var spare = crew.builder("zhou");
        var chest = new FakeDepot(1, 64, 0);
        spare.give(FoundingKelp.ITEM, 2);
        NewTownBrain.waitForHandoff(spare, chest, "wait");
        assert spare.x() == 11 && spare.activity.equals("wait");
        spare.inWater = true;
        NewTownBrain.waitForHandoff(spare, chest, "wait");
        assert spare.x() == chest.x() && spare.z() == chest.z() && crew.moves == 1;
        assert spare.count(FoundingKelp.ITEM) == 2 && chest.deposited == 0;
        spare.depotReach = true;
        NewTownBrain.waitForHandoff(spare, chest, "wait");
        assert spare.activity.equals("wait") && crew.moves == 1;
    }

    private static void wildPatchKeepsNeighbours() {
        var root = new BlockPos(31, 64, -16);
        var intact = new HashSet<>(List.of(root, root.east(), root.north(), root.west(5), root.south().above(3)));
        assert !NewTownLive.mayThinPatch(root, intact::contains);
        intact.add(root.west(4).below(2));
        assert NewTownLive.mayThinPatch(root, intact::contains);
        intact.remove(root.north());
        assert !NewTownLive.mayThinPatch(root, intact::contains);
        intact.add(root.south());
        intact.remove(root);
        assert !NewTownLive.mayThinPatch(root, intact::contains);
    }

    private static void foundingBreadCostsWholeWheat() {
        Fixture kit = Fixture.founded();
        var worker = kit.builder("su");
        String wheat = com.civitas.town.BakeryProduction.WHEAT;
        String bread = com.civitas.town.BakeryProduction.BREAD;
        var bill = Map.of(wheat, com.civitas.town.BakeryProduction.WHEAT_PER_BREAD);
        worker.give(wheat, 2);
        assert !NewTownBrain.craftBatch(kit.session, worker, bill, bread, 1);
        assert worker.count(wheat) == 2 && worker.count(bread) == 0;
        worker.give(wheat, 1);
        assert NewTownBrain.craftBatch(kit.session, worker, bill, bread, 1);
        assert worker.count(wheat) == 0 && worker.count(bread) == 1;
        assert !NewTownBrain.craftBatch(kit.session, worker, bill, bread, 1);
        assert NewTownBrain.consumeForSite(kit.session, worker, bread, 1, () -> true);
        assert !NewTownBrain.consumeForSite(kit.session, worker, bread, 1, () -> true);
        assert worker.count(bread) == 0 && kit.session.service().backpack(worker.id()).quantity(bread) == 0;
        assert kit.session.service().backpack(worker.id()).quantity(wheat) == 0;
    }

    private static void batchesCraftAndHandOff() {
        BatchGrove grove = new BatchGrove(1, 64, 0);
        Fixture world = new Fixture();
        world.people.add(world.body("lin", "builder", 30, 64, 0));
        world.people.add(world.body("zhou", "hauler", 1, 64, 0));
        SiteStub site = new SiteStub();
        for (int tick = 0; tick < 6 && world.builder("lin").count("minecraft:oak_planks") == 0; tick++) {
            NewTownBrain.tick(true, world.people, List.of(site), grove,
                    world.owners, world.ledger, world.session, "dev");
        }
        assert grove.chopped == 3 : "chopped=" + grove.chopped;
        assert world.builder("lin").count("minecraft:oak_planks") == 12;
        assert world.builder("zhou").count("minecraft:oak_log") == 0;
        assert world.builder("zhou").count("minecraft:oak_planks") == 0;
        assert "拿到一批材料".equals(world.builder("lin").activity)
                || world.builder("lin").count("minecraft:oak_planks") == 12;
    }

    private static void crewBoardExclusivityDependenciesAndRequests() {
        List<NewTownCrew.StepView> steps = List.of(
                new NewTownCrew.StepView(0, 0, 0, 0, true),
                new NewTownCrew.StepView(1, 1, 0, 0, false),
                new NewTownCrew.StepView(2, 2, 0, 0, false),
                new NewTownCrew.StepView(3, 1, 1, 0, false));
        assert NewTownCrew.availableSteps(steps, 1, Set.of(), 2).equals(List.of(1, 2))
                : "two horizontal current-layer steps must be available";
        assert !NewTownCrew.supportReady(steps, 3)
                : "an upper step must wait for its lower unbuilt column support";
        assert NewTownCrew.availableSteps(steps, 1, Set.of(1), 2).equals(List.of(2))
                : "a claimed step must be excluded from another worker's candidates";

        NewTownCrew.Board board = new NewTownCrew.Board("site-1");
        NewTownCrew.Claim first = board.claim("lin", 1, "minecraft:oak_planks", 10, 1, 0, 100L, 50L);
        assert first != null;
        assert board.claim("su", 1, "minecraft:oak_planks", 10, 1, 0, 100L, 50L) == null
                : "the same step must be exclusive";
        assert board.claim("lin", 2, "minecraft:oak_planks", 11, 1, 0, 100L, 50L) == null
                : "one worker may hold only one claim";
        assert board.claim("su", 2, "minecraft:oak_planks", 11, 1, 0, 100L, 50L) != null;

        board.request("lin", "minecraft:oak_planks", 1, 105L);
        board.request("su", "minecraft:oak_planks", 1, 105L);
        assert board.demand("minecraft:oak_planks") == 2;
        board.touch("lin", 11, 1, 0, 120L, 50L);
        assert board.expire(Set.of("lin", "su"), 151L) == 1
                : "a stationary unreachable claim must expire after its lease";
        assert board.claimOf("lin") != null && board.claimOf("su") == null;
        assert board.demand("minecraft:oak_planks") == 1
                : "releasing an expired worker must clear its supply request";
        assert board.claim("su", 2, "minecraft:oak_planks", 11, 1, 0, 152L, 50L) != null
                : "a freed claim must be claimable again";
        assert board.expire(Set.of("su"), 198L) == 1
                : "an exited owner must release its claim";
        assert board.claimOf("lin") == null && board.claimOf("su") != null;
        assert board.release("su", "exit", 199L) != null;
        assert board.claim("zhou", 2, "minecraft:oak_planks", 11, 1, 0, 203L, 50L) != null;
        board.request("zhou", "minecraft:oak_planks", 2, 204L);
        assert board.demand("minecraft:oak_planks") == 2;
        assert board.complete("zhou", "placed", 210L) != null;
        assert board.activeClaims() == 0 && board.demand("minecraft:oak_planks") == 0;
        assert board.events().stream().anyMatch(event -> event.action().equals("claimed"));
        assert board.events().stream().anyMatch(event -> event.action().equals("requested"));
        assert board.events().stream().anyMatch(event -> event.action().equals("released"));
        assert board.events().stream().anyMatch(event -> event.action().equals("placed"));
    }

    private static void multiSiteLogisticsBoardIsFairAndRecoverable() {
        String item = "minecraft:spruce_log";
        List<NewTownLogistics.Need> needs = List.of(
                new NewTownLogistics.Need("site-a", item, 1),
                new NewTownLogistics.Need("site-b", item, 1));
        Map<String, Integer> stock = new LinkedHashMap<>();
        stock.put(item, 1);

        NewTownLogistics.Board board = new NewTownLogistics.Board("town-1");
        NewTownLogistics.Need first = board.choose(needs, stock, 1);
        assert first != null && first.siteId().equals("site-a")
                : "deterministic round-robin must start with the first site";
        board.pickedUp("hauler", first.siteId(), first.itemId(), 1, 10L, 1, 64, 1, "test-pickup");
        stock.put(item, 0);
        assert board.choose(needs, stock, 1) == null
                : "an empty warehouse must not select or reserve a second delivery";
        assert board.route("hauler").siteId().equals("site-a")
                : "the in-transit route must stay attached to the pickup site";
        board.delivered("hauler", "site-a", item, 1, 20L, 2, 64, 2, "test-delivery");
        assert board.route("hauler") == null && board.activeRoutes().isEmpty();

        stock.put(item, 1);
        NewTownLogistics.Need second = board.choose(needs, stock, 1);
        assert second != null && second.siteId().equals("site-b")
                : "after site A is served, the same scarce item must rotate to site B";
        board.pickedUp("hauler", second.siteId(), item, 1, 21L, 1, 64, 1, "test-pickup");
        board.delivered("hauler", "site-b", item, 1, 22L, 3, 64, 3, "test-delivery");
        stock.put(item, 1);
        NewTownLogistics.Need cycled = board.choose(needs, stock, 1);
        assert cycled != null && cycled.siteId().equals("site-a")
                : "round-robin must return to site A after site B";

        NewTownLogistics.Board restarted = new NewTownLogistics.Board("town-1");
        NewTownLogistics.Route recovered = restarted.recoverRoute("hauler", item, needs);
        assert recovered != null && recovered.siteId().equals("site-a")
                : "a real carried item must reattach to a matching site after restart";
        restarted.delivered("hauler", recovered.siteId(), item, 1, 30L, 0, 0, 0, "recovered");
        stock.put(item, 1);
        NewTownLogistics.Need afterRecovery = restarted.choose(needs, stock, 1);
        assert afterRecovery != null && afterRecovery.siteId().equals("site-b")
                : "a recovered delivery must advance fairness without duplicating the site A route";
        assert restarted.recoverRoute("hauler", "minecraft:oak_log", needs) == null
                : "an unrelated or no-longer-needed carried item must not be assigned";
        NewTownLogistics.Board starvation = new NewTownLogistics.Board("town-2");
        List<NewTownLogistics.Need> different = List.of(
                new NewTownLogistics.Need("site-a", "minecraft:oak_log", 1),
                new NewTownLogistics.Need("site-b", "minecraft:spruce_log", 1));
        NewTownLogistics.Need onlyStocked = starvation.choose(different,
                Map.of("minecraft:spruce_log", 1), 1);
        assert onlyStocked != null && onlyStocked.siteId().equals("site-b")
                : "a starved site with no matching stock must not block the other site";
        assert starvation.choose(different, Map.of(), 1) == null
                : "no stocked site means no haul selection";
        NewTownLogistics.Board blocked = new NewTownLogistics.Board("town-3");
        blocked.pickedUp("hauler", "site-a", "minecraft:spruce_log", 1, 100L, 0, 64, 0, "blocked-route");
        assert !blocked.routeBlocked("hauler", "site-a", "minecraft:spruce_log", 100L, 1, 64, 1, 5L)
                : "blocked route must allow a short grace before returning stock";
        assert blocked.routeBlocked("hauler", "site-a", "minecraft:spruce_log", 105L, 1, 64, 1, 5L)
                : "blocked route must expire after its grace and permit return to warehouse";
        assert blocked.route("hauler") != null;
        blocked.returned("hauler", "site-a", "minecraft:spruce_log", 1, 106L, 0, 64, 0, "warehouse");
        assert blocked.route("hauler") == null
                : "returning the real carried item must clear the blocked route";
        assert blocked.events().stream().anyMatch(e -> e.action().equals("delivery-blocked"));
        assert blocked.events().stream().anyMatch(e -> e.action().equals("returned"));
        assert board.events().stream().anyMatch(e -> e.action().equals("picked-up"));
        assert board.events().stream().anyMatch(e -> e.action().equals("delivered"));
    }

    private static void playerLockExpires() {
        TargetKeyLockTable locks = new TargetKeyLockTable();
        TargetKey cell = new TargetKey("minecraft:overworld", 1, 64, 1);
        assert locks.tryPlayerTakeover(cell, "player", 1_000L);
        assert locks.count(TargetKeyLockTable.Kind.PLAYER) == 1;
        assert locks.releaseExpired(1_599L, TargetKeyLockTable.PLAYER_LEASE_TICKS) == 0;
        assert locks.count(TargetKeyLockTable.Kind.PLAYER) == 1;
        assert locks.releaseExpired(1_600L, TargetKeyLockTable.PLAYER_LEASE_TICKS) == 1;
        assert locks.count(TargetKeyLockTable.Kind.PLAYER) == 0;
        assert locks.tryPlayerTakeover(cell, "player", 2_000L);
        assert locks.release(cell);
        assert locks.count(TargetKeyLockTable.Kind.PLAYER) == 0;
        assert TargetKeyLockTable.PLAYER_LEASE_TICKS == 600L;
    }

    private static long pack(int x, int y, int z) {
        return (((long) x) << 42) ^ (((long) y) << 21) ^ (z & 0x1FFFFFL);
    }

    private static final class MapProbe implements NewTownScan.Probe {
        final Set<Long> wood = new HashSet<>();
        final Set<Long> unloaded = new HashSet<>();

        @Override
        public boolean loaded(int x, int y, int z) {
            return !unloaded.contains(pack(x, y, z));
        }

        @Override
        public boolean wood(int x, int y, int z) {
            return wood.contains(pack(x, y, z));
        }

        @Override
        public boolean rock(int x, int y, int z) {
            return false;
        }
    }

    private static class PrepSite extends SiteStub {
        boolean dug;
        boolean filled;
        boolean filledWithDirt;

        @Override
        public boolean needsLeveling() {
            return !filled;
        }

        @Override
        public NewTownBrain.Pos clutter() {
            return dug ? null : new NewTownBrain.Pos(2, 64, 0);
        }

        @Override
        public String clutterDrop() {
            return NewTownBrain.DIRT;
        }

        @Override
        public boolean digClutter() {
            dug = true;
            return true;
        }

        @Override
        public NewTownBrain.Pos hole() {
            return !dug || filled ? null : new NewTownBrain.Pos(2, 63, 0);
        }

        @Override
        public boolean fillHole(String itemId) {
            filled = true;
            filledWithDirt = NewTownBrain.DIRT.equals(itemId);
            return true;
        }
    }

    private static class BlockedSite extends SiteStub {
        boolean dug;
        boolean locked;

        @Override
        public boolean obstructed() {
            return !dug;
        }

        @Override
        public boolean cellLocked() {
            return locked;
        }

        @Override
        public String obstructionDrop() {
            return NewTownBrain.COBBLE;
        }

        @Override
        public boolean digObstruction() {
            if (locked) {
                return false;
            }
            dug = true;
            return true;
        }

        @Override
        public boolean complete() {
            if (!dug) {
                return false;
            }
            placed = true;
            placements++;
            return true;
        }
    }

    private static class BatchGrove implements NewTownBrain.Grove {
        final int x;
        final int y;
        final int z;
        int left = 3;
        int chopped;

        BatchGrove(int x, int y, int z) {
            this.x = x;
            this.y = y;
            this.z = z;
        }

        @Override
        public NewTownBrain.Pos nearestWood(int px, int py, int pz) {
            return left > 0 ? new NewTownBrain.Pos(x, y, z) : null;
        }

        @Override
        public boolean chopWood(NewTownBrain.Pos pos) {
            if (left <= 0) {
                return false;
            }
            left--;
            chopped++;
            return true;
        }

        @Override
        public NewTownBrain.Pos nearestRock(int x, int y, int z) {
            return null;
        }

    }

    private static class SiteStub implements NewTownBrain.Site {
        boolean placed;
        int placements;

        @Override
        public String id() {
            return "town-hall";
        }

        @Override
        public String itemId() {
            return "minecraft:oak_planks";
        }

        @Override
        public int x() {
            return 0;
        }

        @Override
        public int y() {
            return 64;
        }

        @Override
        public int z() {
            return 0;
        }

        @Override
        public boolean alreadyBuilt() {
            return placed;
        }

        @Override
        public boolean complete() {
            if (!placed) {
                placed = true;
                placements++;
            }
            return true;
        }
    }

    private static void decorativeStoneYardRotatesWithTheHut() {
        // The first pair was the only apparent loose stone in the failed flat-world market.
        int[][] columns = {{-28, 4, -28, 5}, {-40, -6, -39, -6},
                {-50, 4, -50, 3}, {-40, 16, -41, 16}};
        for (int facing = 0; facing < 4; facing++) {
            int[] footprint = facing % 2 == 0 ? new int[]{19, 16} : new int[]{16, 19};
            for (int w = 0; w < 2; w++) {
                var expected = new BlockPos(columns[facing][2 * w], -60, columns[facing][2 * w + 1]);
                assert expected.equals(TownStructures.stoneYardColumn(-48, -60, -4, facing, footprint, w));
            }
        }
    }

    private static void shopBuilderClearsHallPerimeter() {
        // Actual stalled bakery: builder with eight cobblestone at (3,-60,15).
        var turn = NewTownLive.hallFrontTurn(new BlockPos(-3, -61, 16), net.minecraft.core.Direction.SOUTH,
                -15, -6, new int[]{25, 21}, new BlockPos(3, -60, 15), new BlockPos(51, -61, 1));
        assert new BlockPos(12, -60, 16).equals(turn);
        for (var out : net.minecraft.core.Direction.Plane.HORIZONTAL) {
            var side = out.getClockWise();
            var front = BlockPos.ZERO.relative(out, 6);
            var edge = front.relative(out.getOpposite()).relative(side, 2);
            var goal = BlockPos.ZERO.relative(side, 16);
            int[] size = {9, 9};
            assert NewTownLive.hallFrontTurn(front, out, -4, -4, size, edge, goal)
                    .equals(front.relative(side, 7));
            var yardEdge = edge.relative(out.getOpposite());
            assert NewTownLive.hallFrontTurn(front, out, -4, -4, size, yardEdge, goal)
                    .equals(front.relative(side, 7));
            assert NewTownLive.hallFrontTurn(front, out, -4, -4, size, yardEdge,
                    BlockPos.ZERO.relative(side.getOpposite(), 16)).equals(front.relative(side.getOpposite(), 7));
            assert NewTownLive.hallFrontTurn(front, out, -4, -4, size, edge, goal.relative(out, 8)) == null;
            assert NewTownLive.hallFrontTurn(front, out, -4, -4, size, front.relative(side, 7), goal) == null;
            assert NewTownLive.hallFrontTurn(front, out, -4, -4, size, BlockPos.ZERO, goal) == null;
        }
    }

    private static void builderKeepsShopBatchOnReload() {
        Fixture world = Fixture.founded();
        var lead = world.builder("lin");
        var returning = world.builder("su");
        var hauler = world.builder("zhou");
        String boards = world.site.itemId();
        List<NewTownBrain.Body> loaded = List.of(hauler, lead, returning);
        hauler.give(boards, 2);
        assert NewTownLive.preferEquippedBuilder(loaded, boards) == loaded;
        returning.give(boards, 2);
        assert NewTownLive.preferEquippedBuilder(loaded, NewTownBrain.COBBLE) == loaded;
        var crew = NewTownLive.preferEquippedBuilder(loaded, boards);
        assert crew.equals(List.of(hauler, returning, lead));
        assert loaded.equals(List.of(hauler, lead, returning));
        assert NewTownLive.preferEquippedBuilder(crew, boards) == crew;
        lead.give(boards, 1);
        assert NewTownLive.preferEquippedBuilder(loaded, boards) == loaded;
        assert lead.count(boards) == 1 && returning.count(boards) == 2 && hauler.count(boards) == 2;
        assert lead.take(boards, 1) && hauler.take(boards, 2);
        world.grove.standing = false; // The approved shop has no other lumber source.
        for (int i = 0; !world.site.placed && i < 5; i++) {
            NewTownBrain.tick(true, NewTownLive.preferEquippedBuilder(loaded, boards), List.of(world.site),
                    world.grove, world.owners, world.ledger, world.session, "dev");
        }
        assert world.site.placements == 1 && returning.count(boards) == 1;
        assert lead.count(boards) == 0 && hauler.count(boards) == 0;
    }

    private static final class Fixture {
        final List<NewTownBrain.Body> people = new ArrayList<>();
        final FakeSite site = new FakeSite();
        final FakeGrove grove = new FakeGrove();
        final OwnerRegistry owners = new OwnerRegistry();
        final McNeedLedger ledger = new McNeedLedger();
        final McSettleSession session = new McSettleSession();
        int moves;

        static Fixture founded() {
            Fixture world = new Fixture();
            world.people.add(world.body("lin", "builder", 0, 64, 0));
            world.people.add(world.body("su", "builder", 1, 64, 0));
            world.people.add(world.body("zhou", "hauler", 11, 64, 10));
            return world;
        }

        static Fixture oneBuilder(NewTownBrain.Site ignored) {
            Fixture world = new Fixture();
            world.people.add(world.body("lin", "builder", 2, 64, 0));
            return world;
        }

        FakeBody builder(String id) {
            for (NewTownBrain.Body body : people) {
                if (body.id().equals(id)) {
                    return (FakeBody) body;
                }
            }
            throw new IllegalStateException(id);
        }

        FakeBody body(String id, String job, int x, int y, int z) {
            return new FakeBody(id, job, x, y, z);
        }

        final class FakeBody implements NewTownBrain.Body {
            final String id;
            final String job;
            int x;
            int y;
            int z;
            String activity = "旧状态";
            final Map<String, Integer> bag = new LinkedHashMap<>();
            boolean depotReach;
            boolean inWater;
            @Override public boolean inWater() { return inWater; }
            boolean siteCompost;
            @Override public boolean hasSiteCompost(String site) { return siteCompost; }
            boolean compostShort;
            @Override public boolean shortOfCompost() { return compostShort; }
            int planted;
            int seedSpace = 64, saplingSpace = 64, lanternSpace = 64;
            @Override public int roomFor(String itemId) {
                int room = NewTownBrain.Body.super.roomFor(itemId);
                if (NewTownBrain.LANTERN.equals(itemId)) return Math.min(lanternSpace, room);
                if (NewTownBrain.SAPLING.equals(itemId)) return Math.min(saplingSpace, room);
                return NewTownBrain.WHEAT_SEEDS.equals(itemId) ? Math.min(seedSpace, room) : room;
            }
            @Override public int liveCrops(String site) { return planted; }
            boolean seeking;
            @Override public boolean seekingSpruce() { return seeking; }

            FakeBody(String id, String job, int x, int y, int z) {
                this.id = id;
                this.job = job;
                this.x = x;
                this.y = y;
                this.z = z;
            }

            @Override
            public String id() {
                return id;
            }

            @Override
            public String job() {
                return job;
            }

            @Override
            public int x() {
                return x;
            }

            @Override
            public int y() {
                return y;
            }

            @Override
            public int z() {
                return z;
            }

            @Override
            public int count(String itemId) {
                return bag.getOrDefault(itemId, 0);
            }

            @Override
            public void give(String itemId, int count) {
                bag.merge(itemId, count, Integer::sum);
            }

            @Override
            public boolean take(String itemId, int count) {
                int have = count(itemId);
                if (have < count) {
                    return false;
                }
                int left = have - count;
                if (left == 0) {
                    bag.remove(itemId);
                } else {
                    bag.put(itemId, left);
                }
                return true;
            }

            @Override
            public boolean atDepot(NewTownBrain.Depot depot) {
                return depotReach;
            }

            @Override
            public void moveTo(int tx, int ty, int tz) {
                moves++;
                x = tx;
                y = ty;
                z = tz;
            }

            @Override
            public void activity(String text) {
                activity = text;
            }
        }
    }

    private static final class FakeSite implements NewTownBrain.Site {
        boolean placed;
        int placements;

        @Override
        public String id() {
            return "town-hall";
        }

        @Override
        public String itemId() {
            return "minecraft:oak_planks";
        }

        @Override
        public int x() {
            return 20;
        }

        @Override
        public int y() {
            return 64;
        }

        @Override
        public int z() {
            return 10;
        }

        @Override
        public boolean alreadyBuilt() {
            return placed;
        }

        @Override
        public boolean complete() {
            if (!placed) {
                placed = true;
                placements++;
            }
            return true;
        }
    }

    private static class FakeGrove implements NewTownBrain.Grove {
        boolean standing = true;

        @Override
        public NewTownBrain.Pos nearestWood(int x, int y, int z) {
            return standing ? new NewTownBrain.Pos(12, 64, 10) : null;
        }

        @Override
        public boolean chopWood(NewTownBrain.Pos pos) {
            if (!standing || pos == null) {
                return false;
            }
            standing = false;
            return true;
        }

        @Override
        public NewTownBrain.Pos nearestRock(int x, int y, int z) {
            return null;
        }

    }
}
