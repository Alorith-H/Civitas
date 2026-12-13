package com.civitas.ai.supply;

import com.civitas.ai.core.ClaimToken;
import com.civitas.ai.core.ControlMode;
import com.civitas.ai.core.DemandKey;
import com.civitas.ai.core.FakeClock;
import com.civitas.ai.core.LedgerEntry;
import com.civitas.ai.core.StaleTokenException;
import com.civitas.ai.core.TaskStatus;
import com.civitas.ai.settle.BackpackPort;
import com.civitas.ai.settle.ContainerPort;
import com.civitas.ai.settle.PortRef;
import com.civitas.ai.settle.Recipe;
import com.civitas.ai.settle.WorldTransactionService;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Standalone pure-JDK tests for the step-5 supply-chain migration layer.
 * No JUnit, Minecraft, NeoForge, game client, or real container is used.
 */
public final class SupplyChainPrototypeTests {
    private static final String TOWN = "town";
    private static final String STONE = "minecraft:stone";
    private static final String LOG = "minecraft:oak_log";
    private static final String PLANKS = "minecraft:oak_planks";
    private static final String COAL = "minecraft:coal";
    private static final String IRON_ORE = "minecraft:iron_ore";
    private static final String IRON_INGOT = "minecraft:iron_ingot";

    private static int checks;
    private static int passedGroups;
    private static int failedGroups;

    private SupplyChainPrototypeTests() {
    }

    public static void main(String[] args) {
        System.out.println("Civitas pure-logic supply-chain tests (step 5, default LEGACY)");
        run("1. default LEGACY refuses NEW drive; no dual ownership",
                SupplyChainPrototypeTests::testDefaultLegacyAndDualOwnership);
        run("2. NEW HAUL transfers and ledger is traceable",
                SupplyChainPrototypeTests::testNewHaul);
        run("3. FETCH missing material -> BLOCKED, released, dependency",
                SupplyChainPrototypeTests::testFetchMissing);
        run("4. same DemandKey publishes one shared supply task",
                SupplyChainPrototypeTests::testDemandDedup);
        run("5. DEPOSIT full destination keeps material and records obligation",
                SupplyChainPrototypeTests::testDepositOverflow);
        run("6. GATHER provenance on success; no fabrication when empty/obstructed",
                SupplyChainPrototypeTests::testGatherAndChop);
        run("7. CRAFT/SMELT preflight failure consumes nothing; success debits and produces",
                SupplyChainPrototypeTests::testCraftAndSmelt);
        run("8. shared supply survives until the last consumer cancels",
                SupplyChainPrototypeTests::testSharedCancellation);
        run("9. SHADOW plans but never writes inventory or holds a lease",
                SupplyChainPrototypeTests::testShadow);
        run("10. stale token, reassign, and terminal release on supply tasks",
                SupplyChainPrototypeTests::testStaleReassignTerminal);

        System.out.printf("RESULT: %d groups passed, %d failed, %d assertions%n",
                passedGroups, failedGroups, checks);
        if (failedGroups > 0) {
            System.exit(1);
        }
    }

    private static void run(String name, Runnable body) {
        int start = checks;
        try {
            body.run();
            passedGroups++;
            System.out.printf("[PASS] %-76s (%d checks)%n", name, checks - start);
        } catch (Throwable failure) {
            failedGroups++;
            System.out.printf("[FAIL] %-76s (%d checks)%n", name, checks - start);
            failure.printStackTrace(System.out);
        }
    }

