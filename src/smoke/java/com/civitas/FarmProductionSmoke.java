package com.civitas;

import com.civitas.ai.core.ControlMode;
import com.civitas.ai.mc.CivitasAiRuntime;
import com.civitas.ai.mc.CivitasAiSavedData;
import com.civitas.data.BuildingType;
import com.civitas.entity.CitizenEntity;
import com.civitas.town.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.*;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.levelgen.flat.*;
import net.minecraft.world.phys.AABB;

/** Single missing blueprint crop, real actors, frozen random ticks and controlled vanilla growth. */
final class FarmProductionSmoke {
    private static final String W = "minecraft:wheat", S = "minecraft:wheat_seeds", H = "minecraft:wooden_hoe";
    private static final CropBlock CROP = (CropBlock) Blocks.WHEAT;
    private CitizenEntity farmer, hauler;
    private List<Container> boxes, warehouse;
    private Container dock;
    private BlockPos plot, outside;
    private final java.util.Map<BlockPos, net.minecraft.world.level.block.state.BlockState> barriers = new java.util.HashMap<>();
    private int blocked;
    private int planted, harvested, seeds, delivered;
    private boolean resumed, boxed, ripe, tool, seed;
    private String last = "";

    static FlatLevelSource flat(Registry<Biome> biomes) {
        var flat = new FlatLevelGeneratorSettings(java.util.Optional.empty(), biomes.getHolderOrThrow(Biomes.PLAINS), List.of());
        flat.getLayersInfo().add(new FlatLayerInfo(1, Blocks.BEDROCK));
        flat.getLayersInfo().add(new FlatLayerInfo(64, Blocks.STONE));
        flat.getLayersInfo().add(new FlatLayerInfo(1, Blocks.GRASS_BLOCK));
        flat.updateLayers();
        return new FlatLevelSource(flat);
    }

    private void bind(ServerLevel level, Town town, BuildingInstance farm) {
        var modes = CivitasAiSavedData.getIfPresent(level.getServer());
        check(modes != null && modes.townMode(town.id) == ControlMode.NEW
                && CivitasAiRuntime.get(level).drivesThisLevel() && farm.isOperational(), "NEW farm");
        var workers = level.getEntitiesOfClass(CitizenEntity.class, new AABB(town.center).inflate(100),
                c -> town.id.equals(c.townId()) && !c.civitasLegacyGoalScheduled());
        farmer = workers.stream().filter(c -> "civitas:farmer".equals(c.jobId())).findFirst().orElseThrow();
        var haulers = workers.stream().filter(c -> "civitas:hauler".equals(c.jobId())).toList();
        check(haulers.size() == 1, "haulers=" + haulers.size());
        hauler = haulers.getFirst();
        boxes = TownStorage.containersOf(level, farm);
        warehouse = TownStorage.warehouseContainers(level, town);
        plot = TownStructures.worldPos(farm, 12, 1, 7);
        var gate = SitePlots.perimeterEntrance(farm).above();
        Civitas.LOGGER.info("farm gate {} outer={} gap={} inner={}", gate, level.getBlockState(gate.south()),
                level.getBlockState(gate), level.getBlockState(gate.north()));
        for (var p : List.of(gate, gate.west())) barriers.put(p, level.getBlockState(p));
        outside = plot.offset(-15, 0, 0);
        check(!boxes.isEmpty() && !warehouse.isEmpty(), "physical containers");
    }

