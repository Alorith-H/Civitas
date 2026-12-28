package com.civitas;

import com.civitas.entity.CitizenBlocks;
import com.civitas.entity.CitizenEntity;
import com.civitas.town.BakeryProduction;
import com.civitas.town.BuildingInstance;
import com.civitas.town.CitizenMigration;
import com.civitas.town.MarketManager;
import com.civitas.town.Town;
import com.civitas.town.TownManager;
import com.civitas.town.TownStorage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Queue;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/** A real mayor request overtakes an NPC's warehouse pickup. Reopen during the return trip. */
final class WheatReturnSmoke {
    private static final String WHEAT = BakeryProduction.WHEAT, BREAD = BakeryProduction.BREAD;
    private static final Path PROOF = Path.of("return-proof.txt");
    private BuildingInstance bakery;
    private CitizenEntity worker;
    private int ledger, lastStock, lastHeld, baseline;
    private boolean requested, supplied, returned;
    private BlockPos pickup;

    void begin(ServerLevel level, Town town, String resume) throws IOException {
        bakery = town.firstCompletedKind("bakery");
        check(BakeryProduction.isEnabled(level, bakery) && town.market() != null, "shops");
        check(town.citizenCount() == 3 && town.foundingGrant == 500000, "founding");
        for (var resident : town.aliveCitizens()) {
            if ("civitas:hauler".equals(resident.jobId))
                worker = (CitizenEntity) level.getEntity(resident.entityId);
        }
        check(worker != null, "hauler");
        ledger = CitizenMigration.moneyLedger(town);
        if (resume != null) {
            var lines = Files.readAllLines(PROOF);
            check(lines.size() == 3 && lines.getFirst().equals(identity(town, resume)), "identity");
            baseline = Integer.parseInt(lines.get(1));
            check(baseline >= 3 && lines.get(2).equals(request()), "supply proof");
            supplied = true;
        } else check(TownManager.foodCount(level, town) == 0 && worker.inventory().isEmpty(), "initial food");
    }

    private String identity(Town town, String world) {
        return world + " " + town.id + " " + bakery.id + " " + town.market().id + " " + worker.getUUID() + " " + ledger;
    }

    private String request() {
        return "[Civitas] 镇长补给请求：面包房 " + bakery.typeName() + " 缺小麦 3 个；请把小麦放入入料箱 "
                + BakeryProduction.inputPos(bakery).toShortString() + "。";
    }

    String tick(ServerLevel level, Town town, int tick, String run, String resume, Queue<String> requests) throws IOException {
        check(CitizenMigration.moneyLedger(town) == ledger && town.marketPending == null
                && town.treasuryYuan + town.wageExpense == 500000, "ledger");
        for (String text; (text = requests.poll()) != null; ) requested |= request().equals(text);
        var inputPos = BakeryProduction.inputPos(bakery);
        var input = TownStorage.containerAt(level, inputPos);
        var output = TownStorage.containerAt(level, BakeryProduction.outputPos(bakery));
        int grain = TownStorage.count(List.of(input), WHEAT);
        int stock = TownStorage.countWarehouse(level, town, WHEAT);
        int held = worker.countItem(WHEAT);
        int loaves = TownStorage.count(List.of(output), BREAD) + worker.countItem(BREAD)
                + MarketManager.stock(level, town, BREAD);
        if (resume == null && pickup == null && lastStock - stock == 3 && held - lastHeld == 3) {
            check(lastHeld == 0 && grain == 0 && loaves == 0, "first pickup");
            pickup = worker.blockPosition();
            baseline = lastStock;
            Civitas.LOGGER.info("RETURN pickup {}->{} cargo={} at={}", baseline, stock, held, pickup);
        }
        lastStock = stock;
        lastHeld = held;
        if (tick > 8000) throw new AssertionError("no in-flight request");
        if (baseline == 0) return null;
        check(stock + held + grain + 3 * loaves == baseline + (supplied ? 3 : 0),
                "wheat balance stock=" + stock + " held=" + held + " input=" + grain + " loaves=" + loaves);
        if (resume == null) {
            if (!supplied && requested && worker.blockPosition().distSqr(pickup) >= 100) {
                check(held == 3 && grain == 0 && !CitizenBlocks.inReach(worker, inputPos), "already arrived");
                var stack = new ItemStack(Items.WHEAT, 3);
                check(TownStorage.fitsUnreserved(input, stack)
                        && TownStorage.insertUnreserved(List.of(input), stack) == 0
                        && TownStorage.count(List.of(input), WHEAT) == 3, "request mismatch");
                TownManager.markDirty(level);
                supplied = true;
                Civitas.LOGGER.info("RETURN supplied {} cargo={} at={}", request(), held, worker.blockPosition());
            }
            if (!supplied || !"退回烘焙余麦".equals(worker.activity())) return null;
            check(held == 3 && stock == baseline - 3 && grain + 3 * loaves == 3, "lost cargo before save");
            Files.write(PROOF, List.of(identity(town, run), Integer.toString(baseline), request()));
            return "PASS WHEAT-RETURN STOP restart fixture ready " + run + " return stock=" + stock + " cargo=3 supplied=3";
        }
        if (!returned && stock == baseline && held == 0) {
            check(grain + 3 * loaves == 3, "duplicate delivery");
            returned = true;
            Civitas.LOGGER.info("RETURN restored stock={} cargo={} input={} loaves={} tick={}", stock, held, grain, loaves, tick);
        }
        if (tick < 800) return null;
        check(returned && MarketManager.stock(level, town, BREAD) >= 1, "no refund or delivery");
        return "PASS WHEAT-RETURN RESTART " + resume + " return restored=" + baseline + " stock=" + stock
                + " cargo=" + held + " input=" + grain + " bread=" + loaves;
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