    private static void testDefaultLegacyAndDualOwnership() {
        Fixture f = new Fixture();
        f.container("crate", Map.of(STONE, 4));
        f.backpack("builder-1", 8);
        SupplyTask task = haul("legacy-task", STONE, 2, "crate", "builder-1");
        f.pipeline.publish(task);

        SupplyPlan plan = f.pipeline.plan(task.taskId());
        checkEquals(ControlMode.LEGACY, plan.mode(), "default mode is LEGACY");
        check(!plan.executable(), "LEGACY plan is not executable by NEW");
        check(!plan.blockers().isEmpty(), "LEGACY plan explains the blocker");

        boolean denied = false;
        try {
            f.pipeline.claim(task.taskId(), "builder-1");
        } catch (OwnershipDeniedException expected) {
            denied = true;
            checkEquals(ControlMode.LEGACY, expected.current(), "claim reports LEGACY");
        }
        check(denied, "default LEGACY refuses the NEW claim");
        check(f.pipeline.claims().snapshot().isEmpty(), "no production lease under LEGACY");
        check(f.router.owners().holders().isEmpty(), "no owner record under LEGACY");
        check(f.world.ledgerEntries().isEmpty(), "no settlement under LEGACY");
        checkEquals(4, f.world.container("crate").quantity(STONE), "stock untouched");

        f.newTown();
        ControlRouter.State saved = f.router.exportState();
        checkEquals(ControlMode.LEGACY, saved.defaultMode(), "switch snapshot keeps LEGACY default");
        checkEquals(ControlMode.NEW, saved.towns().get(TOWN), "switch snapshot keeps town mode");
        f.router.owners().acquireForTask("legacy-op", "builder-1", null,
                ControlMode.LEGACY, 0L, "simulated legacy owner");
        boolean importRefused = false;
        try {
            f.router.importState(saved);
        } catch (IllegalStateException expected) {
            importRefused = true;
        }
        check(importRefused, "switch import is refused while an owner is active");
        denied = false;
        try {
            f.pipeline.claim(task.taskId(), "builder-1");
        } catch (OwnershipDeniedException expected) {
            denied = true;
            checkEquals(ControlMode.LEGACY, expected.current(),
                    "LEGACY owner blocks NEW claim");
        }
        check(denied, "NEW claim is refused while LEGACY owns the citizen");
        check(f.pipeline.claims().snapshot().isEmpty(), "failed dual claim leaves no lease");
        f.router.owners().releaseTask("legacy-op", "release simulated legacy owner");

        ClaimToken token = f.pipeline.claim(task.taskId(), "builder-1");
        checkEquals(ControlMode.NEW, token.ownerSystem(), "NEW claim carries NEW ownership");
        denied = false;
        try {
            f.router.owners().acquireForTask("legacy-op", "builder-1", null,
                    ControlMode.LEGACY, 0L, "legacy tries to steal");
        } catch (OwnershipDeniedException expected) {
            denied = true;
            checkEquals(ControlMode.NEW, expected.current(),
                    "NEW owner blocks the reverse legacy acquisition");
        }
        check(denied, "LEGACY acquisition is refused while NEW owns the citizen");
        check(f.pipeline.cancelTask(task.taskId(), "matrix cleanup"),
                "claimed supply task can be cancelled safely");
        f.router.importState(saved);
        checkEquals(ControlMode.NEW, f.router.effectiveMode(TOWN, null, null),
                "switch snapshot can be restored at a safe boundary");
    }

    private static void testNewHaul() {
        Fixture f = new Fixture();
        f.newTown();
        f.container("crate", Map.of(STONE, 5));
        f.backpack("builder-1", 8);
        SupplyTask task = haul("haul-1", STONE, 3, "crate", "builder-1");
        f.pipeline.publish(task);
        ClaimToken token = f.pipeline.claim(task.taskId(), "builder-1");
        SupplyRunResult result = f.pipeline.execute(task.taskId(), token);

        check(result.successful(), "HAUL succeeds under NEW");
        checkEquals(TaskStatus.SUCCESS, task.record().status(), "HAUL task is SUCCESS");
        checkEquals(2, f.world.container("crate").quantity(STONE), "source debited once");
        checkEquals(3, f.world.backpack("builder-1").quantity(STONE),
                "destination credited once");
        checkEquals(1, f.world.ledgerEntries().size(), "one HAUL ledger entry");
        LedgerEntry entry = f.world.ledgerEntries().get(0);
        checkEquals(LedgerEntry.Action.TRANSFER, entry.action(), "ledger action is TRANSFER");
        checkEquals(task.taskId(), entry.taskId(), "ledger is tied to the task");
        check(entry.operationId().startsWith("supply-"), "operation id is traceable");
        check(f.pipeline.claims().claimOf(task.taskId()) == null,
                "terminal HAUL releases the claim");
        check(f.world.activeLeases().isEmpty(), "terminal HAUL releases settlement lease");
        checkEquals(TaskStatus.SUCCESS, f.pipeline.board().entry(task.taskId()).status(),
                "board records completion");
        check(f.world.reservations().stream().noneMatch(r -> r.active()
                && r.taskId().equals(task.taskId())), "no reservation leaked");
    }

