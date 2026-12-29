package com.civitas;

import com.civitas.entity.CitizenEntity;
import com.civitas.entity.CitizenMenu;
import com.civitas.town.BuildingInstance;
import com.civitas.town.CitizenMigration;
import com.civitas.town.SitePlots;
import com.civitas.town.Town;
import com.civitas.town.TownManager;
import com.civitas.town.TownStorage;
import com.civitas.town.TownStructures;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Queue;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;

/** Start with only the real founders. Supply the named builder, then the chest they make. */
final class HallSupplySmoke {
    private static final String WOOD = "minecraft:oak_planks";
    private static final Path PROOF = Path.of("hall-proof.txt");
    private BuildingInstance hall;
    private BlockPos bench, box;
    private int ledger, supplied, prior, plankRun;
    private UUID maker;
    private boolean carried;
    private final String scenario;
    private final boolean solo;
    private final boolean finishHall, midColumn;
    private final HallGroundSmoke ground;
    private int joined;

    HallSupplySmoke(String scenario) {
        this.scenario = scenario;
        midColumn = "hall-scaffold".equals(scenario);
        finishHall = midColumn || "hall-complete".equals(scenario);
        ground = switch (scenario) {
            case "hall-ground" -> new HallGroundSmoke(0);
            case "hall-fitout" -> new HallGroundSmoke(1);
            case "hall-complete", "hall-scaffold" -> new HallGroundSmoke(8, midColumn);
            case "hall-frame" -> new HallGroundSmoke(4);
            default -> null;
        };
        solo = ground != null || "hall-solo".equals(scenario);
    }

    /** Simulate only one successful founder spawn. Never remove a live resident or alter a job. */
    void limitFounders(EntityJoinLevelEvent event) {
        if (solo && hall == null && event.getLevel() instanceof ServerLevel
                && event.getEntity() instanceof CitizenEntity && ++joined > 1) event.setCanceled(true);
    }

    void begin(ServerLevel level, Town town, String resume) throws IOException {
        hall = town.buildingList().getFirst();
        var plan = hall.type().buildSteps(1);
        plankRun = (int) plan.stream().takeWhile(step -> WOOD.equals(step.requiredItem())).count();
        check(plankRun == 155 && "minecraft:gravel".equals(plan.get(plankRun).requiredItem()), "wrong first run");
        check(hall.blueprintVersion == 27 && hall.level == 1 && hall.totalSteps == 1153
                && hall.totalSteps == hall.type().buildSteps(1).size(), "not the complete medieval hall I");
        if (ground != null) ground.begin(hall, resume);
        ledger = CitizenMigration.moneyLedger(town);
        if (finishHall && !midColumn && resume != null) ledger -= 500000;
        var left = TownStructures.doorFacing(hall.facing).getCounterClockWise();
        box = SitePlots.outsideEntrance(hall).relative(left).atY(hall.originY + 1);
        bench = box.relative(left);
        if (resume == null) {
            if (solo) check(joined == 3 && town.citizenCount() == 1
                    && "civitas:builder".equals(town.aliveCitizens().iterator().next().jobId), "solo setup");
            check(hall.placedSteps == 0 && !hall.hasSiteChest && level.isEmptyBlock(bench)
                    && level.isEmptyBlock(box) && TownStorage.warehouseContainers(level, town).isEmpty(), "prebuilt");
            for (var c : town.aliveCitizens()) check(((CitizenEntity) level.getEntity(c.entityId)).inventory().isEmpty(), "inventory");
        } else {
            var lines = Files.readAllLines(PROOF);
            check(lines.size() == 4 && lines.getFirst().equals(identity(town, resume)), "wrong hall");
            maker = UUID.fromString(lines.get(1));
            supplied = Integer.parseInt(lines.get(2));
            prior = Integer.parseInt(lines.get(3));
            check(supplied > 12 && prior > 0, "missing supplies");
            if (midColumn) ground.verifyResume(level, hall, maker, prior);
        }
    }

    private String identity(Town town, String world) {
        return world + " " + town.id + " " + hall.id + " " + ledger + " " + hall.totalSteps;
    }

