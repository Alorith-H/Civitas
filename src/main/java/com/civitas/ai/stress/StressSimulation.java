package com.civitas.ai.stress;

import com.civitas.ai.build.BuildStepOptions;
import com.civitas.ai.build.BuildStepResult;
import com.civitas.ai.build.ConstructionJob;
import com.civitas.ai.build.ConstructionPipeline;
import com.civitas.ai.build.ConstructionSettlementPort;
import com.civitas.ai.build.InMemoryBuildWorld;
import com.civitas.ai.build.SiteAccessManager;
import com.civitas.ai.build.TargetKeyLockTable;
import com.civitas.ai.core.ClaimTable;
import com.civitas.ai.core.ClaimToken;
import com.civitas.ai.core.ControlMode;
import com.civitas.ai.core.FakeClock;
import com.civitas.ai.core.ItemInventory;
import com.civitas.ai.core.LedgerEntry;
import com.civitas.ai.core.SchemaVersion;
import com.civitas.ai.core.TargetKey;
import com.civitas.ai.core.TaskRecord;
import com.civitas.ai.core.TaskReservation;
import com.civitas.ai.core.TaskStateMachine;
import com.civitas.ai.core.TaskStatus;
import com.civitas.ai.core.WorkPackage;
import com.civitas.ai.nav.ControlArbiter;
import com.civitas.ai.nav.GridPos;
import com.civitas.ai.nav.NavigationAdapter;
import com.civitas.ai.nav.SpatialReservationManager;
import com.civitas.ai.nav.StandPoint;
import com.civitas.ai.nav.TemporaryAccess;
import com.civitas.ai.need.ActivityStack;
import com.civitas.ai.need.BoxReservationPort;
import com.civitas.ai.need.FoodStockPort;
import com.civitas.ai.need.InterruptCoordinator;
import com.civitas.ai.need.InterruptPorts;
import com.civitas.ai.need.NavigationIntentPort;
import com.civitas.ai.need.NeedEvaluator;
import com.civitas.ai.need.NeedKind;
import com.civitas.ai.need.PlayerParticipation;
import com.civitas.ai.need.RestoreCheck;
import com.civitas.ai.settle.BackpackPort;
import com.civitas.ai.settle.ContainerPort;
import com.civitas.ai.settle.PersistStore;
import com.civitas.ai.settle.PortRef;
import com.civitas.ai.settle.Recipe;
import com.civitas.ai.settle.SettlementIntent;
import com.civitas.ai.settle.TransactionResult;
import com.civitas.ai.settle.WorldTransactionService;
import com.civitas.ai.supply.ControlRouter;
import com.civitas.ai.supply.InMemorySupplyEnvironment;
import com.civitas.ai.supply.InMemoryWorldResourcePort;
import com.civitas.ai.supply.OwnershipDeniedException;
import com.civitas.ai.supply.SupplyPipeline;
import com.civitas.ai.supply.SupplyRunResult;
import com.civitas.ai.supply.SupplyTask;
import com.civitas.ai.supply.SupplyTaskType;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Pure-JDK long-running stress simulation for Civitas.
 *
 * <p>It exercises the real in-memory core, supply, settlement, navigation,
 * construction and need prototypes. It intentionally never references
 * Minecraft/NeoForge classes, never starts a client, never drives a real world
 * and never switches the default control mode away from LEGACY.</p>
 */
public final class StressSimulation {
    public static final String TOWN = "stress-town";
    public static final String DIM = "minecraft:overworld";
    public static final String PHASE = "STRESS_PHASE";

    public static final String STONE = "minecraft:stone";
    public static final String LOG = "minecraft:oak_log";
    public static final String PLANKS = "minecraft:oak_planks";
    public static final String SCAFFOLD = "minecraft:scaffolding";
    public static final String DIRT = "minecraft:dirt";
    public static final String BREAD = "minecraft:bread";

    public static final String RECIPE = "stress:planks";
    public static final long LEASE_TICKS = 400L;
    public static final long SUSPENSION_TICKS = 12L;
    public static final int BACKPACK_CAPACITY = 512;
    public static final int MAIN_LEDGER_CAPACITY = 256;
    public static final int BUILD_LEDGER_CAPACITY = 4096;
    public static final int SNAPSHOT_SAMPLES = 8;

    private final StressConfig config;
    private final FakeClock clock = new FakeClock(0L);
    private final Random random;
    private int checks;

    private ControlRouter router;
    private WorldTransactionService mainWorld;
    private WorldTransactionService buildWorldService;
    private ContainerPort yard;
    private ContainerPort site;
    private BackpackPort buildStock;
    private InMemoryBuildWorld buildWorld;
    private SupplyPipeline supply;
    private ConstructionPipeline buildPipeline;
    private InMemoryWorldResourcePort resources;
    private InMemorySupplyEnvironment environment;
    private ItemInventory foodInventory;
    private FoodStockPort foodStock;
    private final List<BackpackPort> backpacks = new ArrayList<>();
    private final List<Citizen> citizens = new ArrayList<>();

    private ClaimTable loopClaims;
    private TaskStateMachine loopStates;
    private SpatialReservationManager spatial;
    private BoxReservationPort.InMemoryBoxReservations boxes;
    private NavigationIntentPort.InMemoryNavigationIntents navIntents;
    private final List<ActivityStack> activityStacks = new ArrayList<>();
    private final List<InterruptCoordinator> coordinators = new ArrayList<>();
    private PlayerParticipation participation;
    private TargetKeyLockTable playerTargetLocks;

    private final PersistStore mainPersist = new PersistStore();
    private final PersistStore buildPersist = new PersistStore();
    private InventoryBook mainBook;
    private InventoryBook buildBook;
    private boolean mainBookSeeded;

    private final Map<String, String> activeTaskOwner = new LinkedHashMap<>();
    private final Map<String, String> activeTargetOwner = new LinkedHashMap<>();
    private final Set<String> activeCitizens = new LinkedHashSet<>();
    private final Set<String> createdAccessIds = new LinkedHashSet<>();
    private final List<Long> taskWaits = new ArrayList<>();
    private final List<Integer> snapshotSizes = new ArrayList<>();
    private final Map<String, Integer> workload = new TreeMap<>();
    private final List<String> invariants = new ArrayList<>();

    private long[] tickNanos;
    private long heapPeak;
    private int navigationRequests;
    private int mainLedgerMaximum;
    private int buildLedgerMaximum;
    private int foodConsumed;
    private int foodInitial;

    private int targetSequence;
    private int wavesCreated;
    private long nextWaveTick;
    private long waveInterval;
    private Wave pendingWave;
    private int activePackageCount;

    private long loopStartTick;
    private long loopEndTick;

    private StressSimulation(StressConfig config) {
        this.config = Objects.requireNonNull(config, "config");
        this.random = new Random(config.seed());
    }

    public static StressTierResult run(StressConfig config) {
        return new StressSimulation(config).execute();
    }

    private StressTierResult execute() {
        setupFixture();
        defaultLegacyGate();
        supplyScenario();
        constructionScenario();
        accessSharingScenario();
        playerSupplyScenario();
        setupLoopRuntime();

        long heapBefore = heapAfterGc();
        runMainLoop();
        drainAndCleanup();
        runFaultProbes();
        long heapAfter = heapAfterGc();

        verifyFinalState();

        tickNanos = tickNanos == null ? new long[0] : tickNanos;
        double averageMicros = 0.0D;
        double p95Micros = 0.0D;
        double maxMicros = 0.0D;
        double totalMillis = 0.0D;
        if (tickNanos.length > 0) {
            long total = 0L;
            long[] sorted = tickNanos.clone();
            for (long value : tickNanos) {
                total += value;
            }
            Arrays.sort(sorted);
            int p95Index = Math.max(0, (int) Math.ceil(sorted.length * 0.95D) - 1);
            averageMicros = total / 1000.0D / tickNanos.length;
            p95Micros = sorted[p95Index] / 1000.0D;
            maxMicros = sorted[sorted.length - 1] / 1000.0D;
            totalMillis = total / 1_000_000.0D;
        }
        double averageWait = taskWaits.stream().mapToLong(Long::longValue).average().orElse(0.0D);
        long maxWait = taskWaits.stream().mapToLong(Long::longValue).max().orElse(0L);
        int pathComputations = 0;
        for (Citizen citizen : citizens) {
            pathComputations += citizen.adapter.pathComputeCount();
        }
        Map<String, Integer> totals = materialTotals(mainInventories());
        return new StressTierResult(config.npcCount(), config.ticks(), config.seed(),
                averageMicros, p95Micros, maxMicros, totalMillis,
                navigationRequests, pathComputations, averageWait, maxWait, taskWaits.size(),
                heapBefore, heapAfter, Math.max(heapBefore, heapPeak),
                snapshotSizes, mainLedgerMaximum, MAIN_LEDGER_CAPACITY,
                buildLedgerMaximum, BUILD_LEDGER_CAPACITY,
                workload, totals, invariants, checks);
    }

    // ------------------------------------------------------------------
    // Fixture
    // ------------------------------------------------------------------

