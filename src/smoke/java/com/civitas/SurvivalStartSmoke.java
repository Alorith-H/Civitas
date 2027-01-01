package com.civitas;

import com.civitas.block.StationBlock;
import com.civitas.client.TownScreen;
import com.civitas.entity.CitizenEntity;
import com.civitas.town.BuildingInstance;
import com.civitas.town.Town;
import com.civitas.town.TownStructures;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import net.minecraft.client.gui.components.Button;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.GameRules;

/** Read-only checks for an unassisted charter start on ordinary terrain. */
final class SurvivalStartSmoke {
    private static final java.util.List<String> flowerNotices = new java.util.concurrent.CopyOnWriteArrayList<>();
    private static final java.util.List<String> confirmations = new java.util.concurrent.CopyOnWriteArrayList<>();

    private static volatile String rationNotice = "";
    private static volatile String lanternNotice = "";

    static boolean receivedLantern(String detail, Town town) {
        return !lanternNotice.isEmpty()
                && detail.replaceAll("§.", "").equals("recipient=" + town.founder + " " + lanternNotice);
    }

    static boolean requestedBread(BuildingInstance hall, BlockPos box, int count) {
        return rationNotice.contains("请将面包×" + count + " 放入" + hall.typeName() + "工地箱 (" + box.toShortString() + ")");
    }

    static void chat(String message) {
        if (message.contains("[Civitas]") && message.contains("已装好灯笼") && message.contains("施工进度")) {
            confirmations.add(message.replaceAll("§.", ""));
            Civitas.LOGGER.info("SURVIVAL lantern confirmed {}", message);
        }
        if (message.contains("镇长补给请求") && message.contains("铁锭或粗铁 ×1（制作灯笼"))
            lanternNotice = message.replaceAll("§.", "");
        if (message.contains("[Civitas] 开工口粮告急")) {
            rationNotice = message.replaceAll("§.", "");
            Civitas.LOGGER.info("SURVIVAL ration request {}", rationNotice);
        }
        if (message.contains("[Civitas] 开工口粮已补齐"))
            Civitas.LOGGER.info("SURVIVAL ration confirmed {}", message.replaceAll("§.", ""));
        if (message.contains("[Civitas]") && message.contains("已种下") && message.contains("施工进度")) {
            confirmations.add(message.replaceAll("§.", ""));
            Civitas.LOGGER.info("SURVIVAL flower confirmed {}", message);
        }
        if (message.contains("镇长补给请求") && message.contains("也可只补骨粉")) {
            flowerNotices.add(message.replaceAll("§.", ""));
            Civitas.LOGGER.info("SURVIVAL flower notice {}", message);
        }
    }

    static boolean received(String detail, Town town) {
        String prefix = "recipient=" + town.founder + " ";
        return detail.startsWith(prefix) && flowerNotices.contains(detail.substring(prefix.length()).replaceAll("§.", ""));
    }

    static long confirmations(String text) {
        return confirmations.stream().filter(line -> line.contains(text)).count();
    }

    private static void verifyFlowerNotices(ServerLevel level, Town town, BuildingInstance hall) {
        var events = com.civitas.ai.mc.NewTownLive.gatherNoticeEvents(level, hall.id);
        for (var request : events) {
            if (!"shortage-notice".equals(request.action()) || level.getGameTime() - request.tick() < 100
                    || !request.detail().contains("也可只补骨粉")) continue;
            boolean red = "minecraft:poppy".equals(request.itemId());
            String amount = (red ? "虞美人" : "蒲公英") + "×" + request.count();
            String box = "(" + hall.siteChestX + ", " + hall.siteChestY + ", " + hall.siteChestZ + ")";
            if (!red && !"minecraft:dandelion".equals(request.itemId())
                    || request.count() < 1 || request.count() > (red ? 3 : 2)
                    || !hall.id.toString().equals(request.siteId())
                    || !request.detail().contains("recipient=" + town.founder)
                    || flowerNotices.stream().noneMatch(text -> text.contains(hall.typeName()) && text.contains(amount)
                    && text.contains("骨粉×1") && text.contains(box))) throw new AssertionError("flower notice " + request);
            Civitas.LOGGER.info("SURVIVAL flower verified {} {} {} {} {}", amount, box,
                    request.x(), request.y(), request.z());
        }
    }

