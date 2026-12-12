package com.civitas.entity;

import com.civitas.Civitas;
import com.civitas.city.ConstructionManager;
import com.civitas.data.BuildingType;
import com.civitas.data.CivitasData;
import com.civitas.data.JobType;
import com.civitas.town.BuildingInstance;
import com.civitas.town.BuildingStatus;
import com.civitas.town.SitePlots;
import com.civitas.town.FetchPlanner;
import com.civitas.town.SupplyBoard;
import com.civitas.town.SupplyRequest;
import com.civitas.town.Town;
import com.civitas.town.TownManager;
import com.civitas.town.TownStorage;
import com.civitas.town.TownStructures;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.item.AxeItem;
import net.minecraft.world.item.HoeItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.PickaxeItem;
import net.minecraft.world.item.ShovelItem;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Utility AI. Every material, cargo item and tool is a real ItemStack; the
 * builder walks to each individual block and places it while holding the item.
 */
public final class CitizenGoal extends Goal {
    private enum State {
        IDLE,
        MOVING_EAT,
        EATING,
        MOVING_SLEEP,
        SLEEPING,
        MOVING_WORK,
        WORKING,
        MOVING_HAUL_PICKUP,
        MOVING_HAUL_DROP,
        MOVING_WANDER,
        WANDERING,
        STUCK,
        MOVING_MATERIALS,
        MOVING_CRAFT,
        MOVING_BUILD_STEP,
        MOVING_BUILD_FETCH,
        MOVING_GATHER,
        MOVING_BLOCK,
        MOVING_DEPOSIT,
        MOVING_MERCHANT_PICKUP,
        MOVING_MERCHANT_DROP,
        MOVING_MERCHANT_BANK,
        MOVING_SCOUT,
        MOVING_PICKUP,
        GATHERING
    }

    private enum BlockAction {
        MINE,
        LUMBER,
        PLACE_CHEST,
        PLACE_TABLE,
        PLACE_FURNACE
    }

    private final CitizenEntity citizen;
    private final Random random = new Random();
    private State state = State.IDLE;
    private BlockPos target;
    private BlockPos targetBlock;
    private BlockPos sleepBed;
    private BuildingInstance targetBuilding;
    private TownStructures.BuildTarget buildTarget;
    private BlockAction blockAction;
    private CitizenTools.Recipe craftRecipe;
    private BlockPos craftingTable;
    private String pendingBuildItem;
    private final FetchPlanner fetchPlanner = new FetchPlanner();
    private TownStorage.ContainerSlot fetchSource;
    private boolean eatFromMarket;
    private String eatItem;
    /** 去工地箱拿口粮（市场/仓库都还没有时，在建工地的箱子里如果有吃的就先用）。 */
    private boolean eatFromSite;
    private BuildingInstance eatSite;
    private int actionTicks;
    private int decisionCooldown;
    /** Last build/decision outcome, surfaced by the DevBridge diagnostics. */
    private String debugLast = "-";
    private int travelTicks;
    private final TravelProgress progress = new TravelProgress();
    private int workCooldown;
    private int tripCount;
    private boolean triedSidestep;
    private Vec3 lastPosition = Vec3.ZERO;
    /** Best (smallest) distance to the current travel target, and when it was last improved. */
    private double bestDistance = Double.MAX_VALUE;
    private int bestDistanceTick;
    /** Active supply-board request this citizen is couriering or producing. */
    private java.util.UUID supplyRequestId;
    /** Haul drop goes to specialist workplace instead of warehouse. */
    private boolean supplyDeliverToWorkplace;
    /** Haul drop goes to the construction site chest. */
    private boolean deliverToSite;
    /** Prevents tool-forage from calling ensureTool again. */
    private boolean resolvingTool;
    private int breakProgress;
    private boolean breakForPlace;
    /**
     * True while this worker is only walking up to a blocked build cell to dig it open.
     * Clearing needs no material, so it must not require holding a construction lease:
     * gating it behind {@link ConstructionManager#ownsTarget} made the "dig the door hole
     * open" fallback abort before the first swing, which is how sealed workers looped
     * between "通道被堵" and {@code IDLE}.
     */
    private boolean clearingBlock;
    /** Drop currently being walked to, and a recently unreachable drop we stop chasing. */
    private java.util.UUID pickupDropId;
    private java.util.UUID failedDropId;
    private long failedDropUntil;
    private int scaffoldCount;
    private int scoutTries;
    private String scoutItem;
    private int searchRadius = 12;
    private int searchCursor;
    private int approachFails;
    /** 连续为同一个目标清了多少次挡路树叶；过多说明目标根本砍不到，直接放弃。 */
    private int leafClears;
    private BlockPos keptGather;
    private final java.util.Map<Long, Long> gatherBan = new java.util.HashMap<>();
    /** Stands the navigator claimed to reach but did not: skipped for a while. */
    private final java.util.Map<Long, Long> standBan = new java.util.HashMap<>();
    private BlockPos approachBlockPos;
    /** How many ticks we have tried to reach the current place target; after too many, re-anchor beside us. */
    private int reachAttempts;

    public CitizenGoal(CitizenEntity citizen) {
        this.citizen = citizen;
        this.setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
    }

    @Override
    public boolean canUse() {
        return !citizen.level().isClientSide;
    }

    @Override
    public boolean canContinueToUse() {
        return !citizen.level().isClientSide;
    }

    @Override
    public boolean isInterruptable() {
        return false;
    }

    @Override
    public void start() {
        state = State.IDLE;
        decisionCooldown = 20;
        workCooldown = 0;
        travelTicks = 0;
        progress.reset();
        lastPosition = citizen.position();
    }

    @Override
    public void stop() {
        fetchSource = null;
        citizen.getNavigation().stop();
    }

    @Override
    public void tick() {
        if (!(citizen.level() instanceof ServerLevel level)) {
            return;
        }
        Town town = citizen.town();
        if (town == null) {
            citizen.getNavigation().stop();
            return;
        }
        citizen.setNoActionTime(0);
        openBlockingDoors(level);
        closeDistantDoors(level);
        maintainNeeds();

        if (state == State.SLEEPING) {
            sleeping(level, town);
            return;
        }
        if (state == State.EATING) {
            if ((actionTicks = burn(actionTicks)) <= 0) {
                state = State.IDLE;
                decisionCooldown = 30;
            }
            return;
        }
        if (state == State.STUCK) {
            if ((actionTicks = burn(actionTicks)) <= 0) {
                state = State.IDLE;
                decisionCooldown = 20;
                citizen.setActivity("重新尝试");
            }
            return;
        }
        if (state == State.WANDERING) {
            if ((actionTicks = burn(actionTicks)) <= 0) {
                state = State.IDLE;
                decisionCooldown = 40;
            }
            return;
        }
        if (state == State.GATHERING) {
            tickBreak(level, town);
            return;
        }
        if (state == State.WORKING) {
            work(level, town);
            return;
        }
        if (state == State.MOVING_SCOUT && citizen.tickCount % 10 == 0 && scanOutward(level, town)) {
            return;
        }
        if (isMoving()) {
            tickTravel(level, town);
            return;
        }

        if ((decisionCooldown = burn(decisionCooldown)) > 0) {
            return;
        }
        chooseNext(level, town);
    }

    private void maintainNeeds() {
        if (citizen.tickCount % 200 == 0) {
            citizen.setHunger(citizen.hunger() - 1);
            if (!isNight(citizen.level().getDayTime())) {
                citizen.setEnergy(citizen.energy() - 1);
            }
        }
    }

    private boolean isMoving() {
        return switch (state) {
            case MOVING_EAT, MOVING_SLEEP, MOVING_WORK, MOVING_HAUL_PICKUP, MOVING_HAUL_DROP,
                    MOVING_WANDER, MOVING_MATERIALS, MOVING_CRAFT, MOVING_BUILD_STEP,
                    MOVING_BUILD_FETCH, MOVING_GATHER, MOVING_BLOCK, MOVING_DEPOSIT,
                    MOVING_MERCHANT_PICKUP, MOVING_MERCHANT_DROP, MOVING_MERCHANT_BANK,
                    MOVING_SCOUT, MOVING_PICKUP -> true;
            default -> false;
        };
    }

    private boolean isNight(long dayTime) {
        long t = dayTime % 24000L;
        return t >= 13000L && t <= 23000L;
    }

    private void chooseNext(ServerLevel level, Town town) {
        if (seekDrop(level)) {
            return;
        }
        if (escapeHole(level)) {
            return;
        }
        if (citizen.hunger() < 45) {
            if (tryEat(level, town)) {
                return;
            }
        }
        if (citizen.hunger() < 70 && random.nextInt(4) == 0) {
            if (shopFoodAtMarket(level, town)) {
                return;
            }
        }

        if (level.isRainingAt(citizen.blockPosition()) && citizen.energy() < 70) {
            BuildingInstance cover = citizen.homeId() == null ? null : town.findBuilding(citizen.homeId());
            if (cover == null || cover.status != BuildingStatus.COMPLETE) {
                cover = town.townHall();
            }
            if (cover != null) {
                if (citizen.blockPosition().closerThan(cover.corePos(), 5.0D)) {
                    citizen.getNavigation().stop();
                    state = State.IDLE;
                    decisionCooldown = 100;
                    citizen.setActivity("在屋内躲雨");
                    return;
                }
                if (startTravel(level, cover.corePos(), State.MOVING_WANDER)) {
                    citizen.setActivity("进屋躲雨");
                    return;
                }
            }
        }

        if (isNight(level.getDayTime()) || citizen.energy() < 18) {
            BuildingInstance home = citizen.homeId() == null ? null : town.findBuilding(citizen.homeId());
            if (home == null || home.status != BuildingStatus.COMPLETE) {
                home = town.townHall();
            }
            sleepBed = home == null ? null : TownStructures.findFreeBed(level, home);
            BlockPos sleepTarget = sleepBed != null ? sleepBed : (home == null ? null : home.corePos());
            if (sleepTarget != null && startTravel(level, sleepTarget, State.MOVING_SLEEP)) {
                citizen.setActivity(sleepBed != null ? "回家上床睡觉" : "回家休息");
                return;
            }
            sleepBed = null;
            releaseClaims(town);
            state = State.SLEEPING;
            actionTicks = 100;
            citizen.setActivity("无床可睡，就地休息");
            return;
        }

        if (bootstrapSite(level, town)) {
            return;
        }

        JobType job = CivitasData.jobOrNull(citizen.jobId());
        if (job != null) {
            switch (job.action()) {
                case FARM -> {
                    if (!ensureTool(level, town, CitizenTools.Kind.HOE)) {
                        return;
                    }
                    BuildingInstance farm = pickWorkBuilding(town, citizen.jobId());
                    if (farm != null && startTravel(level, farm.corePos(), State.MOVING_WORK)) {
                        targetBuilding = farm;
                        citizen.setActivity("前往农田");
                        return;
                    }
                }
                case BUILD -> {
                    if (chooseBuildStep(level, town)) {
                        return;
                    }
                }
                case HAUL -> {
                    if (chooseHaul(level, town)) {
                        return;
                    }
                }
                case MINE -> {
                    if (!ensureTool(level, town, CitizenTools.Kind.PICKAXE)) {
                        return;
                    }
                    if (chooseMining(level, town)) {
                        return;
                    }
                }
                case LUMBER -> {
                    if (!ensureTool(level, town, CitizenTools.Kind.AXE)) {
                        return;
                    }
                    if (chooseLumber(level, town)) {
                        return;
                    }
                }
                case MERCHANT -> {
                    if (chooseMerchant(level, town)) {
                        return;
                    }
                }
                case SMELT -> {
                    if (chooseSmelt(level, town)) {
                        return;
                    }
                }
            }
        }

        if (assignSiteWork(level, town)) {
            return;
        }
        // No build work this decision: drop any stale step claim before wandering.
        // Otherwise the other builder cannot claim the (blocked) open step and the
        // whole building idles behind a builder who is sightseeing across town.
        releaseClaims(town);
        if (startWander(level, town)) {
            return;
        }
        citizen.setActivity("在城镇内闲逛");
        decisionCooldown = 60;
    }

    // ------------------------------------------------------------------
    // Food: real inventory items and real market/warehouse stock
    // ------------------------------------------------------------------


    private boolean shopFoodAtMarket(ServerLevel level, Town town) {
        BuildingInstance market = town.market();
        if (market == null || market.status != BuildingStatus.COMPLETE) {
            return false;
        }
        String food = findAffordableMarketFood(level, town);
        if (food == null) {
            return false;
        }
        if (citizen.countItem(food) >= 3) {
            return false;
        }
        if (startTravel(level, market.corePos(), State.MOVING_EAT)) {
            eatFromMarket = true;
            eatItem = food;
            citizen.setActivity("去市场采购食材");
            return true;
        }
        return false;
    }

    private boolean tryEat(ServerLevel level, Town town) {
        String carried = findFoodInInventory();
        if (carried != null) {
            eatFromInventory(carried);
            return true;
        }
        BuildingInstance market = town.market();
        if (market != null && market.status == BuildingStatus.COMPLETE) {
            String marketFood = findAffordableMarketFood(level, town);
            if (marketFood != null && startTravel(level, market.corePos(), State.MOVING_EAT)) {
                eatFromMarket = true;
                eatItem = marketFood;
                citizen.setActivity("去市场买食物");
                return true;
            }
        }
        if (com.civitas.town.MarketManager.funds(citizen) < 4) {
            String warehouseFood = findWarehouseFood(level, town);
            BuildingInstance warehouse = town.warehouse();
            if (warehouseFood != null && warehouse != null
                    && startTravel(level, warehouse.corePos(), State.MOVING_EAT)) {
                eatFromMarket = false;
                eatItem = warehouseFood;
                citizen.setActivity("存款不足，去仓库领取救济口粮");
                return true;
            }
        }
        // 市场和仓库都还没有时：在建工地的工地箱里如果有吃的，先拿来吃。
        for (BuildingInstance site : town.buildingList()) {
            if (!site.hasSiteChest || site.placedSteps >= site.totalSteps) {
                continue;
            }
            Container chest = TownStorage.siteContainer(level, site);
            if (chest == null) {
                continue;
            }
            for (String food : CivitasData.rules().foods()) {
                if (TownStorage.count(java.util.List.of(chest), food) <= 0) {
                    continue;
                }
                if (startTravel(level, new BlockPos(site.siteChestX, site.siteChestY, site.siteChestZ),
                        State.MOVING_EAT)) {
                    eatFromMarket = false;
                    eatFromSite = true;
                    eatSite = site;
                    eatItem = food;
                    citizen.setActivity("去工地箱拿口粮");
                    return true;
                }
            }
        }
        citizen.setActivity("饥饿：市场买不起或没货");
        citizen.adjustSatisfaction(-1);
        // Do not drain energy on top of the normal hunger decay: an empty town would otherwise
        // push every citizen into a sleep loop within a couple of minutes and stall all work.
        // Hungry citizens keep working (slower mood) until night or until the player supplies food.
        decisionCooldown = 300;
        return false;
    }

    private String findFoodInInventory() {
        for (String food : CivitasData.rules().foods()) {
            if (citizen.countItem(food) > 0) {
                return food;
            }
        }
        return null;
    }

    private String findAffordableMarketFood(ServerLevel level, Town town) {
        int money = com.civitas.town.MarketManager.funds(citizen);
        for (String food : CivitasData.rules().foods()) {
            if (com.civitas.town.MarketManager.stock(level, town, food) > 0
                    && com.civitas.town.MarketManager.price(level, town, food) <= money) {
                return food;
            }
        }
        return null;
    }

    private String findWarehouseFood(ServerLevel level, Town town) {
        List<Container> containers = TownStorage.warehouseContainers(level, town);
        for (String food : CivitasData.rules().foods()) {
            if (TownStorage.count(containers, food) > 0) {
                return food;
            }
        }
        return null;
    }

    private void eatFromInventory(String food) {
        ItemStack removed = citizen.removeItem(food, 1);
        if (removed.isEmpty()) {
            return;
        }
        citizen.setHunger(citizen.hunger() + 45);
        citizen.adjustSatisfaction(3);
        citizen.setActivity("正在用餐：" + removed.getHoverName().getString());
        state = State.EATING;
        actionTicks = 40;
    }

    private void eatAtDestination(ServerLevel level, Town town) {
        if (eatFromSite) {
            BuildingInstance site = eatSite;
            eatFromSite = false;
            eatSite = null;
            Container chest = site == null ? null : TownStorage.siteContainer(level, site);
            if (chest != null) {
                for (String candidate : CivitasData.rules().foods()) {
                    ItemStack food = TownStorage.extract(java.util.List.of(chest), candidate, 1);
                    if (!food.isEmpty()) {
                        ItemStack leftover = citizen.addItem(food);
                        if (!leftover.isEmpty()) {
                            Block.popResource(level, citizen.blockPosition(), leftover);
                        }
                        eatFromInventory(BuiltInRegistries.ITEM.getKey(food.getItem()).toString());
                        return;
                    }
                }
            }
            citizen.setActivity("工地箱里没有口粮");
            state = State.IDLE;
            decisionCooldown = 80;
            return;
        }
        if (eatFromMarket) {
            String food = eatItem;
            if (food == null || !com.civitas.town.MarketManager.citizenBuy(citizen, level, town, food, 1)) {
                eatFromMarket = false;
                food = findWarehouseFood(level, town);
            }
            if (food != null && citizen.countItem(food) > 0) {
                eatFromInventory(food);
                return;
            }
        } else {
            ItemStack food = ItemStack.EMPTY;
            for (String candidate : CivitasData.rules().foods()) {
                food = TownStorage.extract(TownStorage.warehouseContainers(level, town), candidate, 1);
                if (!food.isEmpty()) {
                    break;
                }
            }
            if (!food.isEmpty()) {
                ItemStack leftover = citizen.addItem(food);
                if (!leftover.isEmpty()) {
                    Block.popResource(level, citizen.blockPosition(), leftover);
                }
                eatFromInventory(BuiltInRegistries.ITEM.getKey(food.getItem()).toString());
                return;
            }
        }
        citizen.setActivity("饥饿：没有领到食物");
        state = State.IDLE;
        decisionCooldown = 80;
    }

    // ------------------------------------------------------------------
    // Tool craft and equip
    // ------------------------------------------------------------------

