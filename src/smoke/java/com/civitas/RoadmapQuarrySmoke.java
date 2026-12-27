package com.civitas;

import com.civitas.block.StationBlock;
import com.civitas.city.BuildingInspector;
import com.civitas.city.District;
import com.civitas.city.DistrictType;
import com.civitas.city.Era;
import com.civitas.data.CivitasData;
import com.civitas.town.BuildingInstance;
import com.civitas.town.BuildingStatus;
import com.civitas.town.Member;
import com.civitas.town.Town;
import com.civitas.town.TownManager;
import com.civitas.town.TownSavedData;
import com.civitas.town.TownStorage;
import com.civitas.town.TownStructures;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.inventory.StonecutterMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Player work path, isolated flat world only. Supplies, ground clearing and movement are scripted. */
@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class RoadmapQuarrySmoke {
    private final String run = System.getProperty("civitas.smoke");
    private final String resume = System.getProperty("civitas.resume");
    private final String world = "QuarryAi-" + (resume == null ? run : resume);
    private boolean started;
    private volatile boolean finished;
    private int ticks, levelGoal = 1, used;
    private Town town;
    private BuildingInstance site;
    private BlockPos anchor;
    private Map<String,Integer> required;
    private final Map<String,Integer> consumed = new HashMap<>();
    private final StringBuilder details = new StringBuilder();

    public RoadmapQuarrySmoke() {
        if (run == null || !"roadmap-quarry".equals(System.getProperty("civitas.smokeScenario"))) return;
        NeoForge.EVENT_BUS.addListener(this::client);
        NeoForge.EVENT_BUS.addListener(this::server);
    }

    private void client(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        mc.options.pauseOnLostFocus = false;
        if (finished) { mc.stop(); return; }
        if (!started && resume == null && mc.screen instanceof TitleScreen title) {
            started = true;
            var settings = new LevelSettings(world, GameType.SURVIVAL, false, Difficulty.PEACEFUL,
                    true, new GameRules(), WorldDataConfiguration.DEFAULT);
            mc.createWorldOpenFlows().createFreshLevel(world, settings, new WorldOptions(42L, false, false),
                    access -> access.registryOrThrow(Registries.WORLD_PRESET)
                            .getOrThrow(WorldPresets.FLAT).createWorldDimensions(), title);
        }
    }

    private void server(ServerTickEvent.Post event) {
        var server = event.getServer();
        if (finished || !world.equals(server.getWorldData().getLevelName())
                || server.getPlayerList().getPlayers().isEmpty() || ++ticks < 50) return;
        var level = server.overworld();
        var player = server.getPlayerList().getPlayers().getFirst();
        try {
            check(ticks < 1600, "timeout");
            if (resume != null) {
                town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
                site = quarry();
                String original = Files.readString(Path.of("result-" + resume + ".txt"));
                check(original.contains("saved=" + site.id + "/" + site.anchorPos().asLong() + "/"
                        + town.members.get(player.getUUID()).contribution + "\n"), "identity / contribution");
                check(site.level == 4 && site.isOperational(), "saved level");
                inspect(player, level);
                finish("PASS roadmap-quarry RESTART L4 anchor, inventory, contribution and station");
                return;
            }
            if (town == null) setup(player, level);
            for (int n = 0; n < 14 && site.status != BuildingStatus.COMPLETE; n++) work(player, level);
            if (site.status != BuildingStatus.COMPLETE) return;
            check(site.level == levelGoal && site.anchorPos().equals(anchor), "level or anchor");
            check(required.equals(consumed), "bill " + required + " vs " + consumed);
            check(TownStorage.total(TownStorage.warehouseContainers(level, town)) == 0, "stock left");
            check(town.members.get(player.getUUID()).contribution == used, "work credit");
            if (levelGoal == 1) {
                check(TownStorage.insert(TownStorage.containersOf(level, site), new ItemStack(Items.DIAMOND)) == 0,
                        "no output barrel");
            }
            inspect(player, level);
            details.append("L").append(levelGoal).append(" charged=")
                    .append(consumed.values().stream().mapToInt(i -> i).sum()).append(" stock=0 sentinel=1\n");
            if (++levelGoal > 4) {
                details.append("saved=").append(site.id).append('/').append(anchor.asLong()).append('/').append(used).append('\n');
                finish("PASS roadmap-quarry player work=" + used + " restart fixture ready " + run);
                return;
            }
            command(player, "upgrade");
            check(site.status == BuildingStatus.COMPLETE && site.level == levelGoal-1, "upgrade without stock");
            supply(level, TownStructures.upgradeMaterials(site, levelGoal));
            command(player, "upgrade");
            check(site.status == BuildingStatus.UPGRADING, "upgrade request " + levelGoal + " " + site.status);
        } catch (Throwable ex) {
            Civitas.LOGGER.error("Quarry acceptance failed", ex);
            finish("FAIL roadmap-quarry L" + levelGoal + " used=" + used + " " + ex);
        }
    }

    private void setup(ServerPlayer player, ServerLevel level) {
        player.teleportTo(.5, -60, .5);
        town = new Town(UUID.randomUUID(), "Roadmap", player.getUUID(), level.dimension(), new BlockPos(0,-60,0));
        town.radius = 27;
        town.cityEra = Era.MODERN;
        town.stockMigrated = true;
        Member founder = new Member(player.getUUID(), "Dev", Member.Role.FOUNDER);
        founder.jobId = "civitas:builder";
        founder.autoHousing = false;
        town.members.put(player.getUUID(), founder);
        var district = new District(UUID.randomUUID(), DistrictType.NEW_DEVELOPMENT, "Test", town.center, 36);
        district.preferInPlace = true;
        town.districts.add(district);
        TownSavedData.get(level.getServer()).add(town);
        command(player, "propose quarry");
        check(town.proposals.size() == 1, "proposal");
        var proposal = town.proposals.values().iterator().next();
        var store = CivitasData.resolveBuilding(town, "warehouse");
        var wh = new BuildingInstance(UUID.randomUUID(), store.id(), -46, -61, -5, 0, BuildingStatus.COMPLETE);
        wh.totalSteps = wh.placedSteps = store.buildSteps(1).size();
        town.buildings.put(wh.id, wh);
        TownStructures.placeInstant(level, wh);
        TownStorage.ensureContainers(level, town, wh);
        supply(level, proposal.materials);
        command(player, "approve");
        site = quarry();
        check(town.proposals.isEmpty() && site.status == BuildingStatus.CONSTRUCTION, "approval " + site.status);
        anchor = site.anchorPos();
    }

    private BuildingInstance quarry() {
        return town.buildings.values().stream().filter(b -> b.typeId.toString().equals("civitas:quarry"))
                .findFirst().orElseThrow();
    }

    private void supply(ServerLevel level, Map<String,Integer> bill) {
        required = Map.copyOf(bill);
        consumed.clear();
        check(!required.isEmpty(), "no bill");
        bill.forEach((item, count) -> TownManager.addStockToTown(level, town, item, count));
        check(TownManager.missingMaterials(level, town, site, bill).isEmpty(), "insufficient stock");
    }

    private void work(ServerPlayer player, ServerLevel level) {
        var step = TownStructures.currentBuildTarget(site);
        check(step != null, "no target");
        var pos = step.pos();
        if (levelGoal == 1 && pos.getY() == site.originY && level.getBlockState(pos).is(Blocks.GRASS_BLOCK))
            level.destroyBlock(pos, false);
        var input = TownStorage.extract(TownStorage.warehouseContainers(level, town), step.itemId(), 1);
        check(input.getCount() == 1, "missing " + step.itemId());
        player.setItemInHand(InteractionHand.MAIN_HAND, input);
        player.teleportTo(pos.getX() + .5, pos.getY()+2, pos.getZ() + .5);
        command(player, "work");
        check(player.getMainHandItem().isEmpty(), "not spent " + step + " over " + level.getBlockState(pos));
        consumed.merge(step.itemId(), 1, Integer::sum);
        used++;
    }

    private void inspect(ServerPlayer player, ServerLevel level) {
        check(BuildingInspector.validateComplete(level, site) && site.ringPosts.isEmpty(), "completed plot");
        check(TownStorage.count(TownStorage.containersOf(level, site), "minecraft:diamond") == 1, "barrel changed");
        var desk = site.anchorPos();
        var side = TownStructures.doorFacing(site.facing).getOpposite();
        var state = level.getBlockState(desk);
        check(state.getBlock() instanceof StationBlock block && block.kind().equals("quarry")
                && state.getValue(StationBlock.FACING) == side, "gauge");
        var stand = desk.relative(side);
        player.teleportTo(stand.getX()+.5, stand.getY(), stand.getZ()+.5);
        var hit = new BlockHitResult(Vec3.atCenterOf(desk), side, desk, false);
        check(player.gameMode.useItemOn(player, level, ItemStack.EMPTY, InteractionHand.MAIN_HAND, hit)
                .consumesAction(), "station click");
        cutStone(player, level);
    }

    /** Open all four actual vanilla stonecutters. Use one stone per cut, no custom recipes. */
    private void cutStone(ServerPlayer player, ServerLevel level) {
        int cutters = 0;
        for (var step : site.type().buildSteps(site.level)) {
            if (!step.state().is(Blocks.STONECUTTER)) continue;
            BlockPos saw = TownStructures.targetFor(site, step).pos();
            Direction side = Direction.Plane.HORIZONTAL.stream().filter(d -> {
                var p = saw.relative(d);
                return level.isEmptyBlock(p) && level.isEmptyBlock(p.above())
                        && level.getBlockState(p.below()).isFaceSturdy(level, p.below(), Direction.UP);
            }).findFirst().orElseThrow();
            var stand = saw.relative(side);
            player.teleportTo(stand.getX()+.5, stand.getY(), stand.getZ()+.5);
            var hit = new BlockHitResult(Vec3.atCenterOf(saw), side, saw, false);
            player.gameMode.useItemOn(player, level, ItemStack.EMPTY, InteractionHand.MAIN_HAND, hit);
            check(player.containerMenu instanceof StonecutterMenu, "not a stonecutter at " + saw);
            var menu = (StonecutterMenu) player.containerMenu;
            check(menu.stillValid(player), "stonecutter out of reach");
            boolean slab = cutters++ % 2 == 1;
            var item = slab ? Items.STONE_BRICK_SLAB : Items.STONE_BRICKS;
            int before = player.getInventory().countItem(item);
            menu.getSlot(StonecutterMenu.INPUT_SLOT).set(new ItemStack(Items.STONE));
            int recipe = -1;
            for (int i = 0; i < menu.getNumRecipes(); i++) {
                if (menu.getRecipes().get(i).value().getResultItem(level.registryAccess()).is(item)) recipe = i;
            }
            check(recipe >= 0 && menu.clickMenuButton(player, recipe), "vanilla cut for " + item);
            menu.quickMoveStack(player, StonecutterMenu.RESULT_SLOT);
            check(menu.getSlot(StonecutterMenu.INPUT_SLOT).getItem().isEmpty(), "input not charged");
            check(player.getInventory().countItem(item) - before == (slab ? 2 : 1), "output " + item);
            player.closeContainer();
        }
        check(cutters == 4, "cutters " + cutters);
        details.append("L").append(site.level).append(" stone=4 bricks=2 slabs=4\n");
    }

    private static void command(ServerPlayer player, String cmd) {
        player.server.getCommands().performPrefixedCommand(player.createCommandSourceStack().withPermission(2),
                "civitas " + cmd);
    }

    private static void check(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }

    private void finish(String message) {
        try { Files.writeString(Path.of("result-" + run + ".txt"), message + "\n" + details); }
        catch (Exception ex) { Civitas.LOGGER.error("Cannot write quarry report", ex); }
        finished = true;
    }
}
