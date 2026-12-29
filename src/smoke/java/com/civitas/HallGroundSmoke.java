package com.civitas;

import com.civitas.ai.mc.NewTownAccessSavedData;
import com.civitas.block.StationBlock;
import com.civitas.entity.CitizenEntity;
import com.civitas.town.BuildingInstance;
import com.civitas.town.TownStorage;
import com.civitas.town.TownStructures;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LanternBlock;

/** Track deliveries after the initial run of planks, including mixed layers and the desk. */
final class HallGroundSmoke {
    private static final String STONE = "minecraft:cobblestone", WOOD = "minecraft:oak_planks";
    private static final Pattern ASK = Pattern.compile("缺 ([a-z_]+)×([1-9][0-9]?)；请补入其工地箱或共享仓库，补入后会自动续工。");
    private static final Path LOG = Path.of("ground-supply.txt");
    private static final String SCAFFOLD = "minecraft:scaffolding";
    private final Map<String, Integer> sent = new LinkedHashMap<>(), totals = new LinkedHashMap<>();
    private final int layer;
    private int start, end, checked = -1;
    private List<BlockPos> temporary = List.of();
    private String temporaryItem = "";
    private int recycled;
    private int scaffolds, standing, peaks, completionTick = -1;

    private final boolean midColumn;
    private static final Path COLUMN = Path.of("hall-column.txt");
    private BlockPos playerPost;
    private int loose;

    HallGroundSmoke(int layer) { this(layer, false); }
    HallGroundSmoke(int layer, boolean midColumn) {
        this.layer = layer;
        this.midColumn = midColumn;
    }

    void begin(BuildingInstance hall, String resume) throws IOException {
        var plan = hall.type().buildSteps(1);
        start = (int) plan.stream().takeWhile(step -> WOOD.equals(step.requiredItem())).count();
        end = (int) plan.stream().takeWhile(step -> step.y() <= layer).count();
        check(start == 155 && end == switch (layer) {
            case 0 -> 318;
            case 1 -> 466;
            case 4 -> 730;
            case 8 -> 1153;
            default -> throw new AssertionError("unsupported layer " + layer);
        }, "unexpected layer");
        for (int i = start; i < end; i++) {
            var step = plan.get(i);
            if (!TownStructures.isSoil(step.state())) totals.merge(step.requiredItem(), 1, Integer::sum);
        }
        if (resume == null) return;
        for (String line : Files.readAllLines(LOG)) {
            String[] parts = line.split(" ", 5);
            check(hall.id.toString().equals(parts[0]), "foreign supply log");
            record(parts[2], Integer.parseInt(parts[3]));
        }
        if (midColumn) {
            check(scaffolds == 6 && sent.entrySet().stream().allMatch(e ->
                    e.getValue() > 0 && e.getValue() <= totals.getOrDefault(e.getKey(), 0)), "invalid partial receipt");
        } else check(sent.equals(totals), "incomplete receipt " + sent);
    }

    private void record(String item, int count) {
        if (SCAFFOLD.equals(item)) scaffolds += count;
        else sent.merge(item, count, Integer::sum);
    }