    private static void testFetchMissing() {
        Fixture f = new Fixture();
        f.newTown();
        f.container("crate", Map.of());
        f.backpack("builder-1", 8);
        SupplyTask task = new SupplyTask("fetch-1", TOWN, SupplyTaskType.FETCH_MATERIAL,
                IRON_ORE, 4, 0L)
                .source(PortRef.container("crate"))
                .destination(PortRef.backpack("builder-1"))
                .parent("build-parent");
        f.pipeline.publish(task);
        check(f.pipeline.dependencies().dependenciesOf("build-parent")
                .contains(task.taskId()), "parent waits on the fetch child");

        ClaimToken token = f.pipeline.claim(task.taskId(), "builder-1");
        SupplyRunResult result = f.pipeline.execute(task.taskId(), token);

        checkEquals(SupplyExecution.Outcome.BLOCKED, result.outcome(),
                "missing material blocks FETCH");
        checkEquals(TaskStatus.BLOCKED, task.record().status(), "FETCH is BLOCKED");
        check(task.record().assigneeId() == null, "blocked FETCH releases the executor");
        check(f.pipeline.claims().claimOf(task.taskId()) == null,
                "blocked FETCH has no claim");
        check(f.router.owners().holders().isEmpty(), "blocked FETCH releases ownership");
        check(f.world.activeLeases().isEmpty(), "blocked FETCH releases settlement lease");
        check(f.world.ledgerEntries().isEmpty(), "missing material writes no ledger entry");
        checkEquals(0, f.world.container("crate").quantity(IRON_ORE), "source stayed empty");
        checkEquals(0, f.world.backpack("builder-1").quantity(IRON_ORE),
                "nothing was fabricated");
        check(task.record().dependencyIds().contains("material:" + IRON_ORE),
                "FETCH records the missing-material dependency");
        checkEquals(TaskStatus.BLOCKED, f.pipeline.board().entry(task.taskId()).status(),
                "board records the block");
        checkEquals(1, f.pipeline.dependencies().refCount(task.taskId()),
                "blocked child still has its parent consumer");
    }

    private static void testDemandDedup() {
        Fixture f = new Fixture();
        f.newTown();
        f.container("crate", Map.of(STONE, 16));
        f.backpack("builder-1", 8);
        f.backpack("builder-2", 8);
        DemandKey key = new DemandKey(TOWN, STONE, "site-1", 5);
        SupplyTask first = new SupplyTask("supply-1", TOWN, SupplyTaskType.FETCH_MATERIAL,
                STONE, 4, 0L)
                .source(PortRef.container("crate"))
                .destination(PortRef.backpack("builder-1"))
                .demand(key);
        SupplyTask second = new SupplyTask("supply-2", TOWN, SupplyTaskType.FETCH_MATERIAL,
                STONE, 4, 0L)
                .source(PortRef.container("crate"))
                .destination(PortRef.backpack("builder-2"))
                .demand(key);

        SupplyTask published = f.pipeline.requestSupply(first, "builder-1");
        SupplyTask duplicate = f.pipeline.requestSupply(second, "builder-2");

        check(published == duplicate, "same DemandKey returns the same task instance");
        checkEquals(1, f.pipeline.board().size(), "only one supply task was published");
        checkEquals(1, f.pipeline.tasks().size(), "pipeline holds one supply task");
        checkEquals(2, published.consumers().size(), "both consumers are attached");
        checkEquals(8, published.record().count(), "shared count aggregates both demands");
        checkEquals(2, f.pipeline.dependencies().refCount(published.taskId()),
                "dependency reference count is two");
        checkEquals(0, f.world.ledgerEntries().size(), "aggregation does not touch inventory");
    }