    String tick(ServerLevel level, Town town, ServerPlayer player, int tick, String run, String resume,
                Queue<String> requests) throws IOException {
        check(town.citizenCount() == (solo ? 1 : 3) && town.buildingList().size() == 1, "population or second site");
        boolean complete = finishHall && hall.isOperational();
        if (complete) {
            check(hall.placedSteps == hall.totalSteps && hall.history.stream().filter(h -> "completed".equals(h.event)).count() == 1
                    && hall.history.stream().filter(h -> "founding_grant".equals(h.event)).count() == 1
                    && town.chronicle.stream().filter(e -> e.key.equals("completed:" + hall.id)).count() == 1
                    && town.chronicle.stream().filter(e -> e.key.equals("founding_grant:" + town.id)).count() == 1
                    && town.foundingGrant == 500000 && town.treasuryYuan + town.wageExpense == town.foundingGrant
                    && CitizenMigration.moneyLedger(town) == ledger + town.foundingGrant, "wrong final settlement");
        } else {
            check(town.treasuryYuan == 0 && town.foundingGrant == -1 && ledger == CitizenMigration.moneyLedger(town)
                    && hall.history.stream().noneMatch(h -> h.event.equals("completed") || h.event.equals("founding_grant")),
                    "premature settlement");
        }
        int limit = switch (scenario) {
            case "hall-complete", "hall-scaffold" -> 192000;
            case "hall-frame" -> 56000;
            case "hall-fitout", "hall-ground" -> 32000;
            case "hall-solo" -> 10000;
            default -> 6000;
        };
        check(hall.placedSteps >= prior && tick <= limit, "stalled or rolled back at " + hall.placedSteps);
        if (resume == null || midColumn) {
            for (String message; (message = requests.poll()) != null;) offer(level, town, player, tick, message);
        }
        int fixtures = (level.getBlockState(bench).is(Blocks.CRAFTING_TABLE) ? 4 : 0)
                + (level.getBlockState(box).is(Blocks.CHEST) ? 8 : 0);
        int held = 0;
        for (var c : town.aliveCitizens()) held += ((CitizenEntity) level.getEntity(c.entityId)).countItem(WOOD);
        var container = TownStorage.siteContainer(level, hall);
        int stock = container == null ? 0 : TownStorage.count(List.of(container), WOOD);
        if (supplied > 12 && held > 0) carried = true;
        int installed = 0;
        var steps = hall.type().buildSteps(1);
        for (int i = 0; i < hall.placedSteps; i++) {
            var target = TownStructures.targetFor(hall, steps.get(i));
            if (!WOOD.equals(target.itemId())) continue;
            check(TownStructures.equivalent(level.getBlockState(target.pos()), target.state()), "missing " + target.pos());
            installed++;
        }
        if (ground != null) ground.checkAccess(level, hall, maker);
        int borrowed = ground == null ? 0 : ground.borrowed(WOOD);
        check(supplied == fixtures + held + stock + installed + borrowed, "wood " + supplied + " vs "
                + fixtures + "+" + held + "+" + stock + "+" + installed + "+" + borrowed);
        if (ground != null) {
            if (midColumn) ground.observe(level, hall, player, (CitizenEntity) level.getEntity(maker));
            if (installed < plankRun || !ground.ready(level, hall, (CitizenEntity) level.getEntity(maker), resume != null, tick))
                return null;
        } else if (resume == null && (!carried || installed < 1 || solo && (supplied < plankRun + 12 || held == 0 || stock > 0))
                || resume != null && tick < 800) return null;
        if (midColumn && resume == null) {
            check(!complete && hall.placedSteps < hall.totalSteps, "missed standing scaffold");
            ground.saveColumn(level, hall, maker);
        } else if (finishHall) {
            check(complete && installed == hall.type().buildMaterials().get(WOOD) && stock == 0 && held == 0,
                    "unfinished hall");
            Civitas.LOGGER.info("HALL settled completed=1 grant={} treasury={} wages={} ledger={} opening={}",
                    town.foundingGrant, town.treasuryYuan, town.wageExpense, CitizenMigration.moneyLedger(town), ledger);
        } else checkPanel(town, player, installed, stock);
        check(fixtures == 12 && TownStorage.foundationDepot(level, hall) && container != null
                && level.getEntity(maker) instanceof CitizenEntity, "missing facilities or builder");
        if (resume == null) {
            Files.write(PROOF, List.of(identity(town, run), maker.toString(), "" + supplied, "" + hall.placedSteps));
        } else {
            check((finishHall && !midColumn ? prior == hall.totalSteps : hall.placedSteps > prior)
                    && installed == supplied - fixtures, "incomplete batch after restart");
            if (solo && ground == null) check(installed == plankRun && hall.placedSteps == plankRun
                    && "minecraft:gravel".equals(TownStructures.currentBuildTarget(hall).itemId()), "wrong material boundary");
        }
        return "PASS HALL-SUPPLY " + (resume == null ? "STOP restart fixture ready " + run : "RESTART " + resume)
                + " " + scenario + " steps=" + hall.placedSteps + "/" + hall.totalSteps + " boards=" + supplied + "="
                + fixtures + "+" + installed + "+" + held + "+" + stock + " ledger=" + ledger;
    }

