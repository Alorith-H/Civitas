package com.civitas.ai.mc;

import com.civitas.ai.core.ClaimToken;
import com.civitas.ai.core.ControlMode;
import com.civitas.ai.core.TaskStatus;
import com.civitas.ai.mc.need.McNeedLedger;
import com.civitas.ai.mc.settle.McSettleSession;
import com.civitas.ai.settle.Provenance;
import com.civitas.ai.settle.TransactionResult;
import com.civitas.ai.supply.OwnerRegistry;
import java.util.List;
import java.util.Map;

/**
 * One planning step for a NEW town. Citizens level the site, clear a blocked
 * cell, gather a batch of material, and place one block only after settlement
 * has moved that material.
 */
public final class NewTownBrain {
    public static final int GATHER_BATCH = 16;
    public static final int CRAFT_BATCH = 16;
    public static final int HANDOFF_BATCH = 32;
    public static final String DIRT = "minecraft:dirt";
    public static final String COBBLE = "minecraft:cobblestone";
    static final String GLASS = "minecraft:glass";
    static final int GLASS_BATCH = 6;
    static final int GLASS_FUEL = 4;

    public record Pos(int x, int y, int z) {
    }

    public interface Body {
        default boolean needsComposterSlabs() { return false; }
        default boolean shortOfCompost() { return false; }
        default int liveCrops(String site) { return 0; }
        default boolean hasSiteCompost(String site) { return false; }
        default boolean seekingSpruce() { return false; }
        default boolean needsBirchFuel(String site) { return false; }
        default int missingSticks(String site) { return 0; }
        String id();

        String job();

        int x();

        int y();

        int z();

        int count(String itemId);

        void give(String itemId, int count);

        boolean take(String itemId, int count);

        void moveTo(int x, int y, int z);
        default void approachRecipient(Body other) {
            moveTo(other.x(), other.y(), other.z());
        }

        default void approachDepot(Depot depot) {
            moveTo(depot.x(), depot.y(), depot.z());
        }

        void activity(String text);
        default boolean inWater() { return false; }

        /** Real interaction-reach override for a live worker; fixtures keep the old distance rule. */
        default boolean atDepot(Depot depot) {
            return false;
        }

        default int roomFor(String itemId) {
            return Math.max(0, 64 - count(itemId));
        }

        /** Empty backpack slots. Fixtures without a real inventory stay unconstrained. */
        default int emptySlots() {
            return 27;
        }

        default boolean nearlyFull() {
            return emptySlots() <= 1;
        }

        /** Walk unneeded backpack items back into a real warehouse container. */
        default boolean relieveCargo() {
            return false;
        }
    }

    public interface Site {
        String id();

        String itemId();

        int x();

        int y();

        int z();

        boolean alreadyBuilt();

        /** Advances the real site cursor. Returns false when the block could not be placed. */
        boolean complete();

        /** Whether this body can physically reach the current target cell. */
        default boolean inReach(Body body) {
            return Math.max(Math.abs(body.x() - x()), Math.max(Math.abs(body.y() - y()),
                    Math.abs(body.z() - z()))) <= 2;
        }

        default boolean canClear(Body body, Pos cell) {
            return distance(body, cell.x(), cell.y(), cell.z()) <= 2;
        }

        default Depot surplus(String item) { return null; }

        default boolean needsLeveling() {
            return false;
        }

        /** Gives live sites the current worker position for reachable staging order. */
        default void observeWorker(Body body) {
        }

        /** Travel to a distant site before choosing an individual clearing target. */
        default boolean poolStone() { return false; }

        default boolean approachPlot(Body body) {
            return false;
        }

        /** Clears per-tick leveling claims so a second builder can take another cell. */
        default void resetLevelClaims() {
        }

        /** Handles real temporary access (fetch, build, climb, dismantle). */
        default boolean manageAccess(Body body, Depot depot) {
            return false;
        }

        /** Moves a live worker one stand aside when it is standing on the last clutter block. */
        default boolean stepAside(Body body) {
            return false;
        }

        /**
         * Normal construction may turn spare logs into planks. An in-place
         * upgrade has an exact bill containing both raw logs and planks; the
         * builder must not consume logs that are still needed as logs.
         */
        default boolean allowsPlankCrafting() {
            return true;
        }

        /** Logs still needed as posts on the current layer, before sawing surplus. */
        default int reservedLogs(String log) { return 0; }

        /** Still-open cells for the current plank species, up to one milling batch. */
        default int remainingPlanks() { return CRAFT_BATCH * 4; }

        default boolean requestsFinishedItems() { return false; }

        /**
         * A finished warehouse window is smelted from sand just like the hall's
         * own glass. With one worker the order is handled solo; with a helper
         * the crew must share the real kiln instead of asking for raw glass.
         */
        default boolean smeltsGlassBatch() { return requestsFinishedItems(); }

        default boolean glassInKiln() { return false; }

        default boolean lanternInKiln() { return false; }

        /** Do not abandon a reserved charcoal batch to fetch a newly available torch. */
        default boolean lanternBatchPending() { return lanternInKiln(); }

        default boolean waitingOnPlayer() {
            return false;
        }

        default Pos clutter() {
            return null;
        }

        default String clutterDrop() {
            return null;
        }

        default boolean digClutter() {
            return false;
        }

        default Pos hole() {
            return null;
        }

        /**
         * True when the worker can place fill into {@code hole} from the current
         * stand — live sites use true reach; offline defaults stay Chebyshev ≤2.
         */
        default boolean canFillFrom(Body body, Pos hole) {
            if (hole == null || body == null) {
                return false;
            }
            return distance(body, hole.x(), hole.y(), hole.z()) <= 2;
        }

        /** Climb out of a roadside ditch / pit before pathing across a gappy pad. */
        default boolean raiseToGrade(Body body) {
            return false;
        }

        default boolean fillHole() {
            return false;
        }

        default boolean fillHole(String itemId) {
            return fillHole();
        }

        default boolean obstructed() {
            return false;
        }

        default boolean cellLocked() {
            return false;
        }

        default String obstructionDrop() {
            return null;
        }

        default boolean digObstruction() {
            return false;
        }
    }

    /** A real world container used for fetch and haul between workers. */
    public interface Depot {
        int x();

        int y();

        int z();

        int count(String itemId);

        /** Removes up to requested from the body, inserts it, returns the amount stored. */
        int deposit(Body body, String itemId, int requested);

        /** Removes up to requested from the container, inserts it into the body, returns the amount moved. */
        int withdraw(Body body, String itemId, int requested);
    }

    public interface Grove {
        default void furnish(Body worker, McSettleSession session, String item) {
            worker.activity("等待工地木作");
        }
        Pos nearestWood(int x, int y, int z);

        default Pos timber(Body worker, String log) {
            return nearestWood(worker.x(), worker.y(), worker.z());
        }

        default boolean approachTimber(Body worker, Pos node) {
            if (distance(worker, node.x(), node.y(), node.z()) <= 2) return true;
            worker.moveTo(node.x(), node.y(), node.z());
            worker.activity("去砍树");
            return false;
        }

        default void gatherLoose(Body worker, String item) {
            worker.activity("缺少地表材料");
        }

        default void flowers(Body worker, McSettleSession session, String item) {
            gatherLoose(worker, item);
        }

        boolean chopWood(Pos pos);

        default boolean renewTimber(Body worker, McSettleSession session, Pos timber, String log) { return false; }

        /** Logical groves simulate one drop. Live groves insert actual loot themselves. */
        default boolean harvestLog(Body worker, Pos pos, String log) {
            if (!chopWood(pos)) return false;
            worker.give(log, 1);
            return true;
        }

        Pos nearestRock(int x, int y, int z);

        default void gatherRock(Body worker, McSettleSession session, String item) {
            worker.activity("等待采石工具");
        }

        default boolean hasMiningTool(Body worker) { return false; }
    }

    private NewTownBrain() {
    }

    public static void tick(boolean newTown, List<Body> people, List<Site> sites, Grove grove,
                            OwnerRegistry owners, McNeedLedger ledger, McSettleSession session,
                            String townKey) {
        tick(newTown, people, sites, grove, owners, ledger, session, townKey, null);
    }