    private void setupFixture() {
        router = new ControlRouter();
        checkEquals(ControlMode.LEGACY, router.defaultMode(),
                "production-style control router default must be LEGACY");

        mainWorld = new WorldTransactionService(clock, MAIN_LEDGER_CAPACITY);
        yard = new ContainerPort("yard", Map.of(STONE, 2_000_000, LOG, 1_000_000,
                PLANKS, 500_000));
        site = new ContainerPort("site", Map.of(PLANKS, 100_000));
        mainWorld.registerContainer(yard);
        mainWorld.registerContainer(site);

        for (int index = 0; index < config.npcCount(); index++) {
            BackpackPort backpack = new BackpackPort("npc-" + index, BACKPACK_CAPACITY,
                    Map.of(STONE, 64, LOG, 64, PLANKS, 8));
            backpacks.add(backpack);
            mainWorld.registerBackpack(backpack);
        }

        foodInventory = new ItemInventory("stress-food");
        // Explicit genesis food stock for the need fixture; the stress run never
        // creates a meal, and the final assertion checks initial - consumed.
        foodInitial = Math.max(512,
                config.npcCount() * config.ticks() / 20 + config.npcCount() * 8);
        foodInventory.add(BREAD, foodInitial);
        foodStock = new FoodStockPort.InventoryFoodStock(foodInventory, BREAD, 1);

        resources = new InMemoryWorldResourcePort();
        resources.addNode("stress-stone-node", STONE, 1_000_000);
        resources.addNode("stress-log-node", LOG, 1_000_000);
        environment = new InMemorySupplyEnvironment()
                .addStation("workbench")
                .addStation("furnace")
                .addTool("pickaxe");

        Recipe planks = Recipe.of(RECIPE, Map.of(LOG, 1), Map.of(PLANKS, 4));
        supply = new SupplyPipeline(clock, router, mainWorld, resources, environment);
        supply.registerRecipe(planks);

        buildWorldService = new WorldTransactionService(clock, BUILD_LEDGER_CAPACITY);
        buildStock = new BackpackPort("build-stock", 2_000_000,
                Map.of(STONE, 100_000, SCAFFOLD, 20_000, DIRT, 20_000));
        buildWorldService.registerBackpack(buildStock);
        buildWorld = new InMemoryBuildWorld();
        buildPipeline = new ConstructionPipeline(clock, router, buildWorldService,
                new ConstructionSettlementPort(buildWorldService,
                        PortRef.backpack("build-stock")), buildWorld);
        buildBook = new InventoryBook();
        buildBook.seed(buildInventories());

        mainBook = new InventoryBook();
    }

    private void defaultLegacyGate() {
        SupplyTask legacySupply = new SupplyTask("legacy-supply-probe", TOWN,
                SupplyTaskType.HAUL_ITEM, STONE, 1, clock.now())
                .source(PortRef.container("yard"))
                .destination(PortRef.backpack("npc-0"));
        supply.publish(legacySupply);
        OwnershipDeniedException supplyDenied = expect(OwnershipDeniedException.class,
                () -> supply.claim(legacySupply.taskId(), "npc-0"),
                "LEGACY must refuse the NEW supply claim");
        checkEquals(ControlMode.LEGACY, supplyDenied.current(),
                "supply refusal reports LEGACY");
        check(supply.claims().snapshot().isEmpty(),
                "LEGACY supply refusal leaves no production lease");
        check(router.owners().holders().isEmpty(),
                "LEGACY supply refusal leaves no owner record");
        check(mainWorld.activeLeases().isEmpty(),
                "LEGACY supply refusal leaves no settlement lease");
        check(mainWorld.ledgerEntries().isEmpty(),
                "LEGACY supply refusal writes no ledger line");

        ConstructionJob legacyJob = groundJob("legacy-build-probe",
                "legacy-build-probe-building", 1, 900);
        List<WorkPackage> legacyPackages = buildPipeline.publish(legacyJob);
        checkEquals(1, legacyPackages.size(), "LEGACY build probe has one package");
        OwnershipDeniedException buildDenied = expect(OwnershipDeniedException.class,
                () -> buildPipeline.claim(legacyPackages.get(0).packageId(), "npc-0"),
                "LEGACY must refuse the NEW construction claim");
        checkEquals(ControlMode.LEGACY, buildDenied.current(),
                "construction refusal reports LEGACY");
        check(buildPipeline.claims().snapshot().isEmpty(),
                "LEGACY construction refusal leaves no lease");
        check(buildPipeline.targetLocks().lockedCount() == 0,
                "LEGACY construction refusal leaves no target lock");
        check(buildWorldService.activeLeases().isEmpty(),
                "LEGACY construction refusal leaves no settlement lease");
        check(buildWorldService.ledgerEntries().isEmpty(),
                "LEGACY construction refusal writes no ledger line");
        checkEquals(100_000, buildStock.quantity(STONE),
                "LEGACY construction refusal leaves build stock untouched");

        router.setTownMode(TOWN, ControlMode.NEW, "stress-test", clock.now(),
                "explicit in-memory NEW for one tier; default remains LEGACY");
        checkEquals(ControlMode.LEGACY, router.defaultMode(),
                "explicit town switch must not change the global default LEGACY");
        checkEquals(ControlMode.NEW, router.effectiveMode(TOWN, null, null),
                "only this in-memory town is under NEW");
        check(supply.cancelTask(legacySupply.taskId(), "legacy probe cleanup"),
                "legacy supply probe can be cancelled after the gate check");
        legacyJob.cancel("legacy probe cleanup");
        workload.merge("legacy.newRefused", 2, Integer::sum);
        invariants.add("default LEGACY refused both NEW probe claims");
    }

    private void supplyScenario() {
        SupplyTask haul = new SupplyTask("scenario-haul", TOWN, SupplyTaskType.HAUL_ITEM,
                STONE, 8, clock.now())
                .source(PortRef.container("yard"))
                .destination(PortRef.backpack("npc-0"));
        runSupply("scenario.haul", haul);

        SupplyTask fetch = new SupplyTask("scenario-fetch", TOWN,
                SupplyTaskType.FETCH_MATERIAL, PLANKS, 8, clock.now())
                .source(PortRef.container("site"))
                .destination(PortRef.backpack("npc-0"));
        runSupply("scenario.fetch", fetch);

        SupplyTask craft = new SupplyTask("scenario-craft", TOWN,
                SupplyTaskType.CRAFT_ITEM, PLANKS, 4, clock.now())
                .recipe(RECIPE)
                .station("workbench")
                .tool("pickaxe")
                .source(PortRef.backpack("npc-0"))
                .destination(PortRef.backpack("npc-0"));
        runSupply("scenario.craft", craft);

        SupplyTask deposit = new SupplyTask("scenario-deposit", TOWN,
                SupplyTaskType.DEPOSIT_ITEM, PLANKS, 4, clock.now())
                .source(PortRef.backpack("npc-0"))
                .destination(PortRef.container("site"));
        runSupply("scenario.deposit", deposit);

        SupplyTask gather = new SupplyTask("scenario-gather", TOWN,
                SupplyTaskType.GATHER_RESOURCE, STONE, 4, clock.now())
                .destination(PortRef.backpack("npc-0"))
                .resourceNode("stress-stone-node");
        runSupply("scenario.gather", gather);
        checkEquals(0, resources.pendingCount(),
                "gather scenario confirms every world-resource ticket");
        check(supply.claims().snapshot().isEmpty(),
                "supply scenario leaves no production lease");
        check(router.owners().holders().isEmpty(),
                "supply scenario leaves no owner record");
        check(mainWorld.activeLeases().isEmpty(),
                "supply scenario leaves no settlement lease");
        invariants.add("supply matrix: HAUL/FETCH/CRAFT/DEPOSIT/GATHER all committed");
    }

    private void runSupply(String label, SupplyTask task) {
        supply.publish(task);
        ClaimToken token = supply.claim(task.taskId(), "npc-0");
        checkEquals(ControlMode.NEW, token.ownerSystem(),
                label + " carries explicit NEW ownership");
        SupplyRunResult result = supply.execute(task.taskId(), token);
        check(result.successful(), label + " succeeded, status=" + result.status()
                + ", detail=" + result.execution().detail());
        check(supply.claims().claimOf(task.taskId()) == null,
                label + " released its production lease");
        check(mainWorld.activeLeases().isEmpty(),
                label + " released its settlement lease");
        workload.merge(label, 1, Integer::sum);
    }

    private void constructionScenario() {
        ConstructionJob ground = groundJob("scenario-ground",
                "scenario-ground-building", 4, 2000);
        runConstructionJob(ground, "npc-0", null, false);

        ConstructionJob high = highJob("scenario-high", "scenario-high-building", 2020);
        BuildStepOptions highOptions = highOptions(2020, 62);
        BuildStepResult highResult = runConstructionJob(high, "npc-1", highOptions, true);
        check(highResult.accessId() != null,
                "high construction scenario used a temporary access corridor");
        createdAccessIds.add(highResult.accessId());
        checkAccessRemoved(highResult.accessId(), "high construction scenario");
        check(buildPipeline.claims().snapshot().isEmpty(),
                "construction scenario leaves no production lease");
        check(buildPipeline.targetLocks().lockedCount() == 0,
                "construction scenario leaves no target lock");
        check(buildPipeline.reservations().totalHeld() == 0,
                "construction scenario leaves no spatial lock");
        check(buildWorldService.activeLeases().isEmpty(),
                "construction scenario leaves no settlement lease");
        check(router.owners().holders().isEmpty(),
                "construction scenario leaves no owner record");
        invariants.add("construction scenario: work packages verified, access dismantled");
    }

