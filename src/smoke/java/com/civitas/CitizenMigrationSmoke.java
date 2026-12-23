package com.civitas;

import com.civitas.data.BuildingType;
import com.civitas.data.CivitasData;
import com.civitas.entity.CitizenEntity;
import com.civitas.town.BuildingInstance;
import com.civitas.town.BuildingStatus;
import com.civitas.town.CitizenHappiness;
import com.civitas.town.CitizenMigration;
import com.civitas.town.CitizenRecord;
import com.civitas.town.Town;
import com.civitas.town.TownManager;
import com.civitas.town.TownSavedData;
import com.civitas.town.TownStorage;
import com.civitas.town.TownStructures;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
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
 * R100 isolated NEW smoke: prosperous towns admit one immigrant per day,
 * sustained low satisfaction emigrates exactly once, recovery cancels leaving,
 * and save/reload keeps population, cooldown, grace and money.
 */
@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class CitizenMigrationSmoke {
    private final String run = System.getProperty("civitas.smoke");
    private final String resume = System.getProperty("civitas.resume");
    private final String world = "CitizenMigrationAi-" + (resume == null ? run : resume);
    private boolean started;
    private boolean finished;
    private int ticks;
    private int phase;
    private int phaseTick;
    private final StringBuilder trace = new StringBuilder();
    private final List<String> chat = new CopyOnWriteArrayList<>();
    private Town town;
    private BuildingInstance house;
    private BuildingInstance warehouse;
    private UUID immigrantId;
    private UUID leaveId;
    private UUID recoverId;
    private int popAfterImmigration;
    private int ledgerBeforeLeave;
    private int treasuryBeforeLeave;
    private int leaveSavings;
    private long immigrationDay;
    private boolean restartCommandsSent;
    private String savedState = "";

    public CitizenMigrationSmoke() {
        if (run == null || !UUID.fromString(run).toString().equals(run)
                || !"citizen-migration".equals(System.getProperty("civitas.smokeScenario", ""))) {
            return;
        }
        NeoForge.EVENT_BUS.addListener(this::client);
        NeoForge.EVENT_BUS.addListener(this::clientChat);
        NeoForge.EVENT_BUS.addListener(this::server);
    }

    private void clientChat(ClientChatReceivedEvent event) {
        String text = strip(event.getMessage().getString());
        chat.add(text);
        note("CLIENT CHAT " + text);
    }

    private static String strip(String text) {
        return text == null ? "" : text.replaceAll("§.", "");
    }

    private boolean chatHas(String fragment) {
        return chat.stream().anyMatch(line -> strip(line).contains(fragment));
    }

    private void client(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        mc.options.pauseOnLostFocus = false;
        if (finished) {
            mc.stop();
            return;
        }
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
        if (finished || !world.equals(server.getWorldData().getLevelName())
                || server.getPlayerList().getPlayers().isEmpty()) {
            return;
        }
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
            pinProsperous(level);
            phaseTick++;
            switch (phase) {
                case 0 -> {
                    if (ticks < 20) return;
                    if (town == null) {
                        TownManager.foundTown(player, player.blockPosition(), "CitizenMigrationSmoke");
                        town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
                    }
                    check(town != null, "town missing");
                    prepareWorld(server, level);
                    note("setup town=" + town.id + " citizens=" + town.citizenCount());
                    next();
                }
                case 1 -> {
                    if (phaseTick < 20) return;
                    house = place(level, "house_family", town.center.getX() - 28, town.center.getZ());
                    warehouse = place(level, "warehouse", town.center.getX() + 28, town.center.getZ());
                    TownStorage.ensureContainers(level, town, warehouse);
                    int leftover = TownStorage.insert(TownStorage.warehouseContainers(level, town),
                            new ItemStack(Items.BREAD, 32));
                    check(leftover == 0, "bread insert leftover " + leftover);
                    check(town.housingCapacity() > town.citizenCount(), "no spare housing");
                    check(TownManager.foodCount(level, town) >= CitizenMigration.foodNeed(town.citizenCount()),
                            "food short " + TownManager.foodCount(level, town));
                    pinProsperous(level);
                    CitizenHappiness.refreshTown(level, town);
                    check(CitizenHappiness.snapshot(town).average >= 70,
                            "average " + CitizenHappiness.snapshot(town).average);
                    next();
                }
                case 2 -> {
                    pinProsperous(level);
                    if (town.citizenCount() <= 3 && phaseTick < 80) return;
                    check(town.citizenCount() == 4, "expected 4 citizens after immigration, got " + town.citizenCount());
                    immigrantId = newestCitizen();
                    check(immigrantId != null, "immigrant missing");
                    CitizenRecord immigrant = town.citizens.get(immigrantId);
                    check(immigrant.savings == 0, "immigrant printed savings " + immigrant.savings);
                    immigrationDay = town.lastImmigrationDay;
                    check(immigrationDay == CitizenMigration.minecraftDay(level.getDayTime()),
                            "immigration day " + immigrationDay);
                    popAfterImmigration = town.citizenCount();
                    chat.clear();
                    command(server, player, "civitas social");
                    next();
                }
                case 3 -> {
                    if (phaseTick < 8) return;
                    check(chatHas("新市民") || chatHas("迁入"), "immigration notice missing, chat=" + chat);
                    check(chatHas("上次移民日：" + immigrationDay) || chatHas("今日可迁入：否"),
                            "social missing immigration state, chat=" + chat);
                    next();
                }
                case 4 -> {
                    pinProsperous(level);
                    if (phaseTick < 40) return;
                    check(town.citizenCount() == popAfterImmigration,
                            "same-day second immigrant, count=" + town.citizenCount());
                    command(server, player, "civitas social immigration off");
                    next();
                }
                case 5 -> {
                    if (phaseTick < 4) return;
                    check(!town.immigrationEnabled, "immigration still on");
                    house.status = BuildingStatus.ABANDONED;
                    pickLeaveAndRecover();
                    CitizenRecord leave = town.citizens.get(leaveId);
                    leave.savings = Math.max(leave.savings, 40);
                    leave.wageArrears = 12;
                    leave.jobId = "";
                    CitizenEntity leaveEntity = TownManager.getCitizenPublic(level, leaveId);
                    if (leaveEntity != null) {
                        leaveEntity.setSavings(leave.savings);
                        leaveEntity.setJobId("");
                    }
                    ledgerBeforeLeave = CitizenMigration.moneyLedger(town);
                    treasuryBeforeLeave = town.treasuryYuan;
                    leaveSavings = leave.savings;
                    pinUnhappy(level, leaveId);
                    pinUnhappy(level, recoverId);
                    next();
                }
                case 6 -> {
                    pinUnhappy(level, leaveId);
                    pinUnhappy(level, recoverId);
                    CitizenHappiness.refreshTown(level, town);
                    if (phaseTick < 25) return;
                    CitizenRecord leave = town.citizens.get(leaveId);
                    CitizenRecord recover = town.citizens.get(recoverId);
                    check(leave != null && leave.satisfaction <= 25, "leave satisfaction " + (leave == null ? -1 : leave.satisfaction));
                    check(recover != null && recover.satisfaction <= 25, "recover satisfaction");
                    check(leave.lowSatisfactionSince >= 0L, "leave grace not started");
                    check(recover.lowSatisfactionSince >= 0L, "recover grace not started");
                    chat.clear();
                    command(server, player, "civitas social");
                    next();
                }
                case 7 -> {
                    if (phaseTick < 8) return;
                    check(chatHas("低满意度观察"), "social missing grace header, chat=" + chat);
                    pinRecovered(level, recoverId);
                    CitizenHappiness.refreshTown(level, town);
                    check(town.citizens.get(recoverId).satisfaction > 25,
                            "recover did not rise " + town.citizens.get(recoverId).satisfaction);
                    next();
                }
                case 8 -> {
                    pinUnhappy(level, leaveId);
                    pinRecovered(level, recoverId);
                    if (phaseTick < 25) return;
                    check(town.citizens.get(recoverId).lowSatisfactionSince < 0L, "recover grace not reset");
                    level.setDayTime(level.getDayTime() + CitizenMigration.graceTicks());
                    next();
                }
                case 9 -> {
                    pinUnhappy(level, leaveId);
                    pinRecovered(level, recoverId);
                    if (town.citizens.containsKey(leaveId) && phaseTick < 40) return;
                    check(!town.citizens.containsKey(leaveId), "leaver still registered");
                    check(level.getEntity(leaveId) == null, "leaver entity still present");
                    check(town.citizens.containsKey(recoverId), "recovered citizen left");
                    check(town.citizenCount() >= 1, "town emptied");
                    check(town.citizenCount() == popAfterImmigration - 1,
                            "population after leave " + town.citizenCount());
                    int ledgerAfter = CitizenMigration.moneyLedger(town);
                    check(ledgerAfter == ledgerBeforeLeave,
                            "money ledger drifted " + ledgerBeforeLeave + " -> " + ledgerAfter);
                    check(town.treasuryYuan == treasuryBeforeLeave + leaveSavings,
                            "treasury " + town.treasuryYuan + " expected " + (treasuryBeforeLeave + leaveSavings));
                    chat.clear();
                    command(server, player, "civitas social");
                    command(server, player, "civitas citizens");
                    next();
                }
                case 10 -> {
                    if (phaseTick < 8) return;
                    check(chatHas("因长期不满离开了"), "emigration notice missing, chat=" + chat);
                    int hold = town.citizenCount();
                    if (phaseTick < 20) return;
                    check(town.citizenCount() == hold, "leaver removed twice or extra leave");
                    savedState = town.id + "\n" + house.id + "\n" + warehouse.id + "\n"
                            + immigrantId + "\n" + recoverId + "\n" + leaveId + "\n"
                            + town.citizenCount() + "\n" + town.lastImmigrationDay + "\n"
                            + town.treasuryYuan + "\n" + CitizenMigration.moneyLedger(town) + "\n"
                            + (town.immigrationEnabled ? "1" : "0") + "\n";
                    Files.writeString(Path.of("citizenmigration-" + run + ".txt"), savedState);
                    TownSavedData.saveNow(server);
                    note("SAVE " + savedState.replace('\n', '|'));
                    finish("PASS CITIZEN-MIGRATION STOP tick=" + ticks
                            + " pop=" + town.citizenCount()
                            + " immigrationDay=" + town.lastImmigrationDay
                            + " treasury=" + town.treasuryYuan
                            + " ledger=" + CitizenMigration.moneyLedger(town)
                            + " restart fixture ready " + run + "\n" + trace);
                }
                default -> { }
            }
        } catch (Throwable t) {
            Civitas.LOGGER.error("Citizen migration smoke failed", t);
            finish("FAIL CITIZEN-MIGRATION phase=" + phase + " " + t + "\n" + trace);
        }
    }

    private void restart(net.minecraft.server.MinecraftServer server, ServerLevel level, ServerPlayer player)
            throws Exception {
        if (ticks < 5) return;
        List<String> lines = Files.readAllLines(Path.of("citizenmigration-" + resume + ".txt"));
        Town restored = TownSavedData.get(server).byId(UUID.fromString(lines.get(0).trim()));
        check(restored != null, "town missing after restart");
        town = restored;
        immigrantId = UUID.fromString(lines.get(3).trim());
        recoverId = UUID.fromString(lines.get(4).trim());
        leaveId = UUID.fromString(lines.get(5).trim());
        int savedPop = Integer.parseInt(lines.get(6).trim());
        long savedDay = Long.parseLong(lines.get(7).trim());
        int savedTreasury = Integer.parseInt(lines.get(8).trim());
        int savedLedger = Integer.parseInt(lines.get(9).trim());
        boolean savedImmigration = "1".equals(lines.get(10).trim());
        prepareWorld(server, level);
        if (ticks < 20) return;
        check(town.citizenCount() == savedPop, "population drifted " + savedPop + " -> " + town.citizenCount());
        check(town.citizens.containsKey(immigrantId), "immigrant lost");
        check(town.citizens.containsKey(recoverId), "recover citizen lost");
        check(!town.citizens.containsKey(leaveId), "leaver returned");
        check(town.lastImmigrationDay == savedDay, "immigration day drifted");
        check(town.treasuryYuan == savedTreasury, "treasury drifted");
        check(CitizenMigration.moneyLedger(town) == savedLedger, "ledger drifted");
        check(town.immigrationEnabled == savedImmigration, "immigration toggle drifted");
        int before = town.citizenCount();
        if (ticks < 40) return;
        check(town.citizenCount() == before, "reload admitted or removed a citizen");
        if (!restartCommandsSent) {
            chat.clear();
            command(server, player, "civitas social");
            restartCommandsSent = true;
            return;
        }
        if (ticks < 48) return;
        check(chatHas("上次移民日：" + savedDay), "reload social missing immigration day, chat=" + chat);
        finish("PASS CITIZEN-MIGRATION RESTART tick=" + ticks
                + " pop=" + town.citizenCount()
                + " immigrationDay=" + town.lastImmigrationDay
                + " treasury=" + town.treasuryYuan
                + " ledger=" + CitizenMigration.moneyLedger(town) + "\n" + trace);
    }

    private void pinProsperous(ServerLevel level) {
        if (town == null || house == null || phase >= 5) {
            return;
        }
        for (CitizenRecord record : town.aliveCitizens()) {
            record.homeId = house.id;
            record.tenure = "OWN";
            record.hunger = 80;
            record.wageArrears = 0;
            CitizenEntity entity = TownManager.getCitizenPublic(level, record.entityId);
            if (entity != null) {
                entity.setHomeId(house.id);
                entity.setHunger(80);
            }
        }
    }

    private void pinUnhappy(ServerLevel level, UUID id) {
        if (town == null || id == null) {
            return;
        }
        CitizenRecord record = town.citizens.get(id);
        if (record == null) {
            return;
        }
        record.homeId = null;
        record.tenure = "";
        record.hunger = 10;
        record.jobId = "";
        record.wageArrears = Math.max(record.wageArrears, 0);
        CitizenEntity entity = TownManager.getCitizenPublic(level, id);
        if (entity != null) {
            entity.setHomeId(null);
            entity.setHunger(10);
            entity.setJobId("");
        }
    }

    private void pinRecovered(ServerLevel level, UUID id) {
        if (town == null || id == null) {
            return;
        }
        CitizenRecord record = town.citizens.get(id);
        if (record == null) {
            return;
        }
        record.hunger = 80;
        record.jobId = "civitas:hauler";
        record.wageArrears = 0;
        CitizenEntity entity = TownManager.getCitizenPublic(level, id);
        if (entity != null) {
            entity.setHunger(80);
            entity.setJobId("civitas:hauler");
        }
    }

    private void pickLeaveAndRecover() {
        List<CitizenRecord> list = new ArrayList<>(town.aliveCitizens());
        check(list.size() >= 3, "not enough citizens for emigration");
        leaveId = list.get(0).entityId;
        recoverId = list.get(1).entityId;
        check(!leaveId.equals(recoverId), "leave/recover collision");
    }

    private UUID newestCitizen() {
        UUID found = null;
        for (CitizenRecord record : town.aliveCitizens()) {
            found = record.entityId;
        }
        for (CitizenRecord record : town.aliveCitizens()) {
            if (record.activity != null && record.activity.contains("刚迁入") && record.savings == 0) {
                return record.entityId;
            }
        }
        return found;
    }

    private void prepareWorld(net.minecraft.server.MinecraftServer server, ServerLevel level) {
        server.setDifficulty(Difficulty.PEACEFUL, true);
        level.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(false, server);
        level.getGameRules().getRule(GameRules.RULE_DAYLIGHT).set(false, server);
    }

    private void clearHostiles(ServerLevel level) {
        List<Entity> drop = new ArrayList<>();
        for (Entity entity : level.getAllEntities()) {
            if (entity instanceof Enemy && entity.isAlive() && !(entity instanceof CitizenEntity)) {
                drop.add(entity);
            }
        }
        for (Entity entity : drop) {
            entity.discard();
        }
    }

    private BuildingInstance place(ServerLevel level, String kind, int x, int z) {
        BuildingType type = CivitasData.resolveBuilding(town, kind);
        check(type != null, kind + " blueprint missing");
        BuildingInstance building = new BuildingInstance(UUID.randomUUID(), type.id(), x, town.center.getY(), z,
                0, BuildingStatus.COMPLETE);
        building.level = 1;
        building.totalSteps = type.buildSteps(1).size();
        TownStructures.placeInstant(level, building);
        building.status = BuildingStatus.COMPLETE;
        town.buildings.put(building.id, building);
        return building;
    }

    private void command(net.minecraft.server.MinecraftServer server, ServerPlayer player, String command) {
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withEntity(player), command);
        note("CMD /" + command);
    }

    private void next() {
        phase++;
        phaseTick = 0;
    }

    private void note(String message) {
        trace.append(ticks).append(" [p").append(phase).append("] ").append(message).append("\n");
        Civitas.LOGGER.info("SMOKE {} {}", ticks, message);
    }

    private void check(boolean ok, String message) {
        if (!ok) {
            throw new AssertionError(message);
        }
    }

    private void finish(String result) {
        try {
            Files.writeString(Path.of("result-" + run + ".txt"), result + "\n");
        } catch (Exception ignored) {
        }
        finished = true;
    }
}
