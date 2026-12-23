package com.civitas;

import com.civitas.city.BuildingInspector;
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
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * R85 isolated NEW smoke for the police career loop. Fixture: a founded town,
 * pre-placed police station buildings and real spawned citizens. Checks that no
 * police appear without a station, with an unfinished station, with a disabled
 * (abandoned) station or with a missing station desk; that an enabled station
 * assigns real citizens, who then stand by and patrol; four levels x four
 * facings; the /civitas citizens overview; and save/reload persistence.
 */
@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class PoliceDutySmoke {
    private final String run = System.getProperty("civitas.smoke");
    private final String resume = System.getProperty("civitas.resume");
    private final String world = "PoliceDutyAi-" + (resume == null ? run : resume);
    private boolean started;
    private boolean finished;
    private int ticks;
    private int phase;
    private int phaseTick;
    private final StringBuilder trace = new StringBuilder();
    private Town town;
    private BuildingInstance station;
    private BuildingInstance station2;
    private final List<UUID> spawned = new ArrayList<>();
    private final Map<UUID, Set<String>> patrolPoints = new HashMap<>();
    private final Set<String> dutiesSeen = new HashSet<>();
    private boolean standbyArrived;
    private String savedOfficer = "";

    public PoliceDutySmoke() {
        if (run == null || !UUID.fromString(run).toString().equals(run)
                || !"police-duty".equals(System.getProperty("civitas.smokeScenario", ""))) return;
        NeoForge.EVENT_BUS.addListener(this::client);
        NeoForge.EVENT_BUS.addListener(this::server);
    }

    private void client(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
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
            phaseTick++;
            switch (phase) {
                case 0 -> {
                    if (ticks < 20) return;
                    if (town == null) { TownManager.foundTown(player, player.blockPosition(), "PoliceDutySmoke"); town = TownSavedData.get(server).findTownOfPlayer(player.getUUID()); }
                    check(town != null, "town missing");
                    for (int i = 0; i < 3; i++) spawn(level, "警员候选" + (i + 1), 4 + i * 2);
                    note("setup town=" + town.id + " citizens=" + town.citizens.size() + " center=" + town.center.toShortString());
                    next();
                }
                case 1 -> { // no police station at all
                    if (phaseTick < 200) return;
                    int police = policeCount();
                    note("NO-STATION police=" + police + " " + summary(level));
                    check(police == 0, "police appeared without a police station");
                    check(town.jobSlots(PoliceDuty.POLICE_JOB) == 0, "police slots without station");
                    command(server, player, "civitas citizens");
                    next();
                }
                case 2 -> { // unfinished station
                    station = place(level, 1, 0, town.center.getX() + 30, town.center.getZ(), BuildingStatus.CONSTRUCTION, false);
                    note("INCOMPLETE placed status=" + station.status + " operational=" + station.isOperational()
                            + " reason=" + PoliceDuty.disabledReason(level, station));
                    next();
                }
                case 3 -> {
                    if (phaseTick < 200) return;
                    int police = policeCount();
                    note("INCOMPLETE police=" + police + " status=" + station.status + " placed=" + station.placedSteps + "/" + station.totalSteps
                            + " anchor=" + anchorId(level, station) + " " + summary(level));
                    check(!station.isOperational() && anchorId(level, station).equals("minecraft:air"), "unfinished fixture became complete");
                    check(police == 0, "police appeared for an unfinished police station");
                    next();
                }
                case 4 -> { // completed but disabled (abandoned)
                    station.status = BuildingStatus.COMPLETE;
                    station.placedSteps = station.totalSteps;
                    TownStructures.placeInstant(level, station);
                    station.status = BuildingStatus.ABANDONED;
                    note("DISABLED status=" + station.status + " anchor=" + anchorId(level, station)
                            + " reason=" + PoliceDuty.disabledReason(level, station));
                    check(PoliceDuty.disabledReason(level, station) != null, "abandoned station enabled");
                    next();
                }
                case 5 -> {
                    if (phaseTick < 200) return;
                    int police = policeCount();
                    note("DISABLED police=" + police + " " + summary(level));
                    check(police == 0, "police appeared for a disabled police station");
                    next();
                }
                case 6 -> { // enabled
                    station.status = BuildingStatus.COMPLETE;
                    note("ENABLED anchor=" + anchorId(level, station) + " complete=" + BuildingInspector.validateComplete(level, station)
                            + " enabled=" + PoliceDuty.isEnabled(level, station) + " capacity=" + PoliceDuty.capacity(station));
                    check(PoliceDuty.isEnabled(level, station), "completed station not enabled");
                    next();
                }
                case 7 -> {
                    observe(level);
                    if (phaseTick % 100 == 0) note("ENABLED t=" + phaseTick + " " + summary(level));
                    if (phaseTick < 900) return;
                    int police = policeCount();
                    check(police == PoliceDuty.capacity(station), "expected " + PoliceDuty.capacity(station) + " police, got " + police);
                    for (CitizenRecord r : officers()) {
                        check(station.id.equals(r.policeStationId), "officer " + r.name + " not bound to station");
                    }
                    check(dutiesSeen.contains(PoliceDuty.DUTY_STANDBY), "standby never observed");
                    check(dutiesSeen.contains(PoliceDuty.DUTY_PATROL), "patrol never observed");
                    check(standbyArrived, "no standby officer reached the station desk spot");
                    int moved = 0;
                    for (Set<String> pts : patrolPoints.values()) moved = Math.max(moved, pts.size());
                    check(moved >= 2, "no officer walked between patrol points, max distinct=" + moved);
                    note("ENABLED RESULT police=" + police + " duties=" + dutiesSeen + " standbyArrived=" + standbyArrived
                            + " maxPatrolPoints=" + moved + " " + summary(level));
                    command(server, player, "civitas citizens");
                    next();
                }
                case 8 -> { // anchor desk removed => disabled
                    level.setBlockAndUpdate(station.anchorPos(), Blocks.AIR.defaultBlockState());
                    note("ANCHOR-REMOVED anchor=" + anchorId(level, station));
                    next();
                }
                case 9 -> {
                    if (phaseTick < 100) return;
                    for (CitizenRecord r : officers()) {
                        check(PoliceDuty.DUTY_SUSPENDED.equals(r.policeDuty), "officer " + r.name + " still on duty without desk: " + r.policeDuty);
                        CitizenEntity e = citizen(level, r);
                        check(e == null || !e.activity().startsWith("巡逻") && !e.activity().startsWith("警察局待命"),
                                "officer still active without desk: " + (e == null ? "-" : e.activity()));
                    }
                    note("ANCHOR-REMOVED RESULT " + summary(level));
                    command(server, player, "civitas citizens");
                    level.setBlockAndUpdate(station.anchorPos(), station.type().stateAt(station.level,
                            station.type().anchorX(), station.type().anchorY(), station.type().anchorZ()));
                    note("ANCHOR-RESTORED anchor=" + anchorId(level, station));
                    next();
                }
                case 10 -> {
                    if (phaseTick < 200) return;
                    for (CitizenRecord r : officers()) {
                        check(PoliceDuty.onDuty(r) && station.id.equals(r.policeStationId), "officer did not resume duty: " + r.policeDuty);
                    }
                    note("ANCHOR-RESTORED RESULT " + summary(level));
                    // disabled again through status
                    station.status = BuildingStatus.ABANDONED;
                    next();
                }
                case 11 -> {
                    if (phaseTick < 100) return;
                    for (CitizenRecord r : officers()) {
                        check(PoliceDuty.DUTY_SUSPENDED.equals(r.policeDuty), "officer on duty while station abandoned");
                    }
                    note("DISABLED-AGAIN RESULT " + summary(level));
                    station.status = BuildingStatus.COMPLETE;
                    next();
                }
                case 12 -> {
                    if (phaseTick < 300) return;
                    for (CitizenRecord r : officers()) {
                        check(PoliceDuty.onDuty(r), "officer did not return to duty after re-enable");
                    }
                    auditRotations(level);
                    note("RE-ENABLED RESULT " + summary(level));
                    next();
                }
                case 13 -> {
                    if (phaseTick < 100) return;
                    // Save while officers are on duty.
                    StringBuilder sb = new StringBuilder();
                    for (CitizenRecord r : officers()) {
                        sb.append(r.entityId).append(',').append(r.policeStationId).append(',').append(r.policeDuty)
                                .append(',').append(r.policePatrolIndex).append(';');
                    }
                    savedOfficer = sb.toString();
                    Files.writeString(Path.of("policeduty-" + run + ".txt"), town.id + "\n" + station.id + "\n" + savedOfficer + "\n");
                    TownSavedData.saveNow(server);
                    command(server, player, "civitas citizens");
                    note("SAVE " + savedOfficer + " " + summary(level));
                    finish("PASS POLICE-DUTY STOP tick=" + ticks + " restart fixture ready " + run + "\n" + trace);
                }
                default -> { }
            }
        } catch (Throwable t) {
            Civitas.LOGGER.error("Police duty smoke failed", t);
            finish("FAIL POLICE-DUTY phase=" + phase + " " + t + "\n" + trace);
        }
    }

    private void restart(net.minecraft.server.MinecraftServer server, ServerLevel level, ServerPlayer player) throws Exception {
        if (ticks < 20) return;
        List<String> lines = Files.readAllLines(Path.of("policeduty-" + resume + ".txt"));
        Town restored = TownSavedData.get(server).byId(UUID.fromString(lines.get(0).trim()));
        check(restored != null, "town missing after restart");
        town = restored;
        UUID stationId = UUID.fromString(lines.get(1).trim());
        BuildingInstance s = restored.buildings.get(stationId);
        check(s != null && PoliceDuty.isEnabled(level, s), "station missing or disabled after restart");
        if (ticks == 20) {
            note("RESTART loaded " + summary(level));
        }
        if (ticks < 120) return;
        for (String item : lines.get(2).trim().split(";")) {
            if (item.isBlank()) continue;
            String[] p = item.split(",");
            CitizenRecord r = restored.citizens.get(UUID.fromString(p[0]));
            check(r != null && PoliceDuty.isPolice(r), "officer job lost after restart " + p[0]);
            check(stationId.equals(r.policeStationId), "officer station association lost after restart " + r.name);
            check(PoliceDuty.onDuty(r), "officer duty lost after restart " + r.name + " duty=" + r.policeDuty);
            CitizenEntity e = citizen(level, r);
            check(e != null && PoliceDuty.POLICE_JOB.equals(e.jobId()), "officer entity job lost " + r.name);
            note("RESTART officer=" + r.name + " savedDuty=" + p[2] + " nowDuty=" + r.policeDuty
                    + " station=" + r.policeStationId + " activity=" + e.activity());
        }
        check(policeCount() == PoliceDuty.capacity(s), "police count changed after restart");
        command(server, player, "civitas citizens");
        finish("PASS POLICE-DUTY RESTART tick=" + ticks + " " + summary(level) + "\n" + trace);
    }

    private void auditRotations(ServerLevel level) {
        BuildingType type = CivitasData.resolveBuilding(town, "police_station");
        int baseX = town.center.getX() - 80;
        int baseZ = town.center.getZ() - 80;
        for (int lv = 1; lv <= 4; lv++) {
            for (int facing = 0; facing < 4; facing++) {
                BuildingInstance b = new BuildingInstance(UUID.randomUUID(), type.id(),
                        baseX + (lv - 1) * 30, town.center.getY(), baseZ + facing * 30, facing, BuildingStatus.COMPLETE);
                b.level = lv;
                TownStructures.placeInstant(level, b);
                String anchor = anchorId(level, b);
                BlockPos expected = type.rotateAnchor(b.originX, b.originY, b.originZ, facing);
                boolean complete = BuildingInspector.validateComplete(level, b);
                boolean enabled = PoliceDuty.isEnabled(level, b);
                BlockPos standby = PoliceDuty.standbyPos(b);
                boolean standbyFree = level.getBlockState(standby).isAir() || level.getBlockState(standby).getCollisionShape(level, standby).isEmpty();
                int freePatrol = 0;
                StringBuilder patrol = new StringBuilder();
                for (int i = 0; i < PoliceDuty.patrolPointCount(); i++) {
                    BlockPos p = PoliceDuty.patrolPos(b, i);
                    boolean free = level.getBlockState(p).getCollisionShape(level, p).isEmpty();
                    if (free) freePatrol++;
                    patrol.append(p.toShortString()).append(free ? "" : "!").append(' ');
                }
                note("AUDIT level=" + lv + " facing=" + facing + " anchor=" + b.anchorPos().toShortString()
                        + " expected=" + expected.toShortString() + " block=" + anchor + " complete=" + complete
                        + " enabled=" + enabled + " capacity=" + PoliceDuty.capacity(b)
                        + " standby=" + standby.toShortString() + (standbyFree ? "" : "!")
                        + " patrolFree=" + freePatrol + "/" + PoliceDuty.patrolPointCount() + " [" + patrol.toString().trim() + "]");
                check(anchor.equals("civitas:police_station"), "audit anchor block level " + lv + " facing " + facing);
                check(b.anchorPos().equals(expected), "audit anchor position level " + lv + " facing " + facing);
                check(complete, "audit incomplete level " + lv + " facing " + facing);
                check(enabled, "audit not enabled level " + lv + " facing " + facing);
                check(standbyFree, "standby spot blocked level " + lv + " facing " + facing);
                check(freePatrol == PoliceDuty.patrolPointCount(), "patrol point blocked level " + lv + " facing " + facing);
                // Audit buildings are removed again so they never add police posts to the town.
                TownStructures.clearSite(level, b, true);
            }
        }
    }

    private void observe(ServerLevel level) {
        for (CitizenRecord r : officers()) {
            dutiesSeen.add(r.policeDuty == null ? "" : r.policeDuty);
            CitizenEntity e = citizen(level, r);
            if (e == null) continue;
            BuildingInstance s = r.policeStationId == null ? null : town.buildings.get(r.policeStationId);
            if (s == null) continue;
            if (PoliceDuty.DUTY_STANDBY.equals(r.policeDuty)) {
                BlockPos spot = PoliceDuty.standbyPos(s);
                if (e.distanceToSqr(spot.getX() + 0.5D, spot.getY(), spot.getZ() + 0.5D) <= 6.25D) standbyArrived = true;
            }
            if (PoliceDuty.DUTY_PATROL.equals(r.policeDuty)) {
                for (int i = 0; i < PoliceDuty.patrolPointCount(); i++) {
                    BlockPos p = PoliceDuty.patrolPos(s, i);
                    if (e.distanceToSqr(p.getX() + 0.5D, p.getY(), p.getZ() + 0.5D) <= 4.0D) {
                        patrolPoints.computeIfAbsent(r.entityId, k -> new HashSet<>()).add(p.toShortString());
                    }
                }
            }
        }
    }

    private List<CitizenRecord> officers() {
        List<CitizenRecord> list = new ArrayList<>();
        for (CitizenRecord r : town.aliveCitizens()) if (PoliceDuty.isPolice(r)) list.add(r);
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
                    .append(" duty=").append(r.policeDuty).append(" station=").append(r.policeStationId == null ? "-" : r.policeStationId.toString().substring(0, 8))
                    .append(" idx=").append(r.policePatrolIndex)
                    .append(" pos=").append(e == null ? "?" : e.blockPosition().toShortString())
                    .append(" act=").append(e == null ? "?" : e.activity());
        }
        return sb.toString();
    }

    private String anchorId(ServerLevel level, BuildingInstance b) {
        return BuiltInRegistries.BLOCK.getKey(level.getBlockState(b.anchorPos()).getBlock()).toString();
    }

    private BuildingInstance place(ServerLevel level, int lv, int facing, int x, int z, BuildingStatus status) {
        return place(level, lv, facing, x, z, status, true);
    }

    private BuildingInstance place(ServerLevel level, int lv, int facing, int x, int z, BuildingStatus status, boolean built) {
        BuildingType type = CivitasData.resolveBuilding(town, "police_station");
        check(type != null, "police blueprint missing");
        BuildingInstance b = new BuildingInstance(UUID.randomUUID(), type.id(), x, town.center.getY(), z, facing, BuildingStatus.COMPLETE);
        b.level = lv;
        b.totalSteps = type.buildSteps(lv).size();
        if (built) {
            TownStructures.placeInstant(level, b);
        } else {
            b.placedSteps = 0; // real unfinished site: no blocks placed yet
        }
        b.status = status;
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

    private void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
    private void finish(String result) { try { Files.writeString(Path.of("result-" + run + ".txt"), result + "\n"); } catch (Exception ignored) {} finished = true; }
}