    private static void testDepositOverflow() {
        Fixture f = new Fixture();
        f.newTown();
        f.container("site-box", Map.of());
        f.pipeline.setContainerCapacity("site-box", 2);
        f.backpack("builder-1", 10, Map.of(STONE, 5));
        SupplyTask task = new SupplyTask("deposit-1", TOWN, SupplyTaskType.DEPOSIT_ITEM,
                STONE, 5, 0L)
                .source(PortRef.backpack("builder-1"))
                .destination(PortRef.container("site-box"));
        f.pipeline.publish(task);
        ClaimToken token = f.pipeline.claim(task.taskId(), "builder-1");
        SupplyRunResult result = f.pipeline.execute(task.taskId(), token);

        checkEquals(SupplyExecution.Outcome.BLOCKED, result.outcome(),
                "partial deposit blocks with an obligation");
        checkEquals(2, f.world.container("site-box").quantity(STONE),
                "destination capacity is respected");
        checkEquals(3, f.world.backpack("builder-1").quantity(STONE),
                "unmatched material stays in the backpack");
        checkEquals(5, f.world.container("site-box").quantity(STONE)
                        + f.world.backpack("builder-1").quantity(STONE),
                "material is conserved");
        checkEquals(1, f.pipeline.depositObligations().size(), "one obligation recorded");
        SupplyDepositObligation obligation = f.pipeline.depositObligations().get(0);
        check(obligation.open(), "obligation is open");
        checkEquals(3, obligation.count(), "obligation covers the remainder");
        checkEquals(STONE, obligation.itemId(), "obligation keeps the item id");
        checkEquals(task.taskId(), obligation.taskId(), "obligation belongs to the task");
        checkEquals(1, f.world.ledgerEntries().size(), "only the fitted amount is ledgered");
        checkEquals(TaskStatus.BLOCKED, f.pipeline.board().entry(task.taskId()).status(),
                "board shows the blocked deposit");
        check(f.pipeline.claims().claimOf(task.taskId()) == null,
                "blocked deposit releases the executor");
    }

    private static void testGatherAndChop() {
        Fixture f = new Fixture();
        f.newTown();
        f.backpack("builder-1", 16);
        f.resources.addNode("rock-1", STONE, 3, "");
        SupplyTask gather = new SupplyTask("gather-1", TOWN,
                SupplyTaskType.GATHER_RESOURCE, STONE, 3, 0L)
                .destination(PortRef.backpack("builder-1"));
        f.pipeline.publish(gather);
        ClaimToken token = f.pipeline.claim(gather.taskId(), "builder-1");
        SupplyRunResult result = f.pipeline.execute(gather.taskId(), token);

        check(result.successful(), "GATHER succeeds with a real world resource");
        checkEquals(3, f.world.backpack("builder-1").quantity(STONE),
                "gathered items enter the backpack");
        checkEquals(0, f.resources.available(STONE), "resource node was consumed");
        checkEquals(1, f.world.ledgerEntries().size(), "gather has one ledger entry");
        LedgerEntry entry = f.world.ledgerEntries().get(0);
        checkEquals(LedgerEntry.Action.CREDIT, entry.action(), "gather is a CREDIT");
        check(entry.source().startsWith("source:")
                        || entry.source().contains("gather-src-"),
                "gather ledger carries a provenance source");
        check(entry.reason().contains("GATHER_RESOURCE"), "reason is traceable");

        int ledgerBefore = f.world.ledgerEntries().size();
        SupplyTask empty = new SupplyTask("gather-empty", TOWN,
                SupplyTaskType.GATHER_RESOURCE, STONE, 2, 0L)
                .destination(PortRef.backpack("builder-1"));
        f.pipeline.publish(empty);
        ClaimToken emptyToken = f.pipeline.claim(empty.taskId(), "builder-1");
        SupplyRunResult emptyResult = f.pipeline.execute(empty.taskId(), emptyToken);
        checkEquals(SupplyExecution.Outcome.BLOCKED, emptyResult.outcome(),
                "empty world resource blocks");
        checkEquals(3, f.world.backpack("builder-1").quantity(STONE),
                "empty gather fabricates nothing");
        checkEquals(ledgerBefore, f.world.ledgerEntries().size(),
                "empty gather writes no ledger entry");
        check(empty.record().dependencyIds().contains("RESOURCE:" + STONE),
                "empty gather records the resource dependency");

        f.resources.addNode("tree-1", LOG, 4, "leaves");
        SupplyTask chop = new SupplyTask("chop-1", TOWN,
                SupplyTaskType.CHOP_TREE, LOG, 2, 0L)
                .destination(PortRef.backpack("builder-1"))
                .resourceNode("tree-1");
        f.pipeline.publish(chop);
        ClaimToken chopToken = f.pipeline.claim(chop.taskId(), "builder-1");
        SupplyRunResult chopResult = f.pipeline.execute(chop.taskId(), chopToken);
        checkEquals(SupplyExecution.Outcome.BLOCKED, chopResult.outcome(),
                "CHOP_TREE is blocked by leaves");
        checkEquals(0, f.world.backpack("builder-1").quantity(LOG),
                "no log appears while leaves block the tree");
        check(chop.record().dependencyIds().contains("CLEAR:leaves"),
                "CHOP_TREE records a CLEAR dependency");
    }