    private BuildStepResult runConstructionJob(ConstructionJob job, String citizenId,
                                               BuildStepOptions options, boolean high) {
        List<WorkPackage> packages = buildPipeline.publish(job);
        checkEquals(1, packages.size(),
                "one-package construction job " + job.jobId() + " was cut as one package");
        WorkPackage workPackage = packages.get(0);
        ClaimToken token = buildPipeline.claim(workPackage.packageId(), citizenId);
        checkEquals(ControlMode.NEW, token.ownerSystem(),
                "construction claim " + job.jobId() + " carries NEW ownership");
        BuildStepOptions effective = options == null
                ? BuildStepOptions.defaults(workPackage.operations().get(0).targetKey(), 62)
                : options;
        BuildStepResult result = buildPipeline.runPackage(workPackage.packageId(),
                citizenId, effective);
        checkEquals(BuildStepResult.Outcome.JOB_COMPLETE, result.outcome(),
                "construction job " + job.jobId() + " completed, reason=" + result.reason());
        check(job.isComplete(buildWorld),
                "construction job " + job.jobId() + " is verified complete");
        check(buildPipeline.claims().claimOf(workPackage.packageId()) == null,
                "construction package " + workPackage.packageId() + " released its lease");
        workload.merge("construction.scenarioJobs", 1, Integer::sum);
        workload.merge("construction.scenarioCells", workPackage.operations().size(),
                Integer::sum);
        if (high) {
            workload.merge("construction.highCellJobs", 1, Integer::sum);
        }
        return result;
    }

    private void accessSharingScenario() {
        String accessId = "shared-access";
        List<TemporaryAccess.Cell> cells = List.of(
                new TemporaryAccess.Cell(new GridPos(4000, 64, 0), SCAFFOLD),
                new TemporaryAccess.Cell(new GridPos(4000, 65, 0), SCAFFOLD),
                new TemporaryAccess.Cell(new GridPos(4000, 66, 0), SCAFFOLD));
        TemporaryAccess access = TemporaryAccess.plan(accessId, "shared-building", DIM,
                TemporaryAccess.Material.SCAFFOLD, 1L, clock.now(), cells);
        for (TemporaryAccess.Cell cell : access.cells()) {
            check(buildWorld.placeTemporaryCell(accessId,
                            new TargetKey(DIM, cell.pos().x(), cell.pos().y(), cell.pos().z()),
                            cell.itemId()),
                    "shared access cell was placed in the memory world");
        }
        access.startBuilding();
        access.markAvailable();
        buildPipeline.accessManager().registerAvailable(access);
        createdAccessIds.add(accessId);

        TargetKey playerBlock = new TargetKey(DIM, 4001, 64, 0);
        TargetKey blueprintBlock = new TargetKey(DIM, 4002, 64, 0);
        buildWorld.setPlayerBlock(playerBlock, STONE);
        buildWorld.setBlueprintBlock(blueprintBlock, "minecraft:oak_stairs");

        checkEquals(1, buildPipeline.accessManager().acquire(accessId, "share-task-a"),
                "first sharing task references the corridor");
        checkEquals(2, buildPipeline.accessManager().acquire(accessId, "share-task-b"),
                "second sharing task references the same corridor");
        buildPipeline.accessManager().beginDrain(accessId);
        expect(TemporaryAccess.StateException.class,
                () -> buildPipeline.accessManager().acquire(accessId, "share-task-c"),
                "DRAINING corridor refuses a new entrant");
        checkEquals(1, buildPipeline.accessManager().release(accessId, "share-task-a"),
                "one shared reference remains");
        check(!access.canClear(), "corridor cannot clear while a reference remains");
        checkEquals(0, buildPipeline.accessManager().release(accessId, "share-task-b"),
                "last shared reference released");
        checkEquals(TemporaryAccess.State.DISMANTLING, access.state(),
                "last release issues CLEAR only at zero references");
        check(!buildWorld.removeTemporaryCell(accessId, playerBlock),
                "player block is never removed as temporary access");
        check(!buildWorld.removeTemporaryCell(accessId, blueprintBlock),
                "blueprint block is never removed as temporary access");
        SiteAccessManager.DismantleReport report =
                buildPipeline.accessManager().dismantleAll(accessId);
        check(report.complete(), "shared corridor dismantled completely");
        checkEquals(List.of(66, 65, 64),
                report.removed().stream().map(GridPos::y).toList(),
                "shared corridor was removed top-down");
        checkEquals(STONE, buildWorld.blockAt(playerBlock), "player block survives teardown");
        checkEquals("minecraft:oak_stairs", buildWorld.blockAt(blueprintBlock),
                "blueprint stair survives teardown");
        checkEquals(TemporaryAccess.State.REMOVED, access.state(),
                "shared corridor ends REMOVED");
        workload.merge("access.sharedReferences", 2, Integer::sum);
        workload.merge("access.cellsDismantled", report.removed().size(), Integer::sum);
        invariants.add("temporary access shared by references and dismantled top-down");
    }

    private void playerSupplyScenario() {
        ClaimTable claims = new ClaimTable(clock);
        TaskStateMachine states = new TaskStateMachine(claims, clock);
        TargetKeyLockTable locks = new TargetKeyLockTable();
        PlayerParticipation player = new PlayerParticipation(clock, claims, states, router,
                locks);
        TaskRecord task = new TaskRecord("player-supply-task", TOWN, "BUILD_WORK_PACKAGE",
                clock.now());
        task.setTarget(new TargetKey(DIM, 5000, 64, 0));
        task.setItem(STONE, 4);
        states.transition(task, TaskStatus.BLOCKED, "scenario missing stone");
        ItemInventory siteInventory = new ItemInventory("player-supply-site");

        PlayerParticipation.DepositResult first = player.depositMaterial(task, siteInventory,
                "alice", "player-supply-1", STONE, 2);
        check(first.deposited() && !first.unblocked(),
                "first real player deposit is accepted but does not cover the task");
        PlayerParticipation.DepositResult second = player.depositMaterial(task, siteInventory,
                "alice", "player-supply-2", STONE, 2);
        check(second.deposited() && second.unblocked(),
                "second real player deposit clears the material block");
        checkEquals(TaskStatus.OPEN, task.status(), "player-supplied task reopens");
        checkEquals(4, siteInventory.quantity(STONE),
                "player supply created exactly the deposited real stock");
        PlayerParticipation.DepositResult replay = player.depositMaterial(task, siteInventory,
                "alice", "player-supply-2", STONE, 2);
        check(!replay.deposited(), "duplicate player supply operation is idempotent");
        checkEquals(4, siteInventory.quantity(STONE),
                "duplicate player supply did not fabricate material");
        checkEquals(0, locks.lockedCount(), "player supply fixture leaves no target lock");
        check(player.activeClaims().isEmpty(), "player supply fixture leaves no active claim");
        states.cancel(task, "player supply scenario cleanup");
        workload.merge("player.realDeposits", 2, Integer::sum);
        invariants.add("player real-stock supply unblocked a task without fabrication");
    }

    // ------------------------------------------------------------------
    // Loop runtime
    // ------------------------------------------------------------------

    private void setupLoopRuntime() {
        loopClaims = new ClaimTable(clock);
        loopStates = new TaskStateMachine(loopClaims, clock);
        spatial = new SpatialReservationManager();
        boxes = new BoxReservationPort.InMemoryBoxReservations();
        navIntents = new NavigationIntentPort.InMemoryNavigationIntents();
        playerTargetLocks = new TargetKeyLockTable();
        participation = new PlayerParticipation(clock, loopClaims, loopStates, router,
                playerTargetLocks);

        NeedEvaluator evaluator = new NeedEvaluator();
        for (int index = 0; index < config.npcCount(); index++) {
            ActivityStack stack = new ActivityStack(3, SUSPENSION_TICKS);
            InterruptCoordinator coordinator = new InterruptCoordinator(clock, loopClaims,
                    loopStates, router, stack, evaluator,
                    new InterruptPorts(foodStock, boxes, navIntents, spatial));
            activityStacks.add(stack);
            coordinators.add(coordinator);
        }

        for (int index = 0; index < config.npcCount(); index++) {
            String citizenId = "npc-" + index;
            ControlArbiter control = new ControlArbiter();
            NavigationAdapter adapter = new NavigationAdapter(citizenId,
                    this::tokenCurrent, control, clock::now);
            Citizen citizen = new Citizen(index, citizenId, backpacks.get(index), control,
                    adapter, coordinators.get(index));
            citizens.add(citizen);
        }

        waveInterval = Math.max(80L, config.ticks() / 12L);
        loopStartTick = clock.now();
        loopEndTick = loopStartTick + config.ticks();
        nextWaveTick = loopStartTick + Math.min(30L, Math.max(10L, waveInterval / 4L));
        tickNanos = new long[config.ticks()];
        mainBook.seed(mainInventories());
        mainBookSeeded = true;
        heapPeak = usedHeap();
    }

    private boolean tokenCurrent(ClaimToken token) {
        return loopClaims.validate(token).valid() || buildPipeline.claims().validate(token).valid();
    }