    private boolean ensureTool(ServerLevel level, Town town, CitizenTools.Kind kind) {
        if (CitizenTools.holdingTool(citizen, kind)) {
            return true;
        }
        if (CitizenTools.equipFromInventory(citizen, kind)) {
            return true;
        }
        if (takeSiteTool(level, town, kind)) {
            return true;
        }
        // Climb the supply chain for tool mats: sticks/planks/logs/cobble/iron.
        MaterialGatherer.advanceInventory(citizen, "minecraft:stick");
        MaterialGatherer.advanceInventory(citizen, "minecraft:oak_planks");
        CitizenTools.Recipe recipe = CitizenTools.chooseRecipe(citizen, level, town, kind);
        if (recipe == null) {
            // No mats in warehouse either — forage the bottom of the chain.
            if (startSupply(level, town, "minecraft:oak_log", null)
                    || startSupply(level, town, "minecraft:cobblestone", null)
                    || startSupply(level, town, "minecraft:raw_iron", null)) {
                citizen.setActivity("野外寻找工具材料");
                return false;
            }
            citizen.setActivity("缺少工具材料，暂时无法工作");
            decisionCooldown = 100;
            return false;
        }
        BlockPos table = CitizenTools.findCraftingTable(level, town, citizen);
        if (table == null) {
            // Field-craft sticks/planks already; without a table still try wooden tools later.
            citizen.setActivity("城镇没有可用的工作台");
            decisionCooldown = 100;
            return false;
        }
        craftingTable = table;
        craftRecipe = recipe;
        boolean hasIngredients = citizen.countItem(recipe.material()) >= recipe.materialCount()
                && citizen.countItem("minecraft:stick") >= 2;
        if (hasIngredients) {
            if (startTravel(level, table, State.MOVING_CRAFT)) {
                citizen.setActivity("前往工作台合成" + toolLabel(kind));
                return false;
            }
            return false;
        }
        int availableMaterial = CitizenTools.countItems(citizen, town, level, recipe.material());
        int availableSticks = CitizenTools.countItems(citizen, town, level, "minecraft:stick");
        int availablePlanks = CitizenTools.countItems(citizen, town, level, "minecraft:oak_planks");
        if (availableMaterial < recipe.materialCount()) {
            if (startSupply(level, town, recipe.material(), null)) {
                citizen.setActivity("补给工具材料：" + shortName(recipe.material()));
                return false;
            }
        }
        if (availableSticks < 2 && availablePlanks < 2) {
            if (startSupply(level, town, "minecraft:stick", null)) {
                citizen.setActivity("补给木棍以合成工具");
                return false;
            }
        }
        BuildingInstance warehouse = town.warehouse();
        if (warehouse == null || !startTravel(level, warehouse.corePos(), State.MOVING_MATERIALS)) {
            if (startSupply(level, town, recipe.material(), null)
                    || startSupply(level, town, "minecraft:oak_log", null)) {
                return false;
            }
            citizen.setActivity("没有仓库可领取工具材料");
            decisionCooldown = 100;
            return false;
        }
        citizen.setActivity("去仓库领取工具材料");
        return false;
    }

    private String toolLabel(CitizenTools.Kind kind) {
        return switch (kind) {
            case HOE -> "锄头";
            case PICKAXE -> "镐子";
            case AXE -> "斧头";
        };
    }

    // ------------------------------------------------------------------
    // Job target selection
    // ------------------------------------------------------------------

    private BuildingInstance pickWorkBuilding(Town town, String jobId) {
        List<BuildingInstance> buildings = town.completedWithJob(jobId);
        if (buildings.isEmpty()) {
            return null;
        }
        return buildings.get(random.nextInt(buildings.size()));
    }

    private boolean chooseBuildStep(ServerLevel level, Town town) {
        BuildingInstance site = pickConstruction(town);
        if (site == null) {
            citizen.setActivity("暂无建造任务");
            decisionCooldown = 80;
            return false;
        }
        if (site.status == BuildingStatus.AWAITING_MATERIALS || site.status == BuildingStatus.PLANNED) {
            Map<String, Integer> missing = TownManager.missingMaterials(level, town, site,
                    site.type() == null ? Map.of() : site.type().buildMaterials());
            if (!missing.isEmpty()) {
                String need = missing.keySet().iterator().next();
                debugLast = "waitMat:" + need;
                if (requestOrSupply(level, town, need, site)) {
                    return true;
                }
                citizen.setActivity("等待材料：" + site.typeName() + "（缺 " + shortName(need) + "）");
                decisionCooldown = 80;
                return false;
            }
        }
        ConstructionManager.ensureTasks(site);
        ConstructionManager.excavateAirCells(level, site);
        com.civitas.city.BuildTask claimed = ConstructionManager.claim(
                site, citizen.getUUID(), level.getGameTime());
        TownStructures.BuildTarget next = claimed == null
                ? (site.buildTasks.isEmpty() ? TownStructures.currentBuildTarget(site) : null)
                : ConstructionManager.nextOpen(site, claimed, level::getBlockState);
        if (next == null) {
            debugLast = "noClaim:" + com.civitas.data.BuildingType.kindOf(site.typeId)
                    + (claimed == null ? ":c0" : ":c1")
                    + ":" + ConstructionManager.debugClaimInfo(site, citizen.getUUID(), level.getGameTime());
            if (ConstructionManager.exhausted(site)) {
                TownStructures.finish(level, site);
                TownManager.onBuildingCompleted(level, town, site, citizen);
                return true;
            }
            if (openPathToSite(level, site)) {
                citizen.setActivity("工地被堵，先挖开一条通路");
                return true;
            }
            citizen.setActivity("工地暂时没有可认领的任务");
            decisionCooldown = 40;
            return false;
        }
        ItemStack held = citizen.getMainHandItem();
        ResourceLocation needed = ResourceLocation.tryParse(next.itemId());
        if (held.isEmpty() || needed == null || !BuiltInRegistries.ITEM.getKey(held.getItem()).equals(needed)) {
            // Take exactly one material from the real warehouse barrels, or from the backpack.
            String itemId = next.itemId();
            if (itemId == null || itemId.isBlank()) {
                citizen.setActivity("蓝图方块缺少物品映射");
                decisionCooldown = 80;
                return false;
            }
            if (!held.isEmpty()) {
                releaseHeld(level, town);
                if (!citizen.getMainHandItem().isEmpty()) {
                    citizen.setActivity("背包已满，先腾出双手");
                    decisionCooldown = 40;
                    return false;
                }
            }
            int crafted = MaterialGatherer.advanceInventorySteps(citizen, itemId);
            if (crafted == 2) {
                citizen.setActivity("熔炼 " + shortName(itemId) + "（消耗一份燃料）");
                decisionCooldown = 70;
                return true;
            }
            ItemStack fromBackpack = citizen.removeItem(itemId, 1);
            if (!fromBackpack.isEmpty()) {
                citizen.setMainHandItem(fromBackpack);
            } else {
                // A blocked cell must be opened before fetching material: breaking needs no
                // material, and a still-blocked door hole is what makes the site chest look
                // unreachable from inside a sealed building. Clear first, then come back for stock.
                if (startClearFallback(level, site, next)) {
                    return true;
                }
                var pickup = fetchPlanner.choose(level, town, site, itemId, citizen.blockPosition(),
                        pos -> CitizenBlocks.inReach(citizen, pos) ? citizen.blockPosition() : findReachStand(level, pos));
                if (pickup.source() != null) {
                    pendingBuildItem = itemId;
                    targetBuilding = site;
                    fetchSource = pickup.source();
                    beginMove(level, pickup.stand(), State.MOVING_BUILD_FETCH);
                    citizen.setActivity((fetchSource.siteChest() ? "去工地箱取 " : "去仓库箱取 ") + shortName(itemId));
                    return true;
                }
                if (pickup.stocked()) {
                    BlockPos chestPos = new BlockPos(site.siteChestX, site.siteChestY, site.siteChestZ);
                    BlockPos chestStand = findReachStand(level, chestPos);
                    debugLast = "stocked:" + itemId
                            + " cs=" + TownStorage.countSite(level, site, itemId)
                            + " cw=" + TownStorage.countWarehouse(level, town, itemId)
                            + " ch=" + (TownStorage.siteContainer(level, site) == null ? "-"
                                    : TownStorage.siteContainer(level, site).getContainerSize())
                            + " fs=" + (chestStand == null ? "0" : chestStand.toShortString())
                            + " inr=" + (CitizenBlocks.inReach(citizen, chestPos) ? "1" : "0");
                    if (openPathToSite(level, site)) {
                        citizen.setActivity("通道被堵，先挖开挡路的方块");
                        return true;
                    }
                    citizen.setActivity("有建材但暂时走不到，稍后重试");
                    decisionCooldown = 40;
                    return startClearFallback(level, site, next);
                }
                if (requestOrSupply(level, town, itemId, site)) {
                    debugLast = "request:" + itemId;
                    return true;
                }
                debugLast = "noMat:" + itemId;
                citizen.setActivity("去备 " + shortName(itemId));
                decisionCooldown = 20;
                return false;
            }
        }
        buildTarget = next;
        targetBuilding = site;
        debugLast = "go:" + next.itemId() + "@" + next.pos().toShortString();
        BlockPos stand = findReachStand(level, next.pos());
        if (stand == null) {
            // No LOS-valid stand at all: do not fall back to a nearby cell from which the block
            // cannot be touched (that is what made workers climb onto the half-built roof and
            // pace there). Either dig the way open, or write the step off.
            debugLast = "go:" + next.itemId() + "@" + next.pos().toShortString() + ":nostand";
            if (openPathToSite(level, site)) {
                citizen.setActivity("被关在工地里，先挖开门洞");
                return true;
            }
            ConstructionManager.noteUnreachable(site, next.pos(), citizen.getUUID(), level.getGameTime());
            buildTarget = null;
            citizen.setActivity("找不到放置位置：" + shortName(next.itemId()));
            decisionCooldown = 60;
            releaseHeld(level, town);
            return false;
        }
        target = stand;
        state = State.MOVING_BUILD_STEP;
        travelTicks = 0;
        progress.reset();
        lastPosition = citizen.position();
        beginMove(level, stand, State.MOVING_BUILD_STEP);
        citizen.setActivity("搬运 " + shortName(next.itemId()) + " 前往 " + next.pos().toShortString());
        return true;
    }

    /**
     * Fetch is blocked because the site chest sits behind a still-sealed room. Dig the nearest
     * reachable wrong block of this site — preferably a door hole — to reconnect the interior.
     * No material is needed for that, so it is always worth a try before idling.
     */
    private boolean openPathToSite(ServerLevel level, BuildingInstance site) {
        TownStructures.BuildTarget obstacle = ConstructionManager.pathObstacle(level, site,
                pos -> findReachStand(level, pos) != null);
        if (obstacle == null) {
            debugLast = debugLast + "|op:none";
            return false;
        }
        debugLast = debugLast + "|op:" + obstacle.pos().toShortString();
        boolean cleared = startClearFallback(level, site, obstacle);
        if (!cleared) {
            debugLast = debugLast + ":bail";
        }
        return cleared;
    }

    /** Stop holding construction leases while the worker is down (sleeping, collapsed). */
    private void releaseClaims(Town town) {
        if (town == null) {
            return;
        }
        for (BuildingInstance building : town.buildings.values()) {
            ConstructionManager.release(building, citizen.getUUID());
        }
    }

    /**
     * 取不到料、而目标格又被别的方块堵着时，先走过去把这格挖开。清障本身不需要材料，
     * 常见场景是工人被关在「门还没装上」的工地里、工地箱在外侧：把门洞那格的原地形
     * 挖掉就打通了去工地箱的路，比原地干等更能自愈。
     */
    private boolean startClearFallback(ServerLevel level, BuildingInstance site, TownStructures.BuildTarget next) {
        BlockState there = level.getBlockState(next.pos());
        boolean lowerBlocked = !there.isAir() && !there.canBeReplaced()
                && !TownStructures.equivalent(there, next.state());
        boolean upperBlocked = false;
        if (next.doorLower()) {
            BlockState upper = level.getBlockState(next.pos().above());
            upperBlocked = !upper.isAir() && !upper.canBeReplaced()
                    && !(upper.getBlock() instanceof net.minecraft.world.level.block.DoorBlock);
        }
        if (!lowerBlocked && !upperBlocked) {
            return false;
        }
        BlockPos stand = findReachStand(level, lowerBlocked ? next.pos() : next.pos().above());
        if (stand == null && upperBlocked) {
            stand = findReachStand(level, next.pos().above());
        }
        if (stand == null) {
            return false;
        }
        pendingBuildItem = null;
        buildTarget = next;
        targetBuilding = site;
        clearingBlock = true;
        debugLast = "clear:" + next.itemId() + "@" + next.pos().toShortString();
        target = stand;
        state = State.MOVING_BUILD_STEP;
        travelTicks = 0;
        progress.reset();
        lastPosition = citizen.position();
        beginMove(level, stand, State.MOVING_BUILD_STEP);
        citizen.setActivity("先挖开挡路的方块");
        return true;
    }

    private void skipFetchSource(ServerLevel level) {        fetchPlanner.defer(fetchSource, level.getGameTime());
        abandonBuildFetch("取货路线受阻，先试其他箱子");
    }

    private void abandonBuildFetch(String why) {
        citizen.getNavigation().stop();
        pendingBuildItem = null;
        targetBuilding = null;
        buildTarget = null;
        fetchSource = null;
        state = State.IDLE;
        decisionCooldown = 20;
        citizen.setActivity(why);
    }

    private Container activeBuildFetchContainer(ServerLevel level, Town town) {
        Container current = TownStorage.containerAt(level, fetchSource.pos());
        if (!fetchSource.matches(current) || town.buildings.get(targetBuilding.id) != targetBuilding) {
            return null;
        }
        if (fetchSource.siteChest()) {
            return TownStorage.siteContainer(level, targetBuilding) == current ? current : null;
        }
        for (BuildingInstance warehouse : town.buildings.values()) {
            if (warehouse.isOperational() && warehouse.type() != null && warehouse.type().storage()
                    && warehouse.contains(fetchSource.pos())) {
                return current;
            }
        }
        return null;
    }

    private String shortName(String itemId) {
        ResourceLocation id = ResourceLocation.tryParse(itemId);
        if (id == null) {
            return itemId;
        }
        var item = BuiltInRegistries.ITEM.get(id);
        return item == BuiltInRegistries.ITEM.get(ResourceLocation.fromNamespaceAndPath("minecraft", "air"))
                ? id.getPath() : new ItemStack(item).getHoverName().getString();
    }

    private BuildingInstance pickConstruction(Town town) {
        // MineColonies-style work-order priority + claim: hut first, then own claim, skip foreign claims.
        BuildingInstance best = null;
        int bestScore = Integer.MIN_VALUE;
        java.util.UUID self = citizen.getUUID();
        for (BuildingInstance building : town.buildingList()) {
            if (building.status != BuildingStatus.CONSTRUCTION
                    && building.status != BuildingStatus.UNDER_CONSTRUCTION
                    && building.status != BuildingStatus.UPGRADING
                    && building.status != BuildingStatus.UNDER_RENOVATION
                    && building.status != BuildingStatus.AWAITING_MATERIALS
                    && building.status != BuildingStatus.PLANNED) {
                continue;
            }
            int score = constructionPriority(building, self);
            if (best == null || score > bestScore
                    || (score == bestScore && building.createdTick < best.createdTick)) {
                best = building;
                bestScore = score;
            }
        }
        return best;
    }

    private static boolean claimHolderAlive(Town town, java.util.UUID claimId) {
        if (claimId == null || town == null) {
            return false;
        }
        for (var record : town.citizens.values()) {
            if (claimId.equals(record.entityId) && record.alive) {
                return true;
            }
        }
        return false;
    }

    /** How many of {@code itemId} still fit in the 27-slot backpack (+ empty hand). */
    private int backpackRoomFor(String itemId) {
        ResourceLocation id = ResourceLocation.tryParse(itemId);
        var item = id == null ? null : BuiltInRegistries.ITEM.get(id);
        if (item == null) {
            return 1;
        }
        int maxStack = Math.min(64, new ItemStack(item).getMaxStackSize());
        int room = 0;
        for (int i = 0; i < citizen.inventory().getContainerSize(); i++) {
            ItemStack stack = citizen.inventory().getItem(i);
            if (stack.isEmpty()) {
                room += maxStack;
            } else if (stack.is(item)) {
                room += Math.max(0, maxStack - stack.getCount());
            }
        }
        ItemStack hand = citizen.getMainHandItem();
        return Math.min(maxStack, room + (hand.isEmpty() ? 1 : 0));
    }

    private static int constructionPriority(BuildingInstance building, java.util.UUID self) {
        String kind = BuildingType.kindOf(building.typeId);
        int score = 0;
        if ("builder_hut".equals(kind)) {
            score += 1000;
        } else if ("warehouse".equals(kind)) {
            score += 800;
        } else         if ("town_hall".equals(kind)) {
            score += 600;
            if (building.status != BuildingStatus.COMPLETE && building.status != BuildingStatus.ACTIVE) {
                score += 5000;
            }
        }
        if (building.status == BuildingStatus.CONSTRUCTION
                || building.status == BuildingStatus.UNDER_CONSTRUCTION) {
            score += 50;
        } else if (building.status == BuildingStatus.UPGRADING
                || building.status == BuildingStatus.UNDER_RENOVATION) {
            score += 40;
        } else if (building.status == BuildingStatus.AWAITING_MATERIALS
                || building.status == BuildingStatus.PLANNED) {
            score += 20;
        }
        if (self != null && self.equals(building.workClaimCitizen)) {
            score += 200;
        }
        return score;
    }

    private boolean chooseHaul(ServerLevel level, Town town) {
        SupplyBoard.pruneDone(town);
        BuildingInstance warehouse = town.warehouse();
        // Courier: deliver smelter inputs from warehouse → workplace.
        SupplyRequest deliver = SupplyBoard.nextHaulDelivery(town, level);
        if (deliver != null && warehouse != null) {
            BuildingInstance workplace = deliver.workplaceId == null ? null
                    : town.buildings.get(deliver.workplaceId);
            if (workplace == null) {
                workplace = SupplyBoard.workplaceFor(town, deliver.kind);
            }
            if (workplace != null && !citizen.inventory().isEmpty() && supplyDeliverToWorkplace
                    && deliver.id.equals(supplyRequestId)) {
                if (startTravel(level, workplace.corePos(), State.MOVING_HAUL_DROP)) {
                    targetBuilding = workplace;
                    citizen.setActivity("送料给" + workplace.typeName() + "：" + shortName(deliver.inputItem));
                    return true;
                }
            }
            if (workplace != null && TownStorage.countWarehouse(level, town, deliver.inputItem) > 0) {
                ItemStack taken = TownStorage.extract(TownStorage.warehouseContainers(level, town),
                        deliver.inputItem, Math.min(32, deliver.amount));
                if (!taken.isEmpty()) {
                    storeOrDrop(level, taken);
                    supplyRequestId = deliver.id;
                    supplyDeliverToWorkplace = true;
                    if (startTravel(level, workplace.corePos(), State.MOVING_HAUL_DROP)) {
                        targetBuilding = workplace;
                        citizen.setActivity("送料给" + workplace.typeName() + "：" + shortName(deliver.inputItem));
                        return true;
                    }
                }
            }
        }
        // Courier: pick finished goods from workplace → warehouse.
        SupplyRequest pickup = SupplyBoard.nextHaulPickup(town, level);
        if (pickup != null && warehouse != null) {
            BuildingInstance workplace = pickup.workplaceId == null ? null
                    : town.buildings.get(pickup.workplaceId);
            if (workplace == null) {
                workplace = SupplyBoard.workplaceFor(town, pickup.kind);
            }
            if (workplace != null && startTravel(level, workplace.corePos(), State.MOVING_HAUL_PICKUP)) {
                targetBuilding = workplace;
                supplyRequestId = pickup.id;
                supplyDeliverToWorkplace = false;
                citizen.setActivity("取成品入库：" + shortName(pickup.outputItem));
                return true;
            }
        }
        if (!citizen.inventory().isEmpty()) {
            if (deliverCarried(level, town)) {
                return true;
            }
        }
        if (warehouse == null) {
            String shortage = firstConstructionShortage(level, town);
            BuildingInstance site = pickConstruction(town);
            if (shortage != null && requestOrSupply(level, town, shortage, site)) {
                return true;
            }
            citizen.setActivity("没有可用仓库");
            decisionCooldown = 80;
            return false;
        }
        if (!citizen.inventory().isEmpty()) {
            supplyDeliverToWorkplace = false;
            if (deliverCarried(level, town)) {
                return true;
            }
            if (startTravel(level, warehouse.corePos(), State.MOVING_HAUL_DROP)) {
                citizen.setActivity("搬运入库：" + citizen.carriedSummary());
                return true;
            }
        }
        String shortage = firstConstructionShortage(level, town);
        if (shortage != null && TownStorage.countWarehouse(level, town, shortage) <= 0) {
            if (SupplyBoard.requestIfSpecialist(level, town, shortage, 16, pickConstruction(town))) {
                citizen.setActivity("已向专岗派单：" + shortName(shortage));
                decisionCooldown = 40;
                return true;
            }
            if (startSupply(level, town, shortage, warehouse)) {
                return true;
            }
        }
        BuildingInstance source = pickHaulSource(level, town);
        if (source == null) {
            if (shortage != null) {
                citizen.setActivity("补货请求：" + shortName(shortage) + "（野外暂无）");
            } else {
                citizen.setActivity("仓库暂无待运货物");
            }
            decisionCooldown = 80;
            return false;
        }
        if (startTravel(level, source.corePos(), State.MOVING_HAUL_PICKUP)) {
            targetBuilding = source;
            supplyDeliverToWorkplace = false;
            citizen.setActivity("前往取货：" + source.typeName());
            return true;
        }
        return false;
    }