    private static void testCraftAndSmelt() {
        Fixture f = new Fixture();
        f.newTown();
        f.environment.addStation("workbench").addStation("furnace").addTool("pickaxe");
        f.pipeline.registerRecipe(Recipe.of("test:planks", Map.of(LOG, 1), Map.of(PLANKS, 4)));
        f.pipeline.registerRecipe(Recipe.of("test:iron", Map.of(IRON_ORE, 1),
                Map.of(COAL, 1), Map.of(IRON_INGOT, 1), Map.of()));
        f.backpack("builder-1", 16, Map.of(LOG, 1, COAL, 2, IRON_ORE, 1));

        SupplyTask craft = new SupplyTask("craft-1", TOWN, SupplyTaskType.CRAFT_ITEM,
                PLANKS, 4, 0L)
                .recipe("test:planks")
                .station("workbench")
                .tool("pickaxe")
                .source(PortRef.backpack("builder-1"))
                .destination(PortRef.backpack("builder-1"));
        f.pipeline.publish(craft);
        ClaimToken craftToken = f.pipeline.claim(craft.taskId(), "builder-1");
        SupplyRunResult craftResult = f.pipeline.execute(craft.taskId(), craftToken);
        check(craftResult.successful(), "CRAFT succeeds with station, tool, and input");
        checkEquals(0, f.world.backpack("builder-1").quantity(LOG), "craft input is debited");
        checkEquals(4, f.world.backpack("builder-1").quantity(PLANKS), "craft output appears");
        checkEquals(2, f.world.ledgerEntries().size(), "craft debit + credit ledgered");

        int ledgerAfterCraft = f.world.ledgerEntries().size();
        SupplyTask craftFail = new SupplyTask("craft-fail", TOWN,
                SupplyTaskType.CRAFT_ITEM, PLANKS, 4, 0L)
                .recipe("test:planks")
                .station("workbench")
                .source(PortRef.backpack("builder-1"))
                .destination(PortRef.backpack("builder-1"));
        f.pipeline.publish(craftFail);
        ClaimToken failToken = f.pipeline.claim(craftFail.taskId(), "builder-1");
        SupplyRunResult failResult = f.pipeline.execute(craftFail.taskId(), failToken);
        checkEquals(SupplyExecution.Outcome.BLOCKED, failResult.outcome(),
                "craft without input blocks in preflight");
        checkEquals(ledgerAfterCraft, f.world.ledgerEntries().size(),
                "failed craft debits nothing");
        checkEquals(4, f.world.backpack("builder-1").quantity(PLANKS),
                "failed craft produces nothing");

        SupplyTask smelt = new SupplyTask("smelt-1", TOWN, SupplyTaskType.SMELT_ITEM,
                IRON_INGOT, 1, 0L)
                .recipe("test:iron")
                .station("furnace")
                .source(PortRef.backpack("builder-1"))
                .destination(PortRef.backpack("builder-1"));
        f.pipeline.publish(smelt);
        ClaimToken smeltToken = f.pipeline.claim(smelt.taskId(), "builder-1");
        SupplyRunResult smeltResult = f.pipeline.execute(smelt.taskId(), smeltToken);
        check(smeltResult.successful(), "SMELT succeeds with input and fuel");
        checkEquals(0, f.world.backpack("builder-1").quantity(IRON_ORE),
                "smelt input is debited");
        checkEquals(1, f.world.backpack("builder-1").quantity(COAL),
                "smelt fuel is debited");
        checkEquals(1, f.world.backpack("builder-1").quantity(IRON_INGOT),
                "smelt output appears");

        int ledgerAfterSmelt = f.world.ledgerEntries().size();
        SupplyTask smeltFail = new SupplyTask("smelt-fail", TOWN,
                SupplyTaskType.SMELT_ITEM, IRON_INGOT, 1, 0L)
                .recipe("test:iron")
                .station("furnace")
                .source(PortRef.backpack("builder-1"))
                .destination(PortRef.backpack("builder-1"));
        f.pipeline.publish(smeltFail);
        ClaimToken smeltFailToken = f.pipeline.claim(smeltFail.taskId(), "builder-1");
        SupplyRunResult smeltFailResult = f.pipeline.execute(smeltFail.taskId(), smeltFailToken);
        checkEquals(SupplyExecution.Outcome.BLOCKED, smeltFailResult.outcome(),
                "smelt without input blocks in preflight");
        checkEquals(ledgerAfterSmelt, f.world.ledgerEntries().size(),
                "failed smelt debits nothing");
        checkEquals(1, f.world.backpack("builder-1").quantity(COAL),
                "failed smelt burns no fuel");
        checkEquals(1, f.world.backpack("builder-1").quantity(IRON_INGOT),
                "failed smelt produces nothing");

        SupplyTask missingStation = new SupplyTask("craft-nostation", TOWN,
                SupplyTaskType.CRAFT_ITEM, PLANKS, 4, 0L)
                .recipe("test:planks")
                .station("missing-workbench")
                .source(PortRef.backpack("builder-1"))
                .destination(PortRef.backpack("builder-1"));
        f.pipeline.publish(missingStation);
        ClaimToken stationToken = f.pipeline.claim(missingStation.taskId(), "builder-1");
        SupplyRunResult stationResult = f.pipeline.execute(missingStation.taskId(), stationToken);
        checkEquals(SupplyExecution.Outcome.BLOCKED, stationResult.outcome(),
                "missing station blocks before any material move");
        check(missingStation.record().dependencyIds().contains("station:missing-workbench"),
                "missing station registers a STATION dependency");
        checkEquals(ledgerAfterSmelt, f.world.ledgerEntries().size(),
                "missing station writes no ledger entry");

        f.backpack("builder-2", 8, Map.of(IRON_ORE, 1));
        int ledgerBeforeFuel = f.world.ledgerEntries().size();
        SupplyTask noFuel = new SupplyTask("smelt-nofuel", TOWN,
                SupplyTaskType.SMELT_ITEM, IRON_INGOT, 1, 0L)
                .recipe("test:iron")
                .station("furnace")
                .source(PortRef.backpack("builder-2"))
                .destination(PortRef.backpack("builder-2"));
        f.pipeline.publish(noFuel);
        ClaimToken fuelToken = f.pipeline.claim(noFuel.taskId(), "builder-2");
        SupplyRunResult fuelResult = f.pipeline.execute(noFuel.taskId(), fuelToken);
        checkEquals(SupplyExecution.Outcome.BLOCKED, fuelResult.outcome(),
                "smelt without fuel blocks in preflight");
        checkEquals(1, f.world.backpack("builder-2").quantity(IRON_ORE),
                "missing fuel leaves the input untouched");
        checkEquals(0, f.world.backpack("builder-2").quantity(COAL),
                "missing fuel consumes nothing");
        checkEquals(ledgerBeforeFuel, f.world.ledgerEntries().size(),
                "missing fuel writes no ledger entry");
        check(noFuel.record().dependencyIds().contains("material:" + COAL),
                "missing fuel registers a material dependency");
    }

