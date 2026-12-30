package com.civitas;

import com.civitas.ai.mc.NewTownLive;
import com.civitas.entity.CitizenEntity;
import com.civitas.town.BuildingInstance;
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
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/** A controlled branch of an accepted charter. Only the first process may deliver. */
final class FoundingSupplySmoke {
    private static final String MEAL = "minecraft:bone_meal";
    private static final String RED = "minecraft:poppy", YELLOW = "minecraft:dandelion";
    private final String world, delivery;
    private final Path receipt;
    private final boolean reload;
    private String item;
    private int before, sentAt, placed, held, boxed, firstPlaced;
    private boolean carried;

    static FoundingSupplySmoke create(String run, String resume, boolean charter) {
        String delivery = System.getProperty("civitas.flowerDelivery");
        if (delivery == null) return null;
        check(charter && resume != null && run != null && !resume.equals(delivery), "charter copy required");
        return new FoundingSupplySmoke(resume, UUID.fromString(delivery).toString(), !run.equals(delivery));
    }

    private FoundingSupplySmoke(String world, String delivery, boolean reload) {
        this.world = world;
        this.delivery = delivery;
        this.reload = reload;
        receipt = Path.of("flower-delivery-" + delivery + ".txt");
    }

    boolean tick(ServerLevel level, ServerPlayer mayor, Town town, BuildingInstance hall, int t,
                 int duration, int minimum, int rate) throws IOException {
        check(rate == 20 && minimum > 0 && hall.placedSteps >= minimum && town.founder.equals(mayor.getUUID())
                && town.foundingGrant < 0 && TownStorage.foundationDepot(level, hall), "wrong founding site");
        if (item == null && reload) {
            String[] mark = Files.readString(receipt).trim().split(" ");
            check(mark.length == 8 && mark[0].equals(world) && mark[1].equals(town.id.toString())
                    && mark[2].equals(hall.id.toString()) && mark[3].equals(delivery)
                    && mark[6].equals(MEAL) && mark[7].equals("1"), "foreign receipt");
            item = mark[4];
            before = Integer.parseInt(mark[5]);
            check((RED.equals(item) || YELLOW.equals(item)) && before >= minimum && hall.placedSteps > before,
                    "missing delivered work");
        }
        if (item == null) {
            check(!Files.exists(receipt) && t <= duration, "missing fresh request or repeated delivery");
            if (t % 5 == 0) offer(level, mayor, town, hall, t);
            if (item == null) return false;
        }
        var stock = TownStorage.siteAndWarehouse(level, town, hall);
        int powder = TownStorage.count(stock, MEAL);
        int cargo = inventory(level, town, MEAL);
        int batch = RED.equals(item) ? 3 : 2;
        var plan = hall.type().buildSteps(hall.level);
        placed = 0;
        for (int i = before; i < hall.placedSteps; i++) if (item.equals(plan.get(i).requiredItem())) placed++;
        boxed = TownStorage.count(stock, item);
        held = inventory(level, town, item);
        int flowers = placed + held + boxed;
        check((powder + cargo) * batch + flowers == batch, "flower accounting at " + t
                + " meal=" + powder + "+" + cargo + " flowers=" + placed + "+" + held + "+" + boxed);
        if (!reload && !carried && cargo == 1) {
            carried = true;
            Civitas.LOGGER.info("FLOWER carried one meal at {} steps={}", t, hall.placedSteps);
        }
        var target = TownStructures.targetFor(hall, plan.get(before));
        String confirmation = hall.typeName() + "已种下" + (RED.equals(item) ? "虞美人" : "蒲公英")
                + "（" + target.pos().toShortString() + "），施工进度 ";
        long replies = SurvivalStartSmoke.confirmations(confirmation);
        check(item.equals(target.itemId()) && replies <= 1 && (placed > 0 || replies == 0), "premature or duplicate reply");
        if (reload) {
            check(replies == 0, "confirmation replayed");
            check(placed > 0 && flowers == batch, "lost flowers after save");
            return t > duration;
        }
        if (placed > 0 && firstPlaced == 0) firstPlaced = t;
        if (carried && firstPlaced > 0 && t - firstPlaced >= 60 && t - sentAt >= 100 && replies == 1) return true;
        check(t <= duration, "no pickup, craft or placement after request");
        return false;
    }