    private void checkPanel(Town town, ServerPlayer player, int installed, int stock) {
        var sites = TownManager.createSnapshot(player, town).getList("sites", 10);
        var row = sites.getCompound(0);
        check(sites.size() == 1 && hall.id.toString().equals(row.getString("siteId"))
                && row.getInt("placed") == hall.placedSteps && row.getInt("total") == hall.totalSteps, "site row");
        var workers = row.getList("workers", 10);
        check(!workers.isEmpty() && (!solo || workers.size() == 1), "missing live worker");
        var names = new java.util.HashSet<String>();
        for (int i = 0; i < workers.size(); i++) {
            var worker = workers.getCompound(i);
            String name = worker.getString("name");
            check(names.add(name) && town.aliveCitizens().stream().anyMatch(c -> name.equals(c.name)
                    && player.serverLevel().getEntity(c.entityId) instanceof CitizenEntity entity
                    && entity.activity().equals(worker.getString("activity"))), "stale or duplicate live worker");
        }
        Civitas.LOGGER.info("HALL active workers {}", workers);
        var materials = row.getList("materials", 10);
        int full = hall.type().buildMaterials().get(WOOD);
        for (int i = 0; i < materials.size(); i++) {
            var mat = materials.getCompound(i);
            if (!WOOD.equals(mat.getString("item"))) continue;
            check(mat.getInt("need") == full - installed && mat.getInt("have") == stock
                    && mat.getInt("lack") == full - installed - stock, "incorrect remaining bill " + mat);
            Civitas.LOGGER.info("HALL panel {} installed={} stock={} need={} lack={}", scenario, installed,
                    stock, mat.getInt("need"), mat.getInt("lack"));
            return;
        }
        // Fully paid materials disappear from the outstanding bill. From
        // the top beam onward the remaining roof uses spruce, not oak.
        check(installed == full && stock == 0, "missing wood bill");
        Civitas.LOGGER.info("HALL panel {} oak complete installed={} stock=0", scenario, installed);
    }

    private void offer(ServerLevel level, Town town, ServerPlayer player, int tick, String text) throws IOException {
        String prefix = "[Civitas] 镇长补给请求：" + hall.typeName() + " (" + hall.originX + ", "
                + hall.originY + ", " + hall.originZ + ") ";
        if (!text.startsWith(prefix)) return;
        String detail = text.substring(prefix.length());
        if (ground != null && hall.placedSteps >= plankRun) {
            supplied += ground.offer(level, hall, (CitizenEntity) level.getEntity(maker), detail, tick);
            return;
        }
        int amount;
        if (supplied == 0 || supplied == 4) {
            boolean chest = supplied == 4;
            amount = chest ? 8 : 4;
            String wanted = "制作" + (chest ? "工地箱" : "工作台") + "缺 oak_planks×" + amount + "；右键建筑工「";
            if (!detail.startsWith(wanted)) return;
            var record = town.aliveCitizens().stream().filter(c -> detail.equals(wanted + c.name + "」，将木板放入其背包。"))
                    .findFirst().orElseThrow();
            var worker = (CitizenEntity) level.getEntity(record.entityId);
            check(worker != null && (maker == null || maker.equals(record.entityId)) && worker.countItem(WOOD) == 0
                    && !hall.hasSiteChest && level.getBlockState(bench).is(Blocks.CRAFTING_TABLE) == chest, "wrong request");
            maker = record.entityId;
            // Only the test player changes position. The builder must walk and craft unaided.
            if (player.distanceToSqr(worker) > 16) player.teleportTo(worker.getX() + 1, worker.getY(), worker.getZ());
            check(player.getInventory().getItem(0).isEmpty(), "occupied player slot");
            player.getInventory().setItem(0, new ItemStack(Items.OAK_PLANKS, amount));
            worker.mobInteract(player, InteractionHand.MAIN_HAND);
            var menu = (CitizenMenu) player.containerMenu;
            check(menu.stillValid(player) && menu.citizen() == worker, "backpack");
            menu.quickMoveStack(player, menu.slots.size() - 9);
            player.closeContainer();
            check(worker.countItem(WOOD) == amount && player.getInventory().getItem(0).isEmpty(), "handoff");
        } else {
            if (supplied >= (solo ? plankRun + 12 : 20) || !detail.matches("缺 oak_planks×[1-9][0-9]?；请补入其工地箱或共享仓库，补入后会自动续工。")) return;
            amount = Integer.parseInt(detail.substring(detail.indexOf('×') + 1, detail.indexOf('；')));
            check(hall.placedSteps == supplied - 12 && amount == Math.min(supplied == 12 ? 8 : 32,
                    plankRun - hall.placedSteps), "incorrect request at " + hall.placedSteps + ": " + amount);
            var depot = TownStorage.siteContainer(level, hall);
            check(TownStorage.foundationDepot(level, hall) && depot != null && depot.isEmpty(), "no empty site chest");
            check(TownStorage.insertUnreserved(List.of(depot), new ItemStack(Items.OAK_PLANKS, amount)) == 0, "depot");
            checkPanel(town, player, supplied - 12, amount);
        }
        supplied += amount;
        Files.writeString(Path.of("hall-supply.txt"), tick + " " + amount + " " + text + "\n",
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        Civitas.LOGGER.info("HALL supplied {} {} total={}", tick, text, supplied);
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
