package com.civitas.town;

import com.civitas.data.BuildingType;
import com.civitas.entity.CitizenBlocks;
import com.civitas.entity.CitizenEntity;
import net.minecraft.server.level.ServerLevel;

/** Voluntary food deliveries to the original, unfinished charter hall only. */
public final class FoundingRations {
    public static final int RESTORE = 45;
    private static final String REMINDER = "civitas:founding_rations";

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
        int missing = 0;
        for (var record : town.aliveCitizens()) {
            if (!(level.getEntity(record.entityId) instanceof CitizenEntity citizen)
                    || !citizen.isAlive() || !town.id.equals(citizen.townId())) continue;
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

    public static void request(ServerLevel level, Town town, BuildingInstance site) {
        long now = level.getGameTime();
        if (now < site.shortageReminderAt.getOrDefault(REMINDER, 0L) || town.founder == null) return;
        Member member = town.members.get(town.founder);
        if (member == null || member.role != Member.Role.FOUNDER) return;
        var mayor = level.getServer().getPlayerList().getPlayer(town.founder);
        if (mayor == null) return;
        int missing = missing(level, town);
        if (missing <= 0) return;
        site.shortageReminderAt.put(REMINDER, now + 6000L);
        TownManager.msg(mayor, "§e[Civitas] 开工口粮告急，工人因欠薪和缺粮面临迁出。请将面包×" + missing
                + " 放入" + site.typeName() + "工地箱 (" + site.siteChestX + ", " + site.siteChestY + ", "
                + site.siteChestZ + ")，工人会到箱旁用餐。");
    }
}