    private void offer(ServerLevel level, ServerPlayer mayor, Town town, BuildingInstance hall, int t) throws IOException {
        var target = TownStructures.currentBuildTarget(hall);
        if (target == null || !(RED.equals(target.itemId()) || YELLOW.equals(target.itemId()))) return;
        var box = new BlockPos(hall.siteChestX, hall.siteChestY, hall.siteChestZ);
        for (var event : NewTownLive.gatherNoticeEvents(level, hall.id)) {
            if (!"shortage-notice".equals(event.action()) || !target.itemId().equals(event.itemId())
                    || !hall.id.toString().equals(event.siteId()) || !target.pos().equals(new BlockPos(event.x(), event.y(), event.z()))
                    || !event.detail().contains("也可只补骨粉×1") || !SurvivalStartSmoke.received(event.detail(), town)
                    || level.getGameTime() - event.tick() > 200) continue;
            boolean red = RED.equals(event.itemId());
            int batch = red ? 3 : 2;
            check(event.count() > 0 && event.count() <= batch && event.detail().contains(box.toShortString())
                    && event.detail().contains((red ? "虞美人" : "蒲公英") + "×" + event.count()), "different request");
            var worker = (CitizenEntity) level.getEntity(UUID.fromString(event.actorId()));
            var stock = TownStorage.siteAndWarehouse(level, town, hall);
            if (worker == null || worker.countItem("minecraft:oak_sapling") < batch - 1) continue;
            for (String id : List.of(event.itemId(), MEAL, "minecraft:bone"))
                if (TownStorage.count(stock, id) + inventory(level, town, id) > 0) return;
            deliver(level, mayor, box, Items.BONE_MEAL, 1);
            check(TownStorage.count(List.of(TownStorage.siteContainer(level, hall)), MEAL) == 1, "wrong box");
            item = event.itemId();
            before = hall.placedSteps;
            sentAt = t;
            Files.writeString(receipt, String.join(" ", world, town.id.toString(), hall.id.toString(), delivery,
                    item, Integer.toString(before), MEAL, "1"), StandardOpenOption.CREATE_NEW);
            Civitas.LOGGER.info("FLOWER supplied one meal tick={} step={} grower={} {}", t, before, event.actorId(), event.detail());
            return;
        }
    }

    static void deliver(ServerLevel level, ServerPlayer mayor, BlockPos box, net.minecraft.world.item.Item item, int count) {
        // Only move the test player. Use the vanilla chest menu, leaving workers and stock untouched.
        var home = mayor.position();
        check(level.isEmptyBlock(box.above()) && level.isEmptyBlock(box.above(2)), "blocked site chest");
        mayor.teleportTo(box.getX() + .5, box.getY() + 1, box.getZ() + .5);
        var provider = level.getBlockState(box).getMenuProvider(level, box);
        check(provider != null && mayor.openMenu(provider).isPresent()
                && mayor.containerMenu instanceof ChestMenu && mayor.containerMenu.stillValid(mayor), "site chest menu");
        var bag = mayor.getInventory();
        int slot = bag.getFreeSlot();
        check(slot >= 0 && bag.countItem(item) == 0, "test player inventory");
        bag.setItem(slot, new ItemStack(item, count));
        var source = mayor.containerMenu.slots.stream().filter(s -> s.container == bag && s.getItem().is(item))
                .findFirst().orElseThrow();
        mayor.containerMenu.clicked(source.index, 0, ClickType.QUICK_MOVE, mayor);
        mayor.closeContainer();
        mayor.teleportTo(home.x, home.y, home.z);
        check(bag.getItem(slot).isEmpty() && bag.countItem(item) == 0, "supply not transferred");
    }

    private static int inventory(ServerLevel level, Town town, String id) {
        int total = 0;
        for (var member : town.aliveCitizens()) {
            if (!(level.getEntity(member.entityId) instanceof CitizenEntity worker)) throw new AssertionError("missing citizen");
            total += worker.countItem(id);
        }
        return total;
    }

    String result(Town town, BuildingInstance hall) {
        return "PASS FLOWER " + (reload ? "RESTART " : "DELIVERY ") + world + " " + delivery + " " + town.id + " "
                + hall.id + " " + before + "->" + hall.placedSteps + " meal=1 " + item + "=" + placed + "+" + held + "+" + boxed;
    }

    private static void check(boolean ok, String why) {
        if (!ok) throw new AssertionError(why);
    }
}
