package com.civitas;

import com.civitas.data.BuildingType;
import com.civitas.data.CivitasData;
import com.civitas.entity.CitizenEntity;
import com.civitas.town.BuildingInstance;
import com.civitas.town.BuildingStatus;
import com.civitas.town.CitizenHappiness;
import com.civitas.town.CitizenRecord;
import com.civitas.town.PoliceDuty;
import com.civitas.town.Town;
import com.civitas.town.TownManager;
import com.civitas.town.TownSavedData;
import com.civitas.town.TownStructures;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.monster.Enemy;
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
 * R99 isolated NEW smoke: real citizen happiness differentiates housed/fed/paid
 * officers from hungry unemployed citizens, responds to housing/food/arrears
 * changes, and survives same-world save/reload with the same persisted values.
 */
@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class CitizenHappinessSmoke {
    private final String run = System.getProperty("civitas.smoke");
    private final String resume = System.getProperty("civitas.resume");
    private final String world = "CitizenHappinessAi-" + (resume == null ? run : resume);
    private boolean started;
    private boolean finished;
    private int ticks;
    private int phase;
    private int phaseTick;
    private final StringBuilder trace = new StringBuilder();
    private final List<String> chat = new CopyOnWriteArrayList<>();
    private Town town;
    private BuildingInstance station;
    private BuildingInstance house;
    private BuildingInstance extraHouse;
    private final List<UUID> spawned = new ArrayList<>();
    private UUID officerId;
    private UUID needyId;
    private UUID arrearsId;
    private int officerHappy;
    private int needyHappy;
    private int arrearsHappy;
    private int townAverage;
    private String savedState = "";
    private boolean restartCommandsSent;

    public CitizenHappinessSmoke() {
        if (run == null || !UUID.fromString(run).toString().equals(run)
                || !"citizen-happiness".equals(System.getProperty("civitas.smokeScenario", ""))) {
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
            pinNeeds(level);
            phaseTick++;
            switch (phase) {
                case 0 -> {
                    if (ticks < 20) return;
                    if (town == null) {
                        TownManager.foundTown(player, player.blockPosition(), "CitizenHappinessSmoke");
                        town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
                    }
                    check(town != null, "town missing");
                    prepareWorld(server, level);
                    spawn(level, "警员候选1", 4);
                    note("setup town=" + town.id + " citizens=" + town.citizenCount());
                    next();
                }
                case 1 -> {
                    if (phaseTick < 40) return;
                    station = place(level, "police_station", 1, 0, town.center.getX() + 30, town.center.getZ());
                    house = place(level, "house_family", 1, 0, town.center.getX() - 28, town.center.getZ());
                    check(PoliceDuty.isEnabled(level, station), "station not enabled");
                    check(house.isOperational() && house.type() != null
                            && house.type().effectiveHousing(house.level) >= 4, "family house missing beds");
                    next();
                }
                case 2 -> {
                    if (phaseTick < 400) return;
                    check(policeCount() == 1, "expected 1 officer, got " + policeCount());
                    CitizenRecord officer = officers().getFirst();
                    officerId = officer.entityId;
                    check(PoliceDuty.onDuty(officer), "officer not on duty");
                    spawn(level, "饥饿待业", 10);
                    needyId = spawned.getLast();
                    next();
                }
                case 3 -> {
                    if (phaseTick < 40) return;
                    CitizenRecord needy = town.citizens.get(needyId);
                    check(needy != null, "needy missing");
                    check(needy.jobId == null || needy.jobId.isBlank(),
                            "needy was hired, job=" + needy.jobId);
                    houseOfficerAndStarveNeedy(level);
                    pickArrearsCitizen();
                    next();
                }
                case 4 -> {
                    if (phaseTick < 40) return;
                    houseOfficerAndStarveNeedy(level);
                    CitizenHappiness.refreshTown(level, town);
                    CitizenRecord officer = town.citizens.get(officerId);
                    CitizenRecord needy = town.citizens.get(needyId);
                    CitizenRecord arrears = town.citizens.get(arrearsId);
                    check(CitizenHappiness.housed(town, officer), "officer not housed");
                    check(!CitizenHappiness.housed(town, needy), "needy unexpectedly housed");
                    check(officer.hunger >= 70, "officer hunger " + officer.hunger);
                    check(needy.hunger < 30, "needy hunger " + needy.hunger);
                    check(officer.wageArrears == 0, "officer arrears " + officer.wageArrears);
                    check(arrears.wageArrears > 0, "arrears citizen has no debt");
                    check(CitizenHappiness.policeSafetyActive(level, town), "police safety inactive");
                    officerHappy = officer.satisfaction;
                    needyHappy = needy.satisfaction;
                    arrearsHappy = arrears.satisfaction;
                    check(officerHappy >= 90, "officer happiness " + officerHappy + " < 90");
                    check(needyHappy <= 50, "needy happiness " + needyHappy + " > 50");
                    check(arrearsHappy < officerHappy, "arrears happiness " + arrearsHappy
                            + " not below officer " + officerHappy);
                    check(needyHappy < officerHappy, "needy not lower than officer");
                    note("DIFF officer=" + officerHappy + " needy=" + needyHappy
                            + " arrears=" + arrearsHappy);
                    extraHouse = place(level, "house", 1, 0, town.center.getX(), town.center.getZ() + 28);
                    feedAndHouseNeedy(level);
                    town.creditTreasury(Math.max(1, arrears.wageArrears));
                    next();
                }
                case 5 -> {
                    if (phaseTick < 80) return;
                    feedAndHouseNeedy(level);
                    CitizenHappiness.refreshTown(level, town);
                    CitizenRecord needy = town.citizens.get(needyId);
                    CitizenRecord arrears = town.citizens.get(arrearsId);
                    check(arrears.wageArrears == 0, "arrears not cleared " + arrears.wageArrears);
                    check(CitizenHappiness.housed(town, needy), "needy still homeless");
                    check(needy.hunger >= 70, "needy still hungry " + needy.hunger);
                    check(needy.satisfaction > needyHappy,
                            "feeding/housing did not raise needy " + needyHappy + " -> " + needy.satisfaction);
                    check(arrears.satisfaction > arrearsHappy,
                            "clearing arrears did not raise " + arrearsHappy + " -> " + arrears.satisfaction);
                    note("DYNAMIC needy=" + needyHappy + "->" + needy.satisfaction
                            + " arrears=" + arrearsHappy + "->" + arrears.satisfaction);
                    chat.clear();
                    command(server, player, "civitas citizens");
                    command(server, player, "civitas citizens 2");
                    command(server, player, "civitas social");
                    next();
                }
                case 6 -> {
                    if (phaseTick < 8) return;
                    CitizenHappiness.refreshTown(level, town);
                    var snap = CitizenHappiness.snapshot(town);
                    townAverage = snap.average;
                    CitizenRecord officer = town.citizens.get(officerId);
                    CitizenRecord needy = town.citizens.get(needyId);
                    CitizenRecord arrears = town.citizens.get(arrearsId);
                    check(chatHas("满意度 " + officer.satisfaction),
                            "citizens chat missing officer happiness, chat=" + chat);
                    check(chatHas("满意度 " + needy.satisfaction),
                            "citizens chat missing needy happiness, chat=" + chat);
                    check(chatHas("城镇平均满意度：" + snap.average),
                            "social chat missing average, chat=" + chat);
                    check(chatHas("幸福档位：" + snap.band),
                            "social chat missing band, chat=" + chat);
                    officerHappy = officer.satisfaction;
                    needyHappy = needy.satisfaction;
                    arrearsHappy = arrears.satisfaction;
                    savedState = town.id + "\n" + station.id + "\n" + house.id + "\n" + extraHouse.id + "\n"
                            + officerId + "\n" + needyId + "\n" + arrearsId + "\n"
                            + officerHappy + "\n" + needyHappy + "\n" + arrearsHappy + "\n"
                            + townAverage + "\n" + snap.citizens + "\n" + snap.band + "\n";
                    Files.writeString(Path.of("citizenhappiness-" + run + ".txt"), savedState);
                    TownSavedData.saveNow(server);
                    note("SAVE " + savedState.replace('\n', '|'));
                    finish("PASS CITIZEN-HAPPINESS STOP tick=" + ticks
                            + " officer=" + officerHappy + " needy=" + needyHappy
                            + " arrears=" + arrearsHappy + " average=" + townAverage
                            + " restart fixture ready " + run + "\n" + trace);
                }
                default -> { }
            }
        } catch (Throwable t) {
            Civitas.LOGGER.error("Citizen happiness smoke failed", t);
            finish("FAIL CITIZEN-HAPPINESS phase=" + phase + " " + t + "\n" + trace);
        }
    }

    private void restart(net.minecraft.server.MinecraftServer server, ServerLevel level, ServerPlayer player)
            throws Exception {
        if (ticks < 5) return;
        List<String> lines = Files.readAllLines(Path.of("citizenhappiness-" + resume + ".txt"));
        Town restored = TownSavedData.get(server).byId(UUID.fromString(lines.get(0).trim()));
        check(restored != null, "town missing after restart");
        town = restored;
        station = restored.buildings.get(UUID.fromString(lines.get(1).trim()));
        house = restored.buildings.get(UUID.fromString(lines.get(2).trim()));
        extraHouse = restored.buildings.get(UUID.fromString(lines.get(3).trim()));
        officerId = UUID.fromString(lines.get(4).trim());
        needyId = UUID.fromString(lines.get(5).trim());
        arrearsId = UUID.fromString(lines.get(6).trim());
        int savedOfficer = Integer.parseInt(lines.get(7).trim());
        int savedNeedy = Integer.parseInt(lines.get(8).trim());
        int savedArrears = Integer.parseInt(lines.get(9).trim());
        int savedAverage = Integer.parseInt(lines.get(10).trim());
        int savedCitizens = Integer.parseInt(lines.get(11).trim());
        String savedBand = lines.get(12).trim();
        prepareWorld(server, level);
        town.lastMigrationTick = level.getGameTime();
        if (ticks < 20) return;
        CitizenHappiness.refreshTown(level, town);
        CitizenRecord officer = town.citizens.get(officerId);
        CitizenRecord needy = town.citizens.get(needyId);
        CitizenRecord arrears = town.citizens.get(arrearsId);
        check(officer != null && needy != null && arrears != null, "citizens missing after restart");
        check(officer.satisfaction == savedOfficer,
                "officer happiness drifted " + savedOfficer + " -> " + officer.satisfaction);
        check(needy.satisfaction == savedNeedy,
                "needy happiness drifted " + savedNeedy + " -> " + needy.satisfaction);
        check(arrears.satisfaction == savedArrears,
                "arrears happiness drifted " + savedArrears + " -> " + arrears.satisfaction);
        var snap = CitizenHappiness.snapshot(town);
        check(snap.average == savedAverage, "town average drifted " + savedAverage + " -> " + snap.average);
        check(snap.citizens == savedCitizens, "citizen count drifted");
        check(savedBand.equals(snap.band), "band drifted " + savedBand + " -> " + snap.band);
        if (!restartCommandsSent) {
            chat.clear();
            command(server, player, "civitas social");
            command(server, player, "civitas citizens");
            command(server, player, "civitas citizens 2");
            restartCommandsSent = true;
            return;
        }
        if (ticks < 28) return;
        check(chatHas("城镇平均满意度：" + savedAverage),
                "reload social missing average, chat=" + chat);
        check(chatHas("满意度 " + savedOfficer),
                "reload citizens missing officer happiness, chat=" + chat);
        finish("PASS CITIZEN-HAPPINESS RESTART tick=" + ticks
                + " officer=" + officer.satisfaction + " needy=" + needy.satisfaction
                + " arrears=" + arrears.satisfaction + " average=" + snap.average + "\n" + trace);
    }

    private void houseOfficerAndStarveNeedy(ServerLevel level) {
        CitizenRecord officer = town.citizens.get(officerId);
        CitizenRecord needy = town.citizens.get(needyId);
        assignHome(level, officer, house.id);
        clearHome(level, needy);
        setHunger(level, officer, 80);
        setHunger(level, needy, 10);
        officer.wageArrears = 0;
        for (CitizenRecord record : town.aliveCitizens()) {
            if (record.entityId.equals(needyId) || record.entityId.equals(officerId)) {
                continue;
            }
            if (record.homeId == null) {
                assignHome(level, record, house.id);
            }
            setHunger(level, record, 80);
        }
    }

    private void feedAndHouseNeedy(ServerLevel level) {
        CitizenRecord officer = town.citizens.get(officerId);
        CitizenRecord needy = town.citizens.get(needyId);
        assignHome(level, officer, house.id);
        assignHome(level, needy, extraHouse.id);
        setHunger(level, officer, 80);
        setHunger(level, needy, 80);
        for (CitizenRecord record : town.aliveCitizens()) {
            setHunger(level, record, Math.max(record.hunger, 80));
        }
    }

    private void pickArrearsCitizen() {
        for (CitizenRecord record : town.aliveCitizens()) {
            if (record.entityId.equals(officerId) || record.entityId.equals(needyId)) {
                continue;
            }
            if (record.jobId != null && !record.jobId.isBlank()) {
                arrearsId = record.entityId;
                record.wageArrears = 20;
                return;
            }
        }
        throw new AssertionError("no employed citizen for arrears");
    }

    private void pinNeeds(ServerLevel level) {
        if (town == null) {
            return;
        }
        town.lastMigrationTick = level.getGameTime();
        if (phase < 5) {
            town.treasuryYuan = 0;
        }
        if (officerId != null && needyId != null && phase < 5) {
            houseOfficerAndStarveNeedy(level);
            if (arrearsId != null) {
                CitizenRecord arrears = town.citizens.get(arrearsId);
                if (arrears != null && phase < 5) {
                    arrears.wageArrears = Math.max(arrears.wageArrears, 20);
                }
            }
        } else if (officerId != null && needyId != null && extraHouse != null && phase >= 5) {
            feedAndHouseNeedy(level);
        }
    }

    private void assignHome(ServerLevel level, CitizenRecord record, UUID homeId) {
        if (record == null || homeId == null) {
            return;
        }
        record.homeId = homeId;
        record.tenure = "OWN";
        CitizenEntity entity = TownManager.getCitizenPublic(level, record.entityId);
        if (entity != null) {
            entity.setHomeId(homeId);
        }
    }

    private void clearHome(ServerLevel level, CitizenRecord record) {
        if (record == null) {
            return;
        }
        record.homeId = null;
        record.tenure = "";
        CitizenEntity entity = TownManager.getCitizenPublic(level, record.entityId);
        if (entity != null) {
            entity.setHomeId(null);
        }
    }

    private void setHunger(ServerLevel level, CitizenRecord record, int hunger) {
        record.hunger = hunger;
        CitizenEntity entity = TownManager.getCitizenPublic(level, record.entityId);
        if (entity != null) {
            entity.setHunger(hunger);
        }
    }

    private void prepareWorld(net.minecraft.server.MinecraftServer server, ServerLevel level) {
        server.setDifficulty(Difficulty.PEACEFUL, true);
        level.setDayTime(1000L);
        level.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(false, server);
        level.getGameRules().getRule(GameRules.RULE_DAYLIGHT).set(false, server);
        if (town != null) {
            town.lastMigrationTick = level.getGameTime();
        }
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

    private List<CitizenRecord> officers() {
        List<CitizenRecord> list = new ArrayList<>();
        for (CitizenRecord record : town.aliveCitizens()) {
            if (PoliceDuty.isPolice(record)) {
                list.add(record);
            }
        }
        return list;
    }

    private int policeCount() {
        return officers().size();
    }

    private BuildingInstance place(ServerLevel level, String kind, int lv, int facing, int x, int z) {
        BuildingType type = CivitasData.resolveBuilding(town, kind);
        check(type != null, kind + " blueprint missing");
        BuildingInstance building = new BuildingInstance(UUID.randomUUID(), type.id(), x, town.center.getY(), z,
                facing, BuildingStatus.COMPLETE);
        building.level = lv;
        building.totalSteps = type.buildSteps(lv).size();
        TownStructures.placeInstant(level, building);
        building.status = BuildingStatus.COMPLETE;
        town.buildings.put(building.id, building);
        return building;
    }

    private void spawn(ServerLevel level, String name, int dz) {
        CitizenEntity citizen = CitizenEntity.create(level, town.id, name, spawned.size() + 8, "", null);
        check(citizen != null, "citizen create");
        citizen.moveTo(town.center.getX() + 6.5, town.center.getY(), town.center.getZ() + dz + 0.5, 0, 0);
        CitizenRecord record = new CitizenRecord(citizen.getUUID(), name, spawned.size() + 8);
        record.jobId = "";
        town.citizens.put(record.entityId, record);
        check(level.addFreshEntity(citizen), "spawn");
        spawned.add(citizen.getUUID());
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