    public static void tick(boolean newTown, List<Body> people, List<Site> sites, Grove grove,
                            OwnerRegistry owners, McNeedLedger ledger, McSettleSession session,
                            String townKey, Depot depot) {
        if (!newTown || people == null || people.isEmpty() || owners == null || ledger == null) {
            return;
        }
        for (Body body : people) {
            claim(owners, body.id(), townKey);
        }
        Site site = firstOpen(sites);
        if (site == null) {
            for (Body body : people) {
                body.activity("待命");
            }
            return;
        }
        if (ledger.stack().isEmpty()) {
            ledger.stack().pushWork(site.id(), null, 0L, 1L, 1_000_000L,
                    TaskStatus.RUNNING, 0L, Map.of(site.itemId(), Math.max(1, GATHER_BATCH)));
        }
        Body builder = firstJob(people, "builder");
        if (builder == null) {
            builder = people.get(0);
        }
        site.observeWorker(builder);
        if (site.approachPlot(builder)) {
            // Primary builder is still routing to the yard. Helpers already near
            // the pad (or holding fill) may clear/fill instead of idling.
            for (Body body : people) {
                if (body == builder) {
                    continue;
                }
                String job = body.job() == null ? "" : body.job();
                if ((job.contains("builder") || job.contains("hauler"))
                        && (site.clutter() != null || site.hole() != null)) {
                    site.observeWorker(body);
                    levelGround(body, site, grove, session);
                } else {
                    standBySite(body, "配合整地");
                }
            }
            working(ledger, people);
            return;
        }
        if (!site.needsLeveling() && site.manageAccess(builder, depot)) {
            working(ledger, people);
            return;
        }
        if (site.needsLeveling()) {
            site.resetLevelClaims();
            if (site.clutter() == null && site.hole() == null) {
                builder.activity(site.waitingOnPlayer() ? "礼让玩家" : "地面已平整");
            } else {
                levelGround(builder, site, grove, session);
            }
            for (Body body : people) {
                if (body == builder) {
                    continue;
                }
                String job = body.job() == null ? "" : body.job();
                if ((job.contains("builder") || job.contains("hauler"))
                        && (site.clutter() != null || site.hole() != null)) {
                    site.observeWorker(body);
                    levelGround(body, site, grove, session);
                } else {
                    standBySite(body, "配合整地");
                }
            }
            working(ledger, people);
            return;
        }
        // A carrier may already be delivering the boards. Milling every
        // worker's building logs in that case leaves the next roof posts short.
        if (site.allowsPlankCrafting() && site.itemId() != null && site.itemId().endsWith("_planks")
                && !site.alreadyBuilt() && !site.obstructed() && !site.cellLocked()
                && (depot == null || depot.count(site.itemId()) == 0)
                && people.stream().noneMatch(body -> body.count(site.itemId()) > 0)) {
            String log = logFor(site.itemId());
            boolean hall = depot != null && site.requestsFinishedItems();
            if (people.size() == 1 && hall) {
                int surplus = builder.count(log) + depot.count(log) - site.reservedLogs(log);
                // Reserved posts still count toward the gatherer's carry limit.
                // Bank a full batch before seeking more logs for boards.
                if (surplus <= 0 && builder.count(log) >= GATHER_BATCH && grove != null
                        && grove.timber(builder, log) != null && depositToDepot(session, builder, depot, log)) {
                    working(ledger, people);
                    return;
                }
                if (surplus > 0) surplus = Math.min(surplus, Math.ceilDiv(site.remainingPlanks(), 4));
                if (surplus > 0 && builder.count(log) == 0 && builder.roomFor(log) > 0) {
                    fetchExactFromDepot(session, builder, depot, log, Math.min(surplus, CRAFT_BATCH));
                    working(ledger, people);
                    return;
                }
                if (surplus > 0) craftPlanks(session, builder, site.itemId(), surplus);
            } else {
                int carried = people.stream().mapToInt(body -> body.count(log)).sum();
                // Post stock banked by a helper is part of the same course.
                // Reserve it once, across all hands and the physical chest.
                int spare = carried + (hall ? depot.count(log) : 0);
                if (spare > 0) spare -= site.reservedLogs(log);
                // One shared budget for the whole crew, including any chest withdrawal.
                if (hall && spare > 0) spare = Math.min(spare, Math.ceilDiv(site.remainingPlanks(), 4));
                if (hall && spare > 0 && carried == 0 && builder.roomFor(log) > 0) {
                    fetchExactFromDepot(session, builder, depot, log, Math.min(spare, CRAFT_BATCH));
                    working(ledger, people);
                    return;
                }
                for (Body body : people) {
                    if (spare <= 0) break;
                    spare -= craftPlanks(session, body, site.itemId(), spare);
                }
            }
        }
        if (depot != null) {
            haulThroughDepot(session, people, builder, site, grove, depot);
            working(ledger, people);
            return;
        }
        if (furniture(site.itemId()) && stairInput(site.itemId()) == null) {
            String item = site.itemId();
            // Clearing or acknowledging the current cell owns this tick.
            // Other workers must not request a second supply for it.
            if (site.alreadyBuilt() || site.obstructed() || builder.count(item) > 0) workSite(builder, site, session);
            else {
                Body carrier = people.stream().filter(b -> b.count(item) > 0).findFirst().orElse(null);
                if (carrier != null) handOff(session, carrier, builder, item);
                else {
                    Body maker = people.stream().filter(b -> b.roomFor(item) > 0)
                            .max(java.util.Comparator.comparingInt(b -> "minecraft:stonecutter".equals(item)
                                    ? cutterStock(b)
                                    : "minecraft:furnace".equals(item) ? b.count(COBBLE)
                                    : "minecraft:lectern".equals(item) ? bindingStock(b)
                                    : LANTERN.equals(item) ? 1000 * lanternIron(b)
                                    + b.count("minecraft:oak_planks") + 4 * b.count("minecraft:oak_log")
                                    : "minecraft:spruce_slab".equals(item) || "minecraft:spruce_planks".equals(item)
                                    ? 4 * b.count("minecraft:spruce_log") + b.count("minecraft:spruce_planks")
                                    : b.count("minecraft:oak_planks") + 4 * b.count("minecraft:oak_log"))).orElse(null);
                    if (maker == null) builder.activity("工地配件缺背包空间");
                    else if ("minecraft:lectern".equals(item) && shareBindingStock(session, people, maker)) {
                        maker.activity("接收装订材料");
                    }
                    else if ("minecraft:furnace".equals(item) && maker.count(COBBLE) < 8) {
                        Body donor = people.stream().filter(b -> b != maker && b.count(COBBLE) > 0).findFirst().orElse(null);
                        if (donor != null && maker.roomFor(COBBLE) > 0)
                            handOff(session, donor, maker, COBBLE, 8 - maker.count(COBBLE));
                        else gather(session, maker, grove, item);
                    } else gather(session, maker, grove, item);
                }
            }
            working(ledger, people);
            return;
        }
        if (stairInput(site.itemId()) != null && !site.alreadyBuilt() && !site.obstructed()) {
            String stair = site.itemId(), input = stairInput(stair);
            if (builder.count(stair) > 0) workSite(builder, site, session);
            else {
                Body carrier = people.stream().filter(b -> b.count(stair) > 0).findFirst().orElse(null);
                if (carrier != null) handOff(session, carrier, builder, stair);
                else {
                    Body maker = people.stream().filter(b -> b.roomFor(stair) >= 4)
                            .max(java.util.Comparator.comparingInt(b -> b.count(input))).orElse(null);
                    if (maker == null) builder.activity("楼梯成品缺背包空间");
                    else if (maker.count(input) >= 6) gather(session, maker, grove, stair);
                    else {
                        Body donor = people.stream().filter(b -> b != maker && b.count(input) > 0).findFirst().orElse(null);
                        if (donor != null && maker.roomFor(input) > 0) handOff(session, donor, maker, input, 6 - maker.count(input));
                        else if (craftPlanks(session, maker, input) == 0) gather(session, maker, grove, input);
                    }
                }
            }
            working(ledger, people);
            return;
        }
        if (COBBLE.equals(site.itemId()) && site.poolStone()) {
            Body supplier = people.stream().filter(b -> b.count(COBBLE) > 0).findFirst().orElse(null);
            if (builder.count(COBBLE) > 0 || site.alreadyBuilt() || site.obstructed()) {
                workSite(builder, site, session);
            } else if (supplier != null) {
                handOff(session, supplier, builder, COBBLE);
            } else {
                gather(session, builder, grove, COBBLE);
            }
            working(ledger, people);
            return;
        }
        if (site.alreadyBuilt() || site.obstructed() || builder.count(site.itemId()) > 0) {
            workSite(builder, site, session);
        }
        for (Body body : people) {
            if (body == builder && (site.obstructed() || builder.count(site.itemId()) > 0 || site.alreadyBuilt())) {
                continue;
            }
            // Direct raw materials stop gathering at 16. Waiting for 32 here
            // would strand a full collection batch while a source still exists.
            int batch = site.itemId().equals(rawFor(site.itemId())) ? GATHER_BATCH : HANDOFF_BATCH;
            if (body.count(site.itemId()) > 0
                    && (body.count(site.itemId()) >= batch || !moreMaterial(grove, body, site.itemId()))) {
                if (body != builder) {
                    handOff(session, body, builder, site.itemId());
                }
                continue;
            }
            String raw = rawFor(site.itemId());
            if (body.count(raw) < GATHER_BATCH && body.roomFor(raw) > 0) {
                gather(session, body, grove, site.itemId());
            } else {
                body.activity("材料够一批");
            }
        }
        working(ledger, people);
    }

