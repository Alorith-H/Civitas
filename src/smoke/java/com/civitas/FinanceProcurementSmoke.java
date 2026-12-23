package com.civitas;

import com.civitas.data.BuildingType;
import com.civitas.data.CivitasData;
import com.civitas.entity.CitizenEntity;
import com.civitas.town.Banknotes;
import com.civitas.town.BuildingInstance;
import com.civitas.town.BuildingStatus;
import com.civitas.town.Town;
import com.civitas.town.TownManager;
import com.civitas.town.TownSavedData;
import com.civitas.town.TownStorage;
import com.civitas.town.TownStructures;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.AABB;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientChatReceivedEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * R93 isolated NEW smoke: mayor-only public procurement of real goods into a
 * real warehouse, paid from real treasury as real banknotes, with rejection
 * conservation and save/reload.
 */
@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class FinanceProcurementSmoke {
    private static final long WAGE_PERIOD = 24000L;
    private static final int TREASURY = 200;
    private static final int PLAYER_WHEAT = 16;
    private static final int PROCURE_COUNT = 10;
    private static final int UNIT_PRICE = 4;
    private static final int TOTAL = PROCURE_COUNT * UNIT_PRICE;
    private static final String WHEAT = "minecraft:wheat";
    private final String run = System.getProperty("civitas.smoke");
    private final String resume = System.getProperty("civitas.resume");
    private final String world = "FinanceProcurementAi-" + (resume == null ? run : resume);
    private boolean started;
    private boolean finished;
    private int ticks;
    private int phase;
    private int phaseTick;
    private final StringBuilder trace = new StringBuilder();
    private final List<String> chat = new CopyOnWriteArrayList<>();
    private Town town;
    private BuildingInstance warehouse;

    public FinanceProcurementSmoke() {
        if (run == null || !UUID.fromString(run).toString().equals(run)
                || !"finance-procurement".equals(System.getProperty("civitas.smokeScenario", ""))) return;
        NeoForge.EVENT_BUS.addListener(this::client);
        NeoForge.EVENT_BUS.addListener(this::clientChat);
        NeoForge.EVENT_BUS.addListener(this::server);
    }

    private void clientChat(ClientChatReceivedEvent event) {
        String text = event.getMessage().getString();
        chat.add(text);
        note("CLIENT CHAT " + text);
    }

    private void client(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        mc.options.pauseOnLostFocus = false;
        if (finished) { mc.stop(); return; }
        if (resume == null && !started && mc.screen instanceof TitleScreen title) {
            started = true;
            var settings = new LevelSettings(world, GameType.CREATIVE, false, Difficulty.PEACEFUL,
                    true, new GameRules(), WorldDataConfiguration.DEFAULT);
            mc.createWorldOpenFlows().createFreshLevel(world, settings, new WorldOptions(42L, false, false),
                    access -> access.registryOrThrow(net.minecraft.core.registries.Registries.WORLD_PRESET)
                            .getOrThrow(WorldPresets.FLAT).createWorldDimensions(), title);
        }
    }

    private void server(ServerTickEvent.Post event) {
        var server = event.getServer();
        if (finished || !world.equals(server.getWorldData().getLevelName()) || server.getPlayerList().getPlayers().isEmpty()) return;
        try {
            ticks++;
            ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
            ServerLevel level = server.overworld();
            town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
            if (resume != null) {
                restart(server, level, player);
                return;
            }
            prepareWorld(server, level);
            clearHostiles(level);
            phaseTick++;
            switch (phase) {
                case 0 -> {
                    if (ticks < 20) return;
                    if (town == null) {
                        TownManager.foundTown(player, player.blockPosition(), "FinanceProcurementSmoke");
                        town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
                    }
                    check(town != null, "town missing");
                    prepareWorld(server, level);
                    discardCitizens(level);
                    clearInventory(player);
                    check(player.getInventory().add(new ItemStack(Items.WHEAT, PLAYER_WHEAT)), "seed wheat");
                    freezeTreasury(level, TREASURY);
                    check(playerWheat(player) == PLAYER_WHEAT, "player wheat " + playerWheat(player));
                    check(town.treasuryYuan == TREASURY, "treasury " + town.treasuryYuan);
                    check(town.procurementExpense == 0, "procurementExpense " + town.procurementExpense);
                    check(TownStorage.warehouseContainers(level, town).isEmpty(),
                            "town already has operational warehouse containers");
                    next();
                }
                case 1 -> {
                    Snapshot before = snapshot(level, player);
                    command(server, player, "civitas finance procure minecraft:wheat 0 4");
                    command(server, player, "civitas finance procure minecraft:wheat -3 4");
                    command(server, player, "civitas finance procure minecraft:wheat 10 0");
                    command(server, player, "civitas finance procure minecraft:wheat 10 -2");
                    command(server, player, "civitas finance procure minecraft:not_a_real_item_xyz 10 4");
                    command(server, player, "civitas finance procure civitas:coin 1 1");
                    command(server, player, "civitas finance procure civitas:note_1 1 1");
                    command(server, player, "civitas finance procure minecraft:wheat 20 4");
                    town.treasuryYuan = 10;
                    command(server, player, "civitas finance procure minecraft:wheat 10 4");
                    town.treasuryYuan = TREASURY;
                    command(server, player, "civitas finance procure minecraft:wheat 10 4");
                    assertUnchanged(level, player, before, "rejected procurement mutated state");
                    check(drops(level) == 0, "rejected procurement dropped items");
                    next();
                }
                case 2 -> {
                    if (phaseTick < 8) return;
                    check(chat.stream().anyMatch(line -> line.contains("采购数量必须是正整数")),
                            "missing count rejection chat, chat=" + chat);
                    check(chat.stream().anyMatch(line -> line.contains("采购单价必须是正整数")),
                            "missing unitPrice rejection chat, chat=" + chat);
                    check(chat.stream().anyMatch(line -> line.contains("未知物品")),
                            "missing unknown item rejection chat, chat=" + chat);
                    check(chat.stream().anyMatch(line -> line.contains("不能把纸币或硬币当作公共采购货物")),
                            "missing banknote rejection chat, chat=" + chat);
                    check(chat.stream().anyMatch(line -> line.contains("背包里没有足够的未改动物品")),
                            "missing short-stock rejection chat, chat=" + chat);
                    check(chat.stream().anyMatch(line -> line.contains("城镇金库不足")),
                            "missing treasury rejection chat, chat=" + chat);
                    check(chat.stream().anyMatch(line -> line.contains("没有可运营的真实仓库")),
                            "missing warehouse rejection chat, chat=" + chat);
                    note("REJECT invalid/unknown/banknote/short-stock/treasury/no-warehouse wheat="
                            + playerWheat(player) + " treasury=" + town.treasuryYuan
                            + " notes=" + playerNotes(player) + " procure=" + town.procurementExpense);
                    next();
                }
                case 3 -> {
                    warehouse = placeCompleted(level, town, "warehouse",
                            town.center.getX() - 42, town.center.getZ() - 8);
                    TownStorage.ensureContainers(level, town, warehouse);
                    warehouse.containersReady = true;
                    check(town.warehouse() != null && warehouse.isOperational(), "warehouse not operational");
                    check(!TownStorage.warehouseContainers(level, town).isEmpty(), "warehouse has no containers");
                    check(warehouseWheat(level) == 0, "warehouse wheat not empty");
                    freezeTreasury(level, TREASURY);
                    next();
                }
                case 4 -> {
                    command(server, player, "civitas finance procure minecraft:wheat "
                            + PROCURE_COUNT + " " + UNIT_PRICE);
                    check(playerWheat(player) == PLAYER_WHEAT - PROCURE_COUNT,
                            "player wheat after procure " + playerWheat(player));
                    check(warehouseWheat(level) == PROCURE_COUNT, "warehouse wheat " + warehouseWheat(level));
                    check(town.treasuryYuan == TREASURY - TOTAL, "treasury after procure " + town.treasuryYuan);
                    check(playerNotes(player) == TOTAL, "player notes " + playerNotes(player));
                    check(town.procurementExpense == TOTAL, "procurementExpense " + town.procurementExpense);
                    check(drops(level) == 0, "valid procurement dropped items");
                    note("PROCURE wheatPlayer=" + playerWheat(player) + " warehouse=" + warehouseWheat(level)
                            + " treasury=" + town.treasuryYuan + " notes=" + playerNotes(player)
                            + " procure=" + town.procurementExpense);
                    chat.clear();
                    command(server, player, "civitas finance");
                    next();
                }
                case 5 -> {
                    if (phaseTick < 8) return;
                    check(chat.stream().anyMatch(line -> line.contains("累计采购") && line.contains(TOTAL + " 元")),
                            "finance chat missing procurementExpense, chat=" + chat);
                    String saved = town.id + "\n" + warehouse.id + "\n"
                            + playerWheat(player) + "\n" + warehouseWheat(level) + "\n"
                            + playerNotes(player) + "\n" + town.treasuryYuan + "\n"
                            + town.procurementExpense + "\n";
                    Files.writeString(Path.of("financeprocurement-" + run + ".txt"), saved);
                    TownSavedData.saveNow(server);
                    note("SAVE " + saved.replace('\n', '|'));
                    finish("PASS FINANCE-PROCUREMENT STOP tick=" + ticks + " restart fixture ready " + run + "\n" + trace);
                }
                default -> { }
            }
        } catch (Throwable t) {
            Civitas.LOGGER.error("Finance procurement smoke failed", t);
            finish("FAIL FINANCE-PROCUREMENT phase=" + phase + " " + t + "\n" + trace);
        }
    }

    private void restart(net.minecraft.server.MinecraftServer server, ServerLevel level, ServerPlayer player) throws Exception {
        if (ticks < 5) return;
        prepareWorld(server, level);
        List<String> lines = Files.readAllLines(Path.of("financeprocurement-" + resume + ".txt"));
        Town restored = TownSavedData.get(server).byId(UUID.fromString(lines.get(0).trim()));
        check(restored != null, "town missing after restart");
        town = restored;
        warehouse = restored.buildings.get(UUID.fromString(lines.get(1).trim()));
        check(warehouse != null && warehouse.isOperational(), "warehouse missing after restart");
        int wheatPlayer = Integer.parseInt(lines.get(2).trim());
        int wheatWarehouse = Integer.parseInt(lines.get(3).trim());
        int notes = Integer.parseInt(lines.get(4).trim());
        int treasury = Integer.parseInt(lines.get(5).trim());
        long procure = Long.parseLong(lines.get(6).trim());
        if (ticks == 5) {
            note("RESTART wheatPlayer=" + playerWheat(player) + " warehouse=" + warehouseWheat(level)
                    + " notes=" + playerNotes(player) + " treasury=" + town.treasuryYuan
                    + " procure=" + town.procurementExpense);
        }
        if (ticks < 20) return;
        check(playerWheat(player) == wheatPlayer, "player wheat changed after restart");
        check(warehouseWheat(level) == wheatWarehouse, "warehouse wheat changed after restart");
        check(playerNotes(player) == notes, "player notes changed after restart");
        check(town.treasuryYuan == treasury, "treasury changed after restart");
        check(town.procurementExpense == procure, "procurementExpense changed after restart");
        check(drops(level) == 0, "drops after restart");
        command(server, player, "civitas finance");
        finish("PASS FINANCE-PROCUREMENT RESTART tick=" + ticks + " wheatPlayer=" + playerWheat(player)
                + " warehouse=" + warehouseWheat(level) + " notes=" + playerNotes(player)
                + " treasury=" + town.treasuryYuan + " procurementExpense=" + town.procurementExpense
                + "\n" + trace);
    }

    private Snapshot snapshot(ServerLevel level, ServerPlayer player) {
        return new Snapshot(playerWheat(player), warehouseWheat(level), playerNotes(player),
                town.treasuryYuan, town.procurementExpense, drops(level));
    }

    private void assertUnchanged(ServerLevel level, ServerPlayer player, Snapshot before, String message) {
        Snapshot now = snapshot(level, player);
        check(now.playerWheat == before.playerWheat, message + " player wheat " + now.playerWheat);
        check(now.warehouseWheat == before.warehouseWheat, message + " warehouse wheat " + now.warehouseWheat);
        check(now.notes == before.notes, message + " notes " + now.notes);
        check(now.treasury == before.treasury, message + " treasury " + now.treasury);
        check(now.procure == before.procure, message + " procure " + now.procure);
        check(now.drops == before.drops, message + " drops " + now.drops);
    }

    private BuildingInstance placeCompleted(ServerLevel level, Town town, String kind, int originX, int originZ) {
        BuildingType type = CivitasData.resolveBuilding(town, kind);
        check(type != null, kind + " blueprint missing");
        int facing = 0;
        int[] size = type.rotateSize(facing);
        int originY = TownStructures.medianTerrain(level, originX, originZ, originX + size[0] - 1, originZ + size[1] - 1);
        level.getChunkAt(new BlockPos(originX, originY, originZ));
        level.getChunkAt(new BlockPos(originX + size[0] - 1, originY, originZ + size[1] - 1));
        BuildingInstance building = new BuildingInstance(UUID.randomUUID(), type.id(), originX, originY, originZ,
                facing, BuildingStatus.COMPLETE);
        building.level = 1;
        building.totalSteps = type.buildSteps(1).size();
        building.placedSteps = building.totalSteps;
        building.createdTick = level.getGameTime();
        building.landPaid = true;
        town.buildings.put(building.id, building);
        TownStructures.placeInstant(level, building);
        check(building.status == BuildingStatus.COMPLETE, kind + " did not complete in fixture");
        return building;
    }

    private void discardCitizens(ServerLevel level) {
        for (var record : new ArrayList<>(town.citizens.values())) {
            var entity = level.getEntity(record.entityId);
            if (entity != null) {
                entity.discard();
            }
        }
        town.citizens.clear();
    }

    private void clearInventory(ServerPlayer player) {
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            player.getInventory().setItem(i, ItemStack.EMPTY);
        }
    }

    private int playerWheat(ServerPlayer player) {
        return player.getInventory().countItem(Items.WHEAT);
    }

    private int warehouseWheat(ServerLevel level) {
        return TownStorage.countWarehouse(level, town, WHEAT);
    }

    private int playerNotes(ServerPlayer player) {
        return Banknotes.valueIn(List.of(player.getInventory()));
    }

    private int drops(ServerLevel level) {
        AABB area = new AABB(town.center).inflate(256);
        return level.getEntitiesOfClass(ItemEntity.class, area, entity -> !entity.isRemoved()).size();
    }

    private void freezeTreasury(ServerLevel level, int treasury) {
        TownStorage.absorbNotesIntoTreasury(level, town);
        town.treasuryYuan = treasury;
        town.lastWageDay = Banknotes.wageSlot(level.getDayTime());
    }

    private void prepareWorld(net.minecraft.server.MinecraftServer server, ServerLevel level) {
        server.setDifficulty(Difficulty.PEACEFUL, true);
        long slot = Banknotes.wageSlot(level.getDayTime());
        level.setDayTime(1000L + slot * WAGE_PERIOD);
        level.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(false, server);
        level.getGameRules().getRule(GameRules.RULE_DAYLIGHT).set(false, server);
        if (town != null) {
            town.lastMigrationTick = level.getGameTime();
            town.lastWageDay = slot;
        }
    }

    private void clearHostiles(ServerLevel level) {
        List<Entity> drop = new ArrayList<>();
        for (Entity entity : level.getAllEntities()) {
            if (entity instanceof Enemy && entity.isAlive() && !(entity instanceof CitizenEntity)) {
                drop.add(entity);
            }
        }
        for (Entity entity : drop) entity.discard();
    }

    private void command(net.minecraft.server.MinecraftServer server, ServerPlayer player, String command) {
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withEntity(player), command);
        note("CMD /" + command);
    }

    private void next() { phase++; phaseTick = 0; }

    private void note(String message) {
        trace.append(ticks).append(" [p").append(phase).append("] ").append(message).append("\n");
        Civitas.LOGGER.info("SMOKE {} {}", ticks, message);
    }

    private void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
    private void finish(String result) { try { Files.writeString(Path.of("result-" + run + ".txt"), result + "\n"); } catch (Exception ignored) {} finished = true; }

    private record Snapshot(int playerWheat, int warehouseWheat, int notes, int treasury, long procure, int drops) { }
}
