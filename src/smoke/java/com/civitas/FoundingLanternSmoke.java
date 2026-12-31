package com.civitas;

import com.civitas.ai.mc.NewTownLive;
import com.civitas.entity.CitizenEntity;
import com.civitas.town.BuildingInstance;
import com.civitas.town.FoundingRations;
import com.civitas.town.Town;
import com.civitas.town.TownStorage;
import com.civitas.town.TownStructures;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.FurnaceBlockEntity;

/** Close during a real iron smelt, then verify the original lantern on a separate launch. */
final class FoundingLanternSmoke {
    private final String world, delivery;
    private final boolean restart;
    private final Path receipt;
    private boolean offered, resumed;
    private int firstPlaced;
    private long acknowledged = -1;
    // The charter copy can arrive with odd nuggets, sticks and torches left over
    // from the previous launch. Pin those totals when the handoff is first
    // observed so the restart still proves one iron ingot, nine crafted nuggets
    // and one torch were conserved exactly.
    private int baseNuggets = -1, baseTorches = -1;

    static FoundingLanternSmoke create(String run, String resume, boolean charter) {
        String token = System.getProperty("civitas.lanternDelivery");
        if (token == null) return null;
        if (!charter || resume == null || resume.equals(token)) throw new AssertionError("expected a charter copy");
        return new FoundingLanternSmoke(resume, UUID.fromString(token).toString(), !token.equals(run));
    }

    private FoundingLanternSmoke(String world, String delivery, boolean restart) {
        this.world = world;
        this.delivery = delivery;
        this.restart = restart;
        this.receipt = Path.of("lantern-delivery-" + delivery + ".txt");
    }