    /** Every finished batch passes through the real site chest; the builder fetches from it. */
    private static void haulThroughDepot(McSettleSession session, List<Body> people, Body builder,
                                         Site site, Grove grove, Depot depot) {
        String item = site.itemId();
        int builderBefore = builder.count(item);
        // A whole window block is a furnace product. Only the original hall
        // depot and a warehouse with its own foundation chest have this supply
        // route. Keep solo orders on their single-worker path.
        if (GLASS.equals(item) && people.size() > 1 && grove != null && site.smeltsGlassBatch()
                && !site.cellLocked() && !site.alreadyBuilt() && !site.obstructed()
                && depot.count(item) == 0 && people.stream().noneMatch(b -> b.count(item) > 0)
                && site.surplus(item) == null) {
            Body smelter = people.stream().filter(b -> b != builder && b.roomFor(GLASS) >= GLASS_BATCH)
                    .max(java.util.Comparator.comparingInt(NewTownBrain::glassStock)).orElse(null);
            if (smelter != null) {
                // Before another trip to the beach, pool only the shortfall of one batch.
                // Recheck the current cell and the actual furnace on every handoff tick.
                String sand = "minecraft:sand";
                int need = GLASS_BATCH - smelter.count(sand);
                if (need > 0 && !site.glassInKiln()
                        && supplyBatch(session, people, smelter, depot, sand, need)) return;
                for (Body other : people) if (other != smelter)
                    waitForHandoff(other, depot, "等待工地玻璃出炉");
                grove.furnish(smelter, session, GLASS);
                return;
            }
        }
        if ("minecraft:spruce_log".equals(item) && depot.count(item) == 0 && !site.alreadyBuilt()
                && !site.obstructed() && people.stream().noneMatch(b -> b.count(item) > 0)
                && supplySpruce(session, people, builder, depot)) return;
        String pine = "minecraft:spruce_planks";
        Body cutter = null;
        if ("minecraft:glass_pane".equals(item) && builderBefore == 0 && depot.count(item) == 0
                && !site.alreadyBuilt() && !site.obstructed() && people.stream().noneMatch(b -> b.count(item) > 0)) {
            String fuel = "minecraft:oak_planks";
            cutter = people.stream().filter(b -> b != builder && b.roomFor(item) >= 16)
                    .max(java.util.Comparator.comparingInt(b -> Math.min(6, b.count("minecraft:glass")) * 20
                            + Math.min(6, b.count("minecraft:sand")) + Math.min(4, b.count(fuel)) * 2))
                    .orElse(null);
            if (cutter != null && cutter.count("minecraft:glass") + depot.count("minecraft:glass") < 6) {
                int missing = 4 - cutter.count(fuel) - depot.count(fuel);
                if (missing > 0 && builder.count(fuel) >= missing
                        && depositToDepot(session, builder, depot, fuel, false, missing)) return;
            }
        }
        if ("minecraft:spruce_slab".equals(item) && builderBefore == 0 && depot.count(item) == 0
                && !site.alreadyBuilt() && !site.obstructed() && people.stream().noneMatch(b -> b.count(item) > 0)) {
            cutter = people.stream().filter(b -> b != builder)
                    .max(java.util.Comparator.comparingInt(b -> b.count(pine))).orElse(null);
            int missing = 3 - depot.count(pine) - (cutter == null ? 0 : cutter.count(pine));
            if (cutter != null && missing > 0 && builder.count(pine) >= missing) {
                depositToDepot(session, builder, depot, pine, false, missing);
                return;
            }
            if (missing > 0) cutter = null;
        }
        if (cutter == null && (pine.equals(item) || "minecraft:spruce_slab".equals(item))) {
            cutter = people.stream().filter(b -> b != builder && b.roomFor(item) >= 4)
                    .max(java.util.Comparator.comparingInt(NewTownBrain::spruceStock)).orElse(null);
            String oak = "minecraft:oak_planks";
            if (cutter != null && builderBefore == 0 && depot.count(item) == 0 && !site.alreadyBuilt()
                    && !site.obstructed() && people.stream().noneMatch(b -> b.count(item) > 0)
                    && cutter.count("minecraft:spruce_log") == 0 && depot.count("minecraft:spruce_log") == 0
                    && supplyBatch(session, people, cutter, depot, oak, 8 - cutter.count(oak))) return;
        }
        if ("minecraft:torch".equals(item) && builderBefore == 0 && depot.count(item) == 0
                && !site.alreadyBuilt() && !site.obstructed() && people.stream().noneMatch(b -> b.count(item) > 0)) {
            String coal = "minecraft:charcoal";
            cutter = people.stream().filter(b -> b != builder && b.roomFor(item) >= 4)
                    .max(java.util.Comparator.comparingInt(b -> (b.count(coal) > 0 ? 4 : 0)
                            + (b.count("minecraft:stick") > 0 ? 2 : 0) + (b.count("minecraft:oak_log") > 0 ? 1 : 0)))
                    .orElse(null);
            if (cutter != null && cutter.count(coal) == 0 && depot.count(coal) == 0 && builder.count(coal) > 0
                    && depositToDepot(session, builder, depot, coal, false, 1)) return;
        }
        if (cutter != null && builderBefore == 0 && depot.count(item) == 0 && !site.alreadyBuilt()
                && !site.obstructed() && cutter.missingSticks(site.id()) > 0
                && people.stream().noneMatch(b -> b.count(item) > 0)
                && supplySticks(session, people, cutter, depot, cutter.missingSticks(site.id()))) return;
        if (cutter != null && builderBefore == 0 && depot.count(item) == 0 && !site.alreadyBuilt()
                && !site.obstructed() && cutter.needsBirchFuel(site.id())
                && people.stream().noneMatch(b -> b.count(item) > 0)
                && supplyBirch(session, people, cutter, depot)) return;
        if ("minecraft:flower_pot".equals(item) || "minecraft:grindstone".equals(item)) {
            boolean pot = "minecraft:flower_pot".equals(item);
            cutter = people.stream().filter(b -> b != builder && b.roomFor(item) > 0)
                    .max(java.util.Comparator.comparingInt((Body b) -> pot
                            ? b.count("minecraft:brick") * 4 + b.count("minecraft:clay_ball")
                            : b.count("minecraft:stone_slab") * 3 + b.count("minecraft:stone"))
                            .thenComparing(Body::id)).orElse(null);
            if (cutter != null && builderBefore == 0 && depot.count(item) == 0 && !site.alreadyBuilt()
                    && !site.obstructed() && people.stream().noneMatch(b -> b.count(item) > 0)) {
                String part = pot ? "minecraft:brick" : "minecraft:stone_slab";
                int shortfall = (pot ? 3 : 1) - cutter.count(part);
                if (supplyBatch(session, people, cutter, depot, part, shortfall)) return;
                if (pot && shortfall > 0 && supplyBatch(session, people, cutter, depot,
                        "minecraft:clay_ball", 3 - cutter.count("minecraft:clay_ball"))) return;
            }
        }
        if (LANTERN.equals(item)) {
            cutter = people.stream().filter(b -> b != builder && b.roomFor(item) > 0)
                    .max(java.util.Comparator.comparingInt((Body b) -> site.requestsFinishedItems() ? lanternIron(b) : 0)
                            .thenComparingInt(b -> b.count("minecraft:iron_ingot") * 9 + b.count("minecraft:iron_nugget"))
                            .thenComparing(Body::id)).orElse(null);
            if (cutter != null && builderBefore == 0 && depot.count(item) == 0 && !site.alreadyBuilt()
                    && !site.cellLocked() && !site.obstructed() && people.stream().noneMatch(b -> b.count(item) > 0)) {
                int nuggets = cutter.count("minecraft:iron_nugget");
                if (nuggets >= 8) {
                    // The maker may have all the iron while a builder has the torches.
                    // Route exactly one through the real chest before harvesting more fuel.
                    if (site.requestsFinishedItems() && cutter.count("minecraft:torch") == 0
                            && !site.lanternBatchPending()
                            && supplyBatch(session, people, cutter, depot, "minecraft:torch", 1)) return;
                } else if (cutter.count("minecraft:iron_ingot") == 0 && !site.lanternInKiln()) {
                    if (supplyBatch(session, people, cutter, depot, "minecraft:iron_nugget", 8 - nuggets)
                            || supplyBatch(session, people, cutter, depot, "minecraft:iron_ingot", 1)) return;
                    // A non-maker can still donate raw iron.
                    if (site.requestsFinishedItems() && cutter.count("minecraft:raw_iron") == 0
                            && supplyBatch(session, people, cutter, depot, "minecraft:raw_iron", 1)) return;
                }
            }
        }
        if (ANVIL.equals(item)) cutter = people.stream().filter(b -> b != builder && b.roomFor(item) > 0)
                .max(java.util.Comparator.comparingInt((Body b) -> b.count("minecraft:iron_block") * 9
                        + b.count("minecraft:iron_ingot")).thenComparing(Body::id)).orElse(null);
        if (RED_BED.equals(item) || WHITE_CARPET.equals(item)) cutter = people.stream().filter(b -> b != builder && b.roomFor(item) > 0)
                .min(java.util.Comparator.comparing(Body::id)).orElse(null);
        boolean bed = RED_BED.equals(item);
        boolean carpet = WHITE_CARPET.equals(item);
        String binder = feltBinder(bed ? RED_WOOL : carpet ? "minecraft:white_wool" : item);
        if (binder != null && builderBefore == 0 && depot.count(item) == 0
                && !site.alreadyBuilt() && !site.obstructed()
                && people.stream().noneMatch(b -> b.count(item) > 0)) {
            Body maker = bed || carpet ? cutter : gardener(people, builder, item, site);
            if (carpet && maker != null && maker.count("minecraft:white_wool") + depot.count("minecraft:white_wool") >= 2) maker = null;
            if (bed && maker != null && (maker.count(RED_WOOL) + depot.count(RED_WOOL) >= 3)) maker = null;
            if (maker != null && (bed || RED_WOOL.equals(item)) && maker.shortOfCompost()
                    && maker.count(POPPY) + depot.count(POPPY) == 0 && depot.count(SAPLING) == 0
                    && maker.count(SAPLING) <= 7) {
                for (Body donor : people) {
                    if (donor != maker && donor.count(SAPLING) > 7) {
                        depositToDepot(session, donor, depot, SAPLING, false, 1);
                        return;
                    }
                }
            }
            if (maker != null && (bed || RED_WOOL.equals(item)) && maker.needsComposterSlabs()
                    && maker.count(POPPY) + depot.count(POPPY) == 0) {
                String slab = "minecraft:oak_slab";
                int need = 7 - maker.count(slab) - depot.count(slab);
                if (need > 0) for (Body donor : people) {
                    if (donor != maker && donor.count(slab) > 0) {
                        depositToDepot(session, donor, depot, slab, false, need);
                        return;
                    }
                }
            }
            if (maker != null && maker.count(SAPLING) + depot.count(SAPLING) < 4) {
                int need = 4 - maker.count(SAPLING) - depot.count(SAPLING);
                for (Body donor : people) {
                    if (donor != maker && donor.count(SAPLING) > 1) {
                        depositToDepot(session, donor, depot, SAPLING, false, Math.min(need, donor.count(SAPLING) - 1));
                        return;
                    }
                }
            }
            if (maker != null && maker.count(binder) == 0 && depot.count(binder) == 0
                    && maker.count(SAPLING) + depot.count(SAPLING) >= 4) {
                for (Body donor : people) {
                    if (donor.count(binder) > 0) {
                        depositToDepot(session, donor, depot, binder, false, 1);
                        return;
                    }
                }
            }
            // A red felt batch needs a poppy, and a poppy needs bone meal. A
            // gardener holding only the four saplings cannot feed the site
            // composter for the surplus bone meal, so route a bone or bone meal
            // from a helper through the site chest before the gardener gives up.
            if (maker != null && (bed || RED_WOOL.equals(item))
                    && maker.count(POPPY) + depot.count(POPPY) == 0
                    && maker.count("minecraft:bone_meal") + maker.count("minecraft:bone")
                    + depot.count("minecraft:bone_meal") + depot.count("minecraft:bone") == 0) {
                for (String bone : List.of("minecraft:bone_meal", "minecraft:bone")) {
                    for (Body donor : people) {
                        if (donor != maker && donor.count(bone) > 0) {
                            depositToDepot(session, donor, depot, bone, false, 1);
                            return;
                        }
                    }
                }
            }
        }
        if (site.alreadyBuilt() || site.obstructed() || builderBefore > 0) {
            workSite(builder, site, session);
        } else if (people.size() == 1 && site.allowsPlankCrafting() && depot.count(item) == 0
                && (loose(item) || furniture(item) || nursery(item) || COBBLE.equals(item)
                || (!site.requestsFinishedItems() && GLASS.equals(item))
                || "minecraft:oak_planks".equals(item) || item.endsWith("_log"))) {
            // Without a helper the only worker (builder or leftover hauler)
            // must also source the next material — surface dirt/sand for turf,
            // furnace fittings such as smooth stone, warehouse window glass,
            // warehouse white/red felt (nursery), and the usual foundation
            // stones/boards. Hall solo glass still waits on the mayor chest so
            // the multi-crew kiln contract stays intact.
            if (builder.roomFor(item) < 1) builder.activity("背包已满");
            else if (COBBLE.equals(item) && (grove == null || !grove.hasMiningTool(builder)))
                builder.activity("等待圆石，或将可用的镐交给我");
            else if (GLASS.equals(item)) grove.furnish(builder, session, item);
            else gather(session, builder, grove, item);
            return;
        } else if (people.size() == 1 && site.requestsFinishedItems() && depot.count(item) == 0) {
            // Solo (others food-busy) must still tint spruce boards; waiting on
            // the mayor for ridge planks deadlocks 1119→1153 after kelp meals.
            if (("minecraft:spruce_planks".equals(item) || "minecraft:spruce_slab".equals(item)
                    || "minecraft:spruce_log".equals(item)) && grove != null) {
                gather(session, builder, grove, item);
                return;
            }
            builder.activity("等待工地箱补入 " + item.substring(item.indexOf(':') + 1));
            return;
        }
        boolean builderJustFinishedBatch = builderBefore > 0 && builder.count(item) == 0;
        Depot surplus = builderBefore == 0 && depot.count(item) == 0 && !site.alreadyBuilt() && !site.obstructed()
                ? site.surplus(item) : null;
        String transfer = item;
        if (surplus == null && "minecraft:oak_planks".equals(item) && builderBefore == 0
                && depot.count(item) == 0 && !site.alreadyBuilt() && !site.obstructed()) {
            transfer = logFor(item);
            surplus = site.surplus(transfer);
        }
        boolean singleSupplier = surplus != null || COBBLE.equals(item) || furniture(item) || nursery(item);
        Body bookCarrier = ("minecraft:lectern".equals(item) || "minecraft:bookshelf".equals(item)) ? people.stream()
                .filter(b -> b != builder && (b.count("minecraft:bookshelf") > 0 || b.count("minecraft:book") > 0
                        || b.count("minecraft:leather") > 0 || b.count("minecraft:paper") > 0 || b.count("minecraft:sugar_cane") > 0))
                .findFirst().orElse(null) : null;
        boolean assigned = singleSupplier && people.stream().anyMatch(b -> b != builder && b.count(item) > 0);
        Body gardener = nursery(item) ? gardener(people, builder, item, site) : null;
        // Only one helper makes the bundle. If the stick and sapling are
        // carried by different people, send one stick through the actual box.
        if (OAK_LEAVES.equals(item) && gardener != null && !assigned && builderBefore == 0
                && !site.alreadyBuilt() && !site.obstructed() && !site.cellLocked()
                && shareLeafStick(session, site, people, gardener, depot)) return;
        // Both flower recipes need bone meal when no wild plant is reachable.
        // Move spare saplings through the site chest only on the grower's request.
        if (wildflower(item) && gardener != null && gardener.shortOfCompost() && !assigned
                && builderBefore == 0 && depot.count(item) == 0 && !site.alreadyBuilt() && !site.obstructed()
                && depot.count(SAPLING) == 0 && gardener.count(SAPLING) <= 7 && gardener.roomFor(SAPLING) > 0
                && gardener.count("minecraft:bone_meal") + gardener.count("minecraft:bone")
                + depot.count("minecraft:bone_meal") + depot.count("minecraft:bone") == 0) {
            for (Body donor : people) {
                int spare = donor.count(SAPLING) - 7;
                if (donor != gardener && spare > 0
                        && depositToDepot(session, donor, depot, SAPLING, false, Math.min(8, spare))) return;
            }
            if (depot.count(WHEAT_SEEDS) == 0 && gardener.roomFor(WHEAT_SEEDS) > 0) {
                for (Body donor : people) {
                    if (donor == gardener) continue;
                    int spare = Math.min(sparePlotSeeds(site, gardener, donor), gardener.roomFor(WHEAT_SEEDS));
                    if (spare > 0 && depositToDepot(session, donor, depot, WHEAT_SEEDS, false,
                            Math.min(8, spare))) return;
                }
            }
            if (depot.count(WHEAT_SEEDS) == 0) {
                for (Body donor : people) {
                    int batch = nurserySaplings(site, gardener, donor);
                    if (batch > 0 && depositToDepot(session, donor, depot, SAPLING, false, batch)) return;
                }
            }
        }
        // Other workers keep gathering/crafting and hauling into the chest while the
        // builder consumes its current batch. This is what lets the builder run dry,
        // fetch a real batch, and continue without blocking the whole supply chain.
        for (Body body : people) {
            if (body == builder) {
                continue;
            }
            if (body.count(item) > 0) {
                depositToDepot(session, body, depot, item);
                continue;
            }
            // If the builder already has work or the real site chest holds the
            // requested material, helpers must not keep chopping extra wood.
            // They resume gathering only when both sources are empty.
            if (builder.count(item) > 0 || depot.count(item) > 0) {
                waitForHandoff(body, depot, "等待工地箱材料");
                continue;
            }
            // The builder may have placed the last block of this material on this
            // very tick. Pause helpers one tick so a supplied chest can restock for
            // the new target instead of racing off to salvage placed buildings.
            if (builderJustFinishedBatch) {
                waitForHandoff(body, depot, "等待下一批材料");
                continue;
            }
            if (surplus != null && (body.roomFor(transfer) <= 0 || body.roomFor(item) < (transfer.equals(item) ? 1 : 4))) continue;
            if (singleSupplier) {
                if (assigned || cutter != null && body != cutter
                        || bookCarrier != null && body != bookCarrier || gardener != null && body != gardener) {
                    waitForHandoff(body, depot, "等待材料交接");
                    continue;
                }
                assigned = true;
            }
            if (surplus != null) {
                if (!body.atDepot(surplus)) {
                    body.approachDepot(surplus);
                    body.activity("去大厅工地箱取余料");
                } else {
                    int limit = transfer.equals(item) ? GATHER_BATCH : Math.min(GATHER_BATCH / 4, body.roomFor(item) / 4);
                    int moved = fetchExactFromDepotAtReach(session, body, surplus, transfer, Math.min(limit, body.roomFor(transfer)));
                    if (moved > 0) body.activity("搬运大厅余料");
                }
                continue;
            }
            String raw = rawFor(item);
            if (body.count(raw) < GATHER_BATCH && body.roomFor(raw) > 0) {
                gather(session, body, grove, item);
            } else if (site.requestsFinishedItems() && item.endsWith("_planks") && raw.endsWith("_log")
                    && body.count(raw) >= GATHER_BATCH && !site.cellLocked() && !site.obstructed() && !site.alreadyBuilt()) {
                // A full batch of reserved posts must actually return to the
                // chest before the worker can gather the next log for boards.
                depositToDepot(session, body, depot, raw, false, GATHER_BATCH);
            } else {
                body.activity(body.count(raw) > 0 ? "带回原木" : "等待材料");
            }
        }
        if (builder.count(item) == 0 && depot.count(item) > 0) {
            fetchFromDepot(session, builder, depot, item);
        }
    }

