package com.civitas.town;

import com.civitas.entity.CitizenEntity;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * R100 happiness-driven immigration and emigration. Reuses the existing
 * {@link TownManager} arrival path and R99 {@link CitizenRecord#satisfaction}.
 *
 * <p>Food eligibility reuses the existing town food counter
 * {@link TownManager#foodCount}: real food in warehouse/market stock
 * (and any other containers that counter already includes) must be at least
 * {@code max(4, citizenCount * 2)}.</p>
 *
 * <p>Emigration money rule: personal savings are credited to the town treasury
 * (abstract ledger, no notes printed or destroyed). Unpaid {@code wageArrears}
 * are written off because the creditor has left; treasury cash is unchanged.
 * Backpack items are inserted into warehouse/market containers, with leftovers
 * dropped at the citizen so items are not deleted.</p>
 */
public final class CitizenMigration {
    public static final int IMMIGRATION_SATISFACTION = 70;
    public static final int EMIGRATION_SATISFACTION = 25;
    public static final int EMIGRATION_GRACE_DAYS = 3;
    public static final long DAY_TICKS = 24000L;
    public static final int MAX_CITIZENS = 24;
    public static final int MIN_CITIZENS = 1;

    private CitizenMigration() {
    }

    public static long minecraftDay(long dayTime) {
        return Math.floorDiv(dayTime, DAY_TICKS);
    }

    public static long graceTicks() {
        return EMIGRATION_GRACE_DAYS * DAY_TICKS;
    }

    public static int foodNeed(int citizenCount) {
        return Math.max(4, citizenCount * 2);
    }

    public static boolean foodAvailable(int foodCount, int citizenCount) {
        return foodCount >= foodNeed(citizenCount);
    }

    public static boolean spareHousing(int housingCapacity, int livingCitizens) {
        return housingCapacity > livingCitizens;
    }

    /** A player's occupied bed is unavailable even if all NPCs are housed. */
    public static int citizenBeds(Town town) {
        int beds = town.housingCapacity();
        for (Member member : town.members.values()) {
            if (member.homeId == null) continue;
            var home = town.findBuilding(member.homeId);
            if (home != null && home.isOperational() && home.type() != null
                    && home.type().effectiveHousing(home.level) > 0) beds--;
        }
        return Math.max(0, beds);
    }

    public static int spareBeds(Town town) {
        return Math.max(0, citizenBeds(town) - town.citizenCount());
    }

    /** Use the same resident capacity (after player occupancy) as the actual arrival check. */
    public static String guidance(int citizenBeds, int living, int food, int mood) {
        var needs = new java.util.ArrayList<String>();
        if (!spareHousing(citizenBeds, living)) needs.add("增建 " + (living + 1 - citizenBeds) + " 床");
        if (!foodAvailable(food, living)) needs.add("补 " + (foodNeed(living) - food) + " 份即食口粮");
        if (mood < IMMIGRATION_SATISFACTION) needs.add("满意度提高 " + (IMMIGRATION_SATISFACTION - mood) + " 点");
        if (needs.isEmpty()) return "迁入条件已满足，等待城镇检查。";
        String tip = !foodAvailable(food, living) ? "。可存面包、苹果，小麦需烘焙。"
                : mood < IMMIGRATION_SATISFACTION ? "。检查住房、供餐和欠薪。" : "。玩家已占床位不计入空床。";
        return String.join("，", needs) + tip;
    }

    public static boolean immigrationEligible(boolean enabled, int averageSatisfaction, int housingCapacity,
                                              int livingCitizens, int foodCount, long lastImmigrationDay,
                                              long today) {
        if (!enabled) {
            return false;
        }
        if (livingCitizens >= MAX_CITIZENS) {
            return false;
        }
        if (averageSatisfaction < IMMIGRATION_SATISFACTION) {
            return false;
        }
        if (!spareHousing(housingCapacity, livingCitizens)) {
            return false;
        }
        if (!foodAvailable(foodCount, livingCitizens)) {
            return false;
        }
        return lastImmigrationDay != today;
    }

    public static boolean canEmigrate(int livingCitizens) {
        return livingCitizens > MIN_CITIZENS;
    }

    public static boolean inLowSatisfaction(int satisfaction) {
        return satisfaction <= EMIGRATION_SATISFACTION;
    }

    public static long updateGrace(long lowSatisfactionSince, int satisfaction, long now) {
        if (!inLowSatisfaction(satisfaction)) {
            return -1L;
        }
        return lowSatisfactionSince < 0L ? now : lowSatisfactionSince;
    }

    public static boolean graceElapsed(long lowSatisfactionSince, long now) {
        return lowSatisfactionSince >= 0L && now - lowSatisfactionSince >= graceTicks();
    }

    public static int moneyLedger(Town town) {
        if (town == null) {
            return 0;
        }
        int total = Math.max(0, town.treasuryYuan);
        for (CitizenRecord record : town.aliveCitizens()) {
            total += Math.max(0, record.savings);
        }
        return total;
    }

    public static void tick(ServerLevel level, Town town, long now) {
        if (level == null || town == null) {
            return;
        }
        CitizenHappiness.refreshTown(level, town);
        tickEmigration(level, town, level.getDayTime());
        tickImmigration(level, town, now);
    }

    public static boolean immigrationEligible(ServerLevel level, Town town) {
        if (level == null || town == null) {
            return false;
        }
        CitizenHappiness.Snapshot snap = CitizenHappiness.snapshot(town);
        return immigrationEligible(town.immigrationEnabled, snap.average, citizenBeds(town),
                town.citizenCount(), TownManager.foodCount(level, town), town.lastImmigrationDay,
                minecraftDay(level.getDayTime()));
    }

    private static void tickImmigration(ServerLevel level, Town town, long now) {
        if (!immigrationEligible(level, town)) {
            return;
        }
        CitizenEntity citizen = TownManager.spawnImmigrant(level, town);
        if (citizen == null) {
            return;
        }
        town.lastImmigrationDay = minecraftDay(level.getDayTime());
        town.lastMigrationTick = now;
        TownManager.markDirty(level);
        TownManager.notifyTownPublic(level, town,
                "§a新市民 " + citizen.citizenName() + " 迁入 " + town.name);
        TownChronicle.record(level, town, "immigrate", "immigrate:" + citizen.getUUID(),
                "新市民 " + citizen.citizenName() + " 迁入 " + town.name);
    }

    private static void tickEmigration(ServerLevel level, Town town, long now) {
        boolean changed = false;
        List<CitizenRecord> leaving = new ArrayList<>();
        for (CitizenRecord record : town.aliveCitizens()) {
            long updated = updateGrace(record.lowSatisfactionSince, record.satisfaction, now);
            if (updated != record.lowSatisfactionSince) {
                record.lowSatisfactionSince = updated;
                changed = true;
            }
            if (graceElapsed(record.lowSatisfactionSince, now) && canEmigrate(town.citizenCount())) {
                leaving.add(record);
            }
        }
        for (CitizenRecord record : leaving) {
            if (!canEmigrate(town.citizenCount())) {
                break;
            }
            if (emigrate(level, town, record)) {
                changed = true;
            }
        }
        if (changed) {
            TownManager.markDirty(level);
        }
    }

    public static boolean emigrate(ServerLevel level, Town town, CitizenRecord record) {
        if (level == null || town == null || record == null || !record.alive) {
            return false;
        }
        if (!canEmigrate(town.citizenCount())) {
            return false;
        }
        if (town.citizens.get(record.entityId) != record) {
            return false;
        }
        int savings = Math.max(0, record.savings);
        int arrears = Math.max(0, record.wageArrears);
        if (savings > 0) {
            town.creditTreasury(savings);
        }
        record.savings = 0;
        record.wageArrears = 0;
        record.jobId = "";
        record.homeId = null;
        record.tenure = "";
        record.policeStationId = null;
        record.policeDuty = "";
        record.policeNote = "";
        record.policeSince = -1L;
        record.policePatrolIndex = 0;
        record.policeTargetId = null;
        record.policeResumeDuty = "";
        record.lowSatisfactionSince = -1L;
        for (MarketOrder order : town.marketOrders) {
            if (order != null && record.entityId.equals(order.courier)) {
                order.courier = null;
            }
        }
        CitizenEntity entity = TownManager.getCitizenPublic(level, record.entityId);
        if (entity != null) {
            dumpInventory(level, town, entity);
            entity.discard();
        }
        town.citizens.remove(record.entityId);
        CitizenRelations.removeCitizen(town, record.entityId);
        TownManager.notifyTownPublic(level, town,
                "§e市民 " + record.name + " 因长期不满离开了 " + town.name);
        TownChronicle.record(level, town, "emigrate", "emigrate:" + record.entityId,
                "市民 " + record.name + " 因长期不满离开了 " + town.name);
        TownManager.markDirty(level);
        return true;
    }

    private static void dumpInventory(ServerLevel level, Town town, CitizenEntity entity) {
        List<Container> destinations = new ArrayList<>(TownStorage.warehouseContainers(level, town));
        destinations.addAll(TownStorage.marketContainers(level, town));
        Container bag = entity.inventory();
        for (int slot = 0; slot < bag.getContainerSize(); slot++) {
            ItemStack stack = bag.getItem(slot);
            if (stack.isEmpty()) {
                continue;
            }
            ItemStack remaining = stack.copy();
            bag.setItem(slot, ItemStack.EMPTY);
            dropUnstored(level, entity, destinations, remaining);
        }
        ItemStack held = entity.getMainHandItem();
        if (!held.isEmpty()) {
            ItemStack remaining = held.copy();
            entity.setItemSlot(net.minecraft.world.entity.EquipmentSlot.MAINHAND, ItemStack.EMPTY);
            dropUnstored(level, entity, destinations, remaining);
        }
    }

    /** Insert what fits, then drop every item that did not actually remain in storage. */
    private static void dropUnstored(ServerLevel level, CitizenEntity entity, List<Container> destinations,
                                     ItemStack remaining) {
        if (remaining == null || remaining.isEmpty()) {
            return;
        }
        int before = remaining.getCount();
        int storedBefore = countItem(destinations, remaining);
        if (!destinations.isEmpty()) {
            TownStorage.insert(destinations, remaining);
        }
        int storedAfter = countItem(destinations, remaining);
        int stored = Math.max(0, storedAfter - storedBefore);
        int leftover = Math.max(0, before - stored);
        if (leftover > 0) {
            ItemEntity item = new ItemEntity(level, entity.getX(), entity.getY(), entity.getZ(),
                    remaining.copyWithCount(leftover));
            item.setPickUpDelay(40);
            level.addFreshEntity(item);
        }
    }

    private static int countItem(List<Container> containers, ItemStack sample) {
        int count = 0;
        if (containers == null || sample == null || sample.isEmpty()) {
            return 0;
        }
        for (Container container : containers) {
            for (int i = 0; i < container.getContainerSize(); i++) {
                ItemStack stack = container.getItem(i);
                if (!stack.isEmpty() && ItemStack.isSameItemSameComponents(stack, sample)) {
                    count += stack.getCount();
                }
            }
        }
        return count;
    }

    public static List<String> graceLines(Town town, long now) {
        List<String> lines = new ArrayList<>();
        if (town == null) {
            return lines;
        }
        for (CitizenRecord record : town.citizenList()) {
            if (record.lowSatisfactionSince < 0L) {
                continue;
            }
            long elapsed = Math.max(0L, now - record.lowSatisfactionSince);
            long remain = Math.max(0L, graceTicks() - elapsed);
            lines.add(record.name + " 满意度 " + record.satisfaction
                    + " 已持续 " + (elapsed / DAY_TICKS) + " 日，剩余 "
                    + ((remain + DAY_TICKS - 1) / DAY_TICKS) + " 日");
        }
        return lines;
    }
}