    String tick(ServerLevel level, ServerPlayer player, Town town, BuildingInstance hall, int ticks, int duration,
                int minimum) throws IOException {
        if (minimum <= 0 || hall.placedSteps < minimum || !town.founder.equals(player.getUUID())
                || FoundingRations.site(town) != hall || !TownStorage.foundationDepot(level, hall)
                || town.citizenCount() != 3 || town.treasuryYuan != 0 || town.wageExpense != 0)
            throw new AssertionError("wrong lantern position, town or crew");
        if (ticks > duration) throw new AssertionError("lantern timeout offered=" + offered + " resumed=" + resumed);
        var steps = hall.type().buildSteps(hall.level);
        var target = TownStructures.targetFor(hall, steps.get(minimum));
        if (target == null || !"minecraft:lantern".equals(target.itemId())) throw new AssertionError("expected lantern");
        String message = hall.typeName() + "已装好灯笼（" + target.pos().toShortString() + "），施工进度 "
                + (minimum + 1) + "/" + hall.totalSteps;
        long replies = SurvivalStartSmoke.confirmations(message);
        if (replies > 1 || replies > 0 && hall.placedSteps <= minimum)
            throw new AssertionError("early or repeated lantern confirmation");
        String id = world + " " + town.id + " " + hall.id + " " + delivery + " " + minimum;
        if (!restart && !offered) {
            if (hall.placedSteps != minimum || level.getBlockState(target.pos()).is(Blocks.LANTERN))
                throw new AssertionError("lamp already present");
            // A launch can catch up in the first few seconds. Acknowledge a fresh
            // request immediately, then wait at the same unsatisfied cell before handing it over.
            for (var event : NewTownLive.gatherNoticeEvents(level, hall.id)) {
                if (!"shortage-notice".equals(event.action()) || !target.itemId().equals(event.itemId())
                        || !hall.id.toString().equals(event.siteId()) || event.count() != 1
                        || !target.pos().equals(new BlockPos(event.x(), event.y(), event.z()))
                        || !SurvivalStartSmoke.receivedLantern(event.detail(), town)
                        || (acknowledged < 0 ? level.getGameTime() - event.tick() > 200 : event.tick() != acknowledged))
                    continue;
                acknowledged = event.tick();
                if (ticks < 520) return null;
                if (hall.save().getInt("lanternNoticeStep") != minimum) throw new AssertionError("stale request");
                if (!NewTownLive.canSmeltLanternIron(level, town, hall)) throw new AssertionError("no kiln");
                snapshot(level, town, hall);
                verifyStock(level, town, hall, baseNuggets);
                verifyTorches(level, town, hall, baseTorches);
                var box = new BlockPos(hall.siteChestX, hall.siteChestY, hall.siteChestZ);
                if (!event.detail().contains("工地箱 (" + box.toShortString() + ")"))
                    throw new AssertionError("missing lantern destination");
                FoundingSupplySmoke.deliver(level, player, box, Items.RAW_IRON, 1);
                if (TownStorage.count(List.of(TownStorage.siteContainer(level, hall)), "minecraft:raw_iron") != 1)
                    throw new AssertionError("iron not delivered");
                Files.writeString(receipt, id, StandardOpenOption.CREATE_NEW);
                Civitas.LOGGER.info("LANTERN offered raw=1 box={} target={}", box, target.pos());
                offered = true;
                break;
            }
            return null;
        }
        if (restart && !resumed && !Files.readString(receipt).equals(id)) throw new AssertionError("wrong receipt");
        for (int i = 0; i < minimum; i++) {
            if (!steps.get(i).state().is(Blocks.FURNACE)) continue;
            var furnace = TownStructures.targetFor(hall, steps.get(i));
            if (furnace == null || !(level.getBlockEntity(furnace.pos()) instanceof FurnaceBlockEntity kiln))
                throw new AssertionError("missing furnace");
            var data = ((net.neoforged.neoforge.common.extensions.IBlockEntityExtension) kiln).getPersistentData();
            if (!data.hasUUID("civitas_stone_site") || !hall.id.equals(data.getUUID("civitas_stone_site"))
                    || !data.getBoolean("civitas_cutter_iron")) continue;
            if (resumed) return null;
            if (!kiln.getItem(0).is(Items.RAW_IRON) || kiln.getItem(0).getCount() != 1 || !kiln.getItem(2).isEmpty())
                throw new AssertionError("expected one pending raw iron");
            snapshot(level, town, hall);
            verifyStock(level, town, hall, baseNuggets);
            verifyTorches(level, town, hall, baseTorches);
            Civitas.LOGGER.info("LANTERN pending raw=1 kiln={} restart={}", furnace.pos(), restart);
            if (!restart) return "PASS LANTERN DELIVERY " + world + " " + delivery + " " + minimum + "/1153";
            resumed = true;
            return null;
        }
        if (!restart) return null;
        if (!resumed) throw new AssertionError("did not reopen in-flight iron");
        if (ticks < 800 || hall.placedSteps == minimum) return null;
        if (firstPlaced == 0) firstPlaced = ticks;
        if (replies != 1 || ticks - firstPlaced < 100) return null;
        // At the first window wait for real follow-up construction, including the glass batch.
        if (minimum + 1 < steps.size() && steps.get(minimum + 1).state().is(Blocks.GLASS)
                && hall.placedSteps == minimum + 1) return null;
        if (!TownStructures.equivalent(level.getBlockState(target.pos()), target.state()))
            throw new AssertionError("missing real lantern");
        // The lantern consumes 8 nuggets and 1 torch. The delivered ingot is
        // always converted to nine nuggets when the maker holds fewer than
        // eight, so the town keeps one more nugget than the baseline. A maker
        // without a torch crafts a full batch of four, so the town keeps three
        // more torches, or uses one already in stock.
        verifyStock(level, town, hall, baseNuggets + 1);
        int torches = stock(level, town, hall, "minecraft:torch");
        if (torches != baseTorches - 1 && torches != baseTorches + 3)
            throw new AssertionError("torch=" + torches + " base=" + baseTorches);
        return "PASS LANTERN RESTART " + world + " " + delivery + " " + hall.placedSteps + "/1153";
    }

    // Snapshot the leftover nuggets and torches when the handoff is first
    // observed, after the crew entities are loaded, so a charter copy that
    // arrives with odd stock still proves exact conservation.
    private void snapshot(ServerLevel level, Town town, BuildingInstance hall) {
        if (baseNuggets >= 0) return;
        int nuggets = stock(level, town, hall, "minecraft:iron_nugget");
        int torches = stock(level, town, hall, "minecraft:torch");
        baseNuggets = nuggets;
        baseTorches = torches;
    }

    private static int stock(ServerLevel level, Town town, BuildingInstance hall, String item) {
        int total = TownStorage.count(TownStorage.siteAndWarehouse(level, town, hall), item);
        for (var record : town.aliveCitizens()) {
            if (!(level.getEntity(record.entityId) instanceof CitizenEntity worker)) throw new AssertionError("crew");
            total += worker.countItem(item);
        }
        return total;
    }

    private static void verifyStock(ServerLevel level, Town town, BuildingInstance hall, int nuggets) {
        for (String item : List.of("minecraft:raw_iron", "minecraft:iron_ingot", "minecraft:iron_nugget", "minecraft:lantern")) {
            int total = stock(level, town, hall, item);
            if (total != (item.equals("minecraft:iron_nugget") ? nuggets : 0)) throw new AssertionError(item + "=" + total);
        }
    }

    private static void verifyTorches(ServerLevel level, Town town, BuildingInstance hall, int torches) {
        int total = stock(level, town, hall, "minecraft:torch");
        if (total != torches) throw new AssertionError("torch=" + total + " base=" + torches);
    }
}