    private static int glassStock(Body body) {
        int fuel = body.count("minecraft:oak_log") > 0 ? GLASS_FUEL
                : Math.min(GLASS_FUEL, body.count("minecraft:oak_planks"));
        return Math.min(GLASS_BATCH, body.count("minecraft:sand")) * (GLASS_FUEL + 1) + fuel;
    }

    /** Prefer the worker already holding the lantern's iron; raw ore ranks below ready metal. */
    static int lanternIron(Body body) {
        if (body.count("minecraft:iron_ingot") > 0 || body.count("minecraft:iron_nugget") >= 8) return 2;
        return body.count("minecraft:raw_iron") > 0 ? 1 : 0;
    }

    static boolean shareLeafStick(McSettleSession session, Site site, List<Body> people, Body maker, Depot depot) {
        if (depot == null || !site.requestsFinishedItems() || !OAK_LEAVES.equals(site.itemId())
                || maker.count(SAPLING) == 0 || maker.count(STICK) > 0 || maker.roomFor(STICK) == 0
                || depot.count(STICK) > 0 || depot.count(OAK_LEAVES) > 0
                || people.stream().anyMatch(b -> b.count(OAK_LEAVES) > 0)) return false;
        for (Body donor : people) {
            if (donor == maker || donor.count(STICK) == 0) continue;
            if (!donor.atDepot(depot)) {
                donor.approachDepot(depot);
                donor.activity("送一根木棍去工地箱扎枝叶");
                return true;
            }
            return depositToDepot(session, donor, depot, STICK, true, 1);
        }
        return false;
    }

