package com.civitas.town;

import com.civitas.data.BuildingType;
import com.civitas.entity.CitizenBlocks;
import com.civitas.entity.CitizenEntity;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.util.function.IntSupplier;

/** Voluntary food deliveries to the original, unfinished charter hall only. */
public final class FoundingRations {
    public static final int RESTORE = 45;

    record Notice(int loaves, boolean increased) {}

    /** One transient reminder per hall, shared by all hungry workers. */
    static final class Reminder {
        private long checkAt, repeatAt;
        private int announced;

        Notice next(long now, IntSupplier demand) {
            if (now < checkAt) return null;
            // Do not scan every backpack once per waiting worker per tick.
            checkAt = now + 20;
            int needed = demand.getAsInt();
            boolean inWindow = now < repeatAt;
            if (needed <= 0 || inWindow && needed <= announced) return null;
            announced = needed;
            repeatAt = now + 6000;
            checkAt = now + 100;
            return new Notice(needed, inWindow);
        }

        /** A receipt follows a real meal. Never treat an empty chest by itself as success. */
        int afterMeal(long now, int stored, IntSupplier demand) {
            if (announced == 0) return -1;
            int needed = demand.getAsInt();
            if (needed < 0 || stored > 0 && needed > 0) return -1;
            announced = needed;
            checkAt = now + 100;
            repeatAt = needed == 0 ? 0 : now + 6000;
            return needed;
        }
    }

    private FoundingRations() {}

    public static BuildingInstance site(Town town) {
        if (town.foundingGrant >= 0 || town.buildings.size() != 1 || !CitizenMigration.canEmigrate(town.citizenCount()))
            return null;
        var hall = town.buildings.values().iterator().next();
        if (!hall.hasSiteChest || hall.level != 1 || !BuildingType.isKind(hall.typeId, "town_hall")
                || hall.status != BuildingStatus.CONSTRUCTION && hall.status != BuildingStatus.UNDER_CONSTRUCTION
                || hall.history.stream().noneMatch(h -> "founded".equals(h.event))) return null;
        return hall;
    }

    /** A hungry, unpaid founder without housing is still below the migration threshold after just one meal. */
    public static int portions(CitizenRecord record, int hunger) {
        if (record == null || !record.alive || record.wageArrears <= 0 || record.lowSatisfactionSince < 0
                || !CitizenMigration.inLowSatisfaction(record.satisfaction) || CitizenHappiness.wellFed(hunger)
                || !("civitas:builder".equals(record.jobId) || "civitas:hauler".equals(record.jobId))) return 0;
        return Math.ceilDiv(CitizenHappiness.WELL_FED_HUNGER - Math.max(0, hunger), RESTORE);
    }

    /** Count personal meals first. A hauler's delivery bread is never personal food. */
    public static int missing(ServerLevel level, Town town) {
        return missing(level, town, false);
    }

    private static int missing(ServerLevel level, Town town, boolean requireLoaded) {
        int missing = 0;
        for (var record : town.aliveCitizens()) {
            if (!(level.getEntity(record.entityId) instanceof CitizenEntity citizen)
                    || !citizen.isAlive() || !town.id.equals(citizen.townId())) {
                if (requireLoaded) return -1;
                continue;
            }
            int portions = portions(record, citizen.hunger());
            if (portions == 0 || "civitas:hauler".equals(record.jobId) && citizen.countItem(BakeryProduction.BREAD) > 0)
                continue;
            var bag = citizen.inventory();
            for (int i = 0; i < bag.getContainerSize() && portions > 0; i++) {
                var stack = bag.getItem(i);
                if (CitizenBlocks.edible(stack) && !CitizenEntity.isReserved(stack)) portions -= stack.getCount();
            }
            missing += Math.max(0, portions);
        }
        return missing;
    }

    private static ServerPlayer founder(ServerLevel level, Town town) {
        if (town.founder == null) return null;
        Member member = town.members.get(town.founder);
        if (member == null || member.role != Member.Role.FOUNDER) return null;
        return level.getServer().getPlayerList().getPlayer(town.founder);
    }

    public static void request(ServerLevel level, Town town, BuildingInstance site) {
        long now = level.getGameTime();
        if (now < site.rationReminder.checkAt) return;
        var mayor = founder(level, town);
        if (mayor == null) return;
        var notice = site.rationReminder.next(now, () -> missing(level, town));
        if (notice == null) return;
        String reason = notice.increased() ? "缺口已增加，以下为当前所需总数。" : "工人因欠薪和缺粮面临迁出。";
        ask(mayor, site, reason, notice.loaves());
    }

    public static void afterMeal(ServerLevel level, Town town, BuildingInstance site, int stored) {
        int needed = site.rationReminder.afterMeal(level.getGameTime(), stored, () -> missing(level, town, true));
        if (needed < 0) return;
        var mayor = founder(level, town);
        if (mayor == null) return;
        if (needed > 0) {
            ask(mayor, site, "箱里的面包已吃完，以下为还需补送的数量。", needed);
        } else {
            TownManager.msg(mayor, "§a[Civitas] 开工口粮已补齐，" + site.typeName() + "工地箱 ("
                    + site.siteChestX + ", " + site.siteChestY + ", " + site.siteChestZ + ") 还剩面包×" + stored + "。");
        }
    }

    private static void ask(ServerPlayer mayor, BuildingInstance site, String reason, int loaves) {
        TownManager.msg(mayor, "§e[Civitas] 开工口粮告急，" + reason + "请将面包×" + loaves
                + " 放入" + site.typeName() + "工地箱 (" + site.siteChestX + ", " + site.siteChestY + ", "
                + site.siteChestZ + ")，工人会到箱旁用餐。");
    }
}