    void setup(ServerLevel level, ServerPlayer player, Town town, BuildingInstance farm, Container supply) {
        level.getGameRules().getRule(GameRules.RULE_RANDOMTICKING).set(0, level.getServer());
        check(town.jobSlots("civitas:farmer") > 0 && TownManager.debugSpawnCitizen(player, town, "civitas:farmer"), "farmer");
        bind(level, town, farm);
        dock = supply;
        check(dock != null && level.getBlockState(plot).is(CROP), "blueprint wheat " + plot);
        level.removeBlock(plot, false);
        level.setBlockAndUpdate(plot.below(), Blocks.DIRT.defaultBlockState());
        level.setBlockAndUpdate(outside.below(), Blocks.FARMLAND.defaultBlockState());
        level.setBlockAndUpdate(outside, CROP.getStateForAge(7));
        for (Container c : boxes) {
            check(c.isEmpty(), "unexpected farm stock");
            for (int i = 0; i < c.getContainerSize(); i++) c.setItem(i, new ItemStack(Items.DIRT, 64));
        }
        check(TownStorage.count(warehouse, H) + TownStorage.count(warehouse, S) == 0, "starter stock");
    }

    void restore(ServerLevel level, ServerPlayer player, String resume) throws Exception {
        Town town = TownSavedData.get(level.getServer()).findTownOfPlayer(player.getUUID());
        bind(level, town, town.buildings.values().stream().filter(b -> BuildingType.isKind(b.typeId, "farm"))
                .findFirst().orElseThrow());
        seeds = farmer.countItem(S);
        check(Files.readString(marker(resume)).equals(snapshot()) && hauler.countItem(W) == 1, "restart " + snapshot());
        resumed = true;
        harvested = 1;
        boxed = true;
    }

    private Path marker(String run) { return Path.of("farm-" + run + ".txt"); }
    private String snapshot() {
        return farmer.getUUID() + " " + hauler.getUUID() + " " + plot + " seeds=" + farmer.countItem(S)
                + " cargo=" + hauler.countItem(W) + " warehouse=" + TownStorage.count(warehouse, W);
    }