    /** Return additional planks to include in the opening facilities and floor ledger. */
    int offer(ServerLevel level, BuildingInstance hall, CitizenEntity worker, String detail, int tick) throws IOException {
        var m = ASK.matcher(detail);
        if (!m.matches() || hall.placedSteps >= end) return 0;
        String item = "minecraft:" + m.group(1);
        int amount = Integer.parseInt(m.group(2));
        var depot = TownStorage.siteContainer(level, hall);
        var steps = hall.type().buildSteps(1);
        int needed = 0;
        for (int i = hall.placedSteps; i < end && steps.get(i).y() == steps.get(hall.placedSteps).y(); i++) {
            if (item.equals(steps.get(i).requiredItem())) needed++;
        }
        check(depot != null && TownStorage.foundationDepot(level, hall), "unavailable depot");
        if (SCAFFOLD.equals(item)) {
            var target = TownStructures.currentBuildTarget(hall);
            check(layer == 8 && target.pos().getY() >= hall.originY + 5 && worker.countItem(target.itemId()) > 0
                    && worker.countItem(item) + TownStorage.count(List.of(depot), item) == scaffolds
                    && amount + scaffolds <= 6, "unexpected scaffold order " + detail);
        } else check(TownStructures.currentBuildTarget(hall).itemId().equals(item) && totals.containsKey(item)
                && amount == Math.min(32, needed)
                && TownStorage.count(List.of(depot), item) == 0 && worker.countItem(item) == 0,
                "bad delivery " + detail + " need=" + needed + " step=" + hall.placedSteps);
        var stack = new ItemStack(BuiltInRegistries.ITEM.get(ResourceLocation.parse(item)), amount);
        check(!stack.isEmpty() && TownStorage.insertUnreserved(List.of(depot), stack) == 0, "deposit");
        record(item, amount);
        Files.writeString(LOG, hall.id + " " + tick + " " + item + " " + amount + " " + detail + "\n",
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        Civitas.LOGGER.info("HALL delivery {} at {} total={}", detail, hall.placedSteps,
                SCAFFOLD.equals(item) ? scaffolds : sent.get(item));
        checked = -1;
        return WOOD.equals(item) ? amount : 0;
    }

    void checkAccess(ServerLevel level, BuildingInstance hall, UUID worker) {
        var entry = NewTownAccessSavedData.get(level.getServer()).find(hall.id);
        if (entry != null && entry.column() != null) {
            check(entry.builderId().equals(worker) && entry.itemId().equals(SCAFFOLD)
                    && entry.planned().containsAll(entry.owned())
                    && entry.dimension().equals(level.dimension().location().toString()), "invalid column " + entry);
            entry = null; // Scaffolding is accounted separately from borrowed stair blocks.
        }
        var cells = entry == null ? List.<BlockPos>of() : entry.owned();
        for (BlockPos old : temporary) {
            if (cells.contains(old)) continue;
            check(level.isEmptyBlock(old), "abandoned step " + old);
            recycled++;
        }
        if (!temporary.equals(cells)) checked = -1;
        temporary = cells;
        temporaryItem = entry == null ? "" : entry.itemId();
        if (entry == null) return;
        check(entry.builderId().equals(worker) && entry.planned().containsAll(cells)
                && cells.stream().distinct().count() == cells.size() && totals.containsKey(temporaryItem),
                "invalid stair ownership " + entry);
        for (var pos : cells) {
            var block = level.getBlockState(pos).getBlock();
            check(BuiltInRegistries.ITEM.getKey(block.asItem()).toString().equals(temporaryItem), "missing step " + pos);
        }
    }

    int borrowed(String item) {
        return item.equals(temporaryItem) ? temporary.size() : 0;
    }

    // An unrelated player scaffold within the counted plot margin must survive
    // the worker's teardown. It is placed via the survival player's normal action.
    void observe(ServerLevel level, BuildingInstance hall, net.minecraft.server.level.ServerPlayer player,
                 CitizenEntity worker) {
        if (scaffolds == 0) return;
        var entry = NewTownAccessSavedData.get(level.getServer()).find(hall.id);
        if (playerPost == null && entry != null && entry.column() != null && entry.owned().size() == scaffolds) {
            playerPost = new BlockPos(hall.originX - 3, hall.originY + 1, hall.originZ - 3);
            var support = playerPost.below();
            check(level.isEmptyBlock(playerPost) && player.getMainHandItem().isEmpty(), "occupied sentinel site");
            player.teleportTo(playerPost.getX() - 1.5, playerPost.getY(), playerPost.getZ() + .5);
            var stack = new ItemStack(Blocks.SCAFFOLDING);
            player.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, stack);
            var hit = new net.minecraft.world.phys.BlockHitResult(
                    net.minecraft.world.phys.Vec3.atCenterOf(support).add(0, .5, 0),
                    net.minecraft.core.Direction.UP, support, false);
            check(player.gameMode.useItemOn(player, level, stack, net.minecraft.world.InteractionHand.MAIN_HAND,
                    hit).consumesAction() && stack.isEmpty(), "player placement");
        }
        if (playerPost != null) check(level.getBlockState(playerPost).is(Blocks.SCAFFOLDING)
                && (entry == null || !entry.owned().contains(playerPost)), "player column removed or claimed");
    }

