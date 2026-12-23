package com.civitas;

import com.civitas.data.BuildingType;
import com.civitas.data.CivitasData;
import com.civitas.entity.CitizenEntity;
import com.civitas.town.Banknotes;
import com.civitas.town.BuildingInstance;
import com.civitas.town.BuildingStatus;
import com.civitas.town.CitizenRecord;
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
 * R94 isolated NEW smoke: mayor tax rate, discretionary procurement/relief
 * budgets, rejection conservation, and save/reload of remaining allowances.
 */
@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class FinanceBudgetSmoke {
    private static final long WAGE_PERIOD = 24000L;
    private static final int TREASURY = 200;
    private static final int PLAYER_WHEAT = 32;
    private static final String NEEDY = "预算救济对象";
    private static final String WHEAT = "minecraft:wheat";
    private final String run = System.getProperty("civitas.smoke");
    private final String resume = System.getProperty("civitas.resume");
    private final String world = "FinanceBudgetAi-" + (resume == null ? run : resume);
    private boolean started;
    private boolean finished;
    private int ticks;
    private int phase;
    private int phaseTick;
    private final StringBuilder trace = new StringBuilder();
    private final List<String> chat = new CopyOnWriteArrayList<>();
    private Town town;
    private BuildingInstance warehouse;
    private UUID needyId;

    public FinanceBudgetSmoke() {
        if (run == null || !UUID.fromString(run).toString().equals(run)
                || !"finance-budget".equals(System.getProperty("civitas.smokeScenario", ""))) return;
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
                        TownManager.foundTown(player, player.blockPosition(), "FinanceBudgetSmoke");
                        town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
                    }
                    check(town != null, "town missing");
                    prepareWorld(server, level);
                    discardCitizens(level);
                    spawn(level, NEEDY, 4, 0);
                    warehouse = placeCompleted(level, town, "warehouse",
                            town.center.getX() - 42, town.center.getZ() - 8);
                    TownStorage.ensureContainers(level, town, warehouse);
                    warehouse.containersReady = true;
                    check(town.warehouse() != null && warehouse.isOperational(), "warehouse not operational");
                    check(!TownStorage.warehouseContainers(level, town).isEmpty(), "warehouse has no containers");
                    clearInventory(player);
                    check(player.getInventory().add(new ItemStack(Items.WHEAT, PLAYER_WHEAT)), "seed wheat");
                    freezeTreasury(level, TREASURY);
                    check(town.marketTaxPercent == 5, "default tax " + town.marketTaxPercent);
                    check(town.procurementBudget == -1 && town.reliefBudget == -1, "default budgets not unlimited");
                    next();
                }
                case 1 -> {
                    if (phaseTick < 20) return;
                    CitizenRecord needy = find(NEEDY);
                    check(needy != null, "needy citizen missing");
                    needyId = needy.entityId;
                    setSavings(level, needy, 0);
                    Snapshot before = snapshot(level, player);
                    command(server, player, "civitas finance tax -1");
                    command(server, player, "civitas finance tax 30");
                    assertUnchanged(level, player, before, "rejected tax mutated state");
                    command(server, player, "civitas finance tax 10");
                    check(town.marketTaxPercent == 10, "tax not updated " + town.marketTaxPercent);
                    next();
                }
                case 2 -> {
                    command(server, player, "civitas finance budget procurement 50");
                    command(server, player, "civitas finance budget relief 40");
                    command(server, player, "civitas finance budget wages 10");
                    command(server, player, "civitas finance budget procurement -1");
                    check(town.procurementBudget == 50, "procurement budget " + town.procurementBudget);
                    check(town.reliefBudget == 40, "relief budget " + town.reliefBudget);
                    Snapshot before = snapshot(level, player);
                    command(server, player, "civitas finance procure minecraft:wheat 15 4");
                    assertUnchanged(level, player, before, "over-budget procure mutated state");
                    command(server, player, "civitas finance procure minecraft:wheat 10 4");
                    check(playerWheat(player) == PLAYER_WHEAT - 10, "player wheat after procure " + playerWheat(player));
                    check(warehouseWheat(level) == 10, "warehouse wheat " + warehouseWheat(level));
                    check(town.treasuryYuan == TREASURY - 40, "treasury after procure " + town.treasuryYuan);
                    check(town.procurementBudget == 10, "remaining procurement budget " + town.procurementBudget);
                    check(town.procurementExpense == 40, "procurementExpense " + town.procurementExpense);
                    before = snapshot(level, player);
                    command(server, player, "civitas finance relief \"" + NEEDY + "\" 50");
                    assertUnchanged(level, player, before, "over-budget relief mutated state");
                    command(server, player, "civitas finance relief \"" + NEEDY + "\" 30");
                    check(town.citizens.get(needyId).savings == 30, "savings after relief");
                    check(town.treasuryYuan == TREASURY - 70, "treasury after relief " + town.treasuryYuan);
                    check(town.reliefBudget == 10, "remaining relief budget " + town.reliefBudget);
                    check(town.reliefExpense == 30, "reliefExpense " + town.reliefExpense);
                    check(drops(level) == 0, "budget operations dropped items");
                    chat.clear();
                    command(server, player, "civitas finance");
                    next();
                }
                case 3 -> {
                    if (phaseTick < 8) return;
                    check(chat.stream().anyMatch(line -> line.contains("税率 10%")),
                            "finance chat missing tax 10%, chat=" + chat);
                    check(chat.stream().anyMatch(line -> line.contains("采购预算 10 元")),
                            "finance chat missing procurement budget, chat=" + chat);
                    check(chat.stream().anyMatch(line -> line.contains("救济预算 10 元")),
                            "finance chat missing relief budget, chat=" + chat);
                    CitizenRecord needy = town.citizens.get(needyId);
                    String saved = town.id + "\n" + warehouse.id + "\n" + needyId + "\n"
                            + town.marketTaxPercent + "\n" + town.procurementBudget + "\n"
                            + town.reliefBudget + "\n" + town.treasuryYuan + "\n"
                            + playerWheat(player) + "\n" + warehouseWheat(level) + "\n"
                            + needy.savings + "\n" + playerNotes(player) + "\n";
                    Files.writeString(Path.of("financebudget-" + run + ".txt"), saved);
                    TownSavedData.saveNow(server);
                    note("SAVE " + saved.replace('\n', '|'));
                    finish("PASS FINANCE-BUDGET STOP tick=" + ticks + " restart fixture ready " + run + "\n" + trace);
                }
                default -> { }
            }
        } catch (Throwable t) {
            Civitas.LOGGER.error("Finance budget smoke failed", t);
            finish("FAIL FINANCE-BUDGET phase=" + phase + " " + t + "\n" + trace);
        }
    }

    private void restart(net.minecraft.server.MinecraftServer server, ServerLevel level, ServerPlayer player) throws Exception {
        if (ticks < 5) return;
        prepareWorld(server, level);
        List<String> lines = Files.readAllLines(Path.of("financebudget-" + resume + ".txt"));
        Town restored = TownSavedData.get(server).byId(UUID.fromString(lines.get(0).trim()));
        check(restored != null, "town missing after restart");
        town = restored;
        warehouse = restored.buildings.get(UUID.fromString(lines.get(1).trim()));
        check(warehouse != null && warehouse.isOperational(), "warehouse missing after restart");
        needyId = UUID.fromString(lines.get(2).trim());
        CitizenRecord needy = restored.citizens.get(needyId);
        check(needy != null, "citizen missing after restart");
        int tax = Integer.parseInt(lines.get(3).trim());
        int procurementBudget = Integer.parseInt(lines.get(4).trim());
        int reliefBudget = Integer.parseInt(lines.get(5).trim());
        int treasury = Integer.parseInt(lines.get(6).trim());
        int wheatPlayer = Integer.parseInt(lines.get(7).trim());
        int wheatWarehouse = Integer.parseInt(lines.get(8).trim());
        int savings = Integer.parseInt(lines.get(9).trim());
        int notes = Integer.parseInt(lines.get(10).trim());
        if (ticks == 5) {
            note("RESTART tax=" + town.marketTaxPercent + " procurementBudget=" + town.procurementBudget
                    + " reliefBudget=" + town.reliefBudget + " treasury=" + town.treasuryYuan
                    + " wheatPlayer=" + playerWheat(player) + " warehouse=" + warehouseWheat(level)
                    + " savings=" + needy.savings);
        }
        if (ticks < 20) return;
        check(town.marketTaxPercent == tax && tax == 10, "tax changed after restart");
        check(town.procurementBudget == procurementBudget && procurementBudget == 10,
                "procurementBudget changed after restart");
        check(town.reliefBudget == reliefBudget && reliefBudget == 10, "reliefBudget changed after restart");
        check(town.treasuryYuan == treasury, "treasury changed after restart");
        check(playerWheat(player) == wheatPlayer, "player wheat changed after restart");
        check(warehouseWheat(level) == wheatWarehouse, "warehouse wheat changed after restart");
        check(needy.savings == savings, "savings changed after restart");
        check(playerNotes(player) == notes, "notes changed after restart");
        Snapshot before = snapshot(level, player);
        command(server, player, "civitas finance procure minecraft:wheat 5 4");
        assertUnchanged(level, player, before, "post-reload budget procure mutated state");
        command(server, player, "civitas finance budget procurement off");
        check(town.procurementBudget == -1, "procurement budget not cleared");
        command(server, player, "civitas finance procure minecraft:wheat 5 4");
        check(playerWheat(player) == wheatPlayer - 5, "player wheat after uncapped procure");
        check(warehouseWheat(level) == wheatWarehouse + 5, "warehouse wheat after uncapped procure");
        check(town.treasuryYuan == treasury - 20, "treasury after uncapped procure " + town.treasuryYuan);
        check(town.procurementBudget == -1, "cleared budget mutated");
        check(town.reliefBudget == 10, "relief budget drifted");
        check(town.marketTaxPercent == 10, "tax drifted after reload actions");
        command(server, player, "civitas finance");
        finish("PASS FINANCE-BUDGET RESTART tick=" + ticks + " tax=" + town.marketTaxPercent
                + " procurementBudget=" + town.procurementBudget + " reliefBudget=" + town.reliefBudget
                + " treasury=" + town.treasuryYuan + " wheatPlayer=" + playerWheat(player)
                + " warehouse=" + warehouseWheat(level) + " savings=" + needy.savings + "\n" + trace);
    }

    private Snapshot snapshot(ServerLevel level, ServerPlayer player) {
        CitizenRecord needy = needyId == null ? null : town.citizens.get(needyId);
        return new Snapshot(town.marketTaxPercent, town.procurementBudget, town.reliefBudget,
                town.treasuryYuan, town.procurementExpense, town.reliefExpense,
                playerWheat(player), warehouseWheat(level), playerNotes(player),
                needy == null ? -1 : needy.savings, drops(level));
    }

    private void assertUnchanged(ServerLevel level, ServerPlayer player, Snapshot before, String message) {
        Snapshot now = snapshot(level, player);
        check(now.tax == before.tax, message + " tax " + now.tax);
        check(now.procurementBudget == before.procurementBudget, message + " procurementBudget " + now.procurementBudget);
        check(now.reliefBudget == before.reliefBudget, message + " reliefBudget " + now.reliefBudget);
        check(now.treasury == before.treasury, message + " treasury " + now.treasury);
        check(now.procurementExpense == before.procurementExpense, message + " procurementExpense");
        check(now.reliefExpense == before.reliefExpense, message + " reliefExpense");
        check(now.playerWheat == before.playerWheat, message + " player wheat " + now.playerWheat);
        check(now.warehouseWheat == before.warehouseWheat, message + " warehouse wheat " + now.warehouseWheat);
        check(now.notes == before.notes, message + " notes " + now.notes);
        check(now.savings == before.savings, message + " savings " + now.savings);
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

    private CitizenRecord find(String name) {
        for (CitizenRecord record : town.aliveCitizens()) {
            if (name.equals(record.name)) return record;
        }
        return null;
    }

    private void spawn(ServerLevel level, String name, int dz, int savings) {
        CitizenEntity c = CitizenEntity.create(level, town.id, name, town.citizens.size(), "", null);
        check(c != null, "citizen create");
        c.moveTo(town.center.getX() + 6.5, town.center.getY(), town.center.getZ() + dz + 0.5, 0, 0);
        CitizenRecord record = new CitizenRecord(c.getUUID(), name, town.citizens.size());
        record.jobId = "";
        record.openingGranted = true;
        record.savings = savings;
        c.setSavings(savings);
        town.citizens.put(record.entityId, record);
        check(level.addFreshEntity(c), "spawn");
    }

    private void setSavings(ServerLevel level, CitizenRecord record, int savings) {
        record.savings = savings;
        record.openingGranted = true;
        CitizenEntity citizen = citizen(level, record);
        if (citizen != null) {
            citizen.setSavings(savings);
        }
    }

    private CitizenEntity citizen(ServerLevel level, CitizenRecord record) {
        Entity entity = level.getEntity(record.entityId);
        return entity instanceof CitizenEntity citizen ? citizen : null;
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

    private record Snapshot(int tax, int procurementBudget, int reliefBudget, int treasury,
                            long procurementExpense, long reliefExpense, int playerWheat,
                            int warehouseWheat, int notes, int savings, int drops) { }
}