    private void runMainLoop() {
        int sampleCount = Math.min(SNAPSHOT_SAMPLES, Math.max(4, config.ticks() / 20));
        int firstOffset = config.ticks() * 35 / 100;
        long span = Math.max(1L, config.ticks() - firstOffset);
        int[] sampleTicks = new int[sampleCount];
        for (int index = 0; index < sampleCount; index++) {
            long offset = firstOffset + span * index / Math.max(1, sampleCount - 1);
            sampleTicks[index] = (int) Math.min(config.ticks() - 1L, offset);
        }
        int sampleCursor = 0;

        for (int tickIndex = 0; tickIndex < config.ticks(); tickIndex++) {
            long started = System.nanoTime();
            long now = loopStartTick + tickIndex;
            clock.advanceTo(now);

            resolveSuspensions(now);
            maybeCreateWave(now);
            dispatch(now, tickIndex);
            processCitizens(now);

            tickNanos[tickIndex] = System.nanoTime() - started;
            // Instrumentation is deliberately outside the per-tick measurement:
            // it is a test harness cost, not part of the simulated tick work.
            if ((tickIndex & 31) == 0) {
                heapPeak = Math.max(heapPeak, usedHeap());
            }
            if (sampleCursor < sampleTicks.length && tickIndex == sampleTicks[sampleCursor]) {
                samplePersistence(tickIndex);
                sampleCursor++;
            }
        }
        clock.advanceTo(loopEndTick);
        workload.merge("loop.ticks", config.ticks(), Integer::sum);
    }

    private void maybeCreateWave(long now) {
        if (pendingWave != null || activePackageCount > 0 || now < nextWaveTick) {
            return;
        }
        int waveIndex = wavesCreated++;
        boolean high = waveIndex % 3 == 2;
        ConstructionJob job;
        if (high) {
            job = highJob("stress-wave-job-" + waveIndex,
                    "stress-wave-building-" + waveIndex, 6000 + waveIndex * 40);
        } else {
            job = groundJob("stress-wave-job-" + waveIndex,
                    "stress-wave-building-" + waveIndex, 4, 6000 + waveIndex * 40);
        }
        List<WorkPackage> packages = buildPipeline.publish(job);
        checkEquals(1, packages.size(), "wave job " + job.jobId() + " has one work package");
        pendingWave = new Wave(job, packages.get(0), high, now);
        nextWaveTick = now + waveInterval;
        workload.merge("construction.wavesPublished", 1, Integer::sum);
    }

    private void dispatch(long now, int tickIndex) {
        int start = config.npcCount() == 0 ? 0 : (int) (tickIndex % config.npcCount());
        if (pendingWave != null) {
            for (int offset = 0; offset < config.npcCount(); offset++) {
                Citizen citizen = citizens.get((start + offset) % config.npcCount());
                if (!citizen.active && citizen.pending == null
                        && now >= citizen.nextRequestTick) {
                    assignWave(citizen, now);
                    dispatchPackage(citizen, now);
                    pendingWave = null;
                    break;
                }
            }
        }

        int budget = Math.max(1, config.npcCount() / 20);
        int dispatched = 0;
        for (int offset = 0; offset < config.npcCount(); offset++) {
            Citizen citizen = citizens.get((start + offset) % config.npcCount());
            if (!citizen.active && citizen.pending == null && now >= citizen.nextRequestTick) {
                createCorePending(citizen, now);
            }
            if (!citizen.active && citizen.pending != null
                    && citizen.pending.packageWave == null && dispatched < budget) {
                dispatchCore(citizen, now);
                dispatched++;
            }
        }
    }

    private void createCorePending(Citizen citizen, long now) {
        CoreKind kind = chooseKind(citizen);
        int slot = citizen.nextSlot;
        String taskId = "loop-" + citizen.index + "-" + slot;
        TaskRecord task = new TaskRecord(taskId, TOWN, "STRESS_" + kind.name(), now);
        task.setTarget(new TargetKey(DIM, 10_000 + (++targetSequence), 64, 0));
        task.setPriority(1);
        citizen.pending = new Pending(task, kind, now, null);
        workload.merge("loop.pendingCreated", 1, Integer::sum);
    }

    private void assignWave(Citizen citizen, long now) {
        if (!citizen.active && citizen.pending == null) {
            citizen.pending = new Pending(null, null, now, pendingWave);
        }
    }

    private void dispatchCore(Citizen citizen, long now) {
        Pending pending = citizen.pending;
        check(pending != null && pending.task != null, "core dispatch needs a pending task");
        TaskRecord task = pending.task;
        String taskId = task.taskId();
        check(!activeTaskOwner.containsKey(taskId),
                "task " + taskId + " is not already owned by another executor");
        check(activeCitizens.add(citizen.id), "citizen " + citizen.id + " is not double-booked");
        activeTaskOwner.put(taskId, citizen.id);
        String targetDisplay = task.targetKey().display();
        check(activeTargetOwner.put(targetDisplay, taskId) == null,
                "target " + targetDisplay + " is not double-owned");

        ClaimToken token;
        try {
            task.setOwnerSystem(ControlMode.NEW);
            token = loopStates.claim(task, citizen.id, LEASE_TICKS);
            task.setReserved(List.of(new TaskReservation("stress-site", pending.kind.itemId(),
                    1, "site-box")));
            loopClaims.syncRevision(taskId, task.taskRevision());
            loopStates.transition(task, TaskStatus.RUNNING, "stress run " + pending.kind);
            token = loopClaims.claimOf(taskId);
            check(token != null, "dispatch established a current execution token");
            mainWorld.registerLease(token);
            router.owners().acquireForTask(taskId, citizen.id, task.targetKey(),
                    ControlMode.NEW, now, "stress loop claim");
            boxes.reserve(taskId, "stress-site", pending.kind.itemId(), 1);
            check(spatial.tryAcquire(List.of(new SpatialReservationManager.Key(
                            task.targetKey(), SpatialReservationManager.Kind.WORKSTATION)),
                    taskId, now, 60L),
                    "spatial workstation lock acquired for " + taskId);
            navIntents.begin(taskId);
        } catch (RuntimeException failure) {
            activeTaskOwner.remove(taskId);
            activeTargetOwner.remove(targetDisplay);
            activeCitizens.remove(citizen.id);
            throw new AssertionError("core dispatch failed for " + taskId + ": "
                    + failure.getMessage(), failure);
        }

        citizen.active = true;
        citizen.core = true;
        citizen.task = task;
        citizen.token = token;
        citizen.kind = pending.kind;
        citizen.packageWave = null;
        citizen.cycle = citizen.completed + citizen.timeouts + citizen.playerTakeovers;
        citizen.travelUntil = now + 3 + random.nextInt(4);
        citizen.interruptHandled = false;
        citizen.playerHandled = false;
        citizen.unloadHandled = false;
        citizen.unloadActive = false;
        citizen.suspending = false;
        citizen.interruptPlanned = shouldInterrupt(citizen.cycle, citizen.index);
        citizen.interruptTimeout = ((citizen.cycle + citizen.index) % 3) == 0;
        citizen.playerPlanned = citizen.index % 11 == 0 && citizen.cycle % 4 == 2;
        citizen.unloadPlanned = citizen.index % 13 == 0 && citizen.cycle % 5 == 3;

        taskWaits.add(Math.max(0L, now - pending.sinceTick));
        citizen.pending = null;
        workload.merge("loop." + pending.kind.name().toLowerCase(java.util.Locale.ROOT),
                1, Integer::sum);
        requestNavigation(citizen, task.targetKey(), citizen.travelUntil);
    }

    private void dispatchPackage(Citizen citizen, long now) {
        Pending pending = citizen.pending;
        Wave wave = pending.packageWave;
        check(wave != null, "package dispatch needs a wave");
        check(activeTaskOwner.put(wave.workPackage.packageId(), citizen.id) == null,
                "package " + wave.workPackage.packageId() + " is not double-owned");
        check(activeCitizens.add(citizen.id), "package citizen is not double-booked");
        for (TargetKey target : wave.workPackage.targetKeys()) {
            check(activeTargetOwner.put(target.display(), wave.workPackage.packageId()) == null,
                    "package target " + target.display() + " is not double-owned");
        }
        ClaimToken token = buildPipeline.claim(wave.workPackage.packageId(), citizen.id);
        check(token != null, "package claim produced a token");
        activePackageCount++;
        citizen.active = true;
        citizen.core = false;
        citizen.task = null;
        citizen.token = token;
        citizen.kind = null;
        citizen.packageWave = wave;
        citizen.travelUntil = now + 3;
        citizen.pending = null;
        taskWaits.add(Math.max(0L, now - wave.publishedTick));
        workload.merge("loop.packageTasks", 1, Integer::sum);
        requestNavigation(citizen, wave.workPackage.operations().get(0).targetKey(),
                citizen.travelUntil);
    }