    // A substitute can lose the gathering role while the usual grower
    // finishes tending wheat. Give it a landward goal instead of idling offshore.
    static void waitForHandoff(Body body, Depot depot, String reason) {
        if (body.inWater() && depot != null && !body.atDepot(depot)) {
            body.approachDepot(depot);
            body.activity("回岸等待工地交接");
        } else body.activity(reason);
    }

    static boolean supplySpruce(McSettleSession session, List<Body> people, Body builder, Depot depot) {
        String birch = "minecraft:birch_sapling", spruce = "minecraft:spruce_sapling";
        if (people.stream().anyMatch(b -> b != builder && b.count(spruce) > 0)) return false;
        var maker = people.stream().filter(b -> b != builder && b.seekingSpruce() && b.roomFor(spruce) >= 2)
                .max(java.util.Comparator.comparingInt(b -> b.count(SAPLING))).orElse(null);
        if (maker == null) return false;
        if (depot.count(spruce) > 0) {
            fetchExactFromDepot(session, maker, depot, spruce, 1);
            return true;
        }
        if (builder.count(spruce) > 0) return depositToDepot(session, builder, depot, spruce, false, 1);
        if (people.stream().anyMatch(b -> b != builder && b.count(SAPLING) >= 3 && b.count(birch) > 0
                        && b.roomFor(spruce) >= 2)) return false;
        int need = 3 - maker.count(SAPLING);
        if (need > 0) {
            if (maker.roomFor(SAPLING) < need || (maker.count(birch) == 0 && maker.roomFor(birch) == 0)
                    || depot.count(birch) == 0 && people.stream().noneMatch(b -> b.count(birch) > 0)
                    || depot.count(SAPLING) + people.stream().mapToInt(b -> b.count(SAPLING)).sum() < 3)
                return false;
            if (depot.count(SAPLING) > 0) {
                fetchExactFromDepot(session, maker, depot, SAPLING, Math.min(need, depot.count(SAPLING)));
                return true;
            }
            for (Body donor : people)
                if (donor != maker && donor.count(SAPLING) > 0)
                    return depositToDepot(session, donor, depot, SAPLING, false, need);
            return false;
        }
        if (maker.count(birch) != 0 || maker.roomFor(birch) == 0) return false;
        if (depot.count(birch) > 0) {
            fetchExactFromDepot(session, maker, depot, birch, 1);
            return true;
        }
        for (Body donor : people)
            if (donor != maker && donor.count(birch) > 0)
                return depositToDepot(session, donor, depot, birch, false, 1);
        return false;
    }

    static boolean depositToDepot(McSettleSession session, Body body, Depot depot, String item) {
        return depositToDepot(session, body, depot, item, false);
    }

    /** Multi-site caller already validated real interaction reach for this depot. */
    static boolean depositToDepotAtReach(McSettleSession session, Body body, Depot depot, String item) {
        return depositToDepot(session, body, depot, item, true);
    }

    private static boolean depositToDepot(McSettleSession session, Body body, Depot depot,
                                          String item, boolean atDepot) {
        return depositToDepot(session, body, depot, item, atDepot, HANDOFF_BATCH);
    }

    private static boolean depositToDepot(McSettleSession session, Body body, Depot depot,
                                          String item, boolean atDepot, int limit) {
        if (!atDepot && distance(body, depot.x(), depot.y(), depot.z()) > 2 && !body.atDepot(depot)) {
            body.approachDepot(depot);
            body.activity("搬运材料去工地箱");
            return true;
        }
        int amount = Math.min(body.count(item), limit);
        if (amount <= 0) {
            return false;
        }
        if (!settleTake(session, body, item, amount, "depot-in-" + body.id())) {
            body.activity("结算未扣料");
            return true;
        }
        int moved = depot.deposit(body, item, amount);
        if (moved < amount) {
            settleGive(session, body, item, amount - moved, "depot-refund-" + body.id());
        }
        body.activity(moved > 0 ? "存入工地箱" : "工地箱已满");
        return true;
    }

    private static boolean storeSpare(McSettleSession session, Body body, Depot depot, String item) {
        if (body.roomFor(item) == 0 && depot.count(item) > 0) {
            for (String spare : List.of(COBBLE, "minecraft:gravel", "minecraft:sand", DIRT, "minecraft:oak_planks", "minecraft:spruce_planks")) {
                if (!spare.equals(item) && body.count(spare) > 0) {
                    body.activity("腾出背包取料");
                    return depositToDepot(session, body, depot, spare, true, 64);
                }
            }
        }
        return false;
    }

    static boolean fetchFromDepot(McSettleSession session, Body body, Depot depot, String item) {
        if (distance(body, depot.x(), depot.y(), depot.z()) > 2 && !body.atDepot(depot)) {
            body.approachDepot(depot);
            body.activity("去工地箱取料");
            return true;
        }
        if (storeSpare(session, body, depot, item)) return true;
        int amount = Math.min(depot.count(item), HANDOFF_BATCH);
        if (amount <= 0) {
            return false;
        }
        int moved = depot.withdraw(body, item, amount);
        if (moved <= 0) {
            body.activity("工地箱取不出");
            return true;
        }
        if (!settleGive(session, body, item, moved, "depot-out-" + body.id())) {
            int returned = depot.deposit(body, item, moved);
            if (returned < moved) {
                body.give(item, moved - returned);
            }
            body.activity("结算未入账");
            return true;
        }
        body.activity("从工地箱取料");
        return true;
    }

    /** Moves exactly the requested count from the real site chest into one crew builder. */
    static int fetchExactFromDepot(McSettleSession session, Body body, Depot depot, String item, int requested) {
        return fetchExactFromDepot(session, body, depot, item, requested, false);
    }

    /** Multi-site caller already validated real interaction reach for this depot. */
    static int fetchExactFromDepotAtReach(McSettleSession session, Body body, Depot depot,
                                           String item, int requested) {
        return fetchExactFromDepot(session, body, depot, item, requested, true);
    }

    private static int fetchExactFromDepot(McSettleSession session, Body body, Depot depot,
                                           String item, int requested, boolean atDepot) {
        if (body == null || depot == null || item == null || item.isBlank() || requested <= 0) {
            return 0;
        }
        if (!atDepot && distance(body, depot.x(), depot.y(), depot.z()) > 2 && !body.atDepot(depot)) {
            body.approachDepot(depot);
            body.activity("去工地箱取料");
            return 0;
        }
        if (storeSpare(session, body, depot, item)) return 0;
        int amount = Math.min(requested, depot.count(item));
        if (amount <= 0) {
            return 0;
        }
        int moved = depot.withdraw(body, item, amount);
        if (moved <= 0) {
            body.activity("工地箱取不出");
            return 0;
        }
        if (!settleGive(session, body, item, moved, "crew-fetch-" + body.id())) {
            int returned = depot.deposit(body, item, moved);
            if (returned < moved) {
                body.give(item, moved - returned);
            }
            body.activity("结算未入账");
            return 0;
        }
        body.activity("从工地箱取料");
        return moved;
    }

