package com.civitas.town;

import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;

/** A shared exterior stair. Each riser is supported from the preceding tread.
 * Only the completed prefix belongs to the town. Travel leases are transient. */
public final class WorkRamp {
    public static final String MATERIAL = "minecraft:oak_planks";
    public static final int MAX_RISE = 12;
    private final List<BlockPos> cells = new ArrayList<>();
    private int built;
    private BlockPos landing;
    private BlockPos entry;
    private UUID builder;
    private long lease;
    private long retry;
    private int failures;
    private boolean retiring;
    private final Set<BlockPos> disowned = new HashSet<>();
    public enum Issue {
        NONE(""), STOCK("缺橡木板"), ROUTE("取料路线受阻"), FULL("背包已满"),
        OCCUPIED("等待让行"), DAMAGE("通道损坏"), UNLOADED("等待区块加载"), ACCESS("入口受阻");
        public final String label;
        Issue(String label) { this.label = label; }
    }
    private Issue issue = Issue.NONE;
    public Issue issue() { return issue; }
    public boolean assigned(UUID id, long now) { return id != null && id.equals(builder) && lease > now; }
    public void pause(long now, Issue reason) {
        issue = reason;
        postpone(now);
    }
    public void invalidate(BlockPos pos) {
        if (owns(pos)) {
            disowned.add(pos.immutable());
            retire();
            issue = Issue.DAMAGE;
        }
    }
    public static void onBreak(net.neoforged.neoforge.event.level.BlockEvent.BreakEvent event) {
        if (event.isCanceled() || !(event.getLevel() instanceof ServerLevel level)) return;
        var state = event.getState();
        if (state.is(Blocks.DIRT) || state.is(Blocks.COBBLESTONE) || state.is(Blocks.LADDER) || state.is(Blocks.SCAFFOLDING)) {
            for (var worker : level.getEntitiesOfClass(com.civitas.entity.CitizenEntity.class,
                    new AABB(event.getPos()).inflate(64))) worker.civitasGoal.forgetPad(event.getPos());
        }
        if (!state.is(Blocks.OAK_PLANKS)) return;
        for (Town town : TownSavedData.get(level.getServer()).towns()) {
            if (!town.dimension.equals(level.dimension())) continue;
            for (BuildingInstance site : town.buildings.values()) {
                if (site.ramp.owns(event.getPos())) {
                    site.ramp.invalidate(event.getPos());
                    TownManager.markDirty(level);
                }
            }
        }
    }

    public BlockPos landing() { return landing; }
    public BlockPos entry() { return entry; }
    public int built() { return built; }
    public int size() { return cells.size(); }
    public boolean ready() { return built > 0 && built == size() && !retiring; }
    public boolean retiring() { return retiring; }
    public boolean active() { return !cells.isEmpty(); }
    public boolean owns(BlockPos p) { return !disowned.contains(p) && cells.subList(0, built).contains(p); }
    public BlockPos next() { return retiring ? (built == 0 ? null : cells.get(built - 1))
            : built == size() ? null : cells.get(built); }
    public boolean acquire(UUID id, long now) {
        if (now < retry || (builder != null && !id.equals(builder) && now < lease)) return false;
        builder = id;
        lease = now + 180;
        return true;
    }
    public void postpone(long now) {
        builder = null;
        retry = now + Math.min(200, 20L * ++failures);
    }
    public void retire() {
        retiring = true;
        builder = null;
        retry = 0;
        if (built == 0) reset();
    }
    private void reset() {
        cells.clear();
        disowned.clear();
        issue = Issue.NONE;
        landing = entry = null;
        built = failures = 0;
        builder = null;
        retiring = false;
        retry = 0;
    }

    public static boolean open(ServerLevel level, BlockPos p) {
        return level.hasChunkAt(p) && level.getWorldBorder().isWithinBounds(p)
                && !level.isOutsideBuildHeight(p) && level.getBlockState(p).isAir();
    }
    private static boolean floor(ServerLevel level, BlockPos pos) {
        return level.hasChunkAt(pos) && level.getBlockState(pos).isFaceSturdy(level, pos, Direction.UP);
    }
    public static boolean occupied(ServerLevel level, BlockPos p) {
        return !level.getEntitiesOfClass(LivingEntity.class, new AABB(p)).isEmpty();
    }

