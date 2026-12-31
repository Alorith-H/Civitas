package com.civitas.ai.mc;

import com.civitas.Civitas;
import com.civitas.ai.mc.build.McBuildModule;
import com.civitas.ai.mc.nav.McNavPassage;
import com.civitas.ai.mc.settle.McSettleSession;
import com.civitas.entity.CitizenBlocks;
import com.civitas.entity.CitizenEntity;
import com.civitas.town.BuildingInstance;
import com.civitas.town.CitizenHappiness;
import com.civitas.town.TownStructures;
import java.util.LinkedHashSet;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.entity.CampfireBlockEntity;

/** Cook a worker's surplus harvest on the built hall hearth. Vanilla owns
 * the cooking timer, the ejected item and its pickup, even across a reload. */
final class FoundingCampfire {
    private static final String WAIT = "civitas_campfire_until_";
    private static final int PICKUP_TICKS = 80;
    private UUID hall;
    private BlockPos fire, stand;
    private int readyStep;
    private long approachUntil, retry;
    private UUID leftover;
    private long walkUntil, nextSearch;

    static int portions(int need, int held, int marked, int room) {
        if (held != marked || held <= 0 || need <= 0 || room <= 0) return 0;
        return Math.min(2, Math.min(need, Math.min(held, room)));
    }

    static boolean canServeFirst(long since, long first, int required, int placed, int room, boolean hasFood) {
        return since >= 0 && since < first && required > 0 && required <= placed && room >= required && !hasFood;
    }

    /** A hauler still fit for work can make a trip for a hungrier builder.
     *  Do not interrupt a delivery or increase the usual two-serving limit. */
    static int reliefPortions(int cookHunger, int dinerHunger, int need, boolean carryingOrder) {
        if (carryingOrder || CitizenHappiness.hungry(cookHunger) || !CitizenHappiness.hungry(dinerHunger)
                || need < 1 || need > 2) return 0;
        return need;
    }

    private void locate(BuildingInstance site) {
        if (site.id.equals(hall)) return;
        hall = site.id;
        fire = stand = null;
        readyStep = 0;
        retry = approachUntil = 0;
        var plan = site.type().buildSteps(site.level);
        for (int i = 0; i < plan.size(); i++) {
            var step = plan.get(i);
            if (NewTownBrain.wildflower(step.requiredItem())) readyStep = i + 1;
            if (fire == null && "minecraft:campfire".equals(step.requiredItem())) {
                var target = TownStructures.targetFor(site, step);
                if (target != null) {
                    fire = target.pos();
                    readyStep = i + 1;
                }
            }
        }
    }

    private boolean safeStand(ServerLevel level, CitizenEntity citizen, BlockPos p) {
        return McNavPassage.canStand(level, p) && CitizenBlocks.clearSight(level, p, fire, citizen);
    }

    private BlockPos approach(ServerLevel level, CitizenEntity citizen) {
        if (stand != null && safeStand(level, citizen, stand)) return stand;
        var spots = new LinkedHashSet<BlockPos>();
        for (var dir : Direction.Plane.HORIZONTAL) {
            var p = fire.relative(dir);
            if (safeStand(level, citizen, p)) spots.add(p);
        }
        if (spots.contains(citizen.blockPosition())) return citizen.blockPosition();
        if (spots.isEmpty()) return null;
        var path = citizen.getNavigation().createPath(spots, 0);
        if (path == null || path.getEndNode() == null) return null;
        var end = path.getEndNode().asBlockPos();
        return spots.contains(end) ? end : null;
    }

    private boolean pause(long now) {
        stand = null;
        retry = now + 200;
        return false;
    }

    private CampfireBlockEntity hearth(ServerLevel level, BuildingInstance site) {
        if (site.type() == null) return null;
        locate(site);
        if (fire == null || site.placedSteps < readyStep || !level.isLoaded(fire)) return null;
        var state = level.getBlockState(fire);
        if (!state.is(Blocks.CAMPFIRE) || !state.getValue(CampfireBlock.LIT)
                || McBuildModule.playerLocked(level, fire.getX(), fire.getY(), fire.getZ())) return null;
        return level.getBlockEntity(fire) instanceof CampfireBlockEntity block ? block : null;
    }

    static boolean pickupWindow(long now, long until, int age) {
        // The block entity and the ejected item may tick on the same server tick.
        return until > now && age >= 0 && age <= PICKUP_TICKS
                && until - now <= PICKUP_TICKS + 1 - age;
    }

    boolean awaitingDrop(ServerLevel level, BuildingInstance site, CompoundTag data, ItemEntity item) {
        return pickupWindow(level.getGameTime(), data.getLong(WAIT + site.id), item.getAge())
                && hearth(level, site) != null && fire.closerToCenterThan(item.position(), 2.0);
    }

    static boolean canCollect(long now, long until, int age) {
        return until > now ? pickupWindow(now, until, age) : age > PICKUP_TICKS;
    }

    boolean walkingTo(UUID item, long now) {
        return item.equals(leftover) && now < walkUntil;
    }

    private boolean available(ServerLevel level, ItemEntity item, long now, long until) {
        var p = item.blockPosition();
        return item.isAlive() && item.onGround() && !item.hasPickUpDelay() && item.getOwner() == null
                && item.getItem().is(Items.DRIED_KELP) && !CitizenEntity.isReserved(item.getItem())
                && canCollect(now, until, item.getAge()) && fire.closerToCenterThan(item.position(), 3)
                && level.isLoaded(p) && !McBuildModule.playerLocked(level, p.getX(), p.getY(), p.getZ())
                && McNavPassage.canStand(level, p);
    }

