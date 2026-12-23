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
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.GameRules;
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
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * R86 isolated NEW smoke: multi-officer police stations, staggered patrol,
 * upgrade capacity, demolition/replacement, real duty-desk right-click, and
 * save/reload of every officer's assignment, duty and waypoint index.
 */
@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class PoliceMultiSmoke {
    private final String run = System.getProperty("civitas.smoke");
    private final String resume = System.getProperty("civitas.resume");
    private final String world = "PoliceMultiAi-" + (resume == null ? run : resume);
    private boolean started;
    private boolean finished;
    private int ticks;
    private int phase;
    private int phaseTick;
    private final StringBuilder trace = new StringBuilder();
    private final List<String> chat = new CopyOnWriteArrayList<>();
    private Town town;
    private BuildingInstance station;
    private BuildingInstance replacement;
    private final List<UUID> spawned = new ArrayList<>();
    private UUID firstOfficer;
    private String firstDutyBeforeUpgrade = "";
    private int firstIndexBeforeUpgrade;
    private boolean sawDistinctPatrol;
    private boolean sawBothPatrol;
    private String pendingClick = "";
    private int clickWait;
    private String savedOfficers = "";

    public PoliceMultiSmoke() {
        if (run == null || !UUID.fromString(run).toString().equals(run)
                || !"police-multi".equals(System.getProperty("civitas.smokeScenario", ""))) return;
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
                        TownManager.foundTown(player, player.blockPosition(), "PoliceMultiSmoke");
                        town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
                    }
                    check(town != null, "town missing");
                    for (int i = 0; i < 3; i++) spawn(level, "警员候选" + (i + 1), 4 + i * 2);
                    note("setup town=" + town.id + " citizens=" + town.citizens.size());
                    next();
                }
                case 1 -> {
                    if (phaseTick < 80) return;
                    check(policeCount() == 0, "police appeared without a station");
                    station = place(level, 1, 0, town.center.getX() + 30, town.center.getZ());
                    note("LV1 placed capacity=" + PoliceDuty.capacity(station) + " enabled=" + PoliceDuty.isEnabled(level, station));
                    check(PoliceDuty.capacity(station) == 1, "lv1 capacity");
                    check(PoliceDuty.isEnabled(level, station), "lv1 not enabled");
                    auditStandby(level, station);
                    next();
                }
                case 2 -> {
                    if (phaseTick < 400) return;
                    check(policeCount() == 1, "lv1 expected 1 officer, got " + policeCount());
                    CitizenRecord officer = officers().getFirst();
                    firstOfficer = officer.entityId;
                    check(station.id.equals(officer.policeStationId), "lv1 officer not bound");
                    check(PoliceDuty.onDuty(officer), "lv1 officer not on duty");
                    firstDutyBeforeUpgrade = officer.policeDuty;
                    firstIndexBeforeUpgrade = officer.policePatrolIndex;
                    note("LV1 RESULT " + summary(level));
                    command(server, player, "civitas citizens");
                    TownStructures.applyAuthoredLevel(level, station, 2);
                    TownManager.onBuildingUpgraded(level, town, station);
                    note("UPGRADE lv=" + station.level + " capacity=" + PoliceDuty.capacity(station)
                            + " enabled=" + PoliceDuty.isEnabled(level, station)
                            + " firstDuty=" + firstDutyBeforeUpgrade + " firstIdx=" + firstIndexBeforeUpgrade);
                    check(station.level == 2, "upgrade did not reach level 2");
                    check(PoliceDuty.capacity(station) == 2, "upgrade did not expand capacity");
                    check(PoliceDuty.isEnabled(level, station), "upgraded station not enabled");
                    auditStandby(level, station);
                    next();
                }
                case 3 -> {
                    observeConcurrent(level);
                    if (phaseTick % 100 == 0) note("UPGRADE t=" + phaseTick + " " + summary(level));
                    if (phaseTick < 900) return;
                    check(policeCount() == 2, "lv2 expected 2 officers, got " + policeCount());
                    CitizenRecord kept = town.citizens.get(firstOfficer);
                    check(kept != null && PoliceDuty.isPolice(kept), "first officer lost after upgrade");
                    check(station.id.equals(kept.policeStationId), "first officer unbound after upgrade");
                    check(PoliceDuty.onDuty(kept), "first officer disrupted by upgrade: " + kept.policeDuty);
                    for (CitizenRecord r : officers()) {
                        check(station.id.equals(r.policeStationId), "officer " + r.name + " not bound after upgrade");
                        check(PoliceDuty.onDuty(r), "officer " + r.name + " not on duty after upgrade");
                    }
                    check(sawBothPatrol, "both officers never patrolled together");
                    check(sawDistinctPatrol, "officers never held distinct patrol waypoints");
                    int unemployed = 0;
                    for (CitizenRecord r : town.aliveCitizens()) {
                        if (r.jobId == null || r.jobId.isBlank()) unemployed++;
                    }
                    check(unemployed == 1, "expected one unemployed citizen after lv2 hire, got " + unemployed);
                    note("UPGRADE RESULT sawBothPatrol=" + sawBothPatrol + " sawDistinctPatrol=" + sawDistinctPatrol
                            + " " + summary(level));
                    beginDeskClick(level, player, station, "operational");
                }
                case 4 -> {
                    station.status = BuildingStatus.ABANDONED;
                    note("DISABLED status=" + station.status + " reason=" + PoliceDuty.disabledReason(level, station));
                    next();
                }
                case 5 -> {
                    if (phaseTick < 80) return;
                    check(policeCount() == 2, "officers released their job instead of suspending");
                    for (CitizenRecord r : officers()) {
                        check(PoliceDuty.DUTY_SUSPENDED.equals(r.policeDuty), "officer " + r.name + " still on duty while disabled");
                        CitizenEntity e = citizen(level, r);
                        check(e == null || (!e.activity().startsWith("巡逻") && !e.activity().startsWith("警察局待命")),
                                "phantom police activity while disabled: " + (e == null ? "-" : e.activity()));
                    }
                    note("DISABLED RESULT " + summary(level));
                    beginDeskClick(level, player, station, "disabled");
                }
                case 6 -> {
                    TownStructures.clearSite(level, station, true);
                    town.buildings.remove(station.id);
                    TownManager.markDirty(level);
                    note("DEMOLISHED remainingStations=" + stationCount() + " anchorGone="
                            + BuiltInRegistries.BLOCK.getKey(level.getBlockState(station.anchorPos()).getBlock()));
                    next();
                }
                case 7 -> {
                    if (phaseTick < 80) return;
                    check(stationCount() == 0, "demolished station still registered");
                    check(policeCount() == 2, "officers disappeared after demolition");
                    for (CitizenRecord r : officers()) {
                        check(PoliceDuty.DUTY_SUSPENDED.equals(r.policeDuty), "officer " + r.name + " still on duty after demolition");
                        check(r.policeNote != null && r.policeNote.contains("没有警察局"),
                                "demolition suspend reason=" + r.policeNote);
                        CitizenEntity e = citizen(level, r);
                        check(e == null || (!e.activity().startsWith("巡逻") && !e.activity().startsWith("警察局待命")),
                                "phantom police activity after demolition: " + (e == null ? "-" : e.activity()));
                    }
                    note("DEMOLISHED RESULT " + summary(level));
                    sawBothPatrol = false;
                    sawDistinctPatrol = false;
                    replacement = place(level, 2, 0, town.center.getX() + 30, town.center.getZ() + 24);
                    note("REPLACEMENT id=" + replacement.id + " capacity=" + PoliceDuty.capacity(replacement)
                            + " enabled=" + PoliceDuty.isEnabled(level, replacement));
                    check(PoliceDuty.isEnabled(level, replacement), "replacement station not enabled");
                    check(TownSavedData.get(level.getServer()).findTownAt(level.dimension(), replacement.anchorPos(), 3.0D) != null,
                            "replacement desk outside town territory");
                    next();
                }
                case 8 -> {
                    observeConcurrent(level);
                    if (phaseTick % 100 == 0) note("REPLACEMENT t=" + phaseTick + " " + summary(level));
                    if (phaseTick < 500) return;
                    check(policeCount() == 2, "replacement expected 2 officers, got " + policeCount());
                    for (CitizenRecord r : officers()) {
                        check(replacement.id.equals(r.policeStationId), "officer " + r.name + " not rebound to replacement");
                        check(PoliceDuty.onDuty(r), "officer " + r.name + " not restored after replacement");
                    }
                    check(sawBothPatrol, "replacement officers never patrolled together");
                    check(sawDistinctPatrol, "replacement officers never held distinct patrol waypoints");
                    note("REPLACEMENT RESULT " + summary(level));
                    beginDeskClick(level, player, replacement, "replacement");
                }
                case 9 -> {
                    observeConcurrent(level);
                    if (bothOnPatrolWithDistinctIndices()) {
                        StringBuilder sb = new StringBuilder();
                        Set<Integer> indices = new HashSet<>();
                        for (CitizenRecord r : officers()) {
                            sb.append(r.entityId).append(',').append(r.policeStationId).append(',')
                                    .append(r.policeDuty).append(',').append(r.policePatrolIndex).append(';');
                            indices.add(r.policePatrolIndex);
                        }
                        check(indices.size() == 2, "save indices not distinct: " + indices);
                        savedOfficers = sb.toString();
                        Files.writeString(Path.of("policemulti-" + run + ".txt"),
                                town.id + "\n" + replacement.id + "\n" + savedOfficers + "\n");
                        TownSavedData.saveNow(server);
                        command(server, player, "civitas citizens");
                        note("SAVE " + savedOfficers + " " + summary(level));
                        finish("PASS POLICE-MULTI STOP tick=" + ticks + " restart fixture ready " + run + "\n" + trace);
                        return;
                    }
                    if (phaseTick < 900) return;
                    throw new AssertionError("could not save while both officers patrolled with distinct indices: " + summary(level));
                }
                default -> { }
            }
        } catch (Throwable t) {
            Civitas.LOGGER.error("Police multi smoke failed", t);
            finish("FAIL POLICE-MULTI phase=" + phase + " " + t + "\n" + trace);
        }
    }

    private void restart(net.minecraft.server.MinecraftServer server, ServerLevel level, ServerPlayer player) throws Exception {
        if (ticks < 5) return;
        List<String> lines = Files.readAllLines(Path.of("policemulti-" + resume + ".txt"));
        Town restored = TownSavedData.get(server).byId(UUID.fromString(lines.get(0).trim()));
        check(restored != null, "town missing after restart");
        town = restored;
        UUID stationId = UUID.fromString(lines.get(1).trim());
        BuildingInstance s = restored.buildings.get(stationId);
        check(s != null && PoliceDuty.isEnabled(level, s), "replacement station missing or disabled after restart");
        if (ticks == 5) {
            note("RESTART loaded " + summary(level));
            Set<UUID> seen = new HashSet<>();
            Set<Integer> indices = new HashSet<>();
            int restoredOfficers = 0;
            for (String item : lines.get(2).trim().split(";")) {
                if (item.isBlank()) continue;
                String[] p = item.split(",");
                UUID id = UUID.fromString(p[0]);
                check(seen.add(id), "duplicate officer assignment after restart " + id);
                CitizenRecord r = restored.citizens.get(id);
                check(r != null && PoliceDuty.isPolice(r), "officer job lost after restart " + p[0]);
                check(stationId.equals(r.policeStationId), "officer station association lost after restart " + r.name);
                check(p[2].equals(r.policeDuty), "officer duty changed after restart " + r.name
                        + " saved=" + p[2] + " now=" + r.policeDuty);
                check(Integer.parseInt(p[3]) == r.policePatrolIndex, "officer waypoint reset after restart " + r.name
                        + " saved=" + p[3] + " now=" + r.policePatrolIndex);
                CitizenEntity e = citizen(level, r);
                check(e != null && PoliceDuty.POLICE_JOB.equals(e.jobId()), "officer entity job lost " + r.name);
                indices.add(r.policePatrolIndex);
                restoredOfficers++;
                note("RESTART officer=" + r.name + " duty=" + r.policeDuty + " idx=" + r.policePatrolIndex
                        + " station=" + r.policeStationId);
            }
            check(restoredOfficers == 2, "expected 2 restored officers, got " + restoredOfficers);
            check(policeCount() == 2, "police count changed after restart");
            check(indices.size() == 2, "restart waypoint indices not distinct: " + indices);
        }
        if (ticks < 80) return;
        command(server, player, "civitas citizens");
        finish("PASS POLICE-MULTI RESTART tick=" + ticks + " " + summary(level) + "\n" + trace);
    }

    private void beginDeskClick(ServerLevel level, ServerPlayer player, BuildingInstance target, String kind) {
        BlockPos desk = target.anchorPos();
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
                + " live=" + PoliceDuty.stationStatus(level, town, target));
    }

    private void finishPendingClick() {
        String kind = pendingClick;
        pendingClick = "";
        BuildingInstance target = "replacement".equals(kind) ? replacement : station;
        String live = strip(PoliceDuty.stationStatus(Minecraft.getInstance().getSingleplayerServer()
                .overworld(), town, target));
        boolean matched = chat.stream().anyMatch(line -> strip(line).contains(live) || live.contains(strip(line))
                && strip(line).contains("警察局"));
        if ("disabled".equals(kind)) {
            check(chat.stream().anyMatch(line -> line.contains("未启用") && line.contains("警察局已停用")),
                    "disabled desk message missing, chat=" + chat);
            check(chat.stream().anyMatch(line -> line.contains("不提供警察岗位")),
                    "disabled desk did not say posts are unavailable, chat=" + chat);
        } else {
            int officers = 0;
            int patrolCount = 0;
            int standbyCount = 0;
            for (CitizenRecord r : town.aliveCitizens()) {
                if (PoliceDuty.isPolice(r) && target.id.equals(r.policeStationId)) {
                    officers++;
                    if (PoliceDuty.DUTY_PATROL.equals(r.policeDuty)) patrolCount++;
                    if (PoliceDuty.DUTY_STANDBY.equals(r.policeDuty)) standbyCount++;
                }
            }
            final int liveOfficers = officers;
            final int livePatrol = patrolCount;
            final int liveStandby = standbyCount;
            String needle = "岗位 " + liveOfficers + "/" + PoliceDuty.capacity(target);
            check(chat.stream().anyMatch(line -> line.contains("运营中") && line.contains(needle)),
                    "operational desk missing live capacity " + needle + ", chat=" + chat);
            check(chat.stream().anyMatch(line -> line.contains("巡逻 " + livePatrol) && line.contains("待命 " + liveStandby)),
                    "operational desk missing live duty counts patrol=" + livePatrol + " standby=" + liveStandby + ", chat=" + chat);
        }
        check(matched || chat.stream().anyMatch(line -> line.contains("警察局")),
                "right-click produced no police desk chat for " + kind + ", chat=" + chat);
        note("RIGHT-CLICK RESULT kind=" + kind + " live=" + live + " chat=" + chat);
        var server = Minecraft.getInstance().getSingleplayerServer();
        if (server != null && !server.getPlayerList().getPlayers().isEmpty()) {
            command(server, server.getPlayerList().getPlayers().getFirst(), "civitas citizens");
        }
        next();
    }

    private void observeConcurrent(ServerLevel level) {
        List<CitizenRecord> list = officers();
        if (list.size() < 2) return;
        CitizenRecord a = list.get(0);
        CitizenRecord b = list.get(1);
        if (PoliceDuty.DUTY_PATROL.equals(a.policeDuty) && PoliceDuty.DUTY_PATROL.equals(b.policeDuty)) {
            sawBothPatrol = true;
            if (a.policePatrolIndex != b.policePatrolIndex) {
                sawDistinctPatrol = true;
            }
            BuildingInstance s = a.policeStationId == null ? null : town.buildings.get(a.policeStationId);
            if (s != null) {
                BlockPos pa = PoliceDuty.patrolPos(s, a.policePatrolIndex);
                BlockPos pb = PoliceDuty.patrolPos(s, b.policePatrolIndex);
                if (!pa.equals(pb)) sawDistinctPatrol = true;
            }
        }
    }

    private boolean bothOnPatrolWithDistinctIndices() {
        List<CitizenRecord> list = officers();
        if (list.size() != 2) return false;
        CitizenRecord a = list.get(0);
        CitizenRecord b = list.get(1);
        return PoliceDuty.DUTY_PATROL.equals(a.policeDuty) && PoliceDuty.DUTY_PATROL.equals(b.policeDuty)
                && a.policePatrolIndex != b.policePatrolIndex;
    }

    private void auditStandby(ServerLevel level, BuildingInstance b) {
        for (int slot = 0; slot < PoliceDuty.standbyPointCount(); slot++) {
            BlockPos p = PoliceDuty.standbyPos(b, slot);
            boolean free = level.getBlockState(p).getCollisionShape(level, p).isEmpty();
            note("STANDBY slot=" + slot + " pos=" + p.toShortString() + (free ? "" : "!"));
            check(free, "standby slot blocked " + slot + " at " + p.toShortString());
        }
        for (int i = 0; i < PoliceDuty.patrolPointCount(); i++) {
            BlockPos p = PoliceDuty.patrolPos(b, i);
            boolean free = level.getBlockState(p).getCollisionShape(level, p).isEmpty();
            check(free, "patrol point blocked " + i + " at " + p.toShortString());
        }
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

    private int stationCount() {
        int n = 0;
        for (BuildingInstance b : town.buildings.values()) {
            if (b != null && BuildingType.isKind(b.typeId, "police_station")) n++;
        }
        return n;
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