    private void requestNavigation(Citizen citizen, TargetKey target, long travelUntil) {
        int standY = target.y() > 64 ? target.y() + 1 : 64;
        StandPoint stand = new StandPoint(DIM, new GridPos(target.x() + 1, standY,
                target.z()));
        long sequence = ++citizen.navSequence;
        NavigationAdapter.Request request = new NavigationAdapter.Request(
                citizen.token, stand, NavigationAdapter.Speed.WALK,
                NavigationAdapter.ArrivalCondition.standard(), null, sequence,
                Math.max(10L, travelUntil - clock.now() + 20L), clock.now(),
                NavigationAdapter.MoveKind.PATH);
        NavigationAdapter.Result result = citizen.adapter.requestPath(request);
        check(result.outcome() == NavigationAdapter.Outcome.ACCEPTED
                        || result.outcome() == NavigationAdapter.Outcome.EXISTING_PATH,
                "navigation request accepted for " + citizen.id + ", was " + result.outcome());
        navigationRequests++;
    }

    private CoreKind chooseKind(Citizen citizen) {
        BackpackPort backpack = citizen.backpack;
        int cycle = citizen.completed + citizen.timeouts + citizen.playerTakeovers;
        if (backpack.used() > 360) {
            if (backpack.quantity(PLANKS) >= 8) {
                return CoreKind.DEPOSIT_PLANKS;
            }
            if (backpack.quantity(STONE) >= 8) {
                return CoreKind.DEPOSIT_STONE;
            }
            if (backpack.quantity(LOG) >= 8) {
                return CoreKind.DEPOSIT_LOG;
            }
        }
        if (backpack.quantity(PLANKS) >= 24) {
            return CoreKind.DEPOSIT_PLANKS;
        }
        if (backpack.quantity(LOG) >= 2 && backpack.quantity(PLANKS) < 40
                && cycle % 4 == 1) {
            return CoreKind.CRAFT_PLANKS;
        }
        if (backpack.quantity(STONE) >= 40 && cycle % 4 == 2) {
            return CoreKind.DEPOSIT_STONE;
        }
        if (backpack.quantity(LOG) < 24 && yard.quantity(LOG) > 0) {
            return CoreKind.HAUL_LOG;
        }
        if (backpack.quantity(STONE) < 48 && yard.quantity(STONE) > 0) {
            return CoreKind.HAUL_STONE;
        }
        if (backpack.quantity(PLANKS) < 16 && site.quantity(PLANKS) >= 8) {
            return CoreKind.FETCH_PLANKS;
        }
        return cycle % 2 == 0 ? CoreKind.HAUL_LOG : CoreKind.HAUL_STONE;
    }

    private void processCitizens(long now) {
        for (Citizen citizen : citizens) {
            if (!citizen.active) {
                continue;
            }
            if (citizen.core) {
                processCore(citizen, now);
            } else {
                processPackage(citizen, now);
            }
        }
    }

    private void processCore(Citizen citizen, long now) {
        if (citizen.suspending) {
            return;
        }
        if (citizen.unloadActive) {
            if (now < citizen.reloadTick) {
                citizen.adapter.tick();
                return;
            }
            mainWorld.reloadCitizen(citizen.id);
            check(mainWorld.citizenLoaded(citizen.id),
                    "citizen " + citizen.id + " reloaded after unloading");
            citizen.unloadActive = false;
            workload.merge("loop.reloads", 1, Integer::sum);
        }
        citizen.adapter.tick();
        if (now < citizen.travelUntil) {
            return;
        }
        if (citizen.interruptPlanned && !citizen.interruptHandled) {
            citizen.interruptHandled = true;
            if (tryNeedInterrupt(citizen, now)) {
                return;
            }
        }
        if (citizen.playerPlanned && !citizen.playerHandled) {
            citizen.playerHandled = true;
            if (tryPlayerTakeover(citizen)) {
                return;
            }
        }
        if (citizen.unloadPlanned && !citizen.unloadHandled) {
            citizen.unloadHandled = true;
            citizen.unloadActive = true;
            citizen.reloadTick = now + 3;
            mainWorld.unloadCitizen(citizen.token);
            check(!mainWorld.citizenLoaded(citizen.id),
                    "citizen " + citizen.id + " is unloaded inside the grace window");
            workload.merge("loop.unloads", 1, Integer::sum);
            return;
        }
        executeCoreWork(citizen, now);
    }

    private void processPackage(Citizen citizen, long now) {
        citizen.adapter.tick();
        if (now < citizen.travelUntil) {
            return;
        }
        Wave wave = citizen.packageWave;
        BuildStepOptions options = wave.high
                ? highOptions(wave.workPackage.operations().get(0).targetKey().x(), 62)
                : BuildStepOptions.defaults(
                        wave.workPackage.operations().get(0).targetKey(), 62);
        BuildStepResult result = buildPipeline.runPackage(wave.workPackage.packageId(),
                citizen.id, options);
        checkEquals(BuildStepResult.Outcome.JOB_COMPLETE, result.outcome(),
                "wave " + wave.job.jobId() + " completed, reason=" + result.reason());
        check(wave.job.isComplete(buildWorld),
                "wave " + wave.job.jobId() + " verified complete");
        if (wave.high) {
            check(result.accessId() != null,
                    "high wave " + wave.job.jobId() + " used temporary access");
            createdAccessIds.add(result.accessId());
            checkAccessRemoved(result.accessId(), "wave " + wave.job.jobId());
            workload.merge("construction.highWaves", 1, Integer::sum);
        } else {
            workload.merge("construction.groundWaves", 1, Integer::sum);
        }
        workload.merge("construction.waveCells", wave.workPackage.operations().size(),
                Integer::sum);
        finishCivilianTask(citizen, "wave " + wave.job.jobId() + " complete");
        activePackageCount--;
        check(activePackageCount >= 0, "active package counter never goes negative");
        nextWaveTick = now + waveInterval;
    }

    private boolean tryNeedInterrupt(Citizen citizen, long now) {
        InterruptCoordinator.InterruptResult result = citizen.coordinator.interrupt(
                citizen.task, citizen.token, NeedKind.EAT);
        if (!result.started()) {
            check(false, "planned EAT interrupt did not start for " + citizen.id
                    + ": " + result.outcome() + " " + result.reason());
            return false;
        }
        checkEquals(TaskStatus.SUSPENDED, citizen.task.status(),
                "planned EAT interrupt suspends " + citizen.task.taskId());
        checkEquals(0, boxes.activeForTask(citizen.task.taskId()),
                "EAT interrupt released the box reservation");
        checkEquals(0, spatial.heldBy(citizen.task.taskId()),
                "EAT interrupt released the spatial lock");
        check(!navIntents.isActive(citizen.task.taskId()),
                "EAT interrupt stopped the recorded navigation intent");
        if (citizen.adapter.activeRequest() != null) {
            citizen.adapter.stop(citizen.token, citizen.navSequence, "eat interrupt");
        }
        mainWorld.registerLease(citizen.token);
        foodConsumed++;
        citizen.suspending = true;
        citizen.suspendTimeout = citizen.interruptTimeout;
        citizen.suspendDeadline = now + SUSPENSION_TICKS;
        citizen.needUntil = now + 3;
        workload.merge("loop.needInterrupts", 1, Integer::sum);
        return true;
    }

    private boolean tryPlayerTakeover(Citizen citizen) {
        PlayerParticipation.TakeoverResult takeover = participation.takeover(
                citizen.task, "alice");
        if (!takeover.accepted()) {
            check(false, "planned player takeover failed for " + citizen.id
                    + ": " + takeover.reason());
            return false;
        }
        if (citizen.adapter.activeRequest() != null) {
            citizen.adapter.stop(citizen.token, citizen.navSequence, "player takeover");
        }
        navIntents.stop(citizen.task.taskId());
        spatial.releaseAll(citizen.task.taskId());
        boxes.releaseForTask(citizen.task.taskId());
        router.owners().releaseTask(citizen.task.taskId(), "player takeover");
        mainWorld.revokeLease(citizen.task.taskId(), "player takeover");
        PlayerParticipation.ContributionResult first =
                participation.recordContribution(takeover.claim(), citizen.task);
        PlayerParticipation.ContributionResult second =
                participation.recordContribution(takeover.claim(), citizen.task);
        check(first.recorded(), "player contribution recorded exactly once: "
                + first.reason() + " task=" + citizen.task.status()
                + " revision=" + citizen.task.taskRevision()
                + " claimRevision=" + takeover.claim().taskRevisionAtTakeover());
        check(!second.recorded(), "duplicate player contribution is refused: "
                + second.reason());
        check(participation.releaseTakeover(takeover.claim(), citizen.task),
                "player released the target after contribution");
        if (!citizen.task.isTerminal()) {
            loopStates.cancel(citizen.task, "player completed during stress loop");
        }
        finishCivilianTask(citizen, "player takeover");
        citizen.playerTakeovers++;
        workload.merge("loop.playerTakeovers", 1, Integer::sum);
        return true;
    }