    private static void levelGround(Body body, Site site, Grove grove, McSettleSession session) {
        Pos clutter = site.clutter();
        if (clutter != null) {
            if (clutter.x() == body.x() && clutter.z() == body.z() && clutter.y() == body.y() - 1
                    && site.stepAside(body)) {
                body.activity("让开整地站位");
                return;
            }
            if (site.cellLocked()) {
                body.activity("礼让玩家");
                return;
            }
            String drop = site.clutterDrop();
            if ((body.nearlyFull() || drop != null && body.roomFor(drop) <= 0) && body.relieveCargo()) {
                return;
            }
            if (!site.canClear(body, clutter)) {
                body.moveTo(clutter.x(), clutter.y(), clutter.z());
                body.activity("去整地");
                return;
            }
            if (drop != null && body.roomFor(drop) <= 0) {
                if (body.relieveCargo()) {
                    return;
                }
                body.activity("背包已满");
                return;
            }
            if (!site.digClutter()) {
                body.activity("这里挖不开");
                return;
            }
            keep(session, body, drop, "level");
            body.activity("清理地面");
            return;
        }
        Pos hole = site.hole();
        if (hole == null) {
            body.activity("地面已平整");
            return;
        }
        if (hole.x() == body.x() && hole.z() == body.z() && site.stepAside(body)) {
            body.activity("让开填坑站位");
            return;
        }
        String fill = body.count(DIRT) > 0 ? DIRT
                : body.count(COBBLE) > 0 ? COBBLE
                : body.count("minecraft:coarse_dirt") > 0 ? "minecraft:coarse_dirt"
                : body.count("minecraft:grass_block") > 0 ? "minecraft:grass_block"
                : null;
        if (fill == null) {
            if ((body.nearlyFull() || body.roomFor(DIRT) <= 0) && body.relieveCargo()) {
                return;
            }
            gather(session, body, grove, DIRT);
            return;
        }
        // Prefer true reach over a Chebyshev ≤2 gate. Farm pad holes are often
        // 3–4 blocks from the yard entrance — inside CitizenBlocks.REACH — and
        // forcing a walk into the gappy interior used to stall forever.
        if (!site.canFillFrom(body, hole)) {
            // Only climb when the worker is deeper than the hole itself. A
            // roadside ditch at the same Y used to loop forever on raiseToGrade
            // and starve edge filling that was already reducing gaps.
            if (body.y() < hole.y() && site.raiseToGrade(body)) {
                body.activity("离开填坑低处");
                return;
            }
            // Aim at the grade above the hole so pathing can stand beside it;
            // moveTo still special-cases open air when the pad is gappy.
            body.moveTo(hole.x(), hole.y() + 1, hole.z());
            body.activity("去填坑");
            return;
        }
        if (!settleTake(session, body, fill, 1, "fill-" + body.id()) || !body.take(fill, 1)) {
            body.activity("结算未扣料");
            return;
        }
        if (!site.fillHole(fill)) {
            body.give(fill, 1);
            settleGive(session, body, fill, 1, "fill-back");
            body.activity("坑填不上");
            return;
        }
        body.activity("填平地基");
    }

    static void workSite(Body body, Site site, McSettleSession session) {
        if (site.obstructed()) {
            if (site.cellLocked()) {
                body.activity("这一格玩家占用");
                return;
            }
            if (!site.canClear(body, new Pos(site.x(), site.y(), site.z()))) {
                body.moveTo(site.x(), site.y(), site.z());
                body.activity("去清阻挡");
                return;
            }
            String drop = site.obstructionDrop();
            if (!site.digObstruction()) {
                body.activity("这一格放不下去");
                return;
            }
            keep(session, body, drop, "clear");
            body.activity("挖掉阻挡");
            return;
        }
        if (site.alreadyBuilt()) {
            site.complete();
            body.activity("核对已有方块");
            return;
        }
        if (!site.inReach(body)) {
            body.moveTo(site.x(), site.y(), site.z());
            body.activity("赶往工地");
            return;
        }
        if (body.count(site.itemId()) <= 0 || session == null) {
            body.activity("等待材料");
            return;
        }
        if (!settleTake(session, body, site.itemId(), 1, "build-" + site.id()) || !body.take(site.itemId(), 1)) {
            body.activity("结算未扣料");
            return;
        }
        boolean irrigation = "minecraft:water_bucket".equals(site.itemId());
        if (!site.complete()) {
            body.give(site.itemId(), 1);
            settleGive(session, body, site.itemId(), 1, "build-back");
            body.activity("这一格放不下去");
            return;
        }
        if (irrigation) {
            // Only a paid, successful pour returns its container.
            body.give("minecraft:bucket", 1);
            settleGive(session, body, "minecraft:bucket", 1, "irrigation-bucket");
        }
        body.activity("砌筑");
    }

    private static final String GRAVEL = "minecraft:gravel";
    private static final String COARSE = "minecraft:coarse_dirt";

    private static void coarseDirt(McSettleSession session, Body body, Grove grove) {
        if (body.roomFor(COARSE) < 4) {
            body.activity("缺少砂土存放空间");
            return;
        }
        for (String ingredient : List.of(DIRT, GRAVEL)) {
            if (body.count(ingredient) < 2) {
                if (body.roomFor(ingredient) > 0) grove.gatherLoose(body, ingredient);
                else body.activity("背包已满");
                return;
            }
        }
        // Vanilla 2x2 recipe. Roll back earlier inputs if settlement fails.
        if (!debitPair(session, body, DIRT)) return;
        if (!debitPair(session, body, GRAVEL)) {
            restorePair(session, body, DIRT);
            return;
        }
        if (!settleGive(session, body, COARSE, 4, "coarse-out-" + body.id())) {
            restorePair(session, body, GRAVEL);
            restorePair(session, body, DIRT);
            return;
        }
        body.give(COARSE, 4);
        body.activity("合成砂土");
    }

    private static boolean debitPair(McSettleSession session, Body body, String item) {
        if (!settleTake(session, body, item, 2, "coarse-in-" + body.id())) return false;
        if (body.take(item, 2)) return true;
        settleGive(session, body, item, 2, "coarse-cancel-" + body.id());
        return false;
    }

    private static void restorePair(McSettleSession session, Body body, String item) {
        body.give(item, 2);
        settleGive(session, body, item, 2, "coarse-back-" + body.id());
    }

    static boolean supplySticks(McSettleSession session, List<Body> people, Body maker, Depot depot, int need) {
        return depot.count("minecraft:charcoal") == 0 && maker.count("minecraft:charcoal") == 0
                && supplyBatch(session, people, maker, depot, "minecraft:stick", need);
    }

    static boolean supplyBatch(McSettleSession session, List<Body> people, Body maker, Depot depot, String item, int need) {
        if (need <= 0 || maker.roomFor(item) < need) return false;
        int stock = depot.count(item);
        if (stock + people.stream().filter(b -> b != maker).mapToInt(b -> b.count(item)).sum() < need) return false;
        if (stock > 0) {
            fetchExactFromDepot(session, maker, depot, item, Math.min(stock, need));
            return true;
        }
        for (Body donor : people)
            if (donor != maker && donor.count(item) > 0)
                return depositToDepot(session, donor, depot, item, false, need);
        return false;
    }

    static boolean supplyBirch(McSettleSession session, List<Body> people, Body maker, Depot depot) {
        String birch = "minecraft:birch_log";
        if (maker.count(birch) > 0 || maker.roomFor(birch) == 0 || depot.count(birch) > 0
                || maker.count("minecraft:oak_log") > 0 || maker.count("minecraft:charcoal") > 0
                || depot.count("minecraft:charcoal") > 0) return false;
        for (Body donor : people)
            if (donor != maker && donor.count(birch) > 0)
                return depositToDepot(session, donor, depot, birch, false, 1);
        return false;
    }

    static int cutterStock(Body worker) {
        return Math.min(3, worker.count("minecraft:stone")) * 16
                + Math.min(1, worker.count("minecraft:iron_ingot")) * 8
                + Math.min(3, worker.count(COBBLE))
                + Math.min(2, worker.count("minecraft:oak_planks") + 4 * worker.count("minecraft:oak_log"));
    }

    static int spruceStock(Body worker) {
        if (worker.count("minecraft:spruce_log") > 0) return 32;
        return Math.min(8, worker.count("minecraft:oak_planks"))
                + (worker.count("minecraft:charcoal") > 0 ? 16 : 0)
                + Math.min(2, worker.count("minecraft:oak_log"));
    }

    static int stickFuel(int ticks, int burn, int available) {
        if (ticks <= 0 || burn <= 0) return 0;
        int need = 1 + (ticks - 1) / burn;
        return need <= available && need <= 64 ? need : 0;
    }