    static void inspect(TownScreen screen) throws ReflectiveOperationException {
        var field = TownScreen.class.getDeclaredField("snapshot");
        field.setAccessible(true);
        var data = (CompoundTag) field.get(screen);
        if (!data.getBoolean("member") || !data.getBoolean("canManage") || data.getInt("population") != 3
                || !data.getString("nextEra").equals("II 级 · 成熟乡镇") || data.getInt("eraPopulation") != 8
                || data.getInt("eraTreasury") != 50_000 || data.getInt("treasuryYuan") != 0
                || data.getInt("pendingGrant") != 500_000
                || data.getInt("migrationBeds") != 0 || data.getInt("migrationFood") != 6
                || data.getInt("migrationMood") != 70 || !data.getBoolean("migrationEnabled")
                || data.getBoolean("hallReady")) throw new AssertionError("founding panel");
        for (var child : screen.children()) {
            if (child instanceof Button b && b.active && b.getMessage().getString().equals("提案")) {
                b.onPress();
                Civitas.LOGGER.info("SURVIVAL proposals population=3/8 treasury=0/50000 spare=0 foodNeed=6 moodNeed=70");
                return;
            }
        }
        throw new AssertionError("no proposal tab");
    }

    /** Stop early in a real six-sand batch, leaving time for the integrated server to save. */
    static boolean smeltingGlass(ServerLevel level, BuildingInstance hall) {
        var steps = hall.type().buildSteps(hall.level);
        if (hall.placedSteps >= steps.size() || !"minecraft:glass".equals(steps.get(hall.placedSteps).requiredItem()))
            return false;
        for (int i = 0; i < hall.placedSteps; i++) {
            if (!steps.get(i).state().is(net.minecraft.world.level.block.Blocks.FURNACE)) continue;
            var cell = TownStructures.targetFor(hall, steps.get(i));
            if (cell == null || !level.isLoaded(cell.pos())
                    || !(level.getBlockEntity(cell.pos()) instanceof net.minecraft.world.level.block.entity.FurnaceBlockEntity kiln))
                continue;
            var data = ((net.neoforged.neoforge.common.extensions.IBlockEntityExtension) kiln).getPersistentData();
            if (!data.hasUUID("civitas_glass_site") || !hall.id.equals(data.getUUID("civitas_glass_site"))) continue;
            var sand = kiln.getItem(0);
            var glass = kiln.getItem(2);
            if (!sand.is(net.minecraft.world.item.Items.SAND) || !glass.is(net.minecraft.world.item.Items.GLASS)
                    || sand.getCount() + glass.getCount() != 6 || glass.getCount() > 2
                    || !level.getBlockState(cell.pos()).getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.LIT))
                continue;
            Civitas.LOGGER.info("SURVIVAL glass kiln={} sand={} glass={} steps={} site={}",
                    cell.pos(), sand.getCount(), glass.getCount(), hall.placedSteps, hall.id);
            return true;
        }
        return false;
    }

    // Only stop on a real hall fire, with time left to save and restore its slots.
    static boolean cooking(ServerLevel level, BuildingInstance hall) {
        var plan = hall.type().buildSteps(hall.level);
        for (int i = 0; i < hall.placedSteps; i++) {
            var step = plan.get(i);
            if (!"minecraft:campfire".equals(step.requiredItem())) continue;
            var target = TownStructures.targetFor(hall, step);
            if (target == null || !level.isLoaded(target.pos())
                    || !(level.getBlockEntity(target.pos()) instanceof net.minecraft.world.level.block.entity.CampfireBlockEntity fire))
                continue;
            var tag = fire.saveWithoutMetadata(level.registryAccess());
            int[] times = tag.getIntArray("CookingTimes");
            int[] totals = tag.getIntArray("CookingTotalTimes");
            int active = 0;
            for (int slot = 0; slot < fire.getItems().size(); slot++) {
                var item = fire.getItems().get(slot);
                if (item.isEmpty()) continue;
                if (!item.is(net.minecraft.world.item.Items.KELP) || item.getCount() != 1
                        || totals[slot] != 600 || times[slot] < 40 || times[slot] > 350) return false;
                active++;
            }
            if (active == 0) continue;
            Civitas.LOGGER.info("SURVIVAL cooking fire={} slots={} steps={}", target.pos(), active, hall.placedSteps);
            return true;
        }
        return false;
    }

    static void observe(ServerLevel level, Town town, BuildingInstance hall) {
        Civitas.LOGGER.info("SURVIVAL time={} hall={}/{} treasury={} residents=[hunger/mood/savings/arrears] {} proposals={}",
                level.getDayTime(), hall.placedSteps, hall.totalSteps, town.treasuryYuan,
                town.aliveCitizens().stream().map(c -> c.hunger + "/" + c.satisfaction + "/" + c.savings + "/" + c.wageArrears).toList(),
                town.proposals.values().stream().map(p -> p.typeId).toList());
        var cells = new java.util.HashSet<BlockPos>();
        for (var record : town.aliveCitizens()) {
            var entity = level.getEntity(record.entityId);
            if (!(entity instanceof CitizenEntity worker)) continue;
            var tag = ((net.neoforged.neoforge.common.extensions.IEntityExtension) entity).getPersistentData();
            long[] plot = tag.getLongArray("civitas_seed_plot_" + hall.id);
            if (plot.length == 0) continue;
            for (long packed : plot) {
                var soil = BlockPos.of(packed);
                if (!cells.add(soil) || cells.size() > 3) throw new AssertionError("duplicate or oversized plot " + soil);
                if (level.isLoaded(soil)) Civitas.LOGGER.info("SURVIVAL plot {} {} {}",
                        soil, level.getBlockState(soil), level.getBlockState(soil.above()));
            }
            Civitas.LOGGER.info("SURVIVAL grower={} seeds={} wheat={} bread={} hoe={} hunger={}", record.entityId,
                    worker.countItem("minecraft:wheat_seeds"), worker.countItem("minecraft:wheat"),
                    worker.countItem("minecraft:bread"), worker.countItem("minecraft:wooden_hoe"), worker.hunger());
        }
    }

    static void verify(ServerLevel level, Town town, BuildingInstance hall, String run, String resume, int rate)
            throws IOException {
        verify(level, town, hall, run, resume, rate, false);
    }

    static void verify(ServerLevel level, Town town, BuildingInstance hall, String run, String resume, int rate,
                       boolean afterHall) throws IOException {
        boolean complete = hall.isOperational();
        int living = town.citizenCount();
        long money = com.civitas.town.CitizenMigration.moneyLedger(town);
        if (level.getServer().tickRateManager().tickrate() != rate
                || !level.getGameRules().getBoolean(GameRules.RULE_DAYLIGHT)
                || level.getGameRules().getInt(GameRules.RULE_RANDOMTICKING) != 3
                || (!afterHall && (living != 3 || town.buildings.size() != 1))
                || (afterHall && (living < 1 || living > 3 || town.buildings.isEmpty() || !complete))
                || !complete && (!town.proposals.isEmpty() || !hall.hasSiteChest)
                || hall.history.stream().filter(h -> h.event.equals("completed")).count() != (complete ? 1 : 0)
                || complete && hall.placedSteps != hall.totalSteps
                || town.foundingGrant != (complete ? 500_000 : -1)
                || (!afterHall && town.treasuryYuan + town.wageExpense != Math.max(0, town.foundingGrant))
                || town.autoApprove || hall.placedSteps <= 0 || hall.placedSteps > hall.totalSteps
                || hall.blueprintVersion != 27 || hall.level != 1 || hall.totalSteps != 1153
                || hall.type().buildSteps(1).size() != hall.totalSteps)
            throw new AssertionError("expected real hall construction at " + rate + " TPS, steps=" + hall.placedSteps
                    + " residents=" + living + " buildings=" + town.buildings.size()
                    + " treasury=" + town.treasuryYuan + " wages=" + town.wageExpense
                    + " ledger=" + money);
        // Never certify a resumed prefix from a cursor or just the first
        // floor block. Check the actual rotated cells without placing anything.
        var steps = hall.type().buildSteps(1);
        int desks = 0;
        for (int i = 0; i < hall.placedSteps; i++) {
            var target = TownStructures.targetFor(hall, steps.get(i));
            var actual = level.getBlockState(target.pos());
            if (!TownStructures.equivalent(actual, target.state()))
                throw new AssertionError("hall step " + (i + 1) + " at " + target.pos()
                        + " expected " + target.state() + " found " + actual);
            if (actual.getBlock() instanceof StationBlock) {
                if (!"minecraft:lectern".equals(target.itemId()) || ++desks != 1)
                    throw new AssertionError("unexpected hall station at " + target.pos());
            }
        }
        Civitas.LOGGER.info("SURVIVAL physical v{} placed={} desks={}", hall.blueprintVersion,
                hall.placedSteps, desks);
        verifyFlowerNotices(level, town, hall);
        var identity = new StringBuilder(town.id + " " + hall.id);
        var present = new java.util.HashMap<java.util.UUID, Integer>();
        for (var resident : town.aliveCitizens()) {
            if (!(level.getEntity(resident.entityId) instanceof CitizenEntity citizen)
                    || citizen.savings() != resident.savings || resident.savings <= 0
                    || !resident.openingGranted) throw new AssertionError("worker balance");
            present.put(resident.entityId, resident.savings);
            identity.append(" ").append(resident.entityId).append("=").append(resident.savings);
        }
        Path receipt = Path.of("founding-" + (resume == null ? run : resume) + ".txt");
        if (resume == null) Files.writeString(receipt, identity + "\n" + hall.placedSteps);
        else {
            var lines = Files.readAllLines(receipt);
            String[] original = lines.getFirst().split(" ");
            if (original.length < 5 || !original[0].equals(town.id.toString())
                    || !original[1].equals(hall.id.toString())
                    || Integer.parseInt(lines.getLast()) > hall.placedSteps)
                throw new AssertionError("lost progress or changed founding identity");
            var founding = new java.util.HashMap<java.util.UUID, Integer>();
            for (int i = 2; i < original.length; i++) {
                String[] entry = original[i].split("=");
                if (entry.length != 2 || founding.put(java.util.UUID.fromString(entry[0]),
                        Integer.parseInt(entry[1])) != null)
                    throw new AssertionError("invalid founding crew");
            }
            if (!afterHall) {
                String[] current = identity.toString().split(" ");
                if (original.length != current.length)
                    throw new AssertionError("lost progress or changed crew/initial funds");
                long credited = 0;
                for (int i = 2; i < original.length; i++) {
                    String[] a = original[i].split("="), b = current[i].split("=");
                    int increase = Integer.parseInt(b[1]) - Integer.parseInt(a[1]);
                    if (!a[0].equals(b[0]) || increase < 0) throw new AssertionError("crew balance changed");
                    credited += increase;
                }
                if (credited != town.wageExpense) throw new AssertionError("wage mismatch " + credited);
            } else {
                long foundingSavings = 0;
                for (int opened : founding.values()) foundingSavings += opened;
                long credited = 0;
                for (var entry : present.entrySet()) {
                    Integer before = founding.remove(entry.getKey());
                    if (before == null || entry.getValue() < before)
                        throw new AssertionError("after-hall crew or savings changed");
                    credited += entry.getValue() - before;
                }
                if (credited > town.wageExpense)
                    throw new AssertionError("after-hall wage mismatch " + credited);
                // Emigration credits personal savings into the treasury, so
                // treasury+wages may exceed the founding grant; the conserved
                // quantity is treasury + living savings.
                if (money != town.foundingGrant + foundingSavings)
                    throw new AssertionError("after-hall money ledger " + money
                            + " expected " + (town.foundingGrant + foundingSavings));
            }
        }
        Civitas.LOGGER.info("SURVIVAL verified {} steps={}/{} afterHall={} ledger={}", identity,
                hall.placedSteps, hall.totalSteps, afterHall, money);
    }
}