    private void resolveSuspensions(long now) {
        for (Citizen citizen : citizens) {
            if (!citizen.active || !citizen.suspending) {
                continue;
            }
            if (citizen.suspendTimeout) {
                if (now >= citizen.suspendDeadline) {
                    List<InterruptCoordinator.HandoverResult> handovers =
                            citizen.coordinator.expireSuspensions();
                    check(!handovers.isEmpty(), "suspended lease expired and handed over");
                    checkEquals(TaskStatus.BLOCKED, citizen.task.status(),
                            "expired suspension ends BLOCKED");
                    check(loopClaims.claimOf(citizen.task.taskId()) == null,
                            "expired suspension releases the production lease");
                    if (citizen.coordinator.stack().containsNeed(NeedKind.EAT)) {
                        check(citizen.coordinator.finishNeed(NeedKind.EAT),
                                "expired EAT need leaves the activity stack");
                    }
                    check(citizen.coordinator.stack().isEmpty(),
                            "suspension timeout leaves an empty activity stack");
                    finishCivilianTask(citizen, "suspension timeout");
                    citizen.timeouts++;
                    workload.merge("loop.needTimeouts", 1, Integer::sum);
                }
                continue;
            }
            if (now >= citizen.needUntil) {
                check(citizen.coordinator.finishNeed(NeedKind.EAT),
                        "EAT need finished on top of the activity stack");
                InterruptCoordinator.RestoreResult restored = citizen.coordinator.restore(
                        citizen.task, RestoreCheck.allValid());
                check(restored.restored(), "suspended task re-validated and restored, was "
                        + restored.outcome() + " " + restored.reason());
                citizen.token = loopClaims.claimOf(citizen.task.taskId());
                check(citizen.token != null, "restored task has a current lease");
                mainWorld.registerLease(citizen.token);
                citizen.suspending = false;
                citizen.travelUntil = now + 1;
                workload.merge("loop.needRestored", 1, Integer::sum);
            }
        }
    }

    private void executeCoreWork(Citizen citizen, long now) {
        CoreKind kind = citizen.kind;
        String taskId = citizen.task.taskId();
        String operationId = "stress-" + taskId + "-" + citizen.completed + "-" + kind.name();
        TransactionResult result;
        switch (kind) {
            case HAUL_LOG -> {
                requireQuantity(yard, LOG, 8, "yard log for " + taskId);
                result = mainWorld.execute(new SettlementIntent.Transfer(operationId,
                        citizen.token, PortRef.container("yard"),
                        PortRef.backpack(citizen.id), LOG, 8, "stress HAUL_LOG"));
            }
            case HAUL_STONE -> {
                requireQuantity(yard, STONE, 8, "yard stone for " + taskId);
                result = mainWorld.execute(new SettlementIntent.Transfer(operationId,
                        citizen.token, PortRef.container("yard"),
                        PortRef.backpack(citizen.id), STONE, 8, "stress HAUL_STONE"));
            }
            case FETCH_PLANKS -> {
                requireQuantity(site, PLANKS, 8, "site planks for " + taskId);
                result = mainWorld.execute(new SettlementIntent.Transfer(operationId,
                        citizen.token, PortRef.container("site"),
                        PortRef.backpack(citizen.id), PLANKS, 8, "stress FETCH_PLANKS"));
            }
            case DEPOSIT_PLANKS -> {
                requireBackpack(citizen, PLANKS, 8, taskId);
                result = mainWorld.execute(new SettlementIntent.Transfer(operationId,
                        citizen.token, PortRef.backpack(citizen.id),
                        PortRef.container("site"), PLANKS, 8, "stress DEPOSIT_PLANKS"));
            }
            case DEPOSIT_STONE -> {
                requireBackpack(citizen, STONE, 8, taskId);
                result = mainWorld.execute(new SettlementIntent.Transfer(operationId,
                        citizen.token, PortRef.backpack(citizen.id),
                        PortRef.container("site"), STONE, 8, "stress DEPOSIT_STONE"));
            }
            case DEPOSIT_LOG -> {
                requireBackpack(citizen, LOG, 8, taskId);
                result = mainWorld.execute(new SettlementIntent.Transfer(operationId,
                        citizen.token, PortRef.backpack(citizen.id),
                        PortRef.container("site"), LOG, 8, "stress DEPOSIT_LOG"));
            }
            case CRAFT_PLANKS -> {
                requireBackpack(citizen, LOG, 1, taskId);
                result = mainWorld.execute(new SettlementIntent.Craft(operationId,
                        citizen.token, RECIPE, PortRef.backpack(citizen.id),
                        PortRef.backpack(citizen.id), 1, "stress CRAFT_PLANKS"));
            }
            default -> throw new IllegalStateException("unsupported task kind " + kind);
        }
        check(result.status() == TransactionResult.Status.COMMITTED,
                "loop settlement committed for " + taskId + "/" + kind + ", was "
                        + result.status() + ": " + result.detail());
        check(!result.ledgerEntries().isEmpty(),
                "loop settlement " + operationId + " has a traceable ledger line");
        mainBook.apply(result);
        workload.merge("loop.settlements", 1, Integer::sum);

        if (citizen.adapter.activeRequest() != null) {
            citizen.adapter.markProgress();
            citizen.adapter.stop(citizen.token, citizen.navSequence, "work complete");
        }
        navIntents.stop(taskId);
        loopStates.succeed(citizen.task, "verified " + kind + " settlement " + operationId);
        finishCivilianTask(citizen, "loop work complete");
        citizen.completed++;
        workload.merge("loop.tasksCompleted", 1, Integer::sum);
    }

    private void finishCivilianTask(Citizen citizen, String reason) {
        String taskId = citizen.task == null
                ? (citizen.packageWave == null ? null : citizen.packageWave.workPackage.packageId())
                : citizen.task.taskId();
        if (taskId == null) {
            taskId = "unknown";
        }
        if (citizen.adapter.activeRequest() != null) {
            citizen.adapter.stop(citizen.token, citizen.navSequence, reason);
        }
        navIntents.stop(taskId);
        spatial.releaseAll(taskId);
        boxes.releaseForTask(taskId);
        router.owners().releaseTask(taskId, reason);
        mainWorld.revokeLease(taskId, reason);
        if (citizen.task != null && !citizen.task.isTerminal()) {
            loopStates.cancel(citizen.task, reason);
        }
        activeTaskOwner.remove(taskId);
        activeCitizens.remove(citizen.id);
        if (citizen.task != null) {
            activeTargetOwner.remove(citizen.task.targetKey().display());
        }
        if (citizen.packageWave != null) {
            for (TargetKey target : citizen.packageWave.workPackage.targetKeys()) {
                activeTargetOwner.remove(target.display());
            }
        }
        if (citizen.core) {
            citizen.nextSlot = (citizen.nextSlot + 1) % 4;
        }
        citizen.active = false;
        citizen.core = false;
        citizen.task = null;
        citizen.token = null;
        citizen.kind = null;
        citizen.packageWave = null;
        citizen.suspending = false;
        citizen.unloadActive = false;
        citizen.nextRequestTick = clock.now() + 1 + random.nextInt(2);
    }

    private void requireQuantity(ContainerPort container, String item, int count, String label) {
        check(container.quantity(item) >= count,
                "source has enough " + item + " for " + label + ": have "
                        + container.quantity(item) + ", need " + count);
    }

    private void requireBackpack(Citizen citizen, String item, int count, String label) {
        check(citizen.backpack.quantity(item) >= count,
                "backpack has enough " + item + " for " + label + ": have "
                        + citizen.backpack.quantity(item) + ", need " + count);
    }

    // ------------------------------------------------------------------
    // Persistence and invariants
    // ------------------------------------------------------------------

    private void samplePersistence(int tickIndex) {
        int mainBytes = snapshotBytes(mainPersist, mainWorld);
        int buildBytes = snapshotBytes(buildPersist, buildWorldService);
        int combined = mainBytes + buildBytes;
        snapshotSizes.add(combined);
        int mainRing = mainWorld.ledgerEntries().size();
        int buildRing = buildWorldService.ledgerEntries().size();
        mainLedgerMaximum = Math.max(mainLedgerMaximum, mainRing);
        buildLedgerMaximum = Math.max(buildLedgerMaximum, buildRing);
        check(mainRing <= mainWorld.ledgerCapacity(),
                "main ledger ring stays bounded at tick " + tickIndex);
        check(buildRing <= buildWorldService.ledgerCapacity(),
                "build ledger ring stays bounded at tick " + tickIndex);
        check(combined > 0, "snapshot sample is non-empty at tick " + tickIndex);
    }

    private int snapshotBytes(PersistStore store, WorldTransactionService world) {
        String text = store.save(world);
        return text.getBytes(StandardCharsets.UTF_8).length;
    }

