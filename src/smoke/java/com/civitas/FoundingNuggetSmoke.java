package com.civitas;

import com.civitas.ai.mc.NewTownLive;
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
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;

/** A separate copy of the once-supplied charter. Give only the requested shortfall. */
final class FoundingNuggetSmoke {
    private static final String NUGGET = "minecraft:iron_nugget";
    private int placed = -1, torches, offeredAt;
    private long installedAt = -1, nextNotice = -1;
    private BlockPos target;
    private String confirmation;

    void tick(ServerLevel level, ServerPlayer mayor, Town town, BuildingInstance hall, String world,
              String run, int ticks, int duration) throws IOException {
        if (!town.founder.equals(mayor.getUUID()) || FoundingRations.site(town) != hall
                || !TownStorage.foundationDepot(level, hall) || town.citizenCount() != 3
                || town.treasuryYuan != 0 || town.wageExpense != 0)
            throw new AssertionError("wrong nugget site, crew or ledger");
        if (placed < 0) {
            if (ticks > duration) throw new AssertionError("no fresh lantern request");
            var cell = TownStructures.currentBuildTarget(hall);
            if (cell == null || !"minecraft:lantern".equals(cell.itemId()) || !mayor.isAlive()) return;
            for (var event : NewTownLive.gatherNoticeEvents(level, hall.id)) {
                if (!"shortage-notice".equals(event.action()) || !cell.itemId().equals(event.itemId())
                        || !hall.id.toString().equals(event.siteId()) || event.count() != 1
                        || !cell.pos().equals(new BlockPos(event.x(), event.y(), event.z()))
                        || !SurvivalStartSmoke.receivedLantern(event.detail(), town)
                        || level.getGameTime() - event.tick() > 200) continue;
                var box = new BlockPos(hall.siteChestX, hall.siteChestY, hall.siteChestZ);
                int held = FoundingLanternSmoke.stock(level, town, hall, NUGGET);
                int missing = 8 - held;
                if (held < 0 || held == 0 && !Boolean.getBoolean("civitas.nextLantern") || missing <= 0
                        || hall.save().getInt("lanternNoticeStep") != hall.placedSteps
                        || level.getBlockState(cell.pos()).is(Blocks.LANTERN)
                        || !event.detail().contains("铁粒 ×" + missing + "，")
                        || !event.detail().contains("安装位置 (" + cell.pos().toShortString() + ")")
                        || !event.detail().contains("工地箱 (" + box.toShortString() + ")"))
                    throw new AssertionError("incorrect nugget request");
                placed = hall.placedSteps;
                target = cell.pos();
                offeredAt = ticks;
                torches = FoundingLanternSmoke.stock(level, town, hall, "minecraft:torch");
                confirmation = hall.typeName() + "已装好灯笼（" + target.toShortString() + "），施工进度 "
                        + (placed + 1) + "/" + hall.totalSteps;
                FoundingLanternSmoke.verifyStock(level, town, hall, held);
                var chest = List.of(TownStorage.siteContainer(level, hall));
                int before = TownStorage.count(chest, NUGGET);
                FoundingSupplySmoke.deliver(level, mayor, box, Items.IRON_NUGGET, missing);
                if (TownStorage.count(chest, NUGGET) != before + missing) throw new AssertionError("wrong chest delta");
                FoundingLanternSmoke.verifyStock(level, town, hall, 8);
                String receipt = world + " " + town.id + " " + hall.id + " " + run + " "
                        + placed + " " + held + " " + missing + " " + torches;
                Files.writeString(Path.of("nugget-delivery-" + run + ".txt"), receipt, StandardOpenOption.CREATE_NEW);
                Civitas.LOGGER.info("NUGGETS offered step={} held={} count={} torches={} box={} target={}",
                        placed, held, missing, torches, box, target);
                break;
            }
            return;
        }
        long replies = SurvivalStartSmoke.confirmations(confirmation);
        if (replies > 1 || replies > 0 && hall.placedSteps <= placed)
            throw new AssertionError("early or repeated nugget confirmation");
        if (hall.placedSteps == placed + 1) {
            var next = TownStructures.currentBuildTarget(hall);
            if (next != null && "minecraft:lantern".equals(next.itemId())) {
                if (installedAt < 0) installedAt = level.getGameTime();
                var box = new BlockPos(hall.siteChestX, hall.siteChestY, hall.siteChestZ);
                for (var event : NewTownLive.gatherNoticeEvents(level, hall.id)) {
                    if (event.tick() < installedAt || !"shortage-notice".equals(event.action())
                            || !next.itemId().equals(event.itemId()) || !hall.id.toString().equals(event.siteId())
                            || !SurvivalStartSmoke.receivedLantern(event.detail(), town)) continue;
                    if (event.count() != 1 || target.equals(next.pos())
                            || !next.pos().equals(new BlockPos(event.x(), event.y(), event.z()))
                            || !event.detail().contains("铁粒 ×8，")
                            || !event.detail().contains("安装位置 (" + next.pos().toShortString() + ")")
                            || !event.detail().contains("工地箱 (" + box.toShortString() + ")")
                            || hall.save().getInt("lanternNoticeStep") != hall.placedSteps
                            || nextNotice >= 0 && nextNotice != event.tick())
                        throw new AssertionError("stale or duplicate next lantern request");
                    if (nextNotice < 0) {
                        nextNotice = event.tick();
                        Civitas.LOGGER.info("NUGGETS next step={} delay={} target={} missing=8",
                                hall.placedSteps, nextNotice - installedAt, next.pos());
                    }
                }
                if ((nextNotice < 0 ? level.getGameTime() : nextNotice) - installedAt > 120
                        || ticks > duration && nextNotice < 0)
                    throw new AssertionError("next lantern request delayed or absent");
            }
        }
        if (ticks <= duration) return;
        var cell = TownStructures.targetFor(hall, hall.type().buildSteps(hall.level).get(placed));
        if (ticks - offeredAt < 100 || replies != 1 || hall.placedSteps <= placed || cell == null
                || !target.equals(cell.pos()) || !TownStructures.equivalent(level.getBlockState(target), cell.state()))
            throw new AssertionError("unconfirmed nugget lantern at " + placed + " progress=" + hall.placedSteps);
        FoundingLanternSmoke.verifyStock(level, town, hall, 0);
        int remaining = FoundingLanternSmoke.stock(level, town, hall, "minecraft:torch");
        if (remaining != torches - 1 && remaining != torches + 3) throw new AssertionError("changed torch balance");
        Civitas.LOGGER.info("NUGGETS installed step={} target={} remaining=0 torches={} replies=1",
                placed + 1, target, remaining);
    }
}
