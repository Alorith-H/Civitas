package com.civitas.ai.mc;

import com.civitas.Civitas;
import com.civitas.ai.core.ClaimToken;
import com.civitas.ai.core.ControlMode;
import com.civitas.ai.core.TaskStatus;
import com.civitas.ai.mc.build.McBuildModule;
import com.civitas.ai.mc.nav.McNavControl;
import com.civitas.ai.mc.nav.McNavModule;
import com.civitas.ai.mc.nav.McNavPassage;
import com.civitas.ai.mc.nav.McNavPace;
import com.civitas.ai.mc.need.McNeedLedger;
import com.civitas.ai.mc.need.McNeedModule;
import com.civitas.ai.mc.settle.McSettleModule;
import com.civitas.ai.mc.settle.McSettleSession;
import com.civitas.ai.nav.GridPos;
import com.civitas.ai.nav.StandPoint;
import com.civitas.entity.CitizenBlocks;
import com.civitas.entity.CitizenEntity;
import com.civitas.data.BuildingType;
import com.civitas.data.CivitasData;
import com.civitas.town.BuildingInstance;
import com.civitas.town.BuildingStatus;
import com.civitas.town.BakeryProduction;
import com.civitas.town.Banknotes;
import com.civitas.town.CitizenRecord;
import com.civitas.town.FoundingRations;
import com.civitas.town.MarketDelivery;
import com.civitas.town.MarketManager;
import com.civitas.town.MarketOrder;
import com.civitas.town.SitePlots;
import com.civitas.town.Town;
import com.civitas.town.TownManager;
import com.civitas.town.TownSavedData;
import com.civitas.town.TownStorage;
import com.civitas.town.TownStructures;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.Container;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.AxeItem;
import net.minecraft.world.item.DiggerItem;
import net.minecraft.world.item.HoeItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.PickaxeItem;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceBlock;
import net.minecraft.world.level.block.WallBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.phys.AABB;

/** Builds a live town snapshot and runs {@link NewTownBrain} for every NEW town. */
public final class NewTownLive {
    private static final Map<ServerLevel, NewTownScan.Memory> GROVES = new IdentityHashMap<>();
    private static final Map<ServerLevel, Map<UUID, LiveBody>> BODIES = new IdentityHashMap<>();
    private static final Set<String> LEVELLED = new HashSet<>();
    private static final Map<ServerLevel, Map<String, SiteAccess>> ACCESS = new IdentityHashMap<>();
    private static final class TimberSurvey {
        int cursor;
        long until;
        BlockPos gap;
        String worker;
        BlockState plank;
        StepAccess ladder;
    }
    private static final Map<BuildingInstance, TimberSurvey> TIMBER_SURVEYS = new java.util.WeakHashMap<>();

    private static void mendWarehouse(ServerLevel level, Town town, List<NewTownBrain.Body> crew,
                                      McSettleSession session, long now) {
        for (var store : town.buildings.values()) {
            if (!store.isOperational() || !BuildingType.isKind(store.typeId, "warehouse")) continue;
            var survey = TIMBER_SURVEYS.computeIfAbsent(store, ignored -> new TimberSurvey());
            var records = NewTownAccessSavedData.get(level.getServer());
            var saved = records.find(store.id);
            if (survey.ladder == null && saved != null) {
                for (var raw : crew) {
                    if (!(raw instanceof LiveBody worker) || !worker.citizen.getUUID().equals(saved.builderId())) continue;
                    for (var step : store.type().buildSteps(store.level)) {
                        var target = TownStructures.targetFor(store, step);
                        if (target == null || !target.pos().equals(saved.target())) continue;
                        survey.gap = target.pos();
                        survey.worker = worker.id();
                        survey.plank = target.state();
                        survey.until = now + 1600;
                        survey.ladder = StepAccess.resume(level, worker, store, saved, target.pos(), target.state());
                        break;
                    }
                    break;
                }
                if (survey.ladder == null && records.find(store.id) != null) continue;
            }
            if (survey.ladder != null && (survey.gap == null || now >= survey.until
                    || !level.isEmptyBlock(survey.gap) || McBuildModule.playerLocked(level,survey.gap.getX(),survey.gap.getY(),survey.gap.getZ()))) {
                var owner = crew.stream().filter(w -> w.id().equals(survey.worker)).findFirst().orElse(null);
                if (owner instanceof LiveBody worker) {
                    crew.remove(worker);
                    if (survey.ladder.cleanupTick(worker)) {
                        survey.ladder = null;
                        survey.gap = null;
                        survey.until = now + 5;
                        Civitas.LOGGER.info("Warehouse ladder cleared {}", store.id);
                    }
                }
                return;
            }
            if (survey.gap == null) {
                if (now < survey.until) continue;
                survey.until = now + 5;
                var steps = store.type().buildSteps(store.level);
                int limit = Math.min(store.placedSteps, steps.size());
                for (int n = 0; n < 12 && survey.cursor < limit; n++) {
                    var step = steps.get(survey.cursor++);
                    if (!step.state().is(net.minecraft.tags.BlockTags.PLANKS)
                            && !step.state().is(net.minecraft.tags.BlockTags.LOGS)
                            && !(step.state().is(net.minecraft.tags.BlockTags.WOODEN_SLABS)
                            && step.state().getValue(net.minecraft.world.level.block.SlabBlock.TYPE)
                            != net.minecraft.world.level.block.state.properties.SlabType.DOUBLE
                            && step.state().getFluidState().isEmpty())) continue;
                    var t = TownStructures.targetFor(store, step);
                    if (t == null || !level.isLoaded(t.pos()) || !level.isEmptyBlock(t.pos())) continue;
                    var worker = crew.stream().filter(w -> w instanceof LiveBody && w.count(t.itemId()) > 0)
                            .findFirst().orElse(null);
                    if (worker == null) continue;
                    survey.gap = t.pos().immutable();
                    survey.worker = worker.id();
                    survey.plank = t.state();
                    survey.until = now + 3000;
                    break;
                }
                if (survey.cursor >= limit) survey.cursor = 0;
            }
            var p = survey.gap;
            if (p == null) continue;
            String material = itemId(survey.plank.getBlock().asItem());
            var assigned = crew.stream().filter(w -> w.id().equals(survey.worker)).findFirst().orElse(null);
            if (!(assigned instanceof LiveBody body) || now >= survey.until || body.count(material) < 1
                    || !level.isLoaded(p) || !level.isEmptyBlock(p)
                    || McBuildModule.playerLocked(level,p.getX(),p.getY(),p.getZ())) {
                survey.gap = null;
                survey.until = now + 5;
                continue;
            }
            crew.remove(body);
            body.activity("修补仓库木结构");
            if (survey.ladder == null && p.getY() - body.feet().getY() > 4
                    && store.contains(body.feet()) && now % 40 == 0 && !CitizenBlocks.inReach(body.citizen,p)) {
                survey.ladder = StepAccess.plan(level, body, store, p, null);
                if (survey.ladder != null) {
                    survey.until = now + 1600;
                    Civitas.LOGGER.info("Repair approach {} {} {} {}",body.feet(),survey.ladder.baseStand,survey.ladder.itemId,survey.ladder.planned);
                } else if (now % 200 == 0) Civitas.LOGGER.info("Repair no path {} {}",body.feet(),body.citizen.inventory());
            }
            if (survey.ladder != null) {
                boolean busy = survey.ladder.tick(body, null, store, p, material);
                if (survey.ladder.isFinished()) survey.ladder = null;
                if (busy) return;
            }
            if (!CitizenBlocks.inReach(body.citizen, p)) {
                if (!p.equals(body.pickupBox) || now >= body.pickupRetry) {
                    body.pickupBox = p;
                    body.pickupStand = body.reachableApproach(p, null, -4, 2, true);
                    body.pickupRetry = now + 40;
                }
                if (body.pickupStand != null) body.moveToStand(body.pickupStand);
                else if (!store.contains(body.feet())) body.routeThroughGate(store, true);
            }
            else if (level.getEntitiesOfClass(LivingEntity.class, new AABB(p)).isEmpty()
                    && NewTownBrain.consumeForSite(session, body, material, 1,
                    () -> CitizenBlocks.place(level, body.citizen, p, survey.plank))) {
                Civitas.LOGGER.info("Warehouse mended {} paid={} left={} worker={}", p, material, body.count(material), body.id());
                survey.gap = null;
                survey.until = now + 5;
            }
            return;
        }
    }

    private static final Map<BuildingInstance, Long> WAITING_IRON = new java.util.WeakHashMap<>();
    private static final Map<ServerLevel, Map<String, ApproachWait>> APPROACH_WAIT = new IdentityHashMap<>();
    private static final Map<ServerLevel, Map<UUID, NewTownCrew.Board>> CREW_BOARDS = new IdentityHashMap<>();
    private static final Map<ServerLevel, Map<String, BlockPos>> CREW_SOURCES = new IdentityHashMap<>();
    private static final Map<ServerLevel, Map<UUID, NewTownLogistics.Board>> LOGISTICS_BOARDS = new IdentityHashMap<>();
    private static final Map<ServerLevel, Map<UUID, NewTownLogistics.Board>> GATHER_NOTICE_BOARDS = new IdentityHashMap<>();
    private static final Map<ServerLevel, Map<String, Long>> FALLBACK_GATHER_WAIT = new IdentityHashMap<>();
    private static final long ROUTE_BLOCKED_GRACE_TICKS = 80L;
    private static final String LUMBERJACK_JOB = "civitas:lumberjack";
    private static final String LUMBER_TOOL = "minecraft:wooden_axe";
    private static final ResourceLocation LUMBER_TOOL_RECIPE = ResourceLocation.fromNamespaceAndPath("minecraft", "wooden_axe");
    private static final String MINER_JOB = "civitas:miner";
    private static final String MINER_TOOL = "minecraft:wooden_pickaxe";
    private static final ResourceLocation MINER_TOOL_RECIPE =
            ResourceLocation.fromNamespaceAndPath("minecraft", "wooden_pickaxe");
    private static final String COBBLE_ITEM = "minecraft:cobblestone";
    private static final long TOOL_REACH_CACHE_TICKS = 80L;
    private static final long FALLBACK_GATHER_GRACE_TICKS = 25L;
    private static final long HALL_TIMBER_TRIP_TICKS = 400L;
    private static final long FLOWER_WAIT_TICKS = 1200L;
    // One campfire recipe plus time to collect the meal and walk back to the furnace.
    private static final long GLASS_MEAL_GRACE_TICKS = 1200L;
    private static final long ROUTE_PROGRESS_STALL_TICKS = 80L;
    private static final long REACH_CACHE_TICKS = 40L;
    private static final int REACH_CACHE_ENTRIES = 64;
    private static final int HUNGER_EAT_THRESHOLD = 30;
    private static final int FOOD_RESTORE = FoundingRations.RESTORE;
    private static final long FOOD_RETRY_TICKS = 10L;

    private record ReachCache(long until, boolean reachable) {
    }

    static final class ApproachWait {
        BlockPos target;
        int placed;
        int nearTicks;
        long retryUntil;

        BlockPos lastApproach;
        long lastProgress;
        BlockPos roofStand;
        long standUntil;
        final Set<BlockPos> triedBeamStands = new HashSet<>();
        private BlockPos beamProgress;
        private long beamDeadline;

        ApproachWait(BlockPos target, int placed) {
            this.target = target;
            this.placed = placed;
        }

        void startBeamTrip(BlockPos stand, BlockPos from, long now) {
            roofStand = stand.immutable();
            triedBeamStands.add(roofStand);
            beamProgress = from.immutable();
            standUntil = now + 120;
            beamDeadline = now + 600;
        }

        // The route to an outside eave may first lead away from it, through
        // the front door. Extend only on movement, and bound circling paths.
        void noteBeamProgress(BlockPos from, long now) {
            if (beamProgress == null || now >= standUntil || from.distSqr(beamProgress) <= 4) return;
            beamProgress = from.immutable();
            standUntil = Math.min(beamDeadline, now + 120);
        }
    }

    private interface SiteAccess {
        BuildingInstance owner();

        UUID actorId();

        boolean isFinished();

        boolean tick(LiveBody live, NewTownBrain.Depot depot, BuildingInstance building,
                     BlockPos currentTarget, String currentMaterial);

        boolean cleanupTick(LiveBody live);
    }

    private NewTownLive() {
    }

    /** Live work on a NEW site does not create a queued BuildTask. Never
     * persist an observation or use it to acquire a worker or material. */
    public static String siteActivity(ServerLevel level, UUID site, UUID worker) {
        var bodies = BODIES.get(level);
        var body = bodies == null ? null : bodies.get(worker);
        if (body == null || !site.equals(body.observedSite) || !body.citizen.isAlive()
                || level.getEntity(worker) != body.citizen) return null;
        long age = level.getGameTime() - body.observedAt;
        return age >= 0 && age <= 1 ? body.citizen.activity() : null;
    }

    /** Read-only crew event snapshot for the real-client acceptance fixture. */
    public static List<NewTownCrew.Event> crewEvents(ServerLevel level, UUID buildingId) {
        if (level == null || buildingId == null) {
            return List.of();
        }
        Map<UUID, NewTownCrew.Board> boards = CREW_BOARDS.get(level);
        if (boards == null) {
            return List.of();
        }
        NewTownCrew.Board board = boards.get(buildingId);
        return board == null ? List.of() : board.events();
    }

    /** Drains the bounded crew diagnostic queue; only high-volume fixtures call this. */
    public static List<NewTownCrew.Event> drainCrewEvents(ServerLevel level, UUID buildingId) {
        if (level == null || buildingId == null) {
            return List.of();
        }
        Map<UUID, NewTownCrew.Board> boards = CREW_BOARDS.get(level);
        if (boards == null) {
            return List.of();
        }
        NewTownCrew.Board board = boards.get(buildingId);
        return board == null ? List.of() : board.drainEvents();
    }

    /** Read-only aggregate material requests currently held by the live crew board. */
    public static Map<String, Integer> crewDemand(ServerLevel level, UUID buildingId) {
        if (level == null || buildingId == null) {
            return Map.of();
        }
        Map<UUID, NewTownCrew.Board> boards = CREW_BOARDS.get(level);
        if (boards == null) {
            return Map.of();
        }
        NewTownCrew.Board board = boards.get(buildingId);
        return board == null ? Map.of() : board.demand();
    }

    /** Read-only multi-site logistics events for the stage-4 real-client fixture. */
    public static List<NewTownLogistics.Event> logisticsEvents(ServerLevel level, UUID townId) {
        NewTownLogistics.Board board = logisticsBoard(level, townId, false);
        return board == null ? List.of() : board.events();
    }

    /** Read-only gather-fallback shortage events for the Round-42 real-client fixture. */
    public static List<NewTownLogistics.Event> gatherNoticeEvents(ServerLevel level, UUID buildingId) {
        NewTownLogistics.Board board = gatherNoticeBoard(level, buildingId, false);
        return board == null ? List.of() : board.events();
    }

    /** Only offer raw iron where the original crew can use a real, already installed furnace. */
    public static boolean canSmeltLanternIron(ServerLevel level, Town town, BuildingInstance hall) {
        return lanternKiln(level, town, hall, false) != null;
    }

    private static BlockPos lanternKiln(ServerLevel level, Town town, BuildingInstance hall, boolean pendingOnly) {
        if (town.citizenCount() < 2 || !BuildingType.isKind(hall.typeId, "town_hall")
                || !hall.hasSiteChest || !hall.buildTasks.isEmpty() || !TownStorage.foundationDepot(level, hall)) return null;
        var plan = hall.type().buildSteps(hall.level);
        BlockPos empty = null;
        for (int i = 0; i < Math.min(hall.placedSteps, plan.size()); i++) {
            if (!plan.get(i).state().is(Blocks.FURNACE)) continue;
            var target = TownStructures.targetFor(hall, plan.get(i));
            if (target == null) continue;
            var p = target.pos();
            if (!level.isLoaded(p) || !(level.getBlockEntity(p) instanceof net.minecraft.world.level.block.entity.FurnaceBlockEntity kiln)) continue;
            var data = ((net.neoforged.neoforge.common.extensions.IBlockEntityExtension) kiln).getPersistentData();
            if (data.hasUUID("civitas_stone_site")) {
                if (hall.id.equals(data.getUUID("civitas_stone_site")) && data.getBoolean("civitas_cutter_iron")) return p;
                continue;
            }
            if (!pendingOnly && empty == null && kiln.isEmpty() && !data.hasUUID("civitas_charcoal_site")
                    && !data.hasUUID("civitas_glass_site") && !McBuildModule.playerLocked(level, p.getX(), p.getY(), p.getZ())
                    && !level.getBlockState(p).getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.LIT))
                empty = p;
        }
        return empty;
    }

    /** A furnace reserved for this hall's lantern iron or charcoal still holds its batch. */
    private static boolean lanternKilnBusy(ServerLevel level, BuildingInstance hall, boolean cookingOnly) {
        if (!BuildingType.isKind(hall.typeId, "town_hall")) return false;
        var plan = hall.type().buildSteps(hall.level);
        for (int i = 0; i < Math.min(hall.placedSteps, plan.size()); i++) {
            if (!plan.get(i).state().is(Blocks.FURNACE)) continue;
            var target = TownStructures.targetFor(hall, plan.get(i));
            if (target == null) continue;
            var p = target.pos();
            if (!level.isLoaded(p) || !(level.getBlockEntity(p) instanceof net.minecraft.world.level.block.entity.FurnaceBlockEntity kiln)) continue;
            var data = ((net.neoforged.neoforge.common.extensions.IBlockEntityExtension) kiln).getPersistentData();
            // An ordinary furnace carries neither tag: check before reading or the
            // whole server tick throws on the missing UUID.
            boolean iron = data.hasUUID("civitas_stone_site")
                    && hall.id.equals(data.getUUID("civitas_stone_site")) && data.getBoolean("civitas_cutter_iron");
            boolean charcoal = data.hasUUID("civitas_charcoal_site")
                    && hall.id.equals(data.getUUID("civitas_charcoal_site"));
            if (!iron && !charcoal) continue;
            if (!cookingOnly) return true;
            if (level.getBlockState(p).getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.LIT)
                    && !kiln.getItem(0).isEmpty()) return true;
        }
        return false;
    }

    private static net.minecraft.world.level.block.entity.FurnaceBlockEntity pendingGlass(
            ServerLevel level, BuildingInstance host, UUID site) {
        var steps = host.type().buildSteps(host.level);
        for (int i = 0; i < Math.min(host.placedSteps, steps.size()); i++) {
            if (!steps.get(i).state().is(Blocks.FURNACE)) continue;
            var target = TownStructures.targetFor(host, steps.get(i));
            if (target == null || !level.isLoaded(target.pos())
                    || !(level.getBlockEntity(target.pos()) instanceof net.minecraft.world.level.block.entity.FurnaceBlockEntity kiln)) continue;
            var data = ((net.neoforged.neoforge.common.extensions.IBlockEntityExtension) kiln).getPersistentData();
            if (data.hasUUID("civitas_glass_site") && site.equals(data.getUUID("civitas_glass_site"))) return kiln;
        }
        return null;
    }

    /** Drains the bounded multi-site diagnostics queue. */
    public static List<NewTownLogistics.Event> drainLogisticsEvents(ServerLevel level, UUID townId) {
        NewTownLogistics.Board board = logisticsBoard(level, townId, false);
        return board == null ? List.of() : board.drainEvents();
    }

    /** Read-only live-body lookup probe for the real-path acceptance fixture. */
    public static boolean logisticsBodyPresent(ServerLevel level, String actorId) {
        return liveBody(level, actorId) != null;
    }

    /** Read-only body-key snapshot for the real-path acceptance fixture. */
    public static String logisticsBodyIds(ServerLevel level) {
        Map<UUID, LiveBody> bodies = BODIES.get(level);
        if (bodies == null) {
            return "<no-map>";
        }
        return bodies.keySet().stream().map(UUID::toString).sorted().toList().toString();
    }

    /** Read-only grounded-state snapshot for the real-path acceptance fixture. */
    public static String logisticsBodySnapshot(ServerLevel level, String actorId) {
        LiveBody body = liveBody(level, actorId);
        if (body == null) {
            return "missing";
        }
        return "pos=" + body.citizen.blockPosition().toShortString()
                + " onGround=" + body.citizen.onGround()
                + " water=" + body.citizen.isInWater()
                + " lava=" + body.citizen.isInLava();
    }

    /** True once the live body can run vanilla navigation from a grounded state. */
    public static boolean logisticsBodyReady(ServerLevel level, String actorId) {
        LiveBody body = liveBody(level, actorId);
        return body != null
                && (body.citizen.onGround() || body.citizen.isInWater() || body.citizen.isInLava());
    }

    /** Read-only local container exposure probe for the real-path acceptance fixture. */
    public static boolean logisticsLocallyExposed(ServerLevel level, String actorId, BlockPos work) {
        LiveBody body = liveBody(level, actorId);
        return body != null && work != null && containerExposed(body, work);
    }

    /** Read-only real navigation probe from one live hauler to a local stand around work. */
    public static boolean logisticsPathReachable(ServerLevel level, String actorId, BlockPos work) {
        LiveBody body = liveBody(level, actorId);
        return body != null && work != null && body.hasReachableApproach(work);
    }

    /** Drains only the bounded dedicated mine leg diagnostics. */
    public static List<NewTownLogistics.Event> drainMineLogisticsEvents(ServerLevel level, UUID townId) {
        NewTownLogistics.Board board = logisticsBoard(level, townId, false);
        return board == null ? List.of() : board.drainMineEvents();
    }

    private static LiveBody liveBody(ServerLevel level, String actorId) {
        if (level == null || actorId == null || actorId.isBlank()) {
            return null;
        }
        Map<UUID, LiveBody> bodies = BODIES.get(level);
        if (bodies == null) {
            return null;
        }
        try {
            return bodies.get(UUID.fromString(actorId));
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static boolean homeRest(ServerLevel level, Town town, LiveBody body, long now, McSettleSession session) {
        var citizen = body.citizen;
        var home = citizen.homeId() == null ? null : town.buildings.get(citizen.homeId());
        boolean night = com.civitas.ai.mc.need.McNeedWorld.night(level.getDayTime());
        if (home == null || !residentialSite(home)) return false;
        var resident = town.citizens.get(citizen.getUUID());
        if (resident == null || !resident.alive || !home.id.equals(resident.homeId)) return false;
        if (citizen.isSleeping()) {
            if (!night || !home.isOperational()) {
                citizen.stopSleeping();
                if (home.isOperational() && BuildingType.isKind(home.typeId, "house_double")) {
                    body.homeExit = null;
                    body.leaveHomeUntil = now + 200;
                }
                body.activity("起床");
                return false;
            }
            if (now % 20 == 0) citizen.setEnergy(Math.min(100, citizen.energy() + 4));
            body.activity("在家睡觉");
            return true;
        }
        if (!night && now < body.leaveHomeUntil && home.isOperational() && !citizen.isPassenger()) {
            var landing = body.homeExit;
            if (landing != null && body.feet().getX() == landing.getX() && body.feet().getZ() == landing.getZ()
                    && McNavPassage.canStand(level, landing)) {
                // Navigation can finish with the back of the hitbox still on the path.
                // Settle on the outside floor before accepting a distant work target.
                double x = landing.getX() + 0.5, z = landing.getZ() + 0.5;
                if (!citizen.onGround() || citizen.distanceToSqr(x, landing.getY(), z) > 0.04) {
                    citizen.getNavigation().stop();
                    citizen.getMoveControl().setWantedPosition(x, landing.getY(), z, 0.45);
                    body.activity("走出院门");
                    return true;
                }
            }
            if (body.routeThroughGate(home, false)) {
                body.activity("从院门出发");
                return true;
            }
            body.leaveHomeUntil = 0;
        }
        if (!night || !home.isOperational()
                || citizen.isPassenger()
                || com.civitas.town.PoliceDuty.POLICE_JOB.equals(body.job())) return false;
        if (now < body.nextBedCheck) return body.homebound;
        body.nextBedCheck = now + 10;
        body.homebound = false;
        // A stable order keeps two residents from pathing to the same empty bed.
        BlockPos preferred = null;
        if (BuildingType.isKind(home.typeId, "house_double")) {
            var residents = town.aliveCitizens().stream().filter(c -> home.id.equals(c.homeId))
                    .sorted(Comparator.comparing((com.civitas.town.CitizenRecord c) -> !c.entityId.equals(home.ownerId))
                            .thenComparing(c -> c.entityId)).toList();
            var beds = home.type().buildSteps(home.level).stream().filter(s -> s.state().getBlock() instanceof BedBlock
                    && s.state().getValue(BedBlock.PART) == BedPart.FOOT)
                    .map(s -> TownStructures.targetFor(home,s).pos()).distinct().toList();
            int index = residents.indexOf(resident);
            if (index < 0 || index >= beds.size()) return false;
            preferred = beds.get(index);
        }
        var assigned = preferred;
        var foot = TownStructures.findFreeBed(level, home, p -> assigned != null && !p.equals(assigned));
        if (foot == null) return false;
        var state = level.getBlockState(foot);
        var head = level.getBlockState(foot.relative(state.getValue(BedBlock.FACING)));
        if (!head.is(state.getBlock()) || head.getValue(BedBlock.PART) != BedPart.HEAD
                || head.getValue(BedBlock.FACING) != state.getValue(BedBlock.FACING)
                || head.getValue(BedBlock.OCCUPIED) || state.getValue(BedBlock.OCCUPIED)) return false;
        body.homebound = true;
        if (citizen.distanceToSqr(net.minecraft.world.phys.Vec3.atCenterOf(foot)) <= 9 && CitizenBlocks.inReach(citizen, foot)) {
            citizen.getNavigation().stop();
            citizen.startSleeping(foot);
            body.activity("在家睡觉");
        } else {
            if (home.contains(body.feet())) {
                BlockPos best = null;
                for (var p : BlockPos.betweenClosed(foot.offset(-2, 0, -2), foot.offset(2, 0, 2))) {
                    if (p.distSqr(foot) > 4 || !home.contains(p) || !McNavPassage.canStand(level, p)
                            || !CitizenBlocks.clearSight(level, p, foot, citizen) || !body.canReachStand(p)) continue;
                    if (best == null || p.distSqr(foot) < best.distSqr(foot)) best = p.immutable();
                }
                if (best != null) body.moveToStand(best);
                else body.moveTo(foot.getX(), foot.getY(), foot.getZ());
            } else body.approachKiln(foot, home, now, session);
            body.activity("回家休息");
        }
        return true;
    }

    public static void tick(ServerLevel level, CivitasAiRuntime runtime) {
        if (level == null || runtime == null || !runtime.drivesThisLevel()) {
            return;
        }
        TownSavedData towns = TownSavedData.get(level.getServer());
        List<CitizenEntity> citizens = new ArrayList<>();
        for (CitizenEntity citizen : level.getEntities(
                net.minecraft.world.level.entity.EntityTypeTest.forClass(CitizenEntity.class),
                entity -> true)) {
            citizens.add(citizen);
        }
        McNeedLedger ledger = McNeedModule.ledger(level);
        ledger.beginFrame();
        var session = McSettleModule.session(level);
        NewTownScan.Memory memory = GROVES.computeIfAbsent(level, ignored -> new NewTownScan.Memory());
        long now = level.getGameTime();
        for (Town town : towns.towns()) {
            if (town == null || town.dimension == null || !town.dimension.equals(level.dimension())) {
                continue;
            }
            if (!runtime.isNewAiEnabled(town.id)) {
                continue;
            }
            String townKey = town.id.toString();
            Map<UUID, LiveBody> bodies = BODIES.computeIfAbsent(level, ignored -> new HashMap<>());
            List<NewTownBrain.Body> people = new ArrayList<>();
            for (CitizenEntity citizen : citizens) {
                if (com.civitas.town.BreadMeal.locked(town, citizen.getUUID())) continue;
                if (town.id.equals(citizen.townId()) && citizen.isAlive()) {
                    if (citizen.tickNewHunger()) {
                        syncFoodRecord(town, citizen);
                        com.civitas.town.TownManager.markDirty(level);
                    }
                    LiveBody body = bodies.get(citizen.getUUID());
                    if (body == null || body.citizen != citizen || !townKey.equals(body.townKey)) {
                        body = new LiveBody(level, runtime, citizen, townKey);
                        bodies.put(citizen.getUUID(), body);
                    }
                    if (!body.leaveFenceEdge(town, now) && !homeRest(level, town, body, now, session)) people.add(body);
                }
            }
            // Only a meal or an actual trip to buy food occupies the worker.
            // When the market is missing or empty, workers must still be able
            // to build it, grow wheat and deliver the first loaf.
            Set<String> foodBusy = new HashSet<>();
            for (NewTownBrain.Body raw : people) {
                if (raw instanceof LiveBody body && tickCitizenFood(level, town, body, now, session)) {
                    foodBusy.add(body.id());
                }
            }
            BakeryProduction.tick(level, town, now);
            // R85: police officers (on duty or suspended) are never town labour.
            Set<String> policeBusy = new HashSet<>();
            com.civitas.town.PoliceDuty.reconcile(level, town, now);
            for (NewTownBrain.Body raw : people) {
                if (raw instanceof LiveBody body
                        && com.civitas.town.PoliceDuty.POLICE_JOB.equals(body.job())) {
                    policeBusy.add(body.id());
                    if (!foodBusy.contains(body.id())) {
                        com.civitas.town.CitizenRecord record = town.citizens.get(body.citizen.getUUID());
                        if (record != null) {
                            com.civitas.town.PoliceDuty.drive(level, town, body.citizen, now);
                        }
                    }
                }
            }
            Set<String> bakeryBusy = tickBakeryWheat(level, town, people, session, foodBusy, now);
            var unavailable = new HashSet<>(foodBusy);
            unavailable.addAll(bakeryBusy);
            bakeryBusy.addAll(tickBakeryLogistics(level, town, people, unavailable, now));
            Set<String> deliveryUnavailable = new HashSet<>(foodBusy);
            deliveryUnavailable.addAll(bakeryBusy);
            Set<String> deliveryBusy = tickMarketDeliveries(level, town, people, deliveryUnavailable, now);
            Set<String> reliefBusy = new HashSet<>();
            for (NewTownBrain.Body raw : people) {
                if (!(raw instanceof LiveBody body) || foodBusy.contains(body.id())
                        || bakeryBusy.contains(body.id()) || deliveryBusy.contains(body.id())
                        || policeBusy.contains(body.id())) {
                    continue;
                }
                if (body.needsRelief() && !body.shouldDeferReliefForFill() && body.relieveCargo()) {
                    reliefBusy.add(body.id());
                }
            }
            List<NewTownBrain.Body> workPeople = new ArrayList<>(people.size());
            for (NewTownBrain.Body raw : people) {
                if (!(raw instanceof LiveBody body) || (!foodBusy.contains(body.id())
                        && !bakeryBusy.contains(body.id()) && !deliveryBusy.contains(body.id())
                        && !policeBusy.contains(body.id()) && !reliefBusy.contains(body.id()))) {
                    workPeople.add(raw);
                }
            }
            mendWarehouse(level, town, workPeople, session, now);
            List<NewTownBrain.Site> sites = new ArrayList<>();
            for (BuildingInstance building : town.buildings.values()) {
                if (building == null || building.status == null || !building.status.underWorks()) {
                    continue;
                }
                if (building.status == BuildingStatus.CONSTRUCTION && building.buildTasks.isEmpty()
                        && TownStructures.reconcileBuiltPrefix(level, building)) {
                    TownManager.onBuildingCompleted(level, town, building, null);
                    continue;
                }
                TownStructures.BuildTarget target = TownStructures.currentBuildTarget(building);
                if (target == null || target.itemId() == null || target.itemId().isBlank()) {
                    continue;
                }
                var site = new LiveSite(level, town, building, target);
                if (building.status == BuildingStatus.CONSTRUCTION && building.buildTasks.isEmpty()
                        && BuildingType.isKind(building.typeId, "warehouse") && TownStorage.foundationDepot(level, building))
                    site.inspectWarehouse();
                if (building.status == BuildingStatus.CONSTRUCTION && building.buildTasks.isEmpty()
                        && site.target.state().is(Blocks.GRASS_BLOCK) && TownStorage.foundationDepot(level, building)
                        && useDirtForTurf(TownStorage.countSite(level, building, "minecraft:grass_block"), workPeople)) {
                    // The blueprint already accepts soil. Place the actual paid dirt,
                    // leaving turf growth to vanilla instead of minting grass blocks.
                    site.target = new TownStructures.BuildTarget(site.target.pos(), Blocks.DIRT.defaultBlockState(),
                            NewTownBrain.DIRT, false);
                }
                McBuildModule.noteSite(level, building.id.toString(), site.itemId());
                sites.add(site);
            }
            BlockPos origin = town.center != null ? town.center
                    : people.isEmpty() ? BlockPos.ZERO : ((LiveBody) people.get(0)).feet();
            if (sites.size() > 1 && logisticsBoard(level, town.id, false) == null)
                scheduleUnboxed(level, town, sites, workPeople, now);
            NewTownBrain.Depot depot = null;
            if (!sites.isEmpty() && sites.getFirst() instanceof LiveSite liveSite) {
                if (liveSite.building.status == BuildingStatus.UPGRADING) {
                    depot = new WarehouseDepot(level, town);
                } else if (liveSite.building.hasSiteChest
                        && TownStorage.siteContainer(level, liveSite.building) != null) {
                    depot = new LiveDepot(level, liveSite.building);
                }
            }
            boolean lumberProduction = hasDedicatedLumberWorkplace(level, town);
            boolean mineProduction = hasDedicatedMineWorkplace(level, town);
            List<NewTownBrain.Body> sitePeople = withoutDedicatedProducers(workPeople, lumberProduction, mineProduction);
            assignFarmWork(level, town, sitePeople, session, sites.isEmpty());
            LiveGrove grove = new LiveGrove(level, town, memory, origin, level.getGameTime(), sites);
            // The first flowers come well before an operational farm. Start
            // the seed plot while there is still daylight for natural growth.
            if (sitePeople.size() >= 3 && sites.size() == 1 && sites.getFirst() instanceof LiveSite site
                    && depot instanceof LiveDepot && BuildingType.isKind(site.building.typeId, "town_hall")
                    && site.building.status != BuildingStatus.UPGRADING && town.townHall() == null
                    && town.foundingGrant < 0 && site.building.buildTasks.isEmpty() && !site.needsLeveling()
                    && NewTownAccessSavedData.get(level.getServer()).find(site.building.id) == null) {
                var gardener = grove.tendFoundingPlot(sitePeople, site, session);
                if (gardener != null) {
                    NewTownBrain.claim(runtime.owners(), gardener.id(), townKey);
                    ledger.noteWorker(gardener.id());
                    sitePeople = new ArrayList<>(sitePeople);
                    sitePeople.remove(gardener);
                    workPeople.remove(gardener);
                }
            }
            // Finish harvesting the marked seed nursery even after the flower order advances.
            if (sitePeople.size() > 1 && !sites.isEmpty()) {
                String lanternOrder = sites.getFirst() instanceof LiveSite first ? first.itemId() : null;
                for (var hut : town.buildings.values()) {
                    if (!BuildingType.isKind(hut.typeId, "builder_hut")) continue;
                    sitePeople = new ArrayList<>(sitePeople);
                    for (var person : sitePeople) {
                        if (person instanceof LiveBody gardener && gardener.count(SEEDS) < 4
                                && !holdGrowerForLantern(lanternOrder, NewTownBrain.lanternIron(gardener) > 0,
                                        gardener.count("minecraft:torch") > 0)
                                && grove.seedPlot(gardener, session, hut, null)) {
                            sitePeople.remove(person);
                            workPeople.remove(person);
                            break;
                        }
                    }
                }
            }
            Set<String> lumberInProgress = lumberProduction
                    ? dedicatedLumberInProgressItems(level, town, workPeople, grove) : Set.of();
            Set<String> mineInProgress = mineProduction
                    ? dedicatedMineInProgressItems(level, town, workPeople, sites) : Set.of();
            Set<String> productionInProgress = new LinkedHashSet<>(lumberInProgress);
            productionInProgress.addAll(mineInProgress);
            boolean crewHandled = false;
            boolean multiBoardActive = logisticsBoard(level, town.id, false) != null
                    || (mineProduction && mineSitesNeedCobble(sites));
            // Entity iteration order can change on reload. Keep the worker who
            // picked up this batch on the job, including the trip out of the hall.
            if (!multiBoardActive && sites.size() == 1 && sites.getFirst() instanceof LiveSite shop
                    && shopConstruction(shop.building) && !shop.building.hasSiteChest && !shop.needsLeveling()
                    && NewTownAccessSavedData.get(level.getServer()).find(shop.building.id) == null) {
                sitePeople = preferEquippedBuilder(sitePeople, shop.itemId());
            }
            if (sites.isEmpty()) {
                removeLogisticsBoard(level, town.id);
                removeGatherNoticeBoards(level);
            } else if (!multiBoardActive && sites.getFirst() instanceof LiveSite home
                    && (residentialSite(home.building)
                        || BuildingType.isKind(home.building.typeId, "builder_hut") && "minecraft:white_carpet".equals(home.itemId()))
                    && home.building.status == BuildingStatus.AWAITING_MATERIALS
                    && !home.building.hasSiteChest && home.building.buildTasks.isEmpty()
                    && !home.needsLeveling()) {
                prepareFoundation(level, town, home.building, sitePeople, grove, session, runtime, ledger);
                crewHandled = true;
            } else if (!multiBoardActive && sites.getFirst() instanceof LiveSite crop
                    && !crop.building.hasSiteChest
                    && (BuildingType.isKind(crop.building.typeId, "farm") && crop.building.placedSteps > 0
                        || shopConstruction(crop.building) && !crop.needsLeveling())
                    && (NewTownBrain.needsExternalSupply(crop.itemId()) || NewTownBrain.furniture(crop.itemId())
                        || "minecraft:cobblestone".equals(crop.itemId()))
                    && !crop.alreadyBuilt() && !crop.obstructed()
                    && fetchFieldSupplies(level, town, crop, sitePeople, session, runtime, ledger, grove)) {
                crewHandled = true;
            } else if (!multiBoardActive && sites.getFirst() instanceof LiveSite field
                    && (BuildingType.isKind(field.building.typeId, "farm") && field.building.placedSteps > 0
                        || shopConstruction(field.building) && !field.needsLeveling())
                    && !field.building.hasSiteChest
                    && !field.alreadyBuilt() && !field.obstructed()
                    && ("minecraft:oak_planks".equals(field.itemId()) || field.itemId().endsWith("_log"))
                    && fetchWarehouseTimber(level, town, field.building, field.itemId(), sitePeople, session, runtime, ledger, grove)) {
                crewHandled = true;
            } else if (!multiBoardActive && depot instanceof LiveDepot && sites.getFirst() instanceof LiveSite home
                    && residentialSite(home.building)
                    && TownStorage.foundationDepot(level, home.building) && home.building.buildTasks.isEmpty()
                    && ("minecraft:oak_planks".equals(home.itemId()) || home.itemId().endsWith("_log")
                        || NewTownBrain.needsExternalSupply(home.itemId()))
                    && depot.count(home.itemId()) == 0
                    && (deliverHousingMaterial(level,town,home.itemId(),sitePeople,session,runtime,ledger,grove,depot)
                        || !NewTownBrain.needsExternalSupply(home.itemId()) && fetchWarehouseTimber(level, town, home.building, home.itemId(), sitePeople, session, runtime, ledger, grove))) {
                crewHandled = true;
            } else if (sites.size() == 1 && !multiBoardActive && sites.getFirst() instanceof LiveSite liveSite) {
                var site = liveSite.building;
                if ((site.status == BuildingStatus.CONSTRUCTION || site.status == BuildingStatus.AWAITING_MATERIALS)
                        && (BuildingType.isKind(site.typeId, "town_hall")
                            || BuildingType.isKind(site.typeId, "warehouse") && town.townHall() != null
                            && town.buildings.values().stream().noneMatch(b -> b.isOperational()
                                    && BuildingType.isKind(b.typeId, "warehouse")))
                        && site.buildTasks.isEmpty() && !site.hasSiteChest && !liveSite.needsLeveling()) {
                    prepareFoundation(level, town, site, sitePeople, grove, session, runtime, ledger);
                    crewHandled = true;
                } else if (!(depot instanceof LiveDepot && TownStorage.foundationDepot(level, site))
                        || BuildingType.isKind(site.typeId,"house_double") && depot != null
                        && ("minecraft:oak_planks".equals(liveSite.itemId()) || liveSite.itemId().endsWith("_log") || "minecraft:stone_bricks".equals(liveSite.itemId()))
                        && depot.count(liveSite.itemId()) >= 2
                        && NewTownAccessSavedData.get(level.getServer()).find(site.id) == null) {
                    crewHandled = tickCrew(level, runtime.owners(), townKey, town, liveSite, sitePeople, ledger, session,
                        depot, productionInProgress, mineInProgress);
                }
            } else {
                crewHandled = tickMultiSite(level, runtime.owners(), townKey, town, sites, sitePeople, ledger, session,
                        multiBoardActive, lumberInProgress, mineInProgress);
            }
            if (!crewHandled) {
                NewTownBrain.tick(true, sitePeople, sites, grove,
                        runtime.owners(), ledger, session, townKey, depot);
            }
            for (var raw : sites) {
                var live = (LiveSite) raw;
                if (live.building.status == BuildingStatus.AWAITING_MATERIALS
                        || !crewHandled && raw == sites.getFirst()) {
                    notifyFallbackLogShortage(level, town, live, workPeople, grove, people, foodBusy);
                }
            }
            if (lumberProduction) {
                tickDedicatedLumberjacks(level, town, workPeople, grove, session, ledger, runtime.owners(), townKey);
            }
            if (mineProduction) {
                tickDedicatedMiners(level, town, workPeople, sites, session, ledger, runtime.owners(), townKey);
            }
            cleanupCompletedAccess(level, town, bodies);
            if (!people.isEmpty()) {
                McNeedModule.note(level);
            }
        }
    }

    static boolean useDirtForTurf(int stock, List<NewTownBrain.Body> workers) {
        return stock == 0 && workers.stream().noneMatch(b -> b.count("minecraft:grass_block") > 0);
    }

    // The town tick chooses one maker. Craft and place in one server action so
    // the only restart states are real inventory and the blocks already built.
    static boolean mayYieldForIron(String target, boolean waiting, boolean hasBox, boolean tasks, boolean access) {
        return waiting && !hasBox && !tasks && !access && "minecraft:stonecutter".equals(target);
    }

    private static void scheduleUnboxed(ServerLevel level, Town town, List<NewTownBrain.Site> sites,
                                        List<NewTownBrain.Body> people, long now) {
        var head = (LiveSite) sites.getFirst();
        var plot = head.building;
        if (plot.status != BuildingStatus.AWAITING_MATERIALS || plot.hasSiteChest || !plot.buildTasks.isEmpty()) return;
        var towers = ACCESS.get(level);
        var saved = NewTownAccessSavedData.get(level.getServer());
        for (int i = 0; i < sites.size(); i++) {
            var other = (LiveSite) sites.get(i);
            var b = other.building;
            boolean waiting = b.status == BuildingStatus.AWAITING_MATERIALS && !b.hasSiteChest;
            boolean autonomous = (b.status == BuildingStatus.CONSTRUCTION || b.status == BuildingStatus.AWAITING_MATERIALS)
                    && TownStorage.foundationDepot(level, b);
            if ((!waiting && !autonomous) || !b.buildTasks.isEmpty()) return;
            if (towers != null && towers.containsKey(other.id()) || saved.find(b.id) != null) {
                if (i > 0) java.util.Collections.swap(sites, 0, i);
                return;
            }
        }
        var retry = WAITING_IRON.get(plot);
        if (!mayYieldForIron(head.itemId(), retry != null, plot.hasSiteChest, !plot.buildTasks.isEmpty(), false)) return;
        if (now >= retry) {
            var boxes = TownStorage.warehouseContainers(level, town);
            for (String item : List.of("minecraft:stonecutter", "minecraft:iron_ingot", "minecraft:raw_iron")) {
                if (TownStorage.count(boxes, item) > 0 || people.stream().anyMatch(b -> b.count(item) > 0)) {
                    WAITING_IRON.remove(plot);
                    return;
                }
            }
            WAITING_IRON.put(plot, now + 60);
        }
        for (int i = 1; i < sites.size(); i++) {
            if (!"minecraft:stonecutter".equals(sites.get(i).itemId())) {
                java.util.Collections.swap(sites, 0, i);
                return;
            }
        }
    }

    private static boolean residentialSite(BuildingInstance site) {
        return BuildingType.isKind(site.typeId, "house") || BuildingType.isKind(site.typeId, "house_double");
    }

    private static boolean deliverHousingMaterial(ServerLevel level, Town town, String item, List<NewTownBrain.Body> people,
                                         McSettleSession session, CivitasAiRuntime runtime, McNeedLedger ledger,
                                         LiveGrove grove, NewTownBrain.Depot depot) {
        var hauler = people.stream().filter(w -> w.job().contains("hauler")).map(w -> (LiveBody)w).findFirst().orElse(null);
        if (hauler == null || people.stream().anyMatch(w -> w.job().contains("builder") && w.count(item)>0)) return false;
        var supplies = TownStorage.warehouseContainers(level,town);
        if (hauler.count(item)==0 && (hauler.roomFor(item)==0 || TownStorage.count(supplies,item)==0)) return false;
        NewTownBrain.claim(runtime.owners(),hauler.id(),town.id.toString());
        ledger.noteWorker(hauler.id());
        if (hauler.count(item)>0) {
            int before = hauler.count(item);
            NewTownBrain.depositToDepot(session,hauler,depot,item);
            if (before > hauler.count(item)) Civitas.LOGGER.info("Housing delivery {} x{} stock={}",item,before-hauler.count(item),depot.count(item));
        } else grove.fetchFurnitureSupply(hauler,session,supplies,item,8);
        return true;
    }

    private static boolean fetchFieldSupplies(ServerLevel level, Town town, LiveSite field,
                                              List<NewTownBrain.Body> people, McSettleSession session,
                                              CivitasAiRuntime runtime, McNeedLedger ledger, LiveGrove grove) {
        String item = field.itemId();
        if (people.stream().anyMatch(b -> b.count(item) > 0)) return false;
        boolean shop = shopConstruction(field.building);
        String preferred = shop ? "builder" : "hauler";
        var carrier = people.stream().filter(b -> b.roomFor(item) > 0).map(b -> (LiveBody)b)
                .min(Comparator.comparingInt(b -> b.job().contains(preferred) ? 0 : 1)).orElse(null);
        if (carrier == null) return false;
        var boxes = TownStorage.warehouseContainers(level, town);
        boolean locallyAvailable = NewTownBrain.furniture(item) || "minecraft:cobblestone".equals(item);
        if (locallyAvailable && TownStorage.count(boxes, item) == 0) return false;
        NewTownBrain.claim(runtime.owners(), carrier.id(), town.id.toString());
        ledger.noteWorker(carrier.id());
        if (level.getGameTime() % 5 != 0) return true;
        var farm = field.building;
        int need = remainingBatch(level, farm, item, 16);
        if (need == 0) return false;
        if (!grove.fetchFurnitureSupply(carrier, session, boxes, item, Math.min(need, carrier.roomFor(item)))) {
            carrier.activity((shop ? "等待商铺物料 " : "等待农场物料 ") + item);
            if (TownStorage.count(boxes, item) == 0)
                TownManager.notifyMayorMaterialShortage(level, town, farm, item, need);
        }
        return true;
    }

    private static int remainingBatch(ServerLevel level, BuildingInstance site, String item, int limit) {
        return remainingBatch(level, site, item, limit, false);
    }

    private static int remainingBatch(ServerLevel level, BuildingInstance site, String item, int limit,
                                      boolean contiguous) {
        var steps = site.type().buildSteps(site.level);
        // Request and pick up only the current course. Future floors can have
        // different materials or already installed cells after a restart.
        boolean layerOnly = !contiguous && (BuildingType.isKind(site.typeId, "town_hall") || shopConstruction(site));
        int need = 0;
        for (int i = site.placedSteps; i < steps.size() && need < limit; i++) {
            if (layerOnly && steps.get(i).y() != steps.get(site.placedSteps).y()) break;
            var target = TownStructures.targetFor(site, steps.get(i));
            if (target != null && item.equals(target.itemId()) && level.isLoaded(target.pos())
                    && !TownStructures.equivalent(level.getBlockState(target.pos()), target.state())
                    && !McBuildModule.playerLocked(level, target.pos().getX(), target.pos().getY(), target.pos().getZ()))
                need++;
            else if (contiguous) break;
        }
        return need;
    }

    static List<NewTownBrain.Body> preferEquippedBuilder(List<NewTownBrain.Body> people, String item) {
        int first = -1;
        for (int i = 0; i < people.size(); i++) {
            var worker = people.get(i);
            if (worker.job() == null || !worker.job().contains("builder")) continue;
            if (first < 0) first = i;
            if (worker.count(item) <= 0) continue;
            if (first == i) return people;
            var crew = new ArrayList<>(people);
            crew.set(i, crew.get(first));
            crew.set(first, worker);
            return crew;
        }
        return people;
    }

    // Vanilla can cut diagonally back through the yard when the destination
    // is beside or behind the hall. Include the outer courtyard row (-2)
    // and perimeter (-1) until the worker clears the nearer corner.
    static BlockPos hallFrontTurn(BlockPos front, net.minecraft.core.Direction outward,
                                  int originX, int originZ, int[] size, BlockPos feet, BlockPos destination) {
        boolean acrossX = outward.getStepZ() != 0;
        int along = (feet.getX() - front.getX()) * outward.getStepX()
                + (feet.getZ() - front.getZ()) * outward.getStepZ();
        int goal = (destination.getX() - front.getX()) * outward.getStepX()
                + (destination.getZ() - front.getZ()) * outward.getStepZ();
        if (along < -2 || along > 2 || goal >= 0) return null;
        int lower = acrossX ? originX : originZ;
        int upper = lower + size[acrossX ? 0 : 1] - 1;
        int lateral = acrossX ? feet.getX() : feet.getZ();
        if (lateral < lower - 1 || lateral > upper + 1) return null;
        int preferred = acrossX ? destination.getX() : destination.getZ();
        int side = preferred - lower <= upper - preferred ? lower - 3 : upper + 3;
        return acrossX ? new BlockPos(side, feet.getY(), front.getZ())
                : new BlockPos(front.getX(), feet.getY(), side);
    }

    private static boolean shopConstruction(BuildingInstance site) {
        return (site.status == BuildingStatus.CONSTRUCTION || site.status == BuildingStatus.AWAITING_MATERIALS)
                && site.buildTasks.isEmpty()
                && (BuildingType.isKind(site.typeId, "market") || BuildingType.isKind(site.typeId, "bakery"));
    }

    static boolean fetchShopLog(int held, int stored, int posts) {
        return held <= posts && held + stored > posts;
    }

    private static boolean fetchWarehouseTimber(ServerLevel level, Town town, BuildingInstance site, String item, List<NewTownBrain.Body> people,
                                             McSettleSession session, CivitasAiRuntime runtime, McNeedLedger ledger, LiveGrove grove) {
        var builder = people.stream().filter(b -> b.job().contains("builder")).map(b -> (LiveBody)b).findFirst().orElse(null);
        String requested = item;
        String log = item.endsWith("_log") ? item : NewTownBrain.logFor(item);
        // Posts already carried for a shop do not replace a requested board.
        // Prefer the finished material even when this worker has raw logs.
        boolean shop = shopConstruction(site);
        if (builder == null || builder.roomFor(item) == 0 || builder.count(item) > 0
                || !shop && builder.count(log) > 0) return false;
        var boxes = TownStorage.warehouseContainers(level, town);
        var source = findReachableWarehouseSource(builder, boxes, item, level.getGameTime());
        int batch = item.equals(log) ? 1 : 8;
        // A distant building site may be outside a single navigation search.
        // Keep the real stock as the destination and approach via the entrance.
        if (source == null && (BuildingType.isKind(site.typeId, "farm") || shopConstruction(site))
                && TownStorage.count(boxes, item) > 0) {
            NewTownBrain.claim(runtime.owners(), builder.id(), town.id.toString());
            ledger.noteWorker(builder.id());
            return grove.fetchFurnitureSupply(builder, session, boxes, item, remainingBatch(level, site, item, 8));
        }
        if (source == null && !item.equals(log) && builder.roomFor(item) >= 4 && builder.roomFor(log) > 0) {
            if (shop) {
                int held = people.stream().mapToInt(b -> b.count(log)).sum();
                int available = TownStorage.count(boxes, log);
                if (available == 0 || !fetchShopLog(held, available, remainingBatch(level, site, log, held + available)))
                    return false;
            }
            item = log;
            batch = 1;
            source = findReachableWarehouseSource(builder, boxes, item, level.getGameTime());
        }
        if (source == null) return false;
        NewTownBrain.claim(runtime.owners(), builder.id(), town.id.toString());
        ledger.noteWorker(builder.id());
        if (approachFarm(builder, source.pos(), "去仓库领取施工木料")) {
            if ((BuildingType.isKind(site.typeId, "farm") || shopConstruction(site)) && item.equals(requested))
                batch = remainingBatch(level, site, item, 8);
            pickUpSupply(level, source, builder, session, item, Math.min(batch, builder.roomFor(item)));
        }
        return true;
    }

    private static void prepareFoundation(ServerLevel level, Town town, BuildingInstance site,
                                          List<NewTownBrain.Body> people, LiveGrove grove, McSettleSession session,
                                          CivitasAiRuntime runtime, McNeedLedger ledger) {
        LiveBody maker = people.stream().filter(b -> b.job().contains("builder"))
                .map(b -> (LiveBody)b).min(Comparator.comparingInt((LiveBody b) ->
                        BuildingType.isKind(site.typeId, "house_double") || BuildingType.isKind(site.typeId, "town_hall")
                                ? -Math.min(12, b.count("minecraft:oak_planks") + 4 * b.count("minecraft:oak_log")) : 0)
                        .thenComparing(LiveBody::id)).orElse(null);
        if (maker == null) return;
        maker.noteSite(site);
        NewTownBrain.claim(runtime.owners(), maker.id(), town.id.toString());
        ledger.noteWorker(maker.id());
        for (var other : people) if (other != maker) NewTownBrain.standBySite(other, "等待工地设施");
        if (level.getGameTime() % 5 != 0) return;
        var side = TownStructures.doorFacing(site.facing).getClockWise();
        var base = SitePlots.outsideEntrance(site).relative(side, -1);
        if (!level.isLoaded(base) || !level.isLoaded(base.relative(side, -1))) return;
        var bench = base.relative(side, -1);
        var table = new BlockPos(bench.getX(), TownStructures.terrainTop(level, bench.getX(), bench.getZ()), bench.getZ());
        boolean box = level.getBlockState(table).is(Blocks.CRAFTING_TABLE);
        var column = box ? base : base.relative(side, -1);
        var pos = new BlockPos(column.getX(), TownStructures.terrainTop(level, column.getX(), column.getZ()) + 1, column.getZ());
        var floor = pos.below();
        if (town.buildings.values().stream().anyMatch(b -> SitePlots.marginContains(b, pos.getX(), pos.getZ()))
                || McBuildModule.playerLocked(level, pos.getX(), pos.getY(), pos.getZ())
                || !level.getBlockState(pos).canBeReplaced() || !level.getFluidState(pos).isEmpty()
                || level.getBlockState(floor).hasBlockEntity() || level.getBlockState(floor).is(Blocks.CRAFTING_TABLE)
                || !level.getBlockState(floor).isFaceSturdy(level, floor, net.minecraft.core.Direction.UP)
                || !level.getBlockState(pos.above()).isAir()) {
            maker.activity("请清理工地入口设施位");
            return;
        }
        int cost = box ? 8 : 4;
        String plank = SitePlots.preferredPlanks(town);
        for (String wood : List.of("oak", "birch", "spruce", "jungle", "acacia", "dark_oak", "cherry", "mangrove")) {
            String candidate = "minecraft:" + wood + "_planks";
            if (maker.count(candidate) + 4 * maker.count(NewTownBrain.logFor(candidate)) >= cost) {
                plank = candidate;
                break;
            }
        }
        if (maker.count(plank) < cost) {
            String log = NewTownBrain.logFor(plank);
            if (maker.count(log) > 0 && maker.roomFor(plank) >= 4) {
                String output = plank;
                if (NewTownBrain.consumeForSite(session, maker, log, 1,
                        () -> NewTownBrain.settleGive(session, maker, output, 4, "foundation-planks"))) {
                    maker.give(output, 4);
                    maker.activity("锯制工地木板");
                }
                return;
            }
            var boxes = TownStorage.warehouseContainers(level, town);
            for (String item : List.of(plank, log)) {
                if (maker.roomFor(item) <= 0 || TownStorage.count(boxes, item) == 0) continue;
                var source = findReachableWarehouseSource(maker, boxes, item, level.getGameTime());
                if (source == null) continue;
                int need = cost - maker.count(plank);
                int amount = item.equals(log) ? (need + 3) / 4 : need;
                if (approachFarm(maker, source.pos(), "去仓库领取工地木料"))
                    pickUpSupply(level, source, maker, session, item, Math.min(amount, maker.roomFor(item)));
                return;
            }
            var tree = grove.timber(maker, log);
            // A new hall has neither a depot nor a warehouse. Ask for this
            // recipe only after a full, unsuccessful timber search.
            if (tree == null && BuildingType.isKind(site.typeId, "town_hall") && boxes.isEmpty()
                    && maker.timberMemory != null && maker.timberMemory.scans() >= NewTownScan.RINGS.length) {
                long now = level.getGameTime();
                if (maker.lastFoundationSearch < now - 20) maker.foundationWait = now;
                maker.lastFoundationSearch = now;
                int missing = cost - maker.count(plank);
                if (now - maker.foundationWait >= 200 && maker.roomFor(plank) >= missing) {
                    TownManager.requestFoundationPlanks(level, town, site, maker.citizen, plank, missing, box);
                }
            }
            if (tree == null && "minecraft:oak_log".equals(log)) {
                grove.obtainOak(maker, site, session, new LiveDepot(level, site));
                return;
            }
            if (tree == null || maker.roomFor(log) == 0) maker.activity("工地缺料：" + log);
            else if (grove.approachTimber(maker, tree))
                CitizenBlocks.destroy(level, maker.citizen, new BlockPos(tree.x(), tree.y(), tree.z()));
            return;
        }
        var work = box && !CitizenBlocks.inReach(maker.citizen, table) ? table : pos;
        if (!CitizenBlocks.inReach(maker.citizen, work)) {
            if (box) {
                var stand = maker.reachableApproach(pos, null, -2, 2, false, table);
                if (stand == null) {
                    maker.activity("工地箱与工作台缺共同站位");
                    return;
                }
                maker.moveToStand(stand);
            } else maker.approachWarehouse(work, level.getGameTime());
            maker.activity("去工地入口制作设施");
            return;
        }
        if (!level.getEntitiesOfClass(LivingEntity.class, new AABB(pos)).isEmpty()) {
            maker.moveTo(pos.getX(), pos.getY(), pos.getZ());
            return;
        }
        var state = box ? Blocks.CHEST.defaultBlockState() : Blocks.CRAFTING_TABLE.defaultBlockState();
        if (NewTownBrain.consumeForSite(session, maker, plank, cost,
                () -> CitizenBlocks.place(level, maker.citizen, pos, state))) {
            if (box && level.getBlockEntity(pos) instanceof net.minecraft.world.level.block.entity.ChestBlockEntity chest)
                TownStorage.registerFoundation(site, chest);
            TownManager.markDirty(level);
            maker.activity(box ? "制成并放置工地箱" : "制成并放置工作台");
            Civitas.LOGGER.info("Foundation {} maker={} spent={}x{} at={}", state, maker.id(), cost, plank, pos);
        }
    }

    private static NewTownLogistics.Board logisticsBoard(ServerLevel level, UUID townId, boolean create) {
        if (level == null || townId == null) {
            return null;
        }
        Map<UUID, NewTownLogistics.Board> boards = LOGISTICS_BOARDS.get(level);
        if (boards == null) {
            if (!create) {
                return null;
            }
            boards = new HashMap<>();
            LOGISTICS_BOARDS.put(level, boards);
        }
        NewTownLogistics.Board board = boards.get(townId);
        if (board == null && create) {
            board = new NewTownLogistics.Board(townId.toString());
            boards.put(townId, board);
        }
        return board;
    }

    public record SupplyLine(BuildingInstance site, String item, boolean inTransit) {}

    /** Recheck physical inventory at query time, including deliveries since the last request. */
    public static List<SupplyLine> sharedSupplyLines(ServerLevel level, Town town) {
        NewTownLogistics.Board board = logisticsBoard(level, town.id, false);
        if (board == null) return List.of();
        var routes = board.activeRoutes();
        List<SupplyLine> lines = new ArrayList<>();
        for (BuildingInstance site : town.buildings.values()) {
            if (site.status != BuildingStatus.CONSTRUCTION || !site.buildTasks.isEmpty()) continue;
            String siteId = site.id.toString();
            LiveBody builder = liveBody(level, board.assignedBuilder(siteId));
            if (builder == null || !builder.citizen.isAlive()) continue;
            var target = TownStructures.currentBuildTarget(site);
            if (target == null || target.itemId() == null || target.itemId().isBlank()) continue;
            String item = target.itemId();
            if (builder.count(item) > 0 || new LiveDepot(level, site).count(item) > 0) continue;
            boolean inTransit = routes.entrySet().stream().anyMatch(entry -> {
                var route = entry.getValue();
                if (!siteId.equals(route.siteId()) || !item.equals(route.itemId())) return false;
                LiveBody actor = liveBody(level, entry.getKey());
                return actor != null && actor.citizen.isAlive() && actor.count(item) > 0;
            });
            lines.add(new SupplyLine(site, item, inTransit));
        }
        return lines;
    }

    private static void removeLogisticsBoard(ServerLevel level, UUID townId) {
        if (level == null || townId == null) {
            return;
        }
        Map<UUID, NewTownLogistics.Board> boards = LOGISTICS_BOARDS.get(level);
        if (boards != null) {
            boards.remove(townId);
        }
    }

    private static NewTownLogistics.Board gatherNoticeBoard(ServerLevel level, UUID buildingId, boolean create) {
        if (level == null || buildingId == null) {
            return null;
        }
        Map<UUID, NewTownLogistics.Board> boards = GATHER_NOTICE_BOARDS.get(level);
        if (boards == null) {
            if (!create) {
                return null;
            }
            boards = new HashMap<>();
            GATHER_NOTICE_BOARDS.put(level, boards);
        }
        NewTownLogistics.Board board = boards.get(buildingId);
        if (board == null && create) {
            board = new NewTownLogistics.Board(buildingId.toString());
            boards.put(buildingId, board);
        }
        return board;
    }

    private static void removeGatherNoticeBoards(ServerLevel level) {
        if (level == null) {
            return;
        }
        GATHER_NOTICE_BOARDS.remove(level);
        FALLBACK_GATHER_WAIT.remove(level);
    }

    private static void clearGatherWait(ServerLevel level, UUID buildingId) {
        if (level == null || buildingId == null) {
            return;
        }
        Map<String, Long> waits = FALLBACK_GATHER_WAIT.get(level);
        if (waits != null) {
            String needle = "|" + buildingId + "|";
            waits.keySet().removeIf(key -> key.contains(needle));
            if (waits.isEmpty()) {
                FALLBACK_GATHER_WAIT.remove(level);
            }
        }
    }

    static boolean timberTripCovers(String item, Set<String> trips, long waiting) {
        if (waiting < 0 || waiting >= HALL_TIMBER_TRIP_TICKS || trips.isEmpty()) return false;
        String log = "minecraft:oak_planks".equals(item) ? "minecraft:oak_log" : item;
        return log.endsWith("_log") && trips.contains(log);
    }

    static boolean mealCarriesFitting(String item, String job, boolean seekingMeal, int available) {
        return seekingMeal && available > 0 && NewTownBrain.furniture(item)
                && ("civitas:builder".equals(job) || "civitas:hauler".equals(job));
    }

    private static boolean fittingAtMeal(ServerLevel level, Town town, String item) {
        if (!NewTownBrain.furniture(item)) return false;
        var bodies = BODIES.getOrDefault(level, Map.of());
        for (var record : town.aliveCitizens()) {
            var carrier = bodies.get(record.entityId);
            if (carrier == null || !carrier.seekingMeal || !carrier.citizen.isAlive()
                    || level.getEntity(record.entityId) != carrier.citizen
                    || !town.id.equals(carrier.citizen.townId())) continue;
            if (mealCarriesFitting(item, carrier.job(), carrier.seekingMeal, carrier.count(item))) return true;
        }
        return false;
    }

    static boolean glassBatchAtMeal(List<NewTownBrain.Body> present, Set<String> foodBusy, long waiting) {
        if (present.size() < 2 || foodBusy.isEmpty() || waiting < 0 || waiting >= GLASS_MEAL_GRACE_TICKS)
            return false;
        for (var worker : present) {
            if (!foodBusy.contains(worker.id())) continue;
            String job = worker.job();
            if (!("civitas:hauler".equals(job) || "hauler".equals(job)
                    || "civitas:builder".equals(job) || "builder".equals(job))) continue;
            // Sand and actual furnace fuel must travel with the same worker.
            if (worker.count("minecraft:sand") >= NewTownBrain.GLASS_BATCH
                    && worker.count("minecraft:oak_planks") >= NewTownBrain.GLASS_FUEL
                    && worker.roomFor(NewTownBrain.GLASS) >= NewTownBrain.GLASS_BATCH) return true;
        }
        return false;
    }

    static boolean needsFlowerHelp(String item, long waiting, NewTownBrain.Body grower,
                                   int flowers, int bones, int meal) {
        if (!NewTownBrain.wildflower(item) || grower == null || waiting < FLOWER_WAIT_TICKS
                || flowers > 0 || bones > 0 || meal > 0 || !grower.shortOfCompost()) return false;
        int seedlings = NewTownBrain.POPPY.equals(item) ? 2 : 1;
        return grower.count(NewTownBrain.SAPLING) >= seedlings && grower.count(item) == 0
                && grower.count("minecraft:bone_meal") == 0 && grower.count("minecraft:bone") == 0
                && grower.roomFor("minecraft:bone_meal") > 0 && grower.roomFor(item) >= seedlings + 1;
    }

    /**
     * A held-back shortage prompt for the existing NEW fallback gather path.
     * Reachable real logs keep the workers gathering; only a genuinely
     * unreachable/absent source (or an explicit gather failure) after the scan
     * grace period becomes one mayor-visible request.
     */
    private static void notifyFallbackLogShortage(ServerLevel level, Town town, LiveSite live,
                                                  List<NewTownBrain.Body> people, LiveGrove grove,
                                                  List<NewTownBrain.Body> present, Set<String> foodBusy) {
        BuildingInstance building = live.building;
        TownManager.confirmFlowerProgress(level, town, building);
        TownManager.confirmLanternProgress(level, town, building);
        if (!building.hasSiteChest && BuildingType.isKind(building.typeId, "town_hall")
                && TownStorage.warehouseContainers(level, town).isEmpty()) return;
        TownStructures.BuildTarget target = TownStructures.currentBuildTarget(building);
        if ((building.status != BuildingStatus.CONSTRUCTION && building.status != BuildingStatus.AWAITING_MATERIALS) || target == null
                || target.itemId() == null || target.itemId().isBlank()) {
            clearGatherWait(level, building.id);
            return;
        }
        boolean cutter = "minecraft:stonecutter".equals(target.itemId()) && !building.hasSiteChest;
        if (cutter && !WAITING_IRON.containsKey(building)) return;
        String itemId = cutter ? "minecraft:iron_ingot" : live.itemId();
        boolean oak = "minecraft:oak_planks".equals(itemId);
        boolean shopStone = COBBLE_ITEM.equals(itemId) && shopConstruction(building) && !building.hasSiteChest
                && !live.needsLeveling() && !live.alreadyBuilt() && !live.obstructed();
        boolean hallStone = (COBBLE_ITEM.equals(itemId) || "minecraft:gravel".equals(itemId))
                && BuildingType.isKind(building.typeId, "town_hall") && TownStorage.foundationDepot(level, building)
                && building.buildTasks.isEmpty() && !live.needsLeveling() && !live.alreadyBuilt()
                && !live.obstructed() && !live.cellLocked();
        // A sole builder has no second worker to craft fittings while at the
        // depot. Ask for the actual current bill item, including the lectern
        // for the town desk. Never issue an order for the station block.
        boolean soloHall = people.size() == 1 && live.requestsFinishedItems() && !live.needsLeveling()
                && !live.alreadyBuilt() && !live.obstructed() && !live.cellLocked()
                && target.pos().equals(live.target.pos()) && itemId.startsWith("minecraft:");
        boolean shopFitting = shopConstruction(building) && !building.hasSiteChest
                && !live.needsLeveling() && !live.alreadyBuilt() && !live.obstructed() && !live.cellLocked()
                && target.pos().equals(live.target.pos()) && NewTownBrain.furniture(itemId);
        boolean flower = NewTownBrain.wildflower(itemId) && town.citizenCount() > 1
                && town.foundingGrant < 0 && live.requestsFinishedItems() && !live.needsLeveling()
                && target.pos().equals(live.target.pos()) && itemId.equals(target.itemId())
                && !live.alreadyBuilt() && !live.obstructed() && !live.cellLocked();
        boolean fitting = flower || shopFitting || soloHall && !hallStone && !oak && !itemId.endsWith("_log");
        boolean special = BuildingType.isKind(building.typeId, "house_double") && building.hasSiteChest
                && NewTownBrain.needsExternalSupply(itemId);
        boolean lantern = NewTownBrain.LANTERN.equals(itemId) && building.hasSiteChest && !fitting;
        boolean anvil = NewTownBrain.ANVIL.equals(itemId) && building.hasSiteChest;
        boolean bed = NewTownBrain.RED_BED.equals(itemId);
        boolean lectern = "minecraft:lectern".equals(itemId);
        boolean spruce = "minecraft:spruce_slab".equals(itemId) || "minecraft:spruce_planks".equals(itemId);
        if (!shopStone && !hallStone && !fitting && !special && !lantern && !anvil && !bed && !cutter && !oak && !lectern && !spruce && !itemId.endsWith("_log") && !itemId.endsWith("_stem")) {
            clearGatherWait(level, building.id);
            return;
        }
        String siteId = building.id.toString();
        NewTownLogistics.Board existingBoard = gatherNoticeBoard(level, building.id, false);
        if ((flower || special || lantern || anvil || bed || oak || cutter || spruce) && level.getGameTime() % 20 != 0) return;
        var stock = TownStorage.siteAndWarehouse(level, town, building);
        var access = soloHall ? NewTownAccessSavedData.get(level.getServer()).find(building.id) : null;
        int missing = 1;
        // Meal duty removes a carrier from the work crew, not from this town.
        boolean hallLantern = NewTownBrain.LANTERN.equals(itemId) && live.requestsFinishedItems()
                && town.foundingGrant < 0 && town.citizenCount() > 1 && building.hasSiteChest;
        var carriers = hallLantern ? present : people;
        int lanternNuggets = lantern || hallLantern ? TownStorage.count(stock, "minecraft:iron_nugget")
                + carriers.stream().mapToInt(w -> w.count("minecraft:iron_nugget")).sum() : 0;
        // Raw iron already in the hall or in a worker's hands is supplied; a busy
        // kiln only delays smelting and must not repeat the iron request.
        if ((lantern || hallLantern) && (TownStorage.count(stock, "minecraft:iron_ingot") > 0
                || carriers.stream().anyMatch(w -> w.count("minecraft:iron_ingot") > 0)
                || lanternKiln(level, town, building, true) != null
                || TownStorage.count(stock, "minecraft:raw_iron") > 0
                || carriers.stream().anyMatch(w -> w.count("minecraft:raw_iron") > 0)
                || lanternNuggets >= 8
                || carriers.stream().anyMatch(w -> w.count(NewTownBrain.LANTERN) > 0))) missing = 0;
        if (anvil) {
            int blocks = TownStorage.count(stock, "minecraft:iron_block");
            int ingots = TownStorage.count(stock, "minecraft:iron_ingot");
            var lead = people.stream().filter(w -> w.job().contains("builder")).findFirst().orElse(null);
            missing = people.stream().filter(w -> w != lead)
                    .mapToInt(w -> Math.max(0, 3 - blocks - w.count("minecraft:iron_block")) * 9
                            + 4 - ingots - w.count("minecraft:iron_ingot")).min().orElse(31 - ingots - 9 * Math.min(3, blocks));
        }
        boolean bedInputs = false;
        if (bed) {
            int wool = TownStorage.count(stock, NewTownBrain.RED_WOOL);
            int planks = TownStorage.count(stock, "minecraft:oak_planks");
            int logs = TownStorage.count(stock, "minecraft:oak_log");
            bedInputs = people.stream().anyMatch(w -> !w.job().contains("builder")
                    && wool + w.count(NewTownBrain.RED_WOOL) >= 3
                    && (planks + w.count("minecraft:oak_planks") >= 3 || logs + w.count("minecraft:oak_log") > 0));
        }
        int flowers = flower ? TownStorage.count(stock, itemId) : 0;
        int bones = flower ? TownStorage.count(stock, "minecraft:bone") : 0;
        int meal = flower ? TownStorage.count(stock, "minecraft:bone_meal") : 0;
        boolean stocked = missing <= 0 || bedInputs || bones > 0 || meal > 0
                || soloHall && town.citizenCount() > 1 && fittingAtMeal(level, town, itemId)
                || soloHall && NewTownBrain.GLASS.equals(itemId) && town.citizenCount() > 1
                && (live.glassInKiln() || town.aliveCitizens().stream().anyMatch(record ->
                        level.getEntity(record.entityId) instanceof CitizenEntity worker && worker.isAlive()
                        && town.id.equals(worker.townId()) && worker.countItem(itemId) > 0))
                || access != null && itemId.equals(access.itemId()) && !access.owned().isEmpty()
                || cutter && (TownStorage.count(stock, "minecraft:raw_iron") > 0
                || TownStorage.count(stock, "minecraft:stonecutter") > 0
                || people.stream().anyMatch(w -> w.count("minecraft:raw_iron") + w.count("minecraft:stonecutter") > 0))
                || oak && TownStorage.count(stock, "minecraft:oak_log")
                + people.stream().mapToInt(w -> w.count("minecraft:oak_log")).sum()
                > (soloHall || shopConstruction(building) ? live.reservedLogs("minecraft:oak_log") : 0);
        if (!stocked) {
            for (NewTownBrain.Body raw : people) {
                if (raw != null && raw.count(itemId) > 0) {
                    stocked = true;
                    break;
                }
            }
        }
        if (stocked || (flower ? flowers : TownStorage.count(stock, itemId)) > 0) {
            clearGatherWait(level, building.id);
            if (existingBoard != null) {
                existingBoard.clearRequest(siteId, itemId);
            }
            return;
        }
        boolean reachable = hallStone ? people.stream()
                .filter(w -> !COBBLE_ITEM.equals(itemId) || people.size() > 1 || grove.hasMiningTool(w))
                .anyMatch(w -> grove.resource(w, itemId, true) != null)
                : shopStone ? town.firstCompletedKind("mine") != null
                || people.stream().filter(w -> w.job().contains("builder")).findFirst()
                    .map(w -> grove.resource(w, COBBLE_ITEM, true) != null).orElse(false)
                : !fitting && !special && !lantern && !anvil && !bed && !cutter && !lectern && !spruce && !grove.chopFailedThisTick()
                && hasReachableLog(level, people, grove, oak ? "minecraft:oak_log" : itemId);
        if (reachable) {
            clearGatherWait(level, building.id);
            if (existingBoard != null) {
                existingBoard.clearRequest(siteId, itemId);
            }
            return;
        }
        if (spruce && BuildingType.isKind(building.typeId, "farm")) {
            if (people.isEmpty()) return;
            String pine = "minecraft:spruce_log", boards = "minecraft:spruce_planks";
            boolean slab = "minecraft:spruce_slab".equals(itemId);
            int ready = Math.max(TownStorage.count(stock, boards),
                    people.stream().mapToInt(w -> w.count(boards)).max().orElse(0));
            if (TownStorage.count(stock, pine) > 0 || people.stream().anyMatch(w -> w.count(pine) > 0)
                    || slab && ready >= 3 || hasReachableLog(level, people, grove, pine)) {
                clearGatherWait(level, building.id);
                return;
            }
            int cells = remainingBatch(level, building, itemId, 16);
            int planks = slab ? ((cells + 5) / 6) * 3 : cells;
            int logs = (Math.max(0, planks - ready) + 3) / 4;
            if (logs > 0 && level.getGameTime() % 40 == 0)
                TownManager.notifyMayorMaterialShortage(level, town, building, pine, logs);
            return;
        }
        boolean hallTimber = BuildingType.isKind(building.typeId, "town_hall") && building.hasSiteChest
                && (oak || itemId.endsWith("_log")) && !live.needsLeveling() && !live.obstructed();
        if (hallTimber || hallStone || fitting || shopStone || BuildingType.isKind(building.typeId, "farm") && itemId.endsWith("_log")
                || shopConstruction(building) && !building.hasSiteChest && !live.needsLeveling()
                && (oak || itemId.endsWith("_log"))) {
            // Keep the opening request small. Once the builder has started
            // laying a plank run, ask for at most one trip, stopping at the
            // next material, existing work, unloaded or protected cell.
            boolean floor = hallTimber && oak && building.buildTasks.isEmpty() && target.pos().getY() == building.originY;
            boolean repeat = false;
            if (shopConstruction(building)) {
                var plan = building.type().buildSteps(building.level);
                for (int i = building.placedSteps - 1; i >= 0 && plan.get(i).y() == plan.get(building.placedSteps).y(); i--) {
                    if (itemId.equals(plan.get(i).requiredItem())) {
                        repeat = true;
                        break;
                    }
                }
            }
            int limit = hallStone || fitting || repeat || hallTimber && building.placedSteps > 0
                    ? NewTownBrain.HANDOFF_BATCH : 8;
            missing = flower ? remainingBatch(level, building, itemId, NewTownBrain.POPPY.equals(itemId) ? 3 : 2, true)
                    : remainingBatch(level, building, itemId, limit, floor);
            if (missing == 0) return;
        }
        if (BuildingType.isKind(building.typeId,"house_double") && (special || itemId.endsWith("_log"))) {
            var plan = building.type().buildSteps(building.level);
            int batch = 0;
            for (int i=building.placedSteps; i<Math.min(plan.size(),building.placedSteps+16) && batch<8; i++) {
                var cell = TownStructures.targetFor(building,plan.get(i));
                if (cell != null && itemId.equals(cell.itemId()) && level.isLoaded(cell.pos())
                        && level.getBlockState(cell.pos()).canBeReplaced()
                        && !McBuildModule.playerLocked(level,cell.pos().getX(),cell.pos().getY(),cell.pos().getZ())) batch++;
            }
            if (batch==0) return;
            missing = batch;
        }
        String waitKey = town.id + "|" + building.id + "|" + itemId;
        Map<String, Long> waits = FALLBACK_GATHER_WAIT.computeIfAbsent(level, ignored -> new HashMap<>());
        long now = Math.max(0L, level.getGameTime());
        Long since = waits.get(waitKey);
        if (since == null) {
            waits.put(waitKey, now);
            return;
        }
        if (now - since < FALLBACK_GATHER_GRACE_TICKS) {
            return;
        }
        // The advisory reach check only tries nearby heights. The actual
        // cutter can already have a path to a lower stand under a tall tree.
        // A trip is evidence for this tick only. Never restart the wait clock.
        if (hallTimber && live.requestsFinishedItems() && town.foundingGrant < 0 && town.citizenCount() > 1
                && target.pos().equals(live.target.pos()) && itemId.equals(target.itemId())
                && timberTripCovers(itemId, grove.timberTrips, now - since)) {
            if (now - since == FALLBACK_GATHER_GRACE_TICKS || now % 100 == 0)
                Civitas.LOGGER.info("Hall timber trip step={} need={} waiting={}", building.placedSteps, itemId, now - since);
            return;
        }
        // A batch on its way to the furnace is not stock. Keep the original
        // shortage clock running so a delayed or abandoned trip still prompts.
        if (soloHall && town.foundingGrant < 0 && NewTownBrain.GLASS.equals(itemId)
                && glassBatchAtMeal(present, foodBusy, now - since)) return;
        // The helper may be temporarily absent from the construction crew
        // while tending wheat. Never ask for a flower already on its way.
        if (flower && (!needsFlowerHelp(itemId, now - since, grove.waitingForFlower, flowers, bones, meal)
                || town.aliveCitizens().stream().anyMatch(c -> level.getEntity(c.entityId) instanceof CitizenEntity worker
                && worker.countItem(itemId) > 0))) return;
        NewTownLogistics.Board board = gatherNoticeBoard(level, building.id, true);
        if (board == null) {
            return;
        }
        for (NewTownBrain.Body raw : people) {
            if (raw instanceof LiveBody body && (!flower || body == grove.waitingForFlower)) {
                int requested = flower ? missing : 1;
                board.request(body.id(), siteId, itemId, requested, now,
                        live.target.pos().getX(), live.target.pos().getY(), live.target.pos().getZ(),
                        "gather-fallback");
                if (!board.shortageNoticePending(siteId, itemId)) {
                    return;
                }
                String notice = flower ? TownManager.notifyMayorFlowerShortage(level, town, building, itemId, missing)
                        : hallLantern ? TownManager.notifyMayorLanternShortage(level, town, building, lanternNuggets)
                        : TownManager.notifyMayorMaterialShortage(level, town, building, itemId, missing);
                if (!notice.isBlank()) {
                    if (bed) {
                        var mayor = level.getServer().getPlayerList().getPlayer(town.founder);
                        if (mayor != null) mayor.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                                "§e[Civitas] 可补一张红床，或提供 3 块红色羊毛和 3 块橡木板。工地工作台可用 4 棵橡树苗和 1 朵虞美人编织 2 块红色羊毛。"));
                    }
                    if (lectern && !fitting && TownStorage.foundationDepot(level, building)) {
                        var mayor = level.getServer().getPlayerList().getPlayer(town.founder);
                        if (mayor != null) mayor.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                                "§e[Civitas] 工地箱可放 1 个书架、3 本书，或 3 张皮革和 9 张纸（每 3 张纸可换 3 根甘蔗）。缺料时工人会尝试采木，4 橡木原木加 1 白桦原木制 1 皮革，2 白桦原木制 3 纸。"));
                    }
                    if (spruce && !fitting && TownStorage.foundationDepot(level, building)) {
                        var mayor = level.getServer().getPlayerList().getPlayer(town.founder);
                        if (mayor != null) mayor.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                                "§e[Civitas] 工地箱可补云杉原木、木板或木炭。工作台用 8 块橡木板围住 1 块木炭，可炭染为 8 块云杉木板。"));
                    }
                    board.recordShortageNotice(siteId, body.id(), itemId, requested, now,
                            live.target.pos().getX(), live.target.pos().getY(), live.target.pos().getZ(),
                            "recipient=" + town.founder + " " + notice);
                } else {
                    board.clearRequest(siteId, itemId);
                }
                return;
            }
        }
    }

    /**
     * Real vanilla logs that an eligible dedicated lumberjack can currently
     * produce: either already in their backpack or backed by a reachable real
     * source log. Multi-site/site supply notices stay quiet for those items
     * only while production is actually moving, so genuinely absent or
     * unreachable sources still reach the mayor.
     */
    private static Set<String> dedicatedLumberInProgressItems(ServerLevel level, Town town,
                                                               List<NewTownBrain.Body> people,
                                                               LiveGrove grove) {
        if (!hasDedicatedLumberWorkplace(level, town) || people == null) {
            return Set.of();
        }
        BuildingInstance camp = town.lumberCamp();
        boolean campReady = camp != null && camp.isOperational();
        int jobSlots = town.jobSlots(LUMBERJACK_JOB);
        boolean warehouseReady = !TownStorage.warehouseContainers(level, town).isEmpty();
        if (!campReady || jobSlots <= 0 || !warehouseReady) {
            return Set.of();
        }
        Set<String> inProgress = new LinkedHashSet<>();
        for (NewTownBrain.Body raw : people) {
            if (!(raw instanceof LiveBody worker)
                    || !dedicatedLumberjackEligible(worker.job(), campReady, jobSlots, warehouseReady)) {
                continue;
            }
            String carried = carriedVanillaLog(worker.citizen);
            if (carried != null) {
                inProgress.add(carried);
                continue;
            }
            boolean hasAxe = isUsableLumberAxe(worker.citizen.getMainHandItem());
            if (!hasAxe && !worker.toolPreparationActive && worker.toolPreparationUnavailable) {
                continue;
            }
            BlockPos source = nearestProductionLog(level, worker, grove);
            if (source == null) {
                continue;
            }
            boolean approving = CitizenBlocks.inReach(worker.citizen, source)
                    || !worker.citizen.getNavigation().isDone()
                    || !(worker.citizen.onGround() || worker.citizen.isInWater() || worker.citizen.isInLava())
                    || worker.hasReachableApproach(source);
            if (!approving) {
                continue;
            }
            String sourceItem = vanillaLogItemId(level.getBlockState(source));
            if (sourceItem != null) {
                inProgress.add(sourceItem);
            }
        }
        return inProgress;
    }
    /**
     * Minimal dedicated-lumberjack production slice. One real citizen employed
     * as a lumberjack by an operational lumber camp harvests one real reachable
     * vanilla log and moves it into a real shared warehouse container.
     * Dedicated lumberjacks are excluded from the site fallback crew while this
     * production role is active; existing warehouse-to-site dispatch is unchanged.
     */
    private static void tickDedicatedLumberjacks(ServerLevel level, Town town, List<NewTownBrain.Body> people,
                                                 LiveGrove grove, McSettleSession session, McNeedLedger ledger,
                                                 com.civitas.ai.supply.OwnerRegistry owners, String townKey) {
        if (level == null || town == null || people == null || grove == null) {
            return;
        }
        BuildingInstance camp = town.lumberCamp();
        boolean campReady = camp != null && camp.isOperational();
        int jobSlots = town.jobSlots(LUMBERJACK_JOB);
        List<Container> warehouse = TownStorage.warehouseContainers(level, town);
        boolean warehouseReady = !warehouse.isEmpty();
        if (!campReady || jobSlots <= 0 || !warehouseReady) {
            return;
        }
        long now = Math.max(0L, level.getGameTime());
        for (NewTownBrain.Body raw : people) {
            if (!(raw instanceof LiveBody worker)
                    || !dedicatedLumberjackEligible(worker.job(), campReady, jobSlots, warehouseReady)) {
                continue;
            }
            NewTownBrain.claim(owners, worker.id(), townKey);
            ledger.noteWorker(worker.id());
            String carried = carriedVanillaLog(worker.citizen);
            if (carried != null) {
                depositLumberjackLog(worker, warehouse, carried, session, now);
                continue;
            }
            if (tickLumberCampReplant(level, town, camp, worker, warehouse, session, now)) {
                continue;
            }
            BlockPos source = nearestProductionLog(level, worker, grove);
            if (source == null) {
                worker.activity("附近没有可用原木");
                continue;
            }
            String itemId = vanillaLogItemId(level.getBlockState(source));
            if (itemId == null || worker.roomFor(itemId) <= 0) {
                if (itemId != null && worker.relieveCargo()) {
                    continue;
                }
                worker.activity(itemId == null ? "附近没有可用原木" : "背包已满");
                continue;
            }
            if (!ensureLumberjackTool(level, town, worker, warehouse, session, now)) {
                continue;
            }
            if (!CitizenBlocks.inReach(worker.citizen, source)) {
                worker.moveTo(source.getX(), source.getY(), source.getZ());
                worker.activity("去砍树");
                continue;
            }
            if (!isUsableLumberAxe(worker.citizen.getMainHandItem())) {
                worker.activity("需要可用木斧");
                continue;
            }
            if (!grove.chopWood(new NewTownBrain.Pos(source.getX(), source.getY(), source.getZ()))) {
                worker.activity("原木暂时无法砍取");
                continue;
            }
            worker.give(itemId, 1);
            ItemStack axe = worker.citizen.getMainHandItem();
            if (axe.isDamageableItem()) {
                axe.hurtAndBreak(1, worker.citizen, EquipmentSlot.MAINHAND);
            }
            worker.activity("砍到原木");
        }
    }

    /**
     * A dedicated miner only exists when the town owns an operational mine, an
     * authored miner slot, a real shared warehouse and a real mine container.
     * There is no fallback that invents stone or a pickaxe.
     */
    private static List<Container> mineDocks(ServerLevel level, BuildingInstance mine) {
        // Use loading containers by the entrance, excluding the fenced shaft and furnaces.
        BlockPos entrance = SitePlots.perimeterEntrance(mine);
        return TownStorage.containersOf(level, mine).stream()
                .filter(box -> box instanceof net.minecraft.world.level.block.entity.BarrelBlockEntity
                        || box instanceof net.minecraft.world.level.block.entity.ChestBlockEntity)
                .filter(box -> containerPos(box).distSqr(entrance) <= 36)
                .toList();
    }

    private static boolean hasDedicatedMineWorkplace(ServerLevel level, Town town) {
        if (level == null || town == null) {
            return false;
        }
        BuildingInstance mine = town.mine();
        return mine != null && mine.isOperational() && town.jobSlots(MINER_JOB) > 0
                && !TownStorage.warehouseContainers(level, town).isEmpty()
                && !mineDocks(level, mine).isEmpty();
    }

    private static List<LiveBody> dedicatedMiners(Town town, List<NewTownBrain.Body> people) {
        if (town == null || people == null || town.jobSlots(MINER_JOB) <= 0) {
            return List.of();
        }
        List<LiveBody> miners = new ArrayList<>();
        for (NewTownBrain.Body raw : people) {
            if (raw instanceof LiveBody live && MINER_JOB.equals(live.job())) {
                miners.add(live);
            }
        }
        return miners;
    }

    private static boolean isUsableMinerPickaxe(ItemStack stack) {
        return stack != null && !stack.isEmpty() && !TownStorage.isReserved(stack)
                && stack.getItem() instanceof PickaxeItem && stack.isDamageableItem()
                && stack.getDamageValue() < stack.getMaxDamage();
    }

    private static boolean equipUsableMinerPickaxe(CitizenEntity citizen) {
        if (isUsableMinerPickaxe(citizen.getMainHandItem())) {
            return true;
        }
        if (!citizen.getMainHandItem().isEmpty()) {
            return false;
        }
        ItemStack offhand = citizen.getOffhandItem();
        if (isUsableMinerPickaxe(offhand)) {
            ItemStack moved = offhand.copy();
            citizen.setItemSlot(EquipmentSlot.OFFHAND, ItemStack.EMPTY);
            citizen.setMainHandItem(moved);
            return true;
        }
        for (int i = 0; i < citizen.inventory().getContainerSize(); i++) {
            ItemStack stack = citizen.inventory().getItem(i);
            if (!isUsableMinerPickaxe(stack)) {
                continue;
            }
            String id = itemId(stack.getItem());
            if (id == null) {
                return false;
            }
            ItemStack removed = citizen.removeItem(id, 1);
            if (isUsableMinerPickaxe(removed)) {
                citizen.setMainHandItem(removed);
                return true;
            }
            if (!removed.isEmpty()) {
                citizen.addItem(removed);
            }
            return false;
        }
        return false;
    }

    private static boolean hasAnyUsableMinerPickaxe(CitizenEntity citizen) {
        if (isUsableMinerPickaxe(citizen.getMainHandItem()) || isUsableMinerPickaxe(citizen.getOffhandItem())) {
            return true;
        }
        for (int i = 0; i < citizen.inventory().getContainerSize(); i++) {
            if (isUsableMinerPickaxe(citizen.inventory().getItem(i))) {
                return true;
            }
        }
        return false;
    }

    private static boolean mineSitesNeedCobble(List<NewTownBrain.Site> sites) {
        if (sites == null) {
            return false;
        }
        for (NewTownBrain.Site raw : sites) {
            if (!(raw instanceof LiveSite live) || live.building == null || live.target == null
                    || live.building.status != BuildingStatus.CONSTRUCTION) {
                continue;
            }
            TownStructures.BuildTarget current = TownStructures.currentBuildTarget(live.building);
            if (current != null && COBBLE_ITEM.equals(current.itemId())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Keep the mayor quiet only while a real miner can actually make progress
     * toward the requested cobblestone. Missing ingredients, a missing
     * workbench or no authorized bare-stone cell all mean: wait for the mayor.
     */
    private static Set<String> dedicatedMineInProgressItems(ServerLevel level, Town town,
                                                             List<NewTownBrain.Body> people,
                                                             List<NewTownBrain.Site> sites) {
        if (!mineSitesNeedCobble(sites)) {
            return Set.of();
        }
        BuildingInstance mine = town.mine();
        List<Container> warehouse = TownStorage.warehouseContainers(level, town);
        List<Container> mineBoxes = mineDocks(level, mine);
        if (TownStorage.count(mineBoxes, COBBLE_ITEM) > 0
                || TownStorage.count(warehouse, COBBLE_ITEM) > 0) {
            return Set.of(COBBLE_ITEM);
        }
        List<LiveBody> miners = dedicatedMiners(town, people);
        if (miners.isEmpty()) {
            return Set.of();
        }
        long now = Math.max(0L, level.getGameTime());
        if (people.stream().anyMatch(body -> body instanceof LiveBody live
                && live.job().contains("hauler") && live.count(COBBLE_ITEM) > 0)) return Set.of(COBBLE_ITEM);
        var step = TownStructures.nextMineStep(level, town, mine);
        for (LiveBody worker : miners) {
            if (worker.count(COBBLE_ITEM) > 0) {
                return Set.of(COBBLE_ITEM);
            }
            if (isUsableMinerPickaxe(worker.citizen.getMainHandItem())) {
                if (step != null && (worker.canReachStand(step.stand()) || !worker.citizen.onGround()))
                    return Set.of(COBBLE_ITEM);
                continue;
            }
            if (worker.toolPreparationActive || !worker.toolPreparationUnavailable) {
                BlockPos table = findMinerWorkbench(level, town, worker, now);
                if (table == null) {
                    continue;
                }
                LumberToolPlan plan = planMinerTool(level, worker, warehouse, table);
                if (plan != null && (plan.missing.isEmpty() || plan.containerPos != null)) {
                    return Set.of(COBBLE_ITEM);
                }
            }
        }
        return Set.of();
    }

    /**
     * One dedicated miner. The pickaxe is assembled from the real vanilla
     * recipe after withdrawing real planks/sticks; only the next stair cell in the operating mine's authored quarry is broken, through the
     * normal CitizenBlocks reach/drop/tool path. Cobblestone is then deposited
     * into a real mine container, never straight into a numeric stock.
     */
    private static void tickDedicatedMiners(ServerLevel level, Town town, List<NewTownBrain.Body> people,
                                            List<NewTownBrain.Site> sites, McSettleSession session,
                                            McNeedLedger ledger, com.civitas.ai.supply.OwnerRegistry owners,
                                            String townKey) {
        if (level == null || town == null || people == null || session == null) {
            return;
        }
        BuildingInstance mine = town.mine();
        if (mine == null || !mine.isOperational()) {
            return;
        }
        List<Container> warehouse = TownStorage.warehouseContainers(level, town);
        List<Container> mineBoxes = mineDocks(level, mine);
        if (warehouse.isEmpty() || mineBoxes.isEmpty()) {
            return;
        }
        long now = Math.max(0L, level.getGameTime());
        List<LiveBody> miners = dedicatedMiners(town, people);
        for (LiveBody worker : miners) {
            NewTownBrain.claim(owners, worker.id(), townKey);
            ledger.noteWorker(worker.id());
            int load = worker.count(COBBLE_ITEM);
            if (load == 0) {
                worker.mineReturning = false;
                worker.mineGoal = 0;
                worker.lastDig = now;
            }
            int demand = 0;
            for (var raw : sites) {
                if (raw instanceof LiveSite live && live.building.status == BuildingStatus.CONSTRUCTION
                        && COBBLE_ITEM.equals(live.target.itemId())
                        && !TownStructures.equivalent(level.getBlockState(live.target.pos()), live.target.state())
                        && TownStorage.countSite(level, live.building, COBBLE_ITEM) == 0) demand++;
            }
            int available = TownStorage.count(warehouse, COBBLE_ITEM) + TownStorage.count(mineBoxes, COBBLE_ITEM);
            for (var body : people) {
                if (body instanceof LiveBody live && (MINER_JOB.equals(live.job())
                        || live.job().contains("builder") || live.job().contains("hauler"))) {
                    available += live.count(COBBLE_ITEM);
                }
            }
            // Once the first stone is in hand, include later unbuilt cobble steps
            // at the requesting sites. Scan once per trip, never every navigation tick.
            if (load > 0) {
                if (worker.mineGoal == 0) worker.mineGoal = mineBatchDemand(level, sites);
                if (demand > 0) demand = Math.max(demand, worker.mineGoal);
                if (worker.mineReturning || available >= demand || load >= Items.COBBLESTONE.getDefaultMaxStackSize()
                        || worker.roomFor(COBBLE_ITEM) == 0 || now - worker.lastDig >= 100
                        || !isUsableMinerPickaxe(worker.citizen.getMainHandItem())) {
                    depositMinedCobble(level, worker, mineBoxes, session, now);
                    continue;
                }
            }
            if (available >= demand) {
                worker.activity("矿场待命");
                continue;
            }
            if (!ensureMinerPickaxe(level, town, worker, warehouse, session, now)) {
                continue;
            }
            if (!isUsableMinerPickaxe(worker.citizen.getMainHandItem())) {
                worker.activity("需要可用木镐");
                continue;
            }
            if (worker.roomFor(COBBLE_ITEM) <= 0) {
                if (!worker.relieveCargo()) {
                    worker.activity("背包已满");
                }
                continue;
            }
            var step = TownStructures.nextMineStep(level, town, mine);
            if (step == null) {
                if (load > 0) depositMinedCobble(level, worker, mineBoxes, session, now);
                else worker.activity("矿道受阻或已到安全深度");
                continue;
            }
            if (!worker.feet().equals(step.stand()) || !worker.citizen.onGround()) {
                worker.moveToStand(step.stand());
                worker.activity("沿井架台阶下矿");
                continue;
            }
            worker.citizen.getNavigation().stop();
            BlockState rock = level.getBlockState(step.target());
            String drop = rock.is(Blocks.STONE) ? COBBLE_ITEM : rock.is(Blocks.DEEPSLATE)
                    ? "minecraft:cobbled_deepslate" : itemId(rock.getBlock().asItem());
            if (drop == null || worker.roomFor(drop) == 0) {
                if (load > 0) depositMinedCobble(level, worker, mineBoxes, session, now);
                else worker.activity("请清理矿工背包");
                continue;
            }
            if (CitizenBlocks.destroy(level, worker.citizen, step.target())) {
                worker.lastDig = now;
                worker.activity("开挖矿道");
            }
        }
    }

    private static int mineBatchDemand(ServerLevel level, List<NewTownBrain.Site> sites) {
        int total = 0;
        for (var raw : sites) {
            if (!(raw instanceof LiveSite site) || site.building.status != BuildingStatus.CONSTRUCTION
                    || !COBBLE_ITEM.equals(site.target.itemId())) continue;
            var building = site.building;
            int missing = 0;
            for (var step : building.type().buildSteps(building.level)) {
                if (!step.state().is(Blocks.COBBLESTONE)) continue;
                var pos = TownStructures.worldPos(building, step.x(), step.y(), step.z());
                if (level.isLoaded(pos) && !TownStructures.equivalent(level.getBlockState(pos), step.state())) {
                    missing++;
                }
            }
            total += Math.max(0, missing - TownStorage.countSite(level, building, COBBLE_ITEM));
        }
        return total;
    }

    private static boolean ensureMinerPickaxe(ServerLevel level, Town town, LiveBody worker,
                                               List<Container> warehouse, McSettleSession session, long now) {
        if (equipUsableMinerPickaxe(worker.citizen)) {
            worker.toolPreparationActive = false;
            worker.toolPreparationUnavailable = false;
            return true;
        }
        if (hasAnyUsableMinerPickaxe(worker.citizen)) {
            worker.toolPreparationActive = false;
            worker.toolPreparationUnavailable = true;
            worker.activity("需要空出持镐主手");
            return false;
        }
        BlockPos workbench = findMinerWorkbench(level, town, worker, now);
        if (workbench == null) {
            worker.toolPreparationActive = false;
            worker.toolPreparationUnavailable = true;
            worker.activity("矿场附近没有可用工作台");
            return false;
        }
        LumberToolPlan plan = planMinerTool(level, worker, warehouse, workbench);
        if (plan == null) {
            worker.toolPreparationActive = false;
            worker.toolPreparationUnavailable = true;
            worker.activity("等待木镐材料");
            return false;
        }
        worker.toolPreparationActive = true;
        worker.toolPreparationUnavailable = false;
        if (!plan.missing.isEmpty()) {
            if (plan.containerPos == null) {
                worker.toolPreparationActive = false;
                worker.activity("等待木镐材料");
                return false;
            }
            if (!CitizenBlocks.inReach(worker.citizen, plan.containerPos)) {
                worker.lastWarehouseSource = plan.containerPos;
                worker.moveTo(plan.containerPos.getX(), plan.containerPos.getY(), plan.containerPos.getZ());
                worker.activity("去仓库取木镐材料");
                return false;
            }
            if (!withdrawLumberToolIngredients(worker, plan, warehouse, session)) {
                worker.toolPreparationActive = false;
                worker.activity("木镐材料取用失败");
                return false;
            }
            worker.activity("木镐材料已取");
            return false;
        }
        if (!CitizenBlocks.inReach(worker.citizen, plan.workbench)) {
            worker.moveTo(plan.workbench.getX(), plan.workbench.getY(), plan.workbench.getZ());
            worker.activity("去工作台合成木镐");
            return false;
        }
        if (!craftLumberTool(level, worker, plan, session)) {
            worker.activity("木镐合成失败");
            return false;
        }
        worker.toolPreparationActive = false;
        worker.activity("在工作台合成木镐");
        return false;
    }

    private static void depositMinedCobble(ServerLevel level, LiveBody worker, List<Container> mineBoxes,
                                            McSettleSession session, long now) {
        worker.mineReturning = true;
        SupplySource target = findWarehouseReturnTarget(worker, mineBoxes, COBBLE_ITEM, now);
        if (target == null) {
            worker.activity("等待矿场产地箱空位");
            return;
        }
        if (!CitizenBlocks.inReach(worker.citizen, target.pos())) {
            worker.lastWarehouseSource = target.pos().immutable();
            worker.moveTo(target.pos().getX(), target.pos().getY(), target.pos().getZ());
            worker.activity("把圆石运到矿场产地箱");
            return;
        }
        int amount = Math.min(worker.count(COBBLE_ITEM), Items.COBBLESTONE.getDefaultMaxStackSize());
        if (!NewTownBrain.settleTake(session, worker, COBBLE_ITEM, amount, "mine-deposit-" + worker.id())) {
            worker.activity("结算未扣料");
            return;
        }
        ItemStack removed = worker.citizen.removeItem(COBBLE_ITEM, amount);
        int taken = removed.getCount();
        if (taken < amount) {
            NewTownBrain.settleGive(session, worker, COBBLE_ITEM, amount - taken, "mine-deposit-refund-" + worker.id());
        }
        if (taken <= 0) {
            worker.activity("背包没有圆石");
            return;
        }
        int leftover = TownStorage.insert(List.of(target.container()), removed);
        int moved = taken - leftover;
        if (leftover > 0) {
            worker.give(COBBLE_ITEM, leftover);
            NewTownBrain.settleGive(session, worker, COBBLE_ITEM, leftover, "mine-deposit-refund-" + worker.id());
        }
        if (moved <= 0) {
            worker.activity("矿场产地箱已满");
            return;
        }
        worker.activity("圆石存入矿场产地箱");
    }

    /**
     * One-at-a-time oak sapling replanting inside the active lumber camp's own
     * blueprint nursery cells. The worker withdraws one real item from a
     * reachable real warehouse container, walks to the declared plot, and only
     * then consumes and places it. Missing stock or an occupied plot leaves the
     * world and inventory unchanged, and normal lumber work remains available.
     */
    private static boolean tickLumberCampReplant(ServerLevel level, Town town, BuildingInstance camp,
                                                 LiveBody worker, List<Container> warehouse,
                                                 McSettleSession session, long now) {
        String sapling = LumberCampReplant.OAK_SAPLING_ITEM;
        List<LumberCampReplant.Plot> missing = LumberCampReplant.plantableMissingPlots(level, town, camp);
        if (worker.count(sapling) > 0) {
            if (missing.isEmpty()) {
                return returnReplantSaplingToWarehouse(worker, warehouse, session, now);
            }
            BlockPos target = missing.getFirst().pos();
            if (!CitizenBlocks.inReach(worker.citizen, target)) {
                worker.moveTo(target.getX(), target.getY(), target.getZ());
                worker.activity("去伐木场补种橡树苗");
                return true;
            }
            if (placeReplantSapling(level, town, camp, worker, target, session)) {
                // Placement can succeed several blocks before the approach ends.
                // Don't keep walking under the future canopy after planting.
                worker.citizen.getNavigation().stop();
                worker.activity("在伐木场补种橡树苗");
            } else {
                worker.activity("等待可补种的橡树苗位置");
            }
            return true;
        }
        if (missing.isEmpty() || worker.roomFor(sapling) <= 0) {
            return false;
        }
        SupplySource source = findReachableWarehouseSource(worker, warehouse, sapling, now);
        if (source == null) {
            return false;
        }
        if (!CitizenBlocks.inReach(worker.citizen, source.pos())) {
            worker.lastWarehouseSource = source.pos().immutable();
            worker.moveTo(source.pos().getX(), source.pos().getY(), source.pos().getZ());
            worker.activity("去仓库取橡树苗");
            return true;
        }
        worker.activity(withdrawReplantSapling(worker, source, session)
                ? "从仓库取到橡树苗" : "等待可取用的橡树苗");
        return true;
    }

    private static SupplySource findReachableWarehouseSource(LiveBody worker, List<Container> warehouse,
                                                             String itemId, long now) {
        BlockPos preferredPos = worker.lastWarehouseSource;
        SupplySource preferred = null;
        SupplySource immediate = null;
        List<SupplySource> candidates = new ArrayList<>();
        for (Container container : warehouse) {
            if (!(container instanceof BlockEntity blockEntity)
                    || TownStorage.count(List.of(container), itemId) <= 0) {
                continue;
            }
            BlockPos pos = blockEntity.getBlockPos().immutable();
            SupplySource candidate = new SupplySource(container, pos);
            if (pos.equals(preferredPos)) {
                preferred = candidate;
            }
            if (CitizenBlocks.inReach(worker.citizen, pos)) {
                if (immediate == null || pos.distSqr(worker.feet()) < immediate.pos().distSqr(worker.feet())) {
                    immediate = candidate;
                }
                continue;
            }
            candidates.add(candidate);
        }
        if (preferred != null && (CitizenBlocks.inReach(worker.citizen, preferred.pos())
                || worker.canReachWorkCached(preferred.pos(), now, REACH_CACHE_TICKS))) {
            return preferred;
        }
        if (immediate != null) {
            return immediate;
        }
        candidates.sort(Comparator.comparingDouble(candidate -> candidate.pos().distSqr(worker.feet())));
        for (SupplySource candidate : candidates) {
            if (worker.canReachWorkCached(candidate.pos(), now, REACH_CACHE_TICKS)) {
                return candidate;
            }
        }
        return null;
    }

    private static boolean withdrawReplantSapling(LiveBody worker, SupplySource source, McSettleSession session) {
        String itemId = LumberCampReplant.OAK_SAPLING_ITEM;
        if (source == null || source.container() == null || source.pos() == null
                || !CitizenBlocks.inReach(worker.citizen, source.pos())
                || worker.roomFor(itemId) <= 0
                || TownStorage.count(List.of(source.container()), itemId) <= 0) {
            return false;
        }
        ItemStack pulled = TownStorage.extract(List.of(source.container()), itemId, 1);
        if (pulled.isEmpty() || pulled.getCount() != 1 || !pulled.is(Items.OAK_SAPLING)) {
            if (!pulled.isEmpty()) {
                returnStackToContainerOrDrop(worker, source.container(), pulled);
            }
            return false;
        }
        int leftover = TownStorage.insertIntoInventory(worker.citizen.inventory(), pulled);
        int moved = pulled.getCount() - leftover;
        if (leftover > 0) {
            returnStackToContainerOrDrop(worker, source.container(), pulled.copyWithCount(leftover));
        }
        if (moved <= 0) {
            return false;
        }
        if (!NewTownBrain.settleGive(session, worker, itemId, moved, "lumber-replant-withdraw-" + worker.id())) {
            ItemStack removed = worker.citizen.removeItem(itemId, moved);
            if (!removed.isEmpty()) {
                returnStackToContainerOrDrop(worker, source.container(), removed);
            }
            return false;
        }
        worker.lastWarehouseSource = source.pos().immutable();
        return true;
    }

    private static boolean placeReplantSapling(ServerLevel level, Town town, BuildingInstance camp, LiveBody worker,
                                               BlockPos target, McSettleSession session) {
        String itemId = LumberCampReplant.OAK_SAPLING_ITEM;
        if (!LumberCampReplant.isPlantableMissingPlot(level, town, camp, target)
                || worker.count(itemId) <= 0
                || !CitizenBlocks.inReach(worker.citizen, target)
                || !NewTownBrain.settleTake(session, worker, itemId, 1, "lumber-replant-place-" + worker.id())) {
            return false;
        }
        ItemStack removed = worker.citizen.removeItem(itemId, 1);
        if (removed.getCount() != 1) {
            if (!removed.isEmpty()) {
                worker.give(itemId, removed.getCount());
            }
            NewTownBrain.settleGive(session, worker, itemId, 1, "lumber-replant-refund-" + worker.id());
            return false;
        }
        if (!CitizenBlocks.place(level, worker.citizen, target, Blocks.OAK_SAPLING.defaultBlockState())
                || !level.getBlockState(target).is(Blocks.OAK_SAPLING)) {
            worker.give(itemId, 1);
            NewTownBrain.settleGive(session, worker, itemId, 1, "lumber-replant-refund-" + worker.id());
            return false;
        }
        return true;
    }

    private static boolean returnReplantSaplingToWarehouse(LiveBody worker, List<Container> warehouse,
                                                           McSettleSession session, long now) {
        String itemId = LumberCampReplant.OAK_SAPLING_ITEM;
        if (worker.count(itemId) <= 0) {
            return false;
        }
        SupplySource target = findWarehouseReturnTarget(worker, warehouse, itemId, now);
        if (target == null) {
            worker.activity("等待仓库空位归还树苗");
            return false;
        }
        if (!CitizenBlocks.inReach(worker.citizen, target.pos())) {
            worker.lastWarehouseSource = target.pos().immutable();
            worker.moveTo(target.pos().getX(), target.pos().getY(), target.pos().getZ());
            worker.activity("把多余树苗退回仓库");
            return true;
        }
        if (!NewTownBrain.settleTake(session, worker, itemId, 1, "lumber-replant-return-" + worker.id())) {
            return false;
        }
        ItemStack removed = worker.citizen.removeItem(itemId, 1);
        int actual = removed.getCount();
        if (actual <= 0) {
            NewTownBrain.settleGive(session, worker, itemId, 1, "lumber-replant-return-refund-" + worker.id());
            return false;
        }
        int leftover = TownStorage.insert(List.of(target.container()), removed);
        if (leftover > 0) {
            worker.give(itemId, leftover);
            NewTownBrain.settleGive(session, worker, itemId, leftover,
                    "lumber-replant-return-refund-" + worker.id());
        }
        if (actual - leftover <= 0) {
            return false;
        }
        worker.lastWarehouseSource = target.pos().immutable();
        worker.activity("多余橡树苗已退回仓库");
        return true;
    }

    private static void returnStackToContainerOrDrop(LiveBody worker, Container container, ItemStack stack) {
        int leftover = TownStorage.insert(List.of(container), stack);
        if (leftover > 0) {
            Block.popResource(worker.level, worker.feet(), stack.copyWithCount(leftover));
        }
    }

    private record LumberToolPlan(String toolId, ShapedRecipe recipe, int width, int height, List<ItemStack> pattern,
                                  Map<String, Integer> required, Map<String, Integer> missing,
                                  BlockPos workbench, BlockPos containerPos, ItemStack output) {
    }

    private static boolean ensureLumberjackTool(ServerLevel level, Town town, LiveBody worker,
                                                List<Container> warehouse, McSettleSession session, long now) {
        if (equipUsableLumberAxe(worker.citizen)) {
            worker.toolPreparationActive = false;
            worker.toolPreparationUnavailable = false;
            return true;
        }
        if (hasAnyUsableLumberAxe(worker.citizen)) {
            worker.toolPreparationActive = false;
            worker.toolPreparationUnavailable = true;
            worker.activity("需要空出持斧主手");
            return false;
        }
        BlockPos workbench = findLumberWorkbench(level, town, worker, now);
        if (workbench == null) {
            worker.toolPreparationActive = false;
            worker.toolPreparationUnavailable = true;
            worker.activity("附近没有可用工作台");
            return false;
        }
        LumberToolPlan plan = planLumberTool(level, worker, warehouse, workbench);
        if (plan == null) {
            worker.toolPreparationActive = false;
            worker.toolPreparationUnavailable = true;
            worker.activity("等待木斧材料");
            return false;
        }
        worker.toolPreparationActive = true;
        worker.toolPreparationUnavailable = false;
        if (!plan.missing.isEmpty()) {
            if (plan.containerPos == null) {
                worker.toolPreparationActive = false;
                worker.activity("等待木斧材料");
                return false;
            }
            if (!CitizenBlocks.inReach(worker.citizen, plan.containerPos)) {
                worker.lastWarehouseSource = plan.containerPos;
                worker.moveTo(plan.containerPos.getX(), plan.containerPos.getY(), plan.containerPos.getZ());
                worker.activity("去仓库取木斧材料");
                return false;
            }
            if (!withdrawLumberToolIngredients(worker, plan, warehouse, session)) {
                worker.toolPreparationActive = false;
                worker.activity("木斧材料取用失败");
                return false;
            }
            worker.activity("木斧材料已取");
            return false;
        }
        if (!CitizenBlocks.inReach(worker.citizen, plan.workbench)) {
            worker.moveTo(plan.workbench.getX(), plan.workbench.getY(), plan.workbench.getZ());
            worker.activity("去工作台合成木斧");
            return false;
        }
        if (!craftLumberTool(level, worker, plan, session)) {
            worker.activity("木斧合成失败");
            return false;
        }
        worker.toolPreparationActive = false;
        worker.activity("在工作台合成木斧");
        return false;
    }

    private static boolean equipUsableLumberAxe(CitizenEntity citizen) {
        if (isUsableLumberAxe(citizen.getMainHandItem())) {
            return true;
        }
        if (!citizen.getMainHandItem().isEmpty()) {
            return false;
        }
        ItemStack offhand = citizen.getOffhandItem();
        if (isUsableLumberAxe(offhand)) {
            ItemStack moved = offhand.copy();
            citizen.setItemSlot(EquipmentSlot.OFFHAND, ItemStack.EMPTY);
            citizen.setMainHandItem(moved);
            return true;
        }
        for (int i = 0; i < citizen.inventory().getContainerSize(); i++) {
            ItemStack stack = citizen.inventory().getItem(i);
            if (!isUsableLumberAxe(stack)) {
                continue;
            }
            String id = itemId(stack.getItem());
            if (id == null) {
                return false;
            }
            ItemStack removed = citizen.removeItem(id, 1);
            if (isUsableLumberAxe(removed)) {
                citizen.setMainHandItem(removed);
                return true;
            }
            if (!removed.isEmpty()) {
                citizen.addItem(removed);
            }
            return false;
        }
        return false;
    }

    private static boolean hasAnyUsableLumberAxe(CitizenEntity citizen) {
        if (isUsableLumberAxe(citizen.getMainHandItem()) || isUsableLumberAxe(citizen.getOffhandItem())) {
            return true;
        }
        for (int i = 0; i < citizen.inventory().getContainerSize(); i++) {
            if (isUsableLumberAxe(citizen.inventory().getItem(i))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isUsableLumberAxe(ItemStack stack) {
        return stack != null && !stack.isEmpty() && !TownStorage.isReserved(stack)
                && stack.getItem() instanceof AxeItem && stack.isDamageableItem()
                && stack.getDamageValue() < stack.getMaxDamage();
    }

    private static ShapedRecipe resolveToolRecipe(ServerLevel level, ResourceLocation recipeId, Item expected) {
        var holder = level.getRecipeManager().byKey(recipeId).orElse(null);
        if (holder == null || !(holder.value() instanceof ShapedRecipe recipe)
                || !recipe.canCraftInDimensions(3, 3)) {
            return null;
        }
        ItemStack result = recipe.getResultItem(level.registryAccess());
        if (result.isEmpty() || !result.is(expected) || result.getCount() != 1) {
            return null;
        }
        return recipe;
    }

    private static ShapedRecipe resolveLumberToolRecipe(ServerLevel level) {
        return resolveToolRecipe(level, LUMBER_TOOL_RECIPE, Items.WOODEN_AXE);
    }

    private static BlockPos findLumberWorkbench(ServerLevel level, Town town,
                                                LiveBody worker, long now) {
        return findToolWorkbench(level, town, worker, now, false);
    }

    private static BlockPos findMinerWorkbench(ServerLevel level, Town town, LiveBody worker, long now) {
        return findToolWorkbench(level, town, worker, now, true);
    }

    /**
     * Existing authored workstations only: miners prefer the mine, lumberjacks keep warehouse priority.
     */
    private static BlockPos findToolWorkbench(ServerLevel level, Town town, LiveBody worker, long now,
                                              boolean mining) {
        if (town == null) {
            return null;
        }
        List<BuildingInstance> stations = new ArrayList<>();
        BuildingInstance workplace = mining ? town.mine() : town.lumberCamp();
        if (mining && workplace != null && workplace.isOperational()) stations.add(workplace);
        for (BuildingInstance building : town.buildings.values()) {
            if (building.isOperational() && building.type() != null
                    && BuildingType.isKind(building.typeId, "warehouse")) {
                stations.add(building);
            }
        }
        if (!mining && workplace != null && workplace.isOperational()) stations.add(workplace);
        BlockPos cached = worker.toolWorkbench;
        if (cached != null && level.getBlockState(cached).is(Blocks.CRAFTING_TABLE)) {
            for (BuildingInstance station : stations) {
                if (station.isOperational() && station.contains(cached)
                        && (CitizenBlocks.inReach(worker.citizen, cached)
                        || worker.canReachWorkCached(cached, now, TOOL_REACH_CACHE_TICKS))) {
                    return cached;
                }
            }
        }
        for (BuildingInstance station : stations) {
            if (!station.isOperational()) {
                continue;
            }
            int[] size = station.footprint();
            int height = station.type().sizeY();
            List<BlockPos> tables = new ArrayList<>();
            for (int x = station.originX; x < station.originX + size[0]; x++) {
                for (int y = station.originY; y < station.originY + height; y++) {
                    for (int z = station.originZ; z < station.originZ + size[1]; z++) {
                        BlockPos pos = new BlockPos(x, y, z);
                        if (level.getBlockState(pos).is(Blocks.CRAFTING_TABLE)) {
                            tables.add(pos.immutable());
                        }
                    }
                }
            }
            tables.sort(Comparator.comparingDouble(pos -> pos.distSqr(worker.feet())));
            BlockPos exposed = null;
            for (BlockPos table : tables) {
                if (!workbenchExposed(level, worker.citizen, table)) {
                    continue;
                }
                if (exposed == null) {
                    exposed = table;
                }
                if (worker.canReachWorkCached(table, now, TOOL_REACH_CACHE_TICKS)) {
                    worker.toolWorkbench = table;
                    return table;
                }
            }
            if (exposed != null) {
                worker.toolWorkbench = exposed;
                return exposed;
            }
        }
        worker.toolWorkbench = null;
        return null;
    }

    private static boolean workbenchExposed(ServerLevel level, CitizenEntity worker, BlockPos table) {
        for (net.minecraft.core.Direction direction : net.minecraft.core.Direction.Plane.HORIZONTAL) {
            BlockPos stand = table.relative(direction);
            if (McNavPassage.canStand(level, stand)
                    && CitizenBlocks.couldReach(stand, table, 0.6D)
                    && CitizenBlocks.clearSight(level, stand, table, worker)) {
                return true;
            }
        }
        return false;
    }

    private static LumberToolPlan planLumberTool(ServerLevel level, LiveBody worker, List<Container> warehouse,
                                                 BlockPos workbench) {
        return planTool(level, worker, warehouse, workbench, LUMBER_TOOL, LUMBER_TOOL_RECIPE, Items.WOODEN_AXE);
    }

    private static LumberToolPlan planMinerTool(ServerLevel level, LiveBody worker, List<Container> warehouse,
                                                BlockPos workbench) {
        return planTool(level, worker, warehouse, workbench, MINER_TOOL, MINER_TOOL_RECIPE, Items.WOODEN_PICKAXE);
    }

    private static LumberToolPlan planTool(ServerLevel level, LiveBody worker, List<Container> warehouse,
                                           BlockPos workbench, String toolId, ResourceLocation recipeId,
                                           Item expectedOutput) {
        ShapedRecipe recipe = resolveToolRecipe(level, recipeId, expectedOutput);
        if (recipe == null) {
            return null;
        }
        Map<String, Integer> workerCounts = containerCounts(worker.citizen.inventory());
        LumberToolPlan solo = attemptToolPlan(level, toolId, expectedOutput, recipe, workerCounts, Map.of(),
                null, workbench);
        if (solo != null && solo.missing.isEmpty()) {
            return solo;
        }
        List<Container> candidates = new ArrayList<>(warehouse);
        candidates.sort(Comparator
                .comparingInt((Container container) -> {
                    BlockPos pos = containerPos(container);
                    return pos != null && pos.equals(worker.toolContainer) ? 0 : 1;
                })
                .thenComparingDouble(container -> {
                    BlockPos pos = containerPos(container);
                    return pos == null ? Double.MAX_VALUE : pos.distSqr(worker.feet());
                }));
        for (Container candidate : candidates) {
            BlockPos pos = containerPos(candidate);
            if (pos == null || !warehouseHasRecipeIngredient(candidate, recipe)) {
                continue;
            }
            Map<String, Integer> containerCounts = containerCounts(candidate);
            LumberToolPlan plan = attemptToolPlan(level, toolId, expectedOutput, recipe, workerCounts,
                    containerCounts, pos, workbench);
            if (plan != null && !plan.missing.isEmpty()) {
                worker.toolContainer = pos;
                return plan;
            }
        }
        return solo;
    }

    private static LumberToolPlan attemptToolPlan(ServerLevel level, String toolId, Item expectedOutput,
                                                  ShapedRecipe recipe, Map<String, Integer> workerCounts,
                                                  Map<String, Integer> containerCounts,
                                                  BlockPos containerPos, BlockPos workbench) {
        int width = recipe.getWidth();
        int height = recipe.getHeight();
        if (width <= 0 || height <= 0 || width > 3 || height > 3) {
            return null;
        }
        var ingredients = recipe.getIngredients();
        int cells = width * height;
        if (ingredients.size() != cells) {
            return null;
        }
        Map<String, Integer> combined = new LinkedHashMap<>(workerCounts);
        for (Map.Entry<String, Integer> entry : containerCounts.entrySet()) {
            combined.merge(entry.getKey(), entry.getValue(), Integer::sum);
        }
        List<ItemStack> pattern = new ArrayList<>(cells);
        Map<String, Integer> required = new LinkedHashMap<>();
        for (int i = 0; i < cells; i++) {
            Ingredient ingredient = ingredients.get(i);
            if (ingredient == null || ingredient.isEmpty()) {
                pattern.add(ItemStack.EMPTY);
                continue;
            }
            String chosenId = null;
            Item chosenItem = null;
            for (ItemStack option : ingredient.getItems()) {
                if (option == null || option.isEmpty()) {
                    continue;
                }
                String id = itemId(option.getItem());
                if (id == null || combined.getOrDefault(id, 0) <= 0) {
                    continue;
                }
                chosenId = id;
                chosenItem = option.getItem();
                combined.put(id, combined.get(id) - 1);
                break;
            }
            if (chosenItem == null) {
                return null;
            }
            pattern.add(new ItemStack(chosenItem, 1));
            required.merge(chosenId, 1, Integer::sum);
        }
        Map<String, Integer> missing = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> entry : required.entrySet()) {
            int need = Math.max(0, entry.getValue() - workerCounts.getOrDefault(entry.getKey(), 0));
            if (need > 0) {
                if (containerPos == null || containerCounts.getOrDefault(entry.getKey(), 0) < need) {
                    return null;
                }
                missing.put(entry.getKey(), need);
            }
        }
        CraftingInput input = CraftingInput.of(width, height, pattern);
        if (!recipe.matches(input, level)) {
            return null;
        }
        ItemStack output = recipe.assemble(input, level.registryAccess());
        if (output.isEmpty() || !output.is(expectedOutput) || output.getCount() != 1) {
            return null;
        }
        for (ItemStack remainder : recipe.getRemainingItems(input)) {
            if (!remainder.isEmpty()) {
                return null;
            }
        }
        return new LumberToolPlan(toolId, recipe, width, height, List.copyOf(pattern), required, missing,
                workbench, missing.isEmpty() ? null : containerPos, output.copy());
    }

    private static Map<String, Integer> containerCounts(Container container) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack stack = container.getItem(i);
            if (stack.isEmpty() || TownStorage.isReserved(stack)) {
                continue;
            }
            String id = itemId(stack.getItem());
            if (id != null) {
                counts.merge(id, stack.getCount(), Integer::sum);
            }
        }
        return counts;
    }

    private static boolean warehouseHasRecipeIngredient(Container container, ShapedRecipe recipe) {
        Map<String, Integer> counts = containerCounts(container);
        if (counts.isEmpty()) {
            return false;
        }
        for (Ingredient ingredient : recipe.getIngredients()) {
            if (ingredient == null || ingredient.isEmpty()) {
                continue;
            }
            for (ItemStack option : ingredient.getItems()) {
                if (!option.isEmpty() && counts.containsKey(itemId(option.getItem()))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static BlockPos containerPos(Container container) {
        return container instanceof BlockEntity blockEntity ? blockEntity.getBlockPos().immutable() : null;
    }

    private static boolean withdrawLumberToolIngredients(LiveBody worker, LumberToolPlan plan,
                                                         List<Container> warehouse, McSettleSession session) {
        if (plan.containerPos == null && !plan.missing.isEmpty()) {
            return false;
        }
        Container target = null;
        for (Container container : warehouse) {
            if (plan.containerPos != null && plan.containerPos.equals(containerPos(container))) {
                target = container;
                break;
            }
        }
        if (target == null) {
            return false;
        }
        for (Map.Entry<String, Integer> entry : plan.missing.entrySet()) {
            if (TownStorage.count(List.of(target), entry.getKey()) < entry.getValue()
                    || worker.roomFor(entry.getKey()) < entry.getValue()) {
                return false;
            }
        }
        Map<String, Integer> withdrawn = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> entry : plan.missing.entrySet()) {
            String itemId = entry.getKey();
            int count = entry.getValue();
            ItemStack pulled = TownStorage.extract(List.of(target), itemId, count);
            if (pulled.isEmpty() || pulled.getCount() != count) {
                if (!pulled.isEmpty()) {
                    int leftover = TownStorage.insert(List.of(target), pulled);
                    if (leftover > 0) {
                        Block.popResource(worker.level, worker.feet(), pulled.copyWithCount(leftover));
                    }
                }
                rollbackToolWithdrawals(worker, target, session, withdrawn);
                return false;
            }
            int leftover = TownStorage.insertIntoInventory(worker.citizen.inventory(), pulled);
            int moved = pulled.getCount() - leftover;
            if (leftover > 0) {
                int back = TownStorage.insert(List.of(target), pulled.copyWithCount(leftover));
                if (back > 0) {
                    Block.popResource(worker.level, worker.feet(), pulled.copyWithCount(back));
                }
            }
            if (moved <= 0 || !NewTownBrain.settleGive(session, worker, itemId, moved,
                    plan.toolId + "-tool-withdraw-" + worker.id())) {
                if (moved > 0) {
                    returnIngredient(worker, target, session, itemId, moved, false);
                }
                rollbackToolWithdrawals(worker, target, session, withdrawn);
                return false;
            }
            withdrawn.put(itemId, moved);
        }
        return true;
    }

    private static void rollbackToolWithdrawals(LiveBody worker, Container target, McSettleSession session,
                                                Map<String, Integer> withdrawn) {
        for (Map.Entry<String, Integer> entry : withdrawn.entrySet()) {
            returnIngredient(worker, target, session, entry.getKey(), entry.getValue(), true);
        }
    }

    private static void returnIngredient(LiveBody worker, Container target, McSettleSession session,
                                         String itemId, int count, boolean reverseLedger) {
        if (reverseLedger) {
            if (!NewTownBrain.settleTake(session, worker, itemId, count,
                    "lumber-tool-rollback-" + worker.id())) {
                return;
            }
        }
        ItemStack removed = worker.citizen.removeItem(itemId, count);
        int actual = removed.getCount();
        if (actual > 0) {
            int leftover = TownStorage.insert(List.of(target), removed.copyWithCount(actual));
            if (leftover > 0) {
                Block.popResource(worker.level, worker.feet(), removed.copyWithCount(leftover));
            }
        }
    }

    private static boolean craftLumberTool(ServerLevel level, LiveBody worker, LumberToolPlan plan,
                                           McSettleSession session) {
        boolean equip = plan.toolId.equals(MINER_TOOL) || plan.toolId.equals(LUMBER_TOOL);
        if (!CitizenBlocks.inReach(worker.citizen, plan.workbench)
                || !level.getBlockState(plan.workbench).is(Blocks.CRAFTING_TABLE)
                || (equip ? !worker.citizen.getMainHandItem().isEmpty() : worker.roomFor(plan.toolId) < 1)) {
            return false;
        }
        Item expectedOutput = BuiltInRegistries.ITEM.get(ResourceLocation.parse(plan.toolId));
        CraftingInput input = CraftingInput.of(plan.width, plan.height, plan.pattern);
        if (!plan.recipe.matches(input, level)) {
            return false;
        }
        ItemStack output = plan.recipe.assemble(input, level.registryAccess());
        if (output.isEmpty() || !output.is(expectedOutput) || output.getCount() != 1
                || output.getDamageValue() != 0) {
            return false;
        }
        for (ItemStack remainder : plan.recipe.getRemainingItems(input)) {
            if (!remainder.isEmpty()) {
                return false;
            }
        }
        for (Map.Entry<String, Integer> entry : plan.required.entrySet()) {
            if (worker.citizen.countItem(entry.getKey()) < entry.getValue()) {
                return false;
            }
        }
        Map<String, Integer> consumed = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> entry : plan.required.entrySet()) {
            String itemId = entry.getKey();
            int count = entry.getValue();
            if (!NewTownBrain.settleTake(session, worker, itemId, count,
                    plan.toolId + "-tool-craft-" + worker.id())) {
                rollbackCraftedIngredients(session, worker, consumed);
                return false;
            }
            ItemStack removed = worker.citizen.removeItem(itemId, count);
            if (removed.getCount() != count) {
                if (!removed.isEmpty()) {
                    worker.give(itemId, removed.getCount());
                    NewTownBrain.settleGive(session, worker, itemId, removed.getCount(),
                            plan.toolId + "-tool-craft-refund-" + worker.id());
                }
                rollbackCraftedIngredients(session, worker, consumed);
                return false;
            }
            consumed.put(itemId, count);
        }
        if (!NewTownBrain.settleGive(session, worker, plan.toolId, output.getCount(),
                plan.toolId + "-tool-craft-out-" + worker.id())) {
            rollbackCraftedIngredients(session, worker, consumed);
            return false;
        }
        if (equip) worker.citizen.setMainHandItem(output.copy());
        else worker.give(plan.toolId, output.getCount());
        return true;
    }

    private static void rollbackCraftedIngredients(McSettleSession session, LiveBody worker,
                                                   Map<String, Integer> consumed) {
        for (Map.Entry<String, Integer> entry : consumed.entrySet()) {
            worker.give(entry.getKey(), entry.getValue());
            NewTownBrain.settleGive(session, worker, entry.getKey(), entry.getValue(),
                    "lumber-tool-craft-back-" + worker.id());
        }
    }

    private static final String WHEAT = "minecraft:wheat";
    private static final String SEEDS = NewTownBrain.WHEAT_SEEDS;
    private static final String HOE = "minecraft:wooden_hoe";

    /**
     * NEW-only personal food loop. A hungry citizen first eats real carried
     * food; otherwise they walk to a real reachable market container, buy one
     * edible market good at the live price through the atomic market service,
     * and consume it from their backpack. No food, money or loose change is
     * ever dropped or minted here. An active trip to a stocked market
     * takes priority over work. An unavailable meal is retried in the background.
     */
    private static boolean tickCitizenFood(ServerLevel level, Town town, LiveBody body, long now,
                                           McSettleSession session) {
        if (level == null || town == null || body == null || body.citizen == null) {
            return false;
        }
        CitizenEntity citizen = body.citizen;
        // A delivery loaf is cargo even if the hauler becomes hungry en route.
        var opening = town.foundingGrant < 0
                && FoundingRations.portions(town.citizens.get(citizen.getUUID()), citizen.hunger()) > 0
                ? FoundingRations.site(town) : null;
        if (citizen.hunger() >= HUNGER_EAT_THRESHOLD && opening == null) {
            body.foodWait = null;
            body.seekingMeal = false;
            return false;
        }
        // Delivery loaves keep a hauler on the market route, but founding
        // backpack bread must still be eaten or ridge work starves while the
        // crew waits on kelp after a reload (1119 spruce-plank stall).
        if ("civitas:hauler".equals(body.job()) && body.count(BakeryProduction.BREAD) > 0
                && opening == null) {
            body.foodWait = null;
            body.seekingMeal = false;
            return false;
        }
        if (now < body.nextFoodTick) return body.seekingMeal;
        // Reach probes require firm footing. Do not cache a jump over a step
        // as an unreachable market and send the hungry worker back to work.
        if (body.seekingMeal && !citizen.onGround() && !citizen.isInWater() && !citizen.isInLava()) {
            return true;
        }
        body.nextFoodTick = now + FOOD_RETRY_TICKS;
        body.seekingMeal = false;
        body.foodWait = null;
        // 1. Existing real food in the citizen's own backpack is eaten first.
        for (int i = 0; i < citizen.inventory().getContainerSize(); i++) {
            ItemStack stack = citizen.inventory().getItem(i);
            if (stack.isEmpty() || CitizenEntity.isReserved(stack) || !CitizenBlocks.edible(stack)) {
                continue;
            }
            ResourceLocation id = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.getItem());
            if (id == null) {
                continue;
            }
            int before = citizen.hunger();
            ItemStack eaten;
            if (town.foundingGrant < 0 && stack.is(Items.BREAD) && town.market() == null) {
                eaten = stack.copyWithCount(1);
                if (!NewTownBrain.consumeForSite(session, body, BakeryProduction.BREAD, 1, () -> true)) continue;
            } else {
                eaten = citizen.removeItem(id.toString(), 1);
                if (eaten.isEmpty()) continue;
            }
            citizen.setHunger(Math.min(100, citizen.hunger() + FOOD_RESTORE));
            citizen.adjustSatisfaction(3);
            citizen.setActivity("吃自备食物：" + eaten.getHoverName().getString());
            if (town.foundingGrant < 0)
                Civitas.LOGGER.info("Founding meal worker={} item={} hunger={}->{} remaining={}",
                        body.id(), id, before, citizen.hunger(), body.count(id.toString()));
            syncFoodRecord(town, citizen);
            return true;
        }
        if (opening != null) return eatAtFoundingSite(level, town, opening, body, now, session);
        // 2. Otherwise find an operational market with real edible stock.
        BuildingInstance market = town.market();
        if (market == null || !market.isOperational() || market.status != BuildingStatus.COMPLETE
                || !town.dimension.equals(level.dimension())) {
            return reliefOrWait(level, town, body, "饥饿：等待运营市场");
        }
        List<Container> marketContainers = TownStorage.marketContainers(level, town);
        if (marketContainers.isEmpty()) {
            return reliefOrWait(level, town, body, "饥饿：等待市场食物");
        }
        String chosen = null;
        int chosenPrice = 0;
        int cheapestStockedPrice = Integer.MAX_VALUE;
        int funds = MarketManager.funds(citizen);
        for (String food : CivitasData.rules().foods()) {
            ResourceLocation id = ResourceLocation.tryParse(food);
            Item item = id == null ? null : net.minecraft.core.registries.BuiltInRegistries.ITEM.get(id);
            if (item == null || !CitizenBlocks.edible(new ItemStack(item))
                    || !CivitasData.rules().marketGoods().containsKey(food)) {
                continue;
            }
            if (MarketManager.stock(level, town, food) <= 0) {
                continue;
            }
            int unit = MarketManager.price(level, town, food);
            cheapestStockedPrice = Math.min(cheapestStockedPrice, unit);
            if (chosen == null && unit <= funds) {
                chosen = food;
                chosenPrice = unit;
            }
        }
        if (chosen == null) {
            return reliefOrWait(level, town, body, cheapestStockedPrice == Integer.MAX_VALUE
                    ? "饥饿：等待市场食物"
                    : "饥饿：缺钱买食物（需 " + cheapestStockedPrice + " 元，只有 " + funds + " 元）");
        }
        // 3. Choose a real market container that actually holds the chosen
        // food and has a reachable exposed standing position.
        Container sourceContainer = null;
        BlockPos sourcePos = null;
        for (Container container : marketContainers) {
            if (TownStorage.count(List.of(container), chosen) <= 0
                    || !(container instanceof BlockEntity blockEntity)) {
                continue;
            }
            BlockPos pos = blockEntity.getBlockPos().immutable();
            boolean usable = CitizenBlocks.inReach(citizen, pos)
                    || (containerExposed(body, pos)
                    && body.canReachWorkCached(pos, now, REACH_CACHE_TICKS));
            if (!usable) {
                continue;
            }
            if (sourceContainer == null || pos.distSqr(body.feet()) < sourcePos.distSqr(body.feet())) {
                sourceContainer = container;
                sourcePos = pos;
            }
        }
        if (sourceContainer == null) {
            return reliefOrWait(level, town, body, "饥饿：等待可达的市场容器");
        }
        if (!CitizenBlocks.inReach(citizen, sourcePos)) {
            body.seekingMeal = true;
            var hall = town.townHall();
            if (hall != null && hall.isOperational() && !hall.contains(sourcePos)
                    && (body.routeThroughGate(hall, false) || body.roundHallCorner(hall, sourcePos))) {
                citizen.setActivity("经市政厅院门去市场买食物");
            } else {
                body.approachWarehouse(sourcePos, now);
                citizen.setActivity("去市场买食物");
            }
            syncFoodRecord(town, citizen);
            return true;
        }
        String requestId = "npc-food-" + citizen.getStringUUID() + "-" + now + "-" + chosen;
        if (MarketManager.citizenBuyAndConsume(citizen, level, town, chosen, requestId)) {
            body.nextFoodTick = now + 20L;
            return true;
        }
        return body.waitForFood(town, "饥饿：市场交易失败，等待重试");
    }

    /** Only after the paid market path found no usable offer. Re-evaluate every retry. */
    private static boolean reliefOrWait(ServerLevel level, Town town, LiveBody body, String reason) {
        var citizen = body.citizen;
        if (!town.reliefEnabled || MarketManager.funds(citizen) >= 4 || !level.dimension().equals(town.dimension))
            return body.waitForFood(town, reason);
        BlockPos target = null;
        for (Container box : TownStorage.warehouseContainers(level, town)) {
            if (!(box instanceof BlockEntity block) || TownStorage.mealSlot(box) < 0) continue;
            BlockPos pos = block.getBlockPos();
            if (CitizenBlocks.inReach(citizen, pos)) {
                if (TownStorage.containerAt(level, pos) != box) continue;
                ItemStack meal = TownStorage.takeMeal(box);
                if (meal.isEmpty()) continue;
                int before = citizen.hunger();
                citizen.setHunger(Math.min(100, before + FOOD_RESTORE));
                citizen.setActivity("在仓库吃救济口粮：" + meal.getHoverName().getString());
                syncFoodRecord(town, citizen);
                com.civitas.town.TownManager.markDirty(level);
                Civitas.LOGGER.info("Warehouse meal worker={} item={} box={} hunger={}->{}", body.id(),
                        itemId(meal.getItem()), pos, before, citizen.hunger());
                return true;
            }
            if ((target == null || pos.distSqr(body.feet()) < target.distSqr(body.feet()))
                    && containerExposed(body, pos) && body.canReachWorkCached(pos, level.getGameTime(), REACH_CACHE_TICKS))
                target = pos;
        }
        if (target == null) return body.waitForFood(town, reason + "，仓库暂无可取的救济口粮");
        body.seekingMeal = true;
        body.approachWarehouse(target, level.getGameTime());
        citizen.setActivity("去仓库领取救济口粮");
        syncFoodRecord(town, citizen);
        return true;
    }

    /** Give the waiting diner the first chance to pick up the actual drop. Never lock or move it. */
    public static boolean yieldCampfireDrop(CitizenEntity picker, ItemEntity item) {
        if (!(picker.level() instanceof ServerLevel level) || item.getOwner() != null
                || !item.getItem().is(Items.DRIED_KELP)) return false;
        var town = picker.town();
        var hall = town == null ? null : FoundingRations.site(town);
        if (hall == null) return false;
        for (var record : town.aliveCitizens()) {
            var other = BODIES.getOrDefault(level, Map.of()).get(record.entityId);
            if (other == null || other.citizen == picker || !other.citizen.isAlive()
                    || level.getEntity(record.entityId) != other.citizen || !town.id.equals(other.citizen.townId())
                    || !other.citizen.pickupBounds().intersects(item.getBoundingBox())
                    || !other.campfire.awaitingDrop(level, hall, LiveGrove.plotData(other), item)
                    || FoundingRations.portions(record, other.citizen.hunger()) == 0
                    || com.civitas.town.BreadMeal.locked(town, record.entityId)
                    || other.roomFor("minecraft:dried_kelp") == 0) continue;
            Civitas.LOGGER.debug("Founding meal yield picker={} diner={} age={}", picker.getUUID(), other.id(), item.getAge());
            return true;
        }
        return false;
    }

    private static LiveBody firstCampfireDiner(ServerLevel level, Town town, LiveBody cook,
                                               BlockPos fire, int placed, long now) {
        var diner = cook;
        long first = town.citizens.get(cook.citizen.getUUID()).lowSatisfactionSince;
        for (var record : town.aliveCitizens()) {
            if (record.lowSatisfactionSince < 0 || record.lowSatisfactionSince >= first) continue;
            var other = BODIES.getOrDefault(level, Map.of()).get(record.entityId);
            if (other == null || !other.citizen.isAlive() || level.getEntity(record.entityId) != other.citizen
                    || !town.id.equals(other.citizen.townId()) || com.civitas.town.BreadMeal.locked(town, record.entityId)
                    || other.citizen.blockPosition().distSqr(fire) > (long) town.radius * town.radius || other.inWater()
                    || other.seekingMeal || other.count(FoundingKelp.ITEM) > 0) continue;
            var bag = other.citizen.inventory();
            boolean food = false;
            for (int i = 0; i < bag.getContainerSize(); i++) {
                ItemStack stack = bag.getItem(i);
                if (CitizenBlocks.edible(stack) && !CitizenEntity.isReserved(stack)) {
                    food = true;
                    break;
                }
            }
            int need = FoundingRations.portions(record, other.citizen.hunger());
            if (!FoundingCampfire.canServeFirst(record.lowSatisfactionSince, first, need,
                    placed, other.roomFor("minecraft:dried_kelp"), food)
                    || !other.canReachWorkCached(fire, now, REACH_CACHE_TICKS)) continue;
            first = record.lowSatisfactionSince;
            diner = other;
        }
        return diner;
    }

    private static net.minecraft.nbt.CompoundTag campfireDiner(ServerLevel level, Town town, LiveBody cook,
                                                                BlockPos fire, int placed, long now) {
        var diner = firstCampfireDiner(level, town, cook, fire, placed, now);
        if (diner != cook) {
            Civitas.LOGGER.info("Founding meal invitation cook={} diner={} since={} placed={}",
                    cook.id(), diner.id(), town.citizens.get(diner.citizen.getUUID()).lowSatisfactionSince, placed);
            // Workers who stayed beside the previous batch should step away
            // from the drop, not collect the next person's food by proximity.
            for (var record : town.aliveCitizens()) {
                var other = BODIES.getOrDefault(level, Map.of()).get(record.entityId);
                if (other == null || other == diner || !town.id.equals(other.citizen.townId())
                        || other.citizen.blockPosition().distSqr(fire) > 9) continue;
                other.leaveHearth = fire;
                other.leaveHearthUntil = now + 100;
            }
        }
        return LiveGrove.plotData(diner);
    }

    // Let a fed hauler finish the current lantern before starting an optional
    // trip for a neighbour. A blocked order cannot renew its own priority, and
    // time spent waiting for the hall's iron or charcoal furnace does not count:
    // a slow kiln must not hand the lantern to a second worker mid-batch.
    // Each distinct stage can start one window, in either direction. Moving
    // the same iron between people cannot renew the same stages indefinitely.
    static final class LanternHandoff {
        static final long TICKS = 600L;
        static final int STAGE_IRON = 0;
        static final int STAGE_INGOT = 1;
        static final int STAGE_NUGGETS = 2;
        static final int STAGE_LANTERN = 3;
        static final int STAGE_PLACING = 4;
        private UUID site;
        private int step;
        private int seenStages;
        private long since;
        private long paused;
        private long pausedAt = -1;

        boolean active(UUID hall, int placed, long now, boolean carryingIron, boolean gathering, boolean waiting) {
            return active(hall, placed, now, carryingIron, gathering, waiting, STAGE_IRON);
        }

        boolean active(UUID hall, int placed, long now, boolean carryingIron, boolean gathering, boolean waiting,
                       int progress) {
            if (!carryingIron || gathering) return false;
            if (!hall.equals(site) || placed != step) {
                site = hall;
                step = placed;
                seenStages = 0;
            }
            int flag = 1 << progress;
            if ((seenStages & flag) == 0) {
                seenStages |= flag;
                since = now;
                paused = 0;
                pausedAt = -1;
            }
            if (now < since) return false;
            if (waiting) {
                if (pausedAt < 0) pausedAt = now;
            } else if (pausedAt >= 0) {
                paused += now - pausedAt;
                pausedAt = -1;
            }
            long spent = now - since - paused - (pausedAt >= 0 ? now - pausedAt : 0);
            return spent < TICKS;
        }
    }

    /** Charge at most one tick of a real oak search, never the time spent on a different job. */
    static final class OakWait {
        private UUID site;
        private int step, searched;
        private long last;

        int search(UUID id, int placed, long now) {
            if (!id.equals(site) || placed != step || now < last) {
                site = id;
                step = placed;
                searched = 0;
            } else if (now != last && searched < 400) {
                searched++;
            }
            last = now;
            return searched;
        }

        void clear() {
            site = null;
        }
    }

    private static int reliefMeal(ServerLevel level, Town town, BuildingInstance hall, LiveBody body, long now) {
        if (!"civitas:hauler".equals(body.job()) || body.citizen.hunger() < HUNGER_EAT_THRESHOLD) return 0;
        var target = TownStructures.currentBuildTarget(hall);
        if (target == null) return 0;
        var fire = body.campfire.emptyFire(level, hall, LiveGrove.plotData(body), now);
        if (fire == null) return 0;
        var diner = firstCampfireDiner(level, town, body, fire, 2, now);
        if (diner == body || !"civitas:builder".equals(diner.job())) return 0;
        int hunger = diner.citizen.hunger();
        int need = FoundingRations.portions(town.citizens.get(diner.citizen.getUUID()), hunger);
        int portions = FoundingCampfire.reliefPortions(body.citizen.hunger(), hunger, need, body.count(target.itemId()) > 0);
        if (portions > 0 && NewTownBrain.LANTERN.equals(target.itemId())) {
            // The finished lantern is still this hauler's handoff: he must carry it
            // to the builder, and the builder must place it, before an optional
            // kelp trip may pull him away.
            int ingots = body.count("minecraft:iron_ingot"), nuggets = body.count("minecraft:iron_nugget");
            boolean holdingLantern = body.count(NewTownBrain.LANTERN) > 0;
            boolean placing = !holdingLantern && lanternAwaitingPlacement(level, town, hall);
            boolean handoff = holdingLantern || placing || lanternHandoffInHand(ingots, nuggets,
                    body.count("minecraft:raw_iron"),
                    canSmeltLanternIron(level, town, hall), lanternKiln(level, town, hall, true) != null);
            if (body.lanternHandoff.active(hall.id, hall.placedSteps, now, handoff,
                    body.rationKelp.gathering() || body.count(FoundingKelp.ITEM) > 0,
                    holdingLantern || placing || lanternKilnBusy(level, hall, true),
                    lanternHandoffStage(holdingLantern, placing, ingots, nuggets))) return 0;
        }
        return portions;
    }

    /** Progress through the lantern handoff; every stage change renews the 600-tick budget. */
    static int lanternHandoffStage(boolean holdingLantern, boolean placing, int ingots, int nuggets) {
        if (holdingLantern) return LanternHandoff.STAGE_LANTERN;
        if (placing) return LanternHandoff.STAGE_PLACING;
        if (nuggets >= 8) return LanternHandoff.STAGE_NUGGETS;
        if (ingots > 0) return LanternHandoff.STAGE_INGOT;
        return LanternHandoff.STAGE_IRON;
    }

    /** The hall's lantern reached the site chest or the builder's hands, but its step is still unplaced. */
    private static boolean lanternAwaitingPlacement(ServerLevel level, Town town, BuildingInstance hall) {
        if (!TownStorage.foundationDepot(level, hall)) return false;
        // The finished lantern may have landed in the main site chest or in an
        // overflow chest marked for the site.
        if (TownStorage.count(TownStorage.siteContainers(level, hall), NewTownBrain.LANTERN) > 0) return true;
        // Only this hall's assigned builder holds a lantern that is about to be
        // placed here; a lantern in another builder's hands belongs to another site.
        var board = logisticsBoard(level, town.id, false);
        String assigned = board == null ? null : board.assignedBuilder(hall.id.toString());
        LiveBody builder = assigned == null ? null : liveBody(level, assigned);
        if (builder != null && builder.citizen != null && builder.citizen.isAlive()
                && "civitas:builder".equals(builder.job())) {
            return builder.count(NewTownBrain.LANTERN) > 0;
        }
        // No usable assignment (no board, no assigned builder, or that builder is
        // offline, dead or transferred): any builder of this town carrying the
        // finished lantern is on the way to place it.
        Map<UUID, LiveBody> bodies = BODIES.get(level);
        if (bodies == null) return false;
        for (LiveBody other : bodies.values()) {
            if (other == null || other.citizen == null || !other.citizen.isAlive()) continue;
            if (!town.id.toString().equals(other.townKey)) continue;
            if ("civitas:builder".equals(other.job()) && other.count(NewTownBrain.LANTERN) > 0) return true;
        }
        return false;
    }

    /** The hauler still has to finish this lantern: its iron, a kiln batch, or the finished lantern itself. */
    static boolean lanternHandoffInHand(int ingots, int nuggets, int rawIron, boolean canSmeltRaw, boolean pendingKiln) {
        return ingots > 0 || nuggets >= 8 || rawIron > 0 && canSmeltRaw || pendingKiln;
    }

    /** A grower carrying lantern iron or a torch belongs to the lantern handoff, not the field. */
    static boolean holdGrowerForLantern(String item, boolean hasIron, boolean hasTorch) {
        return NewTownBrain.LANTERN.equals(item) && (hasIron || hasTorch);
    }

    /** Wait for a neighbour's torch to reach the depot instead of burning fresh charcoal for one. */
    static boolean waitForLanternTorch(boolean hasTorch, boolean peerCarriesTorch) {
        return !hasTorch && peerCarriesTorch;
    }

    /**
     * Whether an owned furnace still holds this site's charcoal batch. While the
     * batch burns the fuel slot can be empty (a log fuel is consumed at ignition
     * and the second stick halfway through), so a lit furnace still counts; a
     * lone charcoal in the output is always collected.
     */
    static boolean charcoalBatchOwned(boolean ownLog, int logCount, boolean outputEmpty, boolean fuelEmpty,
                                      boolean fuelOurs, boolean lit, boolean charcoalOutput, int charcoalCount) {
        return ownLog && logCount == 1 && outputEmpty && (lit || !fuelEmpty && fuelOurs)
                || charcoalOutput && charcoalCount == 1;
    }

    private static boolean gatherCampfireMeal(ServerLevel level, Town town, BuildingInstance hall, LiveBody body,
                                               int need, int relief, long now) {
        if (!"civitas:hauler".equals(body.job()) || town.center == null || need <= 0
                || body.roomFor(FoundingKelp.ITEM) == 0 || body.roomFor("minecraft:dried_kelp") < need) return false;
        int held = body.count(FoundingKelp.ITEM);
        if (held >= need) return false;
        var record = town.citizens.get(body.citizen.getUUID());
        var target = TownStructures.currentBuildTarget(hall);
        if (record == null || target == null) return false;
        int room = held + body.roomFor(FoundingKelp.ITEM);
        int limit = relief > 0 && room >= relief ? relief : FoundingKelp.mealLimit(
                record.lowSatisfactionSince, now, need, room, body.count(target.itemId()) > 0);
        if (limit == 0) return false;
        var data = LiveGrove.plotData(body);
        var fire = body.campfire.emptyFire(level, hall, data, now);
        if (fire == null) return false;
        boolean gathering = body.rationKelp.gather(level, body.citizen, town.center, town.radius, hall.id.toString(), fire, 0, now,
                data, body.timberRetry, p -> LiveGrove.plotSafe(level, town, p), body::moveToStand, body::activity, limit);
        // Recheck the water column, breathing reserve and real reach for each
        // downward stroke. Keep the normal food interval for travel and cutting.
        if (gathering && body.rationKelp.diving()) body.nextFoodTick = now + 1;
        return gathering;
    }

    private static boolean eatAtFoundingSite(ServerLevel level, Town town, BuildingInstance hall,
                                              LiveBody body, long now, McSettleSession session) {
        var box = new BlockPos(hall.siteChestX, hall.siteChestY, hall.siteChestZ);
        if (!TownStorage.foundationDepot(level, hall)
                || McBuildModule.playerLocked(level, box.getX(), box.getY(), box.getZ())) return false;
        var stock = List.of(TownStorage.siteContainer(level, hall));
        if (TownStorage.count(stock, BakeryProduction.BREAD) == 0) {
            // Entity water contact and the other diners' paths are not ready on
            // the first tick after a reload. Do not abandon a half-filled trip.
            if (body.citizen.tickCount < FOOD_RETRY_TICKS && "civitas:hauler".equals(body.job())
                    && body.count(FoundingKelp.ITEM) == 1
                    && FoundingKelp.held(LiveGrove.plotData(body), hall.id.toString(), 1) == 1
                    && level.getFluidState(body.citizen.blockPosition()).is(net.minecraft.tags.FluidTags.WATER)) {
                body.activity("在浅水核对口粮");
                body.seekingMeal = true;
                return true;
            }
            if (body.leaveHearth != null && now < body.leaveHearthUntil
                    && body.citizen.blockPosition().distSqr(body.leaveHearth) <= 9) {
                var away = body.reachableApproach(box);
                if (away != null && away.distSqr(body.leaveHearth) > 9) {
                    body.moveToStand(away);
                    body.activity("让出营火旁的取餐位置");
                    body.seekingMeal = true;
                    return true;
                }
            }
            int need = FoundingRations.portions(town.citizens.get(body.citizen.getUUID()), body.citizen.hunger());
            if (need > 0 && body.roomFor("minecraft:dried_kelp") > 0 && !body.inWater()
                    && body.count(FoundingKelp.ITEM) == 0
                    && body.campfire.recover(level, hall, body.citizen, LiveGrove.plotData(body), now,
                    id -> town.aliveCitizens().stream().map(r -> BODIES.getOrDefault(level, Map.of()).get(r.entityId))
                            .anyMatch(other -> other != null && other != body && other.seekingMeal
                                    && other.campfire.walkingTo(id, now)), body::moveToStand)) {
                body.seekingMeal = true;
                return true;
            }
            int relief = reliefMeal(level, town, hall, body, now);
            if (relief > 0) need = relief;
            if (gatherCampfireMeal(level, town, hall, body, need, relief, now)
                    || body.campfire.tend(level, hall, body.citizen, body, session, LiveGrove.plotData(body),
                    need, now, body::moveToStand, (fire, placed) -> campfireDiner(level, town, body, fire, placed, now))) {
                body.seekingMeal = true;
                return true;
            }
            FoundingRations.request(level, town, hall);
            return body.waitForFood(town, "等待市政厅工地箱口粮");
        }
        var citizen = body.citizen;
        if (!CitizenBlocks.inReach(citizen, box)) {
            if (!containerExposed(body, box) || !body.canReachWorkCached(box, now, REACH_CACHE_TICKS))
                return body.waitForFood(town, "等待可达的口粮箱");
            body.seekingMeal = true;
            body.approachWarehouse(box, now);
            citizen.setActivity("去市政厅工地箱用餐");
            return true;
        }
        // Consume one real, unreserved serving at the chest. No backpack slot,
        // warehouse relief, delivery cargo or treasury transaction is involved.
        var bread = TownStorage.extract(stock, BakeryProduction.BREAD, 1);
        if (bread.isEmpty()) return false;
        int before = citizen.hunger();
        citizen.setHunger(Math.min(100, before + FOOD_RESTORE));
        citizen.setActivity("在市政厅工地箱吃面包");
        syncFoodRecord(town, citizen);
        int remaining = TownStorage.count(stock, BakeryProduction.BREAD);
        Civitas.LOGGER.info("Founding ration worker={} hall={} hunger={}->{} remaining={}", body.id(),
                hall.id, before, citizen.hunger(), remaining);
        FoundingRations.afterMeal(level, town, hall, remaining);
        return true;
    }

    private static void syncFoodRecord(Town town, CitizenEntity citizen) {
        CitizenRecord record = town.citizens.get(citizen.getUUID());
        if (record != null) {
            record.hunger = citizen.hunger();
            record.activity = citizen.activity();
        }
    }

    /**
     * Real bakery-to-market delivery for the existing hauler profession. The
     * output chest is the only source and an operational market container is
     * the only destination. A carrying hauler is kept out of every other work
     * list so a navigation target or activity cannot make the loaf disappear.
     */
    private static Set<String> tickBakeryLogistics(ServerLevel level, Town town, List<NewTownBrain.Body> people,
                                                   Set<String> foodBusy, long now) {
        if (level == null || town == null || people == null || people.isEmpty()
                || town.dimension == null || !town.dimension.equals(level.dimension())) {
            return Set.of();
        }
        List<LiveBody> haulers = new ArrayList<>();
        for (NewTownBrain.Body raw : people) {
            if (raw instanceof LiveBody body && "civitas:hauler".equals(body.job())
                    && !foodBusy.contains(body.id())) {
                haulers.add(body);
            }
        }
        if (haulers.isEmpty()) {
            return Set.of();
        }
        // A hauler already carrying bread must finish that delivery before any
        // new pickup. Otherwise use one hauler, leaving other haulers available
        // for normal town logistics.
        LiveBody carrier = null;
        for (LiveBody body : haulers) {
            if (body.count(BakeryProduction.BREAD) > 0) {
                carrier = body;
                break;
            }
        }
        Set<String> busy = new HashSet<>();
        if (carrier != null) {
            busy.add(carrier.id());
            deliverBakeryBread(level, town, carrier, now);
            return busy;
        }
        BuildingInstance bakery = town.firstCompletedKind("bakery");
        if (bakery == null || !BakeryProduction.isEnabled(level, bakery)) {
            return busy;
        }
        Container output = TownStorage.containerAt(level, BakeryProduction.outputPos(bakery));
        if (output == null || TownStorage.count(List.of(output), BakeryProduction.BREAD) <= 0) {
            return busy;
        }
        BuildingInstance market = operationalMarket(town);
        if (market == null) {
            return busy;
        }
        List<Container> marketContainers = TownStorage.marketContainers(level, town);
        BlockPos marketPos = firstBreadTarget(marketContainers, null);
        if (marketPos == null) {
            return busy;
        }
        LiveBody hauler = haulers.getFirst();
        busy.add(hauler.id());
        BlockPos sourcePos = BakeryProduction.outputPos(bakery);
        if (!CitizenBlocks.inReach(hauler.citizen, sourcePos)) {
            if (hauler.bakerySourcePos == null || !hauler.bakerySourcePos.equals(sourcePos)) {
                hauler.bakerySourcePos = sourcePos;
                hauler.bakerySourceStallSince = now;
                hauler.bakerySourceRetries = 0;
            }
            boolean exposed = containerExposed(hauler, sourcePos);
            boolean reachable = exposed && hauler.canReachWorkCached(sourcePos, now, REACH_CACHE_TICKS);
            if (!reachable) {
                if (now % 40L == 0L) {
                    Civitas.LOGGER.info("BAKERY wait source exposed={} reachable={} hauler={} feet={} work={} retries={}",
                            exposed, reachable, hauler.id(), hauler.feet(), sourcePos, hauler.bakerySourceRetries);
                }
                if (now - hauler.bakerySourceStallSince >= BAKERY_APPROACH_STALL_TICKS) {
                    hauler.bakerySourceStallSince = now;
                    hauler.bakerySourceRetries++;
                    hauler.bakeryPickupBox = null;
                    hauler.bakeryPickupStand = null;
                    hauler.bakeryPickupRetry = 0L;
                    hauler.forgetReach(sourcePos);
                }
                hauler.activity("等待可达的面包房成品箱");
                return busy;
            }
            approachBakeryContainer(hauler, sourcePos, now);
            hauler.activity("去面包房取面包");
            return busy;
        }
        Container source = TownStorage.containerAt(level, sourcePos);
        if (source == null) {
            hauler.activity("等待面包房成品箱");
            return busy;
        }
        List<ItemStack> sourceBefore = snapshotContainers(List.of(source));
        List<ItemStack> bagBefore = snapshotContainers(List.of(hauler.citizen.inventory()));
        ItemStack bread = TownStorage.extract(List.of(source), BakeryProduction.BREAD, 1);
        boolean picked = bread.getCount() == 1
                && TownStorage.insertUnreserved(List.of(hauler.citizen.inventory()), bread) == 0;
        if (!picked) {
            restoreContainers(List.of(source), sourceBefore);
            restoreContainers(List.of(hauler.citizen.inventory()), bagBefore);
            hauler.activity("面包房成品箱取货失败");
            return busy;
        }
        hauler.activity("把面包运到市场");
        return busy;
    }

    private static void deliverBakeryBread(ServerLevel level, Town town, LiveBody hauler, long now) {
        if (hauler == null || hauler.count(BakeryProduction.BREAD) <= 0) {
            return;
        }
        BuildingInstance market = operationalMarket(town);
        if (market == null) {
            hauler.activity("面包等待运营市场");
            return;
        }
        List<Container> marketContainers = TownStorage.marketContainers(level, town);
        BlockPos targetPos = firstBreadTarget(marketContainers, null);
        if (targetPos == null) {
            hauler.activity("面包等待市场空位");
            return;
        }
        if (!CitizenBlocks.inReach(hauler.citizen, targetPos)) {
            boolean exposed = containerExposed(hauler, targetPos);
            boolean reachable = exposed && hauler.canReachWorkCached(targetPos, now, REACH_CACHE_TICKS);
            if (!reachable) {
                hauler.activity("等待可达的市场面包箱");
                return;
            }
            approachBakeryContainer(hauler, targetPos, now);
            hauler.activity("把面包运到市场");
            return;
        }
        List<ItemStack> marketBefore = snapshotContainers(marketContainers);
        List<ItemStack> bagBefore = snapshotContainers(List.of(hauler.citizen.inventory()));
        ItemStack bread = TownStorage.extract(List.of(hauler.citizen.inventory()), BakeryProduction.BREAD, 1);
        boolean delivered = bread.getCount() == 1
                && TownStorage.insertUnreserved(marketContainers, bread) == 0;
        if (!delivered) {
            restoreContainers(marketContainers, marketBefore);
            restoreContainers(List.of(hauler.citizen.inventory()), bagBefore);
            hauler.activity("市场面包交付失败");
            return;
        }
        TownManager.markDirty(level);
        hauler.activity("面包送入市场");
        Civitas.LOGGER.info("BAKERY deliver hauler={} target={} marketBread={}",
                hauler.id(), targetPos.toShortString(), TownStorage.count(marketContainers, BakeryProduction.BREAD));
    }

    /**
     * Run real hauler deliveries for player-visible online market orders.
     * The courier only moves through the same LiveBody navigation and
     * container reach checks as other NEW jobs; goods and payment stay in the
     * market's real containers until the order machine commits a transition.
     */
    private static Set<String> tickMarketDeliveries(ServerLevel level, Town town,
                                                     List<NewTownBrain.Body> people,
                                                     Set<String> unavailable, long now) {
        Set<String> busy = new HashSet<>();
        if (level == null || town == null || town.marketOrders.isEmpty()
                || !town.dimension.equals(level.dimension())) {
            return busy;
        }
        List<LiveBody> allHaulers = new ArrayList<>();
        Map<UUID, LiveBody> byId = new HashMap<>();
        for (NewTownBrain.Body raw : people) {
            if (raw instanceof LiveBody body && "civitas:hauler".equals(body.job())) {
                allHaulers.add(body);
                byId.put(body.citizen.getUUID(), body);
            }
        }
        allHaulers.sort(Comparator.comparing(LiveBody::id));
        for (MarketOrder order : new ArrayList<>(town.marketOrders)) {
            if (order == null || order.status == MarketOrder.Status.DELIVERED
                    || order.status == MarketOrder.Status.CANCELLED) {
                continue;
            }
            if (order.status == MarketOrder.Status.RETURNED
                    || order.status == MarketOrder.Status.REFUND_PENDING) {
                ServerPlayer buyer = level.getServer().getPlayerList().getPlayer(order.buyer);
                if (buyer == null) {
                    MarketDelivery.markRefundPending(level, town, order, "等待收货人上线领取退款");
                    continue;
                }
                if (buyer.serverLevel() != level) {
                    MarketDelivery.markRefundPending(level, town, order, "等待收货人进入本维度领取退款");
                    continue;
                }
                if (MarketDelivery.refundReturned(buyer, town, order)) {
                    Civitas.LOGGER.info("R73 delivery refunded id={} buyer={}", order.id, order.buyer);
                }
                continue;
            }
            LiveBody courier = order.courier == null ? null : byId.get(order.courier);
            if (courier == null && order.status == MarketOrder.Status.QUEUED) {
                for (LiveBody candidate : allHaulers) {
                    if (unavailable.contains(candidate.id()) || busy.contains(candidate.id())
                            || !candidate.citizen.isAlive() || !candidate.citizen.inventory().isEmpty()) {
                        continue;
                    }
                    courier = candidate;
                    break;
                }
                if (courier == null) {
                    MarketDelivery.noteWait(level, town, order, "等待空闲搬运工");
                    continue;
                }
                order.courier = courier.citizen.getUUID();
                order.status = MarketOrder.Status.ASSIGNED;
                order.reason = "搬运工前往市场取货";
                TownManager.markDirty(level);
                Civitas.LOGGER.info("R73 delivery assigned id={} courier={} pos={}",
                        order.id, courier.id(), courier.feet());
            } else if (courier == null) {
                MarketDelivery.noteWait(level, town, order, "搬运工所在区块未加载，等待原搬运工上线");
                continue;
            }
            if (courier == null || unavailable.contains(courier.id()) || !busy.add(courier.id())) {
                continue;
            }
            switch (order.status) {
                case ASSIGNED -> tickAssignedDelivery(level, town, order, courier, now);
                case CARRYING -> tickCarryingDelivery(level, town, order, courier, now);
                case RETURNING -> tickReturningDelivery(level, town, order, courier, now);
                default -> {
                }
            }
        }
        return busy;
    }

    private static void tickAssignedDelivery(ServerLevel level, Town town, MarketOrder order,
                                             LiveBody courier, long now) {
        if (town.marketPending != null) {
            MarketDelivery.noteWait(level, town, order, "等待市场交易核对");
            courier.activity("等待市场核对");
            return;
        }
        if (TownStorage.marketContainers(level, town).isEmpty()) {
            MarketDelivery.noteWait(level, town, order, "市场区块未加载，等待取货");
            courier.activity("等待市场容器加载");
            return;
        }
        BlockPos goodsPos = MarketDelivery.reservedGoodsPos(level, town, order);
        if (goodsPos == null) {
            MarketDelivery.noteWait(level, town, order, "订单货物等待核对");
            courier.activity("等待订单货物核对");
            return;
        }
        if (!CitizenBlocks.inReach(courier.citizen, goodsPos)) {
            approachBakeryContainer(courier, goodsPos, now);
            courier.activity("去市场取配送订单");
            return;
        }
        if (MarketDelivery.pickup(level, town, order, courier.citizen)) {
            courier.activity("配送订单：" + MarketDelivery.itemName(order.itemId));
        } else {
            courier.activity(order.reason == null || order.reason.isBlank()
                    ? "订单取货失败，等待重试" : order.reason);
        }
    }

    private static void tickCarryingDelivery(ServerLevel level, Town town, MarketOrder order,
                                             LiveBody courier, long now) {
        if (courier.count(order.itemId) < order.count) {
            MarketDelivery.noteWait(level, town, order, "搬运工携货证据缺失，等待核对");
            courier.activity("等待订单携货核对");
            return;
        }
        BlockPos destination = order.destination;
        BuildingInstance market = town.market();
        if (market != null && market.contains(courier.feet()) && !market.contains(destination)) {
            // Pickup happens beside a real market container, often inside the
            // fenced plot. Leave through the same legal two-cell entrance as
            // other NEW jobs before asking vanilla navigation for the open
            // destination; a direct target on the far side wedges at the fence.
            courier.activity("携订单货物经市场院门出发");
            courier.routeThroughGate(market, false);
            return;
        }
        if (courier.feet().distSqr(destination) > 36.0D || !courier.citizen.onGround()) {
            courier.moveTo(destination.getX(), destination.getY(), destination.getZ());
            courier.activity("配送订单：" + MarketDelivery.itemName(order.itemId));
            return;
        }
        ServerPlayer buyer = level.getServer().getPlayerList().getPlayer(order.buyer);
        if (buyer == null) {
            MarketDelivery.noteWait(level, town, order, "等待收货人上线");
            courier.activity("在收货点等待收货人上线");
            return;
        }
        if (buyer.serverLevel() != level) {
            MarketDelivery.noteWait(level, town, order, "等待收货人进入本维度");
            courier.activity("在收货点等待收货人进入本维度");
            return;
        }
        if (buyer.blockPosition().distSqr(destination) > 64.0D) {
            MarketDelivery.noteWait(level, town, order, "等待收货人抵达收货点（8 格内）");
            courier.activity("在收货点等待签收");
            return;
        }
        if (MarketDelivery.deliver(level, town, order, buyer, courier.citizen)) {
            courier.activity("配送完成：" + MarketDelivery.itemName(order.itemId));
        } else {
            courier.activity(order.reason == null || order.reason.isBlank()
                    ? "等待订单结算" : order.reason);
        }
    }

    private static void tickReturningDelivery(ServerLevel level, Town town, MarketOrder order,
                                              LiveBody courier, long now) {
        if (TownStorage.marketContainers(level, town).isEmpty()) {
            MarketDelivery.noteWait(level, town, order, "市场区块未加载，等待退回");
            courier.activity("等待市场容器加载");
            return;
        }
        BlockPos target = MarketDelivery.returnDepositPos(level, town, order);
        if (target == null) {
            MarketDelivery.noteWait(level, town, order, "市场没有空位接受退回商品");
            courier.activity("等待市场空位");
            return;
        }
        if (!CitizenBlocks.inReach(courier.citizen, target)) {
            approachBakeryContainer(courier, target, now);
            courier.activity("退回配送货物");
            return;
        }
        if (MarketDelivery.depositReturn(level, town, order, courier.citizen)) {
            courier.activity("订单货物已退回");
        } else {
            courier.activity(order.reason == null || order.reason.isBlank()
                    ? "等待订单退回" : order.reason);
        }
    }

    private static final long BAKERY_APPROACH_STALL_TICKS = 80L;

    /**
     * Bakery and market containers are both in buildings with doors. Reuse the
     * real reachable-stand search but keep a small per-container retry state so
     * a stale reach cache or a door-side failed stand cannot pin the hauler
     * forever. This never moves a citizen directly and never opens/creates a
     * path: every retry still goes through the existing navigation control.
     */
    private static void approachBakeryContainer(LiveBody hauler, BlockPos work, long now) {
        if (hauler == null || work == null) {
            return;
        }
        if (!work.equals(hauler.bakeryPickupBox) || now >= hauler.bakeryPickupRetry) {
            if (!hauler.citizen.onGround() && !hauler.citizen.isInWater() && !hauler.citizen.isInLava()) {
                return;
            }
            boolean sameBox = work.equals(hauler.bakeryPickupBox);
            BlockPos failed = sameBox && hauler.citizen.getNavigation().isDone()
                    && hauler.bakeryPickupStand != null
                    && hauler.bakeryPickupStand.distSqr(hauler.feet()) <= 2.0D
                    ? hauler.bakeryPickupStand : null;
            BlockPos currentStand = sameBox ? hauler.bakeryPickupStand : null;
            hauler.bakeryPickupBox = work.immutable();
            BlockPos next = hauler.reachableApproach(work, failed);
            if (next == null && currentStand != null && !currentStand.equals(failed)) {
                next = hauler.reachableApproach(work, currentStand);
            }
            hauler.bakeryPickupStand = next;
            if (hauler.bakeryPickupStand == null && failed != null) {
                hauler.bakeryPickupStand = hauler.reachableApproach(work, null);
            }
            hauler.bakeryPickupRetry = now + REACH_CACHE_TICKS;
        }
        if (hauler.bakeryPickupStand != null) {
            hauler.moveToStand(hauler.bakeryPickupStand);
        }
    }

    private static BuildingInstance operationalMarket(Town town) {
        BuildingInstance market = town == null ? null : town.market();
        return market != null && market.isOperational()
                && market.status != BuildingStatus.ABANDONED
                && market.status != BuildingStatus.DESTROYED ? market : null;
    }

    private static BlockPos firstBreadTarget(List<Container> containers, BlockPos preferred) {
        ItemStack one = new ItemStack(Items.BREAD);
        BlockPos best = null;
        double bestDistance = Double.MAX_VALUE;
        for (Container container : containers) {
            if (!(container instanceof BlockEntity block) || !TownStorage.fitsUnreserved(container, one)) {
                continue;
            }
            BlockPos pos = block.getBlockPos().immutable();
            if (preferred != null && pos.equals(preferred)) {
                return pos;
            }
            double distance = preferred == null ? 0.0D : pos.distSqr(preferred);
            if (best == null || distance < bestDistance) {
                best = pos;
                bestDistance = distance;
            }
        }
        return best;
    }

    private static List<ItemStack> snapshotContainers(List<Container> containers) {
        List<ItemStack> result = new ArrayList<>();
        for (Container container : containers) {
            for (int i = 0; i < container.getContainerSize(); i++) {
                result.add(container.getItem(i).copy());
            }
        }
        return result;
    }

    private static void restoreContainers(List<Container> containers, List<ItemStack> snapshot) {
        int index = 0;
        for (Container container : containers) {
            for (int i = 0; i < container.getContainerSize() && index < snapshot.size(); i++) {
                container.setItem(i, snapshot.get(index++).copy());
            }
            container.setChanged();
        }
    }

    private static void assignFarmWork(ServerLevel level, Town town, List<NewTownBrain.Body> crew,
                                       McSettleSession session, boolean idleSites) {
        if (crew.isEmpty()) return;
        var farms = town.buildings.values().stream().filter(b -> b.isOperational()
                && BuildingType.isKind(b.typeId, "farm")).toList();
        // A stocked warehouse can supply a bakery while a farm is offline.
        var bakery = town.firstCompletedKind("bakery");
        if (farms.isEmpty() && bakery == null) return;
        long now = level.getGameTime();
        int index = 0;
        boolean hauling = false;
        for (var it = crew.iterator(); it.hasNext();) {
            if (!(it.next() instanceof LiveBody body)) continue;
            boolean farmer = "civitas:farmer".equals(body.job());
            if (farmer) {
                if (farms.isEmpty() || index >= town.jobSlots("civitas:farmer")) continue;
            } else {
                if (!"civitas:hauler".equals(body.job())) continue;
                var board = logisticsBoard(level, town.id, false);
                if (board != null && board.route(body.id()) != null) continue;
                if (body.count(WHEAT) == 0 && hauling) continue;
                if (!idleSites && body.count(WHEAT) == 0 && !body.farmTrip
                        && (bakery == null || !body.citizen.inventory().isEmpty() || now < body.nextFarmTick)) continue;
            }
            if (farmer || body.count(WHEAT) > 0 || body.farmTrip) it.remove();
            if (now < body.nextFarmTick) {
                if (farmer) index++;
                else hauling |= body.farmTrip;
                continue;
            }
            body.nextFarmTick = now + 10;
            if (farmer) {
                tendWheat(level, town, farms.get(index++ % farms.size()), body, session, now);
            } else if (body.count(WHEAT) > 0) {
                hauling = true;
                body.farmTrip = false;
                var yard = farms.stream().filter(f -> f.contains(body.feet())
                        || SitePlots.isEntrance(f, body.x(), body.z())).findFirst().orElse(null);
                var boxes = TownStorage.warehouseContainers(level, town);
                if (yard != null && findWarehouseReturnTarget(body, boxes, WHEAT, now) == null) {
                    body.activity("经农场大门送粮");
                    body.routeThroughGate(yard, false);
                } else storeFarmItem(level, body, session, boxes, WHEAT, now);
            } else {
                boolean assigned = body.farmTrip;
                body.farmTrip = false;
                // During a shortage dispatch one unclaimed carrier to the oven before
                // draining every farm barrel. Never interrupt an existing site route.
                boolean urgent = bakery != null && bakeryDemand(level, town, bakery) > 0
                        && !com.civitas.town.CitizenMigration.foodAvailable(
                                TownManager.foodCount(level, town), town.citizenCount());
                if (!BakeryProduction.allowGrainRun(idleSites, urgent, body.citizen.inventory().isEmpty())) continue;
                if (urgent && collectBakeryWheat(level, town, body, session, now)) {
                    if (!assigned) it.remove();
                    hauling = body.farmTrip = true;
                    continue;
                }
                for (var farm : farms) {
                    var boxes = farmBoxes(level, farm);
                    var source = findWarehouseSource(body, boxes, WHEAT);
                    if (source == null) continue;
                    if (!assigned) it.remove();
                    hauling = body.farmTrip = true;
                    if (!farm.contains(body.feet()) && !CitizenBlocks.inReach(body.citizen, source.pos())
                            && !body.canReachWorkCached(source.pos(), now, 40L)) {
                        body.activity("经农场大门取粮");
                        body.routeThroughGate(farm, true);
                        break;
                    }
                    fetchCrop(level, body, session, source, WHEAT, 64);
                    break;
                }
                if (!urgent && !body.farmTrip && collectBakeryWheat(level, town, body, session, now)) {
                    if (!assigned) it.remove();
                    hauling = body.farmTrip = true;
                }
            }
        }
    }

    // Only a warehouse pickup earmarks wheat for the bakery. Fresh harvest
    // must reach storage first. The actual cargo always stays in the NPC bag.
    private static final String BAKERY_TRIP = "civitas_bakery_wheat";
    private static final String BAKERY_RETURN = "civitas_bakery_return";

    // Resolve claimed wheat before taking a loaf or accepting another haul.
    // Once a batch is cancelled, a new baking cycle cannot reclaim it in transit.
    private static Set<String> tickBakeryWheat(ServerLevel level, Town town, List<NewTownBrain.Body> people,
                                              McSettleSession session, Set<String> foodBusy, long now) {
        var busy = new HashSet<String>();
        for (var raw : people) {
            if (!(raw instanceof LiveBody body) || !"civitas:hauler".equals(body.job())) continue;
            var route = bakeryTrip(body.citizen);
            if (!route.hasUUID(BAKERY_TRIP)) continue;
            if (body.count(WHEAT) == 0) {
                clearWheatTrip(route);
                continue;
            }
            busy.add(body.id());
            var bakery = town.buildings.get(route.getUUID(BAKERY_TRIP));
            if (!route.getBoolean(BAKERY_RETURN) && bakeryDemand(level, town, bakery) == 0)
                route.putBoolean(BAKERY_RETURN, true);
            if (now < body.nextFarmTick || foodBusy.contains(body.id())) continue;
            body.nextFarmTick = now + 10;
            body.farmTrip = false;
            if (route.getBoolean(BAKERY_RETURN)) {
                storeFarmItem(level, body, session, TownStorage.warehouseContainers(level, town), WHEAT, now);
                if (body.count(WHEAT) == 0) {
                    clearWheatTrip(route);
                    body.activity("烘焙余麦已退回仓库");
                } else if ("交存收成".equals(body.citizen.activity())) body.activity("退回烘焙余麦");
            } else {
                supplyBakeryWheat(level, town, body, session, now);
            }
        }
        return busy;
    }

    private static void clearWheatTrip(net.minecraft.nbt.CompoundTag route) {
        route.remove(BAKERY_TRIP);
        route.remove(BAKERY_RETURN);
    }

    private static net.minecraft.nbt.CompoundTag bakeryTrip(CitizenEntity citizen) {
        return ((net.neoforged.neoforge.common.extensions.IEntityExtension)
                (net.minecraft.world.entity.Entity) citizen).getPersistentData();
    }

    private static int bakeryDemand(ServerLevel level, Town town, BuildingInstance bakery) {
        if (bakery == null || !BakeryProduction.isEnabled(level, bakery) || operationalMarket(town) == null
                || town.marketPending != null) return 0;
        Container input = TownStorage.containerAt(level, BakeryProduction.inputPos(bakery));
        Container output = TownStorage.containerAt(level, BakeryProduction.outputPos(bakery));
        if (input == null || output == null || TownStorage.count(List.of(output), BakeryProduction.BREAD) != 0
                || !TownStorage.fitsUnreserved(output, new ItemStack(Items.BREAD))) return 0;
        int missing = BakeryProduction.WHEAT_PER_BREAD - TownStorage.count(List.of(input), WHEAT);
        if (missing <= 0 || !TownStorage.fitsUnreserved(input, new ItemStack(Items.WHEAT, missing))) return 0;
        var market = TownStorage.marketContainers(level, town);
        if (TownStorage.count(market, BakeryProduction.BREAD) >= CivitasData.rules().marketTargetStock()
                || firstBreadTarget(market, null) == null) return 0;
        return missing;
    }

    private static boolean collectBakeryWheat(ServerLevel level, Town town, LiveBody body,
                                               McSettleSession session, long now) {
        var bakery = town.firstCompletedKind("bakery");
        int needed = bakeryDemand(level, town, bakery);
        if (needed == 0 || body.roomFor(WHEAT) < needed) return false;
        for (var resident : town.aliveCitizens()) {
            if (!(level.getEntity(resident.entityId) instanceof CitizenEntity other)
                    || !other.isAlive() || other == body.citizen || !"civitas:hauler".equals(other.jobId())
                    || other.countItem(WHEAT) == 0) continue;
            var claimed = bakeryTrip(other);
            if (claimed.hasUUID(BAKERY_TRIP) && bakery.id.equals(claimed.getUUID(BAKERY_TRIP))) return false;
        }
        var boxes = TownStorage.warehouseContainers(level, town);
        if (TownStorage.count(boxes, WHEAT) < needed) return false;
        var source = findReachableWarehouseSource(body, boxes, WHEAT, now);
        if (source == null) return false;
        if (!approachFarm(body, source.pos(), "去仓库领烘焙用小麦")) return true;
        int moved = pickUpSupply(level, source, body, session, WHEAT, needed);
        if (moved <= 0) return false;
        bakeryTrip(body.citizen).putUUID(BAKERY_TRIP, bakery.id);
        body.activity("领取烘焙用小麦");
        Civitas.LOGGER.info("BAKERY wheat pickup hauler={} count={} warehouse={}", body.id(), moved, source.pos());
        return true;
    }

    private static void supplyBakeryWheat(ServerLevel level, Town town, LiveBody body,
                                             McSettleSession session, long now) {
        var route = bakeryTrip(body.citizen);
        var bakery = town.buildings.get(route.getUUID(BAKERY_TRIP));
        int count = Math.min(body.count(WHEAT), bakeryDemand(level, town, bakery));
        if (count <= 0) {
            route.putBoolean(BAKERY_RETURN, true);
            return;
        }
        var pos = BakeryProduction.inputPos(bakery);
        if (!CitizenBlocks.inReach(body.citizen, pos)) {
            approachBakeryContainer(body, pos, now);
            body.activity("送小麦到烘焙坊");
            return;
        }
        var target = TownStorage.containerAt(level, pos);
        if (target == null || !NewTownBrain.settleTake(session, body, WHEAT, count, "bakery-input-" + body.id()))
            return;
        var stack = body.citizen.removeItem(WHEAT, count);
        int left = TownStorage.insertUnreserved(List.of(target), stack);
        if (left > 0) body.citizen.addItem(stack.copyWithCount(left));
        int moved = stack.getCount() - left;
        if (moved < count)
            NewTownBrain.settleGive(session, body, WHEAT, count - moved, "bakery-refund-" + body.id());
        if (body.count(WHEAT) == 0) clearWheatTrip(route);
        else route.putBoolean(BAKERY_RETURN, true);
        if (moved > 0) {
            TownManager.markDirty(level);
            body.activity("小麦送入烘焙坊");
            Civitas.LOGGER.info("BAKERY wheat deliver hauler={} count={} input={}", body.id(), moved, pos);
        }
    }

    private static List<Container> farmBoxes(ServerLevel level, BuildingInstance farm) {
        List<Container> boxes = new ArrayList<>();
        for (var step : farm.type().buildSteps(farm.level)) {
            // The yard barrel serves both sides. Shed chests can be reached
            // from inside while the hauler outside has no path to them.
            if (!step.state().is(Blocks.BARREL)) continue;
            BlockPos pos = TownStructures.worldPos(farm, step.x(), step.y(), step.z());
            if (level.isLoaded(pos) && level.getBlockState(pos).is(step.state().getBlock())
                    && level.getBlockEntity(pos) instanceof Container box) boxes.add(box);
        }
        return boxes;
    }

    private static boolean approachFarm(LiveBody body, BlockPos pos, String activity) {
        body.activity(activity);
        if (CitizenBlocks.inReach(body.citizen, pos)) return true;
        if (body.level.getBlockEntity(pos) instanceof Container)
            body.approachWarehouse(pos, body.level.getGameTime());
        else body.moveTo(pos.getX(), pos.getY(), pos.getZ());
        return false;
    }

    private static void fetchCrop(ServerLevel level, LiveBody body, McSettleSession session,
                                  SupplySource source, String item, int count) {
        if (source == null) {
            body.activity(HOE.equals(item) ? "等待仓库木锄" : "等待仓库小麦种子");
            return;
        }
        if (approachFarm(body, source.pos(), HOE.equals(item) ? "领取木锄" : SEEDS.equals(item) ? "领取种子" : "取农场小麦")) {
            pickUpSupply(level, source, body, session, item, Math.min(count, body.roomFor(item)));
        }
    }

    private static void storeFarmItem(ServerLevel level, LiveBody body, McSettleSession session,
                                  List<Container> boxes, String item, long now) {
        boolean returning = !WHEAT.equals(item) && !SEEDS.equals(item);
        var target = findWarehouseReturnTarget(body, boxes, item, now);
        if (target == null) {
            body.activity(returning ? "等待仓库空位归还木料" : "等待可达的粮箱空位");
            return;
        }
        if (!approachFarm(body, target.pos(), returning ? "归还制锄余料" : "交存收成")) return;
        int amount = SEEDS.equals(item) ? body.count(item) - 16 : body.count(item);
        if (!NewTownBrain.settleTake(session, body, item, amount, "crop-" + body.id())) return;
        ItemStack stack = body.citizen.removeItem(item, amount);
        int left = returning ? TownStorage.insertUnreserved(List.of(target.container()), stack)
                : TownStorage.insert(List.of(target.container()), stack);
        if (left > 0) body.citizen.addItem(stack.copyWithCount(left));
        int refund = amount - stack.getCount() + left;
        if (refund > 0) NewTownBrain.settleGive(session, body, item, refund, "crop-refund-" + body.id());
        if (amount > refund && returning)
            Civitas.LOGGER.info("Farm returned unused hoe material {} count={} box={}", item, amount - refund, target.pos());
        if (amount > refund && WHEAT.equals(item))
            Civitas.LOGGER.debug("Wheat deposit worker={} job={} count={} box={}", body.id(), body.job(), amount - refund, target.pos());
    }

    private static void tendWheat(ServerLevel level, Town town, BuildingInstance farm, LiveBody body,
                                  McSettleSession session, long now) {
        // Keep a bounded harvest batch, leaving room for the next crop's seed drops.
        if (body.count(WHEAT) >= 16 || (body.count(WHEAT) > 0 && body.count(SEEDS) > 32)) {
            storeFarmItem(level, body, session, farmBoxes(level, farm), WHEAT, now);
            return;
        }
        if (body.count(SEEDS) > 32) {
            storeFarmItem(level, body, session, farmBoxes(level, farm), SEEDS, now);
            return;
        }
        BlockPos ripe = null, bare = null;
        var crop = (net.minecraft.world.level.block.CropBlock) Blocks.WHEAT;
        for (var step : farm.type().buildSteps(farm.level)) {
            if (!step.state().is(Blocks.WHEAT)) continue;
            var pos = TownStructures.worldPos(farm, step.x(), step.y(), step.z());
            if (!level.isLoaded(pos) || !farm.contains(pos)
                    || town.buildings.values().stream().anyMatch(b -> b != farm && b.contains(pos))) continue;
            var state = level.getBlockState(pos);
            var soil = level.getBlockState(pos.below());
            if (state.is(crop) && crop.isMaxAge(state) && soil.is(Blocks.FARMLAND)) {
                if (ripe == null || pos.distSqr(body.feet()) < ripe.distSqr(body.feet())) ripe = pos;
            } else if (state.isAir() && (soil.is(Blocks.FARMLAND) || soil.is(Blocks.DIRT) || soil.is(Blocks.GRASS_BLOCK))) {
                if (bare == null || pos.distSqr(body.feet()) < bare.distSqr(body.feet())) bare = pos;
            }
        }
        if (ripe != null) {
            if (!approachField(body, farm, ripe, "收割成熟小麦")) return;
            var drops = Block.getDrops(level.getBlockState(ripe), level, ripe, null, body.citizen, ItemStack.EMPTY);
            var preview = new net.minecraft.world.SimpleContainer(body.citizen.inventory().getContainerSize());
            for (int i = 0; i < preview.getContainerSize(); i++)
                preview.setItem(i, body.citizen.inventory().getItem(i).copy());
            for (var stack : drops) if (!preview.addItem(stack.copy()).isEmpty()) return;
            if (!level.removeBlock(ripe, false)) return;
            for (var stack : drops) body.citizen.addItem(stack);
            if (body.count(SEEDS) > 0) sow(level, body, session, ripe);
            return;
        }
        if (body.count(WHEAT) > 0) {
            storeFarmItem(level, body, session, farmBoxes(level, farm), WHEAT, now);
            return;
        }
        if (bare == null) {
            // Another farmer may have finished tilling while this worker
            // carried a hoe recipe. Return unused planks through a real chest,
            // including on reload, or they suppress the next shop request.
            for (var entry : farmPlanks(List.of(body.citizen.inventory())).entrySet()) {
                String item = entry.getKey();
                if (body.count(item) != entry.getValue()) continue;
                var boxes = TownStorage.warehouseContainers(level, town);
                if (boxes.isEmpty()) break;
                storeFarmItem(level, body, session, boxes, item, now);
                return;
            }
            body.activity("等待小麦成熟");
            return;
        }
        boolean till = !level.getBlockState(bare.below()).is(Blocks.FARMLAND);
        String missing = till && body.count(HOE) == 0 ? HOE : body.count(SEEDS) == 0 ? SEEDS : null;
        if (missing != null) {
            var warehouse = TownStorage.warehouseContainers(level, town);
            var source = findReachableWarehouseSource(body, warehouse, missing, now);
            if (source == null) source = findWarehouseSource(body, warehouse, missing);
            if (source == null && HOE.equals(missing) && craftFarmHoe(level, town, farm, body, session, now)) {
                return;
            }
            if (source == null) {
                TownManager.notifyMayorMaterialShortage(level, town, farm, missing, HOE.equals(missing) ? 1 : 8);
            }
            fetchCrop(level, body, session, source, missing, HOE.equals(missing) ? 1 : 8);
            return;
        }
        if (!approachField(body, farm, bare.below(), till ? "耕地" : "播种小麦")) return;
        if (!till) {
            sow(level, body, session, bare);
            return;
        }
        var hoe = body.citizen.removeItem(HOE, 1);
        if (hoe.isEmpty()) return;
        if (level.setBlockAndUpdate(bare.below(), Blocks.FARMLAND.defaultBlockState())) {
            hoe.hurtAndBreak(1, level, null, ignored -> {});
        }
        if (!hoe.isEmpty()) body.citizen.addItem(hoe);
    }

    private static boolean approachField(LiveBody body, BuildingInstance farm, BlockPos work, String activity) {
        body.activity(activity);
        if (CitizenBlocks.inReach(body.citizen, work)) return true;
        long now = body.level.getGameTime();
        // A short path to a crop behind a fence can end outside the field.
        // Navigate through the entrance, then pick a stand with real sight.
        if (!farm.contains(body.feet())) {
            body.routeThroughGate(farm, true);
        } else {
            body.approachWarehouse(work, now);
        }
        return false;
    }

    private static Map<String, Integer> farmPlanks(List<Container> boxes) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (Container box : boxes) {
            for (int i = 0; i < box.getContainerSize(); i++) {
                var stack = box.getItem(i);
                if (!stack.is(net.minecraft.tags.ItemTags.PLANKS) || TownStorage.isReserved(stack)) continue;
                counts.merge(itemId(stack.getItem()), stack.getCount(), Integer::sum);
            }
        }
        return counts;
    }

    private static boolean craftFarmHoe(ServerLevel level, Town town, BuildingInstance farm, LiveBody body,
                                        McSettleSession session, long now) {
        var warehouse = TownStorage.warehouseContainers(level, town);
        String stick = "minecraft:stick";
        int carriedSticks = body.count(stick);
        boolean makeSticks = carriedSticks + TownStorage.count(warehouse, stick) < 2;
        int needed = makeSticks ? 4 : 2;
        var carried = farmPlanks(List.of(body.citizen.inventory()));
        int shortfall = needed - carried.values().stream().mapToInt(Integer::intValue).sum();
        if (shortfall > 0) {
            var stock = farmPlanks(warehouse);
            int missing = shortfall - stock.values().stream().mapToInt(Integer::intValue).sum();
            if (missing > 0) {
                TownManager.notifyMayorHoeShortage(level, town, farm, missing);
                body.activity("等待仓库木锄或木板");
                return true;
            }
            for (var entry : stock.entrySet()) {
                if (fetchHoeMaterial(level, warehouse, body, session, now, entry.getKey(),
                        Math.min(entry.getValue(), shortfall))) return true;
            }
            return false;
        }
        if (!makeSticks && carriedSticks < 2) {
            return fetchHoeMaterial(level, warehouse, body, session, now, stick, 2 - carriedSticks);
        }
        BlockPos table = findToolWorkbench(level, town, body, now, false);
        if (table == null) {
            body.activity("等待工作台制作木锄");
            return true;
        }
        if (!CitizenBlocks.inReach(body.citizen, table)) {
            body.activity("前往工作台制作木锄");
            body.approachWarehouse(table, now);
            return true;
        }
        if (makeSticks) {
            var cells = new ArrayList<ItemStack>(2);
            Map<String, Integer> cost = new LinkedHashMap<>();
            for (var entry : carried.entrySet()) {
                int amount = Math.min(2 - cells.size(), entry.getValue());
                cost.put(entry.getKey(), amount);
                var plank = BuiltInRegistries.ITEM.get(ResourceLocation.parse(entry.getKey()));
                for (int i = 0; i < amount; i++) cells.add(new ItemStack(plank));
                if (cells.size() == 2) break;
            }
            var grid = CraftingInput.of(1, 2, cells);
            var holder = level.getRecipeManager().getRecipeFor(
                    net.minecraft.world.item.crafting.RecipeType.CRAFTING, grid, level).orElse(null);
            if (holder == null || holder.value().getRemainingItems(grid).stream().anyMatch(s -> !s.isEmpty()))
                return false;
            var result = holder.value().assemble(grid, level.registryAccess());
            if (!result.is(Items.STICK) || !NewTownBrain.craftBatch(session, body, cost, stick, result.getCount()))
                return false;
            body.activity("用木板制作锄柄");
            Civitas.LOGGER.info("Farm sticks paid={} output={} worker={}", cost, result.getCount(), body.id());
            return true;
        }
        var plan = planTool(level, body, List.of(), table, HOE, ResourceLocation.parse(HOE), Items.WOODEN_HOE);
        if (plan == null || !craftLumberTool(level, body, plan, session)) return false;
        body.activity("制成木锄");
        Civitas.LOGGER.info("Farm hoe paid={} worker={}", plan.required(), body.id());
        return true;
    }

    private static boolean fetchHoeMaterial(ServerLevel level, List<Container> boxes, LiveBody body,
                                            McSettleSession session, long now, String item, int count) {
        var source = findReachableWarehouseSource(body, boxes, item, now);
        if (source == null) source = findWarehouseSource(body, boxes, item);
        if (source == null || body.roomFor(item) <= 0) return false;
        if (approachFarm(body, source.pos(), "领取木锄材料"))
            pickUpSupply(level, source, body, session, item, Math.min(count, body.roomFor(item)));
        return true;
    }

    private static void sow(ServerLevel level, LiveBody body, McSettleSession session, BlockPos pos) {
        if (!level.getBlockState(pos).isAir() || !level.getBlockState(pos.below()).is(Blocks.FARMLAND)
                || !NewTownBrain.settleTake(session, body, SEEDS, 1, "sow-" + body.id())) return;
        var seed = body.citizen.removeItem(SEEDS, 1);
        if (!seed.isEmpty() && level.setBlockAndUpdate(pos, Blocks.WHEAT.defaultBlockState())) return;
        if (!seed.isEmpty()) body.citizen.addItem(seed);
        NewTownBrain.settleGive(session, body, SEEDS, 1, "sow-refund-" + body.id());
    }

    private static boolean hasDedicatedLumberWorkplace(ServerLevel level, Town town) {
        if (level == null || town == null) {
            return false;
        }
        BuildingInstance camp = town.lumberCamp();
        return camp != null && camp.isOperational() && town.jobSlots(LUMBERJACK_JOB) > 0
                && !TownStorage.warehouseContainers(level, town).isEmpty();
    }

    /** Dedicated producers keep their trade instead of joining site fallback crews. */
    private static List<NewTownBrain.Body> withoutDedicatedProducers(List<NewTownBrain.Body> people,
                                                                     boolean lumberProduction,
                                                                     boolean mineProduction) {
        if (people == null || people.isEmpty()) {
            return List.of();
        }
        List<NewTownBrain.Body> sitePeople = new ArrayList<>(people.size());
        for (NewTownBrain.Body raw : people) {
            if (raw instanceof LiveBody live
                    && ((lumberProduction && LUMBERJACK_JOB.equals(live.job()))
                    || (mineProduction && MINER_JOB.equals(live.job())))) {
                continue;
            }
            sitePeople.add(raw);
        }
        return sitePeople;
    }

    /** Exact job plus an operational camp slot and a real warehouse form the production gate. */
    static boolean dedicatedLumberjackEligible(String jobId, boolean campOperational,
                                               int lumberjackJobSlots, boolean warehousePresent) {
        return LUMBERJACK_JOB.equals(jobId) && campOperational && lumberjackJobSlots > 0 && warehousePresent;
    }

    private static void depositLumberjackLog(LiveBody worker, List<Container> warehouse, String itemId,
                                             McSettleSession session, long now) {
        SupplySource target = findWarehouseReturnTarget(worker, warehouse, itemId, now);
        if (target == null) {
            worker.activity("等待可用共享仓库");
            return;
        }
        if (!CitizenBlocks.inReach(worker.citizen, target.pos())) {
            worker.lastWarehouseSource = target.pos().immutable();
            worker.moveTo(target.pos().getX(), target.pos().getY(), target.pos().getZ());
            worker.activity("把原木运回共享仓库");
            return;
        }
        if (!NewTownBrain.settleTake(session, worker, itemId, 1, "lumber-deposit-" + worker.id())) {
            worker.activity("结算未扣料");
            return;
        }
        ItemStack removed = worker.citizen.removeItem(itemId, 1);
        int taken = removed.getCount();
        if (taken <= 0) {
            NewTownBrain.settleGive(session, worker, itemId, 1, "lumber-deposit-refund-" + worker.id());
            worker.activity("背包没有原木");
            return;
        }
        int leftover = TownStorage.insert(List.of(target.container()), removed);
        int moved = taken - leftover;
        if (leftover > 0) {
            worker.give(itemId, leftover);
        }
        if (moved < 1) {
            NewTownBrain.settleGive(session, worker, itemId, 1, "lumber-deposit-refund-" + worker.id());
            worker.activity("共享仓库已满");
            return;
        }
        worker.lastWarehouseSource = target.pos().immutable();
        worker.activity("原木存入共享仓库");
    }

    private static BlockPos nearestProductionLog(ServerLevel level, LiveBody worker, LiveGrove grove) {
        NewTownBrain.Pos node = grove.nearestWood(worker.x(), worker.y(), worker.z());
        if (node == null) {
            return null;
        }
        BlockPos pos = new BlockPos(node.x(), node.y(), node.z());
        if (!level.hasChunkAt(pos) || vanillaLogItemId(level.getBlockState(pos)) == null) {
            return null;
        }
        return pos;
    }

    private static String itemId(Item item) {
        if (item == null || item == Items.AIR) {
            return null;
        }
        var id = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(item);
        return id == null ? null : id.toString();
    }

    private static String carriedVanillaLog(CitizenEntity citizen) {
        if (citizen == null) {
            return null;
        }
        for (int i = 0; i < citizen.inventory().getContainerSize(); i++) {
            ItemStack stack = citizen.inventory().getItem(i);
            if (stack.isEmpty() || TownStorage.isReserved(stack)) {
                continue;
            }
            String itemId = vanillaLogItemId(stack.getItem());
            if (itemId != null) {
                return itemId;
            }
        }
        return null;
    }

    private static String vanillaLogItemId(BlockState state) {
        if (state == null || state.isAir() || !state.is(BlockTags.LOGS)) {
            return null;
        }
        var blockId = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock());
        if (blockId == null || !"minecraft".equals(blockId.getNamespace())) {
            return null;
        }
        String path = blockId.getPath();
        if (!path.endsWith("_log") && !path.endsWith("_stem")) {
            return null;
        }
        return vanillaLogItemId(state.getBlock().asItem());
    }

    private static String vanillaLogItemId(Item item) {
        if (item == null || item == Items.AIR) {
            return null;
        }
        var itemId = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(item);
        if (itemId == null || !"minecraft".equals(itemId.getNamespace())) {
            return null;
        }
        String path = itemId.getPath();
        return path.endsWith("_log") || path.endsWith("_stem") ? itemId.toString() : null;
    }

    private static boolean hasReachableLog(ServerLevel level, List<NewTownBrain.Body> people, LiveGrove grove,
                                           String itemId) {
        for (NewTownBrain.Body raw : people) {
            if (!(raw instanceof LiveBody body) || body.roomFor(itemId) <= 0) {
                continue;
            }
            // Ask for a tree of the requested species that this worker can reach,
            // not the nearest log to the town centre.
            NewTownBrain.Pos node = grove.reachableLog(body, itemId);
            if (node == null) {
                continue;
            }
            BlockPos pos = new BlockPos(node.x(), node.y(), node.z());
            BlockState state = level.getBlockState(pos);
            if (state.isAir() || !state.is(BlockTags.LOGS)) {
                continue;
            }
            var blockId = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock());
            if (!itemId.equals(blockId.toString())) {
                continue;
            }
            // The shortage notice is advisory. Reuse the short reach lease instead
            // of solving a fresh route every tick while a tree grows.
            if (body.canReachWorkCached(pos, level.getGameTime(), REACH_CACHE_TICKS)) {

                return true;
            }
        }
        return false;
    }

    private record SiteContext(LiveSite site, LiveDepot depot, LiveBody builder) {
    }

    /**
     * Stage-4A coordinator: each real site gets one real builder, while one
     * dedicated hauler moves real items from the shared warehouse into that
     * site's own chest. World containers remain authoritative; no numeric
     * stock reservation is created here, so a single item cannot be claimed,
     * deducted or delivered to two sites.
     */
    private static boolean tickMultiSite(ServerLevel level, com.civitas.ai.supply.OwnerRegistry owners,
                                         String townKey, Town town, List<NewTownBrain.Site> rawSites,
                                         List<NewTownBrain.Body> people, McNeedLedger ledger,
                                         McSettleSession session, boolean continuingBoard,
                                         Set<String> lumberInProgress, Set<String> mineInProgress) {
        List<LiveSite> sites = new ArrayList<>();
        for (NewTownBrain.Site raw : rawSites) {
            if (raw instanceof LiveSite live && live.building != null && live.target != null
                    && live.building.status == BuildingStatus.CONSTRUCTION
                    && live.building.buildTasks.isEmpty()) {
                sites.add(live);
            }
        }
        if (sites.isEmpty() || (!continuingBoard && sites.size() < 2)) {
            return false;
        }
        List<LiveBody> builders = new ArrayList<>();
        List<LiveBody> haulers = new ArrayList<>();
        for (NewTownBrain.Body raw : people) {
            if (!(raw instanceof LiveBody live)) {
                continue;
            }
            String job = live.job();
            if (job.contains("builder")) {
                builders.add(live);
            } else if (job.contains("hauler")) {
                haulers.add(live);
            }
        }
        List<Container> warehouse = TownStorage.warehouseContainers(level, town);
        if (builders.isEmpty() || haulers.isEmpty() || warehouse.isEmpty()
                || (!continuingBoard && builders.size() < 2)) {
            return false;
        }
        sites.sort(Comparator.comparingLong((LiveSite live) -> live.building.createdTick)
                .thenComparing(live -> live.building.id.toString()));
        builders.sort(Comparator.comparing(LiveBody::id));
        haulers.sort(Comparator.comparing(LiveBody::id));
        LiveBody hauler = haulers.getFirst();
        NewTownLogistics.Board board = logisticsBoard(level, town.id, true);
        if (board == null) {
            return false;
        }
        long now = Math.max(0L, level.getGameTime());
        Map<String, LiveBody> buildersById = new LinkedHashMap<>();
        for (LiveBody builder : builders) {
            buildersById.put(builder.id(), builder);
        }
        LinkedHashSet<String> usedBuilders = new LinkedHashSet<>();
        Map<String, LiveBody> assigned = new LinkedHashMap<>();
        for (LiveSite live : sites) {
            String siteId = live.building.id.toString();
            String previous = board.assignedBuilder(siteId);
            LiveBody builder = previous == null ? null : buildersById.get(previous);
            if (builder != null && !usedBuilders.contains(builder.id())) {
                assigned.put(siteId, builder);
                usedBuilders.add(builder.id());
            }
        }
        int builderCursor = 0;
        for (LiveSite live : sites) {
            String siteId = live.building.id.toString();
            if (assigned.containsKey(siteId)) {
                continue;
            }
            while (builderCursor < builders.size()
                    && usedBuilders.contains(builders.get(builderCursor).id())) {
                builderCursor++;
            }
            if (builderCursor >= builders.size()) {
                break;
            }
            LiveBody builder = builders.get(builderCursor++);
            assigned.put(siteId, builder);
            usedBuilders.add(builder.id());
            board.assignBuilder(siteId, builder.id());
        }
        List<SiteContext> tasks = new ArrayList<>(assigned.size());
        Map<String, SiteContext> bySite = new LinkedHashMap<>();
        for (LiveSite live : sites) {
            String siteId = live.building.id.toString();
            LiveBody builder = assigned.get(siteId);
            if (builder == null) {
                continue;
            }
            LiveDepot depot = live.building.hasSiteChest
                    && TownStorage.siteContainer(level, live.building) != null
                    ? new LiveDepot(level, live.building) : null;
            SiteContext context = new SiteContext(live, depot, builder);
            tasks.add(context);
            bySite.put(siteId, context);
            NewTownBrain.claim(owners, builder.id(), townKey);
        }
        if (tasks.isEmpty()) {
            return false;
        }
        NewTownBrain.claim(owners, hauler.id(), townKey);

        for (SiteContext task : tasks) {
            LiveSite live = task.site;
            BuildingInstance building = live.building;
            LiveBody builder = task.builder;
            String item = live.target.itemId();
            String siteId = building.id.toString();
            if (building.status != BuildingStatus.CONSTRUCTION || item == null || item.isBlank()) {
                builder.activity("工地已完成");
                ledger.noteWorker(builder.id());
                continue;
            }
            int placedBefore = building.placedSteps;
            boolean wasComplete = building.status == BuildingStatus.COMPLETE;
            if (builder.count(item) > 0) {
                board.clearRequest(siteId, item);
                NewTownBrain.workSite(builder, live, session);
            } else if (task.depot != null && task.depot.count(item) > 0) {
                BlockPos depotPos = new BlockPos(task.depot.x(), task.depot.y(), task.depot.z());
                int moved = CitizenBlocks.inReach(builder.citizen, depotPos)
                        ? NewTownBrain.fetchExactFromDepotAtReach(session, builder, task.depot, item, 1)
                        : NewTownBrain.fetchExactFromDepot(session, builder, task.depot, item, 1);
                if (moved > 0) {
                    board.clearRequest(siteId, item);
                    board.note("fetched", siteId, builder.id(), item, moved, now,
                            task.depot.x(), task.depot.y(), task.depot.z(), "siteChest->builder");
                }
            } else {
                int chest = task.depot == null ? 0 : task.depot.count(item);
                board.request(builder.id(), siteId, item, 1, now,
                        live.target.pos().getX(), live.target.pos().getY(), live.target.pos().getZ(),
                        "hand=" + builder.count(item) + " siteChest=" + chest);
                builder.activity("等待共享仓库补料");
            }
            if (building.placedSteps > placedBefore) {
                board.note("placed", siteId, builder.id(), item, 1, now,
                        live.target.pos().getX(), live.target.pos().getY(), live.target.pos().getZ(),
                        "placed=" + building.placedSteps + "/" + building.totalSteps
                                + " delta=" + (building.placedSteps - placedBefore));
            }
            if (!wasComplete && building.status == BuildingStatus.COMPLETE) {
                board.clearRequest(siteId, item);
                board.note("completed", siteId, builder.id(), item, 1, now,
                        live.target.pos().getX(), live.target.pos().getY(), live.target.pos().getZ(),
                        "history=" + building.history.stream().filter(h -> "completed".equals(h.event)).count());
            }
            ledger.noteWorker(builder.id());
        }

        List<NewTownLogistics.Need> needs = new ArrayList<>();
        Map<String, Integer> stock = new LinkedHashMap<>();
        for (SiteContext task : tasks) {
            BuildingInstance building = task.site.building;
            if (building.status != BuildingStatus.CONSTRUCTION) {
                continue;
            }
            TownStructures.BuildTarget current = TownStructures.currentBuildTarget(building);
            if (current == null || current.itemId() == null || current.itemId().isBlank()) {
                continue;
            }
            String item = current.itemId();
            int hand = task.builder.count(item);
            int chest = task.depot == null ? 0 : task.depot.count(item);
            if (hand <= 0 && chest <= 0) {
                needs.add(new NewTownLogistics.Need(building.id.toString(), item, 1));
                stock.computeIfAbsent(item, id -> TownStorage.count(warehouse, id));
            }
        }

        // Mine output uses the real hauler too, but its source is the mine's
        // production container, not a site warehouse route. Handle that leg
        // before any ordinary site-route recovery can mistake carried cobble
        // for a warehouse-to-site delivery.
        boolean mineTransfer = tickMineTransfer(level, town, warehouse, hauler, session, board, now,
                mineInProgress != null && mineInProgress.contains(COBBLE_ITEM),
                needs.stream().anyMatch(need -> COBBLE_ITEM.equals(need.itemId())));
        if (mineTransfer) {
            Set<String> productionItems = new LinkedHashSet<>(lumberInProgress == null ? Set.of() : lumberInProgress);
            if (mineInProgress != null) {
                productionItems.addAll(mineInProgress);
            }
            notifyUnmetMultiSiteNeeds(level, town, warehouse, hauler, board, bySite, needs, now, productionItems);
            ledger.noteWorker(hauler.id());
            return true;
        }
        NewTownLogistics.Route route = board.route(hauler.id());
        String carrying = carriedDemandItem(hauler, needs, route);
        if (route != null && (carrying == null || !route.itemId().equals(carrying))) {
            board.clearRoute(hauler.id());
            route = null;
        }
        if (route == null && carrying != null) {
            route = board.recoverRoute(hauler.id(), carrying, needs);
        }
        if (route != null && carrying != null) {
            SiteContext destination = bySite.get(route.siteId());
            boolean destinationReady = destination != null
                    && destination.site.building.status == BuildingStatus.CONSTRUCTION
                    && destination.depot != null;
            BlockPos chestPos = destinationReady
                    ? new BlockPos(destination.depot.x(), destination.depot.y(), destination.depot.z()) : null;
            boolean atChest = destinationReady && CitizenBlocks.inReach(hauler.citizen, chestPos);
            boolean pathReady = destinationReady && deliveryAccessible(hauler, destination.depot, now);
            boolean stalled = pathReady && !atChest
                    && board.routeProgressStalled(hauler.id(), hauler.x(), hauler.y(), hauler.z(), now,
                            ROUTE_PROGRESS_STALL_TICKS);
            if (!destinationReady || !pathReady || stalled) {
                boolean graceElapsed = board.routeBlocked(hauler.id(), route.siteId(), route.itemId(), now,
                        hauler.x(), hauler.y(), hauler.z(), ROUTE_BLOCKED_GRACE_TICKS);
                if (graceElapsed) {
                    if (returnCarriedToWarehouse(level, warehouse, hauler, session, route.itemId(),
                            route.siteId(), board, now)) {
                        hauler.activity("补给退回共享仓库");
                    } else {
                        hauler.activity("退回共享仓库中");
                    }
                } else {
                    hauler.activity("目标工地不可达");
                }
            } else {
                board.clearBlocked(hauler.id());
                LiveDepot depot = destination.depot;
                if (!atChest) {
                    hauler.moveTo(depot.x(), depot.y(), depot.z());
                    hauler.activity("搬运补给去工地箱");
                } else {
                    int before = depot.count(route.itemId());
                    NewTownBrain.depositToDepotAtReach(session, hauler, depot, route.itemId());
                    int after = depot.count(route.itemId());
                    if (after > before) {
                        int moved = after - before;
                        board.delivered(hauler.id(), route.siteId(), route.itemId(), moved, now,
                                depot.x(), depot.y(), depot.z(), "carry->siteChest");
                        hauler.activity("补给已入工地箱");
                    } else {
                        hauler.activity("工地箱暂不可用");
                    }
                }
            }
        } else if (carrying != null) {
            if (returnCarriedToWarehouse(level, warehouse, hauler, session, carrying, "", board, now)) {
                hauler.activity("补给退回共享仓库");
            } else {
                hauler.activity("退回共享仓库中");
            }
        } else {
            List<NewTownLogistics.Need> reachable = new ArrayList<>();
            for (NewTownLogistics.Need candidate : needs) {
                SiteContext context = bySite.get(candidate.siteId());
                if (context != null && deliveryAccessible(hauler, context.depot, now)) {
                    reachable.add(candidate);
                }
            }
            NewTownLogistics.Need need = board.choose(reachable, stock, 1);
            if (need == null) {
                hauler.activity(needs.isEmpty() ? "待命搬运"
                        : reachable.isEmpty() ? "等待可达工地" : "等待共享仓库补料");
            } else {
                SupplySource source = findWarehouseSource(hauler, warehouse, need.itemId());
                if (source == null) {
                    hauler.activity("共享仓库无可用补料");
                } else if (!CitizenBlocks.inReach(hauler.citizen, source.pos)) {
                    hauler.approachWarehouse(source.pos, now);
                    hauler.activity("去共享仓库取料");
                } else {
                    int moved = pickUpSupply(level, source, hauler, session, need.itemId(), 1);
                    if (moved > 0) {
                        hauler.lastWarehouseSource = source.pos.immutable();
                        board.pickedUp(hauler.id(), need.siteId(), need.itemId(), moved, now,
                                source.pos.getX(), source.pos.getY(), source.pos.getZ(), "warehouse->carry");
                        hauler.activity("从共享仓库取料");
                    } else {
                        hauler.activity("共享仓库取不出");
                    }
                }
            }
        }
        Set<String> productionItems = new LinkedHashSet<>(lumberInProgress == null ? Set.of() : lumberInProgress);
        if (mineInProgress != null) {
            productionItems.addAll(mineInProgress);
        }
        notifyUnmetMultiSiteNeeds(level, town, warehouse, hauler, board, bySite, needs, now, productionItems);
        ledger.noteWorker(hauler.id());
        return true;
    }

    /**
     * Connects an already-open NEW site request to the mayor's visible prompt only
     * when neither the site chest, shared warehouse nor an in-flight real item can
     * cover that request. The board clears this marker with the request itself.
     */
    private static void notifyUnmetMultiSiteNeeds(ServerLevel level, Town town, List<Container> warehouse,
                                                  LiveBody hauler, NewTownLogistics.Board board,
                                                  Map<String, SiteContext> bySite,
                                                  List<NewTownLogistics.Need> needs, long now,
                                                  Set<String> lumberInProgress) {
        if (needs == null || needs.isEmpty()) {
            return;
        }
        NewTownLogistics.Route route = board.route(hauler.id());
        for (NewTownLogistics.Need need : needs) {
            SiteContext context = bySite.get(need.siteId());
            if (context == null || context.site.building.status != BuildingStatus.CONSTRUCTION) {
                continue;
            }
            if (lumberInProgress != null && lumberInProgress.contains(need.itemId())) {
                continue;
            }
            int requested = Math.max(1, need.count());
            if (context.builder.count(need.itemId()) >= requested
                    || (context.depot != null && context.depot.count(need.itemId()) >= requested)
                    || TownStorage.count(warehouse, need.itemId()) >= requested) {
                continue;
            }
            boolean incoming = route != null && need.siteId().equals(route.siteId())
                    && need.itemId().equals(route.itemId()) && hauler.count(need.itemId()) >= requested;
            if (incoming || !board.shortageNoticePending(need.siteId(), need.itemId())) {
                continue;
            }
            String notice = TownManager.notifyMayorMaterialShortage(level, town,
                    context.site.building, need.itemId(), requested);
            if (notice.isBlank()) {
                continue;
            }
            board.recordShortageNotice(need.siteId(), context.builder.id(), need.itemId(), requested, now,
                    context.site.target.pos().getX(), context.site.target.pos().getY(),
                    context.site.target.pos().getZ(), "recipient=" + town.founder + " " + notice);
        }
    }

    /**
     * The real mine-to-warehouse leg for the existing dedicated hauler. It
     * moves one genuinely mined cobblestone at a time from a mine production
     * container to a real shared warehouse container. Ordinary warehouse to
     * site dispatch resumes on the next tick after the item is actually in
     * the warehouse.
     */
    private static boolean tickMineTransfer(ServerLevel level, Town town, List<Container> warehouse,
                                             LiveBody hauler, McSettleSession session,
                                             NewTownLogistics.Board board, long now,
                                             boolean mineProduction, boolean siteNeedsCobble) {
        if (level == null || town == null || hauler == null || session == null
                || warehouse == null || warehouse.isEmpty()) {
            return false;
        }
        BuildingInstance mine = town.mine();
        if (mine == null || !mine.isOperational()) {
            return false;
        }
        List<Container> mineBoxes = mineDocks(level, mine);
        if (mineBoxes.isEmpty()) {
            return false;
        }
        int carried = hauler.count(COBBLE_ITEM);
        NewTownLogistics.Route route = board.route(hauler.id());
        // A real site-bound cobblestone route owns the hauler. Never clear or
        // hijack it just because the same item type is also mined.
        if (route != null && COBBLE_ITEM.equals(route.itemId())) {
            return false;
        }
        if (carried > 0) {
            if (route != null) {
                return false;
            }
            SupplySource target = findWarehouseReturnTarget(hauler, warehouse, COBBLE_ITEM, now);
            if (target == null) {
                hauler.activity("等待可达的共享仓库空位");
                return true;
            }
            if (!CitizenBlocks.inReach(hauler.citizen, target.pos())) {
                hauler.lastWarehouseSource = target.pos().immutable();
                hauler.moveTo(target.pos().getX(), target.pos().getY(), target.pos().getZ());
                hauler.activity("把矿场圆石运回共享仓库");
                return true;
            }
            if (!NewTownBrain.settleTake(session, hauler, COBBLE_ITEM, 1, "mine-carry-" + hauler.id())) {
                hauler.activity("矿场圆石结算未扣料");
                return true;
            }
            ItemStack removed = hauler.citizen.removeItem(COBBLE_ITEM, 1);
            int taken = removed.getCount();
            if (taken <= 0) {
                NewTownBrain.settleGive(session, hauler, COBBLE_ITEM, 1, "mine-carry-refund-" + hauler.id());
                hauler.activity("背包没有矿场圆石");
                return true;
            }
            int leftover = TownStorage.insert(List.of(target.container()), removed);
            int moved = taken - leftover;
            if (leftover > 0) {
                hauler.give(COBBLE_ITEM, leftover);
                NewTownBrain.settleGive(session, hauler, COBBLE_ITEM, leftover, "mine-carry-refund-" + hauler.id());
            }
            if (moved <= 0) {
                hauler.activity("共享仓库已满");
                return true;
            }
            hauler.lastWarehouseSource = target.pos().immutable();
            hauler.activity("矿场圆石存入共享仓库");
            board.noteMine("mine-deposited", hauler.id(), COBBLE_ITEM, 1, now,
                    target.pos().getX(), target.pos().getY(), target.pos().getZ(), "mineChest->warehouse");
            return true;
        }
        if (!mineProduction || !siteNeedsCobble || hauler.roomFor(COBBLE_ITEM) <= 0) {
            return false;
        }
        if (route != null) {
            return false;
        }
        // The dedicated hauler must not steal site-bound cobblestone that is
        // already in the shared warehouse; this leg only fetches real mine
        // production containers. Only one haul at a time.
        if (TownStorage.count(warehouse, COBBLE_ITEM) > 0) {
            return false;
        }
        SupplySource source = findReachableWarehouseSource(hauler, mineBoxes, COBBLE_ITEM, now);
        if (source == null) {
            return false;
        }
        if (!CitizenBlocks.inReach(hauler.citizen, source.pos())) {
            hauler.lastWarehouseSource = source.pos().immutable();
            hauler.moveTo(source.pos().getX(), source.pos().getY(), source.pos().getZ());
            hauler.activity("去矿场产地箱取圆石");
            return true;
        }
        int moved = pickUpSupply(level, source, hauler, session, COBBLE_ITEM, 1);
        if (moved > 0) {
            hauler.lastWarehouseSource = source.pos().immutable();
            hauler.activity("从矿场产地箱取到圆石");
            board.noteMine("mine-picked", hauler.id(), COBBLE_ITEM, moved, now,
                    source.pos().getX(), source.pos().getY(), source.pos().getZ(), "mineChest->carry");
            return true;
        }
        hauler.activity("矿场产地箱取不出圆石");
        return true;
    }

    private static boolean returnCarriedToWarehouse(ServerLevel level, List<Container> warehouse, LiveBody hauler,
                                                   McSettleSession session, String itemId, String siteId,
                                                   NewTownLogistics.Board board, long now) {
        if (hauler == null || itemId == null || itemId.isBlank()) {
            return false;
        }
        if (hauler.count(itemId) <= 0) {
            board.clearRoute(hauler.id());
            return true;
        }
        SupplySource target = findWarehouseReturnTarget(hauler, warehouse, itemId, now);
        if (target == null) {
            return false;
        }
        if (!CitizenBlocks.inReach(hauler.citizen, target.pos)) {
            hauler.moveTo(target.pos.getX(), target.pos.getY(), target.pos.getZ());
            hauler.activity("退回共享仓库");
            return false;
        }
        int amount = Math.min(1, hauler.count(itemId));
        if (!NewTownBrain.settleTake(session, hauler, itemId, amount, "route-return-" + hauler.id())) {
            return false;
        }
        ItemStack removed = hauler.citizen.removeItem(itemId, amount);
        int actual = removed.getCount();
        if (actual < amount) {
            NewTownBrain.settleGive(session, hauler, itemId, amount - actual, "route-return-refund-" + hauler.id());
            return false;
        }
        int leftover = TownStorage.insert(List.of(target.container), removed);
        if (leftover > 0) {
            hauler.give(itemId, leftover);
            NewTownBrain.settleGive(session, hauler, itemId, leftover, "route-return-refund-" + hauler.id());
        }
        int moved = actual - leftover;
        if (moved <= 0) {
            return false;
        }
        board.returned(hauler.id(), siteId == null ? "" : siteId, itemId, moved, now,
                target.pos.getX(), target.pos.getY(), target.pos.getZ(), "carry->warehouse");
        return true;
    }

    /** Suggest an actual deposit point using the same carrier and path checks as warehouse returns. */
    public static BlockPos supplyBox(ServerLevel level, Town town, List<Container> warehouse, String itemId) {
        var bodies = BODIES.get(level);
        if (bodies == null) return null;
        LiveBody hauler = bodies.values().stream()
                .filter(body -> town.id.equals(body.citizen.townId()) && body.citizen.isAlive()
                        && body.job().contains("hauler"))
                .min(Comparator.comparing(LiveBody::id)).orElse(null);
        if (hauler == null || !logisticsBodyReady(level, hauler.id())) return null;
        List<Container> open = new ArrayList<>();
        for (Container box : warehouse) {
            BlockPos pos = containerPos(box);
            if (pos == null) continue;
            var state = level.getBlockState(pos);
            if (state.getBlock() instanceof net.minecraft.world.level.block.ChestBlock chest
                    && net.minecraft.world.level.block.ChestBlock.getContainer(chest, state, level, pos, false) == null) continue;
            for (var side : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                if (McNavPassage.canStand(level, pos.relative(side))) {
                    open.add(box);
                    break;
                }
            }
        }
        SupplySource box = findWarehouseReturnTarget(hauler, open, itemId, level.getGameTime());
        return box == null ? null : box.pos();
    }

    private static SupplySource findWarehouseReturnTarget(LiveBody hauler, List<Container> warehouse,
                                                          String itemId, long now) {
        var id = net.minecraft.resources.ResourceLocation.tryParse(itemId);
        var item = id == null ? null : net.minecraft.core.registries.BuiltInRegistries.ITEM.get(id);
        if (item == null || item == Items.AIR) {
            return null;
        }
        ItemStack probe = new ItemStack(item, 1);
        BlockPos preferredPos = hauler.lastWarehouseSource;
        SupplySource preferred = null;
        SupplySource immediate = null;
        List<SupplySource> candidates = new ArrayList<>();
        for (Container container : warehouse) {
            if (!(container instanceof BlockEntity blockEntity)) {
                continue;
            }
            BlockPos pos = blockEntity.getBlockPos().immutable();
            boolean fits = TownStorage.fitsStack(container, probe);
            if (pos.equals(preferredPos) && fits) {
                preferred = new SupplySource(container, pos);
                continue;
            }
            if (CitizenBlocks.inReach(hauler.citizen, pos)) {
                if (fits && (immediate == null
                        || pos.distSqr(hauler.feet()) < immediate.pos().distSqr(hauler.feet()))) {
                    immediate = new SupplySource(container, pos);
                }
                continue;
            }
            if (fits) {
                candidates.add(new SupplySource(container, pos));
            }
        }
        if (preferred != null && (CitizenBlocks.inReach(hauler.citizen, preferred.pos())
                || hauler.canReachWorkCached(preferred.pos(), now, REACH_CACHE_TICKS))) {
            return preferred;
        }
        if (immediate != null) {
            return immediate;
        }
        candidates.sort(Comparator.comparingDouble(candidate -> candidate.pos().distSqr(hauler.feet())));
        // A warehouse can expose more than the nearest 24 containers; the
        // reachable loading side may be farther from the worker than sealed
        // inner chests. Keep checking until a real path is found.
        for (SupplySource candidate : candidates) {
            if (hauler.canReachWorkCached(candidate.pos(), now, REACH_CACHE_TICKS)) {
                return candidate;
            }
        }
        return null;
    }

    private static String carriedDemandItem(LiveBody hauler, List<NewTownLogistics.Need> needs,
                                            NewTownLogistics.Route route) {
        LinkedHashSet<String> candidates = new LinkedHashSet<>();
        if (route != null && route.itemId() != null && !route.itemId().isBlank()) {
            candidates.add(route.itemId());
        }
        for (NewTownLogistics.Need need : needs) {
            if (need != null && need.itemId() != null && !need.itemId().isBlank()) {
                candidates.add(need.itemId());
            }
        }
        for (String item : candidates) {
            if (hauler.count(item) > 0) {
                return item;
            }
        }
        return null;
    }

    private static SupplySource findWarehouseSource(LiveBody hauler, List<Container> warehouse, String itemId) {
        SupplySource exposed = null;
        SupplySource nearest = null;
        double exposedDistance = Double.MAX_VALUE;
        double nearestDistance = Double.MAX_VALUE;
        for (Container container : warehouse) {
            if (TownStorage.count(List.of(container), itemId) <= 0) {
                continue;
            }
            if (!(container instanceof BlockEntity blockEntity)) {
                continue;
            }
            BlockPos pos = blockEntity.getBlockPos().immutable();
            double distance = pos.distSqr(hauler.feet());
            if (distance < nearestDistance) {
                nearestDistance = distance;
                nearest = new SupplySource(container, pos);
            }
            if (distance < exposedDistance && containerExposed(hauler, pos)) {
                exposedDistance = distance;
                exposed = new SupplySource(container, pos);
            }
        }
        return exposed != null ? exposed : nearest;
    }

    private static boolean deliveryAccessible(LiveBody hauler, LiveDepot depot, long now) {
        if (hauler == null || depot == null) {
            return false;
        }
        BlockPos chest = new BlockPos(depot.x(), depot.y(), depot.z());
        if (CitizenBlocks.inReach(hauler.citizen, chest)) {
            return true;
        }
        if (!containerExposed(hauler, chest)) {
            return false;
        }
        return hauler.canReachWorkCached(chest, now, REACH_CACHE_TICKS);
    }

    private static boolean containerExposed(LiveBody hauler, BlockPos work) {
        for (int dy = -2; dy <= 2; dy++) {
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
                    if (Math.max(Math.abs(dx), Math.max(Math.abs(dy), Math.abs(dz))) > 2) {
                        continue;
                    }
                    BlockPos stand = work.offset(dx, dy, dz);
                    if (stand.equals(work) || !McNavPassage.canStand(hauler.level, stand)
                            || !CitizenBlocks.couldReach(stand, work, 0.6D)
                            || !CitizenBlocks.clearSight(hauler.level, stand, work, hauler.citizen)) {
                        continue;
                    }
                    return true;
                }
            }
        }
        return false;
    }

    private static void cleanupCompletedAccess(ServerLevel level, Town town, Map<UUID, LiveBody> bodies) {
        // A save can land between the final build step and dismantling the column.
        var records = NewTownAccessSavedData.get(level.getServer());
        Map<String, SiteAccess> towers = ACCESS.computeIfAbsent(level, ignored -> new HashMap<>());
        for (var entry : records.entries()) {
            if (entry.column() == null || towers.containsKey(entry.buildingId().toString())) continue;
            var owner = town.buildings.get(entry.buildingId());
            if (owner == null || owner.status.underWorks() || !bodies.containsKey(entry.builderId())) continue;
            var resumed = ScaffoldAccess.resume(level, owner, entry);
            if (resumed != null) towers.put(owner.id.toString(), resumed);
        }
        if (towers == null || towers.isEmpty()) return;
        Iterator<Map.Entry<String, SiteAccess>> iterator = towers.entrySet().iterator();
        while (iterator.hasNext()) {
            SiteAccess tower = iterator.next().getValue();
            if (tower.owner() != null && tower.owner().status != null
                    && tower.owner().status.underWorks()) {
                continue;
            }
            LiveBody builder = bodies.get(tower.actorId());
            if (builder == null) continue;
            boolean done = tower.cleanupTick(builder);
            if (tower instanceof ScaffoldAccess column) column.remember();
            if (done) {
                iterator.remove();
            }
        }
    }

    /**
     * First stage-3 cooperative slice: at most two real builders claim two
     * support-ready horizontal steps in the same low direct-reachable layer,
     * while one dedicated supplier hauls requested material from a real
     * container into the real site chest. High/roof work and multi-site
     * dispatch stay on the existing single-builder path for a later slice.
     */
    private static boolean tickCrew(ServerLevel level, com.civitas.ai.supply.OwnerRegistry owners,
                                    String townKey, Town town, LiveSite liveSite,
                                    List<NewTownBrain.Body> people, McNeedLedger ledger,
                                    McSettleSession session, NewTownBrain.Depot depot,
                                    Set<String> lumberInProgress, Set<String> mineInProgress) {
        BuildingInstance building = liveSite.building;
        if (building == null || building.type() == null || building.status != BuildingStatus.CONSTRUCTION
                || !building.buildTasks.isEmpty()) {
            return false;
        }
        List<LiveBody> builders = new ArrayList<>();
        List<LiveBody> suppliers = new ArrayList<>();
        for (NewTownBrain.Body body : people) {
            if (!(body instanceof LiveBody live)) {
                continue;
            }
            String job = live.job() == null ? "" : live.job();
            if (job.contains("builder")) {
                if (builders.size() < NewTownCrew.MAX_BUILDERS) {
                    builders.add(live);
                }
            } else if (suppliers.isEmpty()) {
                suppliers.add(live);
            }
        }
        Map<UUID, NewTownCrew.Board> boards = CREW_BOARDS.computeIfAbsent(level, ignored -> new HashMap<>());
        NewTownCrew.Board board = boards.get(building.id);
        long now = Math.max(0L, level.getGameTime());
        if (builders.size() < 2 || suppliers.isEmpty() || depot == null) {
            if (board != null) {
                board.advanceTo(now);
                board.releaseAll("crew-fallback", now);
            }
            return false;
        }

        List<BuildingType.BuildStep> steps = building.type().buildSteps(building.level);
        int placedIndex = building.placedSteps;
        if (placedIndex < 0 || placedIndex >= steps.size()
                || steps.get(placedIndex).y() > NewTownCrew.MAX_DIRECT_STEP_Y) {
            if (board != null) {
                board.advanceTo(now);
                board.releaseAll("outside-direct-slice", now);
            }
            return false;
        }
        int placedBeforeReconcile = building.placedSteps;
        boolean reconciled = TownStructures.reconcileBuiltPrefix(level, building);
        boolean prefixChanged = building.placedSteps != placedBeforeReconcile;
        if (reconciled) {
            if (board != null) {
                board.advanceTo(now);
                board.releaseAll("building-complete", now);
            }
            TownManager.onBuildingCompleted(level, town, building, null);
            return true;
        }
        placedIndex = building.placedSteps;
        if (placedIndex < 0 || placedIndex >= steps.size()
                || steps.get(placedIndex).y() > NewTownCrew.MAX_DIRECT_STEP_Y) {
            if (board != null) {
                board.advanceTo(now);
                board.releaseAll("outside-direct-slice", now);
            }
            // Do not let the normal path use a stale LiveSite built before prefix reconciliation.
            return prefixChanged;
        }
        List<NewTownCrew.StepView> views = new ArrayList<>(steps.size());
        for (int i = 0; i < steps.size(); i++) {
            BuildingType.BuildStep step = steps.get(i);
            TownStructures.BuildTarget target = TownStructures.targetFor(building, step);
            boolean built = target != null
                    && TownStructures.equivalent(level.getBlockState(target.pos()), target.state());
            views.add(new NewTownCrew.StepView(i, step.x(), step.y(), step.z(), built));
        }
        List<Integer> initialPool = NewTownCrew.availableSteps(
                views, placedIndex, Set.of(), NewTownCrew.MAX_BUILDERS);
        if (board == null) {
            if (initialPool.size() < 2) {
                return prefixChanged;
            }
            board = new NewTownCrew.Board(building.id.toString());
            boards.put(building.id, board);
        }
        board.advanceTo(now);
        Set<String> liveBuilderIds = new HashSet<>();
        for (LiveBody builder : builders) {
            liveBuilderIds.add(builder.id());
            NewTownBrain.claim(owners, builder.id(), townKey);
        }
        LiveBody supplier = suppliers.getFirst();
        NewTownBrain.claim(owners, supplier.id(), townKey);
        board.expire(liveBuilderIds, now);

        List<Integer> pool = NewTownCrew.availableSteps(
                views, placedIndex, Set.of(), NewTownCrew.MAX_BUILDERS);
        if (pool.isEmpty()) {
            board.releaseAll("no-direct-work", now);
            return prefixChanged;
        }
        if (ledger.stack().isEmpty()) {
            TownStructures.BuildTarget base = TownStructures.targetFor(building, steps.get(placedIndex));
            String ledgerItem = base == null || base.itemId() == null || base.itemId().isBlank()
                    ? "minecraft:air" : base.itemId();
            ledger.stack().pushWork(building.id.toString(), null, 0L, 1L, 1_000_000L,
                    TaskStatus.RUNNING, 0L, Map.of(ledgerItem, 1));
        }

        for (LiveBody builder : builders) {
            NewTownCrew.Claim claim = board.claimOf(builder.id());
            if (claim != null) {
                if (claim.stepIndex() < 0 || claim.stepIndex() >= steps.size()) {
                    board.release(builder.id(), "step-out-of-range", now);
                } else {
                    TownStructures.BuildTarget target = TownStructures.targetFor(building, steps.get(claim.stepIndex()));
                    if (target == null
                            || TownStructures.equivalent(level.getBlockState(target.pos()), target.state())) {
                        board.release(builder.id(), "step-already-built", now);
                    }
                }
                continue;
            }
            for (int stepIndex : pool) {
                if (board.ownerOf(stepIndex) != null) {
                    continue;
                }
                TownStructures.BuildTarget target = TownStructures.targetFor(building, steps.get(stepIndex));
                if (target == null || target.itemId() == null || target.itemId().isBlank()
                        || TownStructures.equivalent(level.getBlockState(target.pos()), target.state())) {
                    continue;
                }
                if (board.claim(builder.id(), stepIndex, target.itemId(),
                        target.pos().getX(), target.pos().getY(), target.pos().getZ(),
                        now, NewTownCrew.CLAIM_LEASE_TICKS) != null) {
                    break;
                }
            }
        }

        for (LiveBody builder : builders) {
            if (building.status == BuildingStatus.COMPLETE) {
                break;
            }
            NewTownCrew.Claim claim = board.claimOf(builder.id());
            if (claim == null) {
                builder.activity("等待协作工位");
                continue;
            }
            TownStructures.BuildTarget target = TownStructures.targetFor(building, steps.get(claim.stepIndex()));
            if (target == null) {
                board.release(builder.id(), "missing-target", now);
                continue;
            }
            if (TownStructures.equivalent(level.getBlockState(target.pos()), target.state())) {
                board.release(builder.id(), "step-already-built", now);
                TownStructures.reconcileBuiltPrefix(level, building);
                continue;
            }
            String item = target.itemId();
            CrewStepSite site = new CrewStepSite(level, town, building, target, claim.stepIndex(), board);
            boolean hasMaterial = builder.count(item) > 0;
            if (hasMaterial) {
                board.clearRequest(builder.id(), item);
                NewTownBrain.workSite(builder, site, session);
                if (BuildingType.isKind(building.typeId,"house_double") && TownStructures.equivalent(level.getBlockState(target.pos()), target.state()))
                    Civitas.LOGGER.info("Double crew {} step={} item={}",builder.id(),claim.stepIndex(),item);
            } else if (depot.count(item) > 0) {
                int moved = NewTownBrain.fetchExactFromDepot(session, builder, depot, item, 1);
                if (moved > 0) {
                    board.clearRequest(builder.id(), item);
                } else if (site.inReach(builder)) {
                    board.hold(builder.id(), now, NewTownCrew.CLAIM_LEASE_TICKS);
                }
            } else {
                board.request(builder.id(), item, 1, now);
                board.hold(builder.id(), now, NewTownCrew.CLAIM_LEASE_TICKS);
                builder.activity("等待补料");
            }
            board.touch(builder.id(), builder.x(), builder.y(), builder.z(), now, NewTownCrew.CLAIM_LEASE_TICKS);
        }

        if (building.status == BuildingStatus.COMPLETE) {
            board.releaseAll("building-complete", now);
            for (LiveBody builder : builders) {
                ledger.noteWorker(builder.id());
            }
            ledger.noteWorker(supplier.id());
            return true;
        }

        String carrying = null;
        for (String item : board.knownItems()) {
            if (supplier.count(item) > 0) {
                carrying = item;
                break;
            }
        }
        if (carrying != null) {
            BlockPos depotPos = new BlockPos(depot.x(), depot.y(), depot.z());
            if (!CitizenBlocks.inReach(supplier.citizen, depotPos)) {
                supplier.moveTo(depot.x(), depot.y(), depot.z());
                supplier.activity("搬运补给去工地箱");
            } else {
                int before = depot.count(carrying);
                NewTownBrain.depositToDepot(session, supplier, depot, carrying);
                int after = depot.count(carrying);
                if (after > before) {
                    board.recordSupply(supplier.id(), carrying, after - before, now);
                    supplier.activity("补给已入工地箱");
                } else {
                    supplier.activity("工地箱暂不可用");
                }
            }
        } else {
            Map<String, Integer> demand = board.demand();
            boolean acted = false;
            for (Map.Entry<String, Integer> entry : demand.entrySet()) {
                String itemId = entry.getKey();
                int needed = entry.getValue() - depot.count(itemId);
                if (needed <= 0) {
                    continue;
                }
                acted = true;
                SupplySource source = findSupplySource(level, building, itemId, supplier);
                if (source == null) {
                    supplier.activity("等待补给源");
                    boolean productionInProgress = (lumberInProgress != null && lumberInProgress.contains(itemId))
                            || (mineInProgress != null && mineInProgress.contains(itemId));
                    if (board.shortageNoticePending(itemId) && !productionInProgress) {
                        int missing = Math.max(1, needed);
                        String notice = TownManager.notifyMayorMaterialShortage(level, town, building,
                                itemId, missing);
                        if (!notice.isBlank()) {
                            board.recordShortageNotice(supplier.id(), itemId, missing, now,
                                    "recipient=" + town.founder + " " + notice);
                        }
                    }
                    break;
                }
                if (!CitizenBlocks.inReach(supplier.citizen, source.pos)) {
                    supplier.moveTo(source.pos.getX(), source.pos.getY(), source.pos.getZ());
                    supplier.activity("去补给源取料");
                    break;
                }
                int available = TownStorage.count(List.of(source.container), itemId);
                int take = Math.min(needed, available);
                int moved = pickUpSupply(level, source, supplier, session, itemId, take);
                if (moved > 0) {
                    board.recordPickup(supplier.id(), itemId, moved, now);
                    supplier.activity("携带补给");
                } else {
                    forgetSupplySource(level, building, itemId);
                    supplier.activity("补给源无料");
                }
                break;
            }
            if (!acted) {
                supplier.activity("待命补给");
            }
        }
        for (LiveBody builder : builders) {
            ledger.noteWorker(builder.id());
        }
        ledger.noteWorker(supplier.id());
        return true;
    }

    private static int pickUpSupply(ServerLevel level, SupplySource source, LiveBody supplier,
                                    McSettleSession session, String itemId, int requested) {
        if (source == null || requested <= 0) {
            return 0;
        }
        ItemStack pulled = TownStorage.extract(List.of(source.container), itemId, requested);
        if (pulled.isEmpty()) {
            return 0;
        }
        int taken = pulled.getCount();
        int leftover = TownStorage.insertIntoInventory(supplier.citizen.inventory(), pulled);
        int moved = taken - leftover;
        if (leftover > 0) {
            int back = TownStorage.insert(List.of(source.container), pulled.copyWithCount(leftover));
            if (back > 0) {
                net.minecraft.world.level.block.Block.popResource(level, supplier.feet(),
                        pulled.copyWithCount(back));
            }
        }
        if (moved <= 0) {
            return 0;
        }
        if (!NewTownBrain.settleGive(session, supplier, itemId, moved, "crew-source-" + supplier.id())) {
            if (supplier.take(itemId, moved)) {
                var id = net.minecraft.resources.ResourceLocation.tryParse(itemId);
                var item = id == null ? null
                        : net.minecraft.core.registries.BuiltInRegistries.ITEM.get(id);
                if (item != null) {
                    int back = TownStorage.insert(List.of(source.container), new ItemStack(item, moved));
                    if (back > 0) {
                        net.minecraft.world.level.block.Block.popResource(level, supplier.feet(),
                                new ItemStack(item, back));
                    }
                }
            }
            return 0;
        }
        return moved;
    }

    private static SupplySource findSupplySource(ServerLevel level, BuildingInstance building,
                                                 String itemId, LiveBody supplier) {
        Map<String, BlockPos> cached = CREW_SOURCES.computeIfAbsent(level, ignored -> new HashMap<>());
        String key = building.id + "|" + itemId;
        BlockPos remembered = cached.get(key);
        if (remembered != null) {
            SupplySource existing = supplySourceAt(level, building, remembered, itemId);
            if (existing != null) {
                return existing;
            }
            cached.remove(key);
        }
        BlockPos center = building.hasSiteChest
                ? new BlockPos(building.siteChestX, building.siteChestY, building.siteChestZ)
                : building.corePos();
        Set<Container> siteContainers = Collections.newSetFromMap(new IdentityHashMap<>());
        siteContainers.addAll(TownStorage.siteContainers(level, building));
        SupplySource best = null;
        double bestDistance = Double.MAX_VALUE;
        int radius = 24;
        for (BlockPos raw : BlockPos.betweenClosed(center.offset(-radius, -8, -radius),
                center.offset(radius, 12, radius))) {
            BlockPos pos = raw.immutable();
            if (!level.isLoaded(pos) || !level.hasChunkAt(pos)) {
                continue;
            }
            if (!(level.getBlockEntity(pos) instanceof Container container)
                    || siteContainers.contains(container)
                    || TownStorage.count(List.of(container), itemId) <= 0) {
                continue;
            }
            double distance = pos.distSqr(supplier.feet());
            if (distance < bestDistance) {
                bestDistance = distance;
                best = new SupplySource(container, pos);
            }
        }
        if (best != null) {
            cached.put(key, best.pos);
        }
        return best;
    }

    private static SupplySource supplySourceAt(ServerLevel level, BuildingInstance building,
                                               BlockPos pos, String itemId) {
        if (!level.isLoaded(pos) || !level.hasChunkAt(pos)) {
            return null;
        }
        if (!(level.getBlockEntity(pos) instanceof Container container)) {
            return null;
        }
        for (Container site : TownStorage.siteContainers(level, building)) {
            if (site == container) {
                return null;
            }
        }
        return TownStorage.count(List.of(container), itemId) > 0
                ? new SupplySource(container, pos.immutable()) : null;
    }

    private static void forgetSupplySource(ServerLevel level, BuildingInstance building, String itemId) {
        Map<String, BlockPos> cached = CREW_SOURCES.get(level);
        if (cached != null) {
            cached.remove(building.id + "|" + itemId);
        }
    }

    private record SupplySource(Container container, BlockPos pos) {
    }

    private static final class CrewStepSite implements NewTownBrain.Site {
        private final ServerLevel level;
        private final Town town;
        private final BuildingInstance building;
        private final TownStructures.BuildTarget target;
        private final int stepIndex;
        private final NewTownCrew.Board board;
        private final LiveSite delegate;

        private CrewStepSite(ServerLevel level, Town town, BuildingInstance building,
                             TownStructures.BuildTarget target, int stepIndex, NewTownCrew.Board board) {
            this.level = level;
            this.town = town;
            this.building = building;
            this.target = target;
            this.stepIndex = stepIndex;
            this.board = board;
            this.delegate = new LiveSite(level, town, building, target);
        }

        @Override
        public String id() {
            return building.id + ":crew:" + stepIndex;
        }

        @Override
        public String itemId() {
            return target.itemId();
        }

        @Override
        public int x() {
            return target.pos().getX();
        }

        @Override
        public int y() {
            return target.pos().getY();
        }

        @Override
        public int z() {
            return target.pos().getZ();
        }

        @Override
        public boolean alreadyBuilt() {
            return delegate.alreadyBuilt();
        }

        @Override
        public boolean complete() {
            boolean wasComplete = building.status == BuildingStatus.COMPLETE;
            boolean upgrading = building.status == BuildingStatus.UPGRADING;
            TownStructures.Placement placement = TownStructures.placeTargetAt(level, building, stepIndex, target);
            boolean ok = placement != TownStructures.Placement.BLOCKED;
            if (ok && TownStructures.equivalent(level.getBlockState(target.pos()), target.state())) {
                board.completeStep(stepIndex, placement.name().toLowerCase(java.util.Locale.ROOT),
                        level.getGameTime());
                if (!wasComplete && placement.finished()) {
                    if (upgrading) {
                        TownManager.onBuildingUpgraded(level, town, building);
                    } else {
                        TownManager.onBuildingCompleted(level, town, building, null);
                    }
                }
            }
            return ok;
        }

        @Override
        public boolean inReach(NewTownBrain.Body body) {
            if (!(body instanceof LiveBody live)) return false;
            if (TownStructures.isUpgradeReplaceable(building, target.pos(),
                    level.getBlockState(target.pos()), target.state())) {
                BlockPos feet = live.feet();
                return CitizenBlocks.inReach(live.citizen, target.pos())
                        || CitizenBlocks.couldReach(feet, target.pos(), 0.6D);
            }
            return CitizenBlocks.inReach(live.citizen, target.pos());
        }

        @Override
        public boolean obstructed() {
            return delegate.obstructed();
        }

        @Override
        public boolean cellLocked() {
            return McBuildModule.playerLocked(level, target.pos().getX(), target.pos().getY(), target.pos().getZ());
        }

        @Override
        public boolean canClear(NewTownBrain.Body body, NewTownBrain.Pos cell) {
            return delegate.canClear(body, cell);
        }

        @Override
        public String obstructionDrop() {
            return delegate.obstructionDrop();
        }

        @Override
        public boolean digObstruction() {
            return delegate.digObstruction();
        }
    }

    private static final class LiveBody implements NewTownBrain.Body {
        private UUID observedSite;
        private long observedAt;

        private void noteSite(BuildingInstance site) {
            observedSite = site.id;
            observedAt = level.getGameTime();
        }

        private final ServerLevel level;
        private final CivitasAiRuntime runtime;
        private final CitizenEntity citizen;
        private final String townKey;
        private int goalX = Integer.MIN_VALUE;
        private int goalY;
        private int goalZ;
        private int stuck;
        private BlockPos lastFeet;
        private BlockPos lastWarehouseSource;
        private BlockPos quarryFeet, quarryDepot;
        private long quarrySince, quarryAttempt;
        private final Map<BlockPos, Long> timberRetry = new HashMap<>();
        private NewTownScan.Memory timberMemory;
        private final NewTownScan.Memory caneMemory = NewTownScan.Memory.forage();
        // Flower searches must not restart the timber search for a hoe or
        // composter. Each species also has its own candidates and cooldown.
        private final Map<String, NewTownScan.Memory> flowerSearches = new HashMap<>();
        private NewTownScan.Memory flowerMemory(String item) {
            return flowerSearches.computeIfAbsent(item, ignored -> NewTownScan.Memory.forage());
        }
        private final NewTownScan.Memory leafMemory = new NewTownScan.Memory();
        private int clayColumn;
        private long clayRetry;
        private BlockPos clayTarget;
        private long clayDeadline;
        private final FoundingKelp kelp = new FoundingKelp();
        private final FoundingKelp rationKelp = new FoundingKelp();
        private final LanternHandoff lanternHandoff = new LanternHandoff();
        private int forageReserve = -1;
        private long forageAfter;
        private long plotRetry;
        private long gardenRetry;
        private final NewTownScan.Memory grassMemory = NewTownScan.Memory.forage();
        private final NewTownScan.Memory compostLeaves = new NewTownScan.Memory();
        private long pruneAfter;
        private int pruned;
        private boolean needsComposterSlabs;
        private boolean shortOfCompost;
        @Override public boolean shortOfCompost() { return shortOfCompost; }
        @Override public boolean inWater() { return citizen.isInWater(); }
        @Override public boolean hasSiteCompost(String site) {
            var data = LiveGrove.plotData(this);
            return count(LiveGrove.LILAC) > 0 && data.getBoolean("civitas_compost_lilac_" + site)
                    || FoundingKelp.held(data, site, count(FoundingKelp.ITEM)) > 0;
        }
        @Override public int liveCrops(String site) {
            int planted = 0;
            for (long packed : LiveGrove.plotData(this).getLongArray("civitas_seed_plot_" + site)) {
                var soil = BlockPos.of(packed);
                if (level.isLoaded(soil) && level.getBlockState(soil).is(Blocks.FARMLAND)
                        && level.getBlockState(soil.above()).is(Blocks.WHEAT)) planted++;
            }
            return planted;
        }

        @Override public boolean needsComposterSlabs() { return needsComposterSlabs; }
        private long tintUntil;
        private String timberItem;
        private BlockPos timberGoal;
        private BlockPos planting;
        private long plantRetry;
        private long spruceRequestUntil;
        private long nextStonecutterCheck;
        private String birchRequest;
        private int fuelGoal;
        private String fuelSite;
        private long fuelUntil;
        @Override public int missingSticks(String site) {
            return site.equals(fuelSite) && level.getGameTime() < fuelUntil
                    ? Math.max(0, fuelGoal - count("minecraft:stick")) : 0;
        }
        private long birchUntil;
        @Override public boolean needsBirchFuel(String site) {
            return site.equals(birchRequest) && level.getGameTime() < birchUntil;
        }
        @Override public boolean seekingSpruce() { return level.getGameTime() < spruceRequestUntil; }
        private boolean homebound;
        private long nextBedCheck;
        private long leaveHomeUntil;
        private BlockPos homeExit;
        private BlockPos fenceRetreat;
        private BuildingInstance fenceYard;
        private long retreatUntil;

        // Under a low eave the feet cell can cross the lip of a fence while
        // the body is still supported by the adjacent yard, half a step lower.
        private boolean leaveFenceEdge(Town town, long now) {
            if (citizen.isSleeping() || citizen.isPassenger()) return false;
            BlockPos here = feet();
            if (citizen.caughtBetweenFences()) {
                var corner = BlockPos.containing(Math.rint(citizen.getX()), citizen.getY(), Math.rint(citizen.getZ()));
                for (var dir : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                    for (int side = -1; side <= 0; side++) {
                        var exit = dir.getStepX() != 0 ? corner.offset(dir.getStepX() > 0 ? 1 : -2, 0, side)
                                : corner.offset(side, 0, dir.getStepZ() > 0 ? 1 : -2);
                        if (!McNavPassage.canStand(level, exit)) continue;
                        fenceRetreat = exit;
                        retreatUntil = now + 30;
                        citizen.getNavigation().stop();
                        citizen.getMoveControl().setWantedPosition(exit.getX() + 0.5, exit.getY(), exit.getZ() + 0.5, 0.55);
                        activity("走出栅栏夹角");
                        return true;
                    }
                }
            }
            if (now >= retreatUntil) {
                fenceRetreat = null;
                fenceYard = null;
            }
            if (fenceYard == null && level.getBlockState(here.below()).getBlock() instanceof FenceBlock
                    && citizen.getY() - here.getY() < 0.2) {
                for (var yard : town.buildings.values()) {
                    if (!residentialSite(yard) || !yard.isOperational()) continue;
                    for (var dir : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                        BlockPos inside = here.relative(dir);
                        if (!yard.contains(inside) || !McNavPassage.canStand(level, inside)
                                || !citizen.getBoundingBox().intersects(new AABB(inside))) continue;
                        fenceRetreat = inside;
                        fenceYard = yard;
                        retreatUntil = now + 140;
                        break;
                    }
                    if (fenceYard != null) break;
                }
            }
            if (fenceRetreat != null) {
                double x = fenceRetreat.getX() + 0.5, z = fenceRetreat.getZ() + 0.5;
                if (citizen.distanceToSqr(x, fenceRetreat.getY(), z) > 0.06) {
                    citizen.getNavigation().stop();
                    citizen.getMoveControl().setWantedPosition(x, fenceRetreat.getY(), z, 0.55);
                    activity("退回院内");
                    return true;
                }
                fenceRetreat = null;
            }
            if (fenceYard == null) return false;
            if (routeThroughGate(fenceYard, false)) {
                activity("绕行院门");
                return true;
            }
            fenceYard = null;
            return false;
        }
        private long compostRetry;
        private int plotSurvey;
        private net.minecraft.world.entity.item.ItemEntity fallenSeed;
        private long seedScan, seedDeadline, seedPath;
        private BlockPos timberStand;
        private long timberUntil;
        private long nextFarmTick;
        private long nextFoodTick;
        private final FoundingCampfire campfire = new FoundingCampfire();
        private BlockPos leaveHearth;
        private long leaveHearthUntil;
        private boolean seekingMeal;
        private String foodWait;
        private boolean farmTrip;
        private BlockPos pickupBox;
        private BlockPos pickupStand;
        private long pickupRetry;
        private int mineGoal;
        private boolean mineReturning;
        private long lastDig;
        private long bindingShortageSince = -1;
        private final OakWait oakWait = new OakWait();
        private long foundationWait, lastFoundationSearch = -21;
        private boolean toolPreparationActive;
        private boolean toolPreparationUnavailable;
        private BlockPos toolWorkbench;
        private BlockPos toolContainer;
        private BlockPos bakerySourcePos;
        private long bakerySourceStallSince;
        private boolean bakerySourceStallSinceReached;
        private int bakerySourceRetries;
        private BlockPos bakeryPickupBox;
        private BlockPos bakeryPickupStand;
        private long bakeryPickupRetry;
        private BlockPos failedMoveWork;
        private long failedMoveUntil;
        private final Map<BlockPos, ReachCache> reachCache = new HashMap<>();

        private LiveBody(ServerLevel level, CivitasAiRuntime runtime, CitizenEntity citizen, String townKey) {
            this.level = level;
            this.runtime = runtime;
            this.citizen = citizen;
            this.townKey = townKey;
        }

        @Override
        public String id() {
            return citizen.getStringUUID();
        }

        @Override
        public String job() {
            return citizen.jobId() == null ? "" : citizen.jobId();
        }

        @Override
        public int x() {
            return citizen.blockPosition().getX();
        }

        @Override
        public int y() {
            return citizen.blockPosition().getY();
        }

        @Override
        public int z() {
            return citizen.blockPosition().getZ();
        }

        @Override
        public int count(String itemId) {
            return citizen.countItem(itemId);
        }

        @Override
        public void give(String itemId, int count) {
            net.minecraft.resources.ResourceLocation id = net.minecraft.resources.ResourceLocation.tryParse(itemId);
            var item = id == null ? null : net.minecraft.core.registries.BuiltInRegistries.ITEM.get(id);
            if (item == null || item == Items.AIR || count <= 0) {
                return;
            }
            // A transfer may cover several slots (water buckets, beds, tools).
            // SimpleContainer.addItem can clamp an oversized stack to one slot.
            var stack = new ItemStack(item, count);
            int remaining = TownStorage.insertIntoInventory(citizen.inventory(), stack);
            while (remaining > 0) {
                int n = Math.min(remaining, stack.getMaxStackSize());
                net.minecraft.world.level.block.Block.popResource(level, citizen.blockPosition().above(), stack.copyWithCount(n));
                remaining -= n;
            }
        }

        @Override
        public boolean take(String itemId, int count) {
            return !citizen.removeItem(itemId, count).isEmpty();
        }

        @Override
        public void approachDepot(NewTownBrain.Depot depot) {
            var box = new BlockPos(depot.x(), depot.y(), depot.z());
            if (count("minecraft:gravel") > 0 && leaveQuarry(box)) return;
            if (feet().distSqr(box) > 32 * 32) approachWarehouse(box, level.getGameTime());
            else moveTo(depot.x(), depot.y(), depot.z());
        }

        // An incoming path can drop two blocks into the gravel pit. Only cut
        // a single exposed step after a stalled return and a failed path probe.
        private boolean leaveQuarry(BlockPos box) {
            long now = level.getGameTime();
            var from = feet();
            if (!box.equals(quarryDepot) || !from.equals(quarryFeet) || now - quarryAttempt > 40) {
                quarryDepot = box;
                quarryFeet = from.immutable();
                quarrySince = now;
            }
            quarryAttempt = now;
            if (now - quarrySince < 100 || !citizen.onGround()) return false;
            quarrySince = now;
            var town = citizen.town();
            if (town == null || !level.isLoaded(box) || !level.getBlockState(from.above(2)).isAir()
                    || hasReachableApproach(box)) return false;
            for (var dir : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                BlockPos step = from.relative(dir).above();
                BlockPos exit = step.relative(dir).above();
                if (exit.distSqr(box) >= from.distSqr(box) || !level.isLoaded(exit)
                        || !level.getBlockState(step.below()).is(Blocks.GRAVEL)
                        || !level.getBlockState(step.above()).isAir() || !level.getBlockState(step.above(2)).isAir()
                        || !McNavPassage.canStand(level, exit)
                        || !LiveGrove.surface(level, town, town.center, step, "minecraft:gravel")
                        || town.proposals.values().stream().anyMatch(p -> p.type() == null
                            || LiveGrove.nearPlot(step, p.originX, p.originZ, p.type().rotateSize(p.facing)))) continue;
                if (CitizenBlocks.destroy(level, citizen, step)) {
                    Civitas.LOGGER.info("Gravel return step {} worker={} depot={}", step, id(), box);
                    citizen.getNavigation().stop();
                    failedMoveWork = null;
                    moveToStand(exit);
                    return true;
                }
            }
            return false;
        }

        @Override
        public boolean atDepot(NewTownBrain.Depot depot) {
            return depot != null && CitizenBlocks.inReach(citizen,
                    new BlockPos(depot.x(), depot.y(), depot.z()));
        }

        @Override
        public int emptySlots() {
            int empty = 0;
            for (int i = 0; i < citizen.inventory().getContainerSize(); i++) {
                if (citizen.inventory().getItem(i).isEmpty()) {
                    empty++;
                }
            }
            return empty;
        }

        boolean needsRelief() {
            if (emptySlots() > 1) {
                return false;
            }
            Town town = TownSavedData.get(level.getServer()).byId(java.util.UUID.fromString(townKey));
            if (town == null) {
                return false;
            }
            for (int i = 0; i < citizen.inventory().getContainerSize(); i++) {
                ItemStack stack = citizen.inventory().getItem(i);
                if (depositableSurplus(town, stack)) {
                    return true;
                }
            }
            return false;
        }

        /**
         * Once the pad is ready to backfill, stay on that job. Holding fill keeps
         * dirt; having an empty slot prefers fetching fill over a warehouse dump
         * walk that used to strand builders in the roadside ditch.
         */
        boolean shouldDeferReliefForFill() {
            Town town = TownSavedData.get(level.getServer()).byId(java.util.UUID.fromString(townKey));
            if (town == null || !siteReadyToBackfill(town)) {
                return false;
            }
            if (count(NewTownBrain.DIRT) > 0 || count(NewTownBrain.COBBLE) > 0
                    || count("minecraft:coarse_dirt") > 0 || count("minecraft:grass_block") > 0) {
                return true;
            }
            return emptySlots() > 0;
        }

        @Override
        public int roomFor(String itemId) {
            net.minecraft.resources.ResourceLocation id = net.minecraft.resources.ResourceLocation.tryParse(itemId);
            var item = id == null ? null : net.minecraft.core.registries.BuiltInRegistries.ITEM.get(id);
            if (item == null) {
                return 0;
            }
            var incoming = new ItemStack(item);
            if (incoming.isEmpty()) return 0;
            int room = 0;
            for (int i = 0; i < citizen.inventory().getContainerSize(); i++) {
                ItemStack stack = citizen.inventory().getItem(i);
                if (stack.isEmpty()) {
                    room += incoming.getMaxStackSize();
                } else if (ItemStack.isSameItemSameComponents(stack, incoming)) {
                    room += Math.max(0, stack.getMaxStackSize() - stack.getCount());
                }
            }
            return room;
        }

        @Override
        public boolean relieveCargo() {
            Town town = TownSavedData.get(level.getServer()).byId(java.util.UUID.fromString(townKey));
            if (town == null) {
                return false;
            }
            List<Container> warehouse = TownStorage.warehouseContainers(level, town);
            if (warehouse.isEmpty()) {
                return false;
            }
            BlockPos box = null;
            for (Container container : warehouse) {
                if (container instanceof net.minecraft.world.level.block.entity.BlockEntity entity) {
                    box = entity.getBlockPos();
                    break;
                }
            }
            BlockPos nearest = null;
            BlockPos approach = null;
            double best = Double.MAX_VALUE;
            boolean reachable = false;
            for (Container container : warehouse) {
                if (!(container instanceof net.minecraft.world.level.block.entity.BlockEntity entity)) {
                    continue;
                }
                BlockPos pos = entity.getBlockPos();
                if (CitizenBlocks.inReach(citizen, pos)) {
                    reachable = true;
                    nearest = pos;
                    break;
                }
                BlockPos stand = reachableApproach(pos);
                if (stand == null) {
                    continue;
                }
                double dist = citizen.distanceToSqr(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5);
                if (dist < best) {
                    best = dist;
                    nearest = pos;
                    approach = stand;
                }
            }
            if (nearest == null) {
                for (Container container : warehouse) {
                    if (!(container instanceof net.minecraft.world.level.block.entity.BlockEntity entity)) {
                        continue;
                    }
                    BlockPos pos = entity.getBlockPos();
                    double dist = citizen.distanceToSqr(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5);
                    if (nearest == null || dist < best) {
                        best = dist;
                        nearest = pos;
                    }
                }
            }
            if (nearest == null) {
                return false;
            }
            if (!reachable) {
                activity("交回仓库余料");
                BlockPos feet = feet();
                if (!McNavPassage.canStand(level, feet)) {
                    for (BlockPos side : new BlockPos[]{feet.north(), feet.south(), feet.east(), feet.west(),
                            feet.above(), feet.north().above(), feet.south().above(), feet.east().above(), feet.west().above()}) {
                        if (McNavPassage.canStand(level, side)) {
                            moveToStand(side);
                            return true;
                        }
                    }
                }
                // Leave a gappy construction pad by the yard entrance before the
                // long warehouse approach, otherwise pathing dies inside the holes.
                for (BuildingInstance site : town.buildings.values()) {
                    if (site == null || site.status == null || !site.status.underWorks()
                            || site.placedSteps > 0 || !site.contains(feet)) {
                        continue;
                    }
                    BlockPos gate = SitePlots.outsideEntrance(site);
                    if (gate != null && feet.distSqr(gate) > 16) {
                        int top = TownStructures.terrainTop(level, gate.getX(), gate.getZ());
                        moveTo(gate.getX(), Math.max(top, site.originY), gate.getZ());
                        return true;
                    }
                }
                if (approach != null) {
                    moveToStand(approach);
                } else {
                    approachWarehouse(nearest, level.getGameTime());
                    if (pickupStand == null) {
                        moveTo(nearest.getX(), nearest.getY(), nearest.getZ());
                    }
                }
                return true;
            }
            boolean moved = false;
            int keptDirt = 0;
            int keptCobble = 0;
            boolean leveling = siteNeedsFill(town);
            for (int i = 0; i < citizen.inventory().getContainerSize(); i++) {
                ItemStack stack = citizen.inventory().getItem(i);
                if (!depositableSurplus(town, stack)) {
                    continue;
                }
                String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
                int keep = 0;
                if (leveling && ("minecraft:dirt".equals(id) || "minecraft:grass_block".equals(id)
                        || "minecraft:coarse_dirt".equals(id))) {
                    keep = Math.max(0, 16 - keptDirt);
                    keptDirt += Math.min(keep, stack.getCount());
                } else if (leveling && "minecraft:cobblestone".equals(id)) {
                    keep = Math.max(0, 16 - keptCobble);
                    keptCobble += Math.min(keep, stack.getCount());
                }
                int extra = stack.getCount() - keep;
                if (extra <= 0) {
                    continue;
                }
                ItemStack offer = stack.copyWithCount(extra);
                int left = TownStorage.insert(warehouse, offer);
                int stored = extra - left;
                if (stored > 0) {
                    stack.shrink(stored);
                    moved = true;
                }
            }
            if (moved) {
                citizen.inventory().setChanged();
                activity("交回仓库余料");
            }
            return moved;
        }

        private boolean depositableSurplus(Town town, ItemStack stack) {
            if (stack == null || stack.isEmpty() || TownStorage.isReserved(stack)) {
                return false;
            }
            if (keptToolOrFood(stack) || keptForTask(town, stack)) {
                return false;
            }
            return true;
        }

        private boolean keptToolOrFood(ItemStack stack) {
            Item item = stack.getItem();
            if (item instanceof DiggerItem || item instanceof HoeItem || item instanceof AxeItem
                    || item instanceof PickaxeItem || stack.is(Items.SHEARS)) {
                return true;
            }
            return CitizenBlocks.edible(stack);
        }

        private boolean keptForTask(Town town, ItemStack stack) {
            String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            String job = job();
            if (job.contains("farmer") && (id.equals("minecraft:wheat_seeds") || id.equals("minecraft:carrot")
                    || id.endsWith("_hoe"))) {
                return true;
            }
            for (BuildingInstance building : town.buildings.values()) {
                if (building == null || building.status == null || !building.status.underWorks()) {
                    continue;
                }
                TownStructures.BuildTarget target = TownStructures.currentBuildTarget(building);
                if (target != null && id.equals(target.itemId())) {
                    return job.contains("builder") || job.contains("hauler");
                }
            }
            return false;
        }

        private boolean siteNeedsFill(Town town) {
            for (BuildingInstance building : town.buildings.values()) {
                if (building != null && building.status != null && building.status.underWorks()
                        && building.placedSteps == 0) {
                    return true;
                }
            }
            return false;
        }

        /**
         * True when an under-works pad still has holes and no remaining terrace solids.
         * Deferred high canopy (above originY+3) does not block backfill — survey skips
         * those cells until the pad can support climbing.
         */
        private boolean siteReadyToBackfill(Town town) {
            for (BuildingInstance building : town.buildings.values()) {
                if (building == null || building.status == null || !building.status.underWorks()
                        || building.placedSteps != 0 || !BuildingType.isKind(building.typeId, "farm")) {
                    continue;
                }
                int[] size = building.footprint();
                boolean hole = false;
                for (int x = 0; x < size[0]; x++) {
                    for (int z = 0; z < size[1]; z++) {
                        BlockPos column = new BlockPos(building.originX + x, building.originY, building.originZ + z);
                        if (!level.hasChunkAt(column)) {
                            continue;
                        }
                        if (level.getBlockState(column.below()).canBeReplaced()) {
                            hole = true;
                        }
                        // Match Survey's terrace window so deferred canopy is ignored.
                        for (int y = 0; y <= 3; y++) {
                            BlockPos pos = column.above(y);
                            BlockState state = level.getBlockState(pos);
                            if (state.isAir() || state.canBeReplaced() || foreignTownBuilding(town, building, pos)
                                    || protectedBlock(town, building, pos, state)) {
                                continue;
                            }
                            if (!McBuildModule.playerLocked(level, pos.getX(), pos.getY(), pos.getZ())) {
                                return false;
                            }
                        }
                    }
                }
                if (hole) {
                    return true;
                }
            }
            return false;
        }

        private BlockPos feet() {
            return citizen.blockPosition();
        }

        @Override
        public void approachRecipient(NewTownBrain.Body other) {
            var recipient = new BlockPos(other.x(), other.y(), other.z());
            if (feet().distSqr(recipient) > 100) {
                moveTo(other.x(), other.y(), other.z());
                return;
            }
            if (level.getGameTime() < handoffRetry && recipient.equals(handoffGoal)) return;
            handoffRetry = level.getGameTime() + 15;
            handoffGoal = recipient;
            var candidates = new ArrayList<BlockPos>();
            for (var cell : BlockPos.betweenClosed(recipient.offset(-2, -1, -2), recipient.offset(2, 1, 2))) {
                if (!cell.equals(recipient) && level.isLoaded(cell) && McNavPassage.canStand(level, cell)
                        && CitizenBlocks.clearSight(level, cell, recipient, citizen)) candidates.add(cell.immutable());
            }
            candidates.sort(Comparator.comparingDouble(p -> p.distSqr(feet())));
            for (var cell : candidates) {
                if (canReachStand(cell)) {
                    moveToStand(cell);
                    return;
                }
            }
            moveTo(other.x(), other.y(), other.z());
        }

        private long handoffRetry;
        private BlockPos handoffGoal;

        @Override
        public void moveTo(int x, int y, int z) {
            BlockPos work = new BlockPos(x, y, z);
            if (LUMBERJACK_JOB.equals(job()) && routeThroughLumberGate(work)) {
                return;
            }
            long now = level.getGameTime();
            if (work.equals(failedMoveWork) && now < failedMoveUntil) {
                return;
            }
            BlockPos approach = approachStand(work);
            if (approach == null && level.getBlockState(work).is(BlockTags.LOGS)) {
                approach = reachableApproach(work, null, -5, -3);
            }
            if (approach == null && !level.getBlockState(work).isAir()) {
                // An in-place upgrade replaces an existing solid block. The
                // worker must approach the cell above or beside it instead of
                // asking navigation to stand inside the old block.
                approach = approachStand(work.above());
            }
            if (approach == null && !level.getBlockState(work).isAir()) {
                // Upper-storey targets have no floor yet. Reach them from a
                // standable neighbour two blocks away (for example the wall
                // top), the same true-reach allowance used by Site.inReach.
                approach = upgradeUpperStand(work);
            }
            if (approach == null && work.getY() > feet().getY() + 3) {
                BlockPos climb = null;
                for (BlockPos stand : BlockPos.betweenClosed(feet().offset(-5, 0, -5), feet().offset(5, 4, 5))) {
                    if (!McNavPassage.canStand(level, stand) || stand.getY() <= feet().getY()) {
                        continue;
                    }
                    if (climb == null || stand.distSqr(work) < climb.distSqr(work)) {
                        climb = stand.immutable();
                    }
                }
                if (climb != null) {
                    approach = climb;
                }
            }
            if (approach == null && !level.getBlockState(work).isAir()) {
                // High farm canopy and hillside clutter can lack a reach stand
                // from the current terrace. Walk toward the column on this floor
                // instead of freezing until a later survey picks another cell.
                BlockPos column = new BlockPos(work.getX(), feet().getY(), work.getZ());
                if (!column.equals(feet())) {
                    approach = reachableApproach(column, null, -2, 3, true);
                    if (approach == null) {
                        citizen.getNavigation().moveTo(work.getX() + 0.5D, feet().getY(), work.getZ() + 0.5D, 0.5D);
                        failedMoveWork = work.immutable();
                        failedMoveUntil = now + 20L;
                        return;
                    }
                }
            }
            // Open fill cells (farm pad holes) are not standable. Path beside them
            // or along this floor toward the column instead of parking for 20 ticks.
            if (approach == null && (level.getBlockState(work).isAir() || level.getBlockState(work).canBeReplaced())) {
                BlockPos beside = null;
                for (net.minecraft.core.Direction dir : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                    for (int dy = 0; dy <= 2; dy++) {
                        BlockPos stand = work.relative(dir).above(dy);
                        if (!McNavPassage.canStand(level, stand)
                                || !CitizenBlocks.couldReach(stand, work, 0.6D)) {
                            continue;
                        }
                        if (beside == null || stand.distSqr(feet()) < beside.distSqr(feet())) {
                            beside = stand.immutable();
                        }
                    }
                }
                if (beside != null) {
                    approach = reachableApproach(beside, null, -2, 3, true);
                    if (approach == null) {
                        approach = beside;
                    }
                }
                if (approach == null) {
                    // Prefer the work floor / local surface when the cell sits
                    // above the worker. Aiming at feet Y drives the path into
                    // solid ground under an unfinished warehouse wall and the
                    // carrier thrash-loops 赶往工地 without ever climbing.
                    int columnY = feet().getY();
                    if (work.getY() > columnY + 1) {
                        int surface = TownStructures.terrainTop(level, work.getX(), work.getZ());
                        columnY = Math.max(columnY, Math.min(work.getY(), Math.max(surface, work.getY() - 1)));
                    }
                    BlockPos column = new BlockPos(work.getX(), columnY, work.getZ());
                    if (!column.equals(feet())) {
                        approach = reachableApproach(column, null, -2, 3, true);
                        if (approach == null) {
                            citizen.getNavigation().moveTo(work.getX() + 0.5D, columnY, work.getZ() + 0.5D, 0.5D);
                            failedMoveWork = work.immutable();
                            failedMoveUntil = now + 20L;
                            return;
                        }
                    }
                }
            }
            if (approach != null) {
                failedMoveWork = null;
                moveToStand(approach);
            } else {
                // A missing route can stay missing while a temporary access is
                // being planned or supplied. Re-running several PathNavigation
                // searches every tick only degrades server MSPT.
                failedMoveWork = work.immutable();
                failedMoveUntil = now + 20L;
            }
        }

        /**
         * Upgrade-only upper-storey reach. Unlike approachStand, the chosen
         * stand is not required to have line of sight to the target; the real
         * placement still verifies the world block and charge happens only
         * after it succeeds.
         */
        private BlockPos upgradeUpperStand(BlockPos work) {
            BlockPos feet = citizen.blockPosition();
            if (CitizenBlocks.inReach(citizen, work)) {
                return feet;
            }
            if (!(citizen.onGround() || citizen.isInWater() || citizen.isInLava())) {
                return null;
            }
            LinkedHashSet<BlockPos> candidates = new LinkedHashSet<>();
            BlockPos farthest = null;
            int farthestDistance = -1;
            for (int dy = -2; dy <= 2; dy++) {
                for (int dx = -2; dx <= 2; dx++) {
                    for (int dz = -2; dz <= 2; dz++) {
                        BlockPos candidate = work.offset(dx, dy, dz);
                        if (candidate.equals(feet) || candidate.equals(work)
                                || !McNavPassage.canStand(level, candidate)
                                || !CitizenBlocks.couldReach(candidate, work, 0.6D)) {
                            continue;
                        }
                        candidates.add(candidate.immutable());
                        int distance = Math.abs(candidate.getX() - feet.getX())
                                + Math.abs(candidate.getZ() - feet.getZ());
                        if (distance > farthestDistance) {
                            farthestDistance = distance;
                            farthest = candidate;
                        }
                    }
                }
            }
            if (candidates.isEmpty()) return null;
            ensurePathRange(farthest);
            var path = citizen.getNavigation().createPath(candidates, 0);
            BlockPos end = path == null || path.getEndNode() == null ? null : path.getEndNode().asBlockPos();
            return candidates.contains(end) ? end : null;
        }

        // From a raised torch base the fence top is only half a step up.
        // Clear the ring before retargeting: from the opening itself vanilla
        // can still turn back into the yard to reach an outside job.
        private boolean routeThroughLumberGate(BlockPos work) {
            Town town = citizen.town();
            BuildingInstance camp = town == null ? null : town.lumberCamp();
            if (camp == null || !camp.isOperational() || camp.blueprintVersion < 23) {
                return false;
            }
            return routeThroughGate(camp, camp.contains(work));
        }

        private boolean roundHallCorner(BuildingInstance hall, BlockPos destination) {
            var point = hallFrontTurn(SitePlots.outsideEntrance(hall), TownStructures.doorFacing(hall.facing),
                    hall.originX, hall.originZ, hall.footprint(), feet(), destination);
            if (point == null) return false;
            if (!level.hasChunkAt(point)) return false;
            var corner = point.atY(TownStructures.surfaceY(level, point.getX(), point.getZ()));
            var navigation = citizen.getNavigation();
            if (!navigation.isDone() && corner.equals(navigation.getTargetPos())) return true;
            if (!canReachStand(corner)) return false;
            moveToStand(corner);
            return true;
        }

        private boolean routeThroughGate(BuildingInstance camp, boolean entering) {
            if (entering == camp.contains(feet()) && !SitePlots.isEntrance(camp, x(), z())) {
                return false;
            }
            var outward = TownStructures.doorFacing(camp.facing);
            var travel = entering ? outward.getOpposite() : outward;
            BlockPos gapBase = SitePlots.perimeterEntrance(camp);
            BlockPos sideBase = gapBase.relative(outward.getClockWise());
            List<BlockPos[]> openings = new ArrayList<>();
            // Building floors and the surrounding terrain can differ by one
            // layer after site levelling. Try the established +1 opening
            // first, then nearby walk levels so a legal fence gap is not
            // rejected just because its feet Y differs from the door block.
            for (int dy : new int[]{1, 2, 0, 3, -1}) {
                for (BlockPos base : List.of(gapBase, sideBase)) {
                    BlockPos opening = base.above(dy);
                    BlockPos beyond = opening.relative(travel);
                    openings.add(new BlockPos[]{opening, beyond});
                    if (!entering && residentialSite(camp)) {
                        // The path outside the fence may descend below the levelled plot.
                        openings.add(new BlockPos[]{opening, beyond.below()});
                        openings.add(new BlockPos[]{opening, beyond.above()});
                    }
                }
            }
            var navigation = citizen.getNavigation();
            if (!navigation.isDone()) {
                BlockPos active = navigation.getPath().getTarget();
                for (BlockPos[] pair : openings) {
                    if (pair[1].equals(active) && McNavPassage.canStand(level, pair[0])
                            && McNavPassage.canStand(level, pair[1])) {
                        return true;
                    }
                }
                navigation.stop();
            }
            for (BlockPos[] pair : openings) {
                BlockPos opening = pair[0];
                BlockPos beyond = pair[1];
                if (McNavPassage.canStand(level, opening) && canReachStand(beyond)) {
                    if (!entering && residentialSite(camp)) homeExit = beyond;
                    moveToStand(beyond);
                    break;
                }
            }
            // A blocked opening must not fall back to a direct route over the fence.
            return true;
        }

        /** Moves to an already validated stand (used for the one-step side shuffle). */
        private void moveToStand(BlockPos standPos) {
            int x = standPos.getX();
            int y = standPos.getY();
            int z = standPos.getZ();
            BlockPos feet = citizen.blockPosition();
            int horizontal = Math.max(Math.abs(x - feet.getX()), Math.abs(z - feet.getZ()));
            boolean liquid = citizen.isInWater() || citizen.isInLava();
            boolean climbing = citizen.onClimbable();
            double speed = McNavPace.speed(horizontal, climbing, liquid, citizen.hunger(), citizen.energy());
            citizen.setSprinting(McNavPace.sprint(horizontal, climbing, liquid, citizen.hunger(), citizen.energy()));
            ensurePathRange(standPos);
            boolean sameGoal = goalX == x && goalY == y && goalZ == z;
            if (sameGoal && !citizen.getNavigation().isDone()
                    && standPos.equals(citizen.getNavigation().getTargetPos())) {
                // Let PathNavigation steer around door edges and corners;
                // resetting/nudging an active path every few ticks wedges the
                // citizen in one-block openings. McNavModule owns active-path stall timing.
                return;
            }
            if (sameGoal && feet.equals(lastFeet)) {
                stuck++;
            } else {
                stuck = 0;
            }
            lastFeet = feet.immutable();
            if (stuck >= 20) {
                nudge(feet);
                stuck = 0;
                return;
            }
            goalX = x;
            goalY = y;
            goalZ = z;
            ClaimToken token = new ClaimToken("new-town-" + townKey, citizen.getStringUUID(),
                    1L, 0L, 1_000_000_000L, ControlMode.NEW);
            StandPoint stand = new StandPoint(level.dimension().location().toString(), new GridPos(x, y, z));
            McNavControl.Drive drive = McNavModule.requestMove(level, runtime, citizen, token, stand, speed);
            if (drive != McNavControl.Drive.ACCEPTED) {
                citizen.getNavigation().moveTo(x + 0.5D, y, z + 0.5D, speed);
            }
        }

        /** The requested coordinates are a work cell; never stand inside the cell being built. */
        private BlockPos approachStand(BlockPos work) {
            // One multi-goal path search replaces up to hundreds of individual
            // createPath calls and never returns a candidate that navigation
            // could not actually reach.
            return reachableApproach(work);
        }

        boolean canReachWorkCached(BlockPos work, long now, long leaseTicks) {
            if (work == null) {
                return false;
            }
            BlockPos key = work.immutable();
            ReachCache cached = reachCache.get(key);
            if (cached != null && now < cached.until) {
                return cached.reachable;
            }
            boolean reachable = hasReachableApproach(key);
            if (reachCache.size() >= REACH_CACHE_ENTRIES) {
                reachCache.clear();
            }
            reachCache.put(key, new ReachCache(now + Math.max(1L, leaseTicks), reachable));
            return reachable;
        }

        private void forgetReach(BlockPos work) {
            if (work != null) {
                reachCache.remove(work.immutable());
            }
        }

        private boolean mendEntrance(BuildingInstance host, McSettleSession session) {
            if (!host.isOperational() || !BuildingType.isKind(host.typeId, "town_hall")) return false;
            var gate = SitePlots.perimeterEntrance(host);
            var out = TownStructures.doorFacing(host.facing);
            var base = feet().relative(out.getOpposite());
            if (!level.isLoaded(base)) return false;
            var step = level.getBlockState(base).isAir() ? base : base.above();
            if (!SitePlots.isEntrance(host, step.getX(), step.getZ()) || Math.abs(step.getY() - gate.getY()) > 4
                    || !level.isLoaded(step) || !CitizenBlocks.inReach(citizen, step)) return false;
            var landing = step.relative(out.getOpposite()).above(2);
            if (step.getY() > feet().getY()) {
                var side = step.relative(out.getClockWise());
                if (!canReachStand(side) && !canReachStand(step.relative(out.getCounterClockWise()))) return false;
            }
            if (!level.isLoaded(landing) || !McNavPassage.canStand(level, landing)
                    || !level.getBlockState(step.below()).isFaceSturdy(level, step.below(), net.minecraft.core.Direction.UP)
                    || level.getBlockState(step.below()).hasBlockEntity()
                    || !level.getEntitiesOfClass(LivingEntity.class, new AABB(step)).isEmpty()) return false;
            for (int dy = -1; dy <= 2; dy++) {
                var p = step.above(dy);
                if ((dy >= 0 && !level.getBlockState(p).isAir())
                        || McBuildModule.playerLocked(level, p.getX(), p.getY(), p.getZ())) return false;
            }
            for (var block : List.of(Blocks.DIRT, Blocks.COARSE_DIRT, Blocks.COBBLESTONE)) {
                String id = itemId(block.asItem());
                if (count(id) == 0) continue;
                if (!NewTownBrain.consumeForSite(session, this, id, 1,
                        () -> CitizenBlocks.place(level, citizen, step, block.defaultBlockState()))) return false;
                pickupRetry = 0;
                activity("修补大厅入口台阶");
                Civitas.LOGGER.info("Hall entrance repaired {} paid={} worker={}", step, id, citizen.getUUID());
                return true;
            }
            activity("大厅入口缺一级台阶，请补泥土或圆石");
            return false;
        }

        private void approachKiln(BlockPos kiln, BuildingInstance host, long now, McSettleSession session) {
            if (citizen.isInWater()) {
                moveToStand(SitePlots.outsideEntrance(host));
                return;
            }
            boolean retry = !kiln.equals(pickupBox) || now >= pickupRetry;
            approachWarehouse(kiln, now);
            if (!retry || pickupStand != null || !citizen.onGround() || host.contains(feet())) return;
            // A short straight-line distance to a furnace behind the perimeter can
            // exhaust the path budget. Route along the outside to the front first.
            var front = SitePlots.outsideEntrance(host);
            if (feet().distSqr(front.atY(feet().getY())) <= 1 && mendEntrance(host, session)) return;
            var edge = TownStructures.doorFacing(host.facing).getAxis() == net.minecraft.core.Direction.Axis.Z
                    ? new BlockPos(feet().getX(), front.getY(), front.getZ())
                    : new BlockPos(front.getX(), front.getY(), feet().getZ());
            for (var point : List.of(SitePlots.gapCell(host), front, edge)) {
                if (!level.hasChunkAt(point)) continue;
                int y = TownStructures.surfaceY(level, point.getX(), point.getZ());
                var via = new BlockPos(point.getX(), y, point.getZ());
                if (feet().distSqr(via) <= 2 || !canReachStand(via)) continue;
                pickupStand = via;
                moveToStand(via);
                Civitas.LOGGER.debug("Kiln detour {} via {} to {}", citizen.getUUID(), via, kiln);
                return;
            }
        }

        private void approachWarehouse(BlockPos work, long now) {
            if (!work.equals(pickupBox) || now >= pickupRetry) {
                if (!citizen.onGround() && !citizen.isInWater() && !citizen.isInLava()) return;
                // The path may finish near a corner where the actual eye ray
                // is occluded even though the cell centre has a clear view.
                // Retry from a different cell, still requiring real reach to withdraw.
                BlockPos failed = work.equals(pickupBox) && citizen.getNavigation().isDone()
                        && pickupStand != null && pickupStand.distSqr(feet()) <= 2 ? pickupStand : null;
                pickupBox = work;
                pickupStand = reachableApproach(work, failed, -2, 2, true);
                if (pickupStand == null && failed != null) pickupStand = reachableApproach(work);
                pickupRetry = now + REACH_CACHE_TICKS;
            }
            if (pickupStand != null) moveToStand(pickupStand);
        }

        private boolean hasReachableApproach(BlockPos work) {
            return reachableApproach(work) != null;
        }

        private BlockPos reachableApproach(BlockPos work) {
            return reachableApproach(work, null);
        }

        private BlockPos reachableApproach(BlockPos work, BlockPos failed) {
            return reachableApproach(work, failed, -2, 2);
        }

        private BlockPos reachableApproach(BlockPos work, BlockPos failed, int minDy, int maxDy) {
            return reachableApproach(work, failed, minDy, maxDy, false);
        }

        private BlockPos reachableApproach(BlockPos work, BlockPos failed, int minDy, int maxDy, boolean allowLeg) {
            return reachableApproach(work, failed, minDy, maxDy, allowLeg, null);
        }

        private BlockPos reachableApproach(BlockPos work, BlockPos failed, int minDy, int maxDy, boolean allowLeg, BlockPos second) {
            if (work == null) {
                return null;
            }
            if (CitizenBlocks.inReach(citizen, work) && (second == null || CitizenBlocks.inReach(citizen, second))) {
                return feet();
            }
            if (!(citizen.onGround() || citizen.isInWater() || citizen.isInLava())) {
                return null;
            }
            BlockPos currentFeet = feet();
            boolean container = level.hasChunkAt(work) && level.getBlockEntity(work) instanceof Container;
            LinkedHashSet<BlockPos> candidates = new LinkedHashSet<>();
            BlockPos farthest = null;
            int farthestDistance = -1;
            for (int dy = minDy; dy <= maxDy; dy++) {
                for (int dx = -4; dx <= 4; dx++) {
                    for (int dz = -4; dz <= 4; dz++) {
                        BlockPos candidate = work.offset(dx, dy, dz);
                        if (candidate.equals(work) || candidate.equals(failed)
                                || second != null && (!CitizenBlocks.couldReach(candidate, second, 0.6D)
                                || !CitizenBlocks.clearSight(level, candidate, second, citizen))
                                || candidate.equals(currentFeet)
                                || !McNavPassage.canStand(level, candidate)
                                // A door is traversable. As a final ground-navigation destination,
                                // however, it can be remapped to the roof above the lintel.
                                || container && level.getBlockState(candidate).getBlock() instanceof DoorBlock
                                || !CitizenBlocks.couldReach(candidate, work, 0.6D)
                                || !CitizenBlocks.clearSight(level, candidate, work, citizen)) {
                            continue;
                        }
                        candidates.add(candidate.immutable());
                        int distance = Math.max(Math.abs(candidate.getX() - citizen.blockPosition().getX()),
                                Math.abs(candidate.getZ() - citizen.blockPosition().getZ()));
                        if (distance > farthestDistance) {
                            farthestDistance = distance;
                            farthest = candidate;
                        }
                    }
                }
            }
            if (candidates.isEmpty()) {
                return null;
            }
            ensurePathRange(farthest);
            var path = citizen.getNavigation().createPath(candidates, 0);
            BlockPos end = path == null || path.getEndNode() == null ? null : path.getEndNode().asBlockPos();
            if (candidates.contains(end)) return end;
            // Only a movement waypoint. Never report a partial path as proof of interaction reach.
            if (allowLeg && end != null && returnLeg(currentFeet, work, end)
                    && level.isLoaded(end) && McNavPassage.canStand(level, end)) {
                Civitas.LOGGER.debug("Supply leg {} via {} to {}", currentFeet, end, work);
                return end;
            }
            return null;
        }

        boolean canReachStand(BlockPos stand) {
            if (stand == null || !McNavPassage.canStand(level, stand)) return false;
            if (stand.equals(citizen.blockPosition())) return true;
            if (!(citizen.onGround() || citizen.isInWater() || citizen.isInLava())) return false;
            return pathEndsAt(stand);
        }

        private boolean pathEndsAt(BlockPos stand) {
            ensurePathRange(stand);
            var path = citizen.getNavigation().createPath(stand, 0);
            return path != null && path.getEndNode() != null
                    && path.getEndNode().asBlockPos().equals(stand);
        }

        private void ensurePathRange(BlockPos target) {
            int horizontal = Math.max(Math.abs(target.getX() - citizen.blockPosition().getX()),
                    Math.abs(target.getZ() - citizen.blockPosition().getZ()));
            if (horizontal > 32) {
                var follow = citizen.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.FOLLOW_RANGE);
                if (follow != null) {
                    double needed = Math.min(128.0D, horizontal + 48.0D);
                    if (follow.getBaseValue() < needed) {
                        follow.setBaseValue(needed);
                    }
                }
            }
        }

        private void nudge(BlockPos feet) {
            citizen.getNavigation().stop();
            citizen.setJumping(false);
            int step = citizen.tickCount % 4;
            int ox = step == 0 ? 1 : step == 1 ? -1 : 0;
            int oz = step == 2 ? 1 : step == 3 ? -1 : 0;
            BlockPos side = feet.offset(ox, 0, oz);
            boolean sideBlocked = !level.getBlockState(side).isAir();
            var headA = level.getBlockState(feet.above());
            var headB = level.getBlockState(feet.above(2));
            boolean headRoom = (headA.isAir() || headA.canBeReplaced())
                    && (headB.isAir() || headB.canBeReplaced());
            if (sideBlocked && headRoom) {
                citizen.getJumpControl().jump();
                citizen.getNavigation().moveTo(feet.getX() + 0.5D, feet.getY() + 1.0D, feet.getZ() + 0.5D, 0.85D);
                return;
            }
            citizen.getNavigation().moveTo(side.getX() + 0.5D, side.getY(), side.getZ() + 0.5D, 0.85D);
        }

        private boolean waitForFood(Town town, String message) {
            foodWait = message;
            citizen.setActivity(message);
            syncFoodRecord(town, citizen);
            return false;
        }

        @Override
        public void activity(String text) {
            citizen.setActivity(foodWait != null && "待命".equals(text) ? foodWait : text);
        }
    }

    private static final class LiveDepot implements NewTownBrain.Depot {
        private final ServerLevel level;
        private final BuildingInstance building;

        private LiveDepot(ServerLevel level, BuildingInstance building) {
            this.level = level;
            this.building = building;
        }

        @Override
        public int x() {
            return building.siteChestX;
        }

        @Override
        public int y() {
            return building.siteChestY;
        }

        @Override
        public int z() {
            return building.siteChestZ;
        }

        @Override
        public int count(String itemId) {
            return TownStorage.count(TownStorage.siteContainers(level, building), itemId);
        }

        @Override
        public int deposit(NewTownBrain.Body body, String itemId, int requested) {
            if (!(body instanceof LiveBody live) || requested <= 0) {
                return 0;
            }
            net.minecraft.resources.ResourceLocation id = net.minecraft.resources.ResourceLocation.tryParse(itemId);
            var item = id == null ? null : net.minecraft.core.registries.BuiltInRegistries.ITEM.get(id);
            if (item == null || item == Items.AIR) {
                return 0;
            }
            int want = Math.min(requested, live.citizen.countItem(itemId));
            if (want <= 0) {
                return 0;
            }
            ItemStack removed = live.citizen.removeItem(itemId, want);
            int taken = removed.getCount();
            if (taken <= 0) {
                return 0;
            }
            int leftover = TownStorage.insert(TownStorage.siteContainers(level, building), new ItemStack(item, taken));
            if (leftover > 0) {
                live.give(itemId, leftover);
            }
            if (NewTownBrain.SAPLING.equals(itemId) && taken > leftover && BuildingType.isKind(building.typeId, "town_hall"))
                Civitas.LOGGER.info("Sapling deposit worker={} count={} retained={}", body.id(), taken - leftover, body.count(itemId));
            if (SEEDS.equals(itemId) && taken > leftover && BuildingType.isKind(building.typeId, "town_hall"))
                Civitas.LOGGER.info("Seed deposit worker={} count={} retained={}", body.id(), taken - leftover, body.count(SEEDS));
            if (taken > leftover && "minecraft:sand".equals(itemId) && TownStorage.foundationDepot(level, building))
                Civitas.LOGGER.info("Hall sand deposit worker={} count={} stock={}", body.id(), taken - leftover, count(itemId));
            return taken - leftover;
        }

        @Override
        public int withdraw(NewTownBrain.Body body, String itemId, int requested) {
            if (!(body instanceof LiveBody live) || requested <= 0) {
                return 0;
            }
            if (live.roomFor(itemId) == 0) return 0;
            var containers = TownStorage.siteContainers(level, building);
            int amount = Math.min(requested, TownStorage.count(containers, itemId));
            if (amount <= 0) {
                return 0;
            }
            ItemStack pulled = TownStorage.extract(containers, itemId, amount);
            if (pulled.isEmpty()) {
                return 0;
            }
            int taken = pulled.getCount();
            int leftover = TownStorage.insertIntoInventory(live.citizen.inventory(), pulled);
            if (leftover > 0) {
                ItemStack remainder = new ItemStack(pulled.getItem(), leftover);
                int leftInChest = TownStorage.insert(containers, remainder);
                if (leftInChest > 0) {
                    net.minecraft.world.level.block.Block.popResource(level,
                            new BlockPos(x(), y() + 1, z()), remainder.copyWithCount(leftInChest));
                }
            }
            if (taken > leftover && "minecraft:sand".equals(itemId) && TownStorage.foundationDepot(level, building))
                Civitas.LOGGER.info("Hall sand pickup worker={} count={} stock={}", body.id(), taken - leftover, count(itemId));
            return taken - leftover;
        }
    }

    /** Shared real warehouse supply for an in-place upgrade. */
    private static final class WarehouseDepot implements NewTownBrain.Depot {
        private final ServerLevel level;
        private final Town town;
        private String activeItem;

        private WarehouseDepot(ServerLevel level, Town town) {
            this.level = level;
            this.town = town;
        }

        private List<Container> containers() {
            return TownStorage.warehouseContainers(level, town);
        }

        private Container source(String itemId) {
            for (Container container : containers()) {
                if (TownStorage.count(List.of(container), itemId) > 0) return container;
            }
            return null;
        }

        private BlockPos position(Container container) {
            return container instanceof BlockEntity block ? block.getBlockPos()
                    : town.center == null ? BlockPos.ZERO : town.center;
        }

        @Override
        public int x() { return activePosition().getX(); }
        @Override
        public int y() { return activePosition().getY(); }
        @Override
        public int z() { return activePosition().getZ(); }

        private BlockPos activePosition() {
            Container container = activeItem == null ? null : source(activeItem);
            if (container == null) {
                List<Container> all = containers();
                container = all.isEmpty() ? null : all.getFirst();
            }
            return position(container);
        }

        @Override
        public int count(String itemId) {
            activeItem = itemId;
            return TownStorage.count(containers(), itemId);
        }

        @Override
        public int deposit(NewTownBrain.Body body, String itemId, int requested) {
            if (!(body instanceof LiveBody live) || requested <= 0) return 0;
            ResourceLocation id = ResourceLocation.tryParse(itemId);
            Item item = id == null ? null : BuiltInRegistries.ITEM.get(id);
            if (item == null || item == Items.AIR) return 0;
            int want = Math.min(requested, live.citizen.countItem(itemId));
            if (want <= 0) return 0;
            ItemStack removed = live.citizen.removeItem(itemId, want);
            int taken = removed.getCount();
            int leftover = TownStorage.insert(containers(), removed);
            if (leftover > 0) live.give(itemId, leftover);
            return taken - leftover;
        }

        @Override
        public int withdraw(NewTownBrain.Body body, String itemId, int requested) {
            if (!(body instanceof LiveBody live) || requested <= 0) return 0;
            Container source = source(itemId);
            if (source == null || live.roomFor(itemId) <= 0) return 0;
            int amount = Math.min(requested,
                    Math.min(TownStorage.count(List.of(source), itemId), live.roomFor(itemId)));
            ItemStack pulled = TownStorage.extract(List.of(source), itemId, amount);
            if (pulled.isEmpty()) return 0;
            int taken = pulled.getCount();
            int leftover = TownStorage.insertIntoInventory(live.citizen.inventory(), pulled);
            if (leftover > 0) {
                int back = TownStorage.insert(List.of(source), pulled.copyWithCount(leftover));
                if (back > 0) Block.popResource(level, live.feet(), pulled.copyWithCount(back));
            }
            return taken - leftover;
        }
    }

    // A player can replace a step with the same block before the next AI tick.
    public static void playerEditedAccess(ServerLevel level, BlockPos pos) {
        var towers = ACCESS.get(level);
        if (towers != null) {
            for (var tower : towers.values()) {
                if (tower instanceof ScaffoldAccess column && column.ownedPlaced.remove(pos)) {
                    column.remember();
                }
                if (tower instanceof StepAccess steps && steps.owned.remove(pos)) {
                    steps.remember();
                    steps.beginDescend();
                }
            }
        }
        for (var survey : TIMBER_SURVEYS.values()) {
            var steps = survey.ladder;
            if (steps != null && steps.level == level && steps.owned.remove(pos)) {
                steps.remember();
                steps.beginDescend();
                survey.gap = null;
            }
        }
        // A saved tower may still be waiting for its worker to load.
        var data = NewTownAccessSavedData.get(level.getServer());
        for (var entry : data.entries()) {
            if (!entry.dimension().equals(level.dimension().location().toString())
                    || !entry.owned().contains(pos)) continue;
            var left = entry.owned().stream().filter(p -> !p.equals(pos)).toList();
            if (left.isEmpty()) data.remove(entry.buildingId());
            else data.put(new NewTownAccessSavedData.Entry(entry.buildingId(), entry.builderId(),
                    entry.dimension(), entry.target(), entry.baseStand(), entry.itemId(), entry.planned(), left, entry.column()));
        }
    }

    static int scaffoldShortage(int cells, int carried, int stock) {
        return Math.max(0, cells - Math.max(0, carried) - Math.max(0, stock));
    }

    static boolean returnLeg(BlockPos feet, BlockPos work, BlockPos end) {
        return feet.distSqr(work) > 32 * 32 && Math.sqrt(end.distSqr(work)) + 4 <= Math.sqrt(feet.distSqr(work));
    }

    static boolean aboveSitePost(List<BlockPos> posts, BlockPos cell) {
        for (BlockPos p : posts) {
            if (cell.getX() == p.getX() && cell.getZ() == p.getZ()
                    && cell.getY() > p.getY() && cell.getY() <= p.getY() + 7) return true;
        }
        return false;
    }

    static boolean safeToRemoveStep(int feetY, int stepY, boolean grounded) {
        return grounded && feetY <= stepY + 1;
    }

    static boolean canStepOffEdge(BlockPos feet, BlockPos stair, java.util.function.Predicate<BlockPos> open,
                                  java.util.function.Predicate<BlockPos> supported) {
        return feet.getY() == stair.getY() + 1 && feet.distManhattan(stair.above()) == 1
                && !open.test(feet.above()) && open.test(feet) && open.test(feet.below())
                && (supported.test(feet.below()) || open.test(feet.below(2)) && supported.test(feet.below(2)));
    }

    static boolean jumpSpace(BlockPos base, List<BlockPos> steps, java.util.function.Predicate<BlockPos> open) {
        BlockPos stand = base;
        for (BlockPos step : steps) {
            // Only the first same-Y placement beside the launch stand skips packed
            // headroom in the stand column. Later same-Y steps are ordinary climbs.
            boolean firstBeside = stand.equals(base) && step.getY() == base.getY()
                    && (step.getX() != base.getX() || step.getZ() != base.getZ());
            if (firstBeside) {
                if (!open.test(step.above(2))) return false;
            } else if (!open.test(stand.above(2))) {
                return false;
            }
            stand = step.above();
        }
        return true;
    }

    static List<BlockPos> normalizeAccessPlanned(List<BlockPos> planned) {
        if (planned == null || planned.isEmpty()) return List.of();
        LinkedHashSet<BlockPos> unique = new LinkedHashSet<>();
        for (BlockPos pos : planned) {
            if (pos != null) unique.add(pos.immutable());
        }
        return List.copyOf(unique);
    }

    /** Keeps only recorded blocks that were actually planned, in staircase order. */
    static List<BlockPos> normalizeAccessOwned(List<BlockPos> planned, List<BlockPos> owned) {
        if (planned == null || planned.isEmpty() || owned == null || owned.isEmpty()) return List.of();
        Set<BlockPos> recorded = new HashSet<>();
        for (BlockPos pos : owned) {
            if (pos != null) recorded.add(pos.immutable());
        }
        List<BlockPos> ordered = new ArrayList<>();
        for (BlockPos pos : normalizeAccessPlanned(planned)) {
            if (recorded.contains(pos)) ordered.add(pos);
        }
        return List.copyOf(ordered);
    }

    /**
     * Chooses one real temporary step material without consuming the last
     * carried block of the current construction target.
     */
    static String selectAccessMaterial(String targetItem,
                                       int bagCobble, int depotCobble,
                                       int bagDirt, int depotDirt, int steps) {
        if (steps <= 0) return null;
        for (String item : List.of("minecraft:cobblestone", "minecraft:dirt")) {
            int reserve = item.equals(targetItem) ? 1 : 0;
            int bag = item.equals("minecraft:cobblestone") ? bagCobble : bagDirt;
            int depot = item.equals("minecraft:cobblestone") ? depotCobble : depotDirt;
            if (Math.max(0, bag) + Math.max(0, depot) >= steps + reserve) {
                return item;
            }
        }
        return null;
    }

    /**
     * Self-built temporary staircase for upper-storey work.
     *
     * <p>Every step is a real cobblestone, dirt or oak plank block consumed from the worker
     * or site chest, placed through {@link CitizenBlocks#place}, walked on with
     * vanilla navigation, and removed top-down with the same material refunded.
     * The placed cells are recorded in {@link NewTownAccessSavedData}, so a
     * normal save survives without leaving unowned blocks or refunding a
     * player-edited block.</p>
     */
    private static final class StepAccess implements SiteAccess {
        private static final int MAX_STEPS = 12;
        private static final String PLANK = "minecraft:oak_planks";
        private static final String COBBLE = "minecraft:cobblestone";
        private static final String DIRT = "minecraft:dirt";
        private enum Phase { FETCH, BUILD, CLIMB, WORKING, DESCEND }

        private final ServerLevel level;
        private final BuildingInstance building;
        private final UUID builderId;
        private final BlockPos target;
        private final BlockPos baseStand;
        private final List<BlockPos> planned;
        private final List<BlockPos> owned;
        private final String itemId;
        private final Block block;
        private final BlockPos topStand;
        private Phase phase;
        private int phaseTicks;
        private boolean finished;

        private StepAccess(ServerLevel level, BuildingInstance building, UUID builderId,
                           BlockPos target, BlockPos baseStand, String itemId,
                           List<BlockPos> planned, List<BlockPos> owned, Phase phase) {
            this.level = level;
            this.building = building;
            this.builderId = builderId;
            this.target = target.immutable();
            this.baseStand = baseStand.immutable();
            this.planned = normalizeAccessPlanned(planned);
            this.owned = new ArrayList<>(normalizeAccessOwned(this.planned, owned));
            this.itemId = itemId;
            this.block = blockFor(itemId);
            // Late ridge: the cell above the last temporary step is often already
            // solid spruce deck. Stand ON that deck only when the penultimate foot
            // cell can step onto it (ΔY≤1). R342 looped 沿临时阶梯登高 when topStand
            // sat two blocks above the last step through the solid deck.
            BlockPos aboveLast = this.planned.getLast().above();
            BlockPos penultimateFoot = this.planned.size() >= 2
                    ? this.planned.get(this.planned.size() - 2).above() : this.baseStand;
            if (!passableStandCell(level, aboveLast)
                    && floorSupports(level, aboveLast.above())
                    && McNavPassage.canStand(level, aboveLast.above())
                    && deckStepReachable(penultimateFoot, aboveLast.above())) {
                this.topStand = aboveLast.above().immutable();
            } else {
                this.topStand = aboveLast.immutable();
            }
            this.phase = phase;
        }

        /** True when a grounded worker can step/jump from {@code from} onto {@code deckStand}. */
        private static boolean deckStepReachable(BlockPos from, BlockPos deckStand) {
            int dy = deckStand.getY() - from.getY();
            int dxz = Math.abs(deckStand.getX() - from.getX()) + Math.abs(deckStand.getZ() - from.getZ());
            if (dy < 0 || dy > 1) return false;
            if (dy == 0) return dxz == 1;
            return dxz <= 1;
        }

        @Override
        public BuildingInstance owner() {
            return building;
        }

        @Override
        public UUID actorId() {
            return builderId;
        }

        @Override
        public boolean isFinished() {
            return finished;
        }

        static StepAccess plan(ServerLevel level, LiveBody live, BuildingInstance building,
                               BlockPos target, NewTownBrain.Depot depot) {
            if (building == null || building.type() == null || target == null
                    || !(live.citizen.onGround() || live.citizen.isInWater() || live.citizen.isInLava())) {
                return null;
            }
            Set<BlockPos> blueprint = new HashSet<>();
            int view = building.status == BuildingStatus.UPGRADING && building.upgradeTarget > 0
                    ? building.upgradeTarget : building.level;
            for (BuildingType.BuildStep step : building.type().buildSteps(view)) {
                TownStructures.BuildTarget plannedTarget = TownStructures.targetFor(building, step);
                if (plannedTarget != null) blueprint.add(plannedTarget.pos().immutable());
            }
            blueprint.add(target.immutable());
            // Wipe leftover temporary stairs before planning. Orphan cobble from
            // prior NEWACCESS tear-downs sat on the warehouse skirt and made every
            // validStepCell fail while the hauler never stayed inReach long enough
            // to clear them one-by-one (R343).
            if (BuildingType.isKind(building.typeId, "warehouse")
                    && target.getY() >= building.originY + 4) {
                int[] fp = building.footprint();
                int swept = 0;
                for (var pos : BlockPos.betweenClosed(
                        new BlockPos(building.originX - 3, building.originY, building.originZ - 3),
                        new BlockPos(building.originX + fp[0] + 2, target.getY() + 1,
                                building.originZ + fp[1] + 2))) {
                    if (swept >= 24) break;
                    if (!level.isLoaded(pos) || blueprint.contains(pos) || building.contains(pos)) continue;
                    var state = level.getBlockState(pos);
                    if (!(state.is(Blocks.COBBLESTONE) || state.is(Blocks.DIRT)
                            || state.is(Blocks.OAK_PLANKS))) continue;
                    if (level.setBlock(pos, Blocks.AIR.defaultBlockState(), 3)) {
                        swept++;
                    }
                }
                if (swept > 0) {
                    Civitas.LOGGER.info("Roof skirt sweep orphans target={} swept={} feet={}",
                            target, swept, live.feet());
                }
            }
            // Do not rescan the warehouse for every candidate base and rise.
            // This snapshot is for planning only. FETCH rechecks the real chest.
            var task = TownStructures.currentBuildTarget(building);
            String targetItem = task == null ? null : task.itemId();
            int cobble = live.count(COBBLE) + (depot == null ? 0 : depot.count(COBBLE));
            int dirt = live.count(DIRT) + (depot == null ? 0 : depot.count(DIRT));
            int planks = live.count(PLANK) + (depot == null ? 0 : depot.count(PLANK));
            BlockPos feet = live.feet();
            List<BlockPos> bases = new ArrayList<>();
            int minY = Math.max(level.getMinBuildHeight(), target.getY() - MAX_STEPS - 2);
            for (int y = target.getY() - 1; y >= minY; y--) {
                for (int dx = -MAX_STEPS; dx <= MAX_STEPS; dx++) {
                    for (int dz = -MAX_STEPS; dz <= MAX_STEPS; dz++) {
                        BlockPos base = new BlockPos(target.getX() + dx, y, target.getZ() + dz);
                        // Standing under a still-empty blueprint cell is fine; the
                        // current target and its foot cell must stay clear.
                        if (!(building.contains(base) || nearFootprint(building, base, 3))
                                || !McNavPassage.canStand(level, base)
                                || base.equals(target) || base.above().equals(target)
                                || occupiedByOther(level, live.citizen.getUUID(), base)
                                || !floorSupports(level, base) || !passableStandCell(level, base.above(2))) {
                            continue;
                        }
                        int minimum = Math.max(1, target.getY() - y - 2);
                        if (materialFor(targetItem, cobble, dirt, planks, minimum) == null) {
                            continue;
                        }
                        bases.add(base);
                    }
                }
            }
            int[] footprint = building.footprint();
            bases.sort(Comparator.comparingDouble((BlockPos base) -> {
                double dx = base.getX() - feet.getX();
                double dz = base.getZ() - feet.getZ();
                // A worker returning from the chest can be on the opposite facade.
                // Keep bases near the target inside the bounded path search.
                boolean edge = base.getX() == building.originX || base.getZ() == building.originZ
                        || base.getX() == building.originX + footprint[0] - 1
                        || base.getZ() == building.originZ + footprint[1] - 1;
                // Outer apron (origin±1..3) is where packed-ridge towers must start;
                // footprint-edge interiors still beat deep deck stands (R343).
                boolean apron = !building.contains(base) && nearFootprint(building, base, 3);
                // Feet-first: with 280–400 checked bases, edge interiors ate the
                // budget before the north pad the hauler already stood on (R343).
                return (base.equals(feet) ? -5000 : 0)
                        + (apron && target.getY() - building.originY >= 4 ? -500 : 0)
                        + (edge && target.getY() - building.originY >= 4 ? -100 : 0)
                        + 0.02D * (dx * dx + dz * dz) + base.distSqr(target)
                        + 3.0D * Math.abs(base.getY() - feet.getY())
                        + 2.0D * Math.abs(target.getY() - base.getY());
            }));
            StepAccess best = null;
            double bestScore = Double.MAX_VALUE;
            int checkedBases = 0;
            for (BlockPos base : bases) {
                if (!base.equals(feet) && !live.canReachStand(base)) {
                    continue;
                }
                if (checkedBases >= 400) {
                    break;
                }
                checkedBases++;
                int rise = target.getY() - base.getY();
                List<BlockPos> chain = null;
                String item = null;
                for (int n = Math.max(1, rise - 2); n <= Math.min(rise, MAX_STEPS); n++) {
                    item = materialFor(targetItem, cobble, dirt, planks, n);
                    if (item == null) break;
                    chain = findChain(level, live, building, blueprint, target, base, n);
                    if (chain == null) chain = underTargetChain(level, live, building, blueprint, target, base, n);
                    if (chain == null) chain = airColumnChain(level, live, building, blueprint, target, base, n);
                    if (chain != null) break;
                }
                if (chain == null) {
                    // Outer skirt sits 2–3 cells off the ridge; rise+2 left only two
                    // bridge cells and aborted every packed warehouse climb (R343).
                    int bridgeNeed = Math.min(MAX_STEPS, rise + 6);
                    item = materialFor(targetItem, cobble, dirt, planks, bridgeNeed);
                    if (item != null) {
                        chain = skirtDeckChain(level, live, building, blueprint, target, base, bridgeNeed);
                    }
                }
                if (chain == null) {
                    continue;
                }
                int steps = chain.size();
                BlockPos top = chain.getLast().above();
                double dx = top.getX() - target.getX();
                double dz = top.getZ() - target.getZ();
                double score = (base.equals(feet) ? 0.0D : 20.0D)
                        + dx * dx + dz * dz + 5.0D * steps;
                if (score < bestScore) {
                    StepAccess candidate = new StepAccess(level, building, live.citizen.getUUID(), target, base, item,
                            chain, List.of(), Phase.FETCH);
                    // Reject landings trapped inside solid roof. Do NOT require
                    // canStand yet: apron towers top out on air above planned
                    // stairs that only exist after BUILD (R343 silent Roof miss).
                    if (!passableStandCell(level, candidate.topStand)
                            && !McNavPassage.canStand(level, candidate.topStand)) {
                        continue;
                    }
                    bestScore = score;
                    best = candidate;
                }
            }
            if (best == null) {
                Civitas.LOGGER.info("Roof miss {} bases={} checked={} cobble={} dirt={} planks={} feet={}",
                        target, bases.size(), checkedBases, cobble, dirt, planks, feet);
            } else {
                Civitas.LOGGER.info("NEWACCESS plan target={} base={} top={} item={} cells={}",
                        best.target, best.baseStand, best.topStand, best.itemId, best.planned);
            }
            return best;
        }

        static StepAccess resume(ServerLevel level, LiveBody live, BuildingInstance building,
                                 NewTownAccessSavedData.Entry saved, BlockPos currentTarget,
                                 BlockState currentState) {
            // Warehouse skirt towers stand on the outer apron (originZ-1 etc.),
            // which is outside building.contains — reject only truly foreign bases.
            if (saved == null || saved.column() != null || building == null || !building.id.equals(saved.buildingId())
                    || !level.dimension().location().toString().equals(saved.dimension())
                    || blockFor(saved.itemId()) == null || saved.planned().isEmpty()
                    || !(building.contains(saved.baseStand())
                    || nearFootprint(building, saved.baseStand(), 3))) {
                return null;
            }
            List<BlockPos> planned = normalizeAccessPlanned(saved.planned());
            List<BlockPos> owned = new ArrayList<>();
            for (BlockPos pos : normalizeAccessOwned(planned, saved.owned())) {
                if (level.getBlockState(pos).is(blockFor(saved.itemId()))) {
                    owned.add(pos);
                }
            }
            if (owned.isEmpty()) {
                NewTownAccessSavedData.get(level.getServer()).remove(building.id);
                return null;
            }
            boolean active = saved.target().equals(currentTarget) && currentState != null
                    && !TownStructures.equivalent(level.getBlockState(saved.target()), currentState);
            Phase phase;
            if (!active || !jumpSpace(saved.baseStand(), planned,
                    p -> planned.contains(p) || passableStandCell(level, p))) {
                phase = Phase.DESCEND;
            } else if (owned.size() < planned.size()) {
                phase = owned.equals(planned.subList(0, owned.size())) ? Phase.BUILD : Phase.DESCEND;
            } else {
                phase = Phase.CLIMB;
            }
            StepAccess resumed = new StepAccess(level, building, live.citizen.getUUID(),
                    saved.target(), saved.baseStand(), saved.itemId(), planned, owned, phase);
            resumed.remember();
            Civitas.LOGGER.info("NEWACCESS resume target={} base={} owned={}/{} phase={} builder={}",
                    resumed.target, resumed.baseStand, resumed.owned.size(), resumed.planned.size(),
                    resumed.phase, resumed.builderId);
            return resumed;
        }

        private static List<BlockPos> findChain(ServerLevel level, LiveBody live, BuildingInstance building,
                                                Set<BlockPos> blueprint, BlockPos target,
                                                BlockPos base, int steps) {
            List<int[]> dirs = List.of(new int[]{1, 0}, new int[]{-1, 0},
                    new int[]{0, 1}, new int[]{0, -1});
            List<int[]> ordered = new ArrayList<>(dirs);
            ordered.sort(Comparator.comparingInt(dir -> {
                int nx = base.getX() + dir[0], nz = base.getZ() + dir[1];
                return Math.abs(nx - target.getX()) + Math.abs(nz - target.getZ());
            }));
            return findChainStep(level, live, building, blueprint, target, base, steps, 0,
                    base, new ArrayList<>(), new HashSet<>(), ordered);
        }

        /**
         * Climb a side column beside the work cell. Late ridge decks leave the
         * cell under the next spruce face solid, so the stair either tops out at
         * target Y in open air or ends one below and stands ON the existing deck.
         */
        private static List<BlockPos> underTargetChain(ServerLevel level, LiveBody live, BuildingInstance building,
                                                        Set<BlockPos> blueprint, BlockPos target, BlockPos base,
                                                        int steps) {
            int rise = target.getY() - base.getY();
            // Normal: base.Y + steps == target.Y (stand in air at target Y).
            // Deck:   base.Y + steps + 1 == target.Y (stand ON solid at target Y - 1).
            boolean deckEnd = steps == rise - 1;
            if (steps < 1 || !(steps == rise || deckEnd)) return null;
            List<int[]> dirs = List.of(new int[]{1, 0}, new int[]{-1, 0}, new int[]{0, 1}, new int[]{0, -1});
            for (int[] dir : dirs) {
                BlockPos first = new BlockPos(target.getX() + dir[0], base.getY(), target.getZ() + dir[1]);
                // Never place the first temporary block in the stand cell itself.
                if (first.equals(base)) continue;
                if (Math.abs(first.getX() - base.getX()) + Math.abs(first.getZ() - base.getZ()) != 1
                        || first.getY() != base.getY()) continue;
                List<BlockPos> chain = new ArrayList<>(steps);
                boolean ok = true;
                for (int d = 0; d < steps; d++) {
                    BlockPos cell = new BlockPos(target.getX() + dir[0], base.getY() + d, target.getZ() + dir[1]);
                    boolean finalDeck = deckEnd && d == steps - 1;
                    if (!validStepCell(level, live, building, blueprint, target, cell, finalDeck)) {
                        ok = false;
                        break;
                    }
                    if (!finalDeck && d + 1 < steps && d + 3 < steps
                            && !passableStandCell(level, cell.above(3))) {
                        ok = false;
                        break;
                    }
                    chain.add(cell);
                }
                if (!ok || chain.size() != steps) continue;
                BlockPos top = deckTopStand(level, chain.getLast(), deckEnd);
                BlockPos from = chain.size() >= 2 ? chain.get(chain.size() - 2).above() : base;
                if (top == null || top.equals(target) || top.getY() != target.getY()
                        || !top.atY(target.getY()).closerThan(target, 1.1D)
                        || (deckEnd && !deckStepReachable(from, top))
                        || !jumpSpace(base, chain, p -> passableStandCell(level, p))) continue;
                if (!CitizenBlocks.couldReach(top, target, 0.6D)
                        || !CitizenBlocks.clearSight(level, top, target, live.citizen)) continue;
                return chain;
            }
            return null;
        }

        private static BlockPos deckTopStand(ServerLevel level, BlockPos lastStep, boolean deckEnd) {
            BlockPos above = lastStep.above();
            if (deckEnd) {
                BlockPos stand = above.above();
                return floorSupports(level, stand) && McNavPassage.canStand(level, stand) ? stand : null;
            }
            return passableStandCell(level, above) && passableStandCell(level, above.above()) ? above : null;
        }

        /**
         * Build a full-height temporary tower in a clear air column within two
         * blocks of the target. Used when the adjacent ridge deck is already
         * solid: climbing under that deck leaves no headroom, so the worker
         * tops out beside the deck and walks onto it during WORKING.
         */
        private static List<BlockPos> airColumnChain(ServerLevel level, LiveBody live, BuildingInstance building,
                                                      Set<BlockPos> blueprint, BlockPos target, BlockPos base,
                                                      int steps) {
            if (steps < 2 || base.getY() + steps != target.getY()) return null;
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
                    if (dx == 0 && dz == 0) continue;
                    if (Math.abs(dx) + Math.abs(dz) > 2) continue;
                    int cx = target.getX() + dx;
                    int cz = target.getZ() + dz;
                    BlockPos first = new BlockPos(cx, base.getY(), cz);
                    if (first.equals(base)
                            || Math.abs(first.getX() - base.getX()) + Math.abs(first.getZ() - base.getZ()) != 1
                            || first.getY() != base.getY()) {
                        continue;
                    }
                    List<BlockPos> chain = new ArrayList<>(steps);
                    boolean ok = true;
                    for (int d = 0; d < steps; d++) {
                        BlockPos cell = new BlockPos(cx, base.getY() + d, cz);
                        if (!validStepCell(level, live, building, blueprint, target, cell)
                                || (d + 1 < steps && d + 3 < steps
                                && !passableStandCell(level, cell.above(3)))) {
                            ok = false;
                            break;
                        }
                        chain.add(cell);
                    }
                    if (!ok || chain.size() != steps) continue;
                    BlockPos top = chain.getLast().above();
                    if (top.equals(target) || top.getY() != target.getY()
                            || !passableStandCell(level, top) || !passableStandCell(level, top.above())
                            || !jumpSpace(base, chain, p -> passableStandCell(level, p))) continue;
                    // Packed warehouse ridge: apron columns finish 2 manhattan off
                    // the work cell; WORKING pathfinding covers the last step (R343).
                    double reach = BuildingType.isKind(building.typeId, "warehouse") ? 2.5D : 0.6D;
                    if (!CitizenBlocks.couldReach(top, target, reach)
                            || !CitizenBlocks.clearSight(level, top, target, live.citizen)) continue;
                    return chain;
                }
            }
            return null;
        }

        /**
         * Packed ridge rescue: climb a clear skirt column outside the finished
         * deck, then place a short temporary bridge onto walkable roof stands.
         * WORKING pathfinding finishes the last few deck cells.
         */
        private static List<BlockPos> skirtDeckChain(ServerLevel level, LiveBody live, BuildingInstance building,
                                                      Set<BlockPos> blueprint, BlockPos target, BlockPos base,
                                                      int budget) {
            if (budget < 2 || target.getY() - base.getY() < 2) return null;
            List<BlockPos> decks = new ArrayList<>();
            // Packed ridge: remaining work cells sit in a sea of solid spruce, so
            // same-Y air stands vanish. Accept stands ON the finished deck (targetY+1)
            // that can still see/reach the work cell (R343).
            for (var pos : BlockPos.betweenClosed(target.offset(-4, 0, -4), target.offset(4, 1, 4))) {
                if (pos.equals(target) || pos.equals(target.above()) || !McNavPassage.canStand(level, pos)) continue;
                double reach = pos.getY() > target.getY() ? 1.2D : 0.6D;
                if (!CitizenBlocks.couldReach(pos, target, reach)
                        || !CitizenBlocks.clearSight(level, pos, target, live.citizen)) continue;
                decks.add(pos.immutable());
            }
            if (decks.isEmpty()) {
                Civitas.LOGGER.info("Roof skirt fail decks=0 target={} base={} budget={}", target, base, budget);
                return null;
            }
            decks.sort(Comparator.comparingDouble(p -> p.distSqr(target)));
            int[] footprint = building.footprint();
            List<BlockPos> skirts = new ArrayList<>();
            int minX = building.originX - 3;
            int maxX = building.originX + footprint[0] + 2;
            int minZ = building.originZ - 3;
            int maxZ = building.originZ + footprint[1] + 2;
            for (int x = minX; x <= maxX; x++) {
                for (int z : new int[]{building.originZ - 1, building.originZ - 2, building.originZ - 3,
                        building.originZ + footprint[1], building.originZ + footprint[1] + 1,
                        building.originZ + footprint[1] + 2}) {
                    skirts.add(new BlockPos(x, base.getY(), z));
                }
            }
            for (int z = minZ; z <= maxZ; z++) {
                for (int x : new int[]{building.originX - 1, building.originX - 2, building.originX - 3,
                        building.originX + footprint[0], building.originX + footprint[0] + 1,
                        building.originX + footprint[0] + 2}) {
                    skirts.add(new BlockPos(x, base.getY(), z));
                }
            }
            skirts.sort(Comparator.comparingDouble(p -> p.distSqr(base) + 0.25D * p.distSqr(target)));
            int adj = 0, blocked = 0, noNeighbor = 0, badChain = 0, badTop = 0, noLink = 0, badJump = 0;
            for (BlockPos skirtFoot : skirts) {
                // Margin 3: eaves need an outer clear column beyond the finished deck (R343).
                if (!(building.contains(skirtFoot) || nearFootprint(building, skirtFoot, 3))) continue;
                int adx = Math.abs(skirtFoot.getX() - base.getX());
                int adz = Math.abs(skirtFoot.getZ() - base.getZ());
                int manhattan = adx + adz;
                // Rook-wise only: diagonal manhattan-2 made launchMid==skirtFoot (R343).
                boolean rook = (adx == 1 && adz == 0) || (adx == 0 && adz == 1)
                        || (adx == 2 && adz == 0) || (adx == 0 && adz == 2);
                if (!rook || skirtFoot.getY() != base.getY() || skirtFoot.equals(base)) continue;
                int rise = target.getY() - base.getY();
                if (rise < 2 || rise > budget) continue;
                adj++;
                if (!validStepCell(level, live, building, blueprint, target, skirtFoot)) {
                    blocked++;
                    continue;
                }
                BlockPos launchMid = null;
                if (manhattan == 2) {
                    int mx = base.getX() + Integer.signum(skirtFoot.getX() - base.getX());
                    int mz = base.getZ() + Integer.signum(skirtFoot.getZ() - base.getZ());
                    launchMid = new BlockPos(mx, base.getY(), mz);
                    if (launchMid.equals(skirtFoot) || launchMid.equals(base)
                            || !validStepCell(level, live, building, blueprint, target, launchMid)) {
                        blocked++;
                        continue;
                    }
                }
                // Neighbor column for zigzag climbing — only the launch bands need air.
                // Allow the stand base itself: the hauler places the first step on
                // skirtFoot beside their feet, then zigzags up through the base
                // column they just vacated (packed north pad at originZ-1, R343).
                BlockPos neighbor = null;
                for (int[] dir : List.of(new int[]{1, 0}, new int[]{-1, 0}, new int[]{0, 1}, new int[]{0, -1})) {
                    BlockPos cand = skirtFoot.offset(dir[0], 0, dir[1]);
                    if (!(building.contains(cand) || nearFootprint(building, cand, 3))) continue;
                    if (!passableStandCell(level, cand) || !passableStandCell(level, cand.above())
                            || !passableStandCell(level, cand.above(2))) {
                        continue;
                    }
                    neighbor = cand;
                    break;
                }
                if (neighbor == null) {
                    noNeighbor++;
                    continue;
                }
                List<BlockPos> chain = new ArrayList<>();
                if (launchMid != null) {
                    chain.add(launchMid);
                }
                BlockPos cursor = skirtFoot;
                BlockPos alt = neighbor;
                // Climb as high as open air allows, then bridge; packed eaves often
                // block the final 1–2 rise cells that the old full-height clear rejected.
                int climbed = 0;
                for (int d = 0; d < rise; d++) {
                    BlockPos cell = new BlockPos(cursor.getX(), base.getY() + d, cursor.getZ());
                    if (!validStepCell(level, live, building, blueprint, target, cell)
                            || (d + 1 < rise && d + 3 < rise && !passableStandCell(level, cell.above(3)))) {
                        break;
                    }
                    chain.add(cell);
                    climbed++;
                    BlockPos swap = cursor;
                    cursor = alt;
                    alt = swap;
                }
                if (climbed < 2) {
                    badChain++;
                    continue;
                }
                BlockPos top = chain.getLast().above();
                // If eaves cut the zigzag short, keep rising on either skirt column
                // until the stand reaches target Y or the budget runs out.
                while (top.getY() < target.getY() && chain.size() < budget) {
                    BlockPos next = null;
                    for (BlockPos col : List.of(
                            new BlockPos(skirtFoot.getX(), top.getY(), skirtFoot.getZ()),
                            new BlockPos(neighbor.getX(), top.getY(), neighbor.getZ()))) {
                        if (validStepCell(level, live, building, blueprint, target, col)) {
                            next = col;
                            break;
                        }
                    }
                    if (next == null) break;
                    chain.add(next);
                    top = next.above();
                }
                // Below ridge height both stand and headroom must be open. At ridge
                // height the cell above may be solid deck we step onto later.
                if (!McNavPassage.canStand(level, top) && !passableStandCell(level, top)) {
                    badTop++;
                    continue;
                }
                if (top.getY() < target.getY() && !passableStandCell(level, top.above())) {
                    badTop++;
                    continue;
                }
                // Bridge toward a deck stand with temporary floors at targetY-1.
                BlockPos bridgeAt = top;
                boolean linked = deckLinked(bridgeAt, decks, level);
                int guard = 0;
                while (!linked && chain.size() < budget && guard++ < 8) {
                    BlockPos bestNext = null;
                    double best = Double.MAX_VALUE;
                    for (int[] dir : List.of(new int[]{1, 0}, new int[]{-1, 0}, new int[]{0, 1}, new int[]{0, -1})) {
                        BlockPos floor = bridgeAt.offset(dir[0], -1, dir[1]);
                        BlockPos stand = floor.above();
                        if (stand.equals(target) || chain.contains(floor)
                                || !validStepCell(level, live, building, blueprint, target, floor)
                                || !passableStandCell(level, stand) || !passableStandCell(level, stand.above())) {
                            continue;
                        }
                        double score = decks.stream().mapToDouble(d -> d.distSqr(stand)).min().orElse(1.0e9);
                        if (score < best) {
                            best = score;
                            bestNext = floor;
                        }
                    }
                    // Step onto finished ridge: same-Y air, or +1 onto solid spruce deck.
                    BlockPos stepped = null;
                    for (int[] dir : List.of(new int[]{1, 0}, new int[]{-1, 0}, new int[]{0, 1}, new int[]{0, -1})) {
                        for (int dy : new int[]{0, 1}) {
                            BlockPos stand = bridgeAt.offset(dir[0], dy, dir[1]);
                            if (!McNavPassage.canStand(level, stand)) continue;
                            if (deckLinked(stand, decks, level)) {
                                stepped = stand;
                                break;
                            }
                        }
                        if (stepped != null) break;
                    }
                    if (stepped != null) {
                        linked = true;
                        bridgeAt = stepped;
                        break;
                    }
                    if (bestNext == null) break;
                    chain.add(bestNext);
                    bridgeAt = bestNext.above();
                    linked = deckLinked(bridgeAt, decks, level);
                }
                // Even without a deck BFS hit, a ridge-height stand close enough for
                // WORKING pathfinding is a successful tower plan.
                if (!linked && bridgeAt.getY() >= target.getY() - 1
                        && bridgeAt.atY(target.getY()).distManhattan(target) <= 6) {
                    linked = true;
                }
                if (!linked) {
                    noLink++;
                    continue;
                }
                if (!jumpSpace(base, chain, p -> passableStandCell(level, p))) {
                    badJump++;
                    continue;
                }
                return chain;
            }
            if (adj > 0 && level.getGameTime() % 200L == 0L) {
                Civitas.LOGGER.info(
                        "Roof skirt fail target={} base={} decks={} adj={} blocked={} noNeighbor={} badChain={} badTop={} noLink={} badJump={} origin={},{}/{}",
                        target, base, decks.size(), adj, blocked, noNeighbor, badChain, badTop, noLink, badJump,
                        building.originX, building.originY, building.originZ);
            }
            return null;
        }

        private static boolean deckLinked(BlockPos stand, List<BlockPos> decks, ServerLevel level) {
            for (BlockPos deck : decks) {
                // WORKING pathfinding covers the last stretch once the temporary
                // tower tops out near the ridge (hall climbs often finished 4–6
                // manhattan from the work cell).
                if (deck.distManhattan(stand) <= 6 || deck.equals(stand)) return true;
            }
            return deckWalkReaches(level, stand, decks, 24);
        }

        private static boolean deckWalkReaches(ServerLevel level, BlockPos start, List<BlockPos> goals, int limit) {
            Set<BlockPos> goalSet = new HashSet<>(goals);
            ArrayDeque<BlockPos> q = new ArrayDeque<>();
            HashSet<BlockPos> seen = new HashSet<>();
            q.add(start);
            seen.add(start);
            int steps = 0;
            while (!q.isEmpty() && steps++ < limit * 12) {
                BlockPos at = q.removeFirst();
                if (goalSet.contains(at)) return true;
                if (seen.size() > limit * 6) break;
                for (var dir : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                    BlockPos n = at.relative(dir);
                    if (!seen.add(n)) continue;
                    // Walk finished deck stands and open air at the same Y.
                    if (!(McNavPassage.canStand(level, n) || passableStandCell(level, n)
                            && floorSupports(level, n))) continue;
                    q.add(n);
                }
                // Step up onto a finished spruce course when the temporary tower
                // tops out one below the walkable ridge stand.
                BlockPos up = at.above();
                if (seen.add(up) && McNavPassage.canStand(level, up)) {
                    q.add(up);
                }
            }
            return false;
        }

        private static List<BlockPos> findChainStep(ServerLevel level, LiveBody live, BuildingInstance building,
                                                     Set<BlockPos> blueprint, BlockPos target, BlockPos base,
                                                     int steps, int depth, BlockPos previous,
                                                     List<BlockPos> chain, Set<BlockPos> used,
                                                     List<int[]> dirs) {
            if (depth == steps) {
                BlockPos aboveLast = chain.getLast().above();
                BlockPos top = passableStandCell(level, aboveLast) ? aboveLast : null;
                BlockPos deckStand = null;
                BlockPos from = chain.size() >= 2 ? chain.get(chain.size() - 2).above() : base;
                if (top == null && floorSupports(level, aboveLast.above())
                        && McNavPassage.canStand(level, aboveLast.above())
                        && deckStepReachable(from, aboveLast.above())) {
                    deckStand = aboveLast.above();
                    top = deckStand;
                }
                // Standing in the work cell is never valid. Standing directly under
                // it is required on a nearly finished ridge: neighbouring roof cells
                // are already solid, so the only open top is the air below the target.
                if (top == null || top.equals(target)
                        || !jumpSpace(base, chain, p -> passableStandCell(level, p))) {
                    return null;
                }
                if (deckStand == null) {
                    if (!passableStandCell(level, top)
                            || (!top.above().equals(target) && !passableStandCell(level, top.above()))) {
                        return null;
                    }
                }
                if (top.above().equals(target)
                        || CitizenBlocks.couldReach(top, target, 0.6D)
                        && CitizenBlocks.clearSight(level, top, target, live.citizen)
                        || roofLanding(level, building, top, target)) {
                    return new ArrayList<>(chain);
                }
                return null;
            }
            int y = base.getY() + depth;
            boolean deckFinal = depth + 1 == steps && target.getY() - base.getY() == steps + 1;
            for (int[] dir : dirs) {
                BlockPos cell = new BlockPos(previous.getX() + dir[0], y, previous.getZ() + dir[1]);
                // Height fixes the depth. Check launch clearance locally so failed
                // suffixes can be shared by all routes reaching this cell.
                if (!used.add(cell) || !validStepCell(level, live, building, blueprint, target, cell, deckFinal)
                        || (!deckFinal && depth + 1 < steps && !passableStandCell(level, cell.above(3)))) {
                    continue;
                }
                chain.add(cell);
                List<BlockPos> found = findChainStep(level, live, building, blueprint, target,
                        base, steps, depth + 1, cell, chain, used, dirs);
                if (found != null) {
                    return found;
                }
                chain.removeLast();
            }
            return null;
        }

        private static boolean roofLanding(ServerLevel level, BuildingInstance building, BlockPos top, BlockPos target) {
            // Ridge courses sit at origin+7 on the charter hall; keep the helper
            // available there instead of only on taller warehouse roofs.
            if (target.getY() - building.originY < 7 || top.getY() < target.getY() - 1) return false;
            for (var direction : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                var landing = top.relative(direction);
                if (!building.contains(landing) || !level.isLoaded(landing)
                        || !(level.getBlockState(landing).is(net.minecraft.tags.BlockTags.SLABS)
                        || floorSupports(level, landing.above()))
                        || !passableStandCell(level, landing.above()) || !passableStandCell(level, landing.above(2))
                        || !passableStandCell(level, top.above(2))) continue;
                return true;
            }
            return false;
        }

        private static boolean validStepCell(ServerLevel level, LiveBody live, BuildingInstance building,
                                             Set<BlockPos> blueprint, BlockPos target, BlockPos cell) {
            return validStepCell(level, live, building, blueprint, target, cell, false);
        }

        private static boolean validStepCell(ServerLevel level, LiveBody live, BuildingInstance building,
                                             Set<BlockPos> blueprint, BlockPos target, BlockPos cell,
                                             boolean deckFinal) {
            // Late ridge work packs the interior. Allow a one-block skirt outside
            // the footprint so temporary stairs can climb past a finished deck.
            if (!level.hasChunkAt(cell) || !(building.contains(cell) || aboveSitePost(building.ringPosts, cell)
                    || nearFootprint(building, cell, 3))
                    || !level.getBlockState(cell).isAir()
                    || cell.equals(target)
                    || McBuildModule.playerLocked(level, cell.getX(), cell.getY(), cell.getZ())
                    || occupiedByOther(level, live.citizen.getUUID(), cell)) {
                return false;
            }
            if (deckFinal) {
                // Final step sits under an already-solid deck; body clearance is
                // checked on the stand above that deck, not through the floor.
                BlockPos stand = cell.above().above();
                return floorSupports(level, stand) && McNavPassage.canStand(level, stand);
            }
            return passableStandCell(level, cell.above()) && passableStandCell(level, cell.above(2));
        }

        private static boolean nearFootprint(BuildingInstance building, BlockPos cell, int margin) {
            int[] size = building.footprint();
            return cell.getX() >= building.originX - margin
                    && cell.getZ() >= building.originZ - margin
                    && cell.getX() < building.originX + size[0] + margin
                    && cell.getZ() < building.originZ + size[1] + margin
                    && cell.getY() >= building.originY
                    && cell.getY() <= building.originY + 16;
        }

        private static boolean passableStandCell(ServerLevel level, BlockPos pos) {
            BlockState state = level.getBlockState(pos);
            return (state.isAir() || state.canBeReplaced()) && state.getFluidState().isEmpty();
        }

        private static boolean floorSupports(ServerLevel level, BlockPos base) {
            BlockPos floor = base.below();
            return level.hasChunkAt(floor)
                    && level.getBlockState(floor).isFaceSturdy(level, floor,
                    net.minecraft.core.Direction.UP);
        }

        private static String materialFor(String targetItem, int cobble, int dirt, int planks, int steps) {
            String solid = selectAccessMaterial(targetItem, cobble, 0, dirt, 0, steps);
            if (solid != null) return solid;
            return planks >= steps + (PLANK.equals(targetItem) ? 1 : 0) ? PLANK : null;
        }

        private static Block blockFor(String itemId) {
            if (COBBLE.equals(itemId)) return Blocks.COBBLESTONE;
            if (DIRT.equals(itemId)) return Blocks.DIRT;
            if (PLANK.equals(itemId)) return Blocks.OAK_PLANKS;
            return null;
        }

        private static boolean occupiedByOther(ServerLevel level, UUID selfId, BlockPos cell) {
            AABB box = new AABB(cell.getX() + 0.05D, cell.getY() + 0.05D, cell.getZ() + 0.05D,
                    cell.getX() + 0.95D, cell.getY() + 0.95D, cell.getZ() + 0.95D);
            for (LivingEntity entity : level.getEntitiesOfClass(LivingEntity.class, box,
                    entity -> entity.isAlive() && !entity.isSpectator()
                            && !entity.getUUID().equals(selfId))) {
                return true;
            }
            return false;
        }

        private void remember() {
            NewTownAccessSavedData data = NewTownAccessSavedData.get(level.getServer());
            if (owned.isEmpty()) {
                data.remove(building.id);
                return;
            }
            data.put(new NewTownAccessSavedData.Entry(building.id, builderId,
                    level.dimension().location().toString(), target, baseStand, itemId, planned, owned));
        }

        private boolean matchesOwnedBlock(BlockPos cell) {
            return block != null && level.getBlockState(cell).is(block);
        }

        @Override
        public boolean tick(LiveBody live, NewTownBrain.Depot depot, BuildingInstance building,
                            BlockPos currentTarget, String currentMaterial) {
            phaseTicks++;
            return switch (phase) {
                case FETCH -> fetch(live, depot);
                case BUILD -> build(live);
                case CLIMB -> climb(live);
                case WORKING -> working(live, currentTarget);
                case DESCEND -> {
                    // descend returns cleanup completion, not permission to run a second task.
                    descend(live);
                    yield true;
                }
            };
        }

        private boolean fetch(LiveBody live, NewTownBrain.Depot depot) {
            int remaining = planned.size() - owned.size();
            var task = TownStructures.currentBuildTarget(building);
            int reserve = task != null && itemId.equals(task.itemId()) ? 1 : 0;
            int needInBag = Math.max(0, remaining + reserve - live.count(itemId));
            if (needInBag <= 0) {
                phase = Phase.BUILD;
                phaseTicks = 0;
                return true;
            }
            if (depot == null || depot.count(itemId) <= 0) {
                live.activity("等待临时登高材料");
                if (phaseTicks > 80) {
                    live.activity("缺临时登高方块");
                    remember();
                    finished = true;
                }
                return true;
            }
            BlockPos chest = new BlockPos(depot.x(), depot.y(), depot.z());
            if (!CitizenBlocks.inReach(live.citizen, chest)) {
                live.approachWarehouse(chest, level.getGameTime());
                if (depot instanceof WarehouseDepot warehouse && live.pickupStand == null
                        && warehouse.town.warehouse() != null && !warehouse.town.warehouse().contains(live.feet()))
                    live.moveToStand(SitePlots.outsideEntrance(warehouse.town.warehouse()));
                live.activity(depot instanceof WarehouseDepot ? "去仓库领临时登高方块" : "去工地箱取临时登高方块");
                if (phaseTicks > 600) {
                    live.activity("临时登高取料超时");
                    finished = true;
                }
                return true;
            }
            int got = depot.withdraw(live, itemId, needInBag);
            live.activity(got > 0 ? "拿到临时登高方块" : "临时登高方块取不出");
            if (got > 0 && live.count(itemId) >= remaining + reserve) {
                phase = Phase.BUILD;
                phaseTicks = 0;
            }
            return true;
        }

        private boolean build(LiveBody live) {
            // Upper stair cells intentionally occupy headroom above lower ones.
            // Treat the planned column as open so placing step 3 does not make
            // jumpSpace fail on step 0's above(2).
            if (!jumpSpace(baseStand, planned,
                    p -> planned.contains(p) || owned.contains(p) || passableStandCell(level, p))) {
                beginDescend();
                return true;
            }
            int remaining = planned.size() - owned.size();
            var task = TownStructures.currentBuildTarget(building);
            if (live.count(itemId) < remaining + (task != null && itemId.equals(task.itemId()) ? 1 : 0)) {
                phase = Phase.FETCH;
                phaseTicks = 0;
                return true;
            }
            for (int i = 0; i < planned.size(); i++) {
                BlockPos cell = planned.get(i);
                if (owned.contains(cell)) {
                    if (!matchesOwnedBlock(cell)) {
                        owned.remove(cell);
                        remember();
                        Civitas.LOGGER.info("NEWACCESS foreign-change cell={} leftInPlace=true", cell);
                        beginDescend();
                        return true;
                    }
                    continue;
                }
                BlockPos stand = i == 0 ? baseStand : planned.get(i - 1).above();
                boolean onStand = live.feet().equals(stand)
                        || (i > 0 && live.feet().equals(planned.get(i - 1)));
                if (!CitizenBlocks.inReach(live.citizen, cell)
                        || (!onStand && !live.feet().equals(stand))) {
                    // Tall warehouse columns need more than 500 ticks between
                    // treads; 1202 stalled at feet drifting to z=141 off the
                    // column while placing y=76/77 (R348).
                    if (phaseTicks > 1200) {
                        beginDescend();
                        return true;
                    }
                    // Nudge toward the exact tread briefly; if still only
                    // adjacent but inReach, fall through and place anyway.
                    if (!CitizenBlocks.inReach(live.citizen, cell) || phaseTicks < 30
                            || live.feet().distManhattan(stand) > 2) {
                        live.moveToStand(stand);
                        live.activity("搭设临时阶梯");
                        return true;
                    }
                }
                if (!level.getBlockState(cell).isAir()
                        || McBuildModule.playerLocked(level, cell.getX(), cell.getY(), cell.getZ())
                        || occupiedByOther(level, live.citizen.getUUID(), cell)) {
                    civitasLog("NEWACCESS blocked cell=" + cell + " state=" + level.getBlockState(cell));
                    beginDescend();
                    return true;
                }
                if (!live.take(itemId, 1)) {
                    phase = Phase.FETCH;
                    phaseTicks = 0;
                    return true;
                }
                BlockState placed = block.defaultBlockState();
                if (!CitizenBlocks.place(level, live.citizen, cell, placed)) {
                    live.give(itemId, 1);
                    live.activity("临时阶梯放置失败");
                    beginDescend();
                    return true;
                }
                owned.add(cell);
                remember();
                // Fresh budget for the next tread — do not let the climb-up
                // walk inherit the time spent placing lower cells.
                phaseTicks = 0;
                Civitas.LOGGER.info("NEWACCESS place cell={} item={} owned={}/{} inventory={}",
                        cell, itemId, owned.size(), planned.size(), live.count(itemId));
                if (owned.size() >= planned.size()) {
                    phase = Phase.CLIMB;
                    phaseTicks = 0;
                }
                return true;
            }
            phase = Phase.CLIMB;
            phaseTicks = 0;
            return true;
        }

        private boolean climb(LiveBody live) {
            if (!allOwnedPresent()) {
                beginDescend();
                return true;
            }
            if (live.feet().equals(topStand) && live.citizen.onGround()) {
                live.citizen.getNavigation().stop();
                live.activity("到达上层施工位");
                phase = Phase.WORKING;
                phaseTicks = 0;
                Civitas.LOGGER.info("NEWACCESS top feet={} target={} owned={}",
                        live.feet(), target, owned.size());
                return false;
            }
            // 1-wide cobble towers often strand pathfinding one tread below the
            // planned topStand (R348: feet stuck at y=76 for top y=78). Jump while
            // aligned on the column instead of timing out into descend.
            BlockPos feet = live.feet();
            if (feet.getX() == topStand.getX() && feet.getZ() == topStand.getZ()
                    && feet.getY() < topStand.getY()) {
                live.citizen.getJumpControl().jump();
                live.citizen.getMoveControl().setWantedPosition(
                        topStand.getX() + 0.5D, topStand.getY(), topStand.getZ() + 0.5D, 0.85D);
            } else {
                live.moveToStand(topStand);
            }
            live.activity("沿临时阶梯登高");
            if (phaseTicks > 1200) {
                beginDescend();
            }
            return true;
        }

        private boolean working(LiveBody live, BlockPos currentTarget) {
            if ((!building.status.underWorks() && !building.isOperational()) || !target.equals(currentTarget)) {
                beginDescend();
                return true;
            }
            if (!CitizenBlocks.inReach(live.citizen, target)) {
                if (!allOwnedPresent()) {
                    beginDescend();
                    return true;
                }
                // Stay planted on the planned top stand briefly before hunting
                // alternate roof approaches. Leaving early made the builder path
                // back to ground and abort towers that were only one tick from placing.
                if (!live.feet().equals(topStand) && phaseTicks < 40) {
                    live.moveToStand(topStand);
                    live.activity("回到上层施工位");
                    return true;
                }
                // StepAccess often tops out on a skirt pad several cells from a
                // packed ridge cell (R345: top 165,77,144 vs target 158,77,144).
                // reachableApproach alone cannot path the finished spruce deck;
                // walk clearSight roof ledges toward the work cell first.
                if (phaseTicks % 8 == 1) {
                    BlockPos feet = live.feet();
                    BlockPos best = null;
                    double bestScore = Double.MAX_VALUE;
                    for (var pos : BlockPos.betweenClosed(target.offset(-5, -2, -5), target.offset(5, 1, 5))) {
                        if (pos.equals(target) || !level.isLoaded(pos) || !McNavPassage.canStand(level, pos)
                                || !CitizenBlocks.couldReach(pos, target, 0.6D)
                                || !CitizenBlocks.clearSight(level, pos, target, live.citizen)) continue;
                        double score = pos.distSqr(target) + 0.15D * pos.distSqr(feet);
                        if (score < bestScore) {
                            bestScore = score;
                            best = pos.immutable();
                        }
                    }
                    if (best != null && !best.equals(feet)) {
                        // Refresh budget while closing on the ridge.
                        if (best.distSqr(target) + 1.0D < feet.distSqr(target)) {
                            phaseTicks = Math.min(phaseTicks, 200);
                        }
                        live.moveToStand(best);
                        live.activity("沿屋面接近屋脊");
                        Civitas.LOGGER.info("NEWACCESS ridge via={} feet={} target={}", best, feet, target);
                        return true;
                    }
                    var stand = live.reachableApproach(target);
                    if (stand != null && stand.getY() >= topStand.getY() - 1) {
                        live.moveToStand(stand);
                        live.activity("沿屋面接近屋脊");
                        return true;
                    }
                } else {
                    live.activity("沿屋面接近屋脊");
                }
                if (phaseTicks > 1200) {
                    beginDescend();
                    return true;
                }
                return true;
            }
            // Let the ordinary NEW construction step run from the real upper
            // stand. The active access stays owned until the target advances.
            return false;
        }

        private boolean allOwnedPresent() {
            if (owned.size() < planned.size()) return false;
            for (BlockPos cell : owned) {
                if (!matchesOwnedBlock(cell)) return false;
            }
            return true;
        }

        private void beginDescend() {
            phase = Phase.DESCEND;
            phaseTicks = 0;
            Civitas.LOGGER.info("NEWACCESS descend target={} owned={}/{}", target,
                    owned.size(), planned.size());
        }

        @Override
        public boolean cleanupTick(LiveBody live) {
            if (!owned.isEmpty()) {
                if (phase != Phase.DESCEND) {
                    beginDescend();
                }
                phaseTicks++;
                return descend(live);
            }
            finished = true;
            return true;
        }

        private BlockPos descentStand;
        private BlockPos descentCell;

        private boolean restoreLanding(LiveBody live, BlockPos remaining) {
            if (live.feet().getY() <= remaining.getY() + 1 || live.count(itemId) < 1) return false;
            for (BlockPos p : planned) {
                if (p.getY() <= remaining.getY() || p.getY() >= live.feet().getY()
                        || !(building.contains(p) || aboveSitePost(building.ringPosts, p))
                        || !level.isLoaded(p) || !level.getBlockState(p).isAir()
                        || McBuildModule.playerLocked(level, p.getX(), p.getY(), p.getZ())
                        || occupiedByOther(level, builderId, p) || !CitizenBlocks.inReach(live.citizen, p)
                        || !passableStandCell(level, p.above()) || !passableStandCell(level, p.above(2))) continue;
                if (!live.take(itemId, 1)) return false;
                if (!CitizenBlocks.place(level, live.citizen, p, block.defaultBlockState())) {
                    live.give(itemId, 1);
                    return false;
                }
                owned.add(p);
                remember();
                live.activity("补回下梯落脚点");
                Civitas.LOGGER.info("NEWACCESS landing {} stock={}", p, live.count(itemId));
                return true;
            }
            return false;
        }

        private boolean descend(LiveBody live) {
            while (!owned.isEmpty()) {
                BlockPos cell = owned.getLast();
                if (!matchesOwnedBlock(cell)) {
                    owned.remove(cell);
                    remember();
                    Civitas.LOGGER.info("NEWACCESS foreign-change cell={} leftInPlace=true", cell);
                    continue;
                }
                if (occupiedByOther(level, live.citizen.getUUID(), cell)) {
                    live.activity("临时阶梯有人占用");
                    return false;
                }
                BlockPos expected = cell.above();
                // Old saves may have a roof placed over a worker balanced on the edge
                // of the next stair. Walk off towards the clear, supported floor below.
                BlockPos feet = live.feet();
                if (live.citizen.onGround() && canStepOffEdge(feet, cell,
                        p -> passableStandCell(level, p), p -> floorSupports(level, p))) {
                    live.citizen.getNavigation().stop();
                    live.citizen.getMoveControl().setWantedPosition(feet.getX() + 0.5, feet.getY(), feet.getZ() + 0.5, 0.6);
                    live.activity("退离受阻梯沿");
                    return false;
                }
                if (live.citizen.onGround() && feet.getY() == expected.getY() && !feet.equals(expected)
                        && live.canReachStand(expected) && phaseTicks < 80) {
                    live.moveToStand(expected);
                    live.activity("走回梯面");
                    return false;
                }
                // R347: soft-lock at 走回梯面@(155,75,141) while expected tread stayed
                // unreachable in practice; after a short budget continue teardown.
                if (!safeToRemoveStep(feet.getY(), cell.getY(), live.citizen.onGround())
                        || !CitizenBlocks.inReach(live.citizen, cell)) {
                    if (live.citizen.onGround()) {
                        if (!cell.equals(descentCell) || phaseTicks % 40 == 0) {
                            descentCell = cell;
                            descentStand = expected;
                            if (!live.canReachStand(expected)) {
                                if (restoreLanding(live, cell)) return false;
                                BlockPos side = live.reachableApproach(cell, null, -2, 1);
                                descentStand = side == null || side.equals(feet) ? baseStand : side;
                            }
                        }
                        live.moveToStand(descentStand);
                    }
                    live.activity("沿临时阶梯回收");
                    return false;
                }
                live.citizen.getNavigation().stop();
                if (!level.destroyBlock(cell, false)) {
                    live.activity("临时阶梯拆除失败");
                    return false;
                }
                owned.remove(cell);
                live.give(itemId, 1);
                remember();
                live.activity("回收临时阶梯");
                Civitas.LOGGER.info("NEWACCESS remove cell={} item={} owned={}/{} inventory={}",
                        cell, itemId, owned.size(), planned.size(), live.count(itemId));
                return false;
            }
            finished = true;
            NewTownAccessSavedData.get(level.getServer()).remove(building.id);
            Civitas.LOGGER.info("NEWACCESS done target={} item={} inventory={}", target, itemId,
                    live.count(itemId));
            return true;
        }

        private static void civitasLog(String text) {
            Civitas.LOGGER.info(text);
        }
    }

    static final class ScaffoldAccess implements SiteAccess {
        private static final String SCAFFOLD = "minecraft:scaffolding";
        private enum Phase { FETCH, BUILD, CLIMB, WORKING, RETURN_TO_TOP, DESCEND, GROUND_FETCH, FAILED }

        private final ServerLevel level;
        private final BlockPos target;
        private final BlockPos column;
        private final BlockPos baseStand;
        private final int baseY;
        private final int topY;
        private final BlockPos topStand;
        private final List<BlockPos> cells;
        private final int startPlaced;
        private final BuildingInstance building;
        private final UUID builderId;
        private final boolean persistent;
        private final Set<BlockPos> ownedPlaced = new HashSet<>();
        private int lastPlaced;
        private Phase phase = Phase.FETCH;
        private int phaseTicks;
        private int pendingRemoveY;
        private boolean descendForFetch;
        private boolean finished;

        private ScaffoldAccess(BlockPos target, BlockPos column, BlockPos baseStand, int baseY, int topY,
                               int startPlaced, BuildingInstance building, UUID builderId, ServerLevel level,
                               boolean persistent) {
            this.level = level;
            this.target = target.immutable();
            this.column = column.immutable();
            this.baseStand = baseStand.immutable();
            this.baseY = baseY;
            this.topY = topY;
            this.topStand = new BlockPos(column.getX(), topY + 1, column.getZ());
            List<BlockPos> list = new ArrayList<>();
            for (int y = baseY; y <= topY; y++) {
                list.add(new BlockPos(column.getX(), y, column.getZ()));
            }
            this.cells = List.copyOf(list);
            this.startPlaced = startPlaced;
            this.lastPlaced = startPlaced;
            this.building = building;
            this.builderId = builderId;
            this.persistent = persistent;
        }

        // Scaffolding and stairs share one site record. Restore only the listed
        // cells of this vertical column, never other scaffolding in the vicinity.
        private void remember() {
            var records = NewTownAccessSavedData.get(level.getServer());
            var prior = records.find(building.id);
            if (prior != null && (prior.column() == null || !builderId.equals(prior.builderId()))) return;
            if (ownedPlaced.isEmpty()) {
                if (prior != null) records.remove(building.id);
                return;
            }
            var state = new NewTownAccessSavedData.Column(phase.name(), persistent, descendForFetch,
                    pendingRemoveY, lastPlaced);
            var entry = new NewTownAccessSavedData.Entry(building.id, builderId,
                    level.dimension().location().toString(), target, baseStand, SCAFFOLD, cells,
                    cells.stream().filter(ownedPlaced::contains).toList(), state);
            if (!entry.equals(prior)) records.put(entry);
        }

        static boolean validColumn(List<BlockPos> plan, List<BlockPos> owned, BlockPos base) {
            if (plan.isEmpty() || plan.size() > 6 || owned.isEmpty() || !plan.containsAll(owned)
                    || new HashSet<>(owned).size() != owned.size()) return false;
            var first = plan.getFirst();
            if (base.getY() != first.getY() || base.distManhattan(first) != 1) return false;
            for (int i = 0; i < plan.size(); i++) if (!plan.get(i).equals(first.above(i))) return false;
            return true;
        }

        static ScaffoldAccess resume(ServerLevel level, BuildingInstance building, NewTownAccessSavedData.Entry entry) {
            var state = entry.column();
            var plan = entry.planned();
            if (state == null || !entry.buildingId().equals(building.id) || !SCAFFOLD.equals(entry.itemId())
                    || !level.dimension().location().toString().equals(entry.dimension())
                    || !validColumn(plan, entry.owned(), entry.baseStand())
                    || !building.contains(entry.target()) || !level.hasChunkAt(plan.getFirst())) return null;
            var first = plan.getFirst();
            int top = plan.getLast().getY();
            if (Math.abs(first.getX() - entry.target().getX()) > 3
                    || Math.abs(first.getZ() - entry.target().getZ()) > 3
                    || top != Math.min(first.getY() + 5, entry.target().getY())) return null;
            var access = new ScaffoldAccess(entry.target(), first.atY(entry.target().getY()), entry.baseStand(),
                    first.getY(), top, state.lastPlaced(), building, entry.builderId(), level, state.persistent());
            try {
                access.phase = Phase.valueOf(state.phase());
            } catch (IllegalArgumentException invalid) {
                return null;
            }
            access.pendingRemoveY = state.nextY();
            access.descendForFetch = state.fetching();
            for (var cell : entry.owned()) {
                if (level.getBlockState(cell).is(Blocks.SCAFFOLDING)
                        && !McBuildModule.playerLocked(level, cell.getX(), cell.getY(), cell.getZ())) {
                    access.ownedPlaced.add(cell);
                }
            }
            access.remember();
            if (access.ownedPlaced.isEmpty()) return null;
            Civitas.LOGGER.info("SCAFFOLD restored site={} builder={} phase={} owned={}",
                    building.id, entry.builderId(), access.phase, access.ownedPlaced.size());
            return access;
        }

        static boolean scaffoldColumnCollides(Set<BlockPos> pending, int cx, int cz, int baseY, int topY,
                                               BlockPos baseStand, BlockPos topStand) {
            if (pending == null || pending.isEmpty()) return false;
            for (int y = baseY; y <= topY; y++) {
                if (pending.contains(new BlockPos(cx, y, cz))) return true;
            }
            return pending.contains(topStand) || pending.contains(topStand.above())
                    || pending.contains(baseStand) || pending.contains(baseStand.above());
        }

        static boolean reuseRoofColumn(int height, boolean soloHall) {
            // The hall's first continuous roof is at +5. From +6 onward
            // several work cells can only be reached by walking on that roof.
            return height >= (soloHall ? 6 : 7);
        }

        static ScaffoldAccess plan(ServerLevel level, LiveBody live, BuildingInstance building, BlockPos target,
                                   boolean soloHall) {
            if (!(live.citizen.onGround() || live.citizen.isInWater() || live.citizen.isInLava())) return null;
            boolean persistentCandidate = reuseRoofColumn(target.getY() - building.originY, soloHall);
            Set<BlockPos> pending = new HashSet<>();
            if (persistentCandidate && building.type() != null) {
                int view = building.status == BuildingStatus.UPGRADING && building.upgradeTarget > 0
                        ? building.upgradeTarget : building.level;
                for (BuildingType.BuildStep step : building.type().buildSteps(view)) {
                    TownStructures.BuildTarget planned = TownStructures.targetFor(building, step);
                    if (planned != null && !TownStructures.equivalent(
                            level.getBlockState(planned.pos()), planned.state())) {
                        pending.add(planned.pos().immutable());
                    }
                }
            }
            List<int[]> offsets = new ArrayList<>();
            for (int dx = -3; dx <= 3; dx++) {
                for (int dz = -3; dz <= 3; dz++) {
                    if ((dx == 0 && dz == 0) || Math.max(Math.abs(dx), Math.abs(dz)) > 3) continue;
                    offsets.add(new int[]{dx, dz});
                }
            }
            offsets.sort((a, b) -> {
                int da = Math.abs(a[0]) + Math.abs(a[1]);
                int db = Math.abs(b[0]) + Math.abs(b[1]);
                return da != db ? Integer.compare(da, db)
                        : Integer.compare(Math.abs(a[1]), Math.abs(b[1]));
            });
            for (int[] off : offsets) {
                int cx = target.getX() + off[0];
                int cz = target.getZ() + off[1];
                BlockPos column = new BlockPos(cx, target.getY(), cz);
                int baseY = target.getY();
                while (baseY > level.getMinBuildHeight()) {
                    BlockPos below = new BlockPos(cx, baseY - 1, cz);
                    BlockState state = level.getBlockState(below);
                    if (!(state.isAir() || state.canBeReplaced())
                            || McBuildModule.playerLocked(level, cx, baseY - 1, cz)) {
                        break;
                    }
                    baseY--;
                }
                BlockPos support = new BlockPos(cx, baseY - 1, cz);
                if (!level.getBlockState(support).isFaceSturdy(level, support,
                        net.minecraft.core.Direction.UP)) {
                    continue;
                }
                int topY = Math.min(target.getY(), baseY + 5);
                if (topY < baseY) continue;
                BlockPos topStand = new BlockPos(cx, topY + 1, cz);
                BlockState body = level.getBlockState(topStand);
                BlockState head = level.getBlockState(topStand.above());
                if (!(body.isAir() || body.canBeReplaced())
                        || !(head.isAir() || head.canBeReplaced())) continue;
                if (!CitizenBlocks.couldReach(topStand, target, 0.6D)
                        || !CitizenBlocks.clearSight(level, topStand, target, live.citizen)) continue;
                boolean clear = true;
                for (int y = baseY; y <= topY; y++) {
                    BlockPos cell = new BlockPos(cx, y, cz);
                    BlockState state = level.getBlockState(cell);
                    if (!(state.isAir() || state.canBeReplaced())
                            || McBuildModule.playerLocked(level, cx, y, cz)
                            || occupiedByOther(level, live.citizen.getUUID(), cell)) {
                        clear = false;
                        break;
                    }
                }
                if (!clear) continue;
                BlockPos base = null;
                for (net.minecraft.core.Direction dir : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                    BlockPos candidate = new BlockPos(cx + dir.getStepX(), baseY, cz + dir.getStepZ());
                    BlockPos standFloor = candidate.below();
                    if (candidate.equals(target) || !live.canReachStand(candidate)
                            || occupiedByOther(level, live.citizen.getUUID(), candidate)
                            || !level.getBlockState(standFloor).isCollisionShapeFullBlock(level, standFloor)) {
                        continue;
                    }
                    if (persistentCandidate && scaffoldColumnCollides(
                            pending, cx, cz, baseY, topY, candidate, topStand)) continue;
                    base = candidate;
                    break;
                }
                if (base != null) {
                    return new ScaffoldAccess(target, column, base, baseY, topY, TownStructures.placedSteps(building),
                            building, live.citizen.getUUID(), level, persistentCandidate);
                }
            }
            if (live.citizen.tickCount % 40 == 0) {
                com.civitas.Civitas.LOGGER.info("SCAFFOLDPLAN none target={} feet={} reach={} approach={}",
                        target, live.citizen.blockPosition(),
                        CitizenBlocks.inReach(live.citizen, target), live.hasReachableApproach(target));
            }
            return null;
        }

        @Override
        public BuildingInstance owner() {
            return building;
        }

        @Override
        public UUID actorId() {
            return builderId;
        }

        @Override
        public boolean isFinished() {
            return finished;
        }

        @Override
        public boolean tick(LiveBody live, NewTownBrain.Depot depot, BuildingInstance building,
                     BlockPos currentTarget, String currentMaterial) {
            phaseTicks++;
            switch (phase) {
                case FETCH -> fetch(live, depot);
                case BUILD -> build(live);
                case CLIMB -> climb(live);
                case RETURN_TO_TOP -> {
                    if (settleAt(live, topStand)) {
                        beginDescend(building, true);
                    }
                    return true;
                }
                case WORKING -> {
                    if (TownStructures.placedSteps(building) > lastPlaced) {
                        lastPlaced = TownStructures.placedSteps(building);
                        // An upgrade is not complete after this one cell. The
                        // previous target is replaced in place and the next
                        // upgrade target may still need this same valid column;
                        // the scaffold owner decides when to descend/recycle.
                        if (building.status != BuildingStatus.UPGRADING
                                && (!persistent || TownStructures.placedSteps(building) >= TownStructures.totalSteps(building))) {
                            beginDescend(building, false);
                            return true;
                        }
                    }
                    // An upgrade cell is allowed to be a non-persistent (lower)
                    // target while a valid scaffold column is still owned. Keep
                    // using the real column until the material actually runs
                    // out, then descend the same way as a roof worker would.
                    if ((building.status != BuildingStatus.UPGRADING && !persistent)
                            || currentTarget == null || currentMaterial == null
                            || currentMaterial.isBlank()) {
                        return false;
                    }
                    if (live.citizen.countItem(currentMaterial) <= 0) {
                        // Never let the roof worker run the ordinary fetch navigation:
                        // return to the same valid column and descend to the ground
                        // before the real site chest is used. The previous target
                        // has just been replaced in place, so the worker may already
                        // be standing on this column's base rather than at the top.
                        if (live.citizen.getY() <= baseY + 1.2D) {
                            if (!live.citizen.blockPosition().equals(baseStand)) {
                                live.moveToStand(baseStand);
                                live.activity("返回脚手架下柱取料");
                                return true;
                            }
                            phase = Phase.GROUND_FETCH;
                            phaseTicks = 0;
                            live.activity("下柱取料");
                            return true;
                        }
                        phase = Phase.RETURN_TO_TOP;
                        phaseTicks = 0;
                        return true;
                    }
                    if (CitizenBlocks.inReach(live.citizen, currentTarget)
                            || live.hasReachableApproach(currentTarget)) {
                        return false;
                    }
                    if (live.citizen.getY() <= baseY + 1.2D) {
                        if (!live.citizen.blockPosition().equals(baseStand)) {
                            live.moveToStand(baseStand);
                            live.activity("返回脚手架登顶");
                            return true;
                        }
                        if (building.status == BuildingStatus.UPGRADING && !persistent) {
                            // The current upgrade cell was deliberately left to
                            // ordinary ground navigation. Do not keep climbing
                            // the owned column for a target that never required
                            // it; descend and recycle this column first.
                            if (ownedPlaced.isEmpty()) {
                                finished = true;
                                return true;
                            }
                            live.moveToStand(baseStand);
                            beginDescend(building, false);
                            return true;
                        }
                        phase = Phase.CLIMB;
                        phaseTicks = 0;
                        climb(live);
                        return true;
                    }
                    return false;
                }
                case GROUND_FETCH -> {
                    return groundFetch(live, depot, currentMaterial);
                }
                case DESCEND -> descend(live);
                case FAILED -> {
                    live.activity("脚手架流程中止");
                    return true;
                }
            }
            return true;
        }

        private boolean settleAt(LiveBody live, BlockPos stand) {
            CitizenEntity citizen = live.citizen;
            double centerX = column.getX() + 0.5D;
            double centerZ = column.getZ() + 0.5D;
            if (citizen.blockPosition().equals(stand)) {
                double dx = citizen.getX() - centerX;
                double dz = citizen.getZ() - centerZ;
                if (dx * dx + dz * dz > 0.04D) {
                    citizen.getNavigation().stop();
                    citizen.setJumping(false);
                    citizen.getMoveControl().setWantedPosition(centerX, stand.getY(), centerZ, 0.35D);
                    live.activity("站稳回收脚手架");
                    return false;
                }
                return citizen.onGround();
            }
            // A fallback cleanup can begin while the worker is already back on
            // the ground, or while it is descending between tower cells. Plain
            // MoveControl cannot climb a scaffolding column; use the same real
            // climb input as climb() so it can reach the required stand.
            if (stand.getY() > citizen.getY() + 0.25D && columnIntact()) {
                citizen.getNavigation().stop();
                citizen.setShiftKeyDown(false);
                citizen.setJumping(true);
                citizen.getMoveControl().setWantedPosition(centerX,
                        stand.getY() + 0.45D, centerZ, 0.65D);
                if (citizen.onClimbable()) citizen.getJumpControl().jump();
                live.activity("返回原脚手架");
                return false;
            }
            double hdx = citizen.getX() - centerX;
            double hdz = citizen.getZ() - centerZ;
            if (hdx * hdx + hdz * hdz <= 9.0D && Math.abs(citizen.getY() - stand.getY()) <= 3.0D) {
                citizen.getNavigation().stop();
                citizen.setJumping(false);
                citizen.getMoveControl().setWantedPosition(centerX, stand.getY(), centerZ, 0.45D);
                live.activity("回到原脚手架");
                return false;
            }
            live.moveToStand(stand);
            live.activity("返回脚手架");
            return false;
        }

        private boolean columnIntact() {
            if (ownedPlaced.isEmpty()) return false;
            for (BlockPos cell : ownedPlaced) {
                if (!level.getBlockState(cell).is(Blocks.SCAFFOLDING)) return false;
            }
            return true;
        }

        private boolean groundFetch(LiveBody live, NewTownBrain.Depot depot, String material) {
            boolean intact = columnIntact();
            if (intact) {
                if (material == null || material.isBlank() || live.citizen.countItem(material) <= 0) {
                    return false;
                }
                if (!live.citizen.blockPosition().equals(baseStand)) {
                    live.moveToStand(baseStand);
                    live.activity("返回原柱脚");
                    return true;
                }
                phase = Phase.CLIMB;
                phaseTicks = 0;
                climb(live);
                return true;
            }
            if (live.citizen.countItem(SCAFFOLD) < cells.size()) {
                int need = cells.size() - live.citizen.countItem(SCAFFOLD);
                if (depot == null || depot.count(SCAFFOLD) <= 0) {
                    live.activity("等待脚手架");
                    return true;
                }
                BlockPos chest = new BlockPos(depot.x(), depot.y(), depot.z());
                if (!CitizenBlocks.inReach(live.citizen, chest)) {
                    live.moveTo(depot.x(), depot.y(), depot.z());
                    live.activity("去工地箱取脚手架");
                    return true;
                }
                int got = depot.withdraw(live, SCAFFOLD, Math.min(need, 16));
                live.activity(got > 0 ? "拿到脚手架" : "工地箱脚手架取不出");
                return true;
            }
            if (material == null || material.isBlank() || live.citizen.countItem(material) <= 0) {
                // On the ground the normal NEW hauling pass may fetch from the real
                // chest for the worker and let helpers keep depositing in the same
                // tick. The roof worker never runs this path.
                return false;
            }
            if (!live.citizen.blockPosition().equals(baseStand)) {
                live.moveToStand(baseStand);
                live.activity("回到原柱脚重建");
                return true;
            }
            phase = Phase.BUILD;
            phaseTicks = 0;
            build(live);
            return true;
        }
        @Override
        public boolean cleanupTick(LiveBody live) {
            phaseTicks++;
            if (phase == Phase.DESCEND) {
                descend(live);
                return finished;
            }
            if (phase == Phase.FAILED) {
                live.activity("脚手架回收中止");
                return false;
            }
            if (phase == Phase.CLIMB) {
                climb(live);
                return false;
            }
            if (phase == Phase.GROUND_FETCH) {
                if (ownedPlaced.isEmpty()) {
                    finished = true;
                    return true;
                }
                if (!live.citizen.blockPosition().equals(baseStand)) {
                    live.moveToStand(baseStand);
                    live.activity("返回脚手架回收");
                    return false;
                }
                phase = Phase.CLIMB;
                phaseTicks = 0;
                climb(live);
                return false;
            }
            if (phase == Phase.FETCH && ownedPlaced.isEmpty()) {
                finished = true;
                return true;
            }
            if (settleAt(live, topStand)) {
                beginDescend(building, false);
                descend(live);
                return finished;
            }
            return false;
        }

        private void beginDescend(BuildingInstance owner, boolean forFetch) {
            this.descendForFetch = forFetch;
            com.civitas.Civitas.LOGGER.info("SCAFFOLD descend target={} placed={} persistent={} reason={}",
                    target, TownStructures.placedSteps(owner), persistent, forFetch ? "fetch" : "cleanup");
            phase = Phase.DESCEND;
            pendingRemoveY = topY;
            phaseTicks = 0;
        }
        private void fetch(LiveBody live, NewTownBrain.Depot depot) {
            int have = live.citizen.countItem(SCAFFOLD);
            int need = cells.size() - ownedPlaced.size() - have;
            if (need <= 0) {
                phase = Phase.BUILD;
                return;
            }
            if (depot == null || depot.count(SCAFFOLD) <= 0) {
                live.activity("等待脚手架");
                if (phaseTicks > 200) phase = Phase.FAILED;
                return;
            }
            BlockPos chest = new BlockPos(depot.x(), depot.y(), depot.z());
            if (!CitizenBlocks.inReach(live.citizen, chest)) {
                live.moveTo(depot.x(), depot.y(), depot.z());
                live.activity("去工地箱取脚手架");
                return;
            }
            int got = depot.withdraw(live, SCAFFOLD, Math.min(need, 16));
            live.activity(got > 0 ? "拿到脚手架" : "工地箱脚手架取不出");
            if (got > 0 && live.citizen.countItem(SCAFFOLD) + ownedPlaced.size() >= cells.size()) {
                phase = Phase.BUILD;
            }
            if (phaseTicks > 800) phase = Phase.FAILED;
        }

        private void build(LiveBody live) {
            if (live.citizen.countItem(SCAFFOLD) + ownedPlaced.size() < cells.size()) {
                phase = Phase.FETCH;
                return;
            }
            if (!live.citizen.blockPosition().equals(baseStand)) {
                live.moveToStand(baseStand);
                live.activity("去搭脚手架");
                if (phaseTicks > 800) phase = Phase.FAILED;
                return;
            }
            BlockPos buildFeet = live.citizen.blockPosition();
            for (BlockPos rawCell : cells) {
                BlockPos cell = rawCell.immutable();
                BlockState existing = live.level.getBlockState(cell);
                if (existing.is(Blocks.SCAFFOLDING)) {
                    // Never claim a block placed by a player or another worker.
                    continue;
                }
                if (!existing.isAir() && !existing.canBeReplaced()) {
                    live.activity("脚手架位置被占用");
                    if (ownedPlaced.isEmpty() && phaseTicks > 200) {
                        finished = true;
                    }
                    return;
                }
                if (McBuildModule.playerLocked(live.level, cell.getX(), cell.getY(), cell.getZ())
                        || cellOccupiedByOther(cell)) {
                    live.activity("脚手架位置被占用");
                    if (ownedPlaced.isEmpty() && phaseTicks > 200) {
                        finished = true;
                    }
                    return;
                }
                // Player-equivalent reach from the builder's real stand; the
                // supporting segment can occlude a ray to the new cell.
                if (!CitizenBlocks.couldReach(buildFeet, cell, 0.0D)) {
                    live.activity("脚手架位置够不到");
                    com.civitas.Civitas.LOGGER.info("SCAFFOLD fail cell={} feet={}", cell, buildFeet);
                    if (ownedPlaced.isEmpty()) {
                        finished = true;
                    } else {
                        phase = Phase.FAILED;
                    }
                    return;
                }
                if (!live.take(SCAFFOLD, 1)) {
                    phase = Phase.FETCH;
                    return;
                }
                boolean bottom = cell.getY() == baseY;
                BlockState state = Blocks.SCAFFOLDING.defaultBlockState()
                        .setValue(net.minecraft.world.level.block.ScaffoldingBlock.DISTANCE, 0)
                        .setValue(net.minecraft.world.level.block.ScaffoldingBlock.BOTTOM, bottom);
                if (!live.level.setBlock(cell, state, 3)) {
                    live.give(SCAFFOLD, 1);
                    if (ownedPlaced.isEmpty()) {
                        finished = true;
                    } else {
                        phase = Phase.FAILED;
                    }
                    return;
                }
                ownedPlaced.add(cell);
                live.activity("搭设脚手架登高");
            }
            com.civitas.Civitas.LOGGER.info("SCAFFOLD built column={} owned={} remaining={}",
                    column, ownedPlaced.size(), live.citizen.countItem(SCAFFOLD));
            phase = Phase.CLIMB;
            phaseTicks = 0;
        }
        private void climb(LiveBody live) {
            CitizenEntity citizen = live.citizen;
            citizen.getNavigation().stop();
            citizen.setShiftKeyDown(false);
            citizen.setJumping(true);
            citizen.getMoveControl().setWantedPosition(column.getX() + 0.5D,
                    topStand.getY() + 0.45D, column.getZ() + 0.5D, 0.65D);
            if (citizen.onClimbable()) citizen.getJumpControl().jump();
            live.activity("搭脚手架登高");
            if (citizen.blockPosition().equals(topStand) && citizen.onGround()
                    && Math.abs(citizen.getX() - (column.getX() + 0.5D)) <= 0.2D
                    && Math.abs(citizen.getZ() - (column.getZ() + 0.5D)) <= 0.2D) {
                citizen.setJumping(false);
                citizen.setShiftKeyDown(false);
                citizen.getMoveControl().setWantedPosition(citizen.getX(), citizen.getY(), citizen.getZ(), 0.0D);
                citizen.getNavigation().stop();
                com.civitas.Civitas.LOGGER.info("SCAFFOLD climb-top feet={} target={}", citizen.blockPosition(), target);
                phase = Phase.WORKING;
                phaseTicks = 0;
                return;
            }
            if (phaseTicks > 800) phase = Phase.FAILED;
        }

        private void descend(LiveBody live) {
            // The worker stands on the column cell above (or reaches the top
            // from that stand) and breaks it in the same order a player does:
            // top first, then each cell below from the cell it was supporting.
            if (pendingRemoveY >= baseY) {
                BlockPos cell = new BlockPos(column.getX(), pendingRemoveY, column.getZ());
                if (ownedPlaced.contains(cell)) {
                    if (live.level.getBlockState(cell).is(Blocks.SCAFFOLDING)) {
                        BlockPos expected = pendingRemoveY == topY ? topStand : cell.above();
                        if (!live.citizen.blockPosition().equals(expected)
                                || !CitizenBlocks.inReach(live.citizen, cell)) {
                            settleAt(live, expected);
                            if (phaseTicks > 800) phase = Phase.FAILED;
                            return;
                        }
                        if (McBuildModule.playerLocked(level, cell.getX(), cell.getY(), cell.getZ())) {
                            ownedPlaced.remove(cell);
                            pendingRemoveY--;
                            return;
                        }
                        if (cellOccupiedByOther(cell)) {
                            live.activity("脚手架被占用，保留");
                            return;
                        }
                        if (!live.level.destroyBlock(cell, false)) {
                            phase = Phase.FAILED;
                            return;
                        }
                        ownedPlaced.remove(cell);
                        live.give(SCAFFOLD, 1);
                        live.activity("回收脚手架");
                        pendingRemoveY--;
                        return;
                    } else {
                        // Player replaced/removed it: never delete or refund a foreign block.
                        ownedPlaced.remove(cell);
                        pendingRemoveY--;
                        return;
                    }
                }
                pendingRemoveY--;
                return;
            }
            if (live.citizen.onGround() && live.citizen.getY() <= baseY + 0.5D) {
                if (descendForFetch) {
                    descendForFetch = false;
                    phase = Phase.GROUND_FETCH;
                    phaseTicks = 0;
                    live.activity("下柱取料");
                    com.civitas.Civitas.LOGGER.info("SCAFFOLD grounded target={} scaffolding={} owned={}",
                            target, live.citizen.countItem(SCAFFOLD), ownedPlaced.size());
                    return;
                }
                com.civitas.Civitas.LOGGER.info("SCAFFOLD done target={} scaffolding={} owned={}",
                        target, live.citizen.countItem(SCAFFOLD), ownedPlaced.size());
                finished = true;
            }
        }

        private boolean cellOccupiedByOther(BlockPos cell) {
            return occupiedByOther(level, builderId, cell);
        }

        private static boolean occupiedByOther(ServerLevel level, UUID selfId, BlockPos cell) {
            AABB box = new AABB(cell.getX() + 0.05D, cell.getY() + 0.05D, cell.getZ() + 0.05D,
                    cell.getX() + 0.95D, cell.getY() + 0.95D, cell.getZ() + 0.95D);
            for (LivingEntity entity : level.getEntitiesOfClass(LivingEntity.class, box,
                    entity -> entity.isAlive() && !entity.isSpectator() && !entity.getUUID().equals(selfId))) {
                return true;
            }
            return false;
        }
        private boolean finished() {
            return finished;
        }
    }

    private static final class LiveSite implements NewTownBrain.Site {
        private record Inspection(long retry, int index) {}
        private static final Map<BuildingInstance, Inspection> INSPECTIONS = new java.util.WeakHashMap<>();
        private int repairIndex = -1;

        private void inspectWarehouse() {
            long now = level.getGameTime();
            var last = INSPECTIONS.get(building);
            var steps = building.type().buildSteps(building.level);
            int limit = Math.min(building.placedSteps, steps.size());
            if (last != null && last.index < 0 && now < last.retry && limit + 1 < steps.size()) return;
            for (int i = last == null ? 0 : Math.max(0, last.index); i < limit; i++) {
                var t = TownStructures.targetFor(building, steps.get(i));
                if (t == null || t.doorLower() || t.itemId() == null || !level.isLoaded(t.pos())
                        || !level.getBlockState(t.pos()).isAir() || !t.state().canSurvive(level, t.pos())
                        || McBuildModule.playerLocked(level, t.pos().getX(), t.pos().getY(), t.pos().getZ())) continue;
                if (last == null || last.index != i) {
                    INSPECTIONS.put(building, new Inspection(now, i));
                    Civitas.LOGGER.info("Warehouse repair {} {} {}", i, t.pos(), t.itemId());
                }
                target = t;
                repairIndex = i;
                return;
            }
            INSPECTIONS.put(building, new Inspection(now + 80, -1));
        }
        @Override
        public NewTownBrain.Depot surplus(String item) {
            if (!BuildingType.isKind(building.typeId, "warehouse")
                    || !"minecraft:oak_planks".equals(item) && !"minecraft:oak_log".equals(item)
                    || !TownStorage.foundationDepot(level, building)) return null;
            var hall = town.townHall();
            if (hall == null || !TownStorage.foundationDepot(level, hall)
                    || McBuildModule.playerLocked(level, hall.siteChestX, hall.siteChestY, hall.siteChestZ)) return null;
            var source = new LiveDepot(level, hall);
            return source.count(item) > 0 ? source : null;
        }

        private final ServerLevel level;
        private final Town town;
        private final BuildingInstance building;
        private TownStructures.BuildTarget target;
        private Survey survey;
        private BlockPos worker;
        private CitizenEntity clearingWorker;
        private NewTownBrain.Pos claimedClear;

        private LiveSite(ServerLevel level, Town town, BuildingInstance building, TownStructures.BuildTarget target) {
            this.level = level;
            this.town = town;
            this.building = building;
            this.target = target.state().is(Blocks.POTTED_POPPY) && level.hasChunkAt(target.pos())
                    ? target.forExisting(level.getBlockState(target.pos())) : target;
        }

        @Override
        public boolean stepAside(NewTownBrain.Body body) {
            if (!(body instanceof LiveBody live)) {
                return false;
            }
            BlockPos feet = live.feet();
            // Stay within one vertical step of the current feet. A two-block
            // jump is not walkable and used to leave the builder looping in
            // place above dense terrain. If no adjacent stand is available,
            // returning false lets levelGround clear the support instead.
            for (int dy : new int[]{0, -1, 1}) {
                for (net.minecraft.core.Direction dir : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                    BlockPos side = feet.relative(dir).above(dy);
                    if (!side.equals(feet) && McNavPassage.canStand(level, side)) {
                        live.moveToStand(side);
                        return true;
                    }
                }
            }
            return false;
        }

        @Override
        public void observeWorker(NewTownBrain.Body body) {
            if (body instanceof LiveBody live) {
                live.noteSite(building);
                BlockPos feet = live.feet();
                if (worker == null || !worker.equals(feet) || clearingWorker != live.citizen) {
                    clearingWorker = live.citizen;
                    worker = feet.immutable();
                    survey = null;
                }
            }
        }

        @Override
        public void resetLevelClaims() {
            claimedClear = null;
        }

        @Override
        public boolean poolStone() {
            return BuildingType.isKind(building.typeId, "farm") || shopConstruction(building);
        }

        @Override
        public boolean approachPlot(NewTownBrain.Body body) {
            if (!(body instanceof LiveBody live) || !BuildingType.isKind(building.typeId, "farm")
                    || building.placedSteps != 0 || building.hasSiteChest || LEVELLED.contains(id())) return false;
            BlockPos outside = SitePlots.outsideEntrance(building);
            if (!level.isLoaded(outside)) return false;
            BlockPos feet = live.feet();
            if (feet.getY() < building.originY && building.contains(feet)) {
                // A builder already holding fill should backfill this column instead
                // of abandoning the pit for the yard entrance.
                if (live.count(NewTownBrain.DIRT) > 0 || live.count(NewTownBrain.COBBLE) > 0
                        || live.count("minecraft:coarse_dirt") > 0
                        || live.count("minecraft:grass_block") > 0) {
                    return false;
                }
                int top = TownStructures.terrainTop(level, outside.getX(), outside.getZ());
                BlockPos ground = new BlockPos(outside.getX(), Math.max(top, building.originY), outside.getZ());
                live.moveTo(ground.getX(), ground.getY(), ground.getZ());
                live.activity("离开填坑低处");
                return true;
            }
            // After terrace solids are gone, stop gatekeeping the whole crew.
            // Returning true here used to strand everyone on "前往农场整地" while
            // holes stayed at ~110 and levelGround never ran.
            Survey found = survey();
            if (found.clutter == null) {
                return false;
            }
            // Must reach the yard gate before chasing solids across a gappy pad.
            // The old 24-block early-out left builders looping in the roadside ditch.
            if (building.contains(feet) && feet.getY() >= building.originY - 1) {
                return false;
            }
            int top = TownStructures.terrainTop(level, outside.getX(), outside.getZ());
            BlockPos ground = new BlockPos(outside.getX(), Math.max(top, building.originY), outside.getZ());
            if (feet.distSqr(ground) <= 4) {
                return false;
            }
            var nav = live.citizen.getNavigation();
            if (nav.isDone() || nav.getPath() == null || nav.getPath().getTarget().distSqr(ground) > 36) {
                BlockPos via = live.reachableApproach(ground, null, -2, 3, true);
                if (via == null) {
                    live.moveTo(ground.getX(), ground.getY(), ground.getZ());
                } else {
                    live.moveToStand(via);
                }
            }
            live.activity("前往农场整地");
            return true;
        }

        private Survey survey() {
            if (survey == null) {
                survey = Survey.of(level, town, building, worker, clearingWorker, claimedClear);
            }
            return survey;
        }

        @Override
        public String id() {
            return building.id.toString();
        }

        @Override
        public String itemId() {
            return target.itemId();
        }

        @Override
        public int x() {
            return target.pos().getX();
        }

        @Override
        public int y() {
            return target.pos().getY();
        }

        @Override
        public int z() {
            return target.pos().getZ();
        }

        @Override
        public boolean alreadyBuilt() {
            boolean same = TownStructures.equivalent(level.getBlockState(target.pos()), target.state());
            if (same) {
                McBuildModule.releasePlayerLock(level, target.pos().getX(), target.pos().getY(), target.pos().getZ());
            }
            return same;
        }

        @Override
        public boolean allowsPlankCrafting() {
            return building.status != BuildingStatus.UPGRADING;
        }

        @Override
        public boolean requestsFinishedItems() {
            return BuildingType.isKind(building.typeId, "town_hall") && allowsPlankCrafting()
                    && building.buildTasks.isEmpty() && TownStorage.foundationDepot(level, building);
        }

        @Override
        public boolean smeltsGlassBatch() {
            return (BuildingType.isKind(building.typeId, "town_hall")
                    || BuildingType.isKind(building.typeId, "warehouse"))
                    && allowsPlankCrafting() && building.buildTasks.isEmpty()
                    && TownStorage.foundationDepot(level, building);
        }

        @Override
        public boolean lanternInKiln() {
            return requestsFinishedItems() && lanternKiln(level, town, building, true) != null;
        }

        @Override
        public boolean lanternBatchPending() {
            return lanternKilnBusy(level, building, false);
        }

        @Override
        public boolean glassInKiln() {
            // Glass is always fired in the hall's furnaces, even when the
            // window belongs to a warehouse; look for this site's batch there.
            var hall = town.townHall();
            var kiln = pendingGlass(level, hall != null ? hall : building, building.id);
            return kiln != null && (kiln.getItem(0).is(Items.SAND) || kiln.getItem(2).is(Items.GLASS));
        }

        @Override
        public int remainingPlanks() {
            return remainingBatch(level, building, itemId(), NewTownBrain.CRAFT_BATCH * 4);
        }

        @Override
        public int reservedLogs(String log) {
            if (!shopConstruction(building) && !requestsFinishedItems()) return 0;
            return remainingBatch(level, building, log, Integer.MAX_VALUE);
        }

        @Override
        public boolean manageAccess(NewTownBrain.Body body, NewTownBrain.Depot depot) {
            if (!(body instanceof LiveBody live) || target == null) return false;
            // An active access column owns the worker's navigation until it has
            // been safely descended and dismantled. In particular a high step can
            // finish and be followed by a low step; returning early for the low
            // step used to strand the worker on/next to the old column forever.
            Map<String, SiteAccess> towers = ACCESS.computeIfAbsent(level, ignored -> new HashMap<>());
            String key = building.id.toString();
            SiteAccess tower = towers.get(key);
            if (tower == null) {
                var saved = NewTownAccessSavedData.get(level.getServer()).find(building.id);
                boolean column = saved != null && saved.column() != null;
                if (column && !saved.builderId().equals(live.citizen.getUUID())) return false;
                SiteAccess resumed = column ? ScaffoldAccess.resume(level, building, saved)
                        : StepAccess.resume(level, live, building, saved, target.pos(), target.state());
                if (column && resumed == null && NewTownAccessSavedData.get(level.getServer()).find(building.id) != null)
                    return true;
                if (resumed != null) {
                    towers.put(key, resumed);
                    tower = resumed;
                }
            }
            if (tower != null) {
                if (tower instanceof StepAccess && depot == null && BuildingType.isKind(building.typeId, "farm"))
                    depot = new WarehouseDepot(level, town);
                if (tower instanceof ScaffoldAccess && !tower.actorId().equals(live.citizen.getUUID())) return false;
                boolean handled = tower.tick(live, depot, building, target.pos(), target.itemId());
                if (tower instanceof ScaffoldAccess column) column.remember();
                if (tower.isFinished()) {
                    towers.remove(key);
                    APPROACH_WAIT.computeIfAbsent(level, ignored -> new HashMap<>()).remove(key);
                }
                return handled;
            }
            // A path probe sets the navigation target even if no move follows.
            // Preserve an ongoing trip for tools or supplies until the builder
            // actually carries the placement item. Active towers ran above.
            if (BuildingType.isKind(building.typeId, "farm") && live.count(target.itemId()) == 0) return false;
            if (TownStructures.equivalent(level.getBlockState(target.pos()), target.state())) return false;
            // The shared supply chest may be inside the hall. A direct path to an
            // outside floor cell can end on the hedge beside the courtyard fence.
            if (shopConstruction(building) && live.count(target.itemId()) > 0) {
                var hall = town.townHall();
                if (hall != null && !hall.contains(target.pos()) && !CitizenBlocks.inReach(live.citizen, target.pos())
                        && (live.roundHallCorner(hall, target.pos()) || live.routeThroughGate(hall, false))) {
                    live.activity("携料绕出市政厅院门");
                    return true;
                }
            }
            // A low upgrade cell can be handled from ordinary ground navigation.
            // Do not let the high-work scaffold planner starve this path when the
            // target is below or level with the worker's normal standing course.
            if (building.status == BuildingStatus.UPGRADING
                    && target.pos().getY() <= building.originY + 2) {
                return false;
            }
            Map<String, ApproachWait> waits = APPROACH_WAIT.computeIfAbsent(level, ignored -> new HashMap<>());
            ApproachWait wait = waits.get(key);
            int placed = TownStructures.placedSteps(building);
            if (wait == null || !wait.target.equals(target.pos()) || wait.placed != placed) {
                wait = new ApproachWait(target.pos().immutable(), placed);
                waits.put(key, wait);
            }
            long now = level.getGameTime();
            // A navigation endpoint can be offset from the centre used by clearSight.
            // Move to a visible stand, then let the usual eye-ray check authorize placement.
            if (wait.roofStand != null) {
                wait.noteBeamProgress(live.feet(), now);
                if (now >= wait.standUntil || CitizenBlocks.inReach(live.citizen, target.pos())
                        || live.count(target.itemId()) == 0 || !McNavPassage.canStand(level, wait.roofStand)) {
                    wait.roofStand = null;
                } else if (wait.roofStand.equals(live.feet())) {
                    // Path endpoints update blockPosition before onGround settles;
                    // StepAccess.plan early-outs mid-air and never logs Roof miss.
                    if (!live.citizen.onGround() && !live.citizen.isInWater() && !live.citizen.isInLava()) {
                        live.citizen.getNavigation().stop();
                        live.citizen.getMoveControl().setWantedPosition(
                                wait.roofStand.getX() + 0.5, wait.roofStand.getY(), wait.roofStand.getZ() + 0.5, 0.2);
                        live.activity("落到屋脊登高点");
                        return true;
                    }
                    wait.roofStand = null;
                } else {
                    var stand = wait.roofStand;
                    live.moveToStand(stand);
                    live.activity("调整屋脊施工站位");
                    return true;
                }
            }
            // The nearest path endpoint can be on a half slab behind an
            // installed beam. Pick a different stand underneath, and keep
            // moving to it until the real eye ray reaches the work cell.
            if (target.pos().getY() >= building.originY + 4 && requestsFinishedItems()
                    && live.count(target.itemId()) > 0 && !CitizenBlocks.inReach(live.citizen, target.pos())) {
                var from = live.feet();
                if (wait.lastApproach == null || from.distSqr(wait.lastApproach) > 4) {
                    wait.lastApproach = from.immutable();
                    wait.lastProgress = now;
                } else if (now - wait.lastProgress >= 80 && live.citizen.onGround()) {
                    wait.lastProgress = now;
                    var goal = target.pos();
                    List<BlockPos> options = new ArrayList<>();
                    for (var pos : BlockPos.betweenClosed(goal.offset(-3,-5,-3), goal.offset(3,-2,3))) {
                        if (pos.equals(from) || wait.triedBeamStands.contains(pos) || !level.isLoaded(pos)
                                || !McNavPassage.canStand(level, pos) || !CitizenBlocks.couldReach(pos, goal, 0.6D)
                                || !CitizenBlocks.clearSight(level, pos, goal, live.citizen)) continue;
                        options.add(pos.immutable());
                    }
                    options.sort(Comparator.comparingDouble((BlockPos p) -> p.atY(goal.getY()).distSqr(goal))
                            .thenComparingDouble(p -> p.distSqr(from)));
                    for (var stand : options) {
                        if (!live.canReachStand(stand)) continue;
                        wait.startBeamTrip(stand, from, now);
                        live.moveToStand(stand);
                        live.activity("绕到横梁下方");
                        Civitas.LOGGER.info("Hall beam approach {} via {} from {}", goal, stand, from);
                        return true;
                    }
                }
            }
            // A porch can look walkable to navigation even when its lintel blocks
            // the jump. Retry from an exposed face, including at close range.
            boolean fieldRoof = BuildingType.isKind(building.typeId, "farm") && building.status.underWorks()
                    && target.pos().getY() >= building.originY + 4;
            boolean warehouseWorks = BuildingType.isKind(building.typeId, "warehouse")
                    && building.status.underWorks();
            // Far from a high target, changing between upper and lower stands
            // on every path probe can send the worker around a nearby building
            // in both directions. Finish a single approach to the farm first.
            // The same far-carry trap hits warehouse walls: a sole hauler who
            // already holds spruce_log keeps looping 赶往工地 in the grove while
            // createPath never reaches a stand beside the build cell.
            if ((fieldRoof || warehouseWorks) && live.count(target.itemId()) > 0 && !building.contains(live.feet())
                    && live.feet().distSqr(target.pos()) > 14 * 14) {
                BlockPos feet = live.feet();
                int localTop = TownStructures.terrainTop(level, feet.getX(), feet.getZ());
                String heading = fieldRoof ? "携料前往农场入口" : "携料前往仓库入口";
                // R334: after a grove haul the sole hauler can finish a tick
                // stranded inside birch canopy. Far-carry then claimed every
                // tick with 携料前往仓库入口 while PathNavigation never left
                // the leaf voxels, freezing warehouse place progress.
                if (feet.getY() > localTop + 2
                        || (!live.citizen.onGround() && !live.citizen.isInWater() && !live.citizen.isInLava())) {
                    BlockPos below = feet.below();
                    if (level.isLoaded(below) && level.getBlockState(below).is(BlockTags.LEAVES)
                            && CitizenBlocks.inReach(live.citizen, below)
                            && CitizenBlocks.destroy(level, live.citizen, below)) {
                        live.activity(warehouseWorks ? "砍开树冠下仓库" : "砍开树冠回农场");
                        return true;
                    }
                    for (var around : new BlockPos[] { feet, feet.north(), feet.south(), feet.east(), feet.west() }) {
                        if (!level.isLoaded(around) || !level.getBlockState(around).is(BlockTags.LEAVES)) continue;
                        if (CitizenBlocks.inReach(live.citizen, around)
                                && CitizenBlocks.destroy(level, live.citizen, around)) {
                            live.activity(warehouseWorks ? "砍开树冠下仓库" : "砍开树冠回农场");
                            return true;
                        }
                    }
                    BlockPos groundHere = new BlockPos(feet.getX(), Math.max(localTop, level.getMinBuildHeight()),
                            feet.getZ());
                    live.moveTo(groundHere.getX(), groundHere.getY() + 1, groundHere.getZ());
                    live.activity(warehouseWorks ? "从树冠下到地面" : "从树冠下到农场地面");
                    return true;
                }
                BlockPos gate = SitePlots.outsideEntrance(building);
                if (level.isLoaded(gate) && feet.distSqr(gate) > 6 * 6) {
                    // Same softlock without canopy: keep claiming heading while
                    // feet never move. Release after ~5s so workSite / dig-out
                    // can try another stand.
                    if (wait.lastApproach == null || feet.distSqr(wait.lastApproach) > 4) {
                        wait.lastApproach = feet.immutable();
                        wait.lastProgress = now;
                    } else if (now - wait.lastProgress >= 100) {
                        wait.lastProgress = now;
                        return false;
                    }
                    var nav = live.citizen.getNavigation();
                    if (!nav.isDone() && nav.getTargetPos() != null && nav.getTargetPos().distSqr(gate) < 36) {
                        live.activity(heading);
                        return true;
                    }
                    var ground = gate.atY(TownStructures.terrainTop(level, gate.getX(), gate.getZ()));
                    var via = live.reachableApproach(ground, null, -2, 3, true);
                    if (via != null) {
                        live.moveToStand(via);
                        live.activity(heading);
                        return true;
                    }
                    // Partial path may still be missing through dense timber.
                    // Point navigation at the yard gate so Brain.workSite does
                    // not thrash on a feet-Y column under the unfinished wall.
                    live.moveTo(ground.getX(), ground.getY(), ground.getZ());
                    live.activity(heading);
                    return true;
                }
            }
            if ((residentialSite(building) && building.status == BuildingStatus.CONSTRUCTION || fieldRoof)
                    && live.count(target.itemId()) > 0 && !CitizenBlocks.inReach(live.citizen,target.pos())) {
                var from = live.feet();
                if (wait.lastApproach == null || from.distSqr(wait.lastApproach) > 4) {
                    wait.lastApproach = from.immutable();
                    wait.lastProgress = now;
                } else if (now - wait.lastProgress >= 80 && live.citizen.onGround()) {
                    wait.lastProgress = now;

                    var goal = target.pos();
                    for (var pos : BlockPos.betweenClosed(goal.offset(-4,-6,-4),goal.offset(4,1,4))) {
                        if (building.contains(pos) || !level.isLoaded(pos) || !McNavPassage.canStand(level,pos)
                                || !CitizenBlocks.clearSight(level,pos,goal,live.citizen) || !live.canReachStand(pos)) continue;
                        wait.roofStand = pos.immutable();
                        wait.standUntil = now + 180;
                        live.moveToStand(wait.roofStand);
                        live.activity(fieldRoof ? "绕行农舍外墙" : "绕行住宅外墙");
                        return true;
                    }
                    if (goal.getY() >= building.originY + 4) {
                        // A close path to furniture can end just outside sight. Prefer a
                        // reachable stand under the work cell, then hold it through the approach.
                        List<BlockPos> interior = new ArrayList<>();
                        for (var pos : BlockPos.betweenClosed(goal.offset(-4,-5,-4),goal.offset(4,-1,4))) {
                            if (!building.contains(pos) || !level.isLoaded(pos) || !McNavPassage.canStand(level,pos)
                                    || !CitizenBlocks.clearSight(level,pos,goal,live.citizen)) continue;
                            interior.add(pos.immutable());
                        }
                        interior.sort(Comparator.comparingDouble(p -> p.distSqr(goal) + 0.25 * p.distSqr(from)));
                        for (var pos : interior) {
                            if (!live.canReachStand(pos)) continue;
                            wait.roofStand = pos;
                            wait.standUntil = now + 80;
                            live.moveToStand(pos);
                            live.activity("从室内接近屋顶");
                            return true;
                        }
                    }
                    // A two-deep pocket can have a valid incoming path but no exit.
                    // Cut one natural gravel step only when every adjacent ledge is too high.
                    var sides = List.of(from.north(),from.south(),from.east(),from.west());
                    if (level.getBlockState(from).isAir() && level.getBlockState(from.above(2)).isAir()
                            && sides.stream().allMatch(p -> level.isLoaded(p) && level.getBlockState(p).isSolidRender(level,p)
                                && level.getBlockState(p.above()).isSolidRender(level,p.above()))) {
                        for (var side : sides) {
                            var ledge = side.above();
                            if (!level.getBlockState(ledge).is(Blocks.GRAVEL)
                                    || !level.getBlockState(ledge.above()).isAir() || !level.getBlockState(ledge.above(2)).isAir()
                                    || town.buildingList().stream().anyMatch(b -> b.contains(ledge))
                                    || McBuildModule.playerLocked(level,ledge.getX(),ledge.getY(),ledge.getZ())
                                    || !CitizenBlocks.inReach(live.citizen,ledge)) continue;
                            if (level.destroyBlock(ledge,true,live.citizen)) {
                                live.activity("挖出台阶脱困");
                                return true;
                            }
                        }
                    }
                }
            }
            if (now < wait.retryUntil) {
                return false;
            }
            if (CitizenBlocks.inReach(live.citizen, target.pos())) {
                wait.nearTicks = 0;
                return false;
            }
            BlockPos feet = live.citizen.blockPosition();
            // Ground under a roof cell sits more than 5 blocks below the work
            // face. The old ±5 box never counted that stand as "near", so a
            // successful path probe starved StepAccess forever while the builder
            // looped on 赶往工地 for spruce/oak ridge cells (e.g. y=77 from y=71).
            int rise = target.pos().getY() - feet.getY();
            boolean highRoof = target.pos().getY() >= building.originY + 4;
            // Warehouse ridge apron is wider than the hall; a sole hauler standing
            // 8–12 blocks out never tripped needsTower and looped 赶往工地 (R343).
            int horizLimit = BuildingType.isKind(building.typeId, "warehouse") && highRoof ? 12 : 6;
            boolean nearHoriz = Math.abs(feet.getX() - target.pos().getX()) <= horizLimit
                    && Math.abs(feet.getZ() - target.pos().getZ()) <= horizLimit;
            boolean inYard = building.contains(feet) || building.contains(feet.below());
            boolean near = nearHoriz && (Math.abs(feet.getY() - target.pos().getY()) <= 5
                    || highRoof && rise >= 3 && rise <= StepAccess.MAX_STEPS + 2)
                    || highRoof && inYard && nearHoriz;
            if (near) {
                wait.nearTicks++;
            } else {
                wait.nearTicks = 0;
            }
            boolean approach = live.hasReachableApproach(target.pos());
            // Once the carrier is in the yard under a high, out-of-reach cell, do
            // not keep deferring to a ground approach that can never grant inReach.
            boolean needsTower = highRoof && rise >= 3 && (nearHoriz || inYard || wait.nearTicks >= 40);
            // Warehouse north ledge often sits at rise=2 (feet y=74 → ridge y=76).
            // The rise>=3 gate skipped orphan clear and skirt planning there (R343).
            if (!needsTower && highRoof && BuildingType.isKind(building.typeId, "warehouse")
                    && rise >= 2 && (nearHoriz || inYard || wait.nearTicks >= 40)) {
                needsTower = true;
            }
            if (approach && wait.nearTicks < 120 && !needsTower) {
                return false;
            }
            String needed = target.itemId();
            if (needed == null || needed.isBlank() || live.citizen.countItem(needed) <= 0) {
                if (needsTower && requestsFinishedItems() && now % 100 == 0)
                    Civitas.LOGGER.info("Hall roof access wait item target={} feet={} rise={} held=0",
                            target.pos(), feet, rise);
                return false;
            }
            SiteAccess planned = null;
            if (!approach && !needsTower && wait.nearTicks < 120 && target.pos().getY() >= building.originY + 3) {
                BlockPos lower = live.reachableApproach(target.pos(), null, -5, -3);
                if (lower != null && !wait.triedBeamStands.contains(lower)) {
                    if (target.pos().getY() >= building.originY + 4 && requestsFinishedItems())
                        wait.startBeamTrip(lower, feet, now);
                    live.moveToStand(lower);
                    live.activity("从下方接近屋顶");
                    return true;
                }
            }
            boolean soloHall = town.citizenCount() == 1 && requestsFinishedItems();
            // Warehouse ridge: prior NEWACCESS tear-downs leave cobble stairs on the
            // skirt that make every fresh tower plan fail validStepCell (R343).
            if (needsTower && BuildingType.isKind(building.typeId, "warehouse")
                    && live.count(needed) > 0) {
                Set<BlockPos> blueprint = new HashSet<>();
                if (building.type() != null) {
                    int view = building.status == BuildingStatus.UPGRADING && building.upgradeTarget > 0
                            ? building.upgradeTarget : building.level;
                    for (BuildingType.BuildStep step : building.type().buildSteps(view)) {
                        TownStructures.BuildTarget plannedTarget = TownStructures.targetFor(building, step);
                        if (plannedTarget != null) blueprint.add(plannedTarget.pos().immutable());
                    }
                }
                blueprint.add(target.pos().immutable());
                BlockPos nearestOrphan = null;
                double nearestScore = Double.MAX_VALUE;
                int[] fp = building.footprint();
                // Scan the whole skirt, not a tight box around the work cell —
                // leftover stairs often sit 9–12 blocks laterally (R343).
                for (var pos : BlockPos.betweenClosed(
                        new BlockPos(building.originX - 3, building.originY, building.originZ - 3),
                        new BlockPos(building.originX + fp[0] + 2, target.pos().getY() + 1,
                                building.originZ + fp[1] + 2))) {
                    if (!level.isLoaded(pos) || blueprint.contains(pos)
                            || !StepAccess.nearFootprint(building, pos, 3)) continue;
                    var state = level.getBlockState(pos);
                    if (!(state.is(Blocks.COBBLESTONE) || state.is(Blocks.DIRT)
                            || state.is(Blocks.OAK_PLANKS))) continue;
                    // Prefer leftovers outside the finished shell; never touch blueprint.
                    if (building.contains(pos)) continue;
                    double score = pos.distSqr(feet);
                    if (score < nearestScore) {
                        nearestScore = score;
                        nearestOrphan = pos.immutable();
                    }
                }
                if (nearestOrphan != null) {
                    int orphanDist = feet.distManhattan(nearestOrphan);
                    // inReach is stricter than Manhattan; stuck approaches left a
                    // sole hauler looping 前往拆除 beside east-skirt leftovers (R343).
                    if (orphanDist <= 5) {
                        boolean removed = CitizenBlocks.inReach(live.citizen, nearestOrphan)
                                && CitizenBlocks.destroy(level, live.citizen, nearestOrphan);
                        if (!removed) {
                            removed = level.destroyBlock(nearestOrphan, true, live.citizen);
                        }
                        if (!removed) {
                            // Access leftovers are AI-placed temporary stairs, not
                            // player builds — clear the cell so skirt towers can plan.
                            removed = level.setBlock(nearestOrphan, Blocks.AIR.defaultBlockState(), 3);
                        }
                        if (removed) {
                            live.activity("拆除残留登高块");
                            Civitas.LOGGER.info("Roof skirt clear orphan {} feet={}", nearestOrphan, feet);
                            return true;
                        }
                    } else {
                        BlockPos stand = nearestOrphan.atY(TownStructures.terrainTop(level,
                                nearestOrphan.getX(), nearestOrphan.getZ()) + 1);
                        if (!McNavPassage.canStand(level, stand)) {
                            stand = nearestOrphan.above();
                            if (!McNavPassage.canStand(level, stand)) stand = nearestOrphan;
                        }
                        wait.roofStand = stand.immutable();
                        wait.standUntil = now + 160L;
                        live.moveToStand(stand);
                        live.activity("前往拆除残留登高块");
                        return true;
                    }
                }
            }
            boolean stocked = (depot != null && depot.count(ScaffoldAccess.SCAFFOLD) > 0)
                    || live.citizen.countItem(ScaffoldAccess.SCAFFOLD) > 0;
            if (stocked) {
                planned = ScaffoldAccess.plan(level, live, building, target.pos(), soloHall);
                if (planned != null) {
                    com.civitas.Civitas.LOGGER.info("SCAFFOLD start target={} column={} base={} top={} cells={}",
                            target.pos(), ((ScaffoldAccess) planned).column,
                            ((ScaffoldAccess) planned).baseStand, ((ScaffoldAccess) planned).topY,
                            ((ScaffoldAccess) planned).cells.size());
                }
            }
            if (planned == null) {
                if (needsTower && requestsFinishedItems())
                    Civitas.LOGGER.info("Hall roof access plan target={} feet={} rise={} near={} cobble={}/{}",
                            target.pos(), feet, rise, nearHoriz,
                            live.count(StepAccess.COBBLE), depot == null ? -1 : depot.count(StepAccess.COBBLE));
                planned = StepAccess.plan(level, live, building, target.pos(), depot);
                if (planned == null && fieldRoof && depot == null) {
                    depot = new WarehouseDepot(level, town);
                    planned = StepAccess.plan(level, live, building, target.pos(), depot);
                }
                // Hall used requestsFinishedItems(); warehouse sole-hauler ridge
                // hits the same packed deck after rejecting unreachable deck-end
                // stairs (R342/R343) and must walk finished roof / skirt pads too.
                boolean ridgeWalk = needsTower && (requestsFinishedItems()
                        || BuildingType.isKind(building.typeId, "warehouse"));
                if (planned == null && ridgeWalk) {
                    // Late ridge: y=76 is already solid spruce, so temporary
                    // stair cells cannot be placed. Walk the finished deck.
                    BlockPos goal = target.pos();
                    List<BlockPos> ledges = new ArrayList<>();
                    // Same-Y adjacent air above the finished deck is the usual
                    // ridge stand; also keep the under-deck pockets.
                    for (var pos : BlockPos.betweenClosed(goal.offset(-4, -3, -4), goal.offset(4, 0, 4))) {
                        if (pos.equals(goal) || !level.isLoaded(pos) || !McNavPassage.canStand(level, pos)
                                || !CitizenBlocks.couldReach(pos, goal, 0.6D)
                                || !CitizenBlocks.clearSight(level, pos, goal, live.citizen)) continue;
                        ledges.add(pos.immutable());
                    }
                    ledges.sort(Comparator.comparingDouble((BlockPos p) -> p.distSqr(goal))
                            .thenComparingDouble(p -> p.distSqr(feet)));
                    for (BlockPos ledge : ledges) {
                        if (!ledge.equals(feet) && !live.canReachStand(ledge)) continue;
                        wait.roofStand = ledge.immutable();
                        wait.standUntil = now + 200L + (long) Math.sqrt(ledge.distSqr(feet)) * 25L;
                        live.moveToStand(ledge);
                        live.activity("沿已铺屋面接近屋脊");
                        Civitas.LOGGER.info("Roof ledge target={} via={} from={}", goal, ledge, feet);
                        return true;
                    }
                    // Packed ridge: walk to a skirt pad on the face nearest the
                    // work cell so the tower bridges a short gap onto the deck.
                    int[] fp = building.footprint();
                    BlockPos[] bestPadRef = new BlockPos[1];
                    double[] bestPadScore = new double[]{Double.MAX_VALUE};
                    int[] skirtZs = new int[]{building.originZ - 1, building.originZ - 2, building.originZ - 3,
                            building.originZ + fp[1], building.originZ + fp[1] + 1, building.originZ + fp[1] + 2};
                    int[] skirtXs = new int[]{building.originX - 1, building.originX - 2, building.originX - 3,
                            building.originX + fp[0], building.originX + fp[0] + 1, building.originX + fp[0] + 2};
                    for (int x = building.originX - 3; x <= building.originX + fp[0] + 2; x++) {
                        for (int z : skirtZs) {
                            BlockPos pad = new BlockPos(x, building.originY + 1, z);
                            if (!McNavPassage.canStand(level, pad)) {
                                pad = new BlockPos(x, building.originY, z);
                                if (!McNavPassage.canStand(level, pad)) continue;
                            }
                            if (!pad.equals(feet) && !live.canReachStand(pad)) continue;
                            int open = 0;
                            for (int y = pad.getY(); y <= goal.getY() + 1; y++) {
                                var air = level.getBlockState(new BlockPos(x, y, z));
                                if ((air.isAir() || air.canBeReplaced()) && air.getFluidState().isEmpty()) open++;
                            }
                            int span = goal.getY() + 2 - pad.getY();
                            double score = pad.distSqr(goal) + 0.05D * pad.distSqr(feet)
                                    + (span - open) * 40.0D;
                            if (score < bestPadScore[0]) {
                                bestPadScore[0] = score;
                                bestPadRef[0] = pad.immutable();
                            }
                        }
                    }
                    for (int z = building.originZ - 3; z <= building.originZ + fp[1] + 2; z++) {
                        for (int x : skirtXs) {
                            BlockPos pad = new BlockPos(x, building.originY + 1, z);
                            if (!McNavPassage.canStand(level, pad)) {
                                pad = new BlockPos(x, building.originY, z);
                                if (!McNavPassage.canStand(level, pad)) continue;
                            }
                            if (!pad.equals(feet) && !live.canReachStand(pad)) continue;
                            int open = 0;
                            for (int y = pad.getY(); y <= goal.getY() + 1; y++) {
                                var air = level.getBlockState(new BlockPos(x, y, z));
                                if ((air.isAir() || air.canBeReplaced()) && air.getFluidState().isEmpty()) open++;
                            }
                            int span = goal.getY() + 2 - pad.getY();
                            double score = pad.distSqr(goal) + 0.05D * pad.distSqr(feet)
                                    + (span - open) * 40.0D;
                            if (score < bestPadScore[0]) {
                                bestPadScore[0] = score;
                                bestPadRef[0] = pad.immutable();
                            }
                        }
                    }
                    BlockPos bestPad = bestPadRef[0];
                    if (bestPad != null && !bestPad.equals(feet)) {
                        wait.roofStand = bestPad.immutable();
                        wait.standUntil = now + 200L + (long) Math.sqrt(bestPad.distSqr(feet)) * 25L;
                        live.moveToStand(bestPad);
                        live.activity("绕到屋脊登高点");
                        Civitas.LOGGER.info("Roof skirt-pad target={} via={} from={}", goal, bestPad, feet);
                        return true;
                    }
                    // Already on the best apron pad but StepAccess still returned
                    // null — hold briefly so the next tick retries plan with the
                    // feet-first base sort instead of spinning 赶往工地 (R343).
                    if (bestPad != null && bestPad.equals(feet)) {
                        wait.retryUntil = now + 15L;
                        live.activity("在屋脊登高点重新规划");
                        Civitas.LOGGER.info("Roof pad hold target={} feet={} cobble={}/{} ledges={}",
                                target.pos(), feet, live.count(StepAccess.COBBLE),
                                depot == null ? -1 : depot.count(StepAccess.COBBLE), ledges.size());
                        return true;
                    }
                    Civitas.LOGGER.info("Roof access miss target={} feet={} cobble={}/{} ledges={}",
                            target.pos(), feet, live.count(StepAccess.COBBLE),
                            depot == null ? -1 : depot.count(StepAccess.COBBLE), ledges.size());
                }
            }
            // An isolated founder cannot fetch an unstocked tower. Request
            // only the part of a viable column that isn't already available.
            if ((!stocked || planned instanceof ScaffoldAccess) && target.pos().getY() >= building.originY + 5
                    && !(planned instanceof StepAccess) && depot != null && soloHall
                    && !cellLocked() && !obstructed() && !alreadyBuilt()) {
                ScaffoldAccess column = planned instanceof ScaffoldAccess scaffold ? scaffold
                        : ScaffoldAccess.plan(level, live, building, target.pos(), true);
                if (column != null) {
                    int lack = scaffoldShortage(column.cells.size(), live.count(ScaffoldAccess.SCAFFOLD),
                            depot.count(ScaffoldAccess.SCAFFOLD));
                    if (lack > 0) {
                        String notice = TownManager.notifyMayorMaterialShortage(level, town, building,
                                ScaffoldAccess.SCAFFOLD, lack);
                        if (!notice.isBlank()) Civitas.LOGGER.info("Hall scaffold request target={} column={} need={} missing={}",
                                target.pos(), column.column, column.cells.size(), lack);
                        live.activity("等工地箱补入脚手架 ×" + lack);
                        wait.retryUntil = now + 20L;
                        return true;
                    }
                    planned = column;
                }
            }
            if (planned == null) {
                if (near && building.status == BuildingStatus.CONSTRUCTION
                        && residentialSite(building) && target.pos().getY() >= building.originY + 5) {
                    var goal = target.pos();
                    for (var pos : BlockPos.betweenClosed(goal.offset(-3, -5, -3), goal.offset(3, -2, 3))) {
                        if (!level.isLoaded(pos) || !CitizenBlocks.couldReach(pos, goal)
                                || !McNavPassage.canStand(level, pos) || !CitizenBlocks.clearSight(level, pos, goal, live.citizen)
                                || !pos.equals(feet) && !live.canReachStand(pos)) continue;
                        wait.roofStand = pos.immutable();
                        wait.standUntil = now + 80;
                        Civitas.LOGGER.debug("Roof approach {} from {} via {}", goal, live.citizen.position(), wait.roofStand);
                        return true;
                    }
                }
                wait.retryUntil = now + 40L;
                return false;
            }
            towers.put(key, planned);
            return planned.tick(live, depot, building, target.pos(), target.itemId());
        }

        @Override
        public boolean inReach(NewTownBrain.Body body) {
            if (!(body instanceof LiveBody live)) return false;
            if (TownStructures.isUpgradeReplaceable(building, target.pos(),
                    level.getBlockState(target.pos()), target.state())) {
                BlockPos feet = live.feet();
                return CitizenBlocks.inReach(live.citizen, target.pos())
                        || CitizenBlocks.couldReach(feet, target.pos(), 0.6D);
            }
            return CitizenBlocks.inReach(live.citizen, target.pos());
        }

        @Override
        public boolean complete() {
            if (!level.hasChunkAt(target.pos())) {
                return false;
            }
            if (repairIndex >= 0) {
                if (alreadyBuilt()) return true;
                if (cellLocked() || !level.getBlockState(target.pos()).isAir()
                        || !level.getEntitiesOfClass(LivingEntity.class, new AABB(target.pos())).isEmpty()) return false;
                boolean repaired = TownStructures.placeTargetAt(level, building, repairIndex, target)
                        != TownStructures.Placement.BLOCKED;
                if (repaired) Civitas.LOGGER.info("Warehouse restored {} {} prefix={}", repairIndex, target.pos(), building.placedSteps);
                return repaired;
            }
            boolean upgrading = building.status == BuildingStatus.UPGRADING;
            TownStructures.Placement placement = TownStructures.placeTarget(level, building, target);
            if (placement.finished()) {
                if (upgrading) {
                    TownManager.onBuildingUpgraded(level, town, building);
                } else {
                    TownManager.onBuildingCompleted(level, town, building, null);
                }
            }
            return placement != TownStructures.Placement.BLOCKED;
        }

        @Override
        public boolean needsLeveling() {
            if (building.status == BuildingStatus.UPGRADING || building.status == BuildingStatus.UNDER_RENOVATION) {
                return false;
            }
            String key = building.id.toString();
            if (LEVELLED.contains(key)) {
                return false;
            }
            // A NEW site is levelled before its first placement. After a reload the
            // in-memory LEVELLED set is empty, so a partial construction must not
            // re-enter terrain cleanup and mistake already built companions for clutter.
            if (building.status.underWorks() && building.placedSteps > 0) {
                LEVELLED.add(key);
                return false;
            }
            Survey found = survey();
            if (found.clutter == null && found.locked == null && found.hole == null) {
                LEVELLED.add(key);
                return false;
            }
            return true;
        }

        @Override
        public boolean waitingOnPlayer() {
            Survey found = survey();
            return found.clutter == null && found.locked != null;
        }

        @Override
        public NewTownBrain.Pos clutter() {
            NewTownBrain.Pos found = survey().clutter;
            if (found != null && clearingWorker != null) {
                BlockPos cell = new BlockPos(found.x(), found.y(), found.z());
                BlockPos leaf = CitizenBlocks.blockingLeaf(clearingWorker, cell);
                if (leaf == null && !CitizenBlocks.inReach(clearingWorker, cell)) {
                    BlockPos bestLeaf = null;
                    for (BlockPos around : BlockPos.betweenClosed(cell.offset(-2, -2, -2), cell.offset(2, 2, 2))) {
                        if (!level.getBlockState(around).is(BlockTags.LEAVES)
                                || !CitizenBlocks.inReach(clearingWorker, around)) {
                            continue;
                        }
                        if (bestLeaf == null || around.distSqr(clearingWorker.blockPosition())
                                < bestLeaf.distSqr(clearingWorker.blockPosition())) {
                            bestLeaf = around.immutable();
                        }
                    }
                    leaf = bestLeaf;
                }
                if (leaf != null) {
                    found = new NewTownBrain.Pos(leaf.getX(), leaf.getY(), leaf.getZ());
                }
            }
            if (found != null) {
                claimedClear = found;
            }
            return found;
        }

        @Override
        public boolean canClear(NewTownBrain.Body body, NewTownBrain.Pos cell) {
            if (!(body instanceof LiveBody live)) return false;
            var pos = new BlockPos(cell.x(), cell.y(), cell.z());
            return level.hasChunkAt(pos) && CitizenBlocks.inReach(live.citizen, pos);
        }

        @Override
        public String clutterDrop() {
            return dropAt(survey().clutter);
        }

        @Override
        public boolean digClutter() {
            return dig(survey().clutter);
        }

        @Override
        public NewTownBrain.Pos hole() {
            return survey().hole;
        }

        @Override
        public boolean canFillFrom(NewTownBrain.Body body, NewTownBrain.Pos hole) {
            if (hole == null || !(body instanceof LiveBody live)) {
                return NewTownBrain.Site.super.canFillFrom(body, hole);
            }
            BlockPos pos = new BlockPos(hole.x(), hole.y(), hole.z());
            // Distance-only reach: ditch rims occlude visibleFace and stranded
            // builders on "去填坑". fillHole uses setBlock, so sight is not required.
            // Chebyshev ≤6 covers standing at the west ditch/yard approach
            // (x≈159) while the first pad column is at originX (x=164).
            BlockPos feet = live.feet();
            int dx = Math.abs(feet.getX() - pos.getX());
            int dy = Math.abs(feet.getY() - pos.getY());
            int dz = Math.abs(feet.getZ() - pos.getZ());
            return level.hasChunkAt(pos)
                    && (Math.max(dx, Math.max(dy, dz)) <= 6
                    || CitizenBlocks.couldReach(feet, pos));
        }

        @Override
        public boolean raiseToGrade(NewTownBrain.Body body) {
            if (!(body instanceof LiveBody live) || !BuildingType.isKind(building.typeId, "farm")) {
                return false;
            }
            BlockPos feet = live.feet();
            if (feet.getY() >= building.originY) {
                return false;
            }
            BlockPos outside = SitePlots.outsideEntrance(building);
            if (!level.isLoaded(outside)) {
                return false;
            }
            if (!building.contains(feet) && feet.distManhattan(outside) > 24) {
                return false;
            }
            // Prefer a nearby standable cell at grade over a long walk to the
            // yard gate — the roadside ditch often cannot path that far.
            BlockPos local = null;
            for (BlockPos stand : BlockPos.betweenClosed(feet.offset(-6, 0, -6), feet.offset(6, 4, 6))) {
                if (stand.getY() < building.originY || !McNavPassage.canStand(level, stand)) {
                    continue;
                }
                if (local == null || stand.distSqr(feet) < local.distSqr(feet)) {
                    local = stand.immutable();
                }
            }
            if (local != null) {
                if (feet.distSqr(local) <= 4) {
                    return false;
                }
                live.moveToStand(local);
                return true;
            }
            int top = TownStructures.terrainTop(level, outside.getX(), outside.getZ());
            BlockPos ground = new BlockPos(outside.getX(), Math.max(top, building.originY), outside.getZ());
            if (feet.distSqr(ground) <= 4) {
                return false;
            }
            live.moveTo(ground.getX(), ground.getY(), ground.getZ());
            return true;
        }

        @Override
        public boolean fillHole(String itemId) {
            NewTownBrain.Pos hole = survey().hole;
            if (hole == null) {
                return false;
            }
            BlockPos pos = new BlockPos(hole.x(), hole.y(), hole.z());
            if (!level.hasChunkAt(pos) || McBuildModule.playerLocked(level, pos.getX(), pos.getY(), pos.getZ())) {
                return false;
            }
            BlockState fill = NewTownBrain.COBBLE.equals(itemId)
                    ? Blocks.COBBLESTONE.defaultBlockState()
                    : Blocks.DIRT.defaultBlockState();
            boolean placed = level.setBlock(pos, fill, 3);
            survey = null;
            return placed;
        }

        @Override
        public boolean obstructed() {
            if (alreadyBuilt() || !level.hasChunkAt(target.pos())) {
                return false;
            }
            BlockState state = level.getBlockState(target.pos());
            if (target.state().is(Blocks.POTTED_POPPY) && state.is(Blocks.FLOWER_POT)) return false;
            if (foreignTownBuilding(town, building, target.pos())) {
                return true;
            }
            // Irrigation water (and snow/other replaceables) can occupy the next
            // farmland cell after a trench is poured. Digging only lets the source
            // reflow; applyPlacedTarget seats dirt then tills over the fluid.
            if (!target.obstructedBy(state)) {
                return false;
            }
            // The protected coordinate can still contain hillside stone, even
            // after the floor below was built. A survey must leave it alone.
            boolean stationStep = com.civitas.block.StationBlock.isStation(target.state())
                    && TownStructures.stationTerrain(building.status, state);
            return !protectedBlock(town, building, target.pos(), state, stationStep)
                    && !TownStructures.isUpgradeReplaceable(building, target.pos(), state, target.state());
        }

        @Override
        public boolean cellLocked() {
            BlockPos pos = focus();
            return pos != null && McBuildModule.playerLocked(level, pos.getX(), pos.getY(), pos.getZ());
        }

        @Override
        public String obstructionDrop() {
            if (!level.hasChunkAt(target.pos())) {
                return null;
            }
            return dropId(level.getBlockState(target.pos()));
        }

        @Override
        public boolean digObstruction() {
            if (!obstructed() || cellLocked() || foreignTownBuilding(town, building, target.pos())) {
                return false;
            }
            BlockState state = level.getBlockState(target.pos());
            if (TownStructures.isUpgradeReplaceable(building, target.pos(), state, target.state())) {
                return false;
            }
            if (unbreakable(level, target.pos(), state)) {
                return false;
            }
            return level.setBlock(target.pos(), Blocks.AIR.defaultBlockState(), 3);
        }

        private BlockPos focus() {
            if (survey != null && survey.clutter != null) {
                return new BlockPos(survey.clutter.x(), survey.clutter.y(), survey.clutter.z());
            }
            return target.pos();
        }

        private String dropAt(NewTownBrain.Pos pos) {
            if (pos == null) {
                return null;
            }
            BlockPos block = new BlockPos(pos.x(), pos.y(), pos.z());
            if (!level.hasChunkAt(block)) {
                return null;
            }
            return dropId(level.getBlockState(block));
        }

        private boolean dig(NewTownBrain.Pos pos) {
            if (pos == null) {
                return false;
            }
            BlockPos block = new BlockPos(pos.x(), pos.y(), pos.z());
            if (!level.hasChunkAt(block) || McBuildModule.playerLocked(level, block.getX(), block.getY(), block.getZ())) {
                return false;
            }
            BlockState state = level.getBlockState(block);
            if (unbreakable(level, block, state) || foreignTownBuilding(town, building, block)
                    || protectedBlock(town, building, block, state)) {
                return false;
            }
            boolean cleared = level.setBlock(block, Blocks.AIR.defaultBlockState(), 3);
            survey = null;
            return cleared;
        }
    }

    private record Survey(NewTownBrain.Pos clutter, NewTownBrain.Pos locked, NewTownBrain.Pos hole) {
        private static Survey of(ServerLevel level, Town town, BuildingInstance building, BlockPos worker, CitizenEntity citizen) {
            return of(level, town, building, worker, citizen, null);
        }

        private static Survey of(ServerLevel level, Town town, BuildingInstance building, BlockPos worker, CitizenEntity citizen,
                                 NewTownBrain.Pos skip) {
            BuildingType type = building.type();
            if (type == null) {
                return new Survey(null, null, null);
            }
            int[] size = building.footprint();
            int height = Math.max(1, type.sizeY());
            Set<BlockPos> keep = new HashSet<>();
            for (BuildingType.BuildStep step : type.buildSteps(building.level)) {
                TownStructures.BuildTarget planned = TownStructures.targetFor(building, step);
                if (planned == null || !level.hasChunkAt(planned.pos())
                        || !TownStructures.equivalent(level.getBlockState(planned.pos()), planned.state())) {
                    continue;
                }
                keep.add(planned.pos());
                keepPlacedCompanion(level, planned, keep);
            }
            keep.addAll(building.ringPosts);
            if (building.hasSiteChest) {
                keep.add(new BlockPos(building.siteChestX, building.siteChestY, building.siteChestZ));
            }
            NewTownBrain.Pos clutter = null;
            NewTownBrain.Pos exposed = null;
            NewTownBrain.Pos tree = null;
            NewTownBrain.Pos high = null;
            boolean field = BuildingType.isKind(type.id(), "farm");
            NewTownBrain.Pos locked = null;
            NewTownBrain.Pos hole = null;
            long holeScore = Long.MAX_VALUE;
            int spanX = Math.min(size[0], 48);
            int spanZ = Math.min(size[1], 48);
            int spanY = Math.min(height, 32);
            for (int dx = 0; dx < spanX; dx++) {
                for (int dz = 0; dz < spanZ; dz++) {
                    int x = building.originX + dx;
                    int z = building.originZ + dz;
                    BlockPos below = new BlockPos(x, building.originY - 1, z);
                    if (level.hasChunkAt(below)) {
                        BlockState under = level.getBlockState(below);
                        NewTownBrain.Pos foundHole = null;
                        if (field && under.canBeReplaced()) {
                            // Backfill replaceable columns (air, snow, water) from the
                            // ground up. Skipping fluids left workers stranded in wet
                            // holes while survey chased dry cells across the pad.
                            for (int depth = 2; depth < TownStructures.MAX_FARM_GRADE; depth++) {
                                if (!level.getBlockState(below.below()).canBeReplaced()) break;
                                below = below.below();
                            }
                            under = level.getBlockState(below);
                            if (under.canBeReplaced()
                                    && !McBuildModule.playerLocked(level, x, below.getY(), z)) {
                                foundHole = new NewTownBrain.Pos(x, below.getY(), z);
                            }
                        } else if ((under.isAir() || !under.getFluidState().isEmpty())
                                && !McBuildModule.playerLocked(level, x, below.getY(), z)) {
                            foundHole = new NewTownBrain.Pos(x, below.getY(), z);
                        }
                        // Prefer columns the worker can already reach, then pad-edge
                        // holes next to solid grade. Interior holes across a gappy
                        // pad are last — workers cannot path to them.
                        if (foundHole != null) {
                            long score = worker == null ? (dx * 1000L + dz)
                                    : workScore(foundHole, worker);
                            if (worker != null && worker.getX() == x && worker.getZ() == z) {
                                score -= 1_000_000L;
                            }
                            BlockPos holePos = new BlockPos(foundHole.x(), foundHole.y(), foundHole.z());
                            if (worker != null) {
                                int hdx = Math.abs(worker.getX() - holePos.getX());
                                int hdy = Math.abs(worker.getY() - holePos.getY());
                                int hdz = Math.abs(worker.getZ() - holePos.getZ());
                                if (Math.max(hdx, Math.max(hdy, hdz)) <= 6
                                        || CitizenBlocks.couldReach(worker, holePos)) {
                                    score -= 2_000_000L;
                                }
                            }
                            boolean edge = false;
                            for (net.minecraft.core.Direction dir : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                                BlockPos neighbor = holePos.relative(dir);
                                if (!level.hasChunkAt(neighbor)) {
                                    continue;
                                }
                                BlockState side = level.getBlockState(neighbor);
                                if (!side.canBeReplaced() && side.getFluidState().isEmpty()
                                        && McNavPassage.canStand(level, neighbor.above())) {
                                    edge = true;
                                    break;
                                }
                            }
                            if (!edge) {
                                score += 500_000L;
                            }
                            if (score < holeScore) {
                                holeScore = score;
                                hole = foundHole;
                            }
                        }
                    }
                    for (int dy = 0; dy < spanY; dy++) {
                        BlockPos pos = new BlockPos(x, building.originY + dy, z);
                        if (!level.hasChunkAt(pos) || keep.contains(pos)) {
                            continue;
                        }
                        BlockState state = level.getBlockState(pos);
                        if (state.isAir() || state.canBeReplaced() || foreignTownBuilding(town, building, pos)
                                || protectedBlock(town, building, pos, state)) {
                            continue;
                        }
                        NewTownBrain.Pos spot = new NewTownBrain.Pos(pos.getX(), pos.getY(), pos.getZ());
                        if (McBuildModule.playerLocked(level, pos.getX(), pos.getY(), pos.getZ())
                                || unbreakable(level, pos, state)) {
                            if (locked == null) {
                                locked = spot;
                            }
                            continue;
                        }
                        NewTownBrain.Pos work = spot;
                        if (state.is(BlockTags.LEAVES) || state.is(BlockTags.LOGS)) {
                            NewTownBrain.Pos base = treeWork(level, town, building, pos, keep);
                            if (base == null) {
                                // A lingering canopy without a trunk decays naturally;
                                // it must not hide reachable ground work behind it.
                                if (state.is(BlockTags.LEAVES)) continue;
                            } else if (!foreignTownBuilding(town, building,
                                    new BlockPos(base.x(), base.y(), base.z()))) {
                                work = base;
                            }
                        }
                        BlockPos workPos = new BlockPos(work.x(), work.y(), work.z());
                        boolean reachable = citizen != null && CitizenBlocks.inReach(citizen, workPos);
                        // The nearest dirt can be buried in a hillside. Peel visible
                        // cells first instead of repeatedly navigating into the slope.
                        if (field && citizen != null && reachable
                                && (exposed == null || workScore(work, worker) < workScore(exposed, worker))) {
                            exposed = work;
                        }
                        boolean woody = level.getBlockState(workPos).is(BlockTags.LOGS)
                                || level.getBlockState(workPos).is(BlockTags.LEAVES);
                        // Keep farm clearing on the terrace. Measuring against the
                        // pad origin — not the worker's climbed height — prevents a
                        // loop where builders walk up toward canopy until the old
                        // worker-relative threshold unlocks an unreachable log.
                        if (field && work.y() > building.originY + 3 && !reachable) {
                            if (high == null || workScore(work, worker) < workScore(high, worker)) {
                                high = work;
                            }
                            continue;
                        }
                        if (field && woody && (tree == null || workScore(work, worker) < workScore(tree, worker))) {
                            tree = work;
                        }
                        if (skip != null && skip.equals(work)) {
                            continue;
                        }
                        if (clutter == null || workScore(work, worker) < workScore(clutter, worker)) {
                            clutter = work;
                        }
                    }
                }
            }
            // Prefer terrace work and holes over deferred high canopy. High cells
            // only surface once the pad no longer needs backfill or ground clears.
            NewTownBrain.Pos chosen = exposed != null ? exposed : tree != null ? tree : clutter;
            if (chosen == null && high != null && hole == null) {
                chosen = high;
            }
            return new Survey(chosen, locked, hole);
        }

        /**
         * Door uppers and bed heads are placed together with their lower/foot
         * blueprint target. A reload clears in-memory levelling state, so a
         * survey must recognise those companion cells as real building work
         * instead of digging them up as site clutter.
         */
        private static void keepPlacedCompanion(ServerLevel level, TownStructures.BuildTarget planned,
                                                Set<BlockPos> keep) {
            if (planned.doorLower() && planned.state().getBlock() instanceof DoorBlock) {
                BlockPos upperPos = planned.pos().above();
                if (!level.hasChunkAt(upperPos)) {
                    return;
                }
                BlockState upper = level.getBlockState(upperPos);
                if (upper.getBlock() instanceof DoorBlock
                        && upper.getValue(DoorBlock.HALF) == DoubleBlockHalf.UPPER
                        && upper.getValue(DoorBlock.FACING) == planned.state().getValue(DoorBlock.FACING)) {
                    keep.add(upperPos);
                }
                return;
            }
            if (planned.state().getBlock() instanceof BedBlock
                    && planned.state().getValue(BedBlock.PART) == BedPart.FOOT) {
                BlockPos headPos = planned.pos().relative(planned.state().getValue(BedBlock.FACING));
                if (!level.hasChunkAt(headPos)) {
                    return;
                }
                BlockState head = level.getBlockState(headPos);
                if (head.getBlock() instanceof BedBlock
                        && head.getValue(BedBlock.PART) == BedPart.HEAD
                        && head.getValue(BedBlock.FACING) == planned.state().getValue(BedBlock.FACING)) {
                    keep.add(headPos);
                }
            }
        }

        private static long workScore(NewTownBrain.Pos pos, BlockPos worker) {
            if (worker == null) {
                return pos.y() * 1000L + pos.z() * 32L + pos.x();
            }
            long dx = pos.x() - worker.getX();
            long dz = pos.z() - worker.getZ();
            long dy = pos.y() - worker.getY();
            // Prefer nearby work on the worker's current course. A strong vertical
            // penalty avoids both cliff tops and digging a pit out from underfoot.
            return dx * dx + dz * dz + 6L * dy * dy;
        }

        /** Lowest remaining trunk log of a tree touching the footprint. */
        private static boolean insideSiteOrMargin(BuildingInstance building, BlockPos pos) {
            if (building == null || pos == null) {
                return false;
            }
            int[] size = building.footprint();
            return pos.getX() >= building.originX - 1 && pos.getX() < building.originX + size[0] + 1
                    && pos.getZ() >= building.originZ - 1 && pos.getZ() < building.originZ + size[1] + 1
                    && pos.getY() >= building.originY - 2
                    && pos.getY() < building.originY + Math.max(1, building.type() == null ? 8 : building.type().sizeY()) + 4;
        }

        private static NewTownBrain.Pos treeWork(ServerLevel level, Town town, BuildingInstance building,
                                                BlockPos around, Set<BlockPos> keep) {
            BlockPos seed = null;
            int minY = Math.max(level.getMinBuildHeight(), around.getY() - 16);
            for (int y = minY; y <= around.getY() + 2 && seed == null; y++) {
                for (int dx = -6; dx <= 6 && seed == null; dx++) {
                    for (int dz = -6; dz <= 6; dz++) {
                        BlockPos p = new BlockPos(around.getX() + dx, y, around.getZ() + dz);
                        if (!keep.contains(p) && level.hasChunkAt(p) && level.getBlockState(p).is(BlockTags.LOGS)
                                && insideSiteOrMargin(building, p)
                                && !foreignTownBuilding(town, building, p)) {
                            seed = p;
                            break;
                        }
                    }
                }
            }
            if (seed == null) {
                return null;
            }
            java.util.ArrayDeque<BlockPos> open = new java.util.ArrayDeque<>();
            java.util.HashSet<BlockPos> seen = new java.util.HashSet<>();
            open.add(seed);
            BlockPos best = seed;
            while (!open.isEmpty()) {
                BlockPos p = open.removeFirst();
                if (!seen.add(p) || keep.contains(p) || !level.hasChunkAt(p)
                        || !level.getBlockState(p).is(BlockTags.LOGS)
                        || !insideSiteOrMargin(building, p)
                        || foreignTownBuilding(town, building, p)) {
                    continue;
                }
                if (p.getY() < best.getY() || p.getY() == best.getY()
                        && p.distManhattan(around) < best.distManhattan(around)) {
                    best = p;
                }
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dy = -1; dy <= 1; dy++) {
                        for (int dz = -1; dz <= 1; dz++) {
                            if (dx != 0 || dy != 0 || dz != 0) {
                                open.add(p.offset(dx, dy, dz));
                            }
                        }
                    }
                }
            }
            return new NewTownBrain.Pos(best.getX(), best.getY(), best.getZ());
        }
    }

    private static boolean foreignTownBuilding(Town town, BuildingInstance current, BlockPos pos) {
        if (town == null || pos == null) {
            return false;
        }
        for (BuildingInstance other : town.buildings.values()) {
            if (other == null || other == current) {
                continue;
            }
            if (other.contains(pos)) {
                return true;
            }
        }
        return false;
    }

    private static boolean protectedBlock(Town town, BuildingInstance building, BlockPos pos, BlockState state) {
        return protectedBlock(town, building, pos, state, false);
    }

    private static boolean protectedBlock(Town town, BuildingInstance building, BlockPos pos, BlockState state,
                                          boolean clearingStationTerrain) {
        if (foreignTownBuilding(town, building, pos)) {
            return true;
        }
        if (building != null && building.anchorPos().equals(pos) && !clearingStationTerrain) {
            return true;
        }
        if (state.getBlock() instanceof FenceBlock || state.getBlock() instanceof WallBlock) {
            return true;
        }
        if (state.is(Blocks.CHEST) || state.is(Blocks.TRAPPED_CHEST) || state.is(Blocks.BARREL)) {
            return true;
        }
        if (building.hasSiteChest && pos.getX() == building.siteChestX
                && pos.getY() == building.siteChestY && pos.getZ() == building.siteChestZ) {
            return true;
        }
        for (BlockPos post : building.ringPosts) {
            if (pos.equals(post)) {
                return true;
            }
        }
        return false;
    }

    private static boolean unbreakable(ServerLevel level, BlockPos pos, BlockState state) {
        return state.is(Blocks.BEDROCK) || state.getDestroySpeed(level, pos) < 0.0F;
    }

    private static String dropId(BlockState state) {
        if (state == null || state.isAir() || !state.getFluidState().isEmpty()) {
            return null;
        }
        if (state.is(Blocks.STONE) || state.is(Blocks.DEEPSLATE)) {
            return NewTownBrain.COBBLE;
        }
        Item item = state.getBlock().asItem();
        if (item == null || item == Items.AIR) {
            return null;
        }
        var id = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(item);
        return id == null ? null : id.toString();
    }

    // Removing one stem must leave three intact, unprotected neighbours.
    static boolean mayThinPatch(BlockPos root, java.util.function.Predicate<BlockPos> intact) {
        if (!intact.test(root)) return false;
        int others = 0;
        for (var p : BlockPos.betweenClosed(root.offset(-4, -2, -4), root.offset(4, 2, 4))) {
            if (!root.equals(p) && intact.test(p) && ++others >= 3) return true;
        }
        return false;
    }

    private static final class LiveGrove implements NewTownBrain.Grove {
        private final ServerLevel level;
        private final Town town;
        private final NewTownScan.Memory memory;
        private final BlockPos origin;
        private final long now;
        private boolean chopFailed;
        private final Set<String> timberTrips = new HashSet<>();
        private LiveBody waitingForFlower;
        private LiveBody foundingPlanter;
        private static final String LILAC = "minecraft:lilac";

        private final List<NewTownBrain.Site> sites;

        private LiveGrove(ServerLevel level, Town town, NewTownScan.Memory memory, BlockPos origin, long now,
                          List<NewTownBrain.Site> sites) {
            this.sites = sites;
            this.level = level;
            this.town = town;
            this.memory = memory;
            this.origin = origin;
            this.now = now;
        }

        @Override
        public NewTownBrain.Pos nearestWood(int x, int y, int z) {
            return adapt(memory.nearestWood(now, origin.getX(), origin.getY(), origin.getZ(), probe()));
        }

        @Override
        public NewTownBrain.Pos timber(NewTownBrain.Body worker, String log) {
            return resource(worker, log, false);
        }

        private NewTownBrain.Pos resource(NewTownBrain.Body worker, String log, boolean loose) {
            if (!(worker instanceof LiveBody body)) return null;
            boolean reeds = "minecraft:sugar_cane".equals(log);
            boolean flower = NewTownBrain.wildflower(log) || LILAC.equals(log);
            boolean compost = "compost-leaves".equals(log);
            boolean leaves = compost || "minecraft:oak_leaves".equals(log);
            if (!reeds && !flower && !leaves && !SEEDS.equals(log) && !log.equals(body.timberItem)) {
                body.timberMemory = new NewTownScan.Memory();
                body.timberItem = log;
                body.timberGoal = null;
            }
            body.timberRetry.values().removeIf(t -> now >= t);
            var source = probe();
            var memory = compost ? body.compostLeaves : SEEDS.equals(log) ? body.grassMemory
                    : reeds ? body.caneMemory : flower ? body.flowerMemory(log)
                    : leaves ? body.leafMemory : body.timberMemory;
            boolean local = flower || reeds || leaves || SEEDS.equals(log);
            return adapt(memory.timber(now,
                    new NewTownScan.Pos(origin.getX(), origin.getY(), origin.getZ()),
                    new NewTownScan.Pos(worker.x(), worker.y(), worker.z()), new NewTownScan.Probe() {
                public boolean loaded(int x, int y, int z) {
                    if (local) {
                        long dx = x - origin.getX(), dz = z - origin.getZ();
                        if (dx * dx + dz * dz > (long) town.radius * town.radius) return false;
                    }
                    return source.loaded(x, y, z);
                }
                public boolean rock(int x, int y, int z) { return false; }
                public boolean wood(int x, int y, int z) {
                    var p = new BlockPos(x, y, z);
                    if (leaves) return !body.timberRetry.containsKey(p) && prunable(p, compost);
                    if (LILAC.equals(log)) return !body.timberRetry.containsKey(p) && mayThinPatch(p, LiveGrove.this::wildLilac);
                    if (loose) return !body.timberRetry.containsKey(p) && surface(p, log);
                    return source.wood(x, y, z) && !body.timberRetry.containsKey(p)
                            && log.equals(dropId(level.getBlockState(p)))
                            && !McBuildModule.playerLocked(level, x, y, z);
                }
            }));
        }

        /** A standing tree of this species the worker can reach; leaves his own timber goal and memory alone. */
        private NewTownBrain.Pos reachableLog(NewTownBrain.Body worker, String log) {
            if (!(worker instanceof LiveBody body)) return null;
            body.timberRetry.values().removeIf(t -> now >= t);
            var source = probe();
            var center = new NewTownScan.Pos(origin.getX(), origin.getY(), origin.getZ());
            var at = new NewTownScan.Pos(worker.x(), worker.y(), worker.z());
            if (log.equals(body.timberItem)) {
                // The worker already scans for this species: reuse his own cache.
                return adapt(body.timberMemory.timber(now, center, at, new NewTownScan.Probe() {
                    public boolean loaded(int x, int y, int z) { return source.loaded(x, y, z); }
                    public boolean rock(int x, int y, int z) { return false; }
                    public boolean wood(int x, int y, int z) {
                        var p = new BlockPos(x, y, z);
                        return source.wood(x, y, z) && !body.timberRetry.containsKey(p)
                                && log.equals(dropId(level.getBlockState(p)))
                                && !McBuildModule.playerLocked(level, x, y, z);
                    }
                }));
            }
            // Otherwise read the shared town cache without pruning other species.
            return adapt(memory.timberOf(now, center, at, source, pos -> {
                var p = new BlockPos(pos.x(), pos.y(), pos.z());
                return !body.timberRetry.containsKey(p) && log.equals(dropId(level.getBlockState(p)))
                        && !McBuildModule.playerLocked(level, pos.x(), pos.y(), pos.z());
            }));
        }

        @Override
        public boolean approachTimber(NewTownBrain.Body worker, NewTownBrain.Pos node) {
            return approach(worker, node, false);
        }

        private boolean approach(NewTownBrain.Body worker, NewTownBrain.Pos node, boolean loose) {
            if (!(worker instanceof LiveBody body)) return false;
            var pos = new BlockPos(node.x(), node.y(), node.z());
            if (CitizenBlocks.inReach(body.citizen, pos)) {
                body.timberGoal = null;
                return true;
            }
            if (!pos.equals(body.timberGoal)) {
                body.timberGoal = pos;
                body.timberStand = body.reachableApproach(pos, null);
                if (!loose && body.timberStand == null)
                    body.timberStand = body.reachableApproach(pos, null, -5, -3);
                // Canopy leaves often only have a stand on mid-trunk footing.
                if (!loose && body.timberStand == null)
                    body.timberStand = body.reachableApproach(pos, null, -8, 1);
                // Give long woodland walks enough ticks; the prior sqrt*15 window
                // expired mid-path and retargeted before any harvest (R339).
                body.timberUntil = now + 160 + (long) Math.sqrt(pos.distSqr(body.feet())) * 25;
            }
            if (body.timberStand == null || now >= body.timberUntil) {
                body.timberRetry.put(pos, now + 200);
                body.timberGoal = null;
                body.activity(loose ? "改找可达地表材料" : "改找可达树木");
            } else {
                body.moveToStand(body.timberStand);
                if (!loose && body.timberItem != null && body.timberItem.endsWith("_log")
                        && body.roomFor(body.timberItem) > 0 && !body.citizen.getNavigation().isDone()
                        && body.timberStand.equals(body.citizen.getNavigation().getTargetPos())
                        && level.isLoaded(pos) && body.timberItem.equals(dropId(level.getBlockState(pos)))
                        && !McBuildModule.playerLocked(level, pos.getX(), pos.getY(), pos.getZ()))
                    timberTrips.add(body.timberItem);
                body.activity(loose ? "去采地表材料" : "去砍树");
            }
            return false;
        }

        private boolean recoverSeed(LiveBody body, Item seed) {
            var citizen = body.citizen;
            if (body.fallenSeed == null && now >= body.seedScan) {
                body.seedScan = now + 40;
                body.fallenSeed = level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class,
                        new AABB(origin).inflate(56, 16, 56), e -> availableSeed(e, seed)
                                && BODIES.getOrDefault(level, Map.of()).values().stream().noneMatch(other ->
                                other.fallenSeed == e && now < other.seedDeadline && other.citizen.isAlive()))
                        .stream().min(java.util.Comparator.comparingDouble(e -> citizen.distanceToSqr(e))).orElse(null);
                body.seedDeadline = now + 300;
                body.seedPath = now;
            }
            var drop = body.fallenSeed;
            if (drop == null) return false;
            if (now >= body.seedDeadline || drop.level() != level || !availableSeed(drop, seed)) {
                body.fallenSeed = null;
                body.seedScan = now + (now >= body.seedDeadline ? 400 : 20);
                return false;
            }
            // Walk to the drop. CitizenEntity's normal pickup owns the entire inventory transaction.
            if (now >= body.seedPath && citizen.distanceToSqr(drop) > 1) {
                body.seedPath = now + 40;
                if (!citizen.getNavigation().moveTo(drop.getX(), drop.getY(), drop.getZ(), 1.0)) {
                    body.fallenSeed = null;
                    body.seedScan = now + 200;
                    return false;
                }
                Civitas.LOGGER.debug("Recover seed {} {} {}", body.id(), drop.getItem(), drop.blockPosition());
            }
            body.activity("为补种回收树苗");
            return true;
        }

        private boolean availableSeed(net.minecraft.world.entity.item.ItemEntity drop, Item seed) {
            var p = drop.blockPosition();
            return drop.isAlive() && !drop.hasPickUpDelay() && drop.getItem().is(seed)
                    && !CitizenEntity.isReserved(drop.getItem())
                    && drop.getOwner() == null && drop.onGround() && level.isLoaded(p)
                    && p.distSqr(origin) <= 56 * 56 && !McBuildModule.playerLocked(level, p.getX(), p.getY(), p.getZ());
        }

        private boolean prunable(BlockPos p, boolean compost) {
            if (!level.isLoaded(p)) return false;
            var state = level.getBlockState(p);
            boolean valid = compost ? state.is(Blocks.SPRUCE_LEAVES) || state.is(Blocks.BIRCH_LEAVES) : state.is(Blocks.OAK_LEAVES);
            if (!valid || !NewTownBrain.canPrune(
                    state.getValue(net.minecraft.world.level.block.LeavesBlock.PERSISTENT),
                    state.getValue(net.minecraft.world.level.block.LeavesBlock.DISTANCE),
                    level.getBlockState(p.below()).isAir(), level.getFluidState(p).isEmpty())) return false;
            if (origin.distSqr(p) > (long) town.radius * town.radius
                    || McBuildModule.playerLocked(level, p.getX(), p.getY(), p.getZ())) return false;
            for (var b : town.buildings.values())
                if (nearPlot(p, b.originX, b.originZ, b.footprint())) return false;
            for (var proposal : town.proposals.values())
                if (proposal.type() == null || nearPlot(p, proposal.originX, proposal.originZ,
                        proposal.type().rotateSize(proposal.facing))) return false;
            return true;
        }

        private void gatherFibre(LiveBody body) {
            gatherFibre(body, false);
        }

        private void gatherFibre(LiveBody body, boolean compost) {
            gatherFibre(body, compost, "附近缺橡树苗，请补入工地箱");
        }

        private void gatherFibre(LiveBody body, boolean compost, String noSaplings) {
            if (body.roomFor(NewTownBrain.SAPLING) == 0) {
                body.activity("采苗缺背包空间");
                return;
            }
            if (recoverSeed(body, Items.OAK_SAPLING)) return;
            if (now < body.pruneAfter) {
                body.activity("等待橡树苗掉落");
                return;
            }
            String oak = "minecraft:oak_log";
            // Finish an in-flight oak fell before hunting leaves again. Leaf scans
            // otherwise retarget every tick and abort the chop (R339 thrash).
            if (!compost && body.timberGoal != null && !body.timberRetry.containsKey(body.timberGoal)
                    && level.isLoaded(body.timberGoal)
                    && oak.equals(dropId(level.getBlockState(body.timberGoal)))
                    && !McBuildModule.playerLocked(level, body.timberGoal.getX(), body.timberGoal.getY(),
                    body.timberGoal.getZ())) {
                var tree = new NewTownBrain.Pos(body.timberGoal.getX(), body.timberGoal.getY(), body.timberGoal.getZ());
                if (approachTimber(body, tree)) harvestLog(body, tree, oak);
                return;
            }
            var node = resource(body, "minecraft:oak_leaves", false);
            // Felt burns saplings faster than one scan pass recovers them. After
            // the three rings are marked empty, walk the rings again — but keep
            // timberRetry so unreachable canopy leaves stay blacklisted.
            if (node == null && body.leafMemory.scans() >= NewTownScan.RINGS.length) {
                body.leafMemory.reset();
                node = resource(body, "minecraft:oak_leaves", false);
            }
            boolean alternate = compost && node == null && body.leafMemory.scans() >= NewTownScan.RINGS.length
                    && body.roomFor("minecraft:spruce_sapling") > 0 && body.roomFor("minecraft:birch_sapling") > 0;
            if (alternate) node = resource(body, "compost-leaves", false);
            if (node != null && !body.citizen.getMainHandItem().is(Items.SHEARS)) {
                var leaf = new BlockPos(node.x(), node.y(), node.z());
                // High canopy edges pass canPrune but have no stand within REACH.
                if (!CitizenBlocks.inReach(body.citizen, leaf)) {
                    var stand = body.reachableApproach(leaf, null);
                    if (stand == null) stand = body.reachableApproach(leaf, null, -5, -3);
                    if (stand == null) stand = body.reachableApproach(leaf, null, -8, 1);
                    if (stand == null) {
                        body.timberRetry.put(leaf, now + 600);
                        node = null;
                    }
                }
            }
            if (node != null && !body.citizen.getMainHandItem().is(Items.SHEARS)) {
                if (body.timberGoal != null && !body.timberRetry.containsKey(body.timberGoal)
                        && prunable(body.timberGoal, alternate)) {
                    node = new NewTownBrain.Pos(body.timberGoal.getX(), body.timberGoal.getY(), body.timberGoal.getZ());
                }
                if (!approachTimber(body, node)) return;
                var p = new BlockPos(node.x(), node.y(), node.z());
                int before = body.count(NewTownBrain.SAPLING), sticks = body.count(NewTownBrain.STICK);
                if (!prunable(p, alternate) || p.equals(body.feet().below()) || !CitizenBlocks.destroy(level, body.citizen, p)) {
                    body.timberRetry.put(p, now + 200);
                    return;
                }
                body.activity(alternate ? "修剪云杉或白桦采苗" : "修剪橡树采苗");
                body.pruneAfter = now + 20;
                if (++body.pruned >= 12) {
                    body.pruned = 0;
                    body.pruneAfter = now + 400;
                }
                if (!alternate && (body.count(NewTownBrain.SAPLING) > before || body.count(NewTownBrain.STICK) > sticks))
                    Civitas.LOGGER.info("Pruned oak worker={} pos={} saplings={}->{} sticks={}->{}", body.id(), p,
                            before, body.count(NewTownBrain.SAPLING), sticks, body.count(NewTownBrain.STICK));
                return;
            }
            // No reachable prunable leaf: fell oak so decaying canopy drops saplings.
            if (!compost) {
                var tree = timber(body, oak);
                if (tree == null && body.timberMemory != null
                        && body.timberMemory.scans() >= NewTownScan.RINGS.length) {
                    // Local oak rings exhausted; rescan so a sole hauler is not stuck
                    // on 附近缺橡树苗 after the first pass (R346).
                    body.timberMemory.reset();
                    tree = timber(body, oak);
                }
                if (tree != null) {
                    if (approachTimber(body, tree)) harvestLog(body, tree, oak);
                    return;
                }
            }
            body.activity(noSaplings);
        }

        /** Spruce nursery needs one birch sapling; oak leaf pruning never drops that. */
        private void gatherBirchFibre(LiveBody body) {
            String birch = "minecraft:birch_sapling";
            if (body.roomFor(birch) == 0) {
                body.activity("采苗缺背包空间");
                return;
            }
            if (recoverSeed(body, Items.BIRCH_SAPLING)) return;
            if (now < body.pruneAfter) {
                body.activity("等待白桦树苗掉落");
                return;
            }
            var node = resource(body, "compost-leaves", false);
            if (node == null || body.citizen.getMainHandItem().is(Items.SHEARS)) {
                body.activity("附近缺白桦树苗");
                return;
            }
            if (!approachTimber(body, node)) return;
            var p = new BlockPos(node.x(), node.y(), node.z());
            int before = body.count(birch);
            if (!prunable(p, true) || p.equals(body.feet().below()) || !CitizenBlocks.destroy(level, body.citizen, p)) {
                body.timberRetry.put(p, now + 200);
                return;
            }
            body.activity("修剪白桦或云杉采苗");
            body.pruneAfter = now + 20;
            if (++body.pruned >= 12) {
                body.pruned = 0;
                body.pruneAfter = now + 400;
            }
            if (body.count(birch) > before)
                Civitas.LOGGER.info("Pruned birch worker={} pos={} saplings={}->{}",
                        body.id(), p, before, body.count(birch));
        }

        private boolean openTreePlot(BlockPos p, Block sapling) {
            if (!level.isLoaded(p) || !level.getBlockState(p).isAir()
                    || !surface(p.below(), NewTownBrain.DIRT) || !level.canSeeSky(p)
                    || McBuildModule.playerLocked(level, p.getX(), p.getY(), p.getZ())) return false;
            for (var b : town.buildings.values()) {
                int[] size = b.footprint();
                if (nearPlot(p, b.originX, b.originZ, size)) return false;
            }
            for (var proposal : town.proposals.values()) {
                if (proposal.type() == null || nearPlot(p, proposal.originX, proposal.originZ,
                        proposal.type().rotateSize(proposal.facing))) return false;
            }
            for (var q : BlockPos.betweenClosed(p.offset(-2, 0, -2), p.offset(2, 6, 2))) {
                if (!level.isLoaded(q)) return false;
                var state = level.getBlockState(q);
                if (!state.isAir() && !state.is(Blocks.SHORT_GRASS) && !state.is(Blocks.TALL_GRASS)) return false;
            }
            return sapling.defaultBlockState().canSurvive(level, p);
        }

        private static boolean nearPlot(BlockPos p, int x, int z, int[] size) {
            return p.getX() >= x - 6 && p.getX() < x + size[0] + 6
                    && p.getZ() >= z - 6 && p.getZ() < z + size[1] + 6;
        }

        @Override
        public boolean renewTimber(NewTownBrain.Body raw, McSettleSession session, NewTownBrain.Pos timber, String log) {
            boolean pine = "minecraft:spruce_log".equals(log);
            if (!pine && !"minecraft:oak_log".equals(log)) return false;
            Block sapling = pine ? Blocks.SPRUCE_SAPLING : Blocks.OAK_SAPLING;
            String seed = pine ? "minecraft:spruce_sapling" : NewTownBrain.SAPLING;
            if (!(raw instanceof LiveBody body) || town.lumberCamp() != null
                    || body.timberMemory == null || body.timberMemory.scans() < NewTownScan.RINGS.length) return false;
            if (pine) body.spruceRequestUntil = 0;
            // A floating top left by an earlier harvest has no reachable stand. It must
            // not veto the nursery: R354 cycled 等待下一次巡查林地/改找可达树木 for 48000
            // ticks while four spruce tops hovered out of reach and open plots stayed empty.
            BlockPos timberPos = timber == null ? null : new BlockPos(timber.x(), timber.y(), timber.z());
            boolean timberReachable = timber != null && (!pine || body.hasReachableApproach(timberPos));
            if (pine && timberReachable) return false;
            if (timber == null && body.count(seed) == 0 && body.roomFor(seed) > 0
                    && recoverSeed(body, sapling.asItem())) return true;
            body.fallenSeed = null;
            if (!pine && body.count(seed) <= 1) {
                if (timberReachable) {
                    body.planting = null;
                    return false;
                }
                // Direct log orders also need a second seed before planting the reserve.
                for (var entry : sites) {
                    if (!(entry instanceof LiveSite active) || !log.equals(entry.itemId())) continue;
                    var stock = new LiveDepot(level, active.building);
                    if (stock.count(seed) > 0)
                        takeStock(body, active.building, session, stock, seed, 2 - body.count(seed));
                    else gatherFibre(body);
                    return true;
                }
                // Warehouse spruce/oak products still need fibre when the live cell
                // is spruce_planks (not oak_log). Empty-inv + stale planting used
                // to loop 去补种橡树 at a far plot forever (R344).
                body.planting = null;
                if (town.buildings.values().stream().anyMatch(b ->
                        BuildingType.isKind(b.typeId, "warehouse") && b.status.underWorks())) {
                    gatherFibre(body);
                    return true;
                }
                return false;
            }
            if (pine && body.count(seed) == 0) {
                if (now >= body.plantRetry) body.spruceRequestUntil = now + 200;
                if (body.roomFor(seed) < 2) return false;
                // Shared plantRetry covers oak and spruce. While cooling down,
                // keep renewTimber claimed so gather does not print 附近没有树.
                if (now < body.plantRetry) {
                    body.activity("等待苗木生长或补种冷却");
                    return true;
                }
                var site = town.buildings.values().stream().filter(b -> b.status.underWorks()
                        && TownStorage.foundationDepot(level, b) && TownStructures.currentBuildTarget(b) != null
                        && log.equals(TownStructures.currentBuildTarget(b).itemId())).findFirst().orElse(null);
                if (site == null) return false;
                // Solo (or any) spruce order must still gather nursery inputs. With no
                // helper, supplySpruce never runs; hall often still holds founding oak
                // saplings while the worker sits on 附近没有树.
                int oakNeed = 3 - body.count(NewTownBrain.SAPLING);
                int birchNeed = 1 - body.count("minecraft:birch_sapling");
                if (oakNeed > 0 || birchNeed > 0) {
                    var stock = new LiveDepot(level, site);
                    if (oakNeed > 0 && stock.count(NewTownBrain.SAPLING) > 0) {
                        takeStock(body, site, session, stock, NewTownBrain.SAPLING, oakNeed);
                        return true;
                    }
                    if (birchNeed > 0 && stock.count("minecraft:birch_sapling") > 0) {
                        takeStock(body, site, session, stock, "minecraft:birch_sapling", birchNeed);
                        return true;
                    }
                    var hall = town.townHall();
                    if (hall != null && TownStorage.foundationDepot(level, hall)
                            && !McBuildModule.playerLocked(level, hall.siteChestX, hall.siteChestY, hall.siteChestZ)) {
                        var hallStock = new LiveDepot(level, hall);
                        if (oakNeed > 0 && hallStock.count(NewTownBrain.SAPLING) > 0) {
                            takeStock(body, hall, session, hallStock, NewTownBrain.SAPLING, oakNeed);
                            return true;
                        }
                        if (birchNeed > 0 && hallStock.count("minecraft:birch_sapling") > 0) {
                            takeStock(body, hall, session, hallStock, "minecraft:birch_sapling", birchNeed);
                            return true;
                        }
                    }
                    if (oakNeed > 0) {
                        gatherFibre(body);
                        return true;
                    }
                    // Birch is not recovered by oak leaf pruning; forage birch/spruce leaves.
                    gatherBirchFibre(body);
                    return true;
                }
                var table = SitePlots.findWorkBlock(level, site, Blocks.CRAFTING_TABLE, 6);
                if (table == null) return false;
                if (!CitizenBlocks.inReach(body.citizen, table)) {
                    body.approachWarehouse(table, now);
                    body.activity("去工地育苗");
                    return true;
                }
                var grid = CraftingInput.of(3, 1, List.of(new ItemStack(Items.OAK_SAPLING),
                        new ItemStack(Items.OAK_SAPLING), new ItemStack(Items.BIRCH_SAPLING)));
                var match = level.getRecipeManager().getRecipeFor(net.minecraft.world.item.crafting.RecipeType.CRAFTING,
                        grid, level).orElse(null);
                if (match == null || match.value().getRemainingItems(grid).stream().anyMatch(s -> !s.isEmpty())) return false;
                var result = match.value().assemble(grid, level.registryAccess());
                if (!result.is(Items.SPRUCE_SAPLING) || result.getCount() != 2
                        || !NewTownBrain.craftBatch(session, body, Map.of(NewTownBrain.SAPLING, 2,
                        "minecraft:birch_sapling", 1), seed, 2)) return false;
                Civitas.LOGGER.info("Spruce nursery {} seedlings=2", body.id());
                return true;
            }
            // Sole-hauler warehouse builds cannot burn the tick on reserve
            // replanting while a real oak trunk or canopy is still available (R344).
            // Do not treat incomplete leafMemory scans as canopy — gatherFibre resets
            // the rings whenever they fill, which starved plantTree forever (R346).
            if (!pine && town.buildings.values().stream().anyMatch(b ->
                    BuildingType.isKind(b.typeId, "warehouse") && b.status.underWorks())) {
                if (timberReachable) {
                    body.planting = null;
                    return false;
                }
                boolean canopyLeft = resource(body, "minecraft:oak_leaves", false) != null
                        || timber(body, "minecraft:oak_log") != null;
                if (canopyLeft) {
                    body.planting = null;
                    gatherFibre(body);
                    return true;
                }
                if (body.count(seed) <= 0) {
                    body.planting = null;
                    gatherFibre(body);
                    return true;
                }
            }
            return plantTree(body, session, timber, sapling, seed, pine, timberReachable);
        }

        private boolean plantTree(LiveBody body, McSettleSession session, NewTownBrain.Pos timber,
                                  Block sapling, String seed, boolean pine, boolean timberReachable) {
            if (body.count(seed) <= 0) {
                body.planting = null;
                return false;
            }
            if (body.planting == null && timberReachable
                    && origin.distSqr(new BlockPos(timber.x(), timber.y(), timber.z()))
                    <= NewTownScan.MID * NewTownScan.MID) return false;
            if (body.planting == null && now >= body.plantRetry) {
                body.plantRetry = now + 400;
                // Offset successive surveys so a missed clearing between rays is not lost forever.
                int survey = body.plotSurvey++ & 31;
                BlockPos bestPlot = null;
                double bestScore = Double.MAX_VALUE;
                // Cap survey to near-town rings. Radius 22+ parked the sole hauler
                // ~80 blocks out at 208,66,174 and soft-locked warehouse (R344).
                // R354: the 32-ray x 8..24 grid never reached the nearest open grass
                // plots (eucl 25.6+ at 134,66,196 / 138,66,196), so the spruce nursery
                // surveyed 32 times and planted nothing while floating tops blocked it.
                // Cover 8..32 every 2 blocks with 64 rays; the 8-way jitter still
                // sweeps every gap between rays across successive surveys.
                int maxRadius = 32;
                for (int ring = 0; ring < 13; ring++) {
                    int radius = 8 + ring * 2;
                    if (radius > maxRadius) break;
                    for (int ray = 0; ray < 64; ray++) {
                        double angle = (ray + (survey & 7) / 8.0) * (Math.PI * 2.0 / 64.0);
                        int x = origin.getX() + (int)Math.round(Math.cos(angle) * radius);
                        int z = origin.getZ() + (int)Math.round(Math.sin(angle) * radius);
                        if (!level.hasChunkAt(new BlockPos(x, origin.getY(), z))) continue;
                        BlockPos p = new BlockPos(x, TownStructures.surfaceY(level, x, z), z);
                        if (openTreePlot(p, sapling) && BODIES.getOrDefault(level, Map.of()).values().stream()
                                .noneMatch(other -> other.planting != null && now <= other.plantRetry
                                        && other.citizen.isAlive() && Math.abs(other.planting.getX() - x) <= 2
                                        && Math.abs(other.planting.getZ() - z) <= 2)
                                && body.hasReachableApproach(p)) {
                            double score = p.distSqr(origin) + 0.05D * p.distSqr(body.feet());
                            if (score < bestScore) {
                                bestScore = score;
                                bestPlot = p.immutable();
                            }
                        }
                    }
                }
                body.planting = bestPlot;
                if (bestPlot != null) {
                    // Fixed deadline from survey — do not refresh while walking, or a
                    // stuck nav at a far reload feet-pos extends forever (R344).
                    body.plantRetry = now + 1200L + (long) Math.sqrt(bestPlot.distSqr(body.feet())) * 10L;
                    Civitas.LOGGER.debug("Tree survey {} {} {}", survey, seed, bestPlot);
                }
            }
            BlockPos p = body.planting;
            if (p == null) {
                if (timberReachable) return false;
                body.activity("等待下一次巡查林地");
                return true;
            }
            // A worker far from town (e.g. after felling a distant tree) must walk back
            // to the near-town plot instead of dropping it. Aborting on
            // origin.distSqr(body.feet()) > 48*48 cleared planting right after every
            // survey and soft-locked the warehouse at 358/1225 (R350); the fixed
            // survey deadline above still bounds the walk.
            if (now > body.plantRetry || !level.isLoaded(p) || !level.getBlockState(p).isAir()
                    || origin.distSqr(p) > 32 * 32) {
                body.planting = null;
                body.plantRetry = now + 800L;
                return false;
            }
            if (!CitizenBlocks.inReach(body.citizen, p)) {
                body.approachWarehouse(p, now);
                body.activity(pine ? "去补种云杉" : "去补种橡树");
                return true;
            }
            body.planting = null;
            if (!openTreePlot(p, sapling)) {
                // Leaf-crowded clearings fail only on arrival; back off before
                // the next survey retries the same ring (R344).
                body.plantRetry = now + 1200L;
                return false;
            }
            if (!NewTownBrain.consumeForSite(session, body, seed, 1, () ->
                    CitizenBlocks.place(level, body.citizen, p, sapling.defaultBlockState()))) return false;
            body.activity(pine ? "补种云杉" : "补种橡树");
            body.plantRetry = now + 2400;
            Civitas.LOGGER.info("Planted {} {} left={}", seed, p, body.count(seed));
            return true;
        }

        @Override
        public void flowers(NewTownBrain.Body worker, McSettleSession session, String item) {
            if (!(worker instanceof LiveBody body)) return;
            flowers(body, session, item, item);
        }

        private void flowers(LiveBody body, McSettleSession session, String item, String demand) {
            boolean leaves = item.equals(NewTownBrain.OAK_LEAVES);
            boolean wool = NewTownBrain.feltBinder(item) != null;
            boolean white = item.equals("minecraft:white_wool");
            if (!leaves && !wool && resource(body, item, true) != null) {
                gatherLoose(body, item);
                return;
            }
            if (NewTownBrain.wildflower(item) && body.flowerMemory(item).scans() < NewTownScan.RINGS.length) {
                body.activity("寻找野花");
                return;
            }
            var site = sites.stream().filter(s -> s instanceof LiveSite && demand.equals(s.itemId()))
                    .map(s -> ((LiveSite)s).building).filter(b -> b.hasSiteChest).findFirst().orElse(null);
            var table = site == null ? null : SitePlots.findWorkBlock(level, site, Blocks.CRAFTING_TABLE, 6);
            if (table == null) { body.activity("育花缺工地工作台"); return; }
            String seed = "minecraft:oak_sapling", meal = "minecraft:bone_meal", bone = "minecraft:bone";
            boolean red = item.equals("minecraft:poppy");
            int seeds = wool ? 4 : red ? 2 : 1;
            var depot = new LiveDepot(level, site);
            String binder = wool ? NewTownBrain.feltBinder(item) : leaves ? "minecraft:stick" : meal;
            if (wool && body.count(seed) + depot.count(seed) < seeds) {
                // R338: felt burns 4 oak saplings per batch. After pruning runs dry,
                // the hall chest still holds founding saplings while flowers only
                // looked at the warehouse site box, looping 附近缺橡树苗.
                int need = seeds - body.count(seed);
                if (need > 0 && depot.count(seed) > 0 && body.roomFor(seed) > 0) {
                    takeStock(body, site, session, depot, seed, Math.min(need, depot.count(seed)));
                    return;
                }
                var hall = town.townHall();
                if (need > 0 && hall != null && TownStorage.foundationDepot(level, hall)
                        && !McBuildModule.playerLocked(level, hall.siteChestX, hall.siteChestY, hall.siteChestZ)) {
                    var hallStock = new LiveDepot(level, hall);
                    if (hallStock.count(seed) > 0 && body.roomFor(seed) > 0) {
                        takeStock(body, hall, session, hallStock, seed, Math.min(need, hallStock.count(seed)));
                        return;
                    }
                }
                var boxes = TownStorage.warehouseContainers(level, town);
                if (need > 0 && body.roomFor(seed) > 0
                        && fetchFurnitureSupply(body, session, boxes, seed, need)) return;
                gatherFibre(body);
                // Local canopy exhausted: plant a near-town reserve with the last
                // held saplings so felt batches can resume (R346).
                if (body.count(seed) > 0 && body.count(seed) < seeds
                        && plantTree(body, session, null, Blocks.OAK_SAPLING, seed, false, false)) return;
                return;
            }
            if (NewTownBrain.RED_WOOL.equals(item) && body.count(binder) == 0 && depot.count(binder) == 0) {
                flowers(body, session, binder, demand);
                return;
            }
            // White felt / oak-leaf bundles need a stick binder. Solo warehouse
            // stalls at white_wool when the hauler already holds saplings but
            // never crafts sticks, leaving only the hunger idle caption.
            String stick = "minecraft:stick", oak = "minecraft:oak_planks", log = "minecraft:oak_log";
            if ((white || leaves) && body.count(stick) == 0 && depot.count(stick) == 0) {
                if (body.count(oak) >= 2) {
                    if (!CitizenBlocks.inReach(body.citizen, table)) {
                        body.approachWarehouse(table, now);
                        body.activity("去工作台做木棍");
                        return;
                    }
                    var cells = List.of(new ItemStack(Items.OAK_PLANKS), new ItemStack(Items.OAK_PLANKS));
                    var grid = CraftingInput.of(1, 2, cells);
                    var match = level.getRecipeManager().getRecipeFor(
                            net.minecraft.world.item.crafting.RecipeType.CRAFTING, grid, level).orElse(null);
                    var result = match == null ? ItemStack.EMPTY
                            : match.value().assemble(grid, level.registryAccess());
                    if (result.is(Items.STICK) && match.value().getRemainingItems(grid).stream().allMatch(ItemStack::isEmpty)
                            && NewTownBrain.craftBatch(session, body, Map.of(oak, 2), stick, result.getCount())) {
                        body.activity("用木板做木棍");
                        Civitas.LOGGER.info("Felt sticks worker={} planks=2 sticks={}", body.id(), result.getCount());
                    } else body.activity("检查木棍材料和背包空间");
                    return;
                }
                if (body.count(log) > 0) {
                    sawLog(body, session, log, oak);
                    return;
                }
                if (depot.count(oak) > 0 && body.roomFor(oak) > 0) {
                    takeStock(body, site, session, depot, oak, Math.min(2, depot.count(oak)));
                    return;
                }
                if (depot.count(log) > 0 && body.roomFor(log) > 0) {
                    takeStock(body, site, session, depot, log, 1);
                    return;
                }
                obtainOak(body, site, session, depot);
                return;
            }
            String missing = body.count(seed) < seeds ? seed : leaves || wool ? (body.count(binder) == 0 ? binder : null)
                    : body.count(meal) + body.count(bone) == 0
                    ? (depot.count(meal) > 0 ? meal : bone) : null;
            if (missing != null) {
                int n = missing.equals(seed) ? seeds - body.count(seed) : 1;
                if (depot.count(missing) >= n && body.roomFor(missing) >= n) {
                    takeStock(body, site, session, depot, missing, n);
                } else if (leaves && seed.equals(missing) && town.foundingGrant < 0
                        && BuildingType.isKind(site.typeId, "town_hall") && site.buildTasks.isEmpty()
                        && TownStorage.foundationDepot(level, site) && depot.count(seed) == 0
                        && depot.count(item) == 0 && body.count(item) == 0) {
                    gatherFibre(body, false, "扎枝叶缺橡树苗，可将橡树苗或橡树叶放入工地箱");
                } else if (seed.equals(missing) && NewTownBrain.wildflower(demand)) {
                    gatherFibre(body);
                } else if (bone.equals(missing) && (NewTownBrain.wildflower(demand) || NewTownBrain.RED_BED.equals(demand)
                        || NewTownBrain.RED_WOOL.equals(demand) && BuildingType.isKind(site.typeId, "warehouse"))) {
                    compost(body, session, site, table, depot);
                } else body.activity(NewTownBrain.RED_WOOL.equals(demand) && red ? "红毡缺花，工地箱可补虞美人或育花用橡树苗和骨粉" :
                        white ? "工地箱待补白色羊毛或4橡树苗、1木棍" :
                        wool ? "工地箱待补红色羊毛或4橡树苗、1虞美人" : leaves ? "工地箱待补橡树叶或橡树苗、木棍" :
                        red ? "工地箱待补虞美人或橡树苗、骨粉" : "工地箱待补蒲公英或橡树苗、骨粉");
                return;
            }
            if (!CitizenBlocks.inReach(body.citizen, table)) {
                body.approachWarehouse(table, now);
                body.activity(white ? "去工作台编织白毡" : wool ? "去工作台编织红毡" : leaves ? "去工地工作台扎枝叶" : "去工地工作台育花");
                return;
            }
            boolean grind = !leaves && !wool && body.count(meal) == 0;
            List<ItemStack> input = new ArrayList<>();
            input.add(new ItemStack(grind ? Items.BONE : white || leaves ? Items.STICK : wool ? Items.POPPY : Items.BONE_MEAL));
            if (!grind) for (int i = 0; i < seeds; i++) input.add(new ItemStack(Items.OAK_SAPLING));
            if (wool) input.add(ItemStack.EMPTY);
            var grid = wool ? CraftingInput.of(3, 2, input) : CraftingInput.of(input.size(), 1, input);
            var match = level.getRecipeManager().getRecipeFor(net.minecraft.world.item.crafting.RecipeType.CRAFTING,
                    grid, level).orElse(null);
            String output = grind ? meal : item;
            int count = grind ? 3 : wool ? 2 : seeds + 1;
            var result = match == null ? ItemStack.EMPTY : match.value().assemble(grid, level.registryAccess());
            if (result.getCount() != count || !result.is(BuiltInRegistries.ITEM.get(ResourceLocation.parse(output)))
                    || match.value().getRemainingItems(grid).stream().anyMatch(s -> !s.isEmpty())) {
                body.activity("育花配方不可用");
                return;
            }
            if (NewTownBrain.craftBatch(session, body, grind ? Map.of(bone, 1) : Map.of(seed, seeds, binder, 1), output, count)) {
                body.activity(grind ? "研磨骨粉" : white ? "编织白毡" : wool ? "编织红毡" : leaves ? "捆扎橡树枝叶" : "培育工地花材");
                Civitas.LOGGER.info("Nursery {} {} x{} seeds={} bone={} meal={}", body.id(), output, count,
                        body.count(seed), body.count(bone), body.count(meal));
                if (leaves) Civitas.LOGGER.info("Leaf bundle worker={} saplings={} sticks={} leaves={}", body.id(),
                        body.count(seed), body.count(binder), body.count(item));
            } else body.activity("检查育花材料和背包空间");
        }

        @Override
        public void gatherLoose(NewTownBrain.Body worker, String item) {
            if (!(worker instanceof LiveBody body) || (!NewTownBrain.loose(item) && !"minecraft:clay_ball".equals(item))) return;
            var node = "minecraft:clay_ball".equals(item) ? riverClay(body, item) : resource(worker, item, true);
            if (node == null) {
                // Farm backfill often empties nearby grass after terrace clearing.
                // Pull real dirt already deposited in the warehouse before asking the mayor.
                if (NewTownBrain.DIRT.equals(item) || "minecraft:coarse_dirt".equals(item)
                        || "minecraft:grass_block".equals(item)) {
                    var boxes = TownStorage.warehouseContainers(level, town);
                    String stock = TownStorage.count(boxes, NewTownBrain.DIRT) > 0 ? NewTownBrain.DIRT
                            : TownStorage.count(boxes, "minecraft:grass_block") > 0 ? "minecraft:grass_block"
                            : TownStorage.count(boxes, "minecraft:coarse_dirt") > 0 ? "minecraft:coarse_dirt"
                            : null;
                    if (stock != null && body.roomFor(stock) > 0
                            && fetchFurnitureSupply(body, McSettleModule.session(level), boxes, stock,
                            Math.min(16, body.roomFor(stock)))) {
                        return;
                    }
                }
                if (NewTownBrain.DIRT.equals(item) || "minecraft:coarse_dirt".equals(item)
                        || "minecraft:grass_block".equals(item)) {
                    // Farmland rows still bill dirt after terrace backfill. Ask while
                    // any farm is under works, not only during the pad-clear phase.
                    BuildingInstance farm = town.buildings.values().stream()
                            .filter(b -> b != null && b.status != null && b.status.underWorks()
                                    && BuildingType.isKind(b.typeId, "farm"))
                            .findFirst().orElse(null);
                    TownManager.notifyMayorMaterialShortage(level, town, farm, NewTownBrain.DIRT, 16);
                }
                worker.activity("附近缺少" + switch (item) {
                    case "minecraft:poppy" -> "虞美人，可送至工地箱";
                    case "minecraft:dandelion" -> "蒲公英，可送至工地箱";
                    case "minecraft:gravel" -> "砂砾";
                    case "minecraft:sand" -> "沙子";
                    case "minecraft:clay_ball" -> "黏土球，可送至工地箱";
                    default -> "泥土";
                });
                return;
            }
            var pos = new BlockPos(node.x(), node.y(), node.z());
            if ("minecraft:clay_ball".equals(item)) {
                if (!approachClay(body, pos)) return;
            } else if (!approach(worker, node, true)) return;
            if (!surface(pos, item) || worker.roomFor(item) < ("minecraft:clay_ball".equals(item) ? 4 : 1)) return;
            if (body.feet().below().equals(pos) || !CitizenBlocks.destroy(level, body.citizen, pos)) {
                body.timberRetry.put(pos, now + 100);
                return;
            }
            // CitizenBlocks already inserts real loot, including flint instead of gravel.
            if (NewTownBrain.wildflower(item)) {
                worker.activity("采集工地花材");
                Civitas.LOGGER.info("Wildflower {} at {} stock={}", item, pos, worker.count(item));
            } else worker.activity("采集地表材料");
        }

        private boolean approachClay(LiveBody body, BlockPos p) {
            var citizen = body.citizen;
            if (CitizenBlocks.inReach(citizen, p)) return true;
            int top = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE, p.getX(), p.getZ());
            if (top <= p.getY() + 2) return approach(body, new NewTownBrain.Pos(p.getX(),p.getY(),p.getZ()), true);
            if (now >= body.clayDeadline || citizen.getAirSupply() < 180) {
                body.timberRetry.put(p, now + 600);
                body.clayTarget = null;
                body.activity("返回水面换气");
                return false;
            }
            double dx = p.getX() + .5 - citizen.getX(), dz = p.getZ() + .5 - citizen.getZ();
            if (!citizen.isInWater() || dx * dx + dz * dz > 2.25) {
                body.moveToStand(new BlockPos(p.getX(), top - 1, p.getZ()));
                body.activity("去河面采黏土");
                return false;
            }
            citizen.getNavigation().stop();
            citizen.setDeltaMovement(dx * .12, -.18, dz * .12);
            body.activity("潜水采黏土");
            return false;
        }

        private NewTownBrain.Pos riverClay(LiveBody body, String item) {
            body.timberRetry.values().removeIf(t -> now >= t);
            var target = body.clayTarget;
            if (target != null && !body.timberRetry.containsKey(target) && surface(target, item))
                return new NewTownBrain.Pos(target.getX(), target.getY(), target.getZ());
            body.clayTarget = null;
            if (now < body.clayRetry) return null;
            int r = Math.min(town.radius, NewTownScan.FAR), width = 2 * r + 1;
            for (int i = 0; i < 256; i++) {
                if (body.clayColumn >= width * width) {
                    body.clayColumn = 0;
                    body.clayRetry = now + 600;
                    break;
                }
                int column = body.clayColumn++;
                int dx = column % width - r, dz = column / width - r;
                if (dx * dx + dz * dz > r * r) continue;
                int x = origin.getX() + dx, z = origin.getZ() + dz;
                if (!level.hasChunkAt(new BlockPos(x, origin.getY(), z))) continue;
                int y = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.OCEAN_FLOOR, x, z) - 1;
                var p = new BlockPos(x, y, z);
                if (body.timberRetry.containsKey(p) || !surface(p, item)) continue;
                int top = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE, x, z);
                if (top > y + 12) continue;
                boolean clear = true;
                for (int h = y + 1; h < top; h++) {
                    var above = new BlockPos(x, h, z);
                    if (!level.getFluidState(above).is(net.minecraft.tags.FluidTags.WATER)
                            || !level.getBlockState(above).getCollisionShape(level, above).isEmpty()) {
                        clear = false;
                        break;
                    }
                }
                if (!clear) continue;
                body.clayDeadline = now + 1000;
                body.clayTarget = p;
                Civitas.LOGGER.debug("Clay bank {}", p);
                return new NewTownBrain.Pos(x, y, z);
            }
            return null;
        }

        private boolean surface(BlockPos p, String item) {
            return surface(level, town, origin, p, item);
        }

        private static boolean surface(ServerLevel level, Town town, BlockPos origin, BlockPos p, String item) {
            if (!level.hasChunkAt(p)) return false;
            BlockState state = level.getBlockState(p);
            if (!(switch (item) {
                case "minecraft:gravel" -> state.is(Blocks.GRAVEL);
                case "minecraft:poppy" -> state.is(Blocks.POPPY);
                case "minecraft:dandelion" -> state.is(Blocks.DANDELION);
                case "minecraft:sand" -> state.is(Blocks.SAND);
                case "minecraft:clay_ball" -> state.is(Blocks.CLAY);
                case SEEDS -> (state.is(Blocks.SHORT_GRASS) || state.is(Blocks.TALL_GRASS)
                        && level.getBlockState(p.above()).is(Blocks.TALL_GRASS)
                        && !McBuildModule.playerLocked(level, p.getX(), p.getY()+1, p.getZ()))
                        && level.getBlockState(p.below()).is(Blocks.GRASS_BLOCK)
                        && !McBuildModule.playerLocked(level, p.getX(), p.getY()-1, p.getZ())
                        && town.proposals.values().stream().noneMatch(b -> b.type() == null ||
                        nearPlot(p, b.originX, b.originZ, b.type().rotateSize(b.facing)));
                case COBBLE_ITEM -> state.is(Blocks.STONE) || state.is(Blocks.COBBLESTONE);
                case "minecraft:sugar_cane" -> state.is(Blocks.SUGAR_CANE)
                        && level.getBlockState(p.below()).is(Blocks.SUGAR_CANE)
                        && level.getBlockState(p.above()).isAir()
                        && !McBuildModule.playerLocked(level, p.getX(), p.getY() - 1, p.getZ());
                case NewTownBrain.DIRT -> state.is(Blocks.DIRT) || state.is(Blocks.GRASS_BLOCK);
                default -> false;
            })) return false;
            if (town == null || !level.getBlockState(p.above()).canBeReplaced()
                    || McBuildModule.playerLocked(level, p.getX(), p.getY(), p.getZ())) return false;
            long dx = p.getX() - origin.getX(), dz = p.getZ() - origin.getZ();
            if (dx * dx + dz * dz > (long) town.radius * town.radius) return false;
            for (var building : town.buildings.values()) {
                if (building.hasSiteChest && Math.abs(p.getX() - building.siteChestX) <= 3
                        && Math.abs(p.getZ() - building.siteChestZ) <= 3) return false;
                var entrance = SitePlots.outsideEntrance(building);
                if (Math.abs(p.getX() - entrance.getX()) <= 2 && Math.abs(p.getZ() - entrance.getZ()) <= 2)
                    return false;
                int[] size = building.footprint();
                if (state.is(Blocks.COBBLESTONE) && TownStructures.isStoneYardColumn(building, size, p)) return false;
                if (p.getX() >= building.originX - 1 && p.getX() <= building.originX + size[0]
                        && p.getZ() >= building.originZ - 1 && p.getZ() <= building.originZ + size[1]) return false;
            }
            return true;
        }

        @Override
        public boolean harvestLog(NewTownBrain.Body worker, NewTownBrain.Pos node, String log) {
            if (!(worker instanceof LiveBody body)) return false;
            BlockPos p = new BlockPos(node.x(), node.y(), node.z());
            if (!level.hasChunkAt(p) || p.equals(body.feet().below())
                    || !probe().wood(p.getX(), p.getY(), p.getZ())
                    || !log.equals(dropId(level.getBlockState(p)))
                    || McBuildModule.playerLocked(level, p.getX(), p.getY(), p.getZ())) {
                body.timberRetry.put(p, now + 100);
                return false;
            }
            int before = body.count(log);
            if (!CitizenBlocks.destroy(level, body.citizen, p) || body.count(log) <= before) {
                body.timberRetry.put(p, now + 100);
                chopFailed = true;
                return false;
            }
            Civitas.LOGGER.debug("Timber {} {} {} -> {}", p, log, before, body.count(log));
            if ("minecraft:oak_log".equals(log)) {
                body.oakWait.clear();
            }
            return true;
        }

        @Override
        public boolean chopWood(NewTownBrain.Pos pos) {
            boolean ok = clear(pos);
            if (!ok) {
                chopFailed = true;
            }
            return ok;
        }

        private boolean chopFailedThisTick() {
            return chopFailed;
        }

        @Override
        public NewTownBrain.Pos nearestRock(int x, int y, int z) {
            return adapt(memory.nearestRock(now, origin.getX(), origin.getY(), origin.getZ(), probe()));
        }

        @Override
        public boolean hasMiningTool(NewTownBrain.Body worker) {
            return worker instanceof LiveBody body && hasAnyUsableMinerPickaxe(body.citizen);
        }

        @Override
        public void gatherRock(NewTownBrain.Body worker, McSettleSession session, String item) {
            if (!(worker instanceof LiveBody body)) return;
            if (!COBBLE_ITEM.equals(item)) {
                body.activity("等待加工石材：" + item);
                return;
            }
            if (!equipUsableMinerPickaxe(body.citizen)) {
                // Do not turn the next floor run into sticks while awaiting
                // a delivery on a shared shop site with no surface stone.
                if (sites.size() == 1 && sites.getFirst() instanceof LiveSite shop
                        && shopConstruction(shop.building) && !shop.building.hasSiteChest
                        && resource(body, item, true) == null) {
                    body.activity("等待商铺圆石补给");
                    return;
                }
                preparePick(body, session);
                return;
            }
            var node = resource(body, item, true);
            if (node == null) {
                body.activity("附近缺少露天圆石或石头");
                return;
            }
            if (!approach(body, node, true)) return;
            var pos = new BlockPos(node.x(), node.y(), node.z());
            var tool = body.citizen.getMainHandItem();
            var state = level.getBlockState(pos);
            if (pos.equals(body.feet().below()) || !surface(pos, item) || !tool.isCorrectToolForDrops(state)
                    || body.roomFor(item) < 1 || !level.getEntitiesOfClass(LivingEntity.class, new AABB(pos.above())).isEmpty()) {
                body.timberRetry.put(pos, now + 100);
                return;
            }
            if (now - body.lastDig < 10) return;
            int before = body.count(item), damage = tool.getDamageValue();
            if (CitizenBlocks.destroy(level, body.citizen, pos)) {
                body.lastDig = now;
                body.activity("采集露天石料");
                Civitas.LOGGER.debug("Surface stone {} at {} cobble={} damage={}→{}", state, pos,
                        body.count(item) - before, damage, tool.getDamageValue());
            }
        }

        private boolean fetchFurnitureSupply(LiveBody body, McSettleSession session, List<Container> boxes, String item, int n) {
            if (n <= 0 || body.roomFor(item) == 0) return false;
            var source = findReachableWarehouseSource(body, boxes, item, now);
            if (source == null) {
                for (var box : boxes) {
                    if (!(box instanceof BlockEntity entity) || TownStorage.count(List.of(box), item) == 0) continue;
                    var pos = entity.getBlockPos();
                    var host = town.warehouse();
                    if (host != null && host.contains(pos) && !host.contains(body.feet()))
                        body.approachKiln(pos, host, now, session);
                    else body.approachWarehouse(pos, now);
                    body.activity("绕行领取工地家具材料 " + item);
                    return true;
                }
                return false;
            }
            if (approachFarm(body, source.pos(), "去领取工地家具材料 " + item)) {
                int moved = pickUpSupply(level, source, body, session, item, Math.min(n, body.roomFor(item)));
                if (moved > 0) Civitas.LOGGER.info("Furniture supply {} x{} at {}", item, moved, source.pos());
            }
            return true;
        }

        private void redBed(LiveBody body, BuildingInstance site, McSettleSession session) {
            var boxes = TownStorage.siteAndWarehouse(level, town, site);
            if (fetchFurnitureSupply(body, session, boxes, NewTownBrain.RED_BED, 1)) return;
            var table = SitePlots.findWorkBlock(level, site, Blocks.CRAFTING_TABLE, 6);
            if (table == null || McBuildModule.playerLocked(level, table.getX(), table.getY(), table.getZ())) {
                body.activity("工地红床缺可用工作台");
                return;
            }
            String wool = NewTownBrain.RED_WOOL, plank = "minecraft:oak_planks", log = "minecraft:oak_log";
            if (body.count(wool) < 3) {
                if (fetchFurnitureSupply(body, session, boxes, wool, 3 - body.count(wool))) return;
                if (fetchFurnitureSupply(body, session, boxes, NewTownBrain.SAPLING, 4 - body.count(NewTownBrain.SAPLING))) return;
                if (fetchFurnitureSupply(body, session, boxes, NewTownBrain.POPPY, 1 - body.count(NewTownBrain.POPPY))) return;
                if (body.count(NewTownBrain.POPPY) == 0 && body.count("minecraft:bone_meal") == 0
                        && fetchFurnitureSupply(body, session, boxes, "minecraft:bone_meal", 1)) return;
                flowers(body, session, wool, NewTownBrain.RED_BED);
                return;
            }
            if (body.count(plank) < 3) {
                if (fetchFurnitureSupply(body, session, boxes, plank, 3 - body.count(plank))) return;
                if (body.count(log) > 0) sawLog(body, session, log, plank);
                else if (!fetchFurnitureSupply(body, session, boxes, log, 1)) obtainOak(body, site, session, new LiveDepot(level, site));
                return;
            }
            if (!approachFarm(body, table, "去工地工作台制作红床")) return;
            var grid = CraftingInput.of(3, 2, List.of(new ItemStack(Items.RED_WOOL), new ItemStack(Items.RED_WOOL),
                    new ItemStack(Items.RED_WOOL), new ItemStack(Items.OAK_PLANKS), new ItemStack(Items.OAK_PLANKS),
                    new ItemStack(Items.OAK_PLANKS)));
            var recipe = level.getRecipeManager().getRecipeFor(net.minecraft.world.item.crafting.RecipeType.CRAFTING, grid, level).orElse(null);
            if (recipe == null || recipe.value().getRemainingItems(grid).stream().anyMatch(s -> !s.isEmpty())) return;
            var result = recipe.value().assemble(grid, level.registryAccess());
            if (result.is(Items.RED_BED) && result.getCount() == 1 && NewTownBrain.craftBatch(session, body,
                    Map.of(wool, 3, plank, 3), NewTownBrain.RED_BED, 1)) {
                body.activity("工地红床制作完成");
                Civitas.LOGGER.info("Bed crafted site={} worker={} wool=3 planks=3", site.id, body.id());
            }
        }

        private boolean neededForCourse(LiveBody body, BuildingInstance site, String input) {
            int held = body.count(input);
            return held > 0 && remainingBatch(level, site, input, held) >= held;
        }

        // A mixed delivery can contain the posts and boards for later steps.
        // Do not saw these posts or turn these boards into another batch of doors.
        private boolean shopMaterialsCommitted(LiveBody body, BuildingInstance site, String item) {
            if (site.hasSiteChest || !shopConstruction(site)) return false;
            return switch (item) {
                case "minecraft:furnace" -> neededForCourse(body, site, COBBLE_ITEM);
                case "minecraft:spruce_slab" -> neededForCourse(body, site, "minecraft:spruce_log");
                case "minecraft:chest", "minecraft:barrel", "minecraft:bookshelf", "minecraft:oak_door",
                     "minecraft:crafting_table", "minecraft:lectern" ->
                        neededForCourse(body, site, "minecraft:oak_planks")
                        || neededForCourse(body, site, "minecraft:oak_log");
                default -> false;
            };
        }

        @Override
        public void furnish(NewTownBrain.Body worker, McSettleSession session, String item) {
            if (!(worker instanceof LiveBody body)) return;
            String demand = item;
            var site = sites.stream().filter(s -> s instanceof LiveSite && demand.equals(s.itemId()))
                    .map(s -> ((LiveSite)s).building).findFirst().orElse(null);
            if (site == null) return;
            // An invited diner leaves the active crew with the finished piece
            // still in hand. Do not pay for a second one before the handoff.
            if (BuildingType.isKind(site.typeId, "town_hall") && TownStorage.foundationDepot(level, site)
                    && fittingAtMeal(level, town, item)) {
                body.activity("等待用餐工人送回成品");
                return;
            }
            if (shopMaterialsCommitted(body, site, item)) {
                body.activity("保留本层建材，等待商铺成品 " + item);
                return;
            }
            if (NewTownBrain.GLASS.equals(item)) {
                // Hall founding glass stays on the multi-crew kiln path; a sole
                // warehouse hauler still has to smelt sand at a real furnace or
                // the windows dead-end with only the hunger overlay.
                if ((BuildingType.isKind(site.typeId, "town_hall") && TownStorage.foundationDepot(level, site))
                        || (BuildingType.isKind(site.typeId, "warehouse") && TownStorage.foundationDepot(level, site)))
                    fireMaterial(body, site, session, new LiveDepot(level, site), Items.GLASS);
                return;
            }
            // Farm irrigation water is billed as water_bucket. With no site chest yet,
            // pull a real bucket from the warehouse instead of parking on 工地箱待补材料.
            if ("minecraft:water_bucket".equals(item)) {
                var boxes = site.hasSiteChest
                        ? TownStorage.siteAndWarehouse(level, town, site)
                        : TownStorage.warehouseContainers(level, town);
                if (fetchFurnitureSupply(body, session, boxes, item, 1)) {
                    return;
                }
                body.activity("仓库待补水桶");
                TownManager.notifyMayorMaterialShortage(level, town, site, item, 1);
                return;
            }
            if (NewTownBrain.RED_BED.equals(item)) { redBed(body, site, session); return; }
            if ("minecraft:stonecutter".equals(item) && !site.hasSiteChest && !stonecutterInputs(body, site, session)) return;
            if ("minecraft:crafting_table".equals(item)) {
                String wood = "minecraft:oak_planks";
                if (body.count(wood) < 4) {
                    if (body.count("minecraft:oak_log") > 0) sawLog(body, session, "minecraft:oak_log", wood);
                    else obtainOak(body, site, session, new LiveDepot(level, site));
                    return;
                }
                var grid = CraftingInput.of(2, 2, java.util.stream.IntStream.range(0, 4)
                        .mapToObj(i -> new ItemStack(Items.OAK_PLANKS)).toList());
                var recipe = level.getRecipeManager().getRecipeFor(
                        net.minecraft.world.item.crafting.RecipeType.CRAFTING, grid, level).orElse(null);
                if (recipe == null || recipe.value().getRemainingItems(grid).stream().anyMatch(s -> !s.isEmpty())) return;
                var result = recipe.value().assemble(grid, level.registryAccess());
                if (result.is(Items.CRAFTING_TABLE) && result.getCount() == 1
                        && NewTownBrain.craftBatch(session, body, Map.of(wood, 4), item, 1))
                    Civitas.LOGGER.info("Pocket workbench maker={} spent=4 oak_planks", body.id());
                return;
            }
            if (NewTownBrain.stairInput(item) != null) {
                var plot = site;
                String input = NewTownBrain.stairInput(item);
                if (body.count(input) < 6) {
                    if (plot.hasSiteChest && TownStorage.countSite(level, plot, input) > 0)
                        takeStock(body, plot, session, new LiveDepot(level, plot), input, 6 - body.count(input));
                    else if (input.equals(COBBLE_ITEM)) gatherRock(body, session, input);
                    else if (body.count("minecraft:oak_log") > 0) sawLog(body, session, "minecraft:oak_log", input);
                    else obtainOak(body, plot, session, new LiveDepot(level, plot));
                    return;
                }
            }
            var table = site.hasSiteChest ? SitePlots.findWorkBlock(level, site, Blocks.CRAFTING_TABLE, 6) : builtBench(site);
            if (table == null) table = site.hasSiteChest ? builtBench(site) : SitePlots.findWorkBlock(level, site, Blocks.CRAFTING_TABLE, 6);
            if (BuildingType.isKind(site.typeId, "farm") && town.townHall() != null && town.townHall().isOperational()) {
                var bench = builtBench(town.townHall());
                if (bench != null && !McBuildModule.playerLocked(level, bench.getX(), bench.getY(), bench.getZ())
                        && (table == null || !CitizenBlocks.inReach(body.citizen, table))) table = bench;
            }
            if (table == null && town.townHall() != null && town.townHall().isOperational()) table = builtBench(town.townHall());
            if (table == null && town.warehouse() != null && town.warehouse().isOperational())
                table = SitePlots.findWorkBlock(level, town.warehouse(), Blocks.CRAFTING_TABLE, 6);
            if (table == null || McBuildModule.playerLocked(level, table.getX(), table.getY(), table.getZ())) {
                body.activity("木作缺工地工作台");
                return;
            }
            if (NewTownBrain.ANVIL.equals(item) && site.hasSiteChest) {
                var boxes = TownStorage.siteAndWarehouse(level, town, site);
                String block = "minecraft:iron_block", iron = "minecraft:iron_ingot";
                if (fetchFurnitureSupply(body, session, boxes, item, 1)
                        || fetchFurnitureSupply(body, session, boxes, block, 3 - body.count(block))) return;
                int need = 4 + Math.max(0, 3 - body.count(block)) * 9 - body.count(iron);
                if (need > 0) {
                    if (!fetchFurnitureSupply(body, session, boxes, iron, need)) body.activity("工地铁砧待补铁锭 ×" + need);
                    return;
                }
                if (!approachFarm(body, table, "去工地工作台锻造铁砧")) return;
                boolean compress = body.count(block) < 3;
                var cells = new ArrayList<ItemStack>();
                for (int i = 0; i < 9; i++)
                    cells.add(compress || i == 4 || i >= 6 ? new ItemStack(Items.IRON_INGOT)
                            : i < 3 ? new ItemStack(Items.IRON_BLOCK) : ItemStack.EMPTY);
                var grid = CraftingInput.of(3, 3, cells);
                var recipe = level.getRecipeManager().getRecipeFor(net.minecraft.world.item.crafting.RecipeType.CRAFTING,
                        grid, level).orElse(null);
                if (recipe == null || recipe.value().getRemainingItems(grid).stream().anyMatch(s -> !s.isEmpty())) return;
                var result = recipe.value().assemble(grid, level.registryAccess());
                if (result.is(compress ? Items.IRON_BLOCK : Items.ANVIL) && result.getCount() == 1
                        && NewTownBrain.craftBatch(session, body, compress ? Map.of(iron, 9) : Map.of(block, 3, iron, 4),
                        compress ? block : item, 1))
                    Civitas.LOGGER.info("Smith {} made={} ingots={} blocks={}", body.id(), result, body.count(iron), body.count(block));
                return;
            }
            if (NewTownBrain.WHITE_CARPET.equals(item) && site.hasSiteChest) {
                var boxes = TownStorage.siteAndWarehouse(level, town, site);
                if (fetchFurnitureSupply(body, session, boxes, item, 1)) return;
                String wool = "minecraft:white_wool";
                if (body.count(wool) < 2) {
                    if (fetchFurnitureSupply(body, session, boxes, wool, 2 - body.count(wool))
                            || fetchFurnitureSupply(body, session, boxes, NewTownBrain.SAPLING, 4 - body.count(NewTownBrain.SAPLING))
                            || fetchFurnitureSupply(body, session, boxes, "minecraft:stick", 1 - body.count("minecraft:stick"))) return;
                    flowers(body, session, wool, item);
                    return;
                }
                if (!approachFarm(body, table, "去工地工作台编织地毯")) return;
                var grid = CraftingInput.of(2, 1, List.of(new ItemStack(Items.WHITE_WOOL), new ItemStack(Items.WHITE_WOOL)));
                var recipe = level.getRecipeManager().getRecipeFor(net.minecraft.world.item.crafting.RecipeType.CRAFTING,
                        grid, level).orElse(null);
                if (recipe == null || recipe.value().getRemainingItems(grid).stream().anyMatch(s -> !s.isEmpty())) return;
                var result = recipe.value().assemble(grid, level.registryAccess());
                if (result.is(Items.WHITE_CARPET) && result.getCount() == 3
                        && NewTownBrain.craftBatch(session, body, Map.of(wool, 2), item, 3))
                    Civitas.LOGGER.info("Hut carpet {} wool=2 output=3", site.id);
                return;
            }
            if (NewTownBrain.fittings(item)) {
                if ("minecraft:smooth_stone".equals(item)) {
                    fireMaterial(body, site, session, new LiveDepot(level, site), Items.SMOOTH_STONE);
                    return;
                }
                fittings(body, site, table, session, item);
                return;
            }
            if ("minecraft:spruce_slab".equals(item) || "minecraft:spruce_planks".equals(item)) {
                spruceWork(body, site, table, session, item.endsWith("_slab"));
                return;
            }
            if ("minecraft:bookshelf".equals(item)) {
                var boxes = TownStorage.siteAndWarehouse(level, town, site);
                if (fetchFurnitureSupply(body, session, boxes, item, 1)) return;
                int missing = 3 - body.count("minecraft:book");
                if (missing > 0) {
                    if (fetchFurnitureSupply(body, session, boxes, "minecraft:book", missing)
                            || fetchFurnitureSupply(body, session, boxes, "minecraft:leather", missing - body.count("minecraft:leather"))
                            || fetchFurnitureSupply(body, session, boxes, "minecraft:paper", 3 * missing - body.count("minecraft:paper")))
                        return;
                    bindBooks(body, site, table, session, missing);
                    return;
                }
            }
            boolean lectern = "minecraft:lectern".equals(item);
            if (lectern) {
                if (BuildingType.isKind(site.typeId, "farm") && body.count("minecraft:bookshelf") == 0) {
                    var boxes = TownStorage.warehouseContainers(level, town);
                    if (fetchFurnitureSupply(body, session, boxes, "minecraft:bookshelf", 1)
                            || fetchFurnitureSupply(body, session, boxes, "minecraft:book", 3 - body.count("minecraft:book"))) return;
                }
                String source = "minecraft:bookshelf";
                int amount = 1;
                if (body.count(source) == 0 && body.count("minecraft:book") < 3) {
                    if (TownStorage.countSite(level, site, source) == 0) {
                        source = "minecraft:book";
                        amount = 3 - body.count(source);
                    }
                    if (TownStorage.countSite(level, site, source) < amount) {
                        bindBooks(body, site, table, session, amount);
                        return;
                    }
                    if (body.roomFor(source) < amount) {
                        body.activity("工地箱待补讲台、书架或3本书");
                        return;
                    }
                    var box = new BlockPos(site.siteChestX, site.siteChestY, site.siteChestZ);
                    if (!CitizenBlocks.inReach(body.citizen, box)) {
                        body.approachWarehouse(box, now);
                        body.activity("去工地箱取书材");
                        return;
                    }
                    NewTownBrain.fetchExactFromDepotAtReach(session, body, new LiveDepot(level, site), source, amount);
                    return;
                }
                if (body.count(source) == 0) item = source;
            }
            var id = ResourceLocation.parse(item);
            Item output = BuiltInRegistries.ITEM.get(id);
            if (resolveToolRecipe(level, id, output) == null) {
                body.activity("缺少木作配方");
                return;
            }
            var plan = planTool(level, body, List.of(), table, item, id, output);
            if (output == Items.FURNACE && plan == null) {
                var depot = new LiveDepot(level, site);
                int missing = 8 - body.count(COBBLE_ITEM);
                if (missing <= 0 || body.roomFor(COBBLE_ITEM) < missing || body.roomFor(item) < 1) {
                    body.activity("检查熔炉配方或背包空间");
                } else if (depot.count(COBBLE_ITEM) == 0) {
                    if (BuildingType.isKind(site.typeId, "farm") && fetchFurnitureSupply(body, session,
                            TownStorage.warehouseContainers(level, town), COBBLE_ITEM, missing)) return;
                    gatherRock(body, session, COBBLE_ITEM);
                } else {
                    var box = new BlockPos(site.siteChestX, site.siteChestY, site.siteChestZ);
                    if (!CitizenBlocks.inReach(body.citizen, box)) {
                        body.approachWarehouse(box, now);
                        body.activity("去工地箱取熔炉石料");
                    } else {
                        NewTownBrain.fetchExactFromDepotAtReach(session, body, depot, COBBLE_ITEM, missing);
                    }
                }
                return;
            }
            boolean slab = output == Items.BARREL && body.count("minecraft:oak_slab") < 2
                    || output == Items.LECTERN && body.count("minecraft:oak_slab") < 4;
            String plank = "minecraft:oak_planks";
            if ((output == Items.BARREL || output == Items.BOOKSHELF) && residentialSite(site)) {
                var boxes = TownStorage.siteAndWarehouse(level, town, site);
                if (fetchFurnitureSupply(body, session, boxes, item, 1)) return;
                if (plan == null) {
                    if (slab && fetchFurnitureSupply(body, session, boxes, "minecraft:oak_slab",
                            2 - body.count("minecraft:oak_slab"))) return;
                    int missing = (slab ? 3 : 6) - body.count(plank);
                    if (missing > 0 && (fetchFurnitureSupply(body, session, boxes, plank, missing)
                            || body.count("minecraft:oak_log") == 0
                            && fetchFurnitureSupply(body, session, boxes, "minecraft:oak_log", 1))) return;
                }
            }
            if (plan == null && !(slab && body.count(plank) >= 3)) {
                if (body.count(plank) >= 8 || body.roomFor(plank) < 4 || body.roomFor(item) == 0) {
                    body.activity("检查木作配方或背包空间");
                    return;
                }
                String log = NewTownBrain.logFor(plank);
                if (body.count(log) > 0) {
                    if (NewTownBrain.consumeForSite(session, body, log, 1,
                            () -> NewTownBrain.settleGive(session, body, plank, 4, "joinery-planks"))) body.give(plank, 4);
                    return;
                }
                var depot = new LiveDepot(level, site);
                int needed = slab ? 3 : output == Items.BARREL ? 6 : 8;
                if (depot.count(plank) > 0 && body.count(plank) < needed)
                    takeStock(body, site, session, depot, plank, needed - body.count(plank));
                else obtainOak(body, site, session, depot);
                return;
            }
            if (!CitizenBlocks.inReach(body.citizen, table)) {
                body.approachWarehouse(table, now);
                body.activity(output == Items.FURNACE ? "去工作台做熔炉" : "去工地工作台做木作");
                return;
            }
            if (plan != null) {
                if (craftLumberTool(level, body, plan, session)) {
                    body.activity(output == Items.FURNACE ? "制成熔炉" : "制成工地木作");
                    Civitas.LOGGER.info("Joinery {} paid={} maker={}", item, plan.required, body.id());
                }
                return;
            }
            var recipe = level.getRecipeManager().byKey(ResourceLocation.parse("minecraft:oak_slab")).orElse(null);
            var grid = CraftingInput.of(3, 1, List.of(new ItemStack(Items.OAK_PLANKS),
                    new ItemStack(Items.OAK_PLANKS), new ItemStack(Items.OAK_PLANKS)));
            if (recipe == null || !(recipe.value() instanceof ShapedRecipe shaped) || !shaped.matches(grid, level)) return;
            var result = shaped.assemble(grid, level.registryAccess());
            if (!result.is(Items.OAK_SLAB) || result.getCount() != 6 || body.roomFor("minecraft:oak_slab") < 6) return;
            if (NewTownBrain.consumeForSite(session, body, plank, 3,
                    () -> NewTownBrain.settleGive(session, body, "minecraft:oak_slab", 6, "joinery-slabs")))
                body.give("minecraft:oak_slab", 6);
        }

        // Pick a stable helper, not a different resident on every chunk reload.
        // Keep the first builder and the hauler available for construction.
        private LiveBody tendFoundingPlot(List<NewTownBrain.Body> crew, LiveSite site, McSettleSession session) {
            var id = town.aliveCitizens().stream().filter(c -> "civitas:builder".equals(c.jobId))
                    .skip(1).map(c -> c.entityId).findFirst().orElse(null);
            if (id == null) return null;
            var gardener = crew.stream().filter(b -> b instanceof LiveBody worker && id.equals(worker.citizen.getUUID()))
                    .map(b -> (LiveBody) b).findFirst().orElse(null);
            if (gardener == null || crew.stream().noneMatch(b -> b != gardener && "civitas:builder".equals(b.job()))) return null;
            // This grove is rebuilt for this tick's crew. Keep the actual planter
            // visible to the composter even while it is occupied at the field.
            foundingPlanter = gardener;
            if (now < gardener.gardenRetry || gardener.count(site.itemId()) > 0
                    || holdGrowerForLantern(site.itemId(), NewTownBrain.lanternIron(gardener) > 0,
                            gardener.count("minecraft:torch") > 0)) return null;
            var hall = site.building;
            var plots = plotData(gardener).getLongArray("civitas_seed_plot_" + hall.id);
            if (plots.length == 0 && gardener.count(SEEDS) < 4) {
                if (gardener.roomFor(SEEDS) == 0) return null;
                var grass = resource(gardener, SEEDS, true);
                if (grass != null) {
                    gatherSeed(gardener, grass);
                    return gardener;
                }
                if (gardener.grassMemory.scans() >= NewTownScan.RINGS.length) gardener.gardenRetry = now + 600;
                return null;
            }
            var table = SitePlots.findWorkBlock(level, hall, Blocks.CRAFTING_TABLE, 6);
            if (table != null && plots.length > 0 && town.market() == null
                    && gardener.citizen.hunger() < HUNGER_EAT_THRESHOLD
                    && gardener.count(WHEAT) >= BakeryProduction.WHEAT_PER_BREAD
                    && gardener.count(BakeryProduction.BREAD) == 0
                    && makeFoundingMeal(gardener, session, table)) return gardener;
            if (table != null && seedPlot(gardener, session, hall, table)) return gardener;
            // A growing crop does not occupy a worker.
            gardener.gardenRetry = now + 100;
            return null;
        }

        // This is the grower's own field ration before a market exists. No
        // shop input, treasury, or hunger value is touched by the craft.
        private boolean makeFoundingMeal(LiveBody worker, McSettleSession session, BlockPos table) {
            if (worker.roomFor(BakeryProduction.BREAD) == 0 || !level.getBlockState(table).is(Blocks.CRAFTING_TABLE)
                    || McBuildModule.playerLocked(level, table.getX(), table.getY(), table.getZ())) return false;
            if (!approachFarm(worker, table, "去工地工作台做口粮")) return true;
            var grid = CraftingInput.of(3, 1, List.of(new ItemStack(Items.WHEAT),
                    new ItemStack(Items.WHEAT), new ItemStack(Items.WHEAT)));
            var match = level.getRecipeManager().getRecipeFor(net.minecraft.world.item.crafting.RecipeType.CRAFTING,
                    grid, level).orElse(null);
            if (match == null || match.value().getRemainingItems(grid).stream().anyMatch(s -> !s.isEmpty()))
                return false;
            var result = match.value().assemble(grid, level.registryAccess());
            if (!result.is(Items.BREAD) || result.getCount() != 1) return false;
            int before = worker.count(WHEAT);
            if (!NewTownBrain.craftBatch(session, worker, Map.of(WHEAT, BakeryProduction.WHEAT_PER_BREAD),
                    BakeryProduction.BREAD, 1)) return false;
            worker.activity("用收获的小麦做了面包");
            Civitas.LOGGER.info("Founding bread worker={} table={} wheat={}->{} loaves={}",
                    worker.id(), table, before, worker.count(WHEAT), worker.count(BakeryProduction.BREAD));
            return true;
        }

        private static net.minecraft.nbt.CompoundTag plotData(LiveBody worker) {
            return ((net.neoforged.neoforge.common.extensions.IEntityExtension)
                    (net.minecraft.world.entity.Entity) worker.citizen).getPersistentData();
        }

        private void gatherSeed(LiveBody worker, NewTownBrain.Pos grass) {
            worker.activity("采野草留种");
            if (now < worker.forageAfter || !approach(worker, grass, true)) return;
            var patch = new BlockPos(grass.x(), grass.y(), grass.z());
            if (!surface(patch, SEEDS) || !CitizenBlocks.destroy(level, worker.citizen, patch))
                worker.timberRetry.put(patch, now + 200);
            worker.forageAfter = now + 10;
        }

        // Keep the small seed plot separate from commercial farms. Only harvest marked cells.
        private boolean seedPlot(LiveBody body, McSettleSession session, BuildingInstance site, BlockPos table) {
            var data = plotData(body);
            String key = "civitas_seed_plot_" + site.id;
            var cells = data.getLongArray(key);
            if (cells.length == 0) {
                if (table == null || body.count(SEEDS) < 4 || now < body.plotRetry) return false;
                body.plotRetry = now + 600;
                var plots = new ArrayList<BlockPos>();
                for (var p : BlockPos.spiralAround(table, 32, net.minecraft.core.Direction.EAST, net.minecraft.core.Direction.SOUTH)) {
                    if (!level.hasChunkAt(p)) continue;
                    var land = level.getHeightmapPos(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE,p).below();
                    if (!level.getBlockState(land).is(Blocks.GRASS_BLOCK) || !surface(land, NewTownBrain.DIRT)
                            || !level.getBlockState(land.above()).isAir() || !plotSafe(land)
                            || plots.stream().anyMatch(q -> q.equals(land))) continue;
                    boolean water = false;
                    for (var q : BlockPos.betweenClosed(land.offset(-4,0,-4),land.offset(4,1,4)))
                        if (level.hasChunkAt(q) && level.getFluidState(q).is(net.minecraft.tags.FluidTags.WATER)) { water = true; break; }
                    if (!water || body.reachableApproach(land) == null) continue;
                    plots.add(land);
                    if (plots.size() == 3) break;
                }
                if (plots.isEmpty()) return false;
                cells = plots.stream().mapToLong(BlockPos::asLong).toArray();
                data.putLongArray(key, cells);
                if (!BuildingType.isKind(site.typeId, "town_hall"))
                    body.forageReserve = Math.max(1, body.forageReserve - cells.length);
                Civitas.LOGGER.info("Seed plots {} {}", body.id(), plots);
            }
            for (long packed : cells) {
                var soil = BlockPos.of(packed);
                if (!level.isLoaded(soil) || !plotSafe(soil)) continue;
                var pos = soil.above();
                var state = level.getBlockState(pos);
                boolean tilled = level.getBlockState(soil).is(Blocks.FARMLAND);
                if (tilled && state.is(Blocks.WHEAT) && ((net.minecraft.world.level.block.CropBlock) Blocks.WHEAT).isMaxAge(state)) {
                    if (body.roomFor(SEEDS) < 4 || body.roomFor(WHEAT) < 1) return false;
                    if (!CitizenBlocks.inReach(body.citizen, pos)) {
                        body.approachWarehouse(pos, now);
                        body.activity("去收繁种小麦");
                        return true;
                    }
                    if (CitizenBlocks.destroy(level, body.citizen, pos)) {
                        sow(level, body, session, pos);
                        Civitas.LOGGER.info("Seed harvest {} wheat={} seed={} resown={}", pos, body.count(WHEAT), body.count(SEEDS), level.getBlockState(pos));
                    }
                    return true;
                }
                if (table == null || !state.isAir() || body.count(SEEDS) <= 1) continue;
                if (!tilled && (!level.getBlockState(soil).is(Blocks.GRASS_BLOCK) || !surface(soil, NewTownBrain.DIRT))) continue;
                if (!tilled && body.count(HOE) == 0) {
                    fittings(body, site, table, session, HOE);
                    return true;
                }
                if (!CitizenBlocks.inReach(body.citizen, soil)) {
                    body.approachWarehouse(soil, now);
                    body.activity("去水边繁种");
                    return true;
                }
                if (!tilled) {
                    var hoe = body.citizen.removeItem(HOE, 1);
                    if (hoe.isEmpty()) return false;
                    if (level.setBlockAndUpdate(soil, Blocks.FARMLAND.defaultBlockState()))
                        hoe.hurtAndBreak(1, level, null, ignored -> {});
                    if (!hoe.isEmpty()) body.citizen.addItem(hoe);
                }
                if (level.getBlockState(soil).is(Blocks.FARMLAND)) {
                    sow(level, body, session, pos);
                    Civitas.LOGGER.info("Seed sow {} state={} seed={}", pos, level.getBlockState(pos), body.count(SEEDS));
                }
                return true;
            }
            return false;
        }

        private boolean plotSafe(BlockPos p) {
            return plotSafe(level, town, p);
        }

        private static boolean plotSafe(ServerLevel level, Town town, BlockPos p) {
            return !McBuildModule.playerLocked(level,p.getX(),p.getY(),p.getZ())
                    && !McBuildModule.playerLocked(level,p.getX(),p.getY()+1,p.getZ())
                    && town.buildings.values().stream().noneMatch(b -> nearPlot(p,b.originX,b.originZ,b.footprint()))
                    && town.proposals.values().stream().noneMatch(b -> b.type() == null ||
                    nearPlot(p,b.originX,b.originZ,b.type().rotateSize(b.facing)));
        }

        // Only thin a dense patch. Both halves, the soil, and nearby plans
        // must still be safe when the worker reaches the flower.
        private boolean wildLilac(BlockPos p) {
            if (!level.isLoaded(p) || !level.getBlockState(p).is(Blocks.LILAC)
                    || level.getBlockState(p).getValue(net.minecraft.world.level.block.DoublePlantBlock.HALF) != DoubleBlockHalf.LOWER
                    || !level.getBlockState(p.above()).is(Blocks.LILAC)
                    || level.getBlockState(p.above()).getValue(net.minecraft.world.level.block.DoublePlantBlock.HALF) != DoubleBlockHalf.UPPER
                    || !level.getBlockState(p.below()).is(Blocks.GRASS_BLOCK)
                    || origin.distSqr(p) > (long) town.radius * town.radius
                    || !plotSafe(p) || McBuildModule.playerLocked(level, p.getX(), p.getY() - 1, p.getZ())) return false;
            return town.buildings.values().stream().noneMatch(b -> b.hasSiteChest
                    && Math.abs(p.getX() - b.siteChestX) <= 3 && Math.abs(p.getZ() - b.siteChestZ) <= 3);
        }

        private boolean collectLilac(LiveBody body, BuildingInstance site) {
            if (body.roomFor(LILAC) < 1 || body.count(LILAC) > 0) return false;
            var node = resource(body, LILAC, true);
            if (node == null) return false;
            if (!approach(body, node, true)) {
                body.activity("去采野丁香堆肥");
                return true;
            }
            var p = new BlockPos(node.x(), node.y(), node.z());
            if (!mayThinPatch(p, this::wildLilac) || !CitizenBlocks.destroy(level, body.citizen, p) || body.count(LILAC) != 1) {
                body.timberRetry.put(p, now + 400);
                return false;
            }
            plotData(body).putBoolean("civitas_compost_lilac_" + site.id, true);
            body.activity("采了一株野丁香");
            Civitas.LOGGER.info("Compost gathered lilac worker={} pos={} held={}", body.id(), p, body.count(LILAC));
            return true;
        }

        private boolean harvestKelp(LiveBody body, BuildingInstance site, BlockPos bin, int stage) {
            var target = TownStructures.currentBuildTarget(site);
            if (target == null || !NewTownBrain.wildflower(target.itemId()) || body.roomFor(FoundingKelp.ITEM) == 0
                    || !TownStorage.foundationDepot(level, site)) return false;
            return body.kelp.gather(level, body.citizen, origin, town.radius, site.id.toString(), bin, stage, now,
                    plotData(body), body.timberRetry, this::plotSafe, body::moveToStand, body::activity, 0);
        }

        private void compost(LiveBody body, McSettleSession session, BuildingInstance site, BlockPos table, LiveDepot depot) {
            body.needsComposterSlabs = false;
            body.shortOfCompost = false;
            var side = TownStructures.doorFacing(site.facing).getClockWise();
            var pos = table.relative(side, -1);
            String kit = "minecraft:composter", slab = "minecraft:oak_slab", seed = NewTownBrain.SAPLING;
            if (!level.isLoaded(pos) || McBuildModule.playerLocked(level, pos.getX(), pos.getY(), pos.getZ())
                    || town.buildings.values().stream().anyMatch(b -> SitePlots.marginContains(b, pos.getX(), pos.getZ()))) {
                body.activity("工地堆肥位受保护");
                return;
            }
            var state = level.getBlockState(pos);
            if (!state.is(Blocks.COMPOSTER)) {
                if (!state.isAir() || !level.getBlockState(pos.above()).isAir()
                        || !level.getBlockState(pos.below()).isFaceSturdy(level, pos.below(), net.minecraft.core.Direction.UP)) {
                    body.activity("工地工作台旁缺堆肥空位");
                    return;
                }
                if (body.count(kit) == 0) {
                    if (depot.count(kit) > 0) takeStock(body, site, session, depot, kit, 1);
                    else if (body.count(slab) < 7 && depot.count(slab) > 0)
                        takeStock(body, site, session, depot, slab, 7 - body.count(slab));
                    else {
                        body.needsComposterSlabs = body.count(slab) < 7;
                        fittings(body, site, table, session, body.needsComposterSlabs ? slab : kit);
                    }
                    return;
                }
                if (!CitizenBlocks.inReach(body.citizen, pos)) {
                    body.approachWarehouse(pos, now);
                    body.activity("去工地放堆肥桶");
                    return;
                }
                NewTownBrain.consumeForSite(session, body, kit, 1,
                        () -> CitizenBlocks.place(level, body.citizen, pos, Blocks.COMPOSTER.defaultBlockState()));
                return;
            }
            int stage = state.getValue(net.minecraft.world.level.block.ComposterBlock.LEVEL);
            String cane = "minecraft:sugar_cane";
            boolean fruit = body.count(cane) == 0
                    && NewTownBrain.surplusApples(body.count("minecraft:apple"), body.citizen.hunger());
            boolean hut = BuildingType.isKind(site.typeId, "builder_hut");
            // A marked site is not a planted crop. Do not compost its seeds
            // while still making the hoe, walking there or retrying a sow.
            boolean pot = hut || BuildingType.isKind(site.typeId, "town_hall");
            if (pot && !hut) {
                var planter = foundingPlanter != null && body != foundingPlanter
                        && TownStorage.foundationDepot(level, site) ? foundingPlanter : null;
                body.forageReserve = NewTownBrain.compostSeedReserve(site.id.toString(), body, planter);
            } else if (hut && body.forageReserve < 0) {
                int plots = plotData(body).getLongArray("civitas_seed_plot_" + site.id).length;
                body.forageReserve = plots == 0 ? Math.max(4, body.count(SEEDS)) : Math.max(1, 4 - plots);
            }
            if (hut && stage < 7 && body.count(seed) >= 2 && body.count(seed) <= 4
                    && body.count(SEEDS) <= body.forageReserve && seedPlot(body, session, site, table)) return;
            String picked = "civitas_compost_lilac_" + site.id;
            if (pot && !hut && body.count(LILAC) == 0) plotData(body).remove(picked);
            boolean founding = pot && !hut && town.foundingGrant < 0;
            int kelp = founding ? FoundingKelp.held(plotData(body), site.id.toString(), body.count(FoundingKelp.ITEM)) : 0;
            if (founding) FoundingKelp.mark(plotData(body), site.id.toString(), kelp);
            if (founding && stage < 7 && kelp > 0 && body.kelp.gathering() && harvestKelp(body, site, pos, stage)) return;
            Item spare = !pot ? null : !hut && plotData(body).getBoolean(picked) ? Items.LILAC
                    : kelp > 0 ? Items.KELP
                    : body.count("minecraft:spruce_sapling") > 1 ? Items.SPRUCE_SAPLING
                    : body.count("minecraft:birch_sapling") > 1 ? Items.BIRCH_SAPLING : null;
            int surplus = pot ? body.count(SEEDS) - body.forageReserve : 0;
            if (stage < 7 && pot && !hut && surplus <= 0 && body.count(seed) <= 4
                    && spare == null && !fruit && body.count(cane) == 0 && depot.count(SEEDS) > 0
                    && body.roomFor(SEEDS) > 0) {
                int held = body.count(SEEDS);
                takeStock(body, site, session, depot, SEEDS,
                        Math.min(8, Math.min(depot.count(SEEDS), body.roomFor(SEEDS))));
                if (body.count(SEEDS) > held)
                    Civitas.LOGGER.info("Seed pickup worker={} count={} held={}", body.id(), body.count(SEEDS) - held, body.count(SEEDS));
                return;
            }
            if (stage < 7 && spare == null && body.count(seed) <= 4 && body.count(cane) == 0 && !fruit && surplus < 6
                    && pot && body.count(seed) >= 2 && body.roomFor(SEEDS) > 0
                    && (surplus <= 0 || !CitizenBlocks.inReach(body.citizen, pos))) {
                var grass = resource(body, SEEDS, true);
                if (grass != null) {
                    gatherSeed(body, grass);
                    return;
                }
            }
            if (stage < 7 && spare == null && body.count(seed) <= (pot ? 4 : 7) && body.count(cane) == 0 && !fruit && surplus <= 0) {
                if (depot.count(seed) > 0) {
                    int before = body.count(seed);
                    takeStock(body, site, session, depot, seed, Math.min(8, depot.count(seed)));
                    if (!hut && pot && body.count(seed) > before)
                        Civitas.LOGGER.info("Sapling pickup worker={} count={} held={}", body.id(), body.count(seed) - before, body.count(seed));
                    return;
                }
                var tip = resource(body, cane, true);
                if (tip != null && body.roomFor(cane) > 0) {
                    harvestCane(body, tip);
                    return;
                }
                body.shortOfCompost = true;
                if (founding && body.count(seed) >= 2 && body.grassMemory.scans() >= NewTownScan.RINGS.length
                        && body.leafMemory.scans() >= NewTownScan.RINGS.length) {
                    if (collectLilac(body, site)) return;
                    if (body.flowerMemory(LILAC).scans() >= NewTownScan.RINGS.length && harvestKelp(body, site, pos, stage)) {
                        body.shortOfCompost = false;
                        return;
                    }
                }
                if (pot && !hut) waitingForFlower = body;
                if (residentialSite(site) || pot) {
                    // Existing trunks do not imply that there are leaves left to prune.
                    if (body.count(seed) > (pot ? 3 : 4) && town.lumberCamp() == null
                            && (body.planting != null || now >= body.plantRetry
                            && body.leafMemory.scans() >= NewTownScan.RINGS.length
                            && resource(body, "minecraft:oak_leaves", false) == null)
                            && plantTree(body, session, null, Blocks.OAK_SAPLING, seed, false, false)) return;
                    gatherFibre(body, pot);
                }
                else if (!recoverSeed(body, Items.OAK_SAPLING)) body.activity("工地堆肥待补橡树苗或骨粉");
                return;
            }
            if (!CitizenBlocks.inReach(body.citizen, pos)) {
                if (kelp == 0 || !FoundingKelp.swim(level, body.citizen, pos)) body.approachWarehouse(pos, now);
                body.activity("去工地堆肥");
                return;
            }
            body.activity("工地堆肥 " + stage + "/8");
            if (stage == 7 || now < body.compostRetry) return;
            var bin = ((net.minecraft.world.WorldlyContainerHolder) Blocks.COMPOSTER).getContainer(state, level, pos);
            if (stage == 8) {
                String meal = "minecraft:bone_meal";
                if (!bin.getItem(0).is(Items.BONE_MEAL) || body.roomFor(meal) < 1
                        || !NewTownBrain.settleGive(session, body, meal, 1, "compost")) return;
                bin.removeItem(0, 1);
                bin.setChanged();
                body.give(meal, 1);
                Civitas.LOGGER.info("Compost collected {}", pos);
                return;
            }
            var material = spare != null ? spare : surplus > 0 ? Items.WHEAT_SEEDS : fruit ? Items.APPLE : body.count(seed) <= (pot ? 4 : 7) ? Items.SUGAR_CANE : Items.OAK_SAPLING;
            var input = material.getDefaultInstance();
            if (!bin.canPlaceItemThroughFace(0, input, net.minecraft.core.Direction.UP)) return;
            NewTownBrain.consumeForSite(session, body, itemId(material), 1, () -> {
                body.compostRetry = now + 10;
                bin.setItem(0, input);
                bin.setChanged();
                if (material == Items.OAK_SAPLING && pot && !hut)
                    Civitas.LOGGER.info("Compost fed sapling worker={} stage={} held={}", body.id(), stage, body.count(seed));
                if (material == Items.WHEAT_SEEDS && !hut)
                    Civitas.LOGGER.info("Compost fed seed worker={} stage={} held={} reserve={}", body.id(), stage,
                            body.count(SEEDS), body.forageReserve);
                if (material == Items.KELP) {
                    FoundingKelp.mark(plotData(body), site.id.toString(), kelp - 1);
                    Civitas.LOGGER.info("Compost fed kelp worker={} stage={} held={} remaining={}",
                            body.id(), stage, body.count(FoundingKelp.ITEM), kelp - 1);
                }
                if (material == Items.LILAC) {
                    plotData(body).remove(picked);
                    Civitas.LOGGER.info("Compost fed lilac worker={} stage={} held={}", body.id(), stage, body.count(LILAC));
                }
                Civitas.LOGGER.debug("Compost fed {} stage={} input={} seedlings={}", pos, stage, material, body.count(seed));
                return true;
            });
        }

        private boolean stonecutterInputs(LiveBody body, BuildingInstance site, McSettleSession session) {
            String iron = "minecraft:iron_ingot", stone = "minecraft:stone", tool = "minecraft:stonecutter";
            int metal = Math.max(0, 1 - body.count(iron));
            int rock = Math.max(0, 3 - body.count(stone));
            if (metal == 0 && rock == 0) return true;
            if (now < body.nextStonecutterCheck) return false;
            body.nextStonecutterCheck = now + 20;
            var hall = town.townHall();
            if (hall != null && hall.isOperational()) {
                for (var step : hall.type().buildSteps(hall.level)) {
                    if (!step.state().is(Blocks.FURNACE)) continue;
                    var cell = TownStructures.targetFor(hall, step);
                    if (cell == null || !level.isLoaded(cell.pos()) || !(level.getBlockEntity(cell.pos())
                            instanceof net.minecraft.world.level.block.entity.FurnaceBlockEntity furnace)) continue;
                    var tag = ((net.neoforged.neoforge.common.extensions.IBlockEntityExtension) furnace).getPersistentData();
                    if (tag.hasUUID("civitas_stone_site") && site.id.equals(tag.getUUID("civitas_stone_site"))) {
                        Item product = tag.getBoolean("civitas_cutter_iron") ? Items.IRON_INGOT : Items.STONE;
                        fireMaterial(body, site, session, new LiveDepot(level, site), product, true);
                        return false;
                    }
                }
            }
            var boxes = TownStorage.warehouseContainers(level, town);
            String fetch = tool;
            int amount = 1;
            if (TownStorage.count(boxes, tool) == 0) {
                int lackIron = Math.max(0, metal - TownStorage.count(boxes, iron));
                int lackStone = Math.max(0, rock - TownStorage.count(boxes, stone));
                if (lackStone == 3 && hall != null && hall.isOperational() && body.roomFor(stone) >= 3
                        && body.count(COBBLE_ITEM) >= 3 && (body.count("minecraft:oak_planks") >= 2
                        || body.count("minecraft:oak_log") > 0 && body.roomFor("minecraft:oak_planks") >= 4)) {
                    fireMaterial(body, site, session, new LiveDepot(level, site), Items.STONE, true);
                    return false;
                }
                boolean smelt = lackIron == 1 && lackStone == 0 && hall != null && hall.isOperational();
                if (smelt && body.count("minecraft:raw_iron") > 0) {
                    fireMaterial(body, site, session, new LiveDepot(level, site), Items.IRON_INGOT, true);
                    return false;
                }
                if (smelt && TownStorage.count(boxes, "minecraft:raw_iron") > 0) {
                    fetch = "minecraft:raw_iron";
                } else if (lackIron + lackStone > 0) {
                    if (lackIron > 0 && lackStone == 0) WAITING_IRON.put(site, now + 60);
                    body.activity("仓库待补切石机或" + (lackIron > 0 ? "铁锭或粗铁×1 " : "")
                            + (lackStone > 0 ? "石头×" + lackStone : ""));
                    return false;
                } else {
                    fetch = metal > 0 ? iron : stone;
                    amount = metal > 0 ? metal : rock;
                }
            }
            if (body.roomFor(fetch) < amount) {
                body.activity("领取切石机材料缺背包空间");
                return false;
            }
            var source = findReachableWarehouseSource(body, boxes, fetch, now);
            if (source == null) {
                for (var box : boxes) {
                    if (!(box instanceof BlockEntity entity) || TownStorage.count(List.of(box), fetch) <= 0) continue;
                    var pos = entity.getBlockPos();
                    var host = town.buildings.values().stream().filter(b -> b.isOperational() && b.contains(pos))
                            .findFirst().orElse(null);
                    if (host != null && !host.contains(body.feet())) {
                        body.approachKiln(pos, host, now, session);
                        body.activity("绕行仓库入口取切石机材料");
                        return false;
                    }
                }
                body.activity("切石机材料所在仓库不可达");
                return false;
            }
            if (approachFarm(body, source.pos(), "到仓库领取切石机材料")) {
                int moved = pickUpSupply(level, source, body, session, fetch, amount);
                Civitas.LOGGER.info("Stonecutter collected {} x{} at {}", fetch, moved, source.pos());
            }
            return false;
        }

        private BlockPos builtBench(BuildingInstance plot) {
            var steps = plot.type().buildSteps(plot.level);
            for (int i = 0; i < Math.min(steps.size(), plot.placedSteps); i++) {
                if (!steps.get(i).state().is(Blocks.CRAFTING_TABLE)) continue;
                var built = TownStructures.targetFor(plot, steps.get(i));
                if (built != null && level.isLoaded(built.pos()) && level.getBlockState(built.pos()).is(Blocks.CRAFTING_TABLE))
                    return built.pos();
            }
            return null;
        }

        /** A full backpack can still deliver its contents through the hall depot. */
        private String lanternCargoElsewhere(LiveBody self) {
            Map<UUID, LiveBody> bodies = BODIES.get(level);
            if (bodies == null) return null;
            boolean hasIron = false;
            for (LiveBody other : bodies.values()) {
                if (other == self || other.citizen == null || !other.citizen.isAlive()) continue;
                if (!town.id.toString().equals(other.townKey) || !town.id.equals(other.citizen.townId())
                        || level.getEntity(other.citizen.getUUID()) != other.citizen) continue;
                if (other.count(NewTownBrain.LANTERN) > 0) return "等待同伴送来灯笼";
                if (NewTownBrain.lanternIron(other) > 0) hasIron = true;
            }
            return hasIron && NewTownBrain.lanternIron(self) == 0 ? "等待同伴交接灯笼铁料" : null;
        }

        /** Another resident still carries a torch that can come through the hall depot. */
        private boolean lanternTorchElsewhere(LiveBody self) {
            Map<UUID, LiveBody> bodies = BODIES.get(level);
            if (bodies == null) return false;
            for (LiveBody other : bodies.values()) {
                if (other == self || other.citizen == null || !other.citizen.isAlive()) continue;
                if (!town.id.toString().equals(other.townKey) || !town.id.equals(other.citizen.townId())
                        || level.getEntity(other.citizen.getUUID()) != other.citizen) continue;
                if (other.count("minecraft:torch") > 0) return true;
            }
            return false;
        }

        private void fittings(LiveBody body, BuildingInstance site, BlockPos table, McSettleSession session, String item) {

            if (NewTownBrain.LANTERN.equals(item)) {
                var boxes = TownStorage.siteAndWarehouse(level, town, site);
                String nugget = "minecraft:iron_nugget", iron = "minecraft:iron_ingot", torch = "minecraft:torch";
                if (fetchFurnitureSupply(body, session, boxes, item, 1)) return;
                if (body.count(nugget) < 8) {
                    if (fetchFurnitureSupply(body, session, boxes, nugget, 8 - body.count(nugget))
                            || fetchFurnitureSupply(body, session, boxes, iron, 1 - body.count(iron))) return;
                    if (body.count(iron) == 0) {
                        // A marked batch already belongs to this hall. Finish it
                        // before looking for another worker's material.
                        boolean pending = lanternKiln(level, town, site, true) != null;
                        String transfer = pending ? null : lanternCargoElsewhere(body);
                        if (transfer != null) {
                            body.activity(transfer);
                            return;
                        }
                        var kiln = lanternKiln(level, town, site, false);
                        if (kiln == null) {
                            boolean busy = lanternKilnBusy(level, site, false);
                            boolean supplied = body.count("minecraft:raw_iron") > 0 || body.count(iron) > 0
                                    || TownStorage.count(boxes, "minecraft:raw_iron") > 0
                                    || TownStorage.count(boxes, iron) > 0;
                            body.activity(busy ? "等待熔炉空出" : supplied ? "灯笼缺空闲熔炉"
                                    : "灯笼缺铁锭或粗铁，请补入工地箱");
                            return;
                        }
                        String raw = "minecraft:raw_iron";
                        if (body.count(raw) == 0 && !pending) {
                            if (!fetchFurnitureSupply(body, session, boxes, raw, 1))
                                body.activity("灯笼缺铁锭或粗铁，请补入工地箱");
                            return;
                        }
                        fireMaterial(body, site, session, new LiveDepot(level, site), Items.IRON_INGOT, true, kiln);
                        return;
                    }
                    item = nugget;
                } else if (body.count(torch) == 0) {
                    if (fetchFurnitureSupply(body, session, boxes, torch, 1)) return;
                    // A diner or planter keeps its torch until it is back on the crew;
                    // wait for that handoff instead of burning fresh charcoal for one.
                    if (waitForLanternTorch(body.count("minecraft:torch") == 0, lanternTorchElsewhere(body))) {
                        body.activity("等待同伴交接火把");
                        return;
                    }
                    item = torch;
                }
            }
            if ("minecraft:grindstone".equals(item) && body.count("minecraft:stone_slab") == 0) {
                var stock = new LiveDepot(level, site);
                if (stock.count("minecraft:stone_slab") > 0) {
                    takeStock(body, site, session, stock, "minecraft:stone_slab", 1);
                    return;
                }
                item = "minecraft:stone_slab";
            }
            if ("minecraft:stone_brick_slab".equals(item) && body.count("minecraft:stone_bricks") < 3) {
                var depot = new LiveDepot(level, site);
                int missing = 3 - body.count("minecraft:stone_bricks");
                if (depot.count("minecraft:stone_bricks") > 0) {
                    takeStock(body, site, session, depot, "minecraft:stone_bricks", missing);
                    return;
                }
                if (body.count("minecraft:stone") < 4) {
                    if (depot.count("minecraft:stone") > 0)
                        takeStock(body, site, session, depot, "minecraft:stone", 4 - body.count("minecraft:stone"));
                    else fireMaterial(body, site, session, depot, Items.STONE);
                    return;
                }
                item = "minecraft:stone_bricks";
            }
            String rows = switch (item) {
                case NewTownBrain.LANTERN -> "NNN/NFN/NNN";
                case "minecraft:iron_nugget" -> "I";
                case HOE -> "PP/S /S ";
                case "minecraft:flower_pot" -> "J J/ J ";
                case "minecraft:grindstone" -> "STS/P P";
                case "minecraft:stone_slab" -> "RRR";
                case "minecraft:stonecutter" -> " I /RRR";
                case "minecraft:cobblestone_stairs" -> "K  /KK /KKK";
                case "minecraft:oak_stairs" -> "P  /PP /PPP";
                case "minecraft:stone_bricks" -> "RR/RR";
                case "minecraft:glass_pane" -> "GGG/GGG";
                case "minecraft:oak_slab" -> "PPP";
                case "minecraft:composter" -> "A A/A A/AAA";
                case "minecraft:stone_brick_slab" -> "BBB";
                case "minecraft:oak_door" -> "PP/PP/PP";
                case "minecraft:oak_fence" -> "PSP/PSP";
                case "minecraft:campfire" -> " S /SCS/LLL";
                case "minecraft:torch" -> "C/S";
                default -> throw new IllegalArgumentException(item);
            };
            String stick = "minecraft:stick", oak = "minecraft:oak_planks", log = "minecraft:oak_log";
            if (body.count(stick) < rows.chars().filter(c -> c == 'S').count()) {
                rows = "P/P";
                item = stick;
            }
            var depot = new LiveDepot(level, site);
            Map<String, Integer> costs = new LinkedHashMap<>();
            var cells = new ArrayList<ItemStack>();
            for (char c : rows.replace("/", "").toCharArray()) {
                Item input = switch (c) {
                    case 'N' -> Items.IRON_NUGGET;
                    case 'F' -> Items.TORCH;
                    case 'J' -> Items.BRICK;
                    case 'T' -> Items.STONE_SLAB;
                    case 'I' -> Items.IRON_INGOT;
                    case 'K' -> Items.COBBLESTONE;
                    case 'P' -> Items.OAK_PLANKS;
                    case 'S' -> Items.STICK;
                    case 'C' -> Items.CHARCOAL;
                    case 'L' -> Items.OAK_LOG;
                    case 'R' -> Items.STONE;
                    case 'B' -> Items.STONE_BRICKS;
                    case 'G' -> Items.GLASS;
                    case 'A' -> Items.OAK_SLAB;
                    default -> Items.AIR;
                };
                cells.add(input == Items.AIR ? ItemStack.EMPTY : new ItemStack(input));
                if (input != Items.AIR) costs.merge(itemId(input), 1, Integer::sum);
            }
            for (var cost : costs.entrySet()) {
                String input = cost.getKey();
                int missing = cost.getValue() - body.count(input);
                if (missing <= 0) continue;
                if (depot.count(input) > 0) takeStock(body, site, session, depot, input, missing);
                else if ("minecraft:stonecutter".equals(item)) body.activity("工地箱缺切石机材料：" + input);
                else if (input.equals("minecraft:brick")) fireMaterial(body, site, session, depot, Items.BRICK, true);
                else if (input.equals("minecraft:stone")) fireMaterial(body, site, session, depot, Items.STONE, !"minecraft:stone_bricks".equals(item));
                else if (input.equals("minecraft:charcoal")) burnCharcoal(body, site, session, depot);
                else if (input.equals("minecraft:glass")) fireMaterial(body, site, session, depot, Items.GLASS);
                else if (input.equals(oak) && body.count(log) > 0) sawLog(body, session, log, oak);
                else obtainOak(body, site, session, depot);
                return;
            }
            if (!CitizenBlocks.inReach(body.citizen, table)) {
                if (town.townHall() != null && town.townHall().contains(table))
                    body.approachKiln(table, town.townHall(), now, session);
                else body.approachWarehouse(table, now);
                body.activity("去工作台制作工地配件");
                return;
            }
            int width = rows.contains("/") ? rows.indexOf('/') : rows.length();
            var grid = CraftingInput.of(width, cells.size() / width, cells);
            var holder = level.getRecipeManager().getRecipeFor(
                    net.minecraft.world.item.crafting.RecipeType.CRAFTING, grid, level).orElse(null);
            if (holder == null) { body.activity("检查配件配方：" + item); return; }
            var recipe = holder.value();
            if (!(recipe instanceof ShapedRecipe || "minecraft:iron_nugget".equals(item)) || !recipe.matches(grid, level)
                    || recipe.getRemainingItems(grid).stream().anyMatch(s -> !s.isEmpty())) {
                body.activity("检查配件配方：" + item);
                return;
            }
            var output = recipe.assemble(grid, level.registryAccess());
            if (!item.equals(itemId(output.getItem())) || output.isEmpty()) return;
            if (NewTownBrain.craftBatch(session, body, costs, item, output.getCount()))
                Civitas.LOGGER.info("Fittings {} paid={} maker={}", output, costs, body.id());
        }

        private void spruceWork(LiveBody body, BuildingInstance site, BlockPos table, McSettleSession session, boolean slabs) {
            String spruce = "minecraft:spruce_planks", oak = "minecraft:oak_planks", log = "minecraft:oak_log";
            String pine = "minecraft:spruce_log", coal = "minecraft:charcoal";
            var depot = new LiveDepot(level, site);
            boolean cut = slabs && body.count(spruce) >= 3;
            if (!cut) {
                if (BuildingType.isKind(site.typeId, "farm") && body.count(pine) == 0) {
                    var boxes = TownStorage.warehouseContainers(level, town);
                    if (slabs && fetchFurnitureSupply(body, session, boxes, spruce, 3 - body.count(spruce))) return;
                    if (fetchFurnitureSupply(body, session, boxes, pine, 1)) return;
                }
                String stock = slabs && depot.count(spruce) > 0 ? spruce : depot.count(pine) > 0 ? pine : null;
                if (stock != null) {
                    takeStock(body, site, session, depot, stock, stock.equals(pine) ? 1 : 3 - body.count(spruce));
                    return;
                }
                if (body.count(pine) > 0) {
                    sawLog(body, session, pine, spruce);
                    return;
                }
                if (body.count(coal) == 0 && now >= body.tintUntil) {
                    var tree = timber(body, pine);
                    if (tree != null) {
                        cutLog(body, tree);
                        return;
                    }
                    body.tintUntil = now + 600;
                }
                if (body.count(oak) < 8) {
                    if (depot.count(oak) > 0) takeStock(body, site, session, depot, oak, 8 - body.count(oak));
                    else if (body.count(log) > 0) sawLog(body, session, log, oak);
                    else obtainOak(body, site, session, depot);
                    return;
                }
                if (body.count(coal) == 0) {
                    if (depot.count(coal) > 0) takeStock(body, site, session, depot, coal, 1);
                    else burnCharcoal(body, site, session, depot);
                    return;
                }
            }
            if (!CitizenBlocks.inReach(body.citizen, table)) {
                if (town.townHall() != null && town.townHall().contains(table))
                    body.approachKiln(table, town.townHall(), now, session);
                else body.approachWarehouse(table, now);
                body.activity(cut ? "去工作台切云杉台阶" : "去工作台炭染木板");
                return;
            }
            String output = cut ? "minecraft:spruce_slab" : spruce;
            int count = cut ? 6 : 8;
            var key = ResourceLocation.parse(cut ? output : "civitas:charcoal_tinted_planks");
            var holder = level.getRecipeManager().byKey(key).orElse(null);
            var cells = new ArrayList<ItemStack>();
            for (int i = 0; i < (cut ? 3 : 9); i++)
                cells.add(new ItemStack(cut ? Items.SPRUCE_PLANKS : i == 4 ? Items.CHARCOAL : Items.OAK_PLANKS));
            var grid = CraftingInput.of(3, cut ? 1 : 3, cells);
            if (holder == null || !(holder.value() instanceof ShapedRecipe recipe) || !recipe.matches(grid, level)
                    || recipe.getRemainingItems(grid).stream().anyMatch(s -> !s.isEmpty()) || body.roomFor(output) < count) {
                body.activity("检查木板配方和背包空间");
                return;
            }
            var made = recipe.assemble(grid, level.registryAccess());
            if (!made.is(cut ? Items.SPRUCE_SLAB : Items.SPRUCE_PLANKS) || made.getCount() != count) return;
            if (NewTownBrain.consumeForSite(session, body, cut ? spruce : oak, cut ? 3 : 8,
                    () -> cut ? NewTownBrain.settleGive(session, body, output, count, "cut-slabs")
                            : NewTownBrain.consumeForSite(session, body, coal, 1,
                            () -> NewTownBrain.settleGive(session, body, output, count, "tint-planks")))) {
                body.give(output, count);
                Civitas.LOGGER.info("Joinery {} made={} maker={}", key, made, body.id());
            }
        }

        private void takeStock(LiveBody body, BuildingInstance site, McSettleSession session, LiveDepot depot, String item, int n) {
            var box = new BlockPos(site.siteChestX, site.siteChestY, site.siteChestZ);
            if (!CitizenBlocks.inReach(body.citizen, box)) {
                body.approachWarehouse(box, now);
                body.activity(switch (item) {
                    case "minecraft:bone_meal" -> "去工地箱取骨粉";
                    case "minecraft:bone" -> "去工地箱取骨头磨粉";
                    case "minecraft:oak_sapling" -> "去工地箱取橡树苗";
                    case "minecraft:wheat_seeds" -> "去工地箱取小麦种子";
                    default -> "去工地箱取木作材料";
                });
            } else NewTownBrain.fetchExactFromDepotAtReach(session, body, depot, item, n);
        }

        private void sawLog(LiveBody body, McSettleSession session, String log, String plank) {
            if (body.roomFor(plank) >= 4 && NewTownBrain.consumeForSite(session, body, log, 1,
                    () -> NewTownBrain.settleGive(session, body, plank, 4, "saw-log"))) body.give(plank, 4);
        }

        private void obtainOak(LiveBody body, BuildingInstance site, McSettleSession session, LiveDepot depot) {
            obtainOak(body, site, session, depot, 1);
        }

        private void obtainOak(LiveBody body, BuildingInstance site, McSettleSession session, LiveDepot depot, int demand) {
            String log = "minecraft:oak_log";
            int before = body.count(log);
            if (BuildingType.isKind(site.typeId, "farm")
                    && fetchFurnitureSupply(body, session, TownStorage.warehouseContainers(level, town), log, 1)) {
                if (body.count(log) > before) body.oakWait.clear();
                return;
            }
            if (depot.count(log) > 0) {
                takeStock(body, site, session, depot, log, 1);
                if (body.count(log) > before) body.oakWait.clear();
            }
            else {
                var tree = timber(body, log);
                // The wait window measures an uninterrupted lack of oak: seeing a
                // tree does not restart it (the tree may be unreachable or fail to
                // chop); only a real harvest or pickup resets it.
                int searched = body.oakWait.search(site.id, site.placedSteps, now);
                if (BuildingType.isKind(site.typeId, "farm") && tree == null && searched >= 400
                        && body.timberMemory.scans() >= NewTownScan.RINGS.length && now % 20 == 0
                        && demand > body.count(log) && TownStorage.count(TownStorage.warehouseContainers(level, town), log) == 0) {
                    TownManager.notifyMayorMaterialShortage(level, town, site, log, demand - body.count(log));
                }
                if (renewTimber(body, session, tree, log)) return;
                if (tree == null && body.timberMemory.scans() >= NewTownScan.RINGS.length
                        && body.count(NewTownBrain.SAPLING) < 2) {
                    if (depot.count(NewTownBrain.SAPLING) > 0)
                        takeStock(body, site, session, depot, NewTownBrain.SAPLING, 2 - body.count(NewTownBrain.SAPLING));
                    else if (BuildingType.isKind(site.typeId, "farm")) {
                        var boxes = TownStorage.warehouseContainers(level, town);
                        if (fetchFurnitureSupply(body, session, boxes, NewTownBrain.SAPLING,
                                2 - body.count(NewTownBrain.SAPLING))) return;
                        gatherFibre(body);
                    } else if (!site.hasSiteChest && BuildingType.isKind(site.typeId, "town_hall")) {
                        gatherFibre(body, false, "寻找开工木料，可将橡木板放入我的背包");
                    } else gatherFibre(body);
                } else if (tree == null) body.activity("等待橡树生长");
                else if (approachTimber(body, tree)) harvestLog(body, tree, log);
            }
        }

        private void cutLog(LiveBody body, NewTownBrain.Pos tree) {
            if (!approachTimber(body, tree)) return;
            var p = new BlockPos(tree.x(), tree.y(), tree.z());
            if (p.equals(body.feet().below()) || !CitizenBlocks.destroy(level, body.citizen, p))
                body.timberRetry.put(p, now + 100);
        }

        private void fireMaterial(LiveBody body, BuildingInstance site, McSettleSession session, LiveDepot depot, Item result) {
            fireMaterial(body, site, session, depot, result, false);
        }

        private void fireMaterial(LiveBody body, BuildingInstance site, McSettleSession session, LiveDepot depot,
                                  Item result, boolean cutter) {
            fireMaterial(body, site, session, depot, result, cutter, null);
        }

        private void fireMaterial(LiveBody body, BuildingInstance site, McSettleSession session, LiveDepot depot,
                                  Item result, boolean cutter, BlockPos pending) {
            boolean smooth = result == Items.SMOOTH_STONE, glass = result == Items.GLASS;
            String marker = glass ? "civitas_glass_site" : "civitas_stone_site";
            String plank = "minecraft:oak_planks", stone = "minecraft:stone";
            var host = (smooth || glass || cutter || residentialSite(site) || BuildingType.isKind(site.typeId, "farm"))
                    && town.townHall() != null ? town.townHall() : site;
            var steps = host.type().buildSteps(host.level);
            boolean iron = result == Items.IRON_INGOT, brick = result == Items.BRICK;
            int batch = iron ? 1 : glass ? NewTownBrain.GLASS_BATCH : smooth || cutter ? 3 : 4;
            int fuel = iron ? 1 : glass ? NewTownBrain.GLASS_FUEL : smooth || cutter ? 2 : 3;
            String second = "civitas_stone_refire";
            // A previously busy first furnace can become free while another
            // is still cooking for this site. Resume the marked batch first.
            if (glass) {
                var marked = pendingGlass(level, host, site.id);
                if (marked != null) pending = marked.getBlockPos();
            }
            for (int i = 0; i < Math.min(host.placedSteps, steps.size()); i++) {
                if (!steps.get(i).state().is(Blocks.FURNACE)) continue;
                var target = TownStructures.targetFor(host, steps.get(i));
                if (target == null) continue;
                BlockPos p = target.pos();
                if (pending != null && !pending.equals(p)) continue;
                if (!level.isLoaded(p) || McBuildModule.playerLocked(level, p.getX(), p.getY(), p.getZ())
                        || !(level.getBlockEntity(p) instanceof net.minecraft.world.level.block.entity.FurnaceBlockEntity kiln)) continue;
                var data = ((net.neoforged.neoforge.common.extensions.IBlockEntityExtension) kiln).getPersistentData();
                boolean own = data.hasUUID(marker) && site.id.equals(data.getUUID(marker));
                if (data.hasUUID(glass ? "civitas_stone_site" : "civitas_glass_site")) continue;
                if (!own && (!kiln.isEmpty() || data.hasUUID(marker) || data.hasUUID("civitas_charcoal_site")
                        || level.getBlockState(p).getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.LIT))) continue;
                boolean direct = smooth && body.count(stone) >= batch;
                if (!own && smooth && !direct && depot.count(stone) >= batch - body.count(stone)) {
                    takeStock(body, site, session, depot, stone, batch - body.count(stone));
                    return;
                }
                String raw = iron ? "minecraft:raw_iron" : glass ? "minecraft:sand" : brick ? "minecraft:clay_ball" : COBBLE_ITEM;
                if (!own && !direct && body.count(raw) < batch) {
                    if (iron) return;
                    if (BuildingType.isKind(site.typeId, "farm") && fetchFurnitureSupply(body, session,
                            TownStorage.warehouseContainers(level, town), raw, batch - body.count(raw))) return;
                    if (depot.count(raw) > 0) takeStock(body, site, session, depot, raw, batch - body.count(raw));
                    else if (glass || brick) gatherLoose(body, raw);
                    else gatherRock(body, session, COBBLE_ITEM);
                    return;
                }
                boolean refire = own && smooth && !data.getBoolean(second) && kiln.getItem(0).isEmpty()
                        && kiln.getItem(1).isEmpty() && kiln.getItem(2).is(Items.STONE) && kiln.getItem(2).getCount() == batch;
                int required = smooth && !direct && !own ? 2 * fuel : fuel;
                if ((!own || refire) && body.count(plank) < required) {
                    if (depot.count(plank) > 0) takeStock(body, site, session, depot, plank, required - body.count(plank));
                    else if (body.count("minecraft:oak_log") > 0) sawLog(body, session, "minecraft:oak_log", plank);
                    else obtainOak(body, site, session, depot);
                    return;
                }
                if (!CitizenBlocks.inReach(body.citizen, p)) {
                    body.activity(brick ? "去大厅烧砖" : iron ? "去大厅熔炼粗铁" : glass ? "去熔炉烧玻璃" : "去熔炉烧石料");
                    body.approachKiln(p, host, now, session);
                    return;
                }
                if (own) {
                    if (kiln.isEmpty()) { data.remove(marker); data.remove(second); data.remove("civitas_cutter_iron"); kiln.setChanged(); return; }
                    if (refire) {
                        NewTownBrain.consumeForSite(session, body, plank, fuel, () -> {
                            kiln.setItem(0, kiln.removeItem(2, batch));
                            kiln.setItem(1, new ItemStack(Items.OAK_PLANKS, fuel));
                            data.putBoolean(second, true);
                            kiln.setChanged();
                            Civitas.LOGGER.info("Stone refire {} count={} fuel={}", p, batch, fuel);
                            return true;
                        });
                        return;
                    }
                    Item output = brick ? Items.BRICK : iron ? Items.IRON_INGOT : glass ? Items.GLASS : data.getBoolean(second) ? Items.SMOOTH_STONE : Items.STONE;
                    if (!kiln.getItem(0).isEmpty() || !kiln.getItem(1).isEmpty()
                            || !kiln.getItem(2).is(output) || kiln.getItem(2).getCount() != batch) {
                        body.activity(brick ? "等待砖出炉" : iron ? "等待铁锭出炉" : glass ? "等待玻璃出炉" : "等待石料出炉");
                        return;
                    }
                    String product = itemId(output);
                    if (body.roomFor(product) < batch || !NewTownBrain.settleGive(session, body, product, batch, glass ? "site-glass" : "site-stone")) return;
                    kiln.removeItem(2, batch);
                    body.give(product, batch);
                    data.remove(marker);
                    data.remove(second);
                    data.remove("civitas_cutter_iron");
                    kiln.setChanged();
                    Civitas.LOGGER.info("{} collected {} {} count={}", brick ? "Brick" : iron ? "Iron" : glass ? "Glass" : "Stone", p, product, batch);
                    return;
                }
                NewTownBrain.consumeForSite(session, body, direct ? stone : raw, batch, () ->
                        NewTownBrain.consumeForSite(session, body, plank, fuel, () -> {
                            kiln.setItem(0, new ItemStack(brick ? Items.CLAY_BALL : iron ? Items.RAW_IRON : glass ? Items.SAND : direct ? Items.STONE : Items.COBBLESTONE, batch));
                            kiln.setItem(1, new ItemStack(Items.OAK_PLANKS, fuel));
                            data.putBoolean(second, direct);
                            if (iron) data.putBoolean("civitas_cutter_iron", true);
                            data.putUUID(marker, site.id);
                            kiln.setChanged();
                            Civitas.LOGGER.info("{} loaded {} input={} fuel={}", brick ? "Brick" : iron ? "Iron" : glass ? "Glass" : "Stone", p, kiln.getItem(0), fuel);
                            return true;
                        }));
                return;
            }
            body.activity(glass ? "玻璃加工缺空闲熔炉" : "石料加工缺空闲熔炉");
        }

        private void burnCharcoal(LiveBody body, BuildingInstance site, McSettleSession session, LiveDepot depot) {
            String marker = "civitas_charcoal_site";
            body.birchRequest = null;
            body.fuelSite = null;
            var hall = town.townHall();
            var host = hall != null && hall.isOperational() && (BuildingType.isKind(site.typeId, "warehouse")
                    || BuildingType.isKind(site.typeId, "builder_hut")) ? hall : site;
            var steps = host.type().buildSteps(host.level);
            for (int i = 0; i < Math.min(host.placedSteps, steps.size()); i++) {
                if (!steps.get(i).state().is(Blocks.FURNACE)) continue;
                var target = TownStructures.targetFor(host, steps.get(i));
                if (target == null || !target.state().is(Blocks.FURNACE)) continue;
                var p = target.pos();
                if (!level.isLoaded(p) || McBuildModule.playerLocked(level, p.getX(), p.getY(), p.getZ())
                        || !(level.getBlockEntity(p) instanceof net.minecraft.world.level.block.entity.FurnaceBlockEntity furnace)) continue;
                var data = ((net.neoforged.neoforge.common.extensions.IBlockEntityExtension) furnace).getPersistentData();
                boolean own = data.hasUUID(marker) && site.id.equals(data.getUUID(marker));
                if (data.hasUUID("civitas_stone_site") || data.hasUUID("civitas_glass_site")) continue;
                boolean lit = level.getBlockState(p).getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.LIT);
                if (!own && (data.hasUUID(marker) || !furnace.isEmpty() || lit)) continue;
                boolean ownLog = furnace.getItem(0).is(Items.OAK_LOG) || furnace.getItem(0).is(Items.BIRCH_LOG);
                boolean ownFuel = furnace.getItem(1).isEmpty() || furnace.getItem(1).is(Items.STICK)
                        || furnace.getItem(1).is(Items.OAK_LOG) || furnace.getItem(1).is(Items.BIRCH_LOG);
                // While the batch is burning the fuel slot can already be empty: a log
                // fuel is consumed at ignition and the second stick halfway through, so a
                // lit furnace still holds our batch. A lone charcoal in the output is ours
                // regardless of what sits in the fuel slot.
                boolean ownBatch = charcoalBatchOwned(ownLog, furnace.getItem(0).getCount(),
                        furnace.getItem(2).isEmpty(), furnace.getItem(1).isEmpty(), ownFuel, lit,
                        furnace.getItem(0).isEmpty() && furnace.getItem(2).is(Items.CHARCOAL),
                        furnace.getItem(2).getCount());
                if (own && !furnace.isEmpty() && !ownBatch) {
                    body.activity("等待工地熔炉腾空");
                    return;
                }
                int sticks = 0;
                boolean birch = body.count("minecraft:oak_log") == 0 && depot.count("minecraft:oak_log") == 0;
                if (furnace.isEmpty()) {
                    var type = net.minecraft.world.item.crafting.RecipeType.SMELTING;
                    var input = new net.minecraft.world.item.crafting.SingleRecipeInput(
                            new ItemStack(birch ? Items.BIRCH_LOG : Items.OAK_LOG));
                    var recipe = level.getRecipeManager().getRecipeFor(type, input, level).orElse(null);
                    Object stick = new ItemStack(Items.STICK);
                    if (stick instanceof net.neoforged.neoforge.common.extensions.IItemStackExtension fuelStack
                            && recipe != null && recipe.value().assemble(input, level.registryAccess()).is(Items.CHARCOAL)) {
                        sticks = NewTownBrain.stickFuel(recipe.value().getCookingTime(),
                                fuelStack.getBurnTime(type), 64);
                        if (sticks > body.count("minecraft:stick")) {
                            body.fuelGoal = sticks;
                            body.fuelSite = site.id.toString();
                            body.fuelUntil = now + 200;
                            sticks = 0;
                        }
                    }
                }
                if (birch && sticks > 0 && body.count("minecraft:birch_log") == 0) {
                    if (depot.count("minecraft:birch_log") > 0 && body.roomFor("minecraft:birch_log") > 0) {
                        takeStock(body, site, session, depot, "minecraft:birch_log", 1);
                        return;
                    }
                    body.birchRequest = site.id.toString();
                    body.birchUntil = now + 200;
                }
                boolean useBirch = birch && sticks > 0 && body.count("minecraft:birch_log") > 0;
                if (furnace.isEmpty() && !useBirch && body.count("minecraft:oak_log") < (sticks > 0 ? 1 : 2)) {
                    obtainOak(body, site, session, depot, sticks > 0 ? 1 : 2);
                    return;
                }
                if (!CitizenBlocks.inReach(body.citizen, p)) {
                    body.approachKiln(p, host, now, session);
                    body.activity(own && !furnace.isEmpty() ? "回熔炉收取木炭" : "去大厅熔炉烧木炭");
                    return;
                }
                String log = useBirch ? "minecraft:birch_log" : "minecraft:oak_log", coal = "minecraft:charcoal";
                if (own && furnace.getItem(2).is(Items.CHARCOAL) && furnace.getItem(2).getCount() == 1) {
                    if (body.roomFor(coal) < 1 || !NewTownBrain.settleGive(session, body, coal, 1, "furnace-charcoal")) return;
                    furnace.removeItem(2, 1);
                    body.give(coal, 1);
                    data.remove(marker);
                    furnace.setChanged();
                    Civitas.LOGGER.info("Charcoal collected {}", p);
                    return;
                }
                if (!furnace.isEmpty()) {
                    body.activity("等待木炭出炉");
                    return;
                }
                int fuelCount = sticks > 0 ? sticks : 1;
                var fuel = sticks > 0 ? Items.STICK : Items.OAK_LOG;
                String fuelId = sticks > 0 ? "minecraft:stick" : log;
                if (NewTownBrain.consumeForSite(session, body, log, 1, () ->
                        NewTownBrain.consumeForSite(session, body, fuelId, fuelCount, () -> {
                    furnace.setItem(0, new ItemStack(useBirch ? Items.BIRCH_LOG : Items.OAK_LOG));
                    furnace.setItem(1, new ItemStack(fuel, fuelCount));
                    data.putUUID(marker, site.id);
                    furnace.setChanged();
                    return true;
                }))) {
                    body.fuelSite = null;
                    Civitas.LOGGER.info("Charcoal loaded {} log={} fuel={} x{}", p, log, fuelId, fuelCount);
                }
                return;
            }
            body.activity("烧炭缺空闲熔炉或木炭");
        }

        private void harvestCane(LiveBody body, NewTownBrain.Pos tip) {
            if (!approach(body, tip, true)) return;
            var pos = new BlockPos(tip.x(), tip.y(), tip.z());
            if (surface(pos, "minecraft:sugar_cane") && CitizenBlocks.destroy(level, body.citizen, pos))
                body.activity("留根采甘蔗");
            else body.timberRetry.put(pos, now + 100);
        }

        private void bindBooks(LiveBody body, BuildingInstance site, BlockPos table, McSettleSession session, int needed) {
            String book = "minecraft:book", leather = "minecraft:leather", paper = "minecraft:paper", cane = "minecraft:sugar_cane";
            var depot = new LiveDepot(level, site);
            int books = depot.count(book);
            int missing = needed - books;
            int sheets = body.count(paper) + depot.count(paper);
            int bundles = body.count(cane) + depot.count(cane);
            if (missing <= 0) return;
            if (body.count(leather) + depot.count(leather) < missing) {
                barkSupply(body, table, session, true);
                return;
            }
            if (sheets / 3 + bundles / 3 < missing) {
                var tip = resource(body, cane, true);
                if (tip == null || body.roomFor(cane) < 1) {
                    barkSupply(body, table, session, false);
                    return;
                }
                body.bindingShortageSince = -1;
                harvestCane(body, tip);
                return;
            }
            body.bindingShortageSince = -1;
            boolean makePaper = body.count(paper) < 3 && sheets < 3;
            String input = makePaper ? cane : paper;
            String output = makePaper ? paper : book;
            if (body.roomFor(output) < (makePaper ? 3 : 1)) {
                body.activity("装订缺背包空间");
                return;
            }
            if (books > 0 || body.count(input) < 3 || body.count(leather) == 0) {
                String fetch = books > 0 ? book : body.count(input) < 3 ? input : leather;
                int count = books > 0 ? books : fetch.equals(leather) ? 1 : 3 - body.count(input);
                var box = new BlockPos(depot.x(), depot.y(), depot.z());
                if (!CitizenBlocks.inReach(body.citizen, box)) {
                    body.approachWarehouse(box, now);
                    body.activity("去工地箱取装订材料");
                } else if (body.roomFor(fetch) >= count) {
                    NewTownBrain.fetchExactFromDepotAtReach(session, body, depot, fetch, count);
                }
                return;
            }
            if (!CitizenBlocks.inReach(body.citizen, table)) {
                body.approachWarehouse(table, now);
                body.activity("去工作台装订");
                return;
            }
            var holder = level.getRecipeManager().byKey(ResourceLocation.parse(output)).orElse(null);
            var grid = makePaper ? CraftingInput.of(3, 1, List.of(new ItemStack(Items.SUGAR_CANE),
                    new ItemStack(Items.SUGAR_CANE), new ItemStack(Items.SUGAR_CANE)))
                    : CraftingInput.of(2, 2, List.of(new ItemStack(Items.PAPER), new ItemStack(Items.PAPER),
                            new ItemStack(Items.PAPER), new ItemStack(Items.LEATHER)));
            if (holder == null || !(holder.value() instanceof net.minecraft.world.item.crafting.CraftingRecipe recipe)
                    || !recipe.matches(grid, level) || recipe.getRemainingItems(grid).stream().anyMatch(s -> !s.isEmpty())) return;
            var made = recipe.assemble(grid, level.registryAccess());
            if (!made.is(makePaper ? Items.PAPER : Items.BOOK) || made.getCount() != (makePaper ? 3 : 1)) return;
            if (NewTownBrain.consumeForSite(session, body, input, 3, () -> makePaper
                    ? NewTownBrain.settleGive(session, body, paper, 3, "make-paper")
                    : NewTownBrain.consumeForSite(session, body, leather, 1,
                            () -> NewTownBrain.settleGive(session, body, book, 1, "bind-book")))) {
                body.give(output, made.getCount());
                body.activity(makePaper ? "甘蔗制纸" : "装订书籍");
                Civitas.LOGGER.info("Binding {} output={}", body.id(), made);
            }
        }

        private void barkSupply(LiveBody body, BlockPos table, McSettleSession session, boolean hide) {
            // Allow a player deposit and a full cane search before harvesting wood.
            if (body.bindingShortageSince < 0) body.bindingShortageSince = now;
            if (now - body.bindingShortageSince < 100) {
                body.activity(hide ? "等待皮革或备料鞣革" : "寻找甘蔗或备料制纸");
                return;
            }
            String oak = "minecraft:oak_log", birch = "minecraft:birch_log";
            String output = hide ? "minecraft:leather" : "minecraft:paper";
            int count = hide ? 1 : 3;
            var key = ResourceLocation.fromNamespaceAndPath("civitas", hide ? "plant_leather" : "bark_paper");
            var holder = level.getRecipeManager().byKey(key).orElse(null);
            var grid = hide ? CraftingInput.of(3, 2, List.of(new ItemStack(Items.OAK_LOG), new ItemStack(Items.OAK_LOG),
                    new ItemStack(Items.OAK_LOG), new ItemStack(Items.OAK_LOG), new ItemStack(Items.BIRCH_LOG), ItemStack.EMPTY))
                    : CraftingInput.of(2, 1, List.of(new ItemStack(Items.BIRCH_LOG), new ItemStack(Items.BIRCH_LOG)));
            if (holder == null || !(holder.value() instanceof net.minecraft.world.item.crafting.ShapelessRecipe recipe)
                    || !recipe.matches(grid, level) || recipe.getRemainingItems(grid).stream().anyMatch(s -> !s.isEmpty())
                    || body.roomFor(output) < count) {
                body.activity("检查装订配方和背包空间");
                return;
            }
            var result = recipe.assemble(grid, level.registryAccess());
            if (!result.is(hide ? Items.LEATHER : Items.PAPER) || result.getCount() != count) return;
            String log = hide && body.count(oak) < 4 ? oak : birch;
            if (body.count(log) < (log.equals(oak) ? 4 : hide ? 1 : 2)) {
                var tree = timber(body, log);
                if (tree == null || body.roomFor(log) < 1) body.activity("装订缺料：" + log);
                else if (approachTimber(body, tree)) {
                    var p = new BlockPos(tree.x(), tree.y(), tree.z());
                    if (p.equals(body.feet().below()) || !CitizenBlocks.destroy(level, body.citizen, p))
                        body.timberRetry.put(p, now + 100);
                }
                return;
            }
            if (!CitizenBlocks.inReach(body.citizen, table)) {
                body.approachWarehouse(table, now);
                body.activity(hide ? "去工作台鞣革" : "去工作台制纸");
                return;
            }
            if (NewTownBrain.consumeForSite(session, body, birch, hide ? 1 : 2,
                    () -> hide ? NewTownBrain.consumeForSite(session, body, oak, 4,
                            () -> NewTownBrain.settleGive(session, body, output, count, "plant-leather"))
                            : NewTownBrain.settleGive(session, body, output, count, "bark-paper"))) {
                body.give(output, count);
                body.bindingShortageSince = -1;
                body.activity(hide ? "植物鞣革" : "白桦树皮制纸");
                Civitas.LOGGER.info("Binding {} recipe={} result={}", body.id(), key, result);
            }
        }

        private void preparePick(LiveBody body, McSettleSession session) {
            if (!body.citizen.getMainHandItem().isEmpty()) {
                body.activity("采石需要腾出主手");
                return;
            }
            var site = town.buildings.values().stream().filter(b -> b.status.underWorks() && b.hasSiteChest)
                    .findFirst().orElse(null);
            var table = site == null ? null : SitePlots.findWorkBlock(level, site, Blocks.CRAFTING_TABLE, 6);
            if (table == null && town.townHall() != null && town.townHall().isOperational()) {
                table = builtBench(town.townHall());
            }
            if (table == null || McBuildModule.playerLocked(level, table.getX(), table.getY(), table.getZ())) {
                body.activity("采石缺工作台");
                return;
            }
            var plan = planMinerTool(level, body, List.of(), table);
            if (plan != null && plan.missing.isEmpty()) {
                if (!CitizenBlocks.inReach(body.citizen, table)) {
                    body.approachWarehouse(table, now);
                    body.activity("去工作台制作木镐");
                } else if (craftLumberTool(level, body, plan, session)) body.activity("制成木镐");
                return;
            }
            String sticks = "minecraft:stick";
            for (String wood : List.of("oak", "birch", "spruce", "jungle", "dark_oak", "acacia", "cherry", "mangrove")) {
                String plank = "minecraft:" + wood + "_planks";
                if (body.count(sticks) < 2 && body.count(plank) >= 2 && body.roomFor(sticks) >= 4) {
                    if (NewTownBrain.consumeForSite(session, body, plank, 2,
                            () -> NewTownBrain.settleGive(session, body, sticks, 4, "pick-sticks"))) body.give(sticks, 4);
                    return;
                }
                String log = NewTownBrain.logFor(plank);
                if (body.count(log) > 0 && body.roomFor(plank) >= 4) {
                    if (NewTownBrain.consumeForSite(session, body, log, 1,
                            () -> NewTownBrain.settleGive(session, body, plank, 4, "pick-planks"))) body.give(plank, 4);
                    return;
                }
            }
            if (body.roomFor(SitePlots.preferredLog(town)) == 0 || body.roomFor(SitePlots.preferredPlanks(town)) < 4
                    || body.roomFor(sticks) < 4) {
                body.activity("制作木镐缺背包空间");
                return;
            }
            var tree = timber(body, SitePlots.preferredLog(town));
            if (tree == null) body.activity("制作木镐缺原木");
            else if (approachTimber(body, tree)) CitizenBlocks.destroy(level, body.citizen,
                    new BlockPos(tree.x(), tree.y(), tree.z()));
        }

        private NewTownScan.Probe probe() {
            return new NewTownScan.Probe() {
                @Override
                public boolean loaded(int x, int y, int z) {
                    return level.hasChunkAt(new BlockPos(x, y, z));
                }

                @Override
                public boolean wood(int x, int y, int z) {
                    BlockPos pos = new BlockPos(x, y, z);
                    BlockState state = level.getBlockState(pos);
                    if (!state.is(BlockTags.LOGS)) {
                        return false;
                    }
                    BuildingInstance camp = town == null ? null : town.lumberCamp();
                    if (state.is(Blocks.OAK_LOG)
                            && LumberCampReplant.isOwnedMatureOakLog(level, town, camp, pos)) {
                        return LumberCampReplant.isHarvestableOwnedMatureOakTrunk(level, town, camp, pos);
                    }
                    return !insideTownBuilding(pos);
                }

                @Override
                public boolean rock(int x, int y, int z) {
                    BlockPos pos = new BlockPos(x, y, z);
                    if (insideTownBuilding(pos)) return false;
                    BlockState state = level.getBlockState(pos);
                    return state.is(Blocks.STONE) || state.is(Blocks.COBBLESTONE)
                            || state.is(Blocks.DEEPSLATE) || state.is(Blocks.ANDESITE);
                }

                private boolean insideTownBuilding(BlockPos pos) {
                    if (town != null) {
                        for (BuildingInstance building : town.buildings.values()) {
                            if (building != null && building.contains(pos)) return true;
                        }
                    }
                    return false;
                }
            };
        }

        private static NewTownBrain.Pos adapt(NewTownScan.Pos pos) {
            return pos == null ? null : new NewTownBrain.Pos(pos.x(), pos.y(), pos.z());
        }

        private boolean clear(NewTownBrain.Pos pos) {
            if (pos == null) {
                return false;
            }
            BlockPos block = new BlockPos(pos.x(), pos.y(), pos.z());
            if (!level.hasChunkAt(block) || foreignTownBuilding(town, null, block)) {
                return false;
            }
            return level.setBlock(block, Blocks.AIR.defaultBlockState(), 3);
        }
    }
}