    private void runFaultProbes() {
        int stockBefore = yard.quantity(STONE);
        int backpackBefore = backpacks.get(0).quantity(STONE);

        TaskRecord recoverTask = new TaskRecord("probe-recover", TOWN, "STRESS_PROBE",
                clock.now());
        recoverTask.setTarget(new TargetKey(DIM, 7000, 64, 0));
        loopStates.claim(recoverTask, "npc-0", LEASE_TICKS);
        loopStates.transition(recoverTask, TaskStatus.RUNNING, "fault recovery probe");
        ClaimToken recoverToken = loopClaims.claimOf("probe-recover");
        mainWorld.registerLease(recoverToken);
        mainWorld.faults().failCommitAfter(1);
        TransactionResult recovered = mainWorld.execute(new SettlementIntent.Transfer(
                "probe-recover-transfer", recoverToken, PortRef.container("yard"),
                PortRef.backpack("npc-0"), STONE, 2, "fault recovery probe"));
        checkEquals(TransactionResult.Status.RECOVER, recovered.status(),
                "partial commit was compensated and reported RECOVER");
        check(!recovered.ledgerEntries().isEmpty(),
                "RECOVER probe exposes compensating ledger entries");
        checkEquals(stockBefore, yard.quantity(STONE),
                "RECOVER probe restored the source stock");
        checkEquals(backpackBefore, backpacks.get(0).quantity(STONE),
                "RECOVER probe restored the destination stock");
        if (!recoverTask.isTerminal()) {
            loopStates.cancel(recoverTask, "fault recovery probe cleanup");
        }
        mainWorld.revokeLease("probe-recover", "fault recovery probe cleanup");
        mainWorld.faults().clear();
        workload.merge("fault.recover", 1, Integer::sum);

        TaskRecord crashTask = new TaskRecord("probe-crash", TOWN, "STRESS_PROBE",
                clock.now());
        crashTask.setTarget(new TargetKey(DIM, 7001, 64, 0));
        loopStates.claim(crashTask, "npc-1", LEASE_TICKS);
        loopStates.transition(crashTask, TaskStatus.RUNNING, "fault crash probe");
        ClaimToken crashToken = loopClaims.claimOf("probe-crash");
        mainWorld.registerLease(crashToken);
        int crashYard = yard.quantity(STONE);
        int crashBackpack = backpacks.get(1).quantity(STONE);
        mainWorld.faults().crashCommitAfter(0);
        TransactionResult crashed = mainWorld.execute(new SettlementIntent.Transfer(
                "probe-crash-transfer", crashToken, PortRef.container("yard"),
                PortRef.backpack("npc-1"), STONE, 2, "fault crash probe"));
        checkEquals(TransactionResult.Status.INDETERMINATE, crashed.status(),
                "simulated crash was isolated as INDETERMINATE");
        check(crashed.ledgerEntries().isEmpty(),
                "crash probe committed no ledger line");
        checkEquals(crashYard, yard.quantity(STONE),
                "crash probe changed no source stock");
        checkEquals(crashBackpack, backpacks.get(1).quantity(STONE),
                "crash probe changed no destination stock");
        check(mainWorld.isolatedTasks().contains("probe-crash"),
                "crash probe task is isolated");
        check(mainWorld.recoverFromCrash().isEmpty(),
                "already-isolated crash probe is not replayed on recovery");
        if (!crashTask.isTerminal()) {
            loopStates.cancel(crashTask, "fault crash probe cleanup");
        }
        mainWorld.revokeLease("probe-crash", "fault crash probe cleanup");
        mainWorld.faults().clear();
        workload.merge("fault.crash", 1, Integer::sum);
        invariants.add("fault injection: RECOVER compensated, crash isolated without replay");
    }

    private void drainAndCleanup() {
        long drainStart = clock.now();
        for (int index = 0; index < 80; index++) {
            clock.advanceTo(drainStart + index);
            resolveSuspensions(clock.now());
            processCitizens(clock.now());
            boolean anyActive = citizens.stream().anyMatch(citizen -> citizen.active);
            boolean anySuspended = citizens.stream().anyMatch(citizen -> citizen.suspending);
            if (!anyActive && !anySuspended) {
                break;
            }
        }
        for (Citizen citizen : citizens) {
            if (citizen.suspending) {
                citizen.coordinator.expireSuspensions();
                if (citizen.coordinator.stack().containsNeed(NeedKind.EAT)) {
                    citizen.coordinator.finishNeed(NeedKind.EAT);
                }
                citizen.coordinator.stack().clear();
            }
            if (citizen.active) {
                if (!citizen.core && citizen.packageWave != null) {
                    BuildStepOptions options = citizen.packageWave.high
                            ? highOptions(citizen.packageWave.workPackage.operations()
                                    .get(0).targetKey().x(), 62)
                            : BuildStepOptions.defaults(citizen.packageWave.workPackage
                                    .operations().get(0).targetKey(), 62);
                    buildPipeline.runPackage(citizen.packageWave.workPackage.packageId(),
                            citizen.id, options);
                } else if (citizen.task != null && !citizen.task.isTerminal()) {
                    loopStates.cancel(citizen.task, "stress tier drain cleanup");
                }
                finishCivilianTask(citizen, "stress tier drain cleanup");
            }
            citizen.pending = null;
        }
        pendingWave = null;
        if (activePackageCount > 0) {
            activePackageCount = 0;
        }
        workload.merge("loop.drainCompleted", 1, Integer::sum);
    }

    private void verifyFinalState() {
        check(activeTaskOwner.isEmpty(), "no task is left with two/any owners");
        check(activeTargetOwner.isEmpty(), "no target is left with two/any owners");
        check(activeCitizens.isEmpty(), "no citizen is left double-booked");
        check(loopClaims.snapshot().isEmpty(), "loop claim table is empty at the end");
        check(loopClaims.consistencyIssues().isEmpty(), "loop claim indexes had no repair");
        check(router.owners().holders().isEmpty(), "owner registry is empty at the end");
        check(mainWorld.activeLeases().isEmpty(), "main settlement has no active lease");
        check(buildWorldService.activeLeases().isEmpty(),
                "construction settlement has no active lease");
        check(spatial.totalHeld() == 0, "spatial locks are empty at the end");
        check(boxes.totalHolds() == 0, "box reservations are empty at the end");
        check(playerTargetLocks.lockedCount() == 0, "player target locks are empty");
        check(buildPipeline.targetLocks().lockedCount() == 0,
                "construction target locks are empty");
        check(buildPipeline.reservations().totalHeld() == 0,
                "construction spatial locks are empty");
        check(buildPipeline.claims().snapshot().isEmpty(),
                "construction claim table is empty at the end");
        check(supply.claims().snapshot().isEmpty(),
                "supply claim table is empty at the end");
        check(participation.activeClaims().isEmpty(), "player participation is empty");
        for (ActivityStack stack : activityStacks) {
            check(stack.isEmpty(), "activity stack is empty at the end");
        }
        for (InterruptCoordinator coordinator : coordinators) {
            checkEquals(0, coordinator.suspendedLeaseCount(),
                    "no suspended lease bookkeeping remains");
            check(coordinator.supplyWaits().isEmpty(),
                    "no need supply wait remains at the end");
        }
        for (Citizen citizen : citizens) {
            check(citizen.adapter.activeRequest() == null,
                    "adapter " + citizen.id + " has no active navigation request");
            check(citizen.control.activeChannels() == 0,
                    "adapter " + citizen.id + " released every control channel");
        }
        for (String accessId : createdAccessIds) {
            checkAccessRemoved(accessId, "final access audit");
        }
        check(mainWorld.unsettledIntents().size() <= 1,
                "at most one isolated crash intent remains persisted");
        check(mainWorld.ledgerEntries().size() <= mainWorld.ledgerCapacity(),
                "main ledger ring never exceeded its capacity");
        check(buildWorldService.ledgerEntries().size()
                        <= buildWorldService.ledgerCapacity(),
                "build ledger ring never exceeded its capacity");
        mainLedgerMaximum = Math.max(mainLedgerMaximum, mainWorld.ledgerEntries().size());
        buildLedgerMaximum = Math.max(buildLedgerMaximum,
                buildWorldService.ledgerEntries().size());

        int minSnapshot = snapshotSizes.stream().mapToInt(Integer::intValue).min().orElse(0);
        int maxSnapshot = snapshotSizes.stream().mapToInt(Integer::intValue).max().orElse(0);
        int firstSnapshot = snapshotSizes.isEmpty() ? 0 : snapshotSizes.get(0);
        int lastSnapshot = snapshotSizes.isEmpty() ? 0
                : snapshotSizes.get(snapshotSizes.size() - 1);
        check(snapshotSizes.size() >= 4, "at least four persistence samples were taken");
        check(firstSnapshot > 0, "first persistence sample is non-empty");
        check(maxSnapshot <= firstSnapshot * 2 + 32_768,
                "persistence snapshot stays bounded (first=" + firstSnapshot
                        + ", max=" + maxSnapshot + ")");
        check(lastSnapshot <= firstSnapshot + 32_768,
                "persistence snapshot does not grow linearly with ticks (first="
                        + firstSnapshot + ", last=" + lastSnapshot + ")");
        check(maxSnapshot - minSnapshot <= 32_768,
                "persistence snapshot variation stays bounded (" + minSnapshot
                        + ".." + maxSnapshot + ")");

        if (mainBookSeeded) {
            mainBook.compare(mainInventories());
        }
        for (LedgerEntry entry : buildWorldService.ledgerEntries()) {
            check(entry.action() == LedgerEntry.Action.DEBIT,
                    "construction ledger only contains real debits, found " + entry.action()
                            + " for " + entry.itemId());
            buildBook.applyEntry(entry);
        }
        buildBook.compare(buildInventories());
        check(buildWorldService.ledgerEntries().size()
                        < BUILD_LEDGER_CAPACITY,
                "build ledger still holds every construction line (no ring wrap)");
        checkEquals(foodInitial - foodConsumed, foodInventory.quantity(BREAD),
                "food stock equals initial meals minus real consumed meals");

        invariants.add("no double execution: task/target owner maps empty");
        invariants.add("no lease/lock leak: claims, owners, spatial, box, target locks all empty");
        invariants.add("no fabrication: main and construction ledger books reconcile to stock");
        invariants.add("ledger ring and PersistStore snapshots remain bounded");
        invariants.add("default control mode remained LEGACY after explicit NEW test override");
    }