    private String ledger(ServerLevel level, BuildingInstance hall, UUID maker) {
        var worker = (CitizenEntity) level.getEntity(maker);
        check(worker != null, "lost scaffold owner");
        checkScaffolds(level, hall, worker, 0);
        var entry = NewTownAccessSavedData.get(level.getServer()).find(hall.id);
        check(entry != null && entry.column() != null && entry.builderId().equals(maker)
                && entry.owned().size() == standing && standing == 6 && entry.owned().equals(entry.planned()),
                "expected intact owned column " + entry);
        check(playerPost != null && level.getBlockState(playerPost).is(Blocks.SCAFFOLDING)
                && !entry.owned().contains(playerPost), "missing player block");
        return hall.id + " " + maker + " " + entry.owned() + " held=" + worker.countItem(SCAFFOLD)
                + " stored=" + TownStorage.count(TownStorage.containersFor(level, hall), SCAFFOLD)
                + " loose=" + loose + " standing=" + standing + " player=" + playerPost;
    }

    void saveColumn(ServerLevel level, BuildingInstance hall, UUID maker) throws IOException {
        var state = ledger(level, hall, maker);
        Files.write(COLUMN, List.of(Long.toString(playerPost.asLong()), state));
        Civitas.LOGGER.info("HALL standing save steps={} grant=0 {}", hall.placedSteps, state);
    }

    void verifyResume(ServerLevel level, BuildingInstance hall, UUID maker, int prior) throws IOException {
        var lines = Files.readAllLines(COLUMN);
        playerPost = BlockPos.of(Long.parseLong(lines.getFirst()));
        var state = ledger(level, hall, maker);
        check(prior >= 1092 && prior < 1153 && hall.placedSteps >= prior && lines.get(1).equals(state),
                "reload ownership mismatch " + state);
        Civitas.LOGGER.info("HALL standing reload steps={} grant=0 {}", hall.placedSteps, state);
    }