    static boolean consumeForSite(McSettleSession session, Body worker, String input, int cost,
                                  java.util.function.BooleanSupplier place) {
        if (!settleTake(session, worker, input, cost, "site-kit-" + worker.id())) return false;
        if (worker.take(input, cost)) {
            if (place.getAsBoolean()) return true;
            worker.give(input, cost);
        }
        settleGive(session, worker, input, cost, "site-kit-refund-" + worker.id());
        return false;
    }

    static boolean craftBatch(McSettleSession session, Body worker, Map<String, Integer> costs,
                              String output, int count) {
        if (costs.isEmpty() || count < 1 || worker.roomFor(output) < count) return false;
        java.util.function.BooleanSupplier commit = () -> settleGive(session, worker, output, count, "site-recipe");
        for (var cost : costs.entrySet()) {
            if (cost.getValue() <= 0 || worker.count(cost.getKey()) < cost.getValue()) return false;
            var next = commit;
            commit = () -> consumeForSite(session, worker, cost.getKey(), cost.getValue(), next);
        }
        if (!commit.getAsBoolean()) return false;
        worker.give(output, count);
        return true;
    }

    private static void gather(McSettleSession session, Body body, Grove grove, String item) {
        if (grove == null) {
            body.activity("寻找材料");
            return;
        }
        if (furniture(item)) {
            grove.furnish(body, session, item);
            return;
        }
        if (COARSE.equals(item)) {
            coarseDirt(session, body, grove);
            return;
        }
        if (nursery(item)) {
            grove.flowers(body, session, item);
            return;
        }
        if (loose(item)) {
            grove.gatherLoose(body, item);
            return;
        }
        if (isRock(item)) {
            grove.gatherRock(body, session, item);
            return;
        }
        String got = logFor(item);
        if (!item.equals(got) && !item.endsWith("_planks")) {
            body.activity("工地箱待补材料 " + item);
            return;
        }
        int chops = 0;
        while (body.count(got) < GATHER_BATCH && body.roomFor(got) > 0) {
            Pos node = grove.timber(body, got);
            if (body.count(got) == 0 && grove.renewTimber(body, session, node, got)) return;
            if (node == null) {
                break;
            }
            if (!grove.approachTimber(body, node)) return;
            boolean broke = grove.harvestLog(body, node, got);
            if (!broke) {
                if (chops == 0) {
                    body.activity("采集点被占");
                }
                break;
            }
            chops++;
        }
        if (chops > 0) {
            body.activity("砍到原木");
            return;
        }
        if (body.count(got) <= 0) {
            body.activity("附近没有树");
        }
    }

    private static void handOff(McSettleSession session, Body from, Body to, String item) {
        handOff(session, from, to, item, HANDOFF_BATCH);
    }

    private static void handOff(McSettleSession session, Body from, Body to, String item, int limit) {
        if (distance(from, to.x(), to.y(), to.z()) > 2) {
            from.approachRecipient(to);
            from.activity("把材料交给工匠");
            to.activity("等材料");
            return;
        }
        int amount = Math.min(from.count(item), limit);
        amount = Math.min(amount, to.roomFor(item));
        if (amount <= 0) {
            return;
        }
        if (!settleTake(session, from, item, amount, "hand-" + from.id()) || !from.take(item, amount)) {
            from.activity("结算未扣料");
            return;
        }
        if (!settleGive(session, to, item, amount, "hand-to-" + to.id())) {
            from.give(item, amount);
            settleGive(session, from, item, amount, "hand-back-" + from.id());
            from.activity("交接失败");
            return;
        }
        to.give(item, amount);
        from.activity("交出一批材料");
        to.activity("拿到一批材料");
    }

    private static int craftPlanks(McSettleSession session, Body body, String planks) {
        return craftPlanks(session, body, planks, CRAFT_BATCH);
    }

    private static int craftPlanks(McSettleSession session, Body body, String planks, int available) {
        if (planks == null || !planks.endsWith("_planks")) {
            return 0;
        }
        String log = logFor(planks);
        int batches = Math.min(body.count(log), Math.min(available, CRAFT_BATCH));
        batches = Math.min(batches, body.roomFor(planks) / 4);
        if (batches <= 0) {
            return 0;
        }
        if (!settleTake(session, body, log, batches, "craft-in-" + body.id()) || !body.take(log, batches)) {
            return 0;
        }
        int made = batches * 4;
        if (!settleGive(session, body, planks, made, "craft-out-" + body.id())) {
            body.give(log, batches);
            settleGive(session, body, log, batches, "craft-back-" + body.id());
            return 0;
        }
        body.give(planks, made);
        body.activity("合成木板");
        return batches;
    }

    private static void keep(McSettleSession session, Body body, String item, String source) {
        if (item == null || item.isBlank()) {
            return;
        }
        body.give(item, 1);
        settleGive(session, body, item, 1, source + "-" + body.id());
    }

    static boolean settleTake(McSettleSession session, Body body, String item, int count, String source) {
        if (session == null || body == null || item == null || count <= 0 || body.count(item) < count) {
            return false;
        }
        ensureBackpack(session, body.id());
        try {
            int port = session.service().backpack(body.id()).quantity(item);
            int real = body.count(item);
            if (real > port && !settleGive(session, body, item, real - port, source + "-mirror")) {
                return false;
            }
            int before = session.service().backpack(body.id()).quantity(item);
            TransactionResult debit = session.debit(true, true, lease(body.id()),
                    source + "-" + System.nanoTime(), item, count);
            int after = session.service().backpack(body.id()).quantity(item);
            return debit.status() == TransactionResult.Status.COMMITTED && before - after >= count;
        } catch (RuntimeException failure) {
            return false;
        }
    }

    static boolean settleGive(McSettleSession session, Body body, String item, int count, String source) {
        if (session == null || body == null || item == null || item.isBlank() || count <= 0) {
            return false;
        }
        ensureBackpack(session, body.id());
        try {
            Provenance provenance = new Provenance(
                    source + "-" + System.nanoTime(),
                    Provenance.SourceKind.GATHER, "town-work-" + body.id(),
                    item, count, session.clock().now(), source);
            TransactionResult credit = session.credit(true, true, lease(body.id()), provenance,
                    source + "-op-" + System.nanoTime());
            return credit.status() == TransactionResult.Status.COMMITTED;
        } catch (RuntimeException failure) {
            return false;
        }
    }

    private static void ensureBackpack(McSettleSession session, String id) {
        try {
            session.service().backpack(id);
        } catch (IllegalArgumentException missing) {
            session.bindBackpack(id, 576, Map.of());
            session.lease(lease(id));
        }
    }

    private static ClaimToken lease(String id) {
        return new ClaimToken("town-work-" + id, id, 1L, 0L, 1_000_000_000L, ControlMode.NEW);
    }

    static void claim(OwnerRegistry owners, String citizenId, String townKey) {
        try {
            owners.acquireCitizen(citizenId, "new-town-" + townKey, ControlMode.NEW, 0L, "new town tick");
        } catch (RuntimeException ignored) {
            // Already leased to this town, or another system still holds them.
        }
    }

    // Only used for bystanders. A jobless resident with no assigned action must
    // not be marked busy by CitizenGathering just because a site exists.
    static void standBySite(Body body, String activity) {
        String job = body.job();
        body.activity(job == null || job.isBlank() ? "待命" : activity);
    }

    private static void working(McNeedLedger ledger, List<Body> people) {
        for (Body body : people) {
            ledger.noteWorker(body.id());
        }
    }

    private static boolean moreMaterial(Grove grove, Body body, String item) {
        if (grove == null) {
            return false;
        }
        if (loose(item) || COARSE.equals(item) || isRock(item) || furniture(item) || needsExternalSupply(item)) return false;
        Pos node = grove.timber(body, logFor(item));
        return node != null;
    }

    private static Site firstOpen(List<Site> sites) {
        if (sites == null) {
            return null;
        }
        for (Site site : sites) {
            if (site != null && site.itemId() != null && !site.itemId().isBlank()) {
                return site;
            }
        }
        return null;
    }

    private static Body firstJob(List<Body> people, String token) {
        if (token == null) {
            return null;
        }
        for (Body body : people) {
            String job = body.job() == null ? "" : body.job();
            if (job.contains(token)) {
                return body;
            }
        }
        return null;
    }

    private static boolean isRock(String item) {
        return item != null && (item.contains("cobble") || item.contains("stone") || item.contains("deepslate"));
    }

    static boolean loose(String item) {
        return "minecraft:gravel".equals(item) || "minecraft:sand".equals(item) || DIRT.equals(item) || wildflower(item);
    }

    static final String LANTERN = "minecraft:lantern";
    static final String ANVIL = "minecraft:anvil";
    static final String WHITE_CARPET = "minecraft:white_carpet";
    static final String RED_BED = "minecraft:red_bed";
    static final String RED_WOOL = "minecraft:red_wool", POPPY = "minecraft:poppy", SAPLING = "minecraft:oak_sapling";
    static final String WHEAT_SEEDS = "minecraft:wheat_seeds";
    static final String OAK_LEAVES = "minecraft:oak_leaves", STICK = "minecraft:stick";

