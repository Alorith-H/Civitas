package com.civitas;

import com.civitas.data.BuildingType;
import com.civitas.data.CivitasData;
import com.civitas.entity.CitizenEntity;
import com.civitas.town.BuildingInstance;
import com.civitas.town.BuildingStatus;
import com.civitas.town.CitizenGathering;
import com.civitas.town.CitizenHappiness;
import com.civitas.town.CitizenRecord;
import com.civitas.town.Member;
import com.civitas.town.Town;
import com.civitas.town.TownChronicle;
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
 * R106 isolated NEW smoke: live curfew night/day gathering, budget decrees
 * delegated to R94 storage, live permission rejection, and curfew-night reload.
 */
@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class TownCurfewSmoke {
    private final String run = System.getProperty("civitas.smoke");
    private final String resume = System.getProperty("civitas.resume");
    private final String world = "TownCurfewAi-" + (resume == null ? run : resume);
    private boolean started;
    private boolean finished;
    private int ticks;
    private int phase;
    private int phaseTick;
    private final StringBuilder trace = new StringBuilder();
    private final List<String> chat = new CopyOnWriteArrayList<>();
    private Town town;
    private BuildingInstance house;
    private BuildingInstance market;
    private BuildingInstance warehouse;
    private UUID leftId;
    private UUID rightId;
    private boolean restartCommandsSent;
    private UUID permissionMayor;
    private Member permissionMember;
    private boolean permissionGathering;
    private boolean permissionCurfew;
    private int permissionTax;
    private int permissionBudget;
    private int permissionChronicle;

    public TownCurfewSmoke() {
        if (run == null || !UUID.fromString(run).toString().equals(run)
                || !"town-curfew".equals(System.getProperty("civitas.smokeScenario", ""))) {
            return;
        }
        NeoForge.EVENT_BUS.addListener(this::client);
        NeoForge.EVENT_BUS.addListener(this::clientChat);
        NeoForge.EVENT_BUS.addListener(this::server);
    }

    private void clientChat(ClientChatReceivedEvent event) {
        chat.add(strip(event.getMessage().getString()));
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
            Town found = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
            if (found != null) {
                town = found;
            }
            if (resume != null) {
                restart(server, level, player);
                return;
            }
            prepareWorld(server, level, false);
            clearHostiles(level);
            pinRoles(level);
            phaseTick++;
            switch (phase) {
                case 0 -> {
                    if (ticks < 20) return;
                    if (town == null) {
                        TownManager.foundTown(player, player.blockPosition(), "TownCurfewSmoke");
                        town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
                    }
                    check(town != null, "town missing");
                    town.immigrationEnabled = false;
                    check(!town.curfewEnabled && town.gatheringEnabled, "decree defaults");
                    next();
                }
                case 1 -> {
                    if (phaseTick < 20) return;
                    house = place(level, "house_family", town.center.getX() - 20, town.center.getZ());
                    market = place(level, "market", town.center.getX() + 12, town.center.getZ());
                    warehouse = place(level, "house", town.center.getX() - 20, town.center.getZ() + 16);
                    TownStorage.ensureContainers(level, town, market);
                    check(TownStorage.insert(TownStorage.marketContainers(level, town),
                            new ItemStack(Items.BREAD, 32)) == 0, "bread insert");
                    spawnExtra(level, "宵禁甲", 4);
                    spawnExtra(level, "宵禁乙", 6);
                    pickCitizens();
                    pinRoles(level);
                    next();
                }
                case 2 -> {
                    pinRoles(level);
                    int gathered = CitizenGathering.gatheredCount(level, town, market);
                    if (gathered < 2 && phaseTick < 700) return;
                    check(gathered >= 2, "default gathering " + gathered);
                    next();
                }
                case 3 -> {
                    chat.clear();
                    command(server, player, "civitas decree");
                    next();
                }
                case 4 -> {
                    if (phaseTick < 8) return;
                    check(chatHas("采购预算 不限"), "procurement budget listing missing, chat=" + chat);
                    check(chatHas("救济预算 不限"), "relief budget listing missing, chat=" + chat);
                    command(server, player, "civitas decree procurement_budget 40");
                    check(town.procurementBudget == 40, "decree procurement budget " + town.procurementBudget);
                    command(server, player, "civitas finance budget relief 25");
                    check(town.reliefBudget == 25, "finance relief budget " + town.reliefBudget);
                    command(server, player, "civitas decree relief_budget off");
                    check(town.reliefBudget == -1, "decree relief budget off " + town.reliefBudget);
                    command(server, player, "civitas decree procurement_budget -3");
                    check(town.procurementBudget == 40, "invalid budget mutated");
                    next();
                }
                case 5 -> {
                    command(server, player, "civitas decree curfew on");
                    check(town.curfewEnabled, "curfew not enabled");
                    level.setDayTime(14000L);
                    next();
                }
                case 6 -> {
                    pinRoles(level);
                    if (phaseTick < 40) return;
                    assertNightCurfew(level, "curfew night");
                    next();
                }
                case 7 -> {
                    level.setDayTime(1000L);
                    next();
                }
                case 8 -> {
                    pinRoles(level);
                    int gathered = CitizenGathering.gatheredCount(level, town, market);
                    if (gathered < 2 && phaseTick < 700) return;
                    check(gathered >= 2, "daytime gathering after curfew " + gathered);
                    next();
                }
                case 9 -> {
                    command(server, player, "civitas decree curfew off");
                    check(!town.curfewEnabled, "curfew not disabled");
                    level.setDayTime(14000L);
                    next();
                }
                case 10 -> {
                    pinRoles(level);
                    int gathered = CitizenGathering.gatheredCount(level, town, market);
                    if (gathered < 2 && phaseTick < 700) return;
                    check(gathered >= 2, "night gathering with curfew off " + gathered);
                    next();
                }
                case 11 -> {
                    command(server, player, "civitas decree curfew on");
                    check(town.curfewEnabled, "curfew not re-enabled");
                    level.setDayTime(14000L);
                    next();
                }
                case 12 -> {
                    pinRoles(level);
                    if (phaseTick < 40) return;
                    assertNightCurfew(level, "curfew night before permission");
                    next();
                }
                case 13 -> {
                    permissionSnapshot(player);
                    town.founder = UUID.fromString("00000000-0000-4000-8000-00000000f106");
                    chat.clear();
                    command(server, player, "civitas decree gathering off");
                    command(server, player, "civitas decree procurement_budget 10");
                    next();
                }
                case 14 -> {
                    if (phaseTick < 8) return;
                    check(chatHas("只有镇长可以修改法令"), "non-mayor rejection missing, chat=" + chat);
                    assertPermissionUnchanged("non-mayor");
                    town.founder = permissionMayor;
                    check(permissionMayor.equals(town.founder), "mayor founder not restored");
                    permissionMember = town.members.remove(player.getUUID());
                    chat.clear();
                    command(server, player, "civitas decree");
                    next();
                }
                case 15 -> {
                    if (phaseTick < 8) return;
                    check(chatHas("无法查看法令") || chatHas("不是该城镇成员"),
                            "non-member list rejection missing, chat=" + chat);
                    assertPermissionUnchanged("non-member");
                    if (permissionMember != null) {
                        town.members.put(player.getUUID(), permissionMember);
                    }
                    town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
                    check(town != null, "mayor membership not restored");
                    next();
                }
                case 16 -> {
                    pinRoles(level);
                    if (phaseTick < 20) return;
                    assertNightCurfew(level, "curfew night before save");
                    check(countText("法令 宵禁 开启") == 2, "curfew on chronicle " + countText("法令 宵禁 开启"));
                    check(countText("法令 宵禁 关闭") == 1, "curfew off chronicle " + countText("法令 宵禁 关闭"));
                    String saved = town.id + "\n" + leftId + "\n" + rightId + "\n" + market.id + "\n"
                            + town.chronicle.size() + "\n" + town.procurementBudget + "\n"
                            + town.reliefBudget + "\n";
                    Files.writeString(Path.of("towncurfew-" + run + ".txt"), saved);
                    TownSavedData.saveNow(server);
                    finish("PASS TOWN-CURFEW STOP tick=" + ticks
                            + " curfew=on night=1 gathered=0 daytimeGather=1 nightOpenGather=1"
                            + " procurementBudget=" + town.procurementBudget
                            + " chronicle=" + town.chronicle.size()
                            + " restart fixture ready " + run + "\n" + trace);
                }
                default -> { }
            }
        } catch (Throwable t) {
            restorePermission(server.getPlayerList().getPlayers().getFirst());
            Civitas.LOGGER.error("Town curfew smoke failed", t);
            finish("FAIL TOWN-CURFEW phase=" + phase + " " + t + "\n" + trace);
        }
    }

    private void restart(net.minecraft.server.MinecraftServer server, ServerLevel level, ServerPlayer player)
            throws Exception {
        if (ticks < 5) return;
        List<String> lines = Files.readAllLines(Path.of("towncurfew-" + resume + ".txt"));
        Town restored = TownSavedData.get(server).byId(UUID.fromString(lines.get(0).trim()));
        check(restored != null, "town missing after restart");
        town = restored;
        leftId = UUID.fromString(lines.get(1).trim());
        rightId = UUID.fromString(lines.get(2).trim());
        UUID marketId = UUID.fromString(lines.get(3).trim());
        int savedChronicle = Integer.parseInt(lines.get(4).trim());
        int savedProcurement = Integer.parseInt(lines.get(5).trim());
        int savedReliefBudget = Integer.parseInt(lines.get(6).trim());
        market = town.buildings.get(marketId);
        prepareWorld(server, level, true);
        town.immigrationEnabled = false;
        pinRoles(level);
        if (ticks < 20) return;
        check(town.curfewEnabled, "reload curfew drifted");
        check(town.procurementBudget == savedProcurement, "reload procurement budget drifted");
        check(town.reliefBudget == savedReliefBudget, "reload relief budget drifted");
        check(town.chronicle.size() == savedChronicle, "reload chronicle size "
                + savedChronicle + " -> " + town.chronicle.size());
        check(countText("法令 宵禁 开启") == 2, "reload duplicated curfew on chronicle");
        if (ticks < 40) return;
        assertNightCurfew(level, "reload curfew night");
        if (!restartCommandsSent) {
            chat.clear();
            command(server, player, "civitas decree");
            restartCommandsSent = true;
            return;
        }
        if (ticks < 48) return;
        check(chatHas("宵禁 开"), "reload decree listing missing curfew on, chat=" + chat);
        check(chatHas("采购预算 40"), "reload decree listing missing procurement budget, chat=" + chat);
        check(town.chronicle.size() == savedChronicle, "reload commands duplicated chronicle");
        finish("PASS TOWN-CURFEW RESTART tick=" + ticks
                + " curfew=on night=1 gathered=0 chronicle=" + town.chronicle.size() + "\n" + trace);
    }

    private void restorePermission(ServerPlayer player) {
        if (town == null || player == null) {
            return;
        }
        if (permissionMayor != null) {
            town.founder = permissionMayor;
        }
        if (permissionMember != null) {
            town.members.put(player.getUUID(), permissionMember);
        }
    }

    private void permissionSnapshot(ServerPlayer player) {
        permissionMayor = town.founder;
        permissionMember = town.members.get(player.getUUID());
        permissionGathering = town.gatheringEnabled;
        permissionCurfew = town.curfewEnabled;
        permissionTax = town.marketTaxPercent;
        permissionBudget = town.procurementBudget;
        permissionChronicle = town.chronicle.size();
    }

    private void assertPermissionUnchanged(String label) {
        check(town.gatheringEnabled == permissionGathering, label + " mutated gathering");
        check(town.curfewEnabled == permissionCurfew, label + " mutated curfew");
        check(town.marketTaxPercent == permissionTax, label + " mutated tax");
        check(town.procurementBudget == permissionBudget, label + " mutated budget");
        check(town.chronicle.size() == permissionChronicle, label + " wrote chronicle");
    }

    private void assertNightCurfew(ServerLevel level, String label) {
        check(com.civitas.town.TownDecrees.night(level.getDayTime()),
                label + " not night, time=" + (level.getDayTime() % 24000L));
        check(town.citizens.get(leftId).gatherPlaceId == null, label + " left still gathering");
        check(town.citizens.get(rightId).gatherPlaceId == null, label + " right still gathering");
        check(CitizenGathering.gatheredCount(level, town, market) == 0, label + " gathered count");
        String left = town.citizens.get(leftId).activity;
        String right = town.citizens.get(rightId).activity;
        check(left == null || !left.contains("聚会") && !left.contains("集会"),
                label + " left activity " + left);
        check(right == null || !right.contains("聚会") && !right.contains("集会"),
                label + " right activity " + right);
    }

    private int countText(String text) {
        int count = 0;
        for (TownChronicle.Entry entry : town.chronicle) {
            if (text.equals(entry.text)) {
                count++;
            }
        }
        return count;
    }

    private void pickCitizens() {
        leftId = findNamed("宵禁甲");
        rightId = findNamed("宵禁乙");
        check(leftId != null && rightId != null, "spawned citizens missing");
    }

    private UUID findNamed(String name) {
        for (CitizenRecord record : town.citizenList()) {
            if (name.equals(record.name)) {
                return record.entityId;
            }
        }
        return null;
    }

    private void pinRoles(ServerLevel level) {
        if (town == null || leftId == null || market == null) {
            return;
        }
        town.immigrationEnabled = false;
        bindIdle(level, leftId, house);
        bindIdle(level, rightId, warehouse);
        CitizenHappiness.refreshTown(level, town);
    }

    private void bindIdle(ServerLevel level, UUID id, BuildingInstance home) {
        CitizenRecord record = town.citizens.get(id);
        if (record == null) {
            return;
        }
        record.homeId = home == null ? record.homeId : home.id;
        record.tenure = "OWN";
        record.jobId = "";
        record.hunger = 80;
        record.wageArrears = 0;
        if (record.activity == null || CitizenGathering.working(record.activity)
                || CitizenGathering.sleeping(record.activity)) {
            record.activity = "在城镇内闲逛";
        }
        CitizenEntity entity = TownManager.getCitizenPublic(level, id);
        if (entity != null) {
            entity.setHomeId(record.homeId);
            entity.setJobId("");
            entity.setHunger(80);
        }
    }

    private void spawnExtra(ServerLevel level, String name, int dz) {
        CitizenEntity citizen = CitizenEntity.create(level, town.id, name, town.citizenCount() + 8, "", null);
        check(citizen != null, "citizen create");
        citizen.moveTo(town.center.getX() + 4.5, town.center.getY(), town.center.getZ() + dz + 0.5, 0, 0);
        CitizenRecord record = new CitizenRecord(citizen.getUUID(), name, town.citizenCount() + 8);
        record.jobId = "";
        record.hunger = 80;
        town.citizens.put(record.entityId, record);
        check(level.addFreshEntity(citizen), "spawn");
    }

    private void prepareWorld(net.minecraft.server.MinecraftServer server, ServerLevel level, boolean keepNight) {
        server.setDifficulty(Difficulty.PEACEFUL, true);
        level.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(false, server);
        level.getGameRules().getRule(GameRules.RULE_DAYLIGHT).set(false, server);
        if (keepNight) {
            level.setDayTime(14000L);
        } else if (phase < 5 && level.getDayTime() % 24000L >= 13000L) {
            level.setDayTime(1000L);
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