    /** Enumerate from finished perimeter floors downwards. The run may
     * start perpendicular to the facade or turn parallel just outside it. */
    public boolean plan(ServerLevel level, Town town, BuildingInstance site, BlockPos goal, BlockPos feet) {
        if (active() || site.type() == null || level.getGameTime() < retry) return false;
        Set<BlockPos> reserved = new HashSet<>();
        for (var step : site.type().buildSteps(site.level))
            reserved.add(TownStructures.worldPos(site, step.x(), step.y(), step.z()));
        Set<BlockPos> blocked = new HashSet<>(reserved);
        for (BuildingInstance other : town.buildings.values()) {
            if (other == site || other.type() == null || other.corePos().distSqr(goal) > 64 * 64) continue;
            for (var step : other.type().buildSteps(other.level))
                blocked.add(TownStructures.worldPos(other, step.x(), step.y(), step.z()));
        }
        double best = Double.MAX_VALUE;
        for (BlockPos deck : reserved.stream().sorted().toList()) {
            int rise = deck.getY() - site.originY;
            if (rise < 3 || rise > MAX_RISE || deck.getY() > goal.getY() + 1
                    || deck.distSqr(goal) > 100 || !floor(level, deck)
                    || !open(level, deck.above()) || !open(level, deck.above(2))) continue;
            for (Direction out : Direction.Plane.HORIZONTAL) {
                BlockPos head = deck.relative(out);
                if (blocked.contains(head) || !open(level, head)) continue;
                for (Direction run : List.of(out, out.getClockWise(), out.getCounterClockWise())) {
                    List<BlockPos> flight = new ArrayList<>();
                    for (int i = 0; i < MAX_RISE; i++) {
                        BlockPos tread = head.relative(run, i).below(i);
                        if (blocked.contains(tread) || !open(level, tread)
                                || !open(level, tread.above()) || !open(level, tread.above(2))
                                || !open(level, tread.above(3)) || blocked.contains(tread.above())
                                || blocked.contains(tread.above(2))) break;
                        flight.add(tread);
                        BlockPos below = tread.below();
                        if (floor(level, below)) {
                            BlockPos start = tread.relative(run);
                            if (i < 1 || !floor(level, start.below()) || !open(level, start)
                                    || !open(level, start.above()) || !open(level, start.above(2))) break;
                            double score = deck.distSqr(goal) + 3 * Math.abs(goal.getY() - deck.getY())
                                    + 0.08 * feet.distSqr(start) + flight.size();
                            if (score < best) {
                                best = score;
                                cells.clear();
                                cells.addAll(flight.reversed());
                                entry = start;
                                landing = deck.above();
                            }
                            break;
                        }
                        if (blocked.contains(below) || !open(level, below)) break;
                        flight.add(below);
                    }
                }
            }
        }
        if (!active()) retry = level.getGameTime() + 120;
        return active();
    }

    /** Bridge from the old stair head when a later course closes the original landing. */
    public boolean extend(ServerLevel level, BuildingInstance site, BlockPos goal) {
        if (!ready() || size() >= 40 || level.getGameTime() < retry) return false;
        Set<BlockPos> reserved = new HashSet<>();
        for (var step : site.type().buildSteps(site.level))
            reserved.add(TownStructures.worldPos(site, step.x(), step.y(), step.z()));
        record Route(BlockPos tip, List<BlockPos> path) {}
        BlockPos start = cells.getLast();
        ArrayDeque<Route> pending = new ArrayDeque<>();
        pending.add(new Route(start, List.of()));
        Set<BlockPos> seen = new HashSet<>(cells);
        double best = Double.MAX_VALUE;
        List<BlockPos> chosen = null;
        BlockPos exit = null;
        while (!pending.isEmpty() && seen.size() < 512) {
            Route route = pending.remove();
            BlockPos tip = route.tip();
            for (Direction dir : Direction.Plane.HORIZONTAL) {
                BlockPos link = tip.relative(dir);
                for (int up = 0; up <= 1; up++) {
                    BlockPos candidate = link.above(up);
                    if (candidate.getY() > goal.getY() + 2 || !open(level, candidate.above())
                            || !open(level, candidate.above(2))) continue;
                    if (floor(level, candidate) && reserved.contains(candidate) && !route.path().isEmpty()
                            && candidate.getY() >= goal.getY() - 2) {
                        double score = candidate.distSqr(goal) + route.path().size() * 1.8
                                + (reserved.contains(candidate.above()) ? 12 : 0);
                        if (score < best) {
                            best = score;
                            chosen = route.path();
                            exit = candidate.above();
                        }
                    }
                    if (route.path().size() >= 10 || size() + route.path().size() + up + 1 > 40
                            || !open(level, link) || !open(level, candidate) || reserved.contains(link)
                            || reserved.contains(candidate) || reserved.contains(candidate.above())
                            || !open(level, tip.above(2 + up)) || route.path().contains(link)
                            || cells.contains(link) || !seen.add(candidate)) continue;
                    List<BlockPos> path = new ArrayList<>(route.path());
                    path.add(link);
                    if (up == 1) path.add(candidate);
                    pending.add(new Route(candidate, path));
                }
            }
        }
        if (chosen == null) {
            retry = level.getGameTime() + 160;
            return false;
        }
        cells.addAll(chosen);
        landing = exit;
        retry = 0;
        return true;
    }

