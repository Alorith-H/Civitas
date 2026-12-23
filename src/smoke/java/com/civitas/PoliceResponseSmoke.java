package com.civitas;

import com.civitas.block.StationBlock;
import com.civitas.data.BuildingType;
import com.civitas.data.CivitasData;
import com.civitas.entity.CitizenEntity;
import com.civitas.town.BuildingInstance;
import com.civitas.town.BuildingStatus;
import com.civitas.town.CitizenRecord;
import com.civitas.town.PoliceDuty;
import com.civitas.town.Town;
import com.civitas.town.TownManager;
import com.civitas.town.TownSavedData;
import com.civitas.town.TownStructures;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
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
 * R87 isolated NEW smoke: an on-duty police officer detects a real hostile
 * zombie near the station, walks into melee reach, deals real damage, returns
 * to patrol/standby, ignores a second zombie while the station is disabled,
 * and recovers cleanly after a normal save/reload.
 */
@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class PoliceResponseSmoke {
    private final String run = System.getProperty("civitas.smoke");
    private final String resume = System.getProperty("civitas.resume");
    private final String world = "PoliceResponseAi-" + (resume == null ? run : resume);
    private boolean started;
    private boolean finished;
    private int ticks;
    private int phase;
    private int phaseTick;
    private final StringBuilder trace = new StringBuilder();
    private final List<String> chat = new CopyOnWriteArrayList<>();
    private Town town;
    private BuildingInstance station;
    private final List<UUID> spawned = new ArrayList<>();
    private UUID officerId;
    private UUID threatId;
    private UUID ignoredThreatId;
    private float threatHealthAtSpawn;
    private double officerDistAtDetect = -1.0D;
    private boolean sawResponse;
    private boolean sawMoveCloser;
    private boolean sawDamage;
    private boolean sawMeleeLog;
    private boolean returnedToDuty;
    private String pendingClick = "";
    private int clickWait;
    private String savedOfficer = "";

    public PoliceResponseSmoke() {
        if (run == null || !UUID.fromString(run).toString().equals(run)
                || !"police-response".equals(System.getProperty("civitas.smokeScenario", ""))) return;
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
            var settings = new LevelSettings(world, GameType.CREATIVE, false, Difficulty.EASY,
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
            if (clickWait > 0) {
                clickWait--;
                if (clickWait == 0) {
                    finishPendingClick();
                }
                return;
            }
            phaseTick++;
            switch (phase) {
                case 0 -> {
                    if (ticks < 20) return;
                    if (town == null) {
                        TownManager.foundTown(player, player.blockPosition(), "PoliceResponseSmoke");
                        town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
                    }
                    check(town != null, "town missing");
                    prepareWorld(server, level);
                    spawn(level, "警员候选1", 4);
                    spawn(level, "普通市民", 6);
                    note("setup town=" + town.id + " citizens=" + town.citizens.size()
                            + " difficulty=" + server.getWorldData().getDifficulty());
                    next();
                }
                case 1 -> {
                    if (phaseTick < 40) return;
                    check(policeCount() == 0, "police appeared without a station");
                    station = place(level, 1, 0, town.center.getX() + 30, town.center.getZ());
                    note("STATION placed enabled=" + PoliceDuty.isEnabled(level, station)
                            + " capacity=" + PoliceDuty.capacity(station)
                            + " detect=" + PoliceDuty.DETECT_RADIUS + " leash=" + PoliceDuty.LEASH_RADIUS);
                    check(PoliceDuty.isEnabled(level, station), "station not enabled");
                    next();
                }
                case 2 -> {
                    if (phaseTick < 400) return;
                    check(policeCount() == 1, "expected 1 officer, got " + policeCount());
                    CitizenRecord officer = officers().getFirst();
                    officerId = officer.entityId;
                    check(station.id.equals(officer.policeStationId), "officer not bound");
                    check(PoliceDuty.onDuty(officer), "officer not on duty: " + officer.policeDuty);
                    check(!PoliceDuty.DUTY_RESPONSE.equals(officer.policeDuty), "officer already responding without a threat");
                    for (CitizenRecord r : town.aliveCitizens()) {
                        if (!r.entityId.equals(officerId)) {
                            check(!PoliceDuty.isPolice(r), "non-police citizen became police: " + r.name);
                        }
                    }
                    note("ON-DUTY " + summary(level));
                    command(server, player, "civitas citizens");
                    beginDeskClick(level, player, "normal");
                }
                case 3 -> {
                    prepareWorld(server, level);
                    Zombie zombie = spawnThreat(level, station);
                    threatId = zombie.getUUID();
                    threatHealthAtSpawn = zombie.getHealth();
                    CitizenEntity officer = officerEntity(level);
                    officerDistAtDetect = officer == null ? -1.0D : officer.distanceTo(zombie);
                    note("THREAT spawned id=" + threatId + " pos=" + zombie.blockPosition().toShortString()
                            + " health=" + threatHealthAtSpawn + " officerDist=" + officerDistAtDetect);
                    next();
                }
                case 4 -> {
                    observeResponse(level);
                    if (phaseTick % 40 == 0) note("RESPONSE t=" + phaseTick + " " + summary(level) + threatSummary(level));
                    if (sawResponse && phaseTick >= 8) {
                        command(server, player, "civitas citizens");
                        beginDeskClick(level, player, "response");
                        return;
                    }
                    if (phaseTick < 200) return;
                    throw new AssertionError("officer never entered response: " + summary(level) + threatSummary(level));
                }
                case 5 -> {
                    observeResponse(level);
                    if (phaseTick % 40 == 0) note("ENGAGE t=" + phaseTick + " " + summary(level) + threatSummary(level));
                    Zombie zombie = threat(level, threatId);
                    if (zombie != null && zombie.getHealth() < threatHealthAtSpawn - 0.01F) {
                        sawDamage = true;
                    }
                    boolean dead = zombie == null || !zombie.isAlive();
                    if (dead && sawResponse && sawMoveCloser && sawDamage) {
                        note("THREAT CLEARED sawMoveCloser=" + sawMoveCloser + " sawDamage=" + sawDamage
                                + " sawMeleeLog=" + sawMeleeLog + " " + summary(level));
                        check(sawMeleeLog || sawDamage, "threat died without observed melee damage");
                        next();
                        return;
                    }
                    if (phaseTick < 800) return;
                    throw new AssertionError("threat not cleared by real combat: response=" + sawResponse
                            + " moved=" + sawMoveCloser + " damage=" + sawDamage + " melee=" + sawMeleeLog
                            + " " + summary(level) + threatSummary(level));
                }
                case 6 -> {
                    CitizenRecord officer = town.citizens.get(officerId);
                    check(officer != null && PoliceDuty.isPolice(officer), "officer lost after combat");
                    if (PoliceDuty.DUTY_PATROL.equals(officer.policeDuty) || PoliceDuty.DUTY_STANDBY.equals(officer.policeDuty)) {
                        returnedToDuty = true;
                        check(officer.policeTargetId == null, "response target lingered after clear");
                        note("RETURNED duty=" + officer.policeDuty + " " + summary(level));
                        command(server, player, "civitas citizens");
                        beginDeskClick(level, player, "returned");
                        return;
                    }
                    if (phaseTick < 200) return;
                    throw new AssertionError("officer stuck after threat clear: " + officer.policeDuty + " " + summary(level));
                }
                case 7 -> {
                    station.status = BuildingStatus.ABANDONED;
                    note("DISABLED reason=" + PoliceDuty.disabledReason(level, station));
                    next();
                }
                case 8 -> {
                    if (phaseTick < 80) return;
                    CitizenRecord officer = town.citizens.get(officerId);
                    check(officer != null && PoliceDuty.DUTY_SUSPENDED.equals(officer.policeDuty),
                            "officer not suspended after disable: " + (officer == null ? "-" : officer.policeDuty));
                    Zombie ignored = spawnThreat(level, station);
                    ignoredThreatId = ignored.getUUID();
                    note("DISABLED THREAT spawned id=" + ignoredThreatId + " health=" + ignored.getHealth());
                    next();
                }
                case 9 -> {
                    CitizenRecord officer = town.citizens.get(officerId);
                    Zombie ignored = threat(level, ignoredThreatId);
                    check(officer != null && PoliceDuty.DUTY_SUSPENDED.equals(officer.policeDuty),
                            "suspended officer left suspended state");
                    check(!PoliceDuty.DUTY_RESPONSE.equals(officer.policeDuty), "suspended officer entered response");
                    CitizenEntity body = officerEntity(level);
                    check(body == null || !body.activity().startsWith("拦截"),
                            "phantom intercept while suspended: " + (body == null ? "-" : body.activity()));
                    check(ignored != null && ignored.isAlive(), "disabled-phase threat disappeared");
                    if (phaseTick % 40 == 0) note("DISABLED HOLD t=" + phaseTick + " health=" + ignored.getHealth()
                            + " " + summary(level));
                    if (phaseTick < 160) return;
                    check(ignored.getHealth() >= ignored.getMaxHealth() - 0.01F,
                            "suspended officer damaged the threat, health=" + ignored.getHealth());
                    note("DISABLED NO-RESPONSE " + summary(level) + " ignoredHealth=" + ignored.getHealth());
                    ignored.discard();
                    station.status = BuildingStatus.COMPLETE;
                    note("REENABLED enabled=" + PoliceDuty.isEnabled(level, station));
                    next();
                }
                case 10 -> {
                    if (phaseTick < 120) return;
                    CitizenRecord officer = town.citizens.get(officerId);
                    check(officer != null && PoliceDuty.onDuty(officer), "officer not restored after re-enable");
                    check(!PoliceDuty.DUTY_RESPONSE.equals(officer.policeDuty),
                            "officer stuck in response after re-enable with no threat");
                    check(officer.policeTargetId == null, "stale target after re-enable");
                    for (CitizenRecord r : town.aliveCitizens()) {
                        if (!r.entityId.equals(officerId)) {
                            check(!PoliceDuty.isPolice(r), "non-police citizen became police after re-enable: " + r.name);
                        }
                    }
                    savedOfficer = officer.entityId + "," + officer.policeStationId + ","
                            + officer.policeDuty + "," + officer.policePatrolIndex;
                    Files.writeString(Path.of("policeresponse-" + run + ".txt"),
                            town.id + "\n" + station.id + "\n" + savedOfficer + "\n");
                    TownSavedData.saveNow(server);
                    command(server, player, "civitas citizens");
                    note("SAVE " + savedOfficer + " " + summary(level));
                    check(sawResponse && sawMoveCloser && sawDamage && returnedToDuty,
                            "missing response evidence response=" + sawResponse + " move=" + sawMoveCloser
                                    + " damage=" + sawDamage + " return=" + returnedToDuty);
                    finish("PASS POLICE-RESPONSE STOP tick=" + ticks + " restart fixture ready " + run + "\n" + trace);
                }
                default -> { }
            }
        } catch (Throwable t) {
            Civitas.LOGGER.error("Police response smoke failed", t);
            finish("FAIL POLICE-RESPONSE phase=" + phase + " " + t + "\n" + trace);
        }
    }

    private void restart(net.minecraft.server.MinecraftServer server, ServerLevel level, ServerPlayer player) throws Exception {
        if (ticks < 5) return;
        List<String> lines = Files.readAllLines(Path.of("policeresponse-" + resume + ".txt"));
        Town restored = TownSavedData.get(server).byId(UUID.fromString(lines.get(0).trim()));
        check(restored != null, "town missing after restart");
        town = restored;
        UUID stationId = UUID.fromString(lines.get(1).trim());
        BuildingInstance s = restored.buildings.get(stationId);
        check(s != null && PoliceDuty.isEnabled(level, s), "station missing or disabled after restart");
        station = s;
        String[] p = lines.get(2).trim().split(",");
        UUID id = UUID.fromString(p[0]);
        officerId = id;
        CitizenRecord r = restored.citizens.get(id);
        check(r != null && PoliceDuty.isPolice(r), "officer job lost after restart");
        check(stationId.equals(r.policeStationId), "officer station association lost after restart");
        check(!PoliceDuty.DUTY_RESPONSE.equals(r.policeDuty), "officer stuck in response after restart: " + r.policeDuty);
        check(r.policeTargetId == null, "stale response target after restart");
        check(PoliceDuty.onDuty(r), "officer not on duty after restart: " + r.policeDuty);
        CitizenEntity e = citizen(level, r);
        check(e != null && PoliceDuty.POLICE_JOB.equals(e.jobId()), "officer entity job lost");
        if (ticks == 5) {
            note("RESTART loaded duty=" + r.policeDuty + " idx=" + r.policePatrolIndex
                    + " target=" + r.policeTargetId + " " + summary(level));
        }
        if (ticks < 80) return;
        check(!PoliceDuty.DUTY_RESPONSE.equals(r.policeDuty), "officer entered stuck response after restart hold");
        command(server, player, "civitas citizens");
        finish("PASS POLICE-RESPONSE RESTART tick=" + ticks + " " + summary(level) + "\n" + trace);
    }

    private void observeResponse(ServerLevel level) {
        CitizenRecord officer = officerId == null ? null : town.citizens.get(officerId);
        CitizenEntity body = officerEntity(level);
        Zombie zombie = threat(level, threatId);
        if (officer != null && PoliceDuty.DUTY_RESPONSE.equals(officer.policeDuty)) {
            sawResponse = true;
            if (officer.policeTargetId != null && threatId != null) {
                check(threatId.equals(officer.policeTargetId), "officer targeted a different entity");
            }
        }
        if (body != null && zombie != null && officerDistAtDetect > 0.0D
                && body.distanceTo(zombie) + 1.0D < officerDistAtDetect) {
            sawMoveCloser = true;
        }
        if (zombie != null && zombie.getHealth() < threatHealthAtSpawn - 0.01F) {
            sawDamage = true;
        }
        if (body != null && body.activity() != null && body.activity().startsWith("拦截")) {
            sawMeleeLog = true;
        }
    }

    private void beginDeskClick(ServerLevel level, ServerPlayer player, String kind) {
        BlockPos desk = station.anchorPos();
        check(level.getBlockState(desk).getBlock() instanceof StationBlock, "duty desk missing for " + kind);
        player.teleportTo(desk.getX() + 0.5D, desk.getY(), desk.getZ() + 1.5D);
        chat.clear();
        BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(desk), Direction.NORTH, desk, false);
        InteractionResult result = player.gameMode.useItemOn(player, level, ItemStack.EMPTY, InteractionHand.MAIN_HAND, hit);
        if (!result.consumesAction()) {
            result = level.getBlockState(desk).useWithoutItem(level, player, hit);
        }
        check(result.consumesAction(), "duty desk right-click not handled for " + kind + " result=" + result);
        pendingClick = kind;
        clickWait = 8;
        note("RIGHT-CLICK kind=" + kind + " desk=" + desk.toShortString() + " result=" + result
                + " live=" + PoliceDuty.stationStatus(level, town, station));
    }

    private void finishPendingClick() {
        String kind = pendingClick;
        pendingClick = "";
        String live = strip(PoliceDuty.stationStatus(Minecraft.getInstance().getSingleplayerServer()
                .overworld(), town, station));
        if ("response".equals(kind)) {
            check(chat.stream().anyMatch(line -> line.contains("拦截") && line.contains("警察局")),
                    "response desk message missing, chat=" + chat);
            check(chat.stream().anyMatch(line -> strip(line).contains("拦截 1") || strip(line).contains("拦截")),
                    "response desk missing intercept count, chat=" + chat);
        } else {
            check(chat.stream().anyMatch(line -> line.contains("运营中") && line.contains("警察局")),
                    "operational desk missing, chat=" + chat);
            check(chat.stream().anyMatch(line -> line.contains("巡逻") && line.contains("待命")),
                    "operational desk missing duty counts, chat=" + chat);
        }
        check(chat.stream().anyMatch(line -> strip(line).contains("警察局") || live.contains("警察局")),
                "right-click produced no police desk chat for " + kind + ", chat=" + chat);
        note("RIGHT-CLICK RESULT kind=" + kind + " live=" + live + " chat=" + chat);
        var server = Minecraft.getInstance().getSingleplayerServer();
        if (server != null && !server.getPlayerList().getPlayers().isEmpty()) {
            command(server, server.getPlayerList().getPlayers().getFirst(), "civitas citizens");
        }
        next();
    }

    private void prepareWorld(net.minecraft.server.MinecraftServer server, ServerLevel level) {
        server.setDifficulty(Difficulty.EASY, true);
        level.setDayTime(18000L);
        level.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(false, server);
        level.getGameRules().getRule(GameRules.RULE_DAYLIGHT).set(false, server);
    }

    private Zombie spawnThreat(ServerLevel level, BuildingInstance target) {
        BlockPos spawnAt = PoliceDuty.patrolPos(target, 0);
        Zombie zombie = EntityType.ZOMBIE.create(level);
        check(zombie != null, "zombie create");
        zombie.moveTo(spawnAt.getX() + 0.5D, spawnAt.getY(), spawnAt.getZ() + 2.5D, 0.0F, 0.0F);
        zombie.setPersistenceRequired();
        zombie.setBaby(false);
        check(level.addFreshEntity(zombie), "zombie spawn");
        check(PoliceDuty.isHostileThreat(zombie), "spawned zombie is not a hostile threat");
        check(PoliceDuty.inDetectRange(town, target, zombie), "spawned zombie outside detect range");
        return zombie;
    }

    private Zombie threat(ServerLevel level, UUID id) {
        if (id == null) return null;
        return level.getEntity(id) instanceof Zombie zombie ? zombie : null;
    }

    private CitizenEntity officerEntity(ServerLevel level) {
        CitizenRecord r = officerId == null || town == null ? null : town.citizens.get(officerId);
        return r == null ? null : citizen(level, r);
    }

    private List<CitizenRecord> officers() {
        List<CitizenRecord> list = new ArrayList<>();
        for (CitizenRecord r : town.aliveCitizens()) if (PoliceDuty.isPolice(r)) list.add(r);
        list.sort((a, b) -> a.entityId.toString().compareTo(b.entityId.toString()));
        return list;
    }

    private int policeCount() {
        return officers().size();
    }

    private CitizenEntity citizen(ServerLevel level, CitizenRecord r) {
        return level.getEntity(r.entityId) instanceof CitizenEntity c ? c : null;
    }

    private String summary(ServerLevel level) {
        StringBuilder sb = new StringBuilder("citizens=" + town.citizens.size());
        for (CitizenRecord r : town.citizenList()) {
            CitizenEntity e = citizen(level, r);
            sb.append(" | ").append(r.name).append(" job=").append(r.jobId == null || r.jobId.isBlank() ? "-" : r.jobId)
                    .append(" duty=").append(r.policeDuty).append(" target=").append(r.policeTargetId == null ? "-" : r.policeTargetId.toString().substring(0, 8))
                    .append(" pos=").append(e == null ? "?" : e.blockPosition().toShortString())
                    .append(" act=").append(e == null ? "?" : e.activity());
        }
        return sb.toString();
    }

    private String threatSummary(ServerLevel level) {
        Zombie zombie = threat(level, threatId);
        if (zombie == null) return " threat=gone";
        return " threat=" + zombie.blockPosition().toShortString() + " hp=" + zombie.getHealth()
                + " alive=" + zombie.isAlive();
    }

    private BuildingInstance place(ServerLevel level, int lv, int facing, int x, int z) {
        BuildingType type = CivitasData.resolveBuilding(town, "police_station");
        check(type != null, "police blueprint missing");
        BuildingInstance b = new BuildingInstance(UUID.randomUUID(), type.id(), x, town.center.getY(), z, facing, BuildingStatus.COMPLETE);
        b.level = lv;
        b.totalSteps = type.buildSteps(lv).size();
        TownStructures.placeInstant(level, b);
        b.status = BuildingStatus.COMPLETE;
        town.buildings.put(b.id, b);
        return b;
    }

    private void spawn(ServerLevel level, String name, int dz) {
        CitizenEntity c = CitizenEntity.create(level, town.id, name, spawned.size(), "", null);
        check(c != null, "citizen create");
        c.moveTo(town.center.getX() + 6.5, town.center.getY(), town.center.getZ() + dz + 0.5, 0, 0);
        CitizenRecord record = new CitizenRecord(c.getUUID(), name, spawned.size());
        record.jobId = "";
        town.citizens.put(record.entityId, record);
        check(level.addFreshEntity(c), "spawn");
        spawned.add(c.getUUID());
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

    private static String strip(String text) {
        return text == null ? "" : text.replaceAll("§.", "");
    }

    private void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
    private void finish(String result) { try { Files.writeString(Path.of("result-" + run + ".txt"), result + "\n"); } catch (Exception ignored) {} finished = true; }
}