    private void checkAccessRemoved(String accessId, String label) {
        TemporaryAccess access = buildPipeline.accessManager().access(accessId);
        check(access != null, label + " access " + accessId + " is registered");
        checkEquals(TemporaryAccess.State.REMOVED, access.state(),
                label + " access " + accessId + " is fully removed");
        checkEquals(0, access.referenceCount(),
                label + " access " + accessId + " has no references");
        check(access.pendingRemoval().isEmpty(),
                label + " access " + accessId + " has no pending teardown cell");
    }

    private Map<String, Map<String, Integer>> mainInventories() {
        Map<String, Map<String, Integer>> result = new TreeMap<>();
        result.put("container:yard", yard.contents());
        result.put("container:site", site.contents());
        for (BackpackPort backpack : backpacks) {
            result.put("backpack:" + backpack.id(), backpack.contents());
        }
        result.put("custody", mainWorld.custodyContents());
        return result;
    }

    private Map<String, Map<String, Integer>> buildInventories() {
        Map<String, Map<String, Integer>> result = new TreeMap<>();
        result.put("backpack:build-stock", buildStock.contents());
        result.put("custody", buildWorldService.custodyContents());
        return result;
    }

    private static Map<String, Integer> materialTotals(
            Map<String, Map<String, Integer>> inventories) {
        Map<String, Integer> totals = new TreeMap<>();
        for (Map<String, Integer> contents : inventories.values()) {
            for (Map.Entry<String, Integer> entry : contents.entrySet()) {
                totals.merge(entry.getKey(), entry.getValue(), Math::addExact);
            }
        }
        return totals;
    }

    // ------------------------------------------------------------------
    // Job helpers
    // ------------------------------------------------------------------

    private ConstructionJob groundJob(String jobId, String buildingId, int cells, int baseX) {
        ConstructionJob job = new ConstructionJob(jobId, TOWN, buildingId, DIM,
                "stress-blueprint-" + jobId, SchemaVersion.CURRENT, List.of(PHASE));
        for (int index = 0; index < cells; index++) {
            job.addPlace(PHASE, new TargetKey(DIM, baseX + index, 64, 0),
                    STONE, STONE, 1, false);
        }
        return job;
    }

    private ConstructionJob highJob(String jobId, String buildingId, int x) {
        ConstructionJob job = new ConstructionJob(jobId, TOWN, buildingId, DIM,
                "stress-blueprint-" + jobId, SchemaVersion.CURRENT, List.of(PHASE));
        job.addPlace(PHASE, new TargetKey(DIM, x, 66, 0), SCAFFOLD, SCAFFOLD, 1, true);
        return job;
    }

    private BuildStepOptions highOptions(int x, int baseY) {
        return new BuildStepOptions(null, List.of(
                new StandPoint(DIM, new GridPos(x + 1, 67, 0)),
                new StandPoint(DIM, new GridPos(x - 1, 67, 0))), baseY, true);
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private static long usedHeap() {
        Runtime runtime = Runtime.getRuntime();
        return runtime.totalMemory() - runtime.freeMemory();
    }

    private static long heapAfterGc() {
        System.gc();
        try {
            Thread.sleep(40L);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        return usedHeap();
    }

    private void check(boolean condition, String message) {
        checks++;
        if (!condition) {
            throw new AssertionError("[" + config.label() + "] " + message);
        }
    }

    private void checkEquals(Object expected, Object actual, String message) {
        checks++;
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError("[" + config.label() + "] " + message
                    + " (expected=" + expected + ", actual=" + actual + ")");
        }
    }

    private <T extends Throwable> T expect(Class<T> type, Runnable action, String label) {
        checks++;
        try {
            action.run();
        } catch (Throwable thrown) {
            if (type.isInstance(thrown)) {
                return type.cast(thrown);
            }
            throw new AssertionError("[" + config.label() + "] " + label
                    + " threw " + thrown.getClass().getName() + " instead of "
                    + type.getName(), thrown);
        }
        throw new AssertionError("[" + config.label() + "] " + label
                + " did not throw " + type.getName());
    }

    private static boolean shouldInterrupt(int cycle, int citizenIndex) {
        return (cycle + citizenIndex) % 7 == 0;
    }

    // ------------------------------------------------------------------
    // Internal types
    // ------------------------------------------------------------------

    private enum CoreKind {
        HAUL_LOG(LOG),
        HAUL_STONE(STONE),
        FETCH_PLANKS(PLANKS),
        DEPOSIT_PLANKS(PLANKS),
        DEPOSIT_STONE(STONE),
        DEPOSIT_LOG(LOG),
        CRAFT_PLANKS(LOG);

        private final String itemId;

        CoreKind(String itemId) {
            this.itemId = itemId;
        }

        public String itemId() {
            return itemId;
        }
    }

    private static final class Pending {
        private final TaskRecord task;
        private final CoreKind kind;
        private final long sinceTick;
        private final Wave packageWave;

        private Pending(TaskRecord task, CoreKind kind, long sinceTick, Wave packageWave) {
            this.task = task;
            this.kind = kind;
            this.sinceTick = sinceTick;
            this.packageWave = packageWave;
        }
    }

    private static final class Wave {
        private final ConstructionJob job;
        private final WorkPackage workPackage;
        private final boolean high;
        private final long publishedTick;

        private Wave(ConstructionJob job, WorkPackage workPackage, boolean high,
                     long publishedTick) {
            this.job = job;
            this.workPackage = workPackage;
            this.high = high;
            this.publishedTick = publishedTick;
        }
    }

    private static final class Citizen {
        private final int index;
        private final String id;
        private final BackpackPort backpack;
        private final ControlArbiter control;
        private final NavigationAdapter adapter;
        private final InterruptCoordinator coordinator;

        private Pending pending;
        private boolean active;
        private boolean core;
        private TaskRecord task;
        private ClaimToken token;
        private CoreKind kind;
        private Wave packageWave;
        private long navSequence;
        private long travelUntil;
        private boolean interruptPlanned;
        private boolean interruptHandled;
        private boolean interruptTimeout;
        private boolean playerPlanned;
        private boolean playerHandled;
        private boolean unloadPlanned;
        private boolean unloadHandled;
        private boolean unloadActive;
        private long reloadTick;
        private boolean suspending;
        private boolean suspendTimeout;
        private long suspendDeadline;
        private long needUntil;
        private long nextRequestTick;
        private int nextSlot;
        private int completed;
        private int timeouts;
        private int playerTakeovers;
        private int cycle;

        private Citizen(int index, String id, BackpackPort backpack, ControlArbiter control,
                        NavigationAdapter adapter, InterruptCoordinator coordinator) {
            this.index = index;
            this.id = id;
            this.backpack = backpack;
            this.control = control;
            this.adapter = adapter;
            this.coordinator = coordinator;
        }
    }

    private static final class InventoryBook {
        private final Map<String, Map<String, Integer>> expected = new TreeMap<>();

        private void seed(Map<String, Map<String, Integer>> actual) {
            expected.clear();
            for (Map.Entry<String, Map<String, Integer>> entry : actual.entrySet()) {
                expected.put(entry.getKey(), new TreeMap<>(entry.getValue()));
            }
        }

        private void apply(TransactionResult result) {
            for (LedgerEntry entry : result.ledgerEntries()) {
                applyEntry(entry);
            }
        }

        private void applyEntry(LedgerEntry entry) {
            switch (entry.action()) {
                case TRANSFER -> {
                    add(entry.source(), entry.itemId(), -entry.count());
                    add(entry.destination(), entry.itemId(), entry.count());
                }
                case DEBIT -> add(entry.source(), entry.itemId(), -entry.count());
                case CREDIT -> {
                    if (!entry.source().startsWith("recipe:")
                            && !entry.source().startsWith("source:")
                            && !entry.source().startsWith("player:")) {
                        throw new AssertionError("unexpected external credit source: "
                                + entry.source() + " for " + entry.itemId());
                    }
                    add(entry.destination(), entry.itemId(), entry.count());
                }
                default -> throw new AssertionError("unknown ledger action " + entry.action());
            }
        }

        private void compare(Map<String, Map<String, Integer>> actual) {
            Set<String> names = new TreeSet<>(expected.keySet());
            names.addAll(actual.keySet());
            for (String name : names) {
                Map<String, Integer> expectedItems = expected.getOrDefault(name, Map.of());
                Map<String, Integer> actualItems = actual.getOrDefault(name, Map.of());
                Set<String> items = new TreeSet<>(expectedItems.keySet());
                items.addAll(actualItems.keySet());
                for (String item : items) {
                    int want = expectedItems.getOrDefault(item, 0);
                    int found = actualItems.getOrDefault(item, 0);
                    if (want != found) {
                        throw new AssertionError("ledger/material mismatch at " + name
                                + " " + item + ": expected=" + want + ", actual=" + found);
                    }
                }
            }
        }

        private void add(String inventory, String item, int delta) {
            Map<String, Integer> contents = expected.computeIfAbsent(inventory,
                    ignored -> new TreeMap<>());
            int updated = contents.getOrDefault(item, 0) + delta;
            if (updated == 0) {
                contents.remove(item);
            } else {
                contents.put(item, updated);
            }
        }
    }
}