    /**
     * Prefer specialist dispatch (smelter/miner/lumber + courier). If none, DIY supply chain.
     * @return true if the citizen is busy (waiting on order or actively gathering)
     */
    private boolean requestOrSupply(ServerLevel level, Town town, String itemId, BuildingInstance site) {
        MaterialGatherer.advanceInventory(citizen, itemId);
        if (citizen.countItem(itemId) > 0) {
            return false;
        }
        if (TownStorage.countWarehouse(level, town, itemId) > 0
                || (site != null && TownStorage.countSite(level, site, itemId) > 0)) {
            return false;
        }
        SupplyRequest.Kind kind = SupplyRequest.kindForItem(itemId);
        if (SupplyBoard.hasSpecialist(town, kind)
                && SupplyBoard.requestIfSpecialist(level, town, itemId, 16, site)) {
            citizen.setActivity("已派单：" + shortName(itemId) + "（等专岗/快递）");
            decisionCooldown = 50;
            return true;
        }
        boolean started = startSupply(level, town, itemId, site);
        if (!started && !debugLast.startsWith("gather:")) {
            debugLast = "supplyFail:" + itemId;
        }
        return started;
    }

    private boolean chooseSmelt(ServerLevel level, Town town) {
        SupplyBoard.pruneDone(town);
        SupplyRequest req = SupplyBoard.findClaimed(town, citizen.getUUID());
        if (req == null || req.kind != SupplyRequest.Kind.SMELT) {
            req = SupplyBoard.claimNext(town, citizen.getUUID(), SupplyRequest.Kind.SMELT);
        }
        if (req == null) {
            citizen.setActivity("熔炼工：暂无烧制订单");
            decisionCooldown = 80;
            return false;
        }
        supplyRequestId = req.id;
        BuildingInstance workplace = req.workplaceId == null ? null : town.buildings.get(req.workplaceId);
        if (workplace == null) {
            workplace = SupplyBoard.workplaceFor(town, SupplyRequest.Kind.SMELT);
            if (workplace != null) {
                req.workplaceId = workplace.id;
            }
        }
        String input = req.inputItem;
        String output = req.outputItem;
        if (input == null || input.isBlank()) {
            input = MaterialGatherer.smeltInputOf(output);
            req.inputItem = input;
        }
        // Pull inputs from workplace chests or backpack, then field-smelt.
        if (citizen.countItem(input) <= 0 && workplace != null) {
            ItemStack pulled = TownStorage.extract(TownStorage.containersFor(level, workplace), input, 8);
            if (!pulled.isEmpty()) {
                storeOrDrop(level, pulled);
            }
        }
        if (citizen.countItem(input) <= 0 && TownStorage.countWarehouse(level, town, input) > 0) {
            ItemStack pulled = TownStorage.extract(TownStorage.warehouseContainers(level, town), input, 8);
            if (!pulled.isEmpty()) {
                storeOrDrop(level, pulled);
            }
        }
        if (citizen.countItem(input) > 0) {
            req.status = SupplyRequest.Status.PRODUCING;
            int before = citizen.countItem(output);
            MaterialGatherer.tryFieldSmelt(citizen, output);
            int produced = citizen.countItem(output) - before;
            if (produced > 0 && workplace != null) {
                for (int i = 0; i < citizen.inventory().getContainerSize(); i++) {
                    ItemStack stack = citizen.inventory().getItem(i);
                    if (stack.isEmpty()) {
                        continue;
                    }
                    ResourceLocation id = BuiltInRegistries.ITEM.getKey(stack.getItem());
                    if (id != null && output.equals(id.toString())) {
                        ItemStack take = citizen.inventory().removeItem(i, stack.getCount());
                        int left = TownStorage.insert(TownStorage.containersFor(level, workplace), take);
                        if (left > 0) {
                            storeOrDrop(level, take.copyWithCount(left));
                        }
                    }
                }
                req.status = SupplyRequest.Status.READY;
                TownManager.addContribution(town, citizen, produced);
                citizen.setActivity("烧制完成：" + shortName(output) + " ×" + produced + "（待快递）");
                TownManager.markDirty(level);
                decisionCooldown = 20;
                return true;
            }
        }
        // No input yet — ask courier; if none, DIY mine/forage the input.
        req.status = SupplyRequest.Status.NEED_INPUT;
        if (startSupply(level, town, input, workplace)) {
            citizen.setActivity("熔炼工自寻原料：" + shortName(input));
            return true;
        }
        citizen.setActivity("等待快递送来 " + shortName(input));
        decisionCooldown = 60;
        return true;
    }

    /** First missing item across active/planned construction (request-board lite). */
    private String firstConstructionShortage(ServerLevel level, Town town) {
        BuildingInstance site = pickConstruction(town);
        if (site == null || site.type() == null) {
            return null;
        }
        Map<String, Integer> missing = TownManager.missingMaterials(level, town, site, site.type().buildMaterials());
        if (missing.isEmpty()) {
            TownStructures.BuildTarget next = TownStructures.currentBuildTarget(site);
            if (next != null && next.itemId() != null && !next.itemId().isBlank()
                    && TownStorage.countWarehouse(level, town, next.itemId()) <= 0
                    && TownStorage.countSite(level, site, next.itemId()) <= 0
                    && citizen.countItem(next.itemId()) <= 0) {
                return next.itemId();
            }
            return null;
        }
        return missing.keySet().iterator().next();
    }

    private BuildingInstance pickHaulSource(ServerLevel level, Town town) {
        for (BuildingInstance building : town.buildingList()) {
            BuildingType type = building.type();
            if (building.status != BuildingStatus.COMPLETE || type == null || type.storage()) {
                continue;
            }
            if (TownStorage.total(TownStorage.containersFor(level, building)) > 0) {
                return building;
            }
        }
        return null;
    }

    private SupplyRequest findSupplyRequest(Town town, java.util.UUID id) {
        if (town == null || id == null) {
            return null;
        }
        for (SupplyRequest req : town.supplyRequests) {
            if (id.equals(req.id)) {
                return req;
            }
        }
        return null;
    }

    private boolean chooseMining(ServerLevel level, Town town) {
        SupplyRequest mineReq = SupplyBoard.findClaimed(town, citizen.getUUID());
        if (mineReq == null || mineReq.kind != SupplyRequest.Kind.MINE) {
            mineReq = SupplyBoard.claimNext(town, citizen.getUUID(), SupplyRequest.Kind.MINE);
        }
        if (mineReq != null) {
            supplyRequestId = mineReq.id;
            mineReq.status = SupplyRequest.Status.PRODUCING;
            if (citizen.countItem(mineReq.outputItem) >= mineReq.amount) {
                mineReq.status = SupplyRequest.Status.READY;
                return startDeposit(level, town, town.mine() != null ? town.mine() : town.warehouse());
            }
        }
        if (tripCount >= 8 || inventoryCount() >= 24) {
            if (mineReq != null && inventoryCount() > 0) {
                mineReq.status = SupplyRequest.Status.READY;
            }
            return startDeposit(level, town, town.mine());
        }
        BuildingInstance mine = town.mine();
        if (mine == null || mine.status != BuildingStatus.COMPLETE) {
            citizen.setActivity("没有已完工的矿场");
            decisionCooldown = 80;
            return false;
        }
        BlockPos ore = findMineTarget(level, town, mine);
        if (ore == null) {
            citizen.setActivity("矿场范围内暂无可挖矿石");
            decisionCooldown = 100;
            return false;
        }
        return startTravelToBlock(level, ore, BlockAction.MINE, "前往矿场挖掘");
    }

    private boolean chooseLumber(ServerLevel level, Town town) {
        SupplyRequest chopReq = SupplyBoard.findClaimed(town, citizen.getUUID());
        if (chopReq == null || chopReq.kind != SupplyRequest.Kind.CHOP) {
            chopReq = SupplyBoard.claimNext(town, citizen.getUUID(), SupplyRequest.Kind.CHOP);
        }
        if (chopReq != null) {
            supplyRequestId = chopReq.id;
            chopReq.status = SupplyRequest.Status.PRODUCING;
            if (citizen.countItem(chopReq.outputItem) >= Math.min(16, chopReq.amount)) {
                chopReq.status = SupplyRequest.Status.READY;
                return startDeposit(level, town,
                        town.lumberCamp() != null ? town.lumberCamp() : town.warehouse());
            }
        }
        if (tripCount >= Math.max(1, CivitasData.rules().maxLogsPerTrip())) {
            if (chopReq != null && inventoryCount() > 0) {
                chopReq.status = SupplyRequest.Status.READY;
            }
            return startDeposit(level, town, town.lumberCamp());
        }
        BuildingInstance camp = town.lumberCamp();
        if (camp == null || camp.status != BuildingStatus.COMPLETE) {
            citizen.setActivity("没有已完工的伐木场");
            decisionCooldown = 80;
            return false;
        }
        String wanted = TownManager.wantedLogType(level, town);
        BlockPos log = findTreeLog(level, town, wanted);
        if (log == null) {
            TownStructures.ensureLumberGrove(level, town, camp);
            citizen.setActivity("附近没有需要的树木：" + shortName(wanted) + "，已补种树苗");
            decisionCooldown = 100;
            return false;
        }
        return startTravelToBlock(level, log, BlockAction.LUMBER, "前往伐木：" + shortName(wanted));
    }

    private int inventoryCount() {
        int count = 0;
        for (int i = 0; i < citizen.inventory().getContainerSize(); i++) {
            count += citizen.inventory().getItem(i).getCount();
        }
        return count;
    }

    private boolean startDeposit(ServerLevel level, Town town, BuildingInstance preferred) {
        BuildingInstance warehouse = town.warehouse();
        BuildingInstance targetBuilding = preferred != null
                && !TownStorage.containersFor(level, preferred).isEmpty() ? preferred : warehouse;
        if (targetBuilding == null) {
            targetBuilding = town.townHall();
        }
        if (targetBuilding == null || !startTravel(level, targetBuilding.corePos(), State.MOVING_DEPOSIT)) {
            citizen.setActivity("没有可存放产出的箱子");
            decisionCooldown = 80;
            return false;
        }
        this.targetBuilding = targetBuilding;
        citizen.setActivity("运回产出：" + citizen.carriedSummary());
        return true;
    }

    private BlockPos findMineTarget(ServerLevel level, Town town, BuildingInstance mine) {
        BlockPos best = null;
        double bestDistance = Double.MAX_VALUE;
        for (int dx = -14; dx <= 14; dx++) {
            for (int dz = -14; dz <= 14; dz++) {
                for (int dy = -8; dy <= 5; dy++) {
                    BlockPos pos = mine.corePos().offset(dx, dy, dz);
                    if (!level.isLoaded(pos)) {
                        continue;
                    }
                    BlockState state = level.getBlockState(pos);
                    if (!TownManager.isMineableOre(state) || TownStructures.isProtectedMineBlock(state)) {
                        continue;
                    }
                    if (pos.getY() < mine.originY - 2) {
                        continue;
                    }
                    if (insideAnyBuilding(town, pos)) {
                        continue;
                    }
                    double distance = pos.distSqr(citizen.blockPosition());
                    if (distance < bestDistance) {
                        bestDistance = distance;
                        best = pos;
                    }
                }
            }
        }
        return best;
    }

    private BlockPos findTreeLog(ServerLevel level, Town town, String wanted) {
        ResourceLocation wantedId = ResourceLocation.tryParse(wanted);
        BuildingInstance camp = town.lumberCamp();
        BlockPos center = camp == null ? town.center : camp.corePos();
        BlockPos best = null;
        double bestDistance = Double.MAX_VALUE;
        for (int dx = -28; dx <= 28; dx++) {
            for (int dz = -28; dz <= 28; dz++) {
                for (int dy = -2; dy <= 12; dy++) {
                    BlockPos pos = center.offset(dx, dy, dz);
                    if (!level.isLoaded(pos)) {
                        continue;
                    }
                    BlockState state = level.getBlockState(pos);
                    if (!TownManager.isLog(state) || insideAnyBuilding(town, pos)) {
                        continue;
                    }
                    // Aim at the lowest remaining log of a trunk so the worker stays on
                    // the ground instead of climbing onto the canopy.
                    if (TownManager.isLog(level.getBlockState(pos.below()))) {
                        continue;
                    }
                    if (wantedId != null && !wantedId.equals(BuiltInRegistries.BLOCK.getKey(state.getBlock()))) {
                        continue;
                    }
                    double distance = pos.distSqr(citizen.blockPosition());
                    if (distance < bestDistance) {
                        bestDistance = distance;
                        best = pos;
                    }
                }
            }
        }
        return best;
    }

    private boolean insideAnyBuilding(Town town, BlockPos pos) {
        for (BuildingInstance building : town.buildings.values()) {
            if (building.contains(pos)) {
                return true;
            }
        }
        return false;
    }

    private boolean chooseMerchant(ServerLevel level, Town town) {
        BuildingInstance warehouse = town.warehouse();
        BuildingInstance market = town.market();
        if (warehouse == null || market == null || market.status != BuildingStatus.COMPLETE) {
            citizen.setActivity("缺少仓库或市场，无法经商");
            decisionCooldown = 100;
            return false;
        }
        if (!citizen.inventory().isEmpty()) {
            // Continue the current leg according to cargo.
            if (com.civitas.town.Banknotes.valueIn(List.of(citizen.inventory())) > 0) {
                if (startTravel(level, warehouse.corePos(), State.MOVING_MERCHANT_BANK)) {
                    citizen.setActivity("把货款送回仓库");
                    return true;
                }
            } else if (startTravel(level, market.corePos(), State.MOVING_MERCHANT_DROP)) {
                citizen.setActivity("把商品送到市场");
                return true;
            }
        }
        if (startTravel(level, warehouse.corePos(), State.MOVING_MERCHANT_PICKUP)) {
            citizen.setActivity("去仓库领取市场商品");
            return true;
        }
        return false;
    }

    private boolean hasCargo(String itemId) {
        return citizen.countItem(itemId) > 0;
    }

    private boolean startTravelToBlock(ServerLevel level, BlockPos block, BlockAction action, String activity) {
        targetBlock = block;
        blockAction = action;
        BlockPos stand = findReachStand(level, block);
        if (stand == null) {
            stand = findStandNearBlock(level, block);
        }
        if (stand == null) {
            citizen.setActivity("找不到靠近目标方块的位置");
            decisionCooldown = 60;
            return false;
        }
        target = stand;
        state = State.MOVING_BLOCK;
        travelTicks = 0;
        progress.reset();
        lastPosition = citizen.position();
        beginMove(level, stand, State.MOVING_BLOCK);
        citizen.setActivity(activity);
        return true;
    }

    /**
     * Climb craft → smelt → forage for a blueprint need (fence needs sticks+planks needs logs…).
     */
    private boolean startSupply(ServerLevel level, Town town, String itemId, BuildingInstance site) {
        if (itemId == null || itemId.isBlank()) {
            return false;
        }
        MaterialGatherer.advanceInventory(citizen, itemId);
        if (citizen.countItem(itemId) > 0) {
            return false;
        }
        MaterialGatherer.SupplyPlan plan = MaterialGatherer.planSupply(citizen, itemId);
        if (plan.step() == MaterialGatherer.SupplyStep.SMELT && !MaterialGatherer.hasFuel(citizen)) {
            if (startSupply(level, town, "minecraft:coal", site)
                    || startSupply(level, town, SitePlots.preferredPlanks(town), site)) {
                citizen.setActivity("寻找熔炼燃料");
                return true;
            }
        }
        if (plan.step() == MaterialGatherer.SupplyStep.SMELT
                && !MaterialGatherer.nearBlock(citizen, Blocks.FURNACE, 8)) {
            if (ensureStation(level, town, site, "minecraft:furnace")) {
                return true;
            }
            if (citizen.countItem("minecraft:cobblestone") < 8) {
                return startGather(level, town, "minecraft:cobblestone", "minecraft:cobblestone", site);
            }
        }
        if (plan.step() == MaterialGatherer.SupplyStep.CRAFT
                && MaterialGatherer.needsCraftingTable(itemId)
                && !MaterialGatherer.nearBlock(citizen, Blocks.CRAFTING_TABLE, 6)) {
            BlockPos table = CitizenTools.findCraftingTable(level, town, citizen);
            if (table != null) {
                pendingBuildItem = itemId;
                craftingTable = table;
                craftRecipe = null;
                if (startTravel(level, table, State.MOVING_CRAFT)) {
                    citizen.setActivity("走到工作台合成 " + shortName(itemId));
                    return true;
                }
            } else if (ensureStation(level, town, site, "minecraft:crafting_table")) {
                return true;
            }
        }
        if (plan.step() == MaterialGatherer.SupplyStep.HAVE
                || plan.step() == MaterialGatherer.SupplyStep.CRAFT
                || plan.step() == MaterialGatherer.SupplyStep.SMELT) {
            int stepped = MaterialGatherer.advanceInventorySteps(citizen, itemId);
            if (stepped == 2) {
                decisionCooldown = 70;
                citizen.setActivity("熔炼中：" + shortName(itemId));
                return true;
            }
            if (citizen.countItem(itemId) > 0) {
                return false;
            }
            plan = MaterialGatherer.planSupply(citizen, itemId);
        }
        String gatherId = plan.actionItemId() == null ? itemId : plan.actionItemId();
        return startGather(level, town, gatherId, itemId, site);
    }

    /** Idle citizens take the open site's shortages without waiting for the GUI refresh. */
    private boolean assignSiteWork(ServerLevel level, Town town) {
        BuildingInstance site = pickConstruction(town);
        if (site == null || site.type() == null) {
            return false;
        }
        if (citizen.jobId() != null && citizen.jobId().contains("hauler") && !citizen.inventory().isEmpty()) {
            if (chooseHaul(level, town)) {
                return true;
            }
        }
        Map<String, Integer> bill = site.status == BuildingStatus.UPGRADING
                ? TownStructures.upgradeMaterials(site, Math.max(site.level + 1, site.upgradeTarget))
                : site.type().buildMaterials();
        Map<String, Integer> missing = TownManager.missingMaterials(level, town, site, bill);
        if (missing.isEmpty()) {
            return chooseBuildStep(level, town);
        }
        String need = missing.keySet().iterator().next();
        if (requestOrSupply(level, town, need, site)) {
            return true;
        }
        citizen.setActivity("为 " + site.typeName() + " 去备 " + shortName(need));
        decisionCooldown = 20;
        return true;
    }