    /** Short, climbable waypoints for a navigator that tries to jump straight
     * to the roof. Skip the lower block of each two-block riser. */
    public BlockPos waypoint(ServerLevel level, BlockPos feet, BlockPos goal) {
        if (built < 3 || retiring || goal.getY() < entry.getY() + 3 || feet.getY() >= goal.getY() - 1
                || feet.distSqr(entry) > 22 * 22 || goal.distSqr(landing) > 16 * 16) return null;
        int nearest = -1;
        double best = 9;
        for (int i = 0; i < built; i++) {
            BlockPos tread = cells.get(i);
            if (i + 1 < built && cells.get(i + 1).equals(tread.above())) continue;
            BlockPos stand = tread.above();
            if (stand.getY() > feet.getY() + 1 || !open(level, stand) || !open(level, stand.above())) continue;
            double distance = feet.distSqr(stand);
            if (distance <= best) {
                nearest = i;
                best = distance;
            }
        }
        if (nearest < 0) return feet.getY() <= entry.getY() + 1 ? entry : null;
        BlockPos next = null;
        for (int i = nearest + 1; i < built; i++) {
            BlockPos tread = cells.get(i);
            if (i + 1 < built && cells.get(i + 1).equals(tread.above())) continue;
            if (!open(level, tread.above()) || !open(level, tread.above(2))) break;
            next = tread.above();
            if (next.getY() >= feet.getY() + 2 || next.distSqr(feet) >= 9) break;
        }
        return next;
    }

    public BlockPos workStand() {
        int previous = retiring ? built - 2 : built - 1;
        if (previous >= 0 && cells.get(previous).above().equals(next())) previous--;
        return previous < 0 ? entry : cells.get(previous).above();
    }
    public boolean supported(ServerLevel level) {
        BlockPos p = next();
        if (p == null || !open(level, p) || occupied(level, p)) return false;
        if (built == 0) return floor(level, p.below());
        BlockPos previous = cells.get(built - 1);
        return previous.distManhattan(p) == 1 && level.getBlockState(previous).is(Blocks.OAK_PLANKS);
    }
    public void placed() {
        issue = Issue.NONE;
        built++;
        failures = 0;
        if (ready()) builder = null;
    }
    public void removed() {
        disowned.remove(next());
        if (--built == 0) reset();
    }
    /** Never reclaim a missing/replaced section as town property. */
    public boolean inspect(ServerLevel level) {
        for (int i = 0; i < built; i++) {
            BlockPos p = cells.get(i);
            if (level.hasChunkAt(p) && !level.getBlockState(p).is(Blocks.OAK_PLANKS)) {
                if (owns(p)) { invalidate(p); return true; }
            }
        }
        return false;
    }

    public void save(CompoundTag parent) {
        if (!active()) return;
        CompoundTag tag = new CompoundTag();
        tag.putLongArray("Cells", cells.stream().mapToLong(BlockPos::asLong).toArray());
        tag.putLong("Entry", entry.asLong());
        tag.putLong("Landing", landing.asLong());
        tag.putInt("Built", built);
        tag.putBoolean("Retire", retiring);
        tag.putLongArray("Disowned", disowned.stream().mapToLong(BlockPos::asLong).toArray());
        parent.put("WorkRamp", tag);
    }
    public void load(CompoundTag parent, BlockPos center) {
        reset();
        if (!parent.contains("WorkRamp", Tag.TAG_COMPOUND)) return;
        CompoundTag tag = parent.getCompound("WorkRamp");
        long[] data = tag.getLongArray("Cells");
        if (data.length < 3 || data.length > 40) return;
        BlockPos from = BlockPos.of(tag.getLong("Entry"));
        BlockPos to = BlockPos.of(tag.getLong("Landing"));
        BlockPos prev = from;
        for (int i = 0; i < data.length; i++) {
            BlockPos p = BlockPos.of(data[i]);
            if (p.distSqr(center) > 64 * 64 || prev.distManhattan(p) != 1
                    || p.getY() < prev.getY() || p.getY() > from.getY() + MAX_RISE
                    || (p.getY() > prev.getY() && (i == 0 || cells.get(i - 1).getY()
                        > (i < 2 ? from : cells.get(i - 2)).getY())) || cells.contains(p)) { reset(); return; }
            cells.add(p);
            prev = p;
        }
        if (prev.above(to.getY() - prev.getY()).distManhattan(to) != 1 || to.getY() < prev.getY() + 1 || to.getY() > prev.getY() + 2) { reset(); return; }
        landing = to;
        entry = from;
        built = Math.clamp(tag.getInt("Built"), 0, data.length);
        if (tag.getBoolean("Retire")) {
            retire();
            for (long packed : tag.getLongArray("Disowned")) {
                BlockPos p = BlockPos.of(packed);
                if (owns(p)) disowned.add(p);
            }
        }
    }
}