    private static void testSharedCancellation() {
        Fixture f = new Fixture();
        f.newTown();
        DemandKey key = new DemandKey(TOWN, STONE, "site-2", 3);
        SupplyTask first = new SupplyTask("shared-1", TOWN, SupplyTaskType.FETCH_MATERIAL,
                STONE, 2, 0L)
                .source(PortRef.container("crate"))
                .destination(PortRef.backpack("builder-1"))
                .demand(key);
        SupplyTask second = new SupplyTask("shared-2", TOWN, SupplyTaskType.FETCH_MATERIAL,
                STONE, 2, 0L)
                .source(PortRef.container("crate"))
                .destination(PortRef.backpack("builder-2"))
                .demand(key);
        SupplyTask shared = f.pipeline.requestSupply(first, "builder-1");
        check(shared == f.pipeline.requestSupply(second, "builder-2"),
                "shared task is reused");

        List<String> firstCancel = f.pipeline.cancelConsumer("builder-1");
        check(firstCancel.isEmpty(), "first consumer cancellation removes no task");
        checkEquals(TaskStatus.OPEN, shared.record().status(),
                "shared supply stays OPEN while one consumer remains");
        checkEquals(1, shared.consumers().size(), "one consumer remains");
        checkEquals(1, f.pipeline.dependencies().refCount(shared.taskId()),
                "reference count drops to one");
        checkEquals(2, shared.record().count(), "shared count drops to the remaining demand");

        List<String> lastCancel = f.pipeline.cancelConsumer("builder-2");
        check(lastCancel.contains(shared.taskId()), "last consumer cancels the shared task");
        checkEquals(TaskStatus.CANCELLED, shared.record().status(),
                "shared supply is CANCELLED after last consumer");
        checkEquals(TaskStatus.CANCELLED, f.pipeline.board().entry(shared.taskId()).status(),
                "board reflects shared cancellation");
        check(f.pipeline.board().activeTasks().isEmpty(), "no active shared supply remains");
    }