    String tick(ServerLevel level, ServerPlayer player, int t, String run, Consumer<String> log) throws Exception {
        var state = level.getBlockState(plot);
        int farm = TownStorage.count(boxes, W), stock = TownStorage.count(warehouse, W);
        int carried = farmer.countItem(W), cargo = hauler.countItem(W);
        String trace = state + " " + farmer.activity() + " " + hauler.activity() + " farmer=" + carried
                + " box=" + farm + " cargo=" + cargo + " warehouse=" + stock + " seeds=" + farmer.countItem(S);
        if (!trace.equals(last) || t % 200 == 0) {
            if (farm > 0) for (var c : boxes) if (TownStorage.count(List.of(c), W) == 1) {
                var pos = ((BlockEntity)c).getBlockPos();
                log.accept("source=" + pos + " reach=" + com.civitas.entity.CitizenBlocks.inReach(hauler, pos)
                        + " onGround=" + hauler.onGround() + " job=" + hauler.jobId()
                        + " path=" + com.civitas.ai.mc.NewTownLive.logisticsPathReachable(level, hauler.getStringUUID(), pos));
            }
            log.accept(t + " " + trace + " positions=" + farmer.blockPosition() + "/" + hauler.blockPosition());
            last = trace;
        }
        check(t < 3500 && level.getBlockState(outside).equals(CROP.getStateForAge(7)), "timeout/outside " + trace);
        check(level.getEntitiesOfClass(ItemEntity.class, new AABB(plot).inflate(90),
                e -> e.getItem().is(Items.WHEAT) || e.getItem().is(Items.WHEAT_SEEDS)
                        || e.getItem().is(Items.WOODEN_HOE)).isEmpty(), "dropped goods");
        if (!resumed) {
            if (t == 80) {
                check(farmer.activity().contains("等待仓库木锄") && state.isAir(), "missing tool");
                check(TownStorage.insert(List.of(dock), new ItemStack(Items.WOODEN_HOE)) == 0, "hoe");
                tool = true;
            }
            if (!seed && farmer.activity().contains("等待仓库小麦种子")) {
                check(tool && farmer.countItem(H) == 1 && state.isAir(), "missing seed");
                check(TownStorage.insert(List.of(dock), new ItemStack(Items.WHEAT_SEEDS)) == 0, "seed");
                seed = true;
            }
            if (state.is(CROP) && planted == 0) {
                check(seed && farmer.countItem(S) == 0 && level.getBlockState(plot.below()).is(Blocks.FARMLAND), "sowing");
                planted = t;
            }
            if (planted > 0 && !ripe) {
                check(state.equals(CROP.getStateForAge(0)), "immature wheat changed");
                if (t - planted >= 60) {
                    for (int i = 0; i < 6 && !CROP.isMaxAge(level.getBlockState(plot)); i++)
                        BoneMealItem.growCrop(new ItemStack(Items.BONE_MEAL), level, plot);
                    check(CROP.isMaxAge(level.getBlockState(plot)), "vanilla growth");
                    ripe = true;
                }
            }
            if (carried == 1 && harvested == 0) {
                check(ripe && state.equals(CROP.getStateForAge(0)), "replant");
                harvested = t;
                seeds = farmer.countItem(S);
            }
            if (harvested > 0 && t - harvested <= 60) {
                check(carried == 1 && farm == 0, "full boxes");
                if (t - harvested == 60) for (var box : boxes) box.clearContent();
            }
            if (farm == 1 && !boxed) {
                boxed = true;
                blocked = t;
                check(!hauler.blockPosition().equals(plot), "invalid hauler start");
                barriers.forEach((pos, original) -> {
                    check(original.isAir(), "expected gate opening " + pos);
                    level.setBlockAndUpdate(pos, Blocks.OAK_FENCE.defaultBlockState());
                });
            }
            if (boxed && t - blocked <= 60) {
                check(farm == 1 && cargo == 0 && stock == 0, "blocked entrance");
                if (t - blocked == 60) {
                    barriers.forEach(level::setBlockAndUpdate);
                    log.accept("gate reopened after 60 ticks, barrel still holds wheat=1");
                }
            }
        }
        check(carried + farm + cargo + stock == (harvested == 0 ? 0 : 1), "wheat balance");
        if (harvested == 0) return null;
        check(state.equals(CROP.getStateForAge(0)) && farmer.countItem(S) == seeds
                && farmer.countItem(H) == 1 && TownStorage.count(warehouse, H) + TownStorage.count(warehouse, S) == 0,
                "crop/input balance");
        for (int i = 0; i < farmer.inventory().getContainerSize(); i++) {
            var stack = farmer.inventory().getItem(i);
            if (stack.is(Items.WOODEN_HOE)) check(stack.getDamageValue() == 1, "hoe wear");
        }
        if (!resumed && cargo == 1) {
            check(boxed, "skipped farm box");
            Files.writeString(marker(run), snapshot());
            return "PASS FARM STOP tick=" + t + " " + snapshot() + " restart fixture ready " + run;
        }
        if (stock == 1) {
            if (delivered == 0) delivered = t;
            if (t - delivered < 40) return null;
            var box = warehouse.stream().filter(c -> TownStorage.count(List.of(c), W) == 1).findFirst().orElseThrow();
            var p = ((BlockEntity) box).getBlockPos();
            player.teleportTo(p.getX() + .5, p.getY() + 1, p.getZ() + .5);
            var menu = level.getBlockState(p).getMenuProvider(level, p);
            check(menu != null && player.openMenu(menu).isPresent(), "vanilla warehouse menu " + p);
            var slot = player.containerMenu.slots.stream().filter(s -> s.getItem().is(Items.WHEAT)).findFirst().orElseThrow();
            player.containerMenu.clicked(slot.index, 0, ClickType.QUICK_MOVE, player);
            player.closeContainer();
            check(player.getInventory().countItem(Items.WHEAT) == 1 && TownStorage.count(warehouse, W) == 0, "player take");
            return "PASS FARM RESTART tick=" + t + " player=1 hoeDamage=1 replant=1 " + snapshot();
        }
        return null;
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