    static boolean canPrune(boolean persistent, int distance, boolean openBelow, boolean dry) {
        // R339: after hall saplings were spent on warehouse felt, fibre gathering
        // found no leaf with distance>=3 and open air below inside the town
        // radius, while plenty of distance-2 canopy edges remained. Allow the
        // outer two rings so solo felt can keep recovering oak saplings.
        return !persistent && distance >= 2 && openBelow && dry;
    }

    static boolean surplusApples(int count, int hunger) {
        return count > 6 && hunger >= 60;
    }

    static int seedReserve(int planted) {
        return 4 - Math.clamp(planted, 0, 3);
    }

    // A hauler can be the only helper with the saplings for the next flower.
    // It must not reserve a second nursery for the planter's existing wheat.
    static int compostSeedReserve(String site, Body worker, Body planter) {
        int own = worker.liveCrops(site);
        if (own == 0 && planter != null && planter != worker
                && ("civitas:hauler".equals(worker.job()) || "hauler".equals(worker.job()))
                && planter.count(WHEAT_SEEDS) >= 1 && planter.liveCrops(site) == 3) return 1;
        return seedReserve(own);
    }

    static int sparePlotSeeds(Site site, Body gardener, Body donor) {
        if (donor == gardener || donor.count(WHEAT_SEEDS) <= 1) return 0;
        int crops = donor.liveCrops(site.id());
        if (crops > 0) return Math.max(0, donor.count(WHEAT_SEEDS) - seedReserve(crops));
        // A hauler does not need to reserve the same three planting slots
        // again. Keep a spare seed in each backpack and recheck on arrival.
        if (!site.requestsFinishedItems() || !("civitas:hauler".equals(donor.job()) || "hauler".equals(donor.job()))
                || gardener.liveCrops(site.id()) != 3 || gardener.count(WHEAT_SEEDS) != 1) return 0;
        return Math.max(0, donor.count(WHEAT_SEEDS) - 1);
    }

    // When the plot has a full stand and all spare grain is exhausted, a
    // dedicated hauler can pool a small batch with the grower's four saplings.
    // Keep two on the hauler (a full poppy recipe) and only send a batch that
    // will leave at least one compostable item above the grower's reserve.
    static int nurserySaplings(Site site, Body gardener, Body donor) {
        if (donor == gardener || !("civitas:hauler".equals(donor.job()) || "hauler".equals(donor.job()))
                || !site.requestsFinishedItems() || !wildflower(site.itemId()) || !gardener.shortOfCompost()
                || donor.count(WHEAT_SEEDS) != 1 || gardener.count(WHEAT_SEEDS) != 1
                || donor.hasSiteCompost(site.id()) || gardener.hasSiteCompost(site.id())
                || donor.count("minecraft:bone_meal") + donor.count("minecraft:bone") > 0
                || donor.liveCrops(site.id()) != 0 || gardener.liveCrops(site.id()) != 3) return 0;
        int stock = gardener.count(SAPLING);
        if (stock < 2 || stock > 4) return 0;
        int batch = Math.min(donor.count(SAPLING) - 2, Math.min(gardener.roomFor(SAPLING), 7 - stock));
        return stock + batch > 4 ? batch : 0;
    }

    static Body gardener(List<Body> people, Body builder, String item, Site site) {
        if (RED_WOOL.equals(item)) {
            return people.stream().filter(b -> b != builder)
                    .max(java.util.Comparator.comparingInt((Body b) -> flowerScore(b, item))
                            .thenComparingInt(b -> Math.min(1, b.count("minecraft:bone_meal") + b.count("minecraft:bone")))
                            .thenComparingInt(b -> b.count("minecraft:composter"))
                            .thenComparingInt(b -> Math.max(0, b.count("minecraft:apple") - 6))
                            .thenComparingInt(b -> Math.min(7, b.count("minecraft:oak_slab")))
                            .thenComparingInt(b -> Math.min(20, b.count(SAPLING)))).orElse(null);
        }
        var order = java.util.Comparator.comparingInt((Body b) -> flowerScore(b, item));
        if (wildflower(item) && site.requestsFinishedItems()) {
            // A worker returning with marked compost supplies finishes that delivery.
            // Otherwise, equally equipped workers should use the live plot
            // before sending the hauler out to forage again.
            order = order.thenComparingInt(b -> b.hasSiteCompost(site.id()) ? 2
                    : b.count(WHEAT_SEEDS) > 0 && b.liveCrops(site.id()) == 3 ? 1 : 0);
        }
        return people.stream().filter(b -> b != builder).max(order).orElse(null);
    }

    static String feltBinder(String item) {
        return RED_WOOL.equals(item) ? POPPY : "minecraft:white_wool".equals(item) ? "minecraft:stick" : null;
    }

    private static boolean nursery(String item) {
        return wildflower(item) || OAK_LEAVES.equals(item) || feltBinder(item) != null;
    }

    static int flowerScore(Body body, String item) {
        if (feltBinder(item) != null) return Math.min(4, body.count(SAPLING)) * 2 + Math.min(1, body.count(feltBinder(item)));
        if (OAK_LEAVES.equals(item)) return (body.count(SAPLING) > 0 ? 4 : 0)
                + (body.count(STICK) > 0 ? 2 : 0) + Math.min(1, body.count(SAPLING) / 8);
        int n = "minecraft:poppy".equals(item) ? 2 : 1;
        return (body.count("minecraft:oak_sapling") >= n ? 4 : 0)
                + (body.count("minecraft:bone_meal") > 0 ? 2 : body.count("minecraft:bone") > 0 ? 1 : 0);
    }

    static boolean wildflower(String item) {
        return "minecraft:poppy".equals(item) || "minecraft:dandelion".equals(item);
    }

    private static int bindingStock(Body body) {
        return 10000 * body.count("minecraft:bookshelf") + 1000 * body.count("minecraft:book")
                + 10 * Math.min(3, body.count("minecraft:leather")) + Math.min(9, body.count("minecraft:paper"));
    }

    private static boolean shareBindingStock(McSettleSession session, List<Body> people, Body maker) {
        if (maker.count("minecraft:bookshelf") > 0) return false;
        int books = 3 - maker.count("minecraft:book");
        if (books <= 0) return false;
        for (String item : List.of("minecraft:book", "minecraft:leather", "minecraft:paper")) {
            int need = switch (item) {
                case "minecraft:book" -> books;
                case "minecraft:leather" -> books - maker.count(item);
                default -> 3 * books - maker.count(item);
            };
            if (need <= 0 || maker.roomFor(item) <= 0) continue;
            for (Body other : people) if (other != maker && other.count(item) > 0) {
                handOff(session, other, maker, item, Math.min(need, maker.roomFor(item)));
                return true;
            }
        }
        return false;
    }

    static boolean furniture(String item) {
        return ANVIL.equals(item) || WHITE_CARPET.equals(item) || RED_BED.equals(item) || "minecraft:crafting_table".equals(item) || "minecraft:chest".equals(item)
                || "minecraft:barrel".equals(item) || "minecraft:lectern".equals(item) || "minecraft:bookshelf".equals(item)
                || "minecraft:furnace".equals(item) || "minecraft:spruce_slab".equals(item)
                || "minecraft:spruce_planks".equals(item) || "minecraft:water_bucket".equals(item)
                || fittings(item);
    }

    static String stairInput(String item) {
        if ("minecraft:cobblestone_stairs".equals(item)) return COBBLE;
        return "minecraft:oak_stairs".equals(item) ? "minecraft:oak_planks" : null;
    }

    static boolean fittings(String item) {
        if (LANTERN.equals(item) || "minecraft:stonecutter".equals(item) || "minecraft:flower_pot".equals(item)
                || "minecraft:grindstone".equals(item) || "minecraft:stone_slab".equals(item)) return true;
        if (stairInput(item) != null || "minecraft:oak_slab".equals(item)) return true;
        if ("minecraft:glass_pane".equals(item)) return true;
        if ("minecraft:stone_bricks".equals(item) || "minecraft:stone_brick_slab".equals(item) || "minecraft:smooth_stone".equals(item)) return true;
        return "minecraft:oak_door".equals(item) || "minecraft:oak_fence".equals(item)
                || "minecraft:campfire".equals(item) || "minecraft:torch".equals(item);
    }

    static boolean needsExternalSupply(String item) {
        if (item == null || loose(item) || nursery(item) || furniture(item) || COARSE.equals(item)
                || item.endsWith("_planks") || item.equals(logFor(item))) return false;
        return !isRock(item) || !COBBLE.equals(item);
    }

    private static String rawFor(String item) {
        if (loose(item) || COARSE.equals(item) || furniture(item) || nursery(item)) return item;
        return isRock(item) ? COBBLE : logFor(item);
    }

    static String logFor(String item) {
        if (item == null) {
            return "minecraft:oak_log";
        }
        if (item.endsWith("_planks")) {
            String wood = item.substring(0, item.length() - "_planks".length());
            if (wood.endsWith("crimson") || wood.endsWith("warped")) {
                return wood + "_stem";
            }
            return wood + "_log";
        }
        if (item.endsWith("_log") || item.endsWith("_stem")) {
            return item;
        }
        return "minecraft:oak_log";
    }

    private static int distance(Body body, int x, int y, int z) {
        return Math.max(Math.abs(body.x() - x), Math.max(Math.abs(body.y() - y), Math.abs(body.z() - z)));
    }
}