    private boolean escapeHole(ServerLevel level) {
        BlockPos feet = citizen.blockPosition();
        BlockState under = level.getBlockState(feet.below());
        if (!under.isAir() && under.blocksMotion()) {
            return false;
        }
        BlockPos best = null;
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                if (dx == 0 && dz == 0) {
                    continue;
                }
                for (int dy = 0; dy <= 2; dy++) {
                    BlockPos stand = feet.offset(dx, dy, dz);
                    if (!canStand(level, stand) || stand.getY() < feet.getY()) {
                        continue;
                    }
                    if (best == null || stand.getY() > best.getY()) {
                        best = stand;
                    }
                }
            }
        }
        if (best == null) {
            return false;
        }
        beginMove(level, best, State.MOVING_WANDER);
        citizen.setActivity("从坑里爬出来");
        return true;
    }

    private BlockPos nearestInReach(ServerLevel level, Town town, String itemId) {
        MaterialGatherer.Spec spec = MaterialGatherer.resolve(itemId);
        if (spec == null) {
            return null;
        }
        BlockPos feet = citizen.blockPosition();
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;
        for (int dx = -4; dx <= 4; dx++) {
            for (int dy = -2; dy <= 2; dy++) {
                for (int dz = -4; dz <= 4; dz++) {
                    BlockPos pos = feet.offset(dx, dy, dz);
                    if (ownFooting(pos) || bannedGather(pos) || TownStructures.gatherForbidden(level, town, pos)) {
                        continue;
                    }
                    if (!MaterialGatherer.matchesGatherBlock(level.getBlockState(pos), spec, itemId)) {
                        continue;
                    }
                    if (!CitizenBlocks.inReach(citizen, pos)) {
                        continue;
                    }
                    double dist = pos.distSqr(feet);
                    if (dist < bestDist) {
                        bestDist = dist;
                        best = pos;
                    }
                }
            }
        }
        return best;
    }

    private boolean ownFooting(BlockPos pos) {
        BlockPos feet = citizen.blockPosition();
        return pos.equals(feet) || pos.equals(feet.below());
    }

    private void banGather(BlockPos pos) {
        if (pos == null || citizen.level() == null) {
            return;
        }
        gatherBan.put(BlockPos.asLong(pos.getX(), 0, pos.getZ()), citizen.level().getGameTime() + 400L);
    }

    private boolean bannedGather(BlockPos pos) {
        if (pos == null || citizen.level() == null) {
            return false;
        }
        Long until = gatherBan.get(BlockPos.asLong(pos.getX(), 0, pos.getZ()));
        return until != null && until > citizen.level().getGameTime();
    }

    /** Walk into the wild, break a source block, and convert it toward a blueprint need. */
    private boolean startGather(ServerLevel level, Town town, String itemId, BuildingInstance site) {
        return startGather(level, town, itemId, itemId, site);
    }

    private boolean startGather(ServerLevel level, Town town, String gatherItemId, String neededItemId,
                                BuildingInstance site) {
        MaterialGatherer.Spec spec = MaterialGatherer.resolve(gatherItemId);
        if (spec == null) {
            return false;
        }
        leafClears = 0;
        boolean bareHandLog = gatherItemId != null && (gatherItemId.endsWith("_log")
                || gatherItemId.endsWith("_stem"));
        if (!bareHandLog && !resolvingTool && spec.tool() != MaterialGatherer.ToolNeed.NONE
                && spec.tool() != MaterialGatherer.ToolNeed.SHOVEL) {
            CitizenTools.Kind kind = spec.tool() == MaterialGatherer.ToolNeed.AXE
                    ? CitizenTools.Kind.AXE : CitizenTools.Kind.PICKAXE;
            if (!CitizenTools.holdingTool(citizen, kind)) {
                resolvingTool = true;
                try {
                    ensureTool(level, town, kind);
                } finally {
                    resolvingTool = false;
                }
                if (isMoving()) {
                    return true;
                }
            }
        }
        BlockPos hands = nearestInReach(level, town, gatherItemId);
        if (hands != null) {
            pendingBuildItem = neededItemId == null ? gatherItemId : neededItemId;
            targetBuilding = site;
            targetBlock = hands;
            beginBreak(level, hands, false);
            citizen.setActivity("采集 " + shortName(gatherItemId));
            return true;
        }
        BlockPos origin = site != null ? site.corePos()
                : (town.center != null ? town.center : citizen.blockPosition());
        BlockPos found = MaterialGatherer.findTarget(level, town, gatherItemId, citizen.blockPosition(), 12);
        if (found == null) {
            found = MaterialGatherer.findTarget(level, town, gatherItemId, origin, 16);
        }
        if (found == null && town != null) {
            BlockPos mark = town.nearestScout(citizen.blockPosition(), 96);
            if (mark != null) {
                found = MaterialGatherer.findTarget(level, town, gatherItemId, mark, 24);
            }
        }
        if (found != null && (bannedGather(found) || ownFooting(found))) {
            found = null;
        }
        if (found == null) {
            boolean scouting = startScout(level, town, gatherItemId, neededItemId, site);
            if (!scouting) {
                debugLast = "gather:noscout:" + gatherItemId;
            }
            return scouting;
        }
        if (town != null) {
            town.rememberScout(found);
        }
        scoutTries = 0;
        pendingBuildItem = neededItemId == null ? gatherItemId : neededItemId;
        targetBuilding = site;
        targetBlock = found;
        BlockPos stand = findStandNearBlock(level, found);
        if (stand == null) {
            // A visible-but-unreachable block (buried ore, block across water) is not a
            // reason to stop: remember it and walk further out to find a better one.
            debugLast = "gather:nostand:" + gatherItemId;
            banGather(found);
            boolean scouting = startScout(level, town, gatherItemId, neededItemId, site);
            if (!scouting) {
                debugLast = "gather:nostand-noscout:" + gatherItemId;
            }
            return scouting;
        }
        target = stand;
        state = State.MOVING_GATHER;
        travelTicks = 0;
        progress.reset();
        lastPosition = citizen.position();
        beginMove(level, stand, State.MOVING_GATHER);
        if (neededItemId != null && !neededItemId.equals(gatherItemId)) {
            citizen.setActivity("补给 " + shortName(neededItemId) + " ← 采 " + shortName(gatherItemId));
        } else {
            citizen.setActivity("野外采集 " + shortName(gatherItemId));
        }
        return true;
    }

    // ------------------------------------------------------------------
    // Travel and arrival
    // ------------------------------------------------------------------

    private boolean startTravel(ServerLevel level, BlockPos core, State nextState) {
        BlockPos stand = findStandNear(level, core);
        if (stand == null) {
            stand = core;
        }
        return beginMove(level, stand, nextState);
    }

    /** Keep walking even when the first A* attempt fails; tickTravel will hop closer. */
    private boolean beginMove(ServerLevel level, BlockPos stand, State nextState) {
        target = stand;
        state = nextState;
        travelTicks = 0;
        progress.reset();
        triedSidestep = false;
        lastPosition = citizen.position();
        bestDistance = Double.MAX_VALUE;
        bestDistanceTick = 0;
        repath(level);
        return true;
    }

    private void repath(ServerLevel level) {
        if (target == null) {
            return;
        }
        clearSoftBlockers(level);
        BlockPos step = approachPoint(level, target);
        double speed = citizen.energy() > 20 ? 1.12D : 0.55D;
        citizen.setSprinting(citizen.energy() > 20);
        boolean started = citizen.getNavigation().moveTo(step.getX() + 0.5D, step.getY(), step.getZ() + 0.5D, speed);
        var path = citizen.getNavigation().getPath();
        if (!started || path == null || path.getNodeCount() <= 1) {
            // A* occasionally returns a one-node path (or nothing) for a cell it
            // considers awkward; walk the last stretch straight instead of idling.
            double gap = citizen.distanceToSqr(step.getX() + 0.5D, step.getY(), step.getZ() + 0.5D);
            if (gap > 0.7D) {
                citizen.getMoveControl().setWantedPosition(step.getX() + 0.5D, step.getY(), step.getZ() + 0.5D, speed);
            }
        }
    }

    /** A standable cell part-way to the goal so long routes don't die in one path search. */
    private BlockPos approachPoint(ServerLevel level, BlockPos goal) {
        double dx = goal.getX() + 0.5D - citizen.getX();
        double dz = goal.getZ() + 0.5D - citizen.getZ();
        double dist = Math.sqrt(dx * dx + dz * dz);
        if (dist < 16.0D) {
            return goal;
        }
        double scale = 12.0D / dist;
        int x = (int) Math.round(citizen.getX() + dx * scale);
        int z = (int) Math.round(citizen.getZ() + dz * scale);
        BlockPos road = nearbyRoad(level, x, z);
        if (road != null) {
            x = road.getX();
            z = road.getZ();
        }
        int y = TownStructures.surfaceY(level, x, z);
        BlockPos stand = findStand(level, new BlockPos(x, y, z), 2, -3, false);
        return stand == null ? new BlockPos(x, y, z) : stand;
    }

    private void tickTravel(ServerLevel level, Town town) {
        if (target == null) {
            state = State.IDLE;
            return;
        }
        boolean fetching = state == State.MOVING_BUILD_FETCH;
        if (fetching) {
            if (fetchSource == null || !fetchSource.matches(TownStorage.containerAt(level, fetchSource.pos()))) {
                abandonBuildFetch("取货容器已失效");
                return;
            }
            if (CitizenBlocks.inReach(citizen, fetchSource.pos())) {
                citizen.getNavigation().stop();
                arrive(level, town);
                return;
            }
            if (travelTicks % 10 == 0) {
                if (targetBuilding == null || town.buildings.get(targetBuilding.id) != targetBuilding
                        || !FetchPlanner.stillNeeded(targetBuilding, citizen.getUUID(), pendingBuildItem,
                                level.getGameTime(), fetchSource)) {
                    abandonBuildFetch("取料任务或库存已变化，重新安排");
                    return;
                }
                if (travelTicks >= 400) {
                    skipFetchSource(level);
                    return;
                }
                if (citizen.distanceToSqr(Vec3.atCenterOf(fetchSource.pos())) <= 64.0D) {
                    BlockPos stand = findReachStand(level, fetchSource.pos());
                    if (stand == null) {
                        skipFetchSource(level);
                        return;
                    }
                    if (!stand.equals(target)) {
                        target = stand;
                        bestDistance = Double.MAX_VALUE;
                        bestDistanceTick = travelTicks;
                        repath(level);
                    }
                }
            }
        }
        double distance = citizen.distanceToSqr(target.getX() + 0.5D, target.getY(), target.getZ() + 0.5D);
        // Build steps must reach the block, not just its neighbourhood: a 3-block
        // shortcut made the worker stop short, fail inReach and give up in a loop.
        boolean closeEnough = !fetching && state != State.MOVING_BUILD_STEP
                && state != State.MOVING_PICKUP && distance <= 9.0D;
        // A drop has to be walked onto: the 3-block shortcut above made the worker
        // 'arrive' 2-3 blocks early, never enter pickup range, and re-pick the same
        // drop every tick forever (IDLE + "去捡掉落物" loop).
        boolean nearPickup = state == State.MOVING_PICKUP
                && citizen.distanceToSqr(target.getX() + 0.5D, target.getY(), target.getZ() + 0.5D) <= 2.25D;
        // Arrive only when the target is actually within reach: a 6-block shortcut
        // here made approachBlock stop mid-way, re-plan the same stand forever and guild
        // up with '几次都靠不近' while standing on a perfectly good platform.
        boolean nearBuild = state == State.MOVING_BUILD_STEP && buildTarget != null
                && CitizenBlocks.inReach(citizen, buildTarget.pos());
        boolean nearGather = (state == State.MOVING_GATHER || state == State.MOVING_BLOCK)
                && targetBlock != null
                && citizen.distanceToSqr(Vec3.atCenterOf(targetBlock)) <= 20.0D;
        if (closeEnough || nearBuild || nearGather || nearPickup) {
            citizen.getNavigation().stop();
            arrive(level, town);
            return;
        }
        travelTicks++;
        if (citizen.horizontalCollision) {
            clearSoftBlockers(level);
            citizen.getJumpControl().jump();
        }
        if (travelTicks % 20 == 0) {
            // Chasing a drop that cannot be reached should cost seconds, not the full walk
            // budget: the old 900-tick wait made a sealed interior block the worker for 45s.
            int walkLimit = state == State.MOVING_PICKUP ? 320 : 900;
            if (travelTicks > walkLimit) {
                fail("寻路超时");
                return;
            }
            double moved = citizen.position().distanceToSqr(lastPosition);
            lastPosition = citizen.position();
            // Per-sample jitter (bumping a block, sidestep attempts) can keep the 20-tick
            // movement above the stall threshold while the citizen makes no net progress
            // toward the target. Closing distance is tracked over a 60-tick window so a
            // worker that ends up one block short of its stand still retries/gives up.
            double toTarget = Math.sqrt(citizen.distanceToSqr(
                    target.getX() + 0.5D, target.getY(), target.getZ() + 0.5D));
            if (bestDistance == Double.MAX_VALUE || toTarget < bestDistance - 1.0D) {
                bestDistance = toTarget;
                bestDistanceTick = travelTicks;
            }
            boolean noNetProgress = travelTicks - bestDistanceTick >= 60;
            boolean stalled = moved < 0.16D || noNetProgress;
            if (stalled) {
                clearSoftBlockers(level);
            }
            boolean retryTarget = fetching || state == State.MOVING_GATHER || state == State.MOVING_BLOCK
                    || state == State.MOVING_BUILD_STEP || state == State.MOVING_SCOUT;
            switch (progress.sample(stalled, retryTarget)) {
                case SIDESTEP -> {
                    if (trySidestep(level)) {
                        return;
                    }
                }
                case REPATH -> {
                    repath(level);
                    return;
                }
                case RETRY_TARGET -> {
                    if (fetching) {
                        skipFetchSource(level);
                        return;
                    }
                    BlockPos block = switch (state) {
                        case MOVING_BUILD_STEP -> buildTarget == null ? null : buildTarget.pos();
                        case MOVING_SCOUT -> null;
                        default -> targetBlock;
                    };
                    // approachBlock owns the per-block retry count.
                    if (block == null || !approachBlock(level, block, state)) {
                        giveUpStep(level, town, "走了半天没靠近，先放下这个目标");
                    }
                    return;
                }
                case CONTINUE -> { }
            }
        }
        boolean navDone = citizen.getNavigation().isDone();
        if (travelTicks % 40 == 0 || navDone) {
            repath(level);
        }
    }

    private void arrive(ServerLevel level, Town town) {
        if (clearingBlock && buildTarget != null && buildTarget.doorLower() && targetBuilding != null) {
            // The blueprint only owns the lower door half; the upper half can be terrain that
            // keeps the room sealed. Clear it now that we stand next to the doorway.
            BlockPos above = buildTarget.pos().above();
            BlockState upper = level.getBlockState(above);
            if (!upper.isAir() && !upper.canBeReplaced()
                    && !(upper.getBlock() instanceof net.minecraft.world.level.block.DoorBlock)) {
                beginBreak(level, above, true);
                return;
            }
        }
        switch (state) {
            case MOVING_EAT -> eatAtDestination(level, town);
            case MOVING_SLEEP -> {
                releaseClaims(town);
                state = State.SLEEPING;
                actionTicks = 0;
                citizen.getNavigation().stop();
                if (sleepBed != null && level.getBlockState(sleepBed).getBlock() instanceof BedBlock) {
                    try {
                        citizen.startSleeping(sleepBed);
                        citizen.setActivity("睡在床上");
                    } catch (Exception ignored) {
                        citizen.setActivity("在床边休息");
                    }
                } else {
                    citizen.setActivity("睡觉中");
                }
            }
            case MOVING_WORK -> {
                if (targetBuilding == null) {
                    state = State.IDLE;
                    return;
                }
                state = State.WORKING;
                workCooldown = 0;
            }
            case MOVING_HAUL_PICKUP -> {
                if (targetBuilding == null) {
                    state = State.IDLE;
                    return;
                }
                SupplyRequest pickupReq = findSupplyRequest(town, supplyRequestId);
                int total = 0;
                List<Container> containers = TownStorage.containersFor(level, targetBuilding);
                for (Container container : containers) {
                    for (int i = 0; i < container.getContainerSize(); i++) {
                        ItemStack stack = container.getItem(i);
                        if (stack.isEmpty()) {
                            continue;
                        }
                        if (pickupReq != null && pickupReq.outputItem != null) {
                            ResourceLocation sid = BuiltInRegistries.ITEM.getKey(stack.getItem());
                            if (sid == null || !pickupReq.outputItem.equals(sid.toString())) {
                                continue;
                            }
                        }
                        ItemStack taken = container.removeItem(i, stack.getCount());
                        container.setChanged();
                        ItemStack leftover = citizen.addItem(taken);
                        if (!leftover.isEmpty()) {
                            TownStorage.insert(List.of(container), leftover);
                        }
                        total += taken.getCount() - leftover.getCount();
                        if (inventoryCount() >= 32) {
                            break;
                        }
                    }
                    if (inventoryCount() >= 32) {
                        break;
                    }
                }
                if (total > 0) {
                    TownManager.addContribution(town, citizen, total);
                }
                if (pickupReq != null && total > 0) {
                    pickupReq.status = SupplyRequest.Status.DONE;
                }
                supplyDeliverToWorkplace = false;
                if (!deliverCarried(level, town)) {
                    citizen.setActivity("没有可用仓库或工地箱，货物暂存在身上");
                    state = State.IDLE;
                }
            }
            case MOVING_HAUL_DROP -> {
                int total = 0;
                List<Container> dest;
                if (deliverToSite && targetBuilding != null) {
                    Container chest = TownStorage.siteContainer(level, targetBuilding);
                    dest = chest == null ? TownStorage.warehouseContainers(level, town) : List.of(chest);
                } else if (supplyDeliverToWorkplace && targetBuilding != null) {
                    dest = TownStorage.containersFor(level, targetBuilding);
                } else {
                    dest = TownStorage.warehouseContainers(level, town);
                }
                for (int i = 0; i < citizen.inventory().getContainerSize(); i++) {
                    ItemStack stack = citizen.inventory().getItem(i);
                    if (stack.isEmpty()) {
                        continue;
                    }
                    ItemStack taken = citizen.inventory().removeItem(i, stack.getCount());
                    int leftover = TownStorage.insert(dest, taken);
                    if (leftover > 0) {
                        citizen.inventory().setItem(i, taken.copyWithCount(leftover));
                    }
                    total += taken.getCount() - leftover;
                }
                if (total > 0) {
                    TownManager.addContribution(town, citizen, total);
                }
                if (supplyDeliverToWorkplace) {
                    SupplyRequest req = findSupplyRequest(town, supplyRequestId);
                    if (req != null) {
                        req.status = SupplyRequest.Status.PRODUCING;
                    }
                    citizen.setActivity("已送达工位原料 ×" + total);
                    supplyDeliverToWorkplace = false;
                    deliverToSite = false;
                    supplyRequestId = null;
                } else {
                    citizen.setActivity(deliverToSite ? "已送到工地箱" : "已完成一次搬运");
                    deliverToSite = false;
                    supplyRequestId = null;
                }
                TownManager.markDirty(level);
                state = State.IDLE;
                decisionCooldown = 40;
            }
            case MOVING_WANDER -> {
                state = State.WANDERING;
                actionTicks = 60 + random.nextInt(100);
                if (restOnNearbyBench(level)) {
                    citizen.setActivity("坐在广场休息");
                    citizen.adjustSatisfaction(1);
                } else if (nearLectern(level)) {
                    citizen.setActivity("查看告示");
                    citizen.adjustSatisfaction(1);
                } else if (nearMarket(level, town)) {
                    citizen.setActivity("逛市场");
                    citizen.adjustSatisfaction(1);
                } else if (nearPlayer(level)) {
                    citizen.setActivity("向路人问好");
                    citizen.adjustSatisfaction(1);
                } else if (nearScarecrow(level)) {
                    citizen.setActivity("看看稻草人");
                    citizen.adjustSatisfaction(1);
                } else {
                    citizen.setActivity(preferStreet(level, citizen.blockPosition()) ? "沿街散步" : "在城镇内闲逛");
                }
            }
            case MOVING_MATERIALS -> {
                if (craftRecipe == null || craftingTable == null) {
                    state = State.IDLE;
                    return;
                }
                if (!CitizenTools.withdrawIngredients(level, town, citizen, craftRecipe)) {
                    citizen.setActivity("仓库材料不足，无法合成工具");
                    state = State.IDLE;
                    decisionCooldown = 100;
                    return;
                }
                if (startTravel(level, craftingTable, State.MOVING_CRAFT)) {
                    citizen.setActivity("材料已取，前往工作台");
                } else {
                    state = State.IDLE;
                }
            }
            case MOVING_CRAFT -> {
                if (craftRecipe == null) {
                    if (pendingBuildItem != null) {
                        int stepped = MaterialGatherer.advanceInventorySteps(citizen, pendingBuildItem);
                        if (stepped == 2) {
                            decisionCooldown = 70;
                            citizen.setActivity("在工作台旁熔炼 " + shortName(pendingBuildItem));
                        } else {
                            citizen.setActivity("在工作台处理 " + shortName(pendingBuildItem));
                        }
                    }
                    state = State.IDLE;
                    decisionCooldown = 10;
                    return;
                }
                if (citizen.distanceToSqr(Vec3.atCenterOf(craftingTable)) > 64.0D) {
                    citizen.setActivity("距离工作台太远");
                    state = State.IDLE;
                    decisionCooldown = 40;
                    return;
                }
                boolean crafted = CitizenTools.craft(citizen, craftRecipe);
                if (!crafted) {
                    citizen.setActivity("合成失败：材料不足");
                }
                craftRecipe = null;
                state = State.IDLE;
                decisionCooldown = 10;
            }
            case MOVING_GATHER -> {
                if (escapeHole(level)) {
                    return;
                }
                if (targetBlock == null || pendingBuildItem == null) {
                    state = State.IDLE;
                    return;
                }
                BlockState at = level.getBlockState(targetBlock);
                MaterialGatherer.Spec spec = MaterialGatherer.resolve(pendingBuildItem);
                if (spec == null || !MaterialGatherer.matchesGatherBlock(at, spec, pendingBuildItem)) {
                    citizen.setActivity("目标资源已消失");
                    targetBlock = null;
                    pendingBuildItem = null;
                    state = State.IDLE;
                    decisionCooldown = 15;
                    return;
                }
                if (!CitizenBlocks.inReach(citizen, targetBlock)) {
                    BlockPos leaf = CitizenBlocks.blockingLeaf(citizen, targetBlock);
                    if (leaf != null) {
                        if (leafClears >= 12) {
                            // 连续清了很多片树叶还是够不到：目标多半长在够不着的地方，换目标。
                            banGather(targetBlock);
                            giveUpStep(level, town, "树叶太多够不着，先换个目标");
                            targetBlock = null;
                            return;
                        }
                        leafClears++;
                        keptGather = targetBlock;
                        beginBreak(level, leaf, false);
                        citizen.setActivity("先清掉挡住的树叶");
                        return;
                    }
                    if (approachBlock(level, targetBlock, State.MOVING_GATHER)) {
                        return;
                    }
                    BlockPos hands = nearestInReach(level, town, pendingBuildItem);
                    if (hands != null) {
                        targetBlock = hands;
                        approachFails = 0;
                        beginBreak(level, hands, false);
                        citizen.setActivity("采集 " + shortName(pendingBuildItem));
                        return;
                    }
                    if (approachFails <= 4) {
                        trySidestep(level);
                        citizen.setActivity("换个站位再采 " + shortName(pendingBuildItem));
                        return;
                    }
                    banGather(targetBlock);
                    giveUpStep(level, town, shortName(pendingBuildItem) + " 暂时够不到，先做别的");
                    targetBlock = null;
                    return;
                }
                if (spec.tool() == MaterialGatherer.ToolNeed.PICKAXE
                        && !(citizen.getMainHandItem().getItem() instanceof PickaxeItem)
                        && !CitizenTools.equipFromInventory(citizen, CitizenTools.Kind.PICKAXE)) {
                    citizen.setActivity("挖石头需要镐");
                    state = State.IDLE;
                    decisionCooldown = 20;
                    return;
                }
                beginBreak(level, targetBlock, false);
            }
            case MOVING_SCOUT -> {
                if (scanOutward(level, town)) {
                    return;
                }
                String looking = scoutItem == null ? pendingBuildItem : scoutItem;
                BlockPos found = looking == null ? null
                        : MaterialGatherer.findTarget(level, town, looking, citizen.blockPosition(), 28);
                if (found != null) {
                    town.rememberScout(found);
                    scoutTries = 0;
                    startGather(level, town, looking, pendingBuildItem, targetBuilding);
                    return;
                }
                if (!startScout(level, town, looking, pendingBuildItem, targetBuilding)) {
                    state = State.IDLE;
                    decisionCooldown = 40;
                }
            }
            case MOVING_PICKUP -> {
                // Walked to the drop but it is still lying there (inside a block, on a
                // ledge, ghost item): stop re-targeting the same UUID for a while so the
                // worker goes back to real work instead of ping-ponging on it.
                if (pickupDropId != null) {
                    failedDropId = pickupDropId;
                    failedDropUntil = level.getGameTime() + 1200L;
                }
                pickupDropId = null;
                state = State.IDLE;
                decisionCooldown = 5;
            }
            case MOVING_BUILD_FETCH -> {
                if (pendingBuildItem == null || fetchSource == null) {
                    abandonBuildFetch("取货任务已取消");
                    return;
                }
                int fetchCount = ConstructionManager.fetchCount(
                        targetBuilding, citizen.getUUID(), pendingBuildItem, level.getGameTime());
                if (fetchCount <= 0) {
                    // The claim expired or the work order moved on: drop the stale fetch
                    // without touching the hand, the stock or the supply chain.
                    abandonBuildFetch("取货任务已失效，重新决策");
                    return;
                }
                Container source = activeBuildFetchContainer(level, town);
                if (source == null) {
                    abandonBuildFetch("原取货容器已失效，重新决策");
                    return;
                }
                if (!CitizenBlocks.inReach(citizen, fetchSource.pos())) {
                    abandonBuildFetch("没走到原取货容器，重新决策");
                    return;
                }
                if (TownStorage.count(List.of(source), pendingBuildItem) <= 0) {
                    abandonBuildFetch("原取货容器已空，重新决策");
                    return;
                }
                if (!citizen.getMainHandItem().isEmpty()) {
                    stowHeld(level, town);
                    if (!citizen.getMainHandItem().isEmpty()) {
                        abandonBuildFetch("背包已满，取不了建材");
                        return;
                    }
                }
                // Keep any surplus that cannot enter the backpack in the same hand stack.
                int want = Math.min(fetchCount, backpackRoomFor(pendingBuildItem));
                if (want <= 0) {
                    abandonBuildFetch("背包装不下更多建材");
                    return;
                }
                boolean fromSite = fetchSource.siteChest();
                ItemStack taken = TownStorage.fetchFrom(source, pendingBuildItem, want);
                if (taken.isEmpty()) {
                    abandonBuildFetch("原取货容器已空，重新决策");
                    return;
                }
                ItemStack hand = taken.copyWithCount(1);
                if (taken.getCount() > 1) {
                    ItemStack surplus = taken.copyWithCount(taken.getCount() - 1);
                    ItemStack leftover = citizen.addItem(surplus);
                    if (!leftover.isEmpty()) {
                        hand.grow(leftover.getCount());
                    }
                }
                citizen.setMainHandItem(hand);
                citizen.setActivity((fromSite ? "从工地箱取出 " : "从仓库箱取出 ")
                        + shortName(pendingBuildItem) + " ×" + taken.getCount());
                pendingBuildItem = null;
                fetchSource = null;
                state = State.IDLE;
                decisionCooldown = 0;
            }
            case MOVING_BUILD_STEP -> {
                if (targetBuilding == null || buildTarget == null) {
                    state = State.IDLE;
                    return;
                }
                if (!checkBuildTarget(level, town)) {
                    return;
                }
                ItemStack held = citizen.getMainHandItem();
                ResourceLocation needed = ResourceLocation.tryParse(buildTarget.itemId());
                BlockState occupied = level.getBlockState(buildTarget.pos());
                boolean wrongBlock = !occupied.isAir() && !occupied.canBeReplaced()
                        && !TownStructures.equivalent(occupied, buildTarget.state());
                if (held.isEmpty() || needed == null || !BuiltInRegistries.ITEM.getKey(held.getItem()).equals(needed)) {
                    if (!wrongBlock) {
                        citizen.setActivity("手中建材丢失，回去重新领取");
                        state = State.IDLE;
                        decisionCooldown = 20;
                        return;
                    }
                    // 清障不需要材料：先把挡路的方块挖掉，再回去领料。
                    // 被关在门未装好的工地里时，这是唯一能打通去工地箱路线的做法。
                }
                if (!CitizenBlocks.inReach(citizen, buildTarget.pos())) {
                    if (!approachBlock(level, buildTarget.pos(), State.MOVING_BUILD_STEP)) {
                        giveUpStep(level, town, "几次都靠不近，先放下这一格");
                    }
                    return;
                }
                BlockState there = level.getBlockState(buildTarget.pos());
                if (!TownStructures.equivalent(there, buildTarget.state()) && !there.isAir() && !there.canBeReplaced()) {
                    beginBreak(level, buildTarget.pos(), true);
                    return;
                }
                placeBuildStep(level, town, held);
            }
            case MOVING_BLOCK -> {
                if (targetBlock == null) {
                    state = State.IDLE;
                    return;
                }
                BlockState stateAtBlock = level.getBlockState(targetBlock);
                if (blockAction == BlockAction.MINE && (!TownManager.isMineableOre(stateAtBlock)
                        || TownStructures.isProtectedMineBlock(stateAtBlock))) {
                    state = State.IDLE;
                    decisionCooldown = 10;
                    return;
                }
                if (blockAction == BlockAction.LUMBER && !TownManager.isLog(stateAtBlock)) {
                    state = State.IDLE;
                    decisionCooldown = 10;
                    return;
                }
                if (blockAction == BlockAction.PLACE_CHEST || blockAction == BlockAction.PLACE_TABLE
                        || blockAction == BlockAction.PLACE_FURNACE) {
                    if (CitizenBlocks.inReach(citizen, targetBlock)) {
                        placeCarriedBlock(level, town);
                        return;
                    }
                    if (!approachBlock(level, targetBlock, State.MOVING_BLOCK)) {
                        reachAttempts += 10;
                    } else {
                        reachAttempts++;
                    }
                    if (reachAttempts > 10) {
                        BlockPos near = findPlaceSpot(level, citizen.blockPosition().above());
                        if (near != null && !near.equals(targetBlock)) {
                            targetBlock = near;
                            reachAttempts = 0;
                            approachFails = 0;
                            startTravelToBlock(level, near, blockAction, citizen.activity());
                        } else {
                            giveUpStep(level, town, "几次都靠不近，先换一个目标");
                            targetBlock = null;
                            reachAttempts = 0;
                        }
                    }
                    return;
                }
                reachAttempts = 0;
                if (!CitizenBlocks.inReach(citizen, targetBlock)) {
                    if (!approachBlock(level, targetBlock, State.MOVING_BLOCK)) {
                        giveUpStep(level, town, "几次都靠不近，先换一个目标");
                        targetBlock = null;
                    }
                    return;
                }
                beginBreak(level, targetBlock, false);
            }
            case MOVING_DEPOSIT -> {
                if (targetBuilding == null) {
                    targetBuilding = town.warehouse();
                }
                int total = depositInventory(level, town, targetBuilding);
                TownManager.addContribution(town, citizen, total);
                citizen.setActivity("存入 " + total + " 件产出");
                tripCount = 0;
                TownManager.markDirty(level);
                state = State.IDLE;
                decisionCooldown = 20;
            }
            case MOVING_MERCHANT_PICKUP -> {
                int taken = merchantPickupGoods(level, town);
                BuildingInstance market = town.market();
                if (market != null && startTravel(level, market.corePos(), State.MOVING_MERCHANT_DROP)) {
                    citizen.setActivity("携带 " + taken + " 件商品前往市场");
                } else {
                    state = State.IDLE;
                }
            }
            case MOVING_MERCHANT_DROP -> {
                int moved = depositInventory(level, town, town.market());
                TownManager.addContribution(town, citizen, moved);
                int money = merchantPickupMoney(level, town);
                BuildingInstance warehouse = town.warehouse();
                if (warehouse != null && startTravel(level, warehouse.corePos(), State.MOVING_MERCHANT_BANK)) {
                    citizen.setActivity("带 " + money + " 个货币回仓库");
                } else {
                    state = State.IDLE;
                }
            }
            case MOVING_MERCHANT_BANK -> {
                int total = com.civitas.town.Banknotes.moveStacks(List.of(citizen.inventory()),
                        TownStorage.warehouseContainers(level, town), 8);
                TownManager.addContribution(town, citizen, total);
                citizen.setActivity("货款已入库 " + total + " 元");
                TownManager.markDirty(level);
                state = State.IDLE;
                decisionCooldown = 40;
            }
            default -> state = State.IDLE;
        }
    }

    private int merchantPickupGoods(ServerLevel level, Town town) {
        int total = 0;
        for (String item : com.civitas.town.MarketManager.goods()) {
            if (inventoryCount() >= 24) {
                break;
            }
            int stock = com.civitas.town.MarketManager.stock(level, town, item);
            int target = CivitasData.rules().marketTargetStock();
            int need = Math.min(target - stock, 4);
            if (need <= 0) {
                continue;
            }
            ItemStack stack = TownStorage.extract(TownStorage.warehouseContainers(level, town), item, need);
            if (stack.isEmpty()) {
                continue;
            }
            ItemStack leftover = citizen.addItem(stack);
            int moved = stack.getCount() - leftover.getCount();
            total += moved;
            if (!leftover.isEmpty()) {
                TownStorage.insert(TownStorage.warehouseContainers(level, town), leftover);
            }
        }
        return total;
    }

    private int merchantPickupMoney(ServerLevel level, Town town) {
        return com.civitas.town.Banknotes.moveStacks(TownStorage.marketContainers(level, town),
                List.of(citizen.inventory()), 4);
    }

    private static int burn(int ticks) {
        return Math.max(0, ticks - com.civitas.Civitas.DEV_SPEED);
    }

    private boolean keepOnPerson(ItemStack stack) {
        if (stack.isEmpty()) {
            return true;
        }
        if (stack.getItem() instanceof AxeItem || stack.getItem() instanceof PickaxeItem
                || stack.getItem() instanceof HoeItem || stack.getItem() instanceof ShovelItem) {
            return true;
        }
        ResourceLocation id = BuiltInRegistries.ITEM.getKey(stack.getItem());
        return id != null && CivitasData.rules().isFood(id.toString());
    }

    private boolean takeSiteTool(ServerLevel level, Town town, CitizenTools.Kind kind) {
        for (BuildingInstance building : town.buildings.values()) {
            Container chest = TownStorage.siteContainer(level, building);
            if (chest == null) {
                continue;
            }
            for (int i = 0; i < chest.getContainerSize(); i++) {
                ItemStack stack = chest.getItem(i);
                boolean match = switch (kind) {
                    case HOE -> stack.getItem() instanceof HoeItem;
                    case PICKAXE -> stack.getItem() instanceof PickaxeItem;
                    case AXE -> stack.getItem() instanceof AxeItem;
                };
                if (!match) {
                    continue;
                }
                ItemStack taken = chest.removeItem(i, 1);
                chest.setChanged();
                if (!citizen.getMainHandItem().isEmpty()) {
                    ItemStack previousHand = citizen.getMainHandItem().copy();
                    citizen.setMainHandItem(ItemStack.EMPTY);
                    storeOrDrop(level, previousHand);
                }
                citizen.setMainHandItem(taken);
                citizen.setActivity("从工地箱拿起工具");
                return true;
            }
        }
        return false;
    }

    /** Empty-handed opening: chop, craft a table, craft a chest, set it outside the hoarding. */
    private boolean bootstrapSite(ServerLevel level, Town town) {
        BuildingInstance site = null;
        for (BuildingInstance building : town.buildingList()) {
            if (building.type() == null) {
                continue;
            }
            if (building.status == BuildingStatus.COMPLETE || building.status == BuildingStatus.ACTIVE) {
                continue;
            }
            SitePlots.adoptChest(level, building);
            if (!building.hasSiteChest) {
                if (reachableAnchor(level, SitePlots.chestAnchor(level, building)) == null) {
                    continue;
                }
                site = building;
                break;
            }
        }
        if (site == null) {
            return false;
        }
        targetBuilding = site;
        if (citizen.countItem("minecraft:chest") > 0) {
            BlockPos anchor = reachableAnchor(level, SitePlots.chestAnchor(level, site));
            if (anchor == null) {
                citizen.setActivity("工地入口够不着");
                decisionCooldown = 60;
                return false;
            }
            targetBlock = anchor;
            blockAction = BlockAction.PLACE_CHEST;
            return startTravelToBlock(level, anchor, BlockAction.PLACE_CHEST, "去工地入口放置箱子");
        }
        String planks = SitePlots.preferredPlanks(town);
        if (citizen.countItem(planks) < 4) {
            for (String alt : List.of("minecraft:oak_planks", "minecraft:spruce_planks", "minecraft:birch_planks")) {
                if (citizen.countItem(alt) >= 4) {
                    planks = alt;
                    break;
                }
            }
        }
        long now = level.getGameTime();
        int placedTables = com.civitas.city.SiteBoard.countTables(level, site, 16);
        BlockPos sharedTable = SitePlots.findWorkBlock(level, site, Blocks.CRAFTING_TABLE, 16);
        if (sharedTable == null && placedTables > 0) {
            sharedTable = site.corePos();
        }
        int myTables = com.civitas.city.SiteBoard.held(citizen, "minecraft:crafting_table");
        if (placedTables > 0 && myTables > 0) {
            stowHeld(level, town);
            citizen.setActivity("工地已有工作台，多余的留在背包");
            decisionCooldown = 20;
        } else if (placedTables == 0 && myTables > 0) {
            if (!com.civitas.city.SiteBoard.claim(site, "place_table", citizen.getUUID(), now, 200L)) {
                citizen.setActivity("等别人放下唯一的工作台");
                decisionCooldown = 20;
                return true;
            }
            BlockPos anchor = reachableAnchor(level, SitePlots.stationAnchor(level, site));
            if (anchor == null) {
                citizen.setActivity("工地工作台位够不着");
                decisionCooldown = 60;
                return true;
            }
            if (CitizenBlocks.inReach(citizen, anchor)) {
                targetBlock = anchor;
                targetBuilding = site;
                blockAction = BlockAction.PLACE_TABLE;
                placeCarriedBlock(level, town);
                return true;
            }
            targetBlock = anchor;
            blockAction = BlockAction.PLACE_TABLE;
            return startTravelToBlock(level, anchor, BlockAction.PLACE_TABLE, "去放下唯一的工作台");
        } else if (placedTables == 0 && citizen.countItem(planks) >= 4
                && com.civitas.city.SiteBoard.tablesInHands(town, level) == 0) {
            if (!com.civitas.city.SiteBoard.claim(site, "make_table", citizen.getUUID(), now, 80L)) {
                citizen.setActivity("等别人做好工作台");
                decisionCooldown = 20;
                return true;
            }
            citizen.swing(net.minecraft.world.InteractionHand.MAIN_HAND);
            if (MaterialGatherer.tryFieldCraft(citizen, "minecraft:crafting_table")) {
                citizen.setActivity("合成工作台");
                decisionCooldown = 15;
                return true;
            }
        }
        boolean nearTable = placedTables > 0 && (sharedTable == null
                || citizen.distanceToSqr(net.minecraft.world.phys.Vec3.atCenterOf(sharedTable)) < 36.0D
                || MaterialGatherer.nearBlock(citizen, Blocks.CRAFTING_TABLE, 6));
        if (citizen.countItem(planks) >= 8 && placedTables > 0) {
            if (!SitePlots.claimStation(site, citizen.getUUID(), now)) {
                citizen.setActivity("等别人用完工作台");
                decisionCooldown = 20;
                return true;
            }
            if (!nearTable && sharedTable != null) {
                pendingBuildItem = "minecraft:chest";
                craftingTable = sharedTable;
                craftRecipe = null;
                return startTravel(level, sharedTable, State.MOVING_CRAFT);
            }
            if (MaterialGatherer.tryFieldCraft(citizen, "minecraft:chest")) {
                citizen.setActivity("合成工地箱");
                decisionCooldown = 10;
                return true;
            }
        }
        boolean needPlanks = citizen.countItem(planks) < 8 && citizen.countItem("minecraft:oak_planks") < 8;
        boolean hasLog = citizen.countItem(SitePlots.preferredLog(town)) > 0
                || citizen.countItem("minecraft:oak_log") > 0;
        if (needPlanks && hasLog) {
            if (!com.civitas.city.SiteBoard.claim(site, "saw", citizen.getUUID(), now, 40L)) {
                citizen.setActivity("等别人锯完这批木板");
                decisionCooldown = 15;
                return true;
            }
            citizen.swing(net.minecraft.world.InteractionHand.MAIN_HAND);
            if (MaterialGatherer.tryFieldCraft(citizen, planks)) {
                citizen.setActivity("把原木锯成木板");
                decisionCooldown = 20;
                return true;
            }
            // 现场没有可锯的原木，或背包放不下木板：退避一轮，别在这里无限空转。
            citizen.setActivity("没有原木可锯");
            decisionCooldown = 40;
            return true;
        }
        String log = SitePlots.preferredLog(town);
        if (startGather(level, town, log, log, site)) {
            citizen.setActivity("空手去砍" + shortName(log));
            return true;
        }
        if (!log.equals("minecraft:oak_log") && startGather(level, town, "minecraft:oak_log", "minecraft:oak_log", site)) {
            return true;
        }
        return startScout(level, town, log, log, site);
    }

    private boolean ensureStation(ServerLevel level, Town town, BuildingInstance site, String itemId) {
        if (site != null && "minecraft:crafting_table".equals(itemId)) {
            BlockPos existing = SitePlots.findWorkBlock(level, site, Blocks.CRAFTING_TABLE, 12);
            if (existing != null) {
                pendingBuildItem = itemId;
                craftingTable = existing;
                craftRecipe = null;
                return startTravel(level, existing, State.MOVING_CRAFT);
            }
        }
        if (site != null && "minecraft:furnace".equals(itemId)) {
            int have = SitePlots.countWorkBlocks(level, site, Blocks.FURNACE, 12);
            boolean backlog = citizen.countItem("minecraft:raw_iron") > 0
                    || citizen.countItem("minecraft:raw_gold") > 0
                    || citizen.countItem("minecraft:sand") > 0;
            if (have >= 2 || (have >= 1 && !backlog)) {
                BlockPos existing = SitePlots.findWorkBlock(level, site, Blocks.FURNACE, 12);
                if (existing != null) {
                    return startTravel(level, existing, State.MOVING_CRAFT);
                }
                return false;
            }
        }
        if (citizen.countItem(itemId) > 0 && site != null) {
            BlockPos anchor = "minecraft:furnace".equals(itemId)
                    ? SitePlots.stationAnchor(level, site).relative(Direction.WEST)
                    : SitePlots.stationAnchor(level, site);
            BlockAction action = "minecraft:furnace".equals(itemId)
                    ? BlockAction.PLACE_FURNACE : BlockAction.PLACE_TABLE;
            targetBuilding = site;
            return startTravelToBlock(level, anchor, action, "放置" + shortName(itemId));
        }
        if (MaterialGatherer.tryFieldCraft(citizen, itemId)) {
            citizen.setActivity("合成" + shortName(itemId));
            decisionCooldown = 10;
            return true;
        }
        return false;
    }

    private boolean deliverCarried(ServerLevel level, Town town) {
        SupplyRequest req = findSupplyRequest(town, supplyRequestId);
        BuildingInstance site = req != null && req.siteId != null ? town.buildings.get(req.siteId) : null;
        if (site == null || !site.hasSiteChest) {
            site = null;
            for (BuildingInstance building : town.buildingList()) {
                if (building.hasSiteChest && building.status != BuildingStatus.COMPLETE
                        && building.status != BuildingStatus.ACTIVE) {
                    site = building;
                    break;
                }
            }
        }
        if (site != null && site.hasSiteChest) {
            deliverToSite = true;
            supplyDeliverToWorkplace = false;
            targetBuilding = site;
            if (startTravel(level, SitePlots.chestAnchor(level, site), State.MOVING_HAUL_DROP)) {
                citizen.setActivity("把材料送到工地箱");
                return true;
            }
        }
        BuildingInstance warehouse = town.warehouse();
        if (warehouse != null && startTravel(level, warehouse.corePos(), State.MOVING_HAUL_DROP)) {
            deliverToSite = false;
            citizen.setActivity("搬运入库：" + citizen.carriedSummary());
            return true;
        }
        return false;
    }

    private void finishGather(ServerLevel level, Town town) {
        if (targetBlock == null) {
            state = State.IDLE;
            return;
        }
        BlockState at = level.getBlockState(targetBlock);
        if (at.isAir()) {
            state = State.IDLE;
            targetBlock = null;
            return;
        }
        List<ItemStack> drops = Block.getDrops(at, level, targetBlock, level.getBlockEntity(targetBlock),
                citizen, citizen.getMainHandItem());
        level.destroyBlock(targetBlock, false);
        if (!(citizen.getMainHandItem().isEmpty())) {
            CitizenTools.damageTool(citizen, 1);
        }
        int stored = 0;
        for (ItemStack drop : drops) {
            if (drop.isEmpty()) {
                continue;
            }
            ItemStack converted = MaterialGatherer.convertTowardNeed(
                    pendingBuildItem == null ? "" : pendingBuildItem, drop);
            ItemStack leftover = citizen.addItem(converted);
            stored += converted.getCount() - (leftover.isEmpty() ? 0 : leftover.getCount());
            if (!leftover.isEmpty()) {
                Block.popResource(level, targetBlock, leftover);
            }
        }
        if (pendingBuildItem != null) {
            MaterialGatherer.advanceInventory(citizen, pendingBuildItem);
        }
        BuildingInstance dest = targetBuilding;
        if ((dest == null || !dest.hasSiteChest) && town != null) {
            for (BuildingInstance building : town.buildingList()) {
                if (building.hasSiteChest && building.status != BuildingStatus.COMPLETE) {
                    dest = building;
                    break;
                }
            }
        }
        if (inventoryCount() >= 8) {
            depositInventory(level, town, dest);
        }
        TownManager.addContribution(town, citizen, Math.max(1, stored));
        citizen.setActivity("采到材料");
        targetBlock = null;
        state = State.IDLE;
        decisionCooldown = 8;
        TownManager.markDirty(level);
    }

    /** 在锚点周围找一个能站立放置的格子（原地形可能被占或被挖空）。 */
    /** 锚点可达就用原锚点，否则在附近找一个能站住且看得见的格子。 */
    private BlockPos reachableAnchor(ServerLevel level, BlockPos anchor) {
        if (anchor == null) {
            return null;
        }
        if (findReachStand(level, anchor) != null) {
            return anchor;
        }
        return findPlaceSpot(level, anchor);
    }

    private BlockPos findPlaceSpot(ServerLevel level, BlockPos center) {
        for (int dy = 0; dy <= 2; dy++) {
            for (int dx = -3; dx <= 3; dx++) {
                for (int dz = -3; dz <= 3; dz++) {
                    BlockPos pos = center.offset(dx, dy, dz);
                    BlockState there = level.getBlockState(pos);
                    if (!there.isAir() && !there.canBeReplaced()) {
                        continue;
                    }
                    BlockPos below = pos.below();
                    if (level.getBlockState(below).isAir()
                            || !level.getBlockState(below).isFaceSturdy(level, below, Direction.UP)) {
                        continue;
                    }
                    if (findReachStand(level, pos) != null) {
                        return pos;
                    }
                }
            }
        }
        return null;
    }

    private void placeCarriedBlock(ServerLevel level, Town town) {
        if (targetBlock == null || targetBuilding == null) {
            state = State.IDLE;
            return;
        }
        String itemId = switch (blockAction) {
            case PLACE_CHEST -> "minecraft:chest";
            case PLACE_FURNACE -> "minecraft:furnace";
            default -> "minecraft:crafting_table";
        };
        BlockPos pos = targetBlock;
        BlockState there = level.getBlockState(pos);
        if (blockAction == BlockAction.PLACE_CHEST && there.is(Blocks.CHEST)) {
            SitePlots.rememberChest(targetBuilding, pos);
            citizen.setActivity("工地箱已就位");
            state = State.IDLE;
            decisionCooldown = 10;
            TownManager.markDirty(level);
            return;
        }
        if (!there.isAir() && !there.canBeReplaced()) {
            pos = pos.relative(Direction.NORTH);
            there = level.getBlockState(pos);
        }
        BlockPos belowCheck = pos.below();
        boolean standableSpot = (there.isAir() || there.canBeReplaced())
                && !level.getBlockState(belowCheck).isAir()
                && level.getBlockState(belowCheck).isFaceSturdy(level, belowCheck, Direction.UP);
        if (!standableSpot) {
            BlockPos alt = findPlaceSpot(level, targetBlock);
            if (alt != null) {
                targetBlock = alt;
                pos = alt;
                there = level.getBlockState(pos);
                belowCheck = pos.below();
                standableSpot = true;
            }
        }
        if (!standableSpot) {
            citizen.setActivity("放置点被挡住，换个位置");
            state = State.IDLE;
            decisionCooldown = 20;
            return;
        }
        if (!CitizenBlocks.inReach(citizen, pos)) {
            targetBlock = pos;
            if (!approachBlock(level, pos, State.MOVING_BLOCK)) {
                giveUpStep(level, town, "放不下去，先放下这个工作台");
            }
            return;
        }
        BlockPos below = pos.below();
        if (level.getBlockState(below).isAir() || !level.getBlockState(below).isFaceSturdy(level, below, Direction.UP)) {
            citizen.setActivity("放置点不稳，换个位置");
            state = State.IDLE;
            decisionCooldown = 20;
            return;
        }
        if (!there.isAir() && !there.canBeReplaced()) {
            citizen.setActivity("放置点被挡住");
            state = State.IDLE;
            decisionCooldown = 20;
            return;
        }
        if (citizen.countItem(itemId) <= 0) {
            state = State.IDLE;
            decisionCooldown = 10;
            return;
        }
        ItemStack shown = citizen.removeItem(itemId, 1);
        citizen.setMainHandItem(shown);
        BlockState placing;
        if (blockAction == BlockAction.PLACE_CHEST) {
            Direction out = TownStructures.doorFacing(targetBuilding.facing);
            placing = Blocks.CHEST.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.ChestBlock.FACING, out.getOpposite())
                    .setValue(net.minecraft.world.level.block.ChestBlock.TYPE,
                            net.minecraft.world.level.block.state.properties.ChestType.SINGLE);
        } else if (blockAction == BlockAction.PLACE_FURNACE) {
            placing = Blocks.FURNACE.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.FurnaceBlock.FACING, Direction.NORTH);
        } else {
            placing = Blocks.CRAFTING_TABLE.defaultBlockState();
        }
        if (!CitizenBlocks.place(level, citizen, pos, placing)) {
            citizen.addItem(shown);
            citizen.setActivity("放不下去");
            state = State.IDLE;
            decisionCooldown = 15;
            return;
        }
        if (blockAction == BlockAction.PLACE_CHEST) {
            SitePlots.rememberChest(targetBuilding, pos);
            citizen.setActivity("放好了工地箱");
        } else if (blockAction == BlockAction.PLACE_FURNACE) {
            citizen.setActivity("放好了熔炉");
        } else {
            citizen.setActivity("放好了工作台");
        }
        TownManager.markDirty(level);
        state = State.IDLE;
        decisionCooldown = 10;
    }

    private BlockPos nearbyRoad(ServerLevel level, int x, int z) {
        BlockPos best = null;
        for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                int ground = TownStructures.surfaceBlockY(level, x + dx, z + dz);
                BlockState state = level.getBlockState(new BlockPos(x + dx, ground, z + dz));
                if (state.is(Blocks.DIRT_PATH) || state.is(Blocks.GRAVEL) || state.is(Blocks.STONE_BRICKS)
                        || state.is(Blocks.COBBLESTONE)) {
                    best = new BlockPos(x + dx, ground, z + dz);
                    if (state.is(Blocks.DIRT_PATH) || state.is(Blocks.GRAVEL)) {
                        return best;
                    }
                }
            }
        }
        return best;
    }

    private int depositInventory(ServerLevel level, Town town, BuildingInstance building) {
        List<Container> first = new ArrayList<>();
        if (building != null) {
            Container chest = TownStorage.siteContainer(level, building);
            if (chest != null) {
                first.add(chest);
            }
            first.addAll(TownStorage.containersFor(level, building));
        }
        List<Container> warehouse = TownStorage.warehouseContainers(level, town);
        int total = 0;
        for (int i = 0; i < citizen.inventory().getContainerSize(); i++) {
            ItemStack stack = citizen.inventory().getItem(i);
            if (stack.isEmpty() || keepOnPerson(stack)) {
                continue;
            }
            ItemStack taken = citizen.inventory().removeItem(i, stack.getCount());
            int leftover = TownStorage.insert(first, taken);
            if (leftover > 0) {
                leftover = TownStorage.insert(warehouse, taken.copyWithCount(leftover));
            }
            if (leftover > 0) {
                citizen.inventory().setItem(i, taken.copyWithCount(leftover));
            }
            total += taken.getCount() - leftover;
        }
        return total;
    }

    /** Keep materials in the site chest or the backpack. Never throw them on the ground. */
    private void releaseHeld(ServerLevel level, Town town) {
        stowHeld(level, town);
    }

    private void stowHeld(ServerLevel level, Town town) {
        ItemStack held = citizen.getMainHandItem();
        if (held.isEmpty()) {
            return;
        }
        citizen.setMainHandItem(ItemStack.EMPTY);
        if (targetBuilding != null && targetBuilding.hasSiteChest) {
            var chest = TownStorage.siteContainer(level, targetBuilding);
            if (chest != null) {
                int left = TownStorage.insert(java.util.List.of(chest), held);
                if (left <= 0) {
                    return;
                }
                held = held.copyWithCount(left);
            }
        }
        ItemStack rest = citizen.addItem(held);
        if (!rest.isEmpty()) {
            citizen.setMainHandItem(rest);
        }
    }

    private void giveUpStep(ServerLevel level, Town town, String why) {
        if (state == State.MOVING_BUILD_STEP && target != null) {
            standBan.put(target.asLong(), level.getGameTime() + 1200L);
        }
        // A worker that cannot reach a build cell may simply be walled inside by still-blocked
        // blueprint cells (typically the door hole). Digging that cell needs no material and is
        // the only way out, so try it before parking the step.
        if (targetBuilding != null && citizen != null
                && (targetBuilding.status == BuildingStatus.CONSTRUCTION
                || targetBuilding.status == BuildingStatus.UPGRADING)
                && openPathToSite(level, targetBuilding)) {
            citizen.setActivity("通道被堵，先挖开挡路的方块");
            return;
        }
        stowHeld(level, town);
        if (targetBuilding != null && citizen != null) {
            targetBuilding.taskOwner.entrySet().removeIf(entry -> citizen.getUUID().equals(entry.getValue()));
        }
        if (targetBlock != null) {
            banGather(targetBlock);
        }
        if (targetBuilding != null && buildTarget != null && citizen != null) {
            ConstructionManager.noteUnreachable(targetBuilding, buildTarget.pos(), citizen.getUUID(),
                    level.getGameTime());
        }
        approachFails = 0;
        leafClears = 0;
        breakForPlace = false;
        clearingBlock = false;
        buildTarget = null;
        targetBlock = null;
        keptGather = null;
        state = State.IDLE;
        decisionCooldown = 5;
        citizen.setActivity(why);
    }

    // ------------------------------------------------------------------
    // Working at the farm
    // ------------------------------------------------------------------

    private void work(ServerLevel level, Town town) {
        if (targetBuilding == null) {
            state = State.IDLE;
            return;
        }
        JobType job = CivitasData.jobOrNull(citizen.jobId());
        if (job == null) {
            state = State.IDLE;
            return;
        }
        if (isNight(level.getDayTime()) && citizen.energy() < 35) {
            state = State.IDLE;
            decisionCooldown = 20;
            return;
        }
        if (citizen.hunger() < 25) {
            state = State.IDLE;
            decisionCooldown = 20;
            return;
        }
        switch (job.action()) {
            case FARM -> farmWork(level, town, job);
            default -> {
                state = State.IDLE;
                decisionCooldown = 20;
            }
        }
    }

    private void farmWork(ServerLevel level, Town town, JobType job) {
        if (workCooldown > 0) {
            workCooldown = burn(workCooldown);
            return;
        }
        BuildingType type = targetBuilding.type();
        if (targetBuilding.status != BuildingStatus.COMPLETE || type == null) {
            state = State.IDLE;
            return;
        }
        if (!CitizenTools.holdingTool(citizen, CitizenTools.Kind.HOE)) {
            state = State.IDLE;
            return;
        }
        int produced = 0;
        List<Container> containers = TownStorage.containersFor(level, targetBuilding);
        for (Map.Entry<String, Integer> entry : job.produce().entrySet()) {
            ResourceLocation id = ResourceLocation.tryParse(entry.getKey());
            var item = id == null ? null : BuiltInRegistries.ITEM.get(id);
            if (item == null) {
                continue;
            }
            ItemStack stack = new ItemStack(item, entry.getValue());
            int leftover = TownStorage.insert(containers, stack);
            produced += entry.getValue() - leftover;
            if (leftover > 0) {
                ItemStack carried = citizen.addItem(stack.copyWithCount(leftover));
                if (!carried.isEmpty()) {
                    Block.popResource(level, citizen.blockPosition(), carried);
                }
            }
        }
        if (produced == 0) {
            ItemStack wheat = new ItemStack(net.minecraft.world.item.Items.WHEAT, 1);
            int leftover = TownStorage.insert(containers, wheat);
            produced = 1 - leftover;
        }
        CitizenTools.damageTool(citizen, 1);
        TownManager.addContribution(town, citizen, produced);
        citizen.adjustSatisfaction(1);
        workCooldown = job.workInterval();
        citizen.setActivity("在农田耕作，收获 " + produced + " 份进木桶");
        TownManager.markDirty(level);
    }

    private void sleeping(ServerLevel level, Town town) {
        if (!isNight(level.getDayTime()) && citizen.energy() > 35) {
            if (citizen.isSleeping()) {
                citizen.stopSleeping();
            }
            sleepBed = null;
            state = State.IDLE;
            decisionCooldown = 20;
            citizen.setActivity("起床");
            return;
        }
        if (sleepBed != null && !citizen.isSleeping()
                && level.getBlockState(sleepBed).getBlock() instanceof BedBlock
                && level.getBlockState(sleepBed).getValue(BedBlock.PART) == BedPart.FOOT) {
            try {
                citizen.startSleeping(sleepBed);
            } catch (Exception ignored) {
                // Stay resting beside the bed if the vanilla sleep entry rejects us.
            }
        }
        if (citizen.tickCount % 20 == 0) {
            citizen.setEnergy(citizen.energy() + 4);
            citizen.adjustSatisfaction(citizen.isSleeping() ? 2 : 1);
        }
        if (citizen.energy() >= 100 && isNight(level.getDayTime())) {
            citizen.setActivity(citizen.isSleeping() ? "睡在床上" : "睡觉中");
        }
    }






    private boolean nearPlayer(ServerLevel level) {
        return !level.getEntitiesOfClass(
                net.minecraft.server.level.ServerPlayer.class,
                citizen.getBoundingBox().inflate(4.0D),
                player -> !player.isSpectator()).isEmpty();
    }

    private boolean nearScarecrow(ServerLevel level) {
        BlockPos feet = citizen.blockPosition();
        for (int dx = -3; dx <= 3; dx++) {
            for (int dy = 0; dy <= 3; dy++) {
                for (int dz = -3; dz <= 3; dz++) {
                    if (level.getBlockState(feet.offset(dx, dy, dz)).is(Blocks.CARVED_PUMPKIN)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private boolean nearMarket(ServerLevel level, Town town) {
        BuildingInstance market = null;
        for (BuildingInstance building : town.buildings.values()) {
            if (building.status != BuildingStatus.COMPLETE) {
                continue;
            }
            BuildingType type = building.type();
            if (type != null && type.id().getPath().equals("market")) {
                market = building;
                break;
            }
        }
        if (market == null) {
            return false;
        }
        return citizen.blockPosition().closerThan(market.corePos(), 6.0D);
    }

    private boolean nearLectern(ServerLevel level) {
        BlockPos feet = citizen.blockPosition();
        for (int dx = -2; dx <= 2; dx++) {
            for (int dy = 0; dy <= 1; dy++) {
                for (int dz = -2; dz <= 2; dz++) {
                    if (level.getBlockState(feet.offset(dx, dy, dz)).getBlock() instanceof net.minecraft.world.level.block.LecternBlock) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private boolean restOnNearbyBench(ServerLevel level) {
        BlockPos feet = citizen.blockPosition();
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                BlockPos pos = feet.offset(dx, 0, dz);
                BlockState state = level.getBlockState(pos);
                if (!(state.getBlock() instanceof StairBlock)) {
                    continue;
                }
                if (!state.is(Blocks.OAK_STAIRS) && !state.is(Blocks.SPRUCE_STAIRS)
                        && !state.is(Blocks.BIRCH_STAIRS)) {
                    continue;
                }
                citizen.getNavigation().stop();
                return true;
            }
        }
        return false;
    }


    private boolean preferLit(ServerLevel level, BlockPos stand) {
        for (int dx = -2; dx <= 2; dx++) {
            for (int dy = 0; dy <= 2; dy++) {
                for (int dz = -2; dz <= 2; dz++) {
                    if (level.getBlockState(stand.offset(dx, dy, dz)).is(Blocks.LANTERN)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private boolean preferStreet(ServerLevel level, BlockPos stand) {
        BlockState below = level.getBlockState(stand.below());
        return below.is(Blocks.DIRT_PATH) || below.is(Blocks.STONE_BRICKS)
                || below.is(Blocks.STONE_BRICK_SLAB) || below.is(Blocks.COBBLESTONE);
    }

    private boolean startWander(ServerLevel level, Town town) {
        if (random.nextInt(5) == 0) {
            BuildingInstance hall = town.townHall();
            if (hall != null && hall.status == BuildingStatus.COMPLETE) {
                BlockPos lectern = TownStructures.findLectern(level, hall);
                BlockPos stand = lectern != null
                        ? findStandNear(level, lectern)
                        : findStandNear(level, hall.corePos());
                if (stand != null && startTravel(level, stand, State.MOVING_WANDER)) {
                    citizen.setActivity(lectern != null ? "去大厅看告示" : "去大厅转转");
                    return true;
                }
            }
        }
        for (int attempt = 0; attempt < 10; attempt++) {
            int radius;
            double angle;
            if (attempt < 3 && random.nextBoolean()) {
                // Often stroll toward the civic plaza first.
                radius = 1 + random.nextInt(4);
                angle = random.nextDouble() * Math.PI * 2.0D;
            } else {
                radius = 4 + random.nextInt(16);
                angle = random.nextDouble() * Math.PI * 2.0D;
            }
            int x = town.center.getX() + (int) Math.round(Math.cos(angle) * radius);
            int z = town.center.getZ() + (int) Math.round(Math.sin(angle) * radius);
            if (!level.hasChunkAt(new BlockPos(x, town.center.getY(), z))) {
                continue;
            }
            int y = TownStructures.surfaceY(level, x, z);
            BlockPos stand = findStandNear(level, new BlockPos(x, y, z));
            if (stand == null) {
                continue;
            }
            // Prefer paved streets / plaza for a lived-in town feel.
            if (attempt < 6 && !preferStreet(level, stand) && random.nextBoolean()) {
                continue;
            }
            // At night, prefer spots near lantern light.
            if (level.isNight() && attempt < 5 && !preferLit(level, stand) && random.nextBoolean()) {
                continue;
            }
            beginMove(level, stand, State.MOVING_WANDER);
            citizen.setActivity(level.isNight() && preferLit(level, stand) ? "沿灯散步"
                    : (preferStreet(level, stand) ? "沿街散步" : "在城镇内散步"));
            return true;
        }
        return false;
    }

    private BlockPos findStandNear(ServerLevel level, BlockPos center) {
        return findStand(level, center, 1, -2, false);
    }

    private BlockPos findStandNearBlock(ServerLevel level, BlockPos block) {
        return findStand(level, block, 3, -3, true);
    }

    /**
     * Pick a walkable cell near the destination. The scan starts at a stable
     * offset of this citizen's UUID so a crowd does not all claim the same tile.
     * Occupied tiles are skipped when another free tile exists.
     */
    private BlockPos findStand(ServerLevel level, BlockPos center, int maxDy, int minDy, boolean avoidExact) {
        if (!avoidExact) {
            for (int dy = maxDy; dy >= minDy; dy--) {
                BlockPos pos = center.offset(0, dy, 0);
                if (canStand(level, pos) && !occupiedByOther(level, pos)) {
                    return pos;
                }
            }
        }
        List<BlockPos> columns = new ArrayList<>();
        for (int radius = 1; radius <= 4; radius++) {
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    if (Math.abs(dx) != radius && Math.abs(dz) != radius) {
                        continue;
                    }
                    columns.add(new BlockPos(dx, 0, dz));
                }
            }
        }
        if (columns.isEmpty()) {
            return null;
        }
        int bias = Math.floorMod(citizen.getUUID().hashCode(), columns.size());
        BlockPos fallback = null;
        for (int i = 0; i < columns.size(); i++) {
            BlockPos delta = columns.get((i + bias) % columns.size());
            for (int dy = maxDy; dy >= minDy; dy--) {
                BlockPos pos = center.offset(delta.getX(), dy, delta.getZ());
                if (avoidExact && (pos.equals(center) || pos.equals(center.above()))) {
                    continue;
                }
                if (!canStand(level, pos)) {
                    continue;
                }
                if (fallback == null) {
                    fallback = pos;
                }
                if (!occupiedByOther(level, pos)) {
                    return pos;
                }
            }
        }
        return fallback;
    }

    private boolean canStand(ServerLevel level, BlockPos pos) {
        if (!level.isLoaded(pos)) {
            return false;
        }
        return bodyPassable(level.getBlockState(pos))
                && bodyPassable(level.getBlockState(pos.above()))
                && walkableFloor(level.getBlockState(pos.below()));
    }

    /** Feet/head space: air, plants, carpets, open doors — not solid walls. */
    private static boolean bodyPassable(BlockState state) {
        if (state.isAir()) {
            return true;
        }
        if (!state.getFluidState().isEmpty()) {
            return false;
        }
        Block block = state.getBlock();
        if (block instanceof DoorBlock || block instanceof FenceGateBlock || block instanceof LadderBlock) {
            return true;
        }
        if (block == Blocks.SHORT_GRASS || block == Blocks.TALL_GRASS || block == Blocks.FERN
                || block == Blocks.LARGE_FERN || block == Blocks.SNOW || block == Blocks.VINE
                || block == Blocks.TORCH || block == Blocks.WALL_TORCH || block == Blocks.REDSTONE_TORCH) {
            return true;
        }
        if (state.is(net.minecraft.tags.BlockTags.FLOWERS) || state.is(net.minecraft.tags.BlockTags.SAPLINGS)
                || state.is(net.minecraft.tags.BlockTags.WOOL_CARPETS)) {
            return true;
        }
        return !state.blocksMotion();
    }

    private static boolean walkableFloor(BlockState state) {
        if (state.isAir() || !state.getFluidState().isEmpty()) {
            return false;
        }
        if (state.is(net.minecraft.tags.BlockTags.LEAVES) || state.is(net.minecraft.tags.BlockTags.LOGS)
                || state.is(Blocks.CACTUS) || state.is(Blocks.MAGMA_BLOCK)) {
            return false;
        }
        Block block = state.getBlock();
        if (block instanceof net.minecraft.world.level.block.FenceBlock
                || block instanceof net.minecraft.world.level.block.WallBlock) {
            return false;
        }
        return state.isSolid() || block instanceof StairBlock
                || block instanceof net.minecraft.world.level.block.SlabBlock
                || state.is(Blocks.DIRT_PATH) || state.is(Blocks.FARMLAND);
    }

    /** Cut grass/flowers and open gates in front of a stuck citizen. */
    private void clearSoftBlockers(ServerLevel level) {
        BlockPos feet = citizen.blockPosition();
        Direction facing = citizen.getDirection();
        BlockPos[] spots = {
                feet, feet.above(), feet.relative(facing), feet.relative(facing).above(),
                feet.relative(facing).relative(facing)
        };
        for (BlockPos pos : spots) {
            BlockState state = level.getBlockState(pos);
            Block block = state.getBlock();
            if (block instanceof FenceGateBlock && !state.getValue(FenceGateBlock.OPEN)) {
                level.setBlock(pos, state.setValue(FenceGateBlock.OPEN, true), 3);
                continue;
            }
            if (block instanceof DoorBlock door && !door.isOpen(state)) {
                door.setOpen(citizen, level, state, pos, true);
                continue;
            }
            if (block == Blocks.SHORT_GRASS || block == Blocks.TALL_GRASS || block == Blocks.FERN
                    || block == Blocks.LARGE_FERN || state.is(net.minecraft.tags.BlockTags.FLOWERS)
                    || state.is(net.minecraft.tags.BlockTags.SAPLINGS)) {
                level.destroyBlock(pos, false);
            }
        }
    }

    private boolean occupiedByOther(ServerLevel level, BlockPos pos) {
        AABB box = new AABB(pos).inflate(0.2D);
        for (CitizenEntity other : level.getEntitiesOfClass(CitizenEntity.class, box, entity -> entity != citizen)) {
            if (other.blockPosition().equals(pos)) {
                return true;
            }
        }
        return false;
    }

    /** Open doors the citizen is about to walk through. Path nodes treat a door as passable; the body still has to open it. */
    private void openBlockingDoors(ServerLevel level) {
        BlockPos feet = citizen.blockPosition();
        for (int dy = 0; dy <= 1; dy++) {
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
                    if (Math.abs(dx) + Math.abs(dz) > 2) {
                        continue;
                    }
                    tryOpenDoor(level, feet.offset(dx, dy, dz));
                }
            }
        }
    }

    private void tryOpenDoor(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if (state.getBlock() instanceof DoorBlock door && !door.isOpen(state)) {
            door.setOpen(citizen, level, state, pos, true);
        } else if (state.getBlock() instanceof FenceGateBlock && !state.getValue(FenceGateBlock.OPEN)) {
            level.setBlock(pos, state.setValue(FenceGateBlock.OPEN, true), 3);
        }
    }

    /** Close doors the citizen has walked past, if nobody else is standing in them. */
    private void closeDistantDoors(ServerLevel level) {
        if (citizen.tickCount % 10 != 0) {
            return;
        }
        BlockPos feet = citizen.blockPosition();
        for (int dy = 0; dy <= 1; dy++) {
            for (int dx = -4; dx <= 4; dx++) {
                for (int dz = -4; dz <= 4; dz++) {
                    int man = Math.abs(dx) + Math.abs(dz);
                    if (man < 3 || man > 5) {
                        continue;
                    }
                    BlockPos pos = feet.offset(dx, dy, dz);
                    BlockState state = level.getBlockState(pos);
                    AABB box = new AABB(pos).inflate(0.4D);
                    if (!level.getEntitiesOfClass(CitizenEntity.class, box).isEmpty()) {
                        continue;
                    }
                    if (state.getBlock() instanceof DoorBlock door && door.isOpen(state)) {
                        door.setOpen(citizen, level, state, pos, false);
                    } else if (state.getBlock() instanceof FenceGateBlock && state.getValue(FenceGateBlock.OPEN)) {
                        level.setBlock(pos, state.setValue(FenceGateBlock.OPEN, false), 3);
                    }
                }
            }
        }
    }

    /**
     * Step onto a free neighbouring tile and keep the original destination.
     * This is a walk, not a teleport.
     */
    private boolean trySidestep(ServerLevel level) {
        BlockPos here = citizen.blockPosition();
        int bias = Math.floorMod(citizen.getUUID().hashCode(), 4);
        for (int i = 0; i < 4; i++) {
            Direction direction = Direction.from2DDataValue((bias + i) & 3);
            BlockPos pos = here.relative(direction);
            if (!canStand(level, pos) || occupiedByOther(level, pos)) {
                continue;
            }
            if (citizen.getNavigation().moveTo(pos.getX() + 0.5D, pos.getY(), pos.getZ() + 0.5D, 0.65D)) {
                return true;
            }
        }
        return false;
    }

    private void fail(String reason) {
        if (state == State.MOVING_BUILD_STEP && target != null
                && citizen.level() instanceof ServerLevel failedLevel) {
            // The navigator produced a path we could not finish; do not pick that stand again
            // for a while, otherwise the same build step loops forever.
            standBan.put(target.asLong(), failedLevel.getGameTime() + 1200L);
        }
        if (!triedSidestep && citizen.level() instanceof ServerLevel level && trySidestep(level)) {
            triedSidestep = true;
            progress.reset();
            travelTicks = 0;
            lastPosition = citizen.position();
            citizen.setActivity("让开一步，再走路");
            Civitas.LOGGER.info("Citizen {} sidestep at {} after: {} (target={})",
                    citizen.citizenName(), citizen.blockPosition(), reason, target);
            return;
        }
        citizen.getNavigation().stop();
        // A build worker that cannot finish a walk may be walled inside by still-blocked
        // blueprint cells. Dig one open before parking the step, otherwise the same walk gets
        // retried forever and the site never finishes.
        if (state == State.MOVING_BUILD_STEP && targetBuilding != null
                && (targetBuilding.status == BuildingStatus.CONSTRUCTION
                || targetBuilding.status == BuildingStatus.UPGRADING)
                && citizen.level() instanceof ServerLevel stuckLevel
                && openPathToSite(stuckLevel, targetBuilding)) {
            triedSidestep = false;
            travelTicks = 0;
            progress.reset();
            citizen.setActivity("通道被堵，先挖开挡路的方块");
            Civitas.LOGGER.info("Citizen {} opens sealed site path at {} after: {}",
                    citizen.citizenName(), citizen.blockPosition(), reason);
            return;
        }
        // Never teleport. If a path cannot be finished, wait and try again on foot.
        if (state == State.MOVING_PICKUP && pickupDropId != null) {
            // Remember the unreachable drop so the next decision does not walk into the
            // same sealed room again; it becomes eligible once the way in exists.
            failedDropId = pickupDropId;
            failedDropUntil = citizen.level() instanceof ServerLevel failedLevel
                    ? failedLevel.getGameTime() + 2400L : 0L;
            pickupDropId = null;
        }
        triedSidestep = false;
        clearingBlock = false;
        fetchSource = null;
        state = State.STUCK;
        actionTicks = 60;
        travelTicks = 0;
        progress.reset();
        citizen.setActivity("受阻：" + reason);
        citizen.adjustSatisfaction(-1);
        Civitas.LOGGER.warn("Citizen {} at {} stuck: {} (target={})",
                citizen.citizenName(), citizen.blockPosition(), reason, target);
    }

    public State debugState() {
        return state;
    }

    /** 给诊断通道用的字符串状态，State 是私有枚举。 */
    public String debugStateName() {
        return state.name();
    }

    /** Travel target, for smoke diagnostics only. */
    public BlockPos debugTarget() {
        return target;
    }

    /** Claimed build position, for smoke diagnostics only. */
    public BlockPos debugBuildTargetPos() {
        return buildTarget == null ? null : buildTarget.pos();
    }

    /** 给诊断通道用的细节：目标方块/动作/卡住计数/导航状态。 */

    /**
     * Put a stack into the worker's backpack. Whatever does not fit is dropped at their feet so
     * pulling items out of a chest can never make them vanish when the backpack is full.
     */
    private void storeOrDrop(ServerLevel level, ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return;
        }
        ItemStack leftover = citizen.addItem(stack);
        if (!leftover.isEmpty()) {
            Block.popResource(level, citizen.blockPosition(), leftover);
        }
    }

    public String debugDetail() {
        var nav = citizen.getNavigation();
        return state.name()
                + " tb=" + (targetBlock == null ? "-" : targetBlock.toShortString())
                + " act=" + blockAction
                + " stuck=" + progress.stuckTicks()
                + " cd=" + decisionCooldown
                + " navDone=" + nav.isDone()
                + " navPath=" + (nav.getPath() == null ? "-" : "yes")
                + " ticks=" + citizen.tickCount
                + " sleeping=" + citizen.isSleeping()
                + " tgt=" + (target == null ? "-" : target.toShortString())
                + " af=" + approachFails
                + " tt=" + travelTicks
                + " pos=" + citizen.blockPosition().toShortString()
                + " reach=" + (buildTarget == null ? "-" : CitizenBlocks.inReach(citizen, buildTarget.pos()))
                + " last=" + debugLast
                + " pending=" + (pendingBuildItem == null ? "-" : pendingBuildItem)
                + " site=" + (targetBuilding == null ? "-" : targetBuilding.id.toString().substring(0, 8));
    }

    private void beginBreak(ServerLevel level, BlockPos pos, boolean thenPlace) {
        BlockState at = level.getBlockState(pos);
        if (at.is(net.minecraft.tags.BlockTags.LOGS)) {
            stashHand();
            if (citizen.getMainHandItem().isEmpty()) CitizenTools.equipFromInventory(citizen, CitizenTools.Kind.AXE);
        } else if (at.getDestroySpeed(level, pos) >= 1.0F) {
            stashHand();
            if (citizen.getMainHandItem().isEmpty()) CitizenTools.equipFromInventory(citizen, CitizenTools.Kind.PICKAXE);
        }
        breakForPlace = thenPlace;
        breakProgress = 0;
        targetBlock = pos;
        actionTicks = Math.max(1, CitizenBlocks.ticksToBreak(level, pos, at, citizen.getMainHandItem()));
        state = State.GATHERING;
        citizen.setActivity(thenPlace ? "先挖掉原方块" : "挖掘");
    }

    private void stashHand() {
        ItemStack hand = citizen.getMainHandItem();
        if (hand.isEmpty()) {
            return;
        }
        if (hand.getItem() instanceof net.minecraft.world.item.DiggerItem) {
            return;
        }
        ItemStack copy = hand.copy();
        citizen.setMainHandItem(ItemStack.EMPTY);
        ItemStack leftover = citizen.addItem(copy);
        if (!leftover.isEmpty()) {
            citizen.setMainHandItem(leftover);
        }
    }

    private void tickBreak(ServerLevel level, Town town) {
        citizen.getNavigation().stop();
        if (targetBlock == null) {
            state = State.IDLE;
            return;
        }
        if (breakForPlace) {
            if (!checkBuildTarget(level, town)) {
                return;
            }
            if (TownStructures.equivalent(level.getBlockState(targetBlock), buildTarget.state())) {
                breakForPlace = false;
                state = State.MOVING_BUILD_STEP;
                return;
            }
        }
        if (!CitizenBlocks.inReach(citizen, targetBlock)) {
            if (!approachBlock(level, targetBlock, breakForPlace ? State.MOVING_BUILD_STEP : State.MOVING_GATHER)) {
                giveUpStep(level, town, "够不到目标，先换一格");
            }
            return;
        }
        BlockState before = level.getBlockState(targetBlock);
        breakProgress++;
        boolean removed = CitizenBlocks.tickBreak(level, citizen, targetBlock, breakProgress, actionTicks);
        if (!removed) {
            return;
        }
        scaffoldCount = 0;
        if (keptGather != null) {
            targetBlock = keptGather;
            keptGather = null;
            state = State.MOVING_GATHER;
            decisionCooldown = 0;
            citizen.setActivity("树叶清开了，去砍树干");
            return;
        }
        if (before.is(net.minecraft.tags.BlockTags.LOGS)) {
            replantSapling(level, town, targetBlock, before);
        }
        if (breakForPlace && buildTarget != null && buildTarget.doorLower()) {
            // Dig the whole doorway, not just the lower half the blueprint owns.
            BlockPos above = buildTarget.pos().above();
            BlockState upper = level.getBlockState(above);
            if (!upper.isAir() && !upper.canBeReplaced()
                    && !(upper.getBlock() instanceof net.minecraft.world.level.block.DoorBlock)) {
                beginBreak(level, above, true);
                return;
            }
        }
        if (breakForPlace && buildTarget != null && targetBuilding != null) {
            finishPlaceAfterBreak(level, town);
            return;
        }
        citizen.setActivity("挖开了，去捡掉落物");
        breakForPlace = false;
        state = State.IDLE;
        decisionCooldown = 4;
    }

    private void finishPlaceAfterBreak(ServerLevel level, Town town) {
        String itemId = buildTarget.itemId();
        ItemStack hand = citizen.getMainHandItem();
        ResourceLocation needed = ResourceLocation.tryParse(itemId);
        boolean holding = needed != null && !hand.isEmpty()
                && BuiltInRegistries.ITEM.getKey(hand.getItem()).equals(needed);
        if (!holding) {
            stowHeld(level, town);
            if (!citizen.getMainHandItem().isEmpty()) {
                giveUpStep(level, town, "背包装满了，先收好工具");
                return;
            }
            hand = citizen.removeItem(itemId, 1);
            if (hand.isEmpty()) {
                state = State.IDLE;
                decisionCooldown = 10;
                breakForPlace = false;
                clearingBlock = false;
                return;
            }
            citizen.setMainHandItem(hand);
        }
        placeBuildStep(level, town, hand);
    }

    private boolean checkBuildTarget(ServerLevel level, Town town) {
        if (clearingBlock && targetBuilding != null && buildTarget != null) {
            // Dig-open pass: breaking the blocked cell needs no lease. Keep going while the
            // cell is still occupied by the wrong block; otherwise fall through and drop it.
            BlockState there = level.getBlockState(buildTarget.pos());
            if (!there.isAir() && !there.canBeReplaced()
                    && !TownStructures.equivalent(there, buildTarget.state())) {
                return true;
            }
            clearingBlock = false;
        }
        if (targetBuilding != null && buildTarget != null
                && ConstructionManager.ownsTarget(targetBuilding, buildTarget, citizen.getUUID(), level.getGameTime())) {
            return true;
        }
        stowHeld(level, town);
        buildTarget = null;
        breakForPlace = false;
        clearingBlock = false;
        state = State.IDLE;
        decisionCooldown = 5;
        return false;
    }

    private void placeBuildStep(ServerLevel level, Town town, ItemStack held) {
        breakForPlace = false;
        clearingBlock = false;
        CitizenBlocks.lookAt(citizen, buildTarget.pos());
        var result = TownStructures.placeTarget(level, targetBuilding, buildTarget);
        if (result == TownStructures.Placement.BLOCKED) {
            giveUpStep(level, town, "这一格暂时不能放置");
            return;
        }
        if (result.consumed()) {
            held.shrink(1);
            citizen.swing(net.minecraft.world.InteractionHand.MAIN_HAND);
            var sound = buildTarget.state().getSoundType();
            level.playSound(null, buildTarget.pos(), sound.getPlaceSound(), net.minecraft.sounds.SoundSource.BLOCKS, 1, 1);
            TownManager.addContribution(town, citizen, 1);
            citizen.setActivity("放置 " + shortName(buildTarget.itemId()) + "（"
                    + Math.round(targetBuilding.progress() * 100) + "%）");
        }
        if (result.finished()) {
            TownManager.onBuildingCompleted(level, town, targetBuilding, citizen);
        }
        buildTarget = null;
        targetBuilding = null;
        state = State.IDLE;
        decisionCooldown = 5;
    }

    private void replantSapling(ServerLevel level, Town town, BlockPos stump, BlockState log) {
        if (stump == null || !level.getBlockState(stump).isAir()) {
            return;
        }
        if (!TownStructures.isSoil(level.getBlockState(stump.below()))) {
            return;
        }
        if (TownStructures.gatherForbidden(level, town, stump)) {
            return;
        }
        String path = BuiltInRegistries.BLOCK.getKey(log.getBlock()).getPath();
        String wood = path.endsWith("_log") ? path.substring(0, path.length() - 4) : "oak";
        String saplingId = "minecraft:" + wood + "_sapling";
        if (citizen.countItem(saplingId) <= 0) {
            saplingId = "minecraft:oak_sapling";
        }
        if (citizen.countItem(saplingId) <= 0) {
            return;
        }
        ItemStack sapling = citizen.removeItem(saplingId, 1);
        var item = BuiltInRegistries.ITEM.get(ResourceLocation.parse(saplingId));
        if (!(item instanceof net.minecraft.world.item.BlockItem blockItem)) {
            citizen.addItem(sapling);
            return;
        }
        ItemStack previous = citizen.getMainHandItem().copy();
        citizen.setMainHandItem(sapling);
        if (!CitizenBlocks.place(level, citizen, stump, blockItem.getBlock().defaultBlockState())) {
            citizen.addItem(sapling);
        }
        if (!previous.isEmpty()) {
            citizen.setMainHandItem(previous);
        }
    }

    private boolean approachBlock(ServerLevel level, BlockPos block, State resume) {
        if (CitizenBlocks.inReach(citizen, block)) {
            approachFails = 0;
            return true;
        }
        if (block.equals(approachBlockPos)) {
            approachFails++;
        } else {
            approachBlockPos = block.immutable();
            approachFails = 1;
        }
        if (approachFails > 4) {
            return tryScaffold(level, block) && CitizenBlocks.inReach(citizen, block);
        }
        BlockPos stand = findReachStand(level, block);
        if (stand == null) {
            return false;
        }
        if (citizen.blockPosition().equals(stand)) {
            if (approachFails > 4) {
                return false;
            }
            trySidestep(level);
            citizen.setActivity("换个站位再靠近");
            return true;
        }
        target = stand;
        beginMove(level, stand, resume);
        citizen.setActivity("走到方块跟前");
        return true;
    }

    private BlockPos findReachStand(ServerLevel level, BlockPos block) {
        java.util.List<BlockPos> candidates = new java.util.ArrayList<>();
        long now = level.getGameTime();
        // Standing directly under a cell and building it overhead is the normal way a player
        // raises a wall; the ring search below never produces same-column cells, which is why
        // the last wall layer looked unreachable from inside the room. Standing directly ON the
        // cell (or one or two blocks above it) and reaching down is equally normal — that is how
        // a player puts a block into the floor, e.g. furniture on terrain that was never cleared.
        for (int dy = 4; dy >= -4; dy--) {
            if (dy == 0) {
                continue;
            }
            BlockPos pos = new BlockPos(block.getX(), block.getY() + dy, block.getZ());
            if (standBan.getOrDefault(pos.asLong(), 0L) > now) {
                continue;
            }
            if (!canStand(level, pos) || !CitizenBlocks.couldReach(pos, block, 1.5D)) {
                continue;
            }
            if (!CitizenBlocks.clearSight(level, pos, block, citizen)) {
                continue;
            }
            candidates.add(pos);
        }
        for (int radius = 1; radius <= 4; radius++) {
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != radius) {
                        continue;
                    }
                    for (int dy = 4; dy >= -4; dy--) {
                        BlockPos pos = new BlockPos(block.getX() + dx, block.getY() + dy, block.getZ() + dz);
                        if (standBan.getOrDefault(pos.asLong(), 0L) > now) {
                            continue;
                        }
                        if (!canStand(level, pos) || !CitizenBlocks.couldReach(pos, block, 1.5D)) {
                            continue;
                        }
                        if (!CitizenBlocks.clearSight(level, pos, block, citizen)) {
                            continue;
                        }
                        candidates.add(pos);
                    }
                }
            }
        }
        // A locally valid stand can still be walled off (the interior of a building whose door
        // has not been placed yet). Ask the navigator before committing; a wrong first pick is
        // remembered in standBan so the next attempt tries a different cell instead of walking
        // into the same dead end forever. Ground-level stands win over the top of a half-built
        // wall: a player reaches up one or two blocks, not down from a plank roof.
        candidates.sort(java.util.Comparator
                .comparingInt((BlockPos pos) -> pos.getY() > block.getY() ? 1 : 0)
                .thenComparingInt(pos -> Math.abs(pos.getY() - block.getY()))
                .thenComparingDouble(pos -> citizen.distanceToSqr(
                        pos.getX() + 0.5D, pos.getY(), pos.getZ() + 0.5D)));
        int checks = 0;
        for (BlockPos pos : candidates) {
            // The interior of a sealed room can offer a dozen geometrically valid cells that all
            // fail the walk test; checking only the first few made the worker settle for an outer
            // wall top from which placement can never succeed.
            if (++checks > 16) {
                break;
            }
            if (walkableTo(level, pos)) {
                return pos;
            }
        }
        return null;
    }

    /** Can the citizen walk from where they are to this cell right now? */
    private boolean walkableTo(ServerLevel level, BlockPos pos) {
        if (citizen.blockPosition().distManhattan(pos) <= 1) {
            return true;
        }
        var path = citizen.getNavigation().createPath(pos, 1);
        if (path == null) {
            return false;
        }
        // createPath can return a truncated path that ends somewhere else; treat it as
        // unreachable. Accepting it made workers walk into a dead end and retry forever.
        var end = path.getEndNode();
        return end != null && end.asBlockPos().distManhattan(pos) <= 1;
    }

    private boolean tryScaffold(ServerLevel level, BlockPos goal) {
        if (scaffoldCount >= 3 || goal == null) {
            return false;
        }
        String fill = citizen.countItem("minecraft:dirt") > 0 ? "minecraft:dirt"
                : citizen.countItem("minecraft:cobblestone") > 0 ? "minecraft:cobblestone" : null;
        if (fill == null) {
            return false;
        }
        Direction facing = Direction.getNearest(
                (float) (goal.getX() + 0.5D - citizen.getX()),
                0.0F,
                (float) (goal.getZ() + 0.5D - citizen.getZ()));
        BlockPos step = citizen.blockPosition().relative(facing);
        BlockPos placeAt = level.getBlockState(step.below()).isAir() ? step.below() : step;
        if (!level.getBlockState(placeAt).isAir() && !level.getBlockState(placeAt).canBeReplaced()) {
            return false;
        }
        if (!CitizenBlocks.inReach(citizen, placeAt)) {
            return false;
        }
        ItemStack block = citizen.removeItem(fill, 1);
        if (block.isEmpty()) {
            return false;
        }
        ItemStack previous = citizen.getMainHandItem().copy();
        citizen.setMainHandItem(block);
        BlockState state = "minecraft:cobblestone".equals(fill)
                ? Blocks.COBBLESTONE.defaultBlockState() : Blocks.DIRT.defaultBlockState();
        boolean placed = CitizenBlocks.place(level, citizen, placeAt, state);
        if (!placed) {
            citizen.addItem(block);
            return false;
        }
        scaffoldCount++;
        if (!previous.isEmpty()) {
            citizen.setMainHandItem(previous);
        }
        citizen.setActivity("垫一块再靠近");
        return true;
    }

    /** Walk outward and inspect a slice of the next ring each few ticks. */
    private boolean scanOutward(ServerLevel level, Town town) {
        String looking = scoutItem == null ? pendingBuildItem : scoutItem;
        if (looking == null) {
            return false;
        }
        BlockPos origin = citizen.blockPosition();
        int inner = Math.max(0, searchRadius - 8);
        int index = 0;
        int seen = 0;
        for (int dx = -searchRadius; dx <= searchRadius; dx++) {
            for (int dz = -searchRadius; dz <= searchRadius; dz++) {
                int dist2 = dx * dx + dz * dz;
                if (dist2 < inner * inner || dist2 > searchRadius * searchRadius) {
                    continue;
                }
                index++;
                if (index <= searchCursor) {
                    continue;
                }
                seen++;
                BlockPos hit = MaterialGatherer.columnTarget(level, town, looking,
                        origin.getX() + dx, origin.getZ() + dz);
                if (hit != null) {
                    if (town != null) {
                        town.rememberScout(hit);
                    }
                    searchCursor = 0;
                    scoutTries = 0;
                    startGather(level, town, looking, pendingBuildItem, targetBuilding);
                    return true;
                }
                if (seen >= 36) {
                    searchCursor = index;
                    citizen.setActivity("往外找 " + shortName(looking));
                    return false;
                }
            }
        }
        searchCursor = 0;
        searchRadius += 8;
        if (searchRadius > 64) {
            searchRadius = 16;
            scoutTries = 6;
            citizen.setActivity("附近找不到 " + shortName(looking));
            return false;
        }
        citizen.setActivity("扩大范围找 " + shortName(looking));
        return false;
    }

    private boolean startScout(ServerLevel level, Town town, String gatherItemId, String neededItemId,
                               BuildingInstance site) {
        if (gatherItemId == null) {
            return false;
        }
        scoutItem = gatherItemId;
        pendingBuildItem = neededItemId == null ? gatherItemId : neededItemId;
        targetBuilding = site;
        if (town != null && scoutTries >= 6) {
            scoutTries = 0;
            citizen.setActivity("附近找不到 " + shortName(gatherItemId) + "，先回镇");
            if (town.lastScoutNote + 2400L < level.getGameTime()) {
                town.lastScoutNote = level.getGameTime();
                TownManager.noteTown(level, town, "§e市民暂时找不到 " + shortName(gatherItemId) + "，会过一会儿再出去找。");
            }
            if (town.center != null) {
                return startTravel(level, town.center, State.MOVING_WANDER);
            }
            return false;
        }
        scoutTries++;
        double angle = random.nextDouble() * Math.PI * 2.0D;
        int dist = 12 + scoutTries * 8;
        BlockPos from = citizen.blockPosition();
        if (town != null && town.center != null
                && from.distSqr(town.center) > 80.0D * 80.0D) {
            return startTravel(level, town.center, State.MOVING_WANDER);
        }
        BlockPos dest = from.offset((int) Math.round(Math.cos(angle) * dist), 0,
                (int) Math.round(Math.sin(angle) * dist));
        int y = TownStructures.terrainTop(level, dest.getX(), dest.getZ());
        dest = new BlockPos(dest.getX(), y + 1, dest.getZ());
        searchRadius = 16;
        searchCursor = 0;
        citizen.setActivity("出去找 " + shortName(gatherItemId));
        return startTravel(level, dest, State.MOVING_SCOUT);
    }

    private boolean seekDrop(ServerLevel level) {
        net.minecraft.world.entity.item.ItemEntity best = null;
        double bestDist = 12.0D * 12.0D;
        long now = level.getGameTime();
        var box = citizen.getBoundingBox().inflate(12.0D, 4.0D, 12.0D);
        for (net.minecraft.world.entity.item.ItemEntity item
                : level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, box)) {
            if (!item.isAlive() || item.hasPickUpDelay()) {
                continue;
            }
            // A drop the worker already failed to walk to (e.g. sealed inside a building
            // whose door is not placed yet) is not worth another 45-second detour.
            if (item.getUUID().equals(failedDropId) && now < failedDropUntil) {
                continue;
            }
            boolean food = CitizenBlocks.edible(item.getItem());
            if (!food && CitizenBlocks.isPlayerDrop(item)) {
                continue;
            }
            if (!food && !usefulDrop(item.getItem())) {
                continue;
            }
            double dist = citizen.distanceToSqr(item);
            if (dist < bestDist) {
                bestDist = dist;
                best = item;
            }
        }
        if (best == null) {
            return false;
        }
        // Walk onto it even when it is close: pickup radius is only 1.6 blocks,
        // so a drop between 1.6 and 4 blocks away used to be ignored forever.
        if (bestDist < 0.5D) {
            return false;
        }
        pickupDropId = best.getUUID();
        BlockPos stand = best.blockPosition();
        citizen.setActivity("去捡掉落物");
        return startTravel(level, stand, State.MOVING_PICKUP);
    }

    private static boolean usefulDrop(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        if (stack.getItem() instanceof net.minecraft.world.item.DiggerItem) {
            return true;
        }
        if (stack.getItem().components().has(net.minecraft.core.component.DataComponents.FOOD)) {
            return true;
        }
        String path = BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath();
        return path.endsWith("_log") || path.endsWith("_planks") || path.endsWith("_sapling")
                || path.contains("ore") || path.startsWith("raw_")
                || path.equals("stick") || path.equals("cobblestone") || path.equals("dirt")
                || path.equals("apple") || path.equals("chest") || path.equals("crafting_table")
                || path.equals("furnace") || path.equals("coal") || path.equals("charcoal");
    }
}