    // A cooked item can bounce past the far side of the fire. Only walk
    // to the drop; ordinary citizen pickup and eating own both transfers.
    boolean recover(ServerLevel level, BuildingInstance site, CitizenEntity citizen, CompoundTag data,
                    long now, Predicate<UUID> taken, Consumer<BlockPos> move) {
        if (leftover == null && now < nextSearch) return false;
        if (leftover == null) nextSearch = now + 20;
        if (hearth(level, site) == null || !fire.closerToCenterThan(citizen.position(), 12)) {
            leftover = null;
            return false;
        }
        long until = data.getLong(WAIT + site.id);
        if (leftover == null) {
            var drops = level.getEntitiesOfClass(ItemEntity.class, new net.minecraft.world.phys.AABB(fire).inflate(3),
                    item -> available(level, item, now, until) && !taken.test(item.getUUID()));
            var drop = drops.stream().min(java.util.Comparator.comparingDouble(item -> citizen.distanceToSqr(item))).orElse(null);
            if (drop == null || citizen.pickupBounds().intersects(drop.getBoundingBox())) return false;
            var path = citizen.getNavigation().createPath(drop.blockPosition(), 0);
            if (path == null || !path.canReach()) return false;
            leftover = drop.getUUID();
            walkUntil = now + 160;
            Civitas.LOGGER.info("Founding leftover worker={} pos={} age={}", citizen.getUUID(), drop.blockPosition(), drop.getAge());
        }
        if (now >= walkUntil || !(level.getEntity(leftover) instanceof ItemEntity item)
                || !available(level, item, now, until)) {
            leftover = null;
            nextSearch = now + 80;
            return false;
        }
        if (citizen.pickupBounds().intersects(item.getBoundingBox())) citizen.getNavigation().stop();
        else move.accept(item.blockPosition());
        citizen.setActivity("去营火旁捡干海带");
        return true;
    }

    BlockPos emptyFire(ServerLevel level, BuildingInstance site, CompoundTag data, long now) {
        if (now < retry || data.getLong(WAIT + site.id) > now) return null;
        var block = hearth(level, site);
        return block != null && block.getItems().stream().allMatch(ItemStack::isEmpty) ? fire : null;
    }

    boolean tend(ServerLevel level, BuildingInstance site, CitizenEntity citizen, NewTownBrain.Body worker,
                 McSettleSession session, CompoundTag data, int need, long now, Consumer<BlockPos> move,
                 BiFunction<BlockPos, Integer, CompoundTag> diner) {
        String key = WAIT + site.id;
        long until = data.getLong(key);
        if (until != 0 && now >= until) {
            data.remove(key);
            return pause(now);
        }
        if (now < retry || site.type() == null || need <= 0) return false;
        int held = worker.count(FoundingKelp.ITEM);
        int marked = FoundingKelp.held(data, site.id.toString(), held);
        int meals = portions(need, held, marked, worker.roomFor("minecraft:dried_kelp"));
        if (until == 0 && meals == 0) return false;
        var hearth = hearth(level, site);
        if (hearth == null) return false;
        if (until == 0 && hearth.getItems().stream().anyMatch(s -> !s.isEmpty())) return false;
        if (until == 0 && FoundingKelp.swim(level, citizen, fire)) {
            worker.activity("带海带游回市政厅营火");
            return true;
        }
        if (stand == null) approachUntil = now + 800;
        stand = approach(level, citizen);
        if (stand == null) return pause(now);
        if (!stand.equals(citizen.blockPosition()) || !CitizenBlocks.inReach(citizen, fire)) {
            if (now >= approachUntil) return pause(now);
            move.accept(stand);
            worker.activity("去市政厅营火烤海带");
            return true;
        }
        citizen.getNavigation().stop();
        if (until > now) {
            worker.activity("在营火旁等海带烤熟");
            return true;
        }
        int placed = 0;
        long pickupUntil = 0;
        for (int i = 0; i < meals; i++) {
            if (!NewTownBrain.settleTake(session, worker, FoundingKelp.ITEM, 1, "campfire-kelp")) break;
            ItemStack input = citizen.removeItem(FoundingKelp.ITEM, 1);
            var recipe = input.isEmpty() ? null : hearth.getCookableRecipe(input).orElse(null);
            var result = recipe == null ? ItemStack.EMPTY
                    : recipe.value().assemble(new SingleRecipeInput(input), level.registryAccess());
            int duration = recipe == null ? 0 : recipe.value().getCookingTime();
            if (!result.is(Items.DRIED_KELP) || result.getCount() != 1 || duration <= 0
                    || !hearth.placeFood(citizen, input, duration)) {
                if (!input.isEmpty()) citizen.addItem(input);
                NewTownBrain.settleGive(session, worker, FoundingKelp.ITEM, 1, "campfire-refund");
                break;
            }
            placed++;
            FoundingKelp.mark(data, site.id.toString(), marked - placed);
            pickupUntil = Math.max(pickupUntil, now + duration + PICKUP_TICKS);
            Civitas.LOGGER.info("Founding campfire worker={} pos={} held={} remaining={} duration={}",
                    worker.id(), fire, worker.count(FoundingKelp.ITEM), marked - placed, duration);
        }
        if (placed == 0) return pause(now);
        // Only a destination and deadline travel to the diner. The food
        // stays on the fire and can still be taken or lost in the world.
        CompoundTag waiting = diner.apply(fire, placed);
        waiting.putLong(key, pickupUntil);
        if (waiting != data) {
            retry = pickupUntil;
            stand = null;
        }
        worker.activity("在市政厅营火上烤海带");
        return true;
    }
}