    private void checkScaffolds(ServerLevel level, BuildingInstance hall, CitizenEntity worker, int tick) {
        if (scaffolds == 0) return;
        int held = worker.countItem(SCAFFOLD);
        int stored = TownStorage.count(TownStorage.containersFor(level, hall), SCAFFOLD);
        if (held + stored + standing == scaffolds && tick % 200 != 0 && !hall.isOperational()) return;
        var owned = new java.util.HashSet<BlockPos>();
        var size = hall.type().rotateSize(hall.facing);
        for (var pos : BlockPos.betweenClosed(hall.originX - 4, hall.originY - 5, hall.originZ - 4,
                hall.originX + size[0] + 4, hall.originY + 10, hall.originZ + size[1] + 4)) {
            if (level.getBlockState(pos).is(Blocks.SCAFFOLDING) && !pos.equals(playerPost)) owned.add(pos.immutable());
        }
        standing = owned.size();
        var record = NewTownAccessSavedData.get(level.getServer()).find(hall.id);
        check(record != null && record.column() != null ? record.owned().size() == standing
                && owned.containsAll(record.owned()) : standing == 0, "untracked scaffolding " + owned);
        loose = level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class,
                new net.minecraft.world.phys.AABB(hall.corePos()).inflate(48))
                .stream().filter(e -> e.getItem().is(Blocks.SCAFFOLDING.asItem()))
                .mapToInt(e -> e.getItem().getCount()).sum();
        check(loose == 0, "loose scaffolding " + loose);
        peaks = Math.max(peaks, standing);
        check(scaffolds == held + stored + standing,
                "scaffold balance " + scaffolds + " vs " + held + "+" + stored + "+" + standing);
    }

    boolean ready(ServerLevel level, BuildingInstance hall, CitizenEntity worker, boolean restart, int tick) {
        var depot = TownStorage.siteContainer(level, hall);
        check(worker != null && depot != null && hall.placedSteps <= end, "lost worker, chest or boundary");
        if (checked == hall.placedSteps && tick % 100 != 0 && hall.placedSteps < end - 6) return false;
        checked = hall.placedSteps;
        checkScaffolds(level, hall, worker, tick);
        var installed = new LinkedHashMap<String, Integer>();
        int soil = 0, desks = 0, lamps = 0, hanging = 0;
        var steps = hall.type().buildSteps(1);
        for (int i = start; i < hall.placedSteps; i++) {
            var target = TownStructures.targetFor(hall, steps.get(i));
            var actual = level.getBlockState(target.pos());
            check(TownStructures.equivalent(actual, target.state()), "missing block " + target.pos() + " " + target.itemId());
            if (TownStructures.isSoil(target.state())) {
                check(actual.is(Blocks.GRASS_BLOCK) || actual.is(Blocks.DIRT), "altered ground " + target.pos());
                soil++;
            } else installed.merge(target.itemId(), 1, Integer::sum);
            if (actual.getBlock() instanceof StationBlock) {
                check("minecraft:lectern".equals(target.itemId()), "station cost");
                desks++;
            }
            if (actual.is(Blocks.LANTERN)) {
                check(actual.canSurvive(level, target.pos()), "unsupported lantern " + target.pos());
                if (actual.getValue(LanternBlock.HANGING)) hanging++;
                lamps++;
            }
        }
        for (String item : totals.keySet()) {
            int held = worker.countItem(item), stock = TownStorage.count(List.of(depot), item);
            check(sent.getOrDefault(item, 0) == installed.getOrDefault(item, 0) + held + stock + borrowed(item),
                    "imbalance " + item + " sent=" + sent + " installed=" + installed + " held=" + held
                            + " stock=" + stock + " borrowed=" + borrowed(item));
        }
        if (midColumn && !restart) {
            check(!hall.isOperational(), "no scaffold checkpoint before completion");
            var column = NewTownAccessSavedData.get(level.getServer()).find(hall.id);
            return hall.placedSteps >= 1092 && column != null && column.column() != null
                    && column.column().phase().equals("WORKING") && column.owned().size() == 6;
        }
        if (restart || layer == 8) {
            if (restart && tick < 800) return false;
            if (layer == 8) {
                if (!hall.isOperational()) return false;
                if (completionTick < 0) completionTick = tick;
                if (tick - completionTick < 120 || !temporary.isEmpty() || standing > 0) {
                    check(tick - completionTick < 1600, "temporary access not cleared");
                    return false;
                }
                check(restart || scaffolds == 0 || peaks > 0, "scaffolds never used");
                if (midColumn) check(peaks == 6 && standing == 0 && loose == 0
                        && NewTownAccessSavedData.get(level.getServer()).find(hall.id) == null
                        && worker.countItem(SCAFFOLD) == 6 && level.getBlockState(playerPost).is(Blocks.SCAFFOLDING)
                        && sent.equals(totals), "column cleanup or final receipts");
                Civitas.LOGGER.info("HALL scaffold supplied={} peak={} standing={} held={} stored={}",
                        scaffolds, peaks, standing, worker.countItem(SCAFFOLD),
                        TownStorage.count(TownStorage.containersFor(level, hall), SCAFFOLD));
            }
            check(hall.placedSteps == end && soil == 56 && installed.equals(totals) && temporary.isEmpty()
                    && desks == (layer == 0 ? 0 : 1), "unfinished layer " + installed);
            if (layer >= 4) check(lamps == 11 && hanging == 4, "wrong lighting " + lamps + " " + hanging);
        } else if (!sent.equals(totals) || !temporary.isEmpty() || (layer == 0 ? worker.countItem(STONE) == 0
                : hall.placedSteps < end - 6 || hall.placedSteps >= end
                || worker.countItem(steps.get(hall.placedSteps).requiredItem()) == 0)) return false;
        Civitas.LOGGER.info("HALL layer {} {} step={} installed={} soil={} desks={} lamps={} hanging={} recycled={} sent={}",
                layer, restart ? "restart" : "save", hall.placedSteps, installed, soil, desks, lamps, hanging, recycled, sent);
        return true;
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
