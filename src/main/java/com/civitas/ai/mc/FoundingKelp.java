package com.civitas.ai.mc;

import com.civitas.Civitas;
import com.civitas.entity.CitizenBlocks;
import com.civitas.entity.CitizenEntity;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;

/** One worker's shallow-water search. Only the unspent harvest travels with a saved worker. */
final class FoundingKelp {
    static final String ITEM = "minecraft:kelp";
    static final int DEPTH = 6;
    static final int BATCH = 12;
    private static final int COLUMNS = 256;
    private static final String TAG = "civitas_compost_kelp_";
    private int column;
    private BlockPos tip;
    private boolean distant;
    private boolean diving, checkedCargo;
    private long retry, deadline, nextCut;

    static int held(CompoundTag data, String site, int actual) {
        return Math.max(0, Math.min(actual, Math.min(BATCH, data.getInt(TAG + site))));
    }

    static void mark(CompoundTag data, String site, int amount) {
        if (amount > 0) data.putInt(TAG + site, Math.min(amount, BATCH));
        else data.remove(TAG + site);
    }

    static int limit(int stage) {
        return Math.clamp((7 - stage) * 3, 0, BATCH);
    }

    // Measure the return to the bin once, not each successive tip in the patch.
    static boolean distant(BlockPos bin, BlockPos first) {
        long dx = first.getX() - bin.getX(), dz = first.getZ() - bin.getZ();
        return dx * dx + dz * dz > NewTownScan.NEAR * NewTownScan.NEAR;
    }

    static int tripLimit(int stage, boolean distant) {
        if (!distant || stage >= 7) return limit(stage);
        // At vanilla 30%, 10 attempts give >=85% for two levels and 6
        // give >=85% for one. Never exceed the original 12-item batch.
        return stage == 6 ? 6 : stage == 5 ? 10 : BATCH;
    }

    // Provision only a single hungry hauler. Compost travel allowances
    // never increase the amount collected for dinner.
    static int mealLimit(long since, long now, int need, int room, boolean carryingOrder) {
        if (since < 0 || now - since < com.civitas.town.CitizenMigration.DAY_TICKS
                || need <= 0 || room < need || carryingOrder) return 0;
        return Math.min(2, need);
    }

    // Visit the centre first, then alternate to either side, with no repeated columns.
    static int offset(int index) {
        return index % 2 == 0 ? index / 2 : -1 - index / 2;
    }

    static boolean eligible(ServerLevel level, BlockPos origin, int radius, BlockPos p, int surface,
                            Predicate<BlockPos> allowed) {
        if (p.getY() >= surface || surface - p.getY() > DEPTH
                || origin.distSqr(p) > (long) radius * radius || !level.isLoaded(p)
                || !level.getBlockState(p).is(Blocks.KELP)
                || !level.getBlockState(p.below()).is(Blocks.KELP_PLANT)
                || !allowed.test(p) || !allowed.test(p.below())) return false;
        // A continuous column of open water and room to breathe above it.
        for (int y = p.getY() + 1; y < surface; y++) {
            var state = level.getBlockState(p.atY(y));
            if (!state.is(Blocks.WATER) || !state.getFluidState().isSource()) return false;
        }
        return level.isEmptyBlock(p.atY(surface)) && level.isEmptyBlock(p.atY(surface + 1));
    }

    private static int surface(ServerLevel level, BlockPos p) {
        return level.getHeight(Heightmap.Types.WORLD_SURFACE, p.getX(), p.getZ());
    }

    private static BlockPos atColumn(ServerLevel level, BlockPos origin, int radius, long now,
                                     Predicate<BlockPos> allowed, Map<BlockPos, Long> skipped, BlockPos probe) {
        if (!level.isLoaded(probe)) return null;
        int top = surface(level, probe);
        for (int depth = 1; depth <= DEPTH; depth++) {
            var p = probe.atY(top - depth);
            var state = level.getBlockState(p);
            if (state.is(Blocks.WATER)) continue;
            if (state.is(Blocks.KELP) && skipped.getOrDefault(p, 0L) <= now
                    && eligible(level, origin, radius, p, top, allowed)) return p;
            break;
        }
        return null;
    }

    // The walk back can take a full minute. Prefer a new tip on this
    // stem, then nearby plants, without restarting a town-wide search.
    static BlockPos nearby(BlockPos cut, Function<BlockPos, BlockPos> lookup) {
        var next = lookup.apply(cut);
        if (next != null) return next;
        double best = Double.POSITIVE_INFINITY;
        for (int dx = -7; dx <= 7; dx++) {
            for (int dz = -7; dz <= 7; dz++) {
                int horizontal = dx * dx + dz * dz;
                if (horizontal == 0 || horizontal > 49 || horizontal >= best) continue;
                var p = lookup.apply(cut.offset(dx, 0, dz));
                if (p != null && p.distSqr(cut) < best) {
                    best = p.distSqr(cut);
                    next = p;
                }
            }
        }
        return next;
    }

    private BlockPos find(ServerLevel level, BlockPos origin, int radius, long now,
                          Predicate<BlockPos> allowed, Map<BlockPos, Long> skipped) {
        int r = Math.min(radius, NewTownScan.FAR), width = 2 * r + 1;
        for (int i = 0; i < COLUMNS; i++) {
            if (column >= width * width) {
                column = 0;
                retry = now + 600;
                break;
            }
            int dx = offset(column % width), dz = offset(column / width);
            column++;
            if (dx * dx + dz * dz > r * r) continue;
            var found = atColumn(level, origin, radius, now, allowed, skipped, origin.offset(dx, 0, dz));
            if (found != null) return found;
        }
        return null;
    }