    private static void testShadow() {
        Fixture f = new Fixture();
        f.router.setTownMode(TOWN, ControlMode.SHADOW, "test", 0L, "shadow matrix");
        f.container("crate", Map.of(STONE, 2));
        f.backpack("builder-1", 8);
        SupplyTask task = haul("shadow-1", STONE, 2, "crate", "builder-1");
        f.pipeline.publish(task);

        SupplyPlan plan = f.pipeline.plan(task.taskId());
        checkEquals(ControlMode.SHADOW, plan.mode(), "plan sees SHADOW");
        check(!plan.executable(), "SHADOW plan is not executable");
        check(plan.blockers().stream().anyMatch(value -> value.contains("SHADOW")),
                "SHADOW blocker is explicit");

        boolean denied = false;
        try {
            f.pipeline.claim(task.taskId(), "builder-1");
        } catch (OwnershipDeniedException expected) {
            denied = true;
            checkEquals(ControlMode.SHADOW, expected.current(), "claim reports SHADOW");
        }
        check(denied, "SHADOW cannot claim a production lease");
        check(f.pipeline.claims().snapshot().isEmpty(), "SHADOW holds no lease");
        check(f.router.owners().holders().isEmpty(), "SHADOW holds no ownership record");
        check(f.world.ledgerEntries().isEmpty(), "SHADOW commits no inventory");
        checkEquals(2, f.world.container("crate").quantity(STONE), "SHADOW leaves stock alone");
        checkEquals(0, f.world.backpack("builder-1").quantity(STONE),
                "SHADOW moves nothing to the backpack");
    }

