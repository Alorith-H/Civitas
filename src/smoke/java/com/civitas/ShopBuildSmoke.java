package com.civitas;

import com.civitas.ai.core.ControlMode;
import com.civitas.ai.mc.CivitasAiSavedData;
import com.civitas.city.DistrictManager;
import com.civitas.city.Era;
import com.civitas.city.EraManager;
import com.civitas.data.CivitasData;
import com.civitas.client.TownScreen;
import com.civitas.data.BuildingType;
import com.civitas.entity.CitizenEntity;
import com.civitas.town.BuildingStatus;
import com.civitas.town.BuildingInstance;
import com.civitas.town.CitizenHappiness;
import com.civitas.town.CitizenMigration;
import com.civitas.town.Proposal;
import com.civitas.town.Town;
import com.civitas.town.TownManager;
import com.civitas.town.TownSavedData;
import com.civitas.town.TownStorage;
import com.civitas.town.TownStructures;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.regex.Pattern;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.Difficulty;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientChatReceivedEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/** Only prerequisites are fixtures. The target is proposed by the planner and approved in the mayor UI. */
@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class ShopBuildSmoke {
    private static final String STONE = "minecraft:cobblestone";
    private static final String WOOD = "minecraft:oak_planks";
    private final String run = System.getProperty("civitas.smoke");
    private final String resume = System.getProperty("civitas.resume");
    private final String floorWorld = System.getProperty("civitas.shopFloor");
    private final String world = "ShopBuild-" + (floorWorld != null ? floorWorld : resume == null ? run : resume);
    private final String scenario = System.getProperty("civitas.smokeScenario", "");
    private final boolean ground = "shop-market-ground".equals(scenario) || "shop-bakery-ground".equals(scenario);
    private final String kind = scenario.replace("shop-", "").replace("-ground", "").replace("-walls", "");
    private final int floorEnd = "market".equals(kind) ? 399 : 99;
    private final int floorBoards = "market".equals(kind) ? 218 : 39;
    private final int floorStone = "market".equals(kind) ? 36 : 60;
    private final ShopWallSmoke walls = floorWorld == null ? null : new ShopWallSmoke(kind, floorEnd);
    private int lastWork;
    private final NaturalMealSmoke meal = "shop-meal".equals(scenario) ? new NaturalMealSmoke() : null;
    private final WheatReturnSmoke refund = "shop-return".equals(scenario) ? new WheatReturnSmoke() : null;
    private final HallSupplySmoke hall = List.of("hall-supply", "hall-solo", "hall-ground", "hall-fitout", "hall-complete", "hall-frame", "hall-scaffold").contains(scenario)
            ? new HallSupplySmoke(scenario) : null;
    // The integrated server may catch up on work accumulated during login.
    // Observe the entire restart, but time 600 ticks after the warm-up.
    private static final int WARMUP = 200, RESTART_END = WARMUP + 600;
    private final int rate = resume == null ? 120 : 20;
    private final ConcurrentLinkedQueue<String> requests = new ConcurrentLinkedQueue<>();
    private final Path receipt = Path.of("shop-proof.txt");
    private static final Pattern REQUEST = Pattern.compile("\\((-?\\d+), (-?\\d+), (-?\\d+)\\) 缺 ([a-z0-9_]+)×([1-9][0-9]*)");
    private volatile boolean finished;
    private volatile UUID pending;
    private volatile String failure;
    private volatile int gui;
    private volatile boolean reject;
    private boolean started, carried;
    private int deliveredHoes, craftedHoes, stickBatches, savedSteps;
    private int tick, stopTicks, opening, jumps, supplied, stone, prior;
    private long start;
    private Proposal chosen;
    private UUID siteId;

    public ShopBuildSmoke() {
        if (run == null || hall == null && meal == null && refund == null
                && walls == null && !ground && !List.of("shop-market", "shop-bakery").contains(scenario)) return;
        NeoForge.EVENT_BUS.addListener(this::client);
        NeoForge.EVENT_BUS.addListener(this::chat);
        NeoForge.EVENT_BUS.addListener(this::server);
        if (hall != null && resume == null) NeoForge.EVENT_BUS.addListener(hall::limitFounders);
    }

    private void chat(ClientChatReceivedEvent event) {
        String text = event.getMessage().getString().replaceAll("§.", "");
        if ((resume == null || "hall-scaffold".equals(scenario)) && text.startsWith("[Civitas] 镇长补给请求：")) requests.add(text);
    }

    private static boolean press(TownScreen screen, String label, int index) {
        for (var child : screen.children())
            if (child instanceof Button b && b.active && b.getMessage().getString().equals(label) && index-- == 0) {
                b.onPress();
                return true;
            }
        return false;
    }

    private void client(ClientTickEvent.Post event) {
        var mc = Minecraft.getInstance();
        mc.options.pauseOnLostFocus = false;
        if (finished) {
            if (++stopTicks >= 3) mc.stop();
            return;
        }
        if (resume == null && walls == null && !started && mc.screen instanceof TitleScreen title) {
            started = true;
            var settings = new LevelSettings(world, GameType.SURVIVAL, false, Difficulty.PEACEFUL,
                    false, new GameRules(), WorldDataConfiguration.DEFAULT);
            mc.createWorldOpenFlows().createFreshLevel(world, settings, new WorldOptions(42L, false, false),
                    access -> access.registryOrThrow(net.minecraft.core.registries.Registries.WORLD_PRESET)
                            .getOrThrow(WorldPresets.FLAT).createWorldDimensions(), title);
            return;
        }
        if (pending == null) {
            if (mc.screen instanceof TownScreen screen) screen.onClose();
            gui = 0;
            return;
        }
        if (mc.player == null) return;
        if (gui == 0 && mc.screen == null) {
            mc.player.connection.sendCommand("civitas gui");
            gui = 1;
        } else if (mc.screen instanceof TownScreen screen) {
            if (gui == 1 && press(screen, "提案", 0)) gui = 2;
            else if (gui == 2) {
                try {
                    var field = TownScreen.class.getDeclaredField("snapshot");
                    field.setAccessible(true);
                    var data = (CompoundTag) field.get(screen);
                    var offers = data.getList("proposals", 10);
                    var page = TownScreen.class.getDeclaredField("proposalPage");
                    page.setAccessible(true);
                    UUID id = pending;
                    for (int i = 0; i < offers.size(); i++) {
                        var offer = offers.getCompound(i);
                        if (!offer.getUUID("id").equals(id)) continue;
                        if (page.getInt(screen) != i / 2) {
                            press(screen, page.getInt(screen) < i / 2 ? "下一页" : "上一页", 0);
                            return;
                        }
                        Civitas.LOGGER.info("SHOP action={} {} {} @ {},{},{} population={} treasury={}", reject ? "reject" : "approve", id, offer.getString("type"),
                                offer.getInt("x"), offer.getInt("y"), offer.getInt("z"), data.getInt("population"), data.getInt("treasuryYuan"));
                        if (press(screen, reject ? "§c驳回" : "§a批准", i % 2)) gui = 3;
                        return;
                    }
                    screen.onClose();
                    gui = 0;
                } catch (ReflectiveOperationException e) {
                    failure = e.toString();
                }
            }
        }
    }

    private void server(ServerTickEvent.Post event) {
        var server = event.getServer();
        if (finished || !world.equals(server.getWorldData().getLevelName())
                || server.getPlayerList().getPlayers().isEmpty() || ++tick < 20) return;
        ServerLevel level = server.overworld();
        var player = server.getPlayerList().getPlayers().getFirst();
        try {
            if (failure != null || player.hasPermissions(2) || !player.gameMode.isSurvival()
                    || level.getGameRules().getInt(GameRules.RULE_RANDOMTICKING) != 3
                    || !level.getGameRules().getBoolean(GameRules.RULE_DAYLIGHT)) throw new AssertionError("world " + failure);
            var data = TownSavedData.get(server);
            if (tick == 20 && resume == null && walls == null && !TownManager.foundTown(player, player.blockPosition(), "商街验收"))
                throw new AssertionError("founding");
            var town = data.findTownOfPlayer(player.getUUID());
            if (town == null || !town.founder.equals(player.getUUID()) || town.autoApprove || data.count() != 1
                    || CivitasAiSavedData.getIfPresent(server).townMode(town.id) != ControlMode.NEW)
                throw new AssertionError("town identity");
            if (tick == 20) {
                if (server.tickRateManager().tickrate() != 20) throw new AssertionError("unexpected start rate");
                if (hall != null) hall.begin(level, town, resume);
                else if (walls != null) {
                    restore(town);
                    prior = walls.begin(level, town, town.findBuilding(siteId), resume);
                } else if (resume == null) setup(level, town);
                else if (meal == null && refund == null) restore(town);
                if (meal != null) meal.begin(level, town, resume);
                if (refund != null) refund.begin(level, town, resume);
                start = System.nanoTime();
                server.tickRateManager().setTickRate(rate);
            }
            if (resume != null && tick == WARMUP) start = System.nanoTime();
            if (hall != null) {
                if (server.tickRateManager().tickrate() != rate || Files.exists(Path.of("stop-shop.txt")))
                    throw new AssertionError("hall clock or stop");
                if (tick % 500 == 0) trace(level, town);
                String result = hall.tick(level, town, player, tick, run, resume, requests);
                if (result != null) finish(level, result);
                return;
            }
            if (meal != null || refund != null) {
                if (server.tickRateManager().tickrate() != rate || Files.exists(Path.of("stop-shop.txt")))
                    throw new AssertionError("meal clock or stop");
                if (tick % 1000 == 0) trace(level, town);
                String result = meal != null ? meal.tick(level, town, tick, run, resume)
                        : refund.tick(level, town, tick, run, resume, requests);
                if (result != null) finish(level, result);
                return;
            }
            if (server.tickRateManager().tickrate() != rate || town.foundingGrant != 500000
                    || CitizenMigration.moneyLedger(town) != opening + town.foundingGrant
                    || town.treasuryYuan + town.wageExpense != town.foundingGrant)
                throw new AssertionError("ledger " + opening + " + " + town.foundingGrant + " vs "
                        + CitizenMigration.moneyLedger(town) + " treasury=" + town.treasuryYuan + " wages=" + town.wageExpense);
            if (tick % 400 == 0) trace(level, town);
            if (tick > (ground || walls != null ? 84000 : 15000) || Files.exists(Path.of("stop-shop.txt"))) throw new AssertionError("shop timeout");
            if (resume == null) {
                if (town.citizenCount() == 4 + jumps && jumps < 4) {
                    level.setDayTime(level.getDayTime() + 24000L);
                    jumps++;
                }
                if (siteId == null) approve(level, town);
                while (!requests.isEmpty()) offer(level, town, requests.remove());
            }
            if (siteId == null) return;
            BuildingInstance site = town.findBuilding(siteId);
            if (site == null || !BuildingType.isKind(site.typeId, kind) || town.citizenCount() < 8 || site.placedSteps < prior
                    || EraManager.getEra(town) != Era.TRADITIONAL || site.level != 1 || site.blueprintVersion != 27
                    || site.totalSteps != site.type().buildSteps(1).size()
                    || site.totalSteps != (kind.equals("bakery") ? 421 : 1125)
                    || site.history.stream().anyMatch(h -> h.event.equals("completed")))
                throw new AssertionError("wrong site, population or progress");
            if (walls != null) {
                if (site.placedSteps > prior || lastWork == 0) lastWork = tick;
                prior = site.placedSteps;
                String result = walls.check(level, town, site, run, resume, tick, lastWork, RESTART_END);
                if (result != null) finish(level, result);
                return;
            }
            var warehouse = TownStorage.siteAndWarehouse(level, town, site);
            int stock = TownStorage.count(warehouse, WOOD);
            int cobble = TownStorage.count(warehouse, STONE);
            int held = 0, carriedStone = 0;
            int sticks = TownStorage.count(warehouse, "minecraft:stick");
            int hoes = TownStorage.count(warehouse, "minecraft:wooden_hoe");
            for (var c : town.aliveCitizens()) {
                if (!(level.getEntity(c.entityId) instanceof CitizenEntity citizen)) throw new AssertionError("lost citizen");
                held += citizen.countItem(WOOD);
                sticks += citizen.countItem("minecraft:stick");
                hoes += citizen.countItem("minecraft:wooden_hoe");
                carriedStone += citizen.countItem(STONE);
            }
            // Shared, initially empty warehouse. Track both vanilla recipes by
            // physical outputs each tick, independently of the board balance.
            int made = hoes - deliveredHoes;
            int producedSticks = sticks + 2 * made;
            if (made < craftedHoes || producedSticks < 4 * stickBatches || producedSticks % 4 != 0)
                throw new AssertionError("farm tool balance hoes=" + hoes + " delivered=" + deliveredHoes
                        + " crafted=" + craftedHoes + " sticks=" + sticks + " batches=" + stickBatches);
            if (made != craftedHoes || producedSticks != stickBatches * 4)
                Civitas.LOGGER.info("SHOP tools tick={} suppliedHoes={} crafted={} sticks={} batches={}",
                        tick, deliveredHoes, made, sticks, producedSticks / 4);
            craftedHoes = made;
            stickBatches = producedSticks / 4;
            int farmBoards = 2 * (stickBatches + craftedHoes);
            if (held > 0 && supplied > stock) carried = true;
            if (site.placedSteps > prior || lastWork == 0) lastWork = tick;
            prior = site.placedSteps;
            if (ground) {
                if (tick - lastWork > 4800)
                    throw new AssertionError("floor stalled at " + prior + " next=" + TownStructures.currentBuildTarget(site));
                if (prior > floorEnd || supplied - farmBoards > floorBoards || stone > floorStone)
                    throw new AssertionError("floor overrun step=" + prior + " boards=" + (supplied - farmBoards)
                            + " stone=" + stone);
                if (resume == null) {
                    if (prior == floorEnd) throw new AssertionError("missed final carried batch");
                    if (prior < floorEnd - 6 || supplied - farmBoards != floorBoards || stone != floorStone
                            || held + carriedStone == 0 || stock + cobble != 0) return;
                } else if (tick < RESTART_END) return;
            } else if (resume != null && tick < RESTART_END || resume == null
                    && (!carried || supplied - held - stock - farmBoards < 5)) return;
            int installed = 0, foundation = 0, soil = 0;
            var steps = site.type().buildSteps(site.level);
            for (int i = 0; i < site.placedSteps; i++) {
                var target = TownStructures.targetFor(site, steps.get(i));
                if (ground && (target == null || steps.get(i).y() != 0))
                    throw new AssertionError("invalid floor step " + i);
                if (ground && TownStructures.isSoil(target.state())) {
                    if (!TownStructures.isSoil(level.getBlockState(target.pos())))
                        throw new AssertionError("missing original soil at " + target.pos());
                    soil++;
                    continue;
                }
                if (target == null || !WOOD.equals(target.itemId()) && !STONE.equals(target.itemId())) continue;
                if (!TownStructures.equivalent(level.getBlockState(target.pos()), target.state()))
                    throw new AssertionError("missing " + target.itemId() + " at " + target.pos());
                if (WOOD.equals(target.itemId())) installed++;
                else foundation++;
            }
            if (ground) {
                var hut = town.firstCompletedKind("builder_hut");
                if (hut == null) throw new AssertionError("missing builder hut");
                for (int w = 0; w < 2; w++) {
                    var pos = TownStructures.stoneYardColumn(hut.originX, hut.originY + 1, hut.originZ,
                            hut.facing, hut.footprint(), w);
                    if (!level.getBlockState(pos).is(net.minecraft.world.level.block.Blocks.COBBLESTONE))
                        throw new AssertionError("missing yard cobblestone " + pos);
                }
                if (installed + foundation + soil != prior || steps.get(floorEnd).y() != 1
                        || com.civitas.ai.mc.NewTownAccessSavedData.get(server).find(site.id) != null)
                    throw new AssertionError("unverified ground or temporary access at " + prior);
                if (resume != null && (prior != floorEnd || installed != floorBoards || foundation != floorStone
                        || soil != floorEnd - floorBoards - floorStone || held + carriedStone + stock + cobble != 0))
                    throw new AssertionError("incomplete floor " + prior + " wood=" + installed + " stone="
                            + foundation + " soil=" + soil);
                Civitas.LOGGER.info("FLOOR {} placed={} wood={} stone={} soil={} held={} stock={} farmBoards={}",
                        kind, prior, installed, foundation, soil, held + carriedStone, stock + cobble, farmBoards);
            }
            if (installed < 5 || installed + held + stock + farmBoards != supplied)
                throw new AssertionError("boards installed=" + installed + " held=" + held + " stock=" + stock + " farm=" + farmBoards + " supplied=" + supplied);
            if (resume != null && (installed + farmBoards != supplied || prior <= savedSteps))
                throw new AssertionError("unfinished board batch on restart " + installed + "/" + supplied);
            if (stone != foundation + carriedStone + cobble || kind.equals("bakery") && foundation == 0)
                throw new AssertionError("cobble supplied=" + stone + " vs " + foundation + "+" + carriedStone + "+" + cobble);
            if (resume == null) {
                Files.writeString(receipt, run + " " + town.id + " " + site.id + " " + opening + " " + supplied + " " + prior + " " + kind + " " + stone
                        + " " + deliveredHoes + " " + craftedHoes + " " + stickBatches);
            }
            finish(level, "PASS SHOP-BUILD " + (resume == null ? "STOP restart fixture ready " + run : "RESTART " + resume)
                    + " " + scenario.substring("shop-".length()) + " pop=" + town.citizenCount() + " steps=" + prior + "/" + site.totalSteps
                    + " boards=" + supplied + "=" + installed + "+" + held + "+" + stock
                    + "+" + farmBoards + " farmSticks=" + stickBatches + "x2 farmHoes=" + craftedHoes + "x2"
                    + " cobble=" + stone + "=" + foundation + "+" + carriedStone + "+" + cobble
                    + " treasury=" + town.treasuryYuan + " wages=" + town.wageExpense + " tick=" + tick);
        } catch (Throwable ex) {
            Civitas.LOGGER.error("SHOP failure", ex);
            finish(level, "FAIL " + ex);
        }
    }

    private void setup(ServerLevel level, Town town) {
        opening = CitizenMigration.moneyLedger(town);
        if (town.citizenCount() != 3 || town.treasuryYuan != 0 || town.buildings.size() != 1)
            throw new AssertionError("founding baseline");
        var hall = town.buildingList().getFirst();
        // Keep the original founders outside the fixture footprint while the hall is installed.
        int offset = 0;
        for (var c : town.aliveCitizens()) {
            var pos = town.center.offset(17, 0, offset++ * 2);
            level.getEntity(c.entityId).moveTo(pos.getX() + .5, pos.getY(), pos.getZ() + .5);
        }
        TownStructures.placeInstant(level, hall);
        TownManager.onBuildingCompleted(level, town, hall, null);
        fixture(level, town, "warehouse", 28, -8);
        fixture(level, town, "builder_hut", -49, -9);
        if (meal != null || refund != null) {
            fixture(level, town, "bakery", 22, -31);
            fixture(level, town, "market", -6, -38);
        } else {
            for (int x : new int[]{-42, -18, 6}) fixture(level, town, "house_family", x, -47);
        }
        var farm = fixture(level, town, "farm", 27, 20);
        new FarmFieldSmoke().setup(level, town, farm);
        if (TownManager.foodCount(level, town) != 0 || TownStorage.countWarehouse(level, town, WOOD) != 0)
            throw new AssertionError("initial stock");
        trace(level, town);
    }

    private static BuildingInstance fixture(ServerLevel level, Town town, String kind, int dx, int dz) {
        var type = CivitasData.resolveBuilding(town, kind);
        int x = town.center.getX() + dx, y = town.townHall().originY, z = town.center.getZ() + dz;
        if (type == null || TownStructures.overlaps(town, type, x, y, z, 0, 1, null))
            throw new AssertionError("fixture " + kind + " " + x + "," + z);
        var b = new BuildingInstance(UUID.randomUUID(), type.id(), x, y, z, 0, BuildingStatus.COMPLETE);
        town.buildings.put(b.id, b);
        TownStructures.placeInstant(level, b);
        TownManager.onBuildingCompleted(level, town, b, null);
        return b;
    }

    private void restore(Town town) throws IOException {
        var parts = Files.readString(receipt).split(" ");
        if (!parts[0].equals(walls == null ? resume : floorWorld) || !town.id.toString().equals(parts[1]) || !kind.equals(parts[6]))
            throw new AssertionError("receipt identity");
        siteId = UUID.fromString(parts[2]);
        opening = Integer.parseInt(parts[3]);
        supplied = Integer.parseInt(parts[4]);
        prior = Integer.parseInt(parts[5]);
        stone = Integer.parseInt(parts[7]);
        savedSteps = prior;
        deliveredHoes = Integer.parseInt(parts[8]);
        craftedHoes = Integer.parseInt(parts[9]);
        stickBatches = Integer.parseInt(parts[10]);
        if (prior < 5) throw new AssertionError("missing construction baseline");
    }

    private void approve(ServerLevel level, Town town) {
        if (pending != null && !town.proposals.containsKey(pending)) {
            if (gui != 3) throw new AssertionError("proposal disappeared before action");
            pending = null;
            if (chosen != null) {
                var site = town.buildingList().stream().filter(b -> b.typeId.equals(chosen.typeId)
                        && b.originX == chosen.originX && b.originY == chosen.originY && b.originZ == chosen.originZ
                        && b.facing == chosen.facing).findFirst().orElseThrow();
                if (!site.status.underWorks() || site.placedSteps > 0) throw new AssertionError("prebuilt shop");
                siteId = site.id;
                trace(level, town);
            }
            return;
        }
        if (pending != null || gui != 0 || town.citizenCount() < 8 || jumps != 4
                || EraManager.getEra(town) != Era.TRADITIONAL) return;
        for (var p : town.proposalList()) if (BuildingType.isKind(p.typeId, kind)) {
            int[] size = p.type().rotateSize(p.facing);
            var district = DistrictManager.findDistrict(town, p.originX + size[0] / 2, p.originZ + size[1] / 2);
            if (district == null || !DistrictManager.policyAllows(town, p.type(), district))
                throw new AssertionError("illegal district");
            verifyRejection(level, town, p, district);
            chosen = p;
            reject = false;
            pending = p.id;
            return;
        }
        if (town.proposals.size() >= CivitasData.rules().maxPendingProposals()) {
            for (var p : town.proposalList()) if (!BuildingType.isKind(p.typeId, "market")) {
                reject = true;
                pending = p.id;
                break;
            }
        }
    }

    // A negative test on the actual pending proposal. Restore the policy in
    // this same server tick before approving through the ordinary client UI.
    private void verifyRejection(ServerLevel level, Town town, Proposal p, com.civitas.city.District district) {
        var original = List.copyOf(district.allowedCategories);
        var preview = p.previewPositions().stream().map(level::getBlockState).toList();
        var record = p.save();
        var buildings = List.copyOf(town.buildings.keySet());
        int balance = town.treasuryYuan;
        var mayor = level.getServer().getPlayerList().getPlayer(town.founder);
        try {
            district.allowedCategories.clear();
            district.allowedCategories.add("housing");
            if (mayor == null || DistrictManager.policyAllows(town, p.type(), district)
                    || TownManager.approveProposal(town, p.id, mayor, false, level)
                    || TownManager.approveProposal(town, p.id, null, true, level)
                    || town.proposals.get(p.id) != p || !record.equals(p.save())
                    || !preview.equals(p.previewPositions().stream().map(level::getBlockState).toList())
                    || !buildings.equals(List.copyOf(town.buildings.keySet())) || town.treasuryYuan != balance
                    || CitizenMigration.moneyLedger(town) != opening + town.foundingGrant)
                throw new AssertionError("policy change mutated pending proposal or ledger");
        } finally {
            district.allowedCategories.clear();
            district.allowedCategories.addAll(original);
        }
        Civitas.LOGGER.info("SHOP policy rejected manual+automatic {} unchanged, restored {}", p.id, original);
    }

    private void trace(ServerLevel level, Town town) {
        Civitas.LOGGER.info("SHOP tick={} day={} pop={} beds={} funds={} total={} mood={} food={} era={} plan={} offers={} external={} mspt={}",
                tick, level.getDayTime(), town.citizenCount(), town.housingCapacity(), town.treasuryYuan, CitizenMigration.moneyLedger(town),
                CitizenHappiness.snapshot(town).average, TownManager.foodCount(level, town), town.cityEra, town.plannerStatus,
                town.proposalList().stream().map(Proposal::typeName).toList(), supplied, level.getServer().getAverageTickTimeNanos() / 1e6);
        for (var b : town.buildingList()) if (!b.isOperational()) {
            var t = TownStructures.currentBuildTarget(b);
            Civitas.LOGGER.info("SHOP {} {} {} {}/{} box={} next={} {} holds={}", b.id, b.typeName(), b.status,
                    b.placedSteps, b.totalSteps, b.hasSiteChest, t == null ? "-" : t.itemId(), t == null ? "-" : t.pos(),
                    t == null || t.itemId()==null ? "-" : TownStorage.count(TownStorage.siteAndWarehouse(level, town, b), t.itemId()));
        }
        for (var c : town.aliveCitizens()) if (level.getEntity(c.entityId) instanceof CitizenEntity w)
            Civitas.LOGGER.info("SHOP {} {} {} {} {}", c.name, c.jobId, w.blockPosition(), w.activity(), w.inventory());
    }

    private void offer(ServerLevel level, Town town, String raw) throws IOException {
        String text = raw;
        var m = REQUEST.matcher(text);
        if (!m.find()) {
            Civitas.LOGGER.warn("SHOP unparsed {}", raw);
            return;
        }
        for (var site : town.buildingList()) {
            if (site.originX != Integer.parseInt(m.group(1)) || site.originY != Integer.parseInt(m.group(2))
                    || site.originZ != Integer.parseInt(m.group(3)) || !text.contains(site.typeName())) continue;
            String id = "minecraft:" + m.group(4);
            var item = BuiltInRegistries.ITEM.get(ResourceLocation.parse(id));
            if (!(item == Items.WOODEN_HOE && BuildingType.isKind(site.typeId, "farm")
                    || site.id.equals(siteId) && site.status.underWorks()
                    && (walls != null ? walls.requested(site, id) : id.equals(WOOD) || id.equals(STONE)))) return;
            var stock = TownStorage.siteAndWarehouse(level, town, site);
            int requested = Integer.parseInt(m.group(5));
            int before = TownStorage.count(stock, id);
            int give = Math.min(64, requested - before);
            if (give <= 0) return;
            for (var box : stock) {
                if (!(box instanceof BlockEntity be)) continue;
                var stack = new ItemStack(item, give);
                if (!TownStorage.fitsUnreserved(box, stack)) continue;
                if (TownStorage.insertUnreserved(List.of(box), stack) != 0 || TownStorage.count(stock, id) != before + give)
                    throw new AssertionError("supply mismatch " + id);
                String line = tick + " " + site.id + " " + site.placedSteps + " " + id + " " + give + " @ " + be.getBlockPos()
                        + " " + before + "->" + (before + give) + " request=" + raw;
                Files.writeString(Path.of("shop-supply.txt"), line + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                Civitas.LOGGER.info("SHOP supply {}", line);
                if (item == Items.WOODEN_HOE) deliveredHoes += give;
                if (walls != null && site.id.equals(siteId)) walls.delivered(id, give);
                if (id.equals(WOOD)) supplied += give;
                if (id.equals(STONE)) stone += give;
                return;
            }
        }
    }

    private void finish(ServerLevel level, String result) {
        var clock = level.getServer().tickRateManager();
        clock.setTickRate(20);
        if (resume == null && result.startsWith("PASS") && (ground || walls != null || "hall-scaffold".equals(scenario))) {
            // Hold the actual world at the measured boundary until the normal client save.
            clock.setFrozen(true);
        }
        double actual = (tick - (resume != null && tick >= WARMUP ? WARMUP : 20)) * 1e9 / Math.max(1L, System.nanoTime() - start);
        Civitas.LOGGER.info("TEST RATE target={} actual={} restored={}", rate, actual, clock.tickrate());
        Civitas.LOGGER.info("SHOP {}", result);
        try {
            Files.writeString(Path.of("result-" + run + ".txt"), result);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        finished = true;
    }
}