    static Vec3 heading(Vec3 from, BlockPos to) {
        var delta = new Vec3(to.getX() + .5 - from.x, 0, to.getZ() + .5 - from.z);
        return delta.horizontalDistanceSqr() > 2.25 ? delta.normalize() : Vec3.ZERO;
    }

    // Ground navigation cannot accept a partial route ending in open water.
    // Use one physical stroke while the next cell is clear water, then give
    // control back to normal pathfinding at shore or an obstacle.
    static boolean swim(ServerLevel level, CitizenEntity worker, BlockPos to) {
        if (!worker.isInWater() || worker.horizontalCollision) return false;
        var direction = heading(worker.position(), to);
        if (direction == Vec3.ZERO) return false;
        var ahead = BlockPos.containing(worker.position().add(direction));
        if (!level.isLoaded(ahead) || !level.getFluidState(ahead).is(FluidTags.WATER)
                || !level.getBlockState(ahead).getCollisionShape(level, ahead).isEmpty()) return false;
        var head = ahead.above();
        if (!level.isEmptyBlock(head) && (!level.getFluidState(head).is(FluidTags.WATER)
                || !level.getBlockState(head).getCollisionShape(level, head).isEmpty())) return false;
        worker.getNavigation().stop();
        double dy = worker.getDeltaMovement().y;
        worker.setDeltaMovement(direction.x * .12, worker.isUnderWater() ? Math.max(dy, .08) : dy, direction.z * .12);
        return true;
    }

    boolean gathering() {
        return tip != null;
    }

    boolean diving() {
        return diving;
    }

    static boolean resumeMeal(int actual, int marked, int need, boolean inWater, int air) {
        return actual == 1 && marked == 1 && need == 2 && inWater && air >= 275;
    }

    boolean gather(ServerLevel level, CitizenEntity worker, BlockPos origin, int radius, String site,
                   BlockPos bin, int stage, long now, CompoundTag data, Map<BlockPos, Long> skipped,
                   Predicate<BlockPos> allowed, Consumer<BlockPos> move, Consumer<String> activity, int mealLimit) {
        diving = false;
        boolean meal = mealLimit > 0;
        int actual = worker.countItem(ITEM);
        int cargo = held(data, site, actual);
        boolean firstCheck = !checkedCargo;
        checkedCargo = true;
        if (actual != cargo || cargo >= (meal ? mealLimit : tripLimit(stage, distant)) || worker.getAirSupply() < 200) {
            tip = null;
            return false;
        }
        if (tip == null) {
            if (now < retry || worker.getAirSupply() < 275) return false;
            if (cargo == 0) {
                tip = find(level, origin, radius, now, allowed, skipped);
            } else {
                // A save can split a two-serving trip. Check the local patch just once
                // after loading. Never start a fresh search while carrying food.
                if (!firstCheck || !resumeMeal(actual, cargo, mealLimit, worker.isInWater(), worker.getAirSupply()))
                    return false;
                tip = nearby(worker.blockPosition(),
                        probe -> atColumn(level, origin, radius, now, allowed, skipped, probe));
                if (tip != null) Civitas.LOGGER.info("Ration resume worker={} pos={} held={} air={}",
                        worker.getUUID(), tip, cargo, worker.getAirSupply());
            }
            if (tip == null) return false;
            distant = distant(bin, tip);
            deadline = now + (cargo == 0 ? 1200 : 800);
        }
        if (!level.isLoaded(tip) || now >= deadline
                || !eligible(level, origin, radius, tip, surface(level, tip), allowed)) {
            skipped.put(tip, now + 600);
            tip = null;
            return false;
        }
        if (now < nextCut) return true;
        if (!CitizenBlocks.inReach(worker, tip)) {
            int top = surface(level, tip);
            double dx = tip.getX() + .5 - worker.getX(), dz = tip.getZ() + .5 - worker.getZ();
            if (!worker.isInWater() || dx * dx + dz * dz > 2.25) {
                if (!swim(level, worker, tip)) move.accept(tip.atY(top - 1));
                activity.accept(meal ? "去浅水采海带做口粮" : "去浅水采海带堆肥");
            } else {
                worker.getNavigation().stop();
                worker.setDeltaMovement(dx * .12, -.18, dz * .12);
                diving = true;
                activity.accept("下潜采海带");
            }
            return true;
        }
        var cut = tip;
        if (!CitizenBlocks.destroy(level, worker, cut) || worker.countItem(ITEM) != cargo + 1) {
            skipped.put(cut, now + 600);
            tip = null;
            return false;
        }
        mark(data, site, cargo + 1);
        activity.accept(meal ? "留根采海带做口粮" : "留根采海带堆肥");
        Civitas.LOGGER.info("{} gathered kelp worker={} pos={} held={} water={} root={}", meal ? "Ration" : "Compost", worker.getUUID(),
                cut, cargo + 1, level.getBlockState(cut).is(Blocks.WATER), level.getBlockState(cut.below()).is(Blocks.KELP));
        if (cargo == 0) {
            deadline = now + 800;
            if (meal) Civitas.LOGGER.info("Ration kelp trip worker={} limit={}", worker.getUUID(), mealLimit);
            else Civitas.LOGGER.info("Compost kelp trip worker={} stage={} distant={} limit={}",
                        worker.getUUID(), stage, distant, tripLimit(stage, distant));
        }
        nextCut = now + 10;
        tip = cargo + 1 < (meal ? mealLimit : tripLimit(stage, distant)) && worker.getAirSupply() >= 240
                ? nearby(cut, probe -> atColumn(level, origin, radius, now, allowed, skipped, probe)) : null;
        return true;
    }
}