    private static void testStaleReassignTerminal() {
        Fixture f = new Fixture();
        f.newTown();
        f.container("crate", Map.of(STONE, 4));
        f.backpack("builder-1", 8);
        f.backpack("builder-2", 8);
        SupplyTask task = haul("reassign-1", STONE, 2, "crate", "builder-1");
        f.pipeline.publish(task);
        ClaimToken first = f.pipeline.claim(task.taskId(), "builder-1");
        ClaimToken second = f.pipeline.reassign(task.taskId(), "builder-2", 400L);

        check(second.claimEpoch() > first.claimEpoch(), "reassign increments claim epoch");
        checkEquals("builder-2", task.record().assigneeId(), "reassign moves the assignee");
        boolean stale = false;
        try {
            f.pipeline.execute(task.taskId(), first);
        } catch (StaleTokenException expected) {
            stale = true;
        }
        check(stale, "old token is rejected after reassign");
        checkEquals(4, f.world.container("crate").quantity(STONE),
                "stale token moves no source stock");
        checkEquals(0, f.world.backpack("builder-1").quantity(STONE),
                "stale token moves nothing to the old backpack");

        SupplyRunResult result = f.pipeline.execute(task.taskId(), second);
        check(result.successful(), "new token completes the reassigned task");
        checkEquals(2, f.world.container("crate").quantity(STONE), "source debited once");
        checkEquals(2, f.world.backpack("builder-2").quantity(STONE),
                "new assignee receives the haul");
        checkEquals(TaskStatus.SUCCESS, task.record().status(), "task is terminal SUCCESS");
        check(f.pipeline.claims().claimOf(task.taskId()) == null, "terminal task has no claim");
        check(f.router.owners().holders().isEmpty(), "terminal task releases ownership");
        check(f.world.activeLeases().isEmpty(), "terminal task releases settlement lease");
        checkEquals(TaskStatus.SUCCESS, f.pipeline.board().entry(task.taskId()).status(),
                "terminal task is completed on the board");

        int ledgerAfter = f.world.ledgerEntries().size();
        boolean refused = false;
        try {
            f.pipeline.execute(task.taskId(), second);
        } catch (IllegalStateException expected) {
            refused = true;
        }
        check(refused, "terminal supply task refuses a later execution");
        checkEquals(ledgerAfter, f.world.ledgerEntries().size(),
                "terminal refusal writes no ledger entry");
        checkEquals(2, f.world.backpack("builder-2").quantity(STONE),
                "terminal refusal does not duplicate items");
    }

    private static SupplyTask haul(String taskId, String item, int count,
                                   String sourceContainer, String destinationBackpack) {
        return new SupplyTask(taskId, TOWN, SupplyTaskType.HAUL_ITEM, item, count, 0L)
                .source(PortRef.container(sourceContainer))
                .destination(PortRef.backpack(destinationBackpack));
    }

    private static final class Fixture {
        private final FakeClock clock = new FakeClock();
        private final ControlRouter router = new ControlRouter();
        private final InMemoryWorldResourcePort resources = new InMemoryWorldResourcePort();
        private final InMemorySupplyEnvironment environment = new InMemorySupplyEnvironment();
        private final WorldTransactionService world;
        private final SupplyPipeline pipeline;

        private Fixture() {
            world = new WorldTransactionService(clock, 256);
            pipeline = new SupplyPipeline(clock, router, world, resources, environment);
        }

        private void newTown() {
            router.setTownMode(TOWN, ControlMode.NEW, "test", clock.now(), "matrix NEW");
        }

        private ContainerPort container(String id, Map<String, Integer> contents) {
            ContainerPort container = new ContainerPort(id, contents);
            world.registerContainer(container);
            return container;
        }

        private BackpackPort backpack(String id, int capacity) {
            return backpack(id, capacity, Map.of());
        }

        private BackpackPort backpack(String id, int capacity, Map<String, Integer> contents) {
            BackpackPort backpack = new BackpackPort(id, capacity, contents);
            world.registerBackpack(backpack);
            return backpack;
        }
    }

    private static void check(boolean condition, String message) {
        checks++;
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static void checkEquals(Object expected, Object actual, String message) {
        check(Objects.equals(expected, actual),
                message + " (expected=" + expected + ", actual=" + actual + ")");
    }
}
