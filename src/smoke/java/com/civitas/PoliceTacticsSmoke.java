package com.civitas;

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
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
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
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * R88 isolated NEW smoke: two officers split two threats, leash disengage,
 * low-HP retreat with gradual recovery, death slot replacement, and a
 * mid-intercept save/reload that keeps a living target.
 */
@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class PoliceTacticsSmoke {
    private final String run = System.getProperty("civitas.smoke");
    private final String resume = System.getProperty("civitas.resume");
    private final String world = "PoliceTacticsAi-" + (resume == null ? run : resume);
    private boolean started;
    private boolean finished;
    private int ticks;
    private int phase;
    private int phaseTick;
    private final StringBuilder trace = new StringBuilder();
    private Town town;
    private BuildingInstance station;
    private final List<UUID> spawned = new ArrayList<>();
    private UUID threatA;
    private UUID threatB;
    private UUID leashThreat;
    private UUID retreatThreat;
    private UUID persistThreat;
    private UUID retreatOfficer;
    private UUID deadOfficer;
    private boolean sawDistinctTargets;
    private boolean sawLeashDisengage;
    private boolean sawRetreat;
    private boolean sawGradualRecover;
    private boolean sawReplacement;
    private float retreatHpAfterHit = -1.0F;
    private double retreatDistAtStart = -1.0D;

    public PoliceTacticsSmoke() {
        if (run == null || !UUID.fromString(run).toString().equals(run)
                || !"police-tactics".equals(System.getProperty("civitas.smokeScenario", ""))) return;
        NeoForge.EVENT_BUS.addListener(this::client);
        NeoForge.EVENT_BUS.addListener(this::server);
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
            phaseTick++;
            switch (phase) {
                case 0 -> {
                    if (ticks < 20) return;
                    if (town == null) {
                        TownManager.foundTown(player, player.blockPosition(), "PoliceTacticsSmoke");
                        town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
                    }
                    check(town != null, "town missing");
                    prepareWorld(server, level);
                    spawn(level, "警员候选1", 4);
                    spawn(level, "警员候选2", 6);
                    spawn(level, "替补市民", 8);
                    note("setup town=" + town.id + " citizens=" + town.citizens.size());
                    next();
                }
                case 1 -> {
                    if (phaseTick < 40) return;
                    check(policeCount() == 0, "police appeared without a station");
                    station = place(level, 2, 0, town.center.getX() + 30, town.center.getZ());
                    check(PoliceDuty.capacity(station) == 2, "lv2 capacity");
                    check(PoliceDuty.isEnabled(level, station), "lv2 station not enabled");
                    note("STATION lv2 capacity=2 anchor=" + station.anchorPos().toShortString());
                    next();
                }
                case 2 -> {
                    if (phaseTick < 500) return;
                    check(policeCount() == 2, "expected 2 officers, got " + policeCount());
                    for (CitizenRecord r : officers()) {
                        check(station.id.equals(r.policeStationId), "officer unbound");
                        check(PoliceDuty.onDuty(r), "officer not on duty");
                    }
                    note("ON-DUTY " + summary(level));
                    next();
                }
                case 3 -> {
                    prepareWorld(server, level);
                    threatA = spawnThreat(level, PoliceDuty.patrolPos(station, 0), 1.5D).getUUID();
                    threatB = spawnThreat(level, PoliceDuty.patrolPos(station, 1), 1.5D).getUUID();
                    note("DUAL spawned a=" + threatA + " b=" + threatB);
                    next();
                }
                case 4 -> {
                    observeDistinct(level);
                    if (phaseTick % 40 == 0) note("DUAL t=" + phaseTick + " distinct=" + sawDistinctTargets + " " + summary(level));
                    if (sawDistinctTargets && threatsCleared(level, threatA, threatB) && allReturned()) {
                        note("DUAL CLEARED " + summary(level));
                        next();
                        return;
                    }
                    if (phaseTick < 900) return;
                    throw new AssertionError("dual intercept failed distinct=" + sawDistinctTargets
                            + " cleared=" + threatsCleared(level, threatA, threatB) + " " + summary(level));
                }
                case 5 -> {
                    prepareWorld(server, level);
                    leashThreat = spawnThreat(level, PoliceDuty.patrolPos(station, 0), 1.5D).getUUID();
                    note("LEASH spawned " + leashThreat);
                    next();
                }
                case 6 -> {
                    boolean responding = officers().stream().anyMatch(r -> PoliceDuty.DUTY_RESPONSE.equals(r.policeDuty));
                    if (responding && phaseTick >= 8) {
                        Zombie zombie = threat(level, leashThreat);
                        check(zombie != null && zombie.isAlive(), "leash threat died before move");
                        BlockPos anchor = station.anchorPos();
                        zombie.teleportTo(anchor.getX() + 32.5D, anchor.getY(), anchor.getZ() + 0.5D);
                        note("LEASH moved threat to " + zombie.blockPosition().toShortString()
                                + " dist=" + Math.sqrt(zombie.distanceToSqr(anchor.getX() + 0.5D, zombie.getY(), anchor.getZ() + 0.5D)));
                        check(!PoliceDuty.stillThreatening(level, town, station, zombie), "moved threat still inside leash");
                        next();
                        return;
                    }
                    if (phaseTick < 240) return;
                    throw new AssertionError("no officer intercepted leash threat: " + summary(level));
                }
                case 7 -> {
                    Zombie zombie = threat(level, leashThreat);
                    check(zombie != null && zombie.isAlive(), "leash threat was killed or discarded");
                    boolean anyResponse = false;
                    boolean anyTarget = false;
                    for (CitizenRecord r : officers()) {
                        if (PoliceDuty.DUTY_RESPONSE.equals(r.policeDuty)) anyResponse = true;
                        if (r.policeTargetId != null) anyTarget = true;
                    }
                    if (!anyResponse && !anyTarget && allReturned()) {
                        sawLeashDisengage = true;
                        note("LEASH DISENGAGED " + summary(level) + " threatAlive=" + zombie.isAlive()
                                + " hp=" + zombie.getHealth());
                        zombie.discard();
                        next();
                        return;
                    }
                    if (phaseTick < 200) return;
                    throw new AssertionError("officers did not disengage after leash leave: " + summary(level));
                }
                case 8 -> {
                    prepareWorld(server, level);
                    retreatThreat = spawnThreat(level, PoliceDuty.patrolPos(station, 0), 1.5D).getUUID();
                    note("RETREAT spawned " + retreatThreat);
                    next();
                }
                case 9 -> {
                    CitizenRecord responder = officers().stream()
                            .filter(r -> PoliceDuty.DUTY_RESPONSE.equals(r.policeDuty)).findFirst().orElse(null);
                    if (responder != null) {
                        CitizenEntity body = citizen(level, responder);
                        Zombie zombie = threat(level, retreatThreat);
                        check(body != null && zombie != null && zombie.isAlive(), "retreat setup missing bodies");
                        float damage = Math.max(1.0F, body.getHealth() - 6.0F);
                        boolean hurt = body.hurt(level.damageSources().mobAttack(zombie), damage);
                        retreatOfficer = responder.entityId;
                        retreatHpAfterHit = body.getHealth();
                        retreatDistAtStart = body.distanceToSqr(station.anchorPos().getX() + 0.5D,
                                body.getY(), station.anchorPos().getZ() + 0.5D);
                        note("RETREAT hurt officer=" + responder.name + " hurt=" + hurt
                                + " hp=" + retreatHpAfterHit + " damage=" + damage);
                        check(retreatHpAfterHit <= PoliceDuty.LOW_HP + 0.01F, "officer not below low-HP threshold");
                        check(body.isAlive(), "officer died from low-HP hit");
                        next();
                        return;
                    }
                    if (phaseTick < 240) return;
                    throw new AssertionError("no officer intercepted retreat threat: " + summary(level));
                }
                case 10 -> {
                    CitizenRecord officer = town.citizens.get(retreatOfficer);
                    CitizenEntity body = officer == null ? null : citizen(level, officer);
                    check(officer != null && body != null && body.isAlive(), "retreat officer missing");
                    if (PoliceDuty.DUTY_RETREAT.equals(officer.policeDuty)) {
                        sawRetreat = true;
                    }
                    if (sawRetreat && body.getHealth() > retreatHpAfterHit + 0.4F
                            && body.getHealth() < body.getMaxHealth() - 0.4F) {
                        sawGradualRecover = true;
                    }
                    double dist = body.distanceToSqr(station.anchorPos().getX() + 0.5D, body.getY(),
                            station.anchorPos().getZ() + 0.5D);
                    if (phaseTick % 20 == 0) {
                        note("RETREAT t=" + phaseTick + " duty=" + officer.policeDuty + " hp=" + body.getHealth()
                                + " dist=" + dist + " sawRetreat=" + sawRetreat + " recover=" + sawGradualRecover);
                    }
                    if (sawRetreat && sawGradualRecover && (dist <= 16.0D || dist + 4.0D < retreatDistAtStart)) {
                        check(body.getHealth() < body.getMaxHealth(), "retreat used instant full heal");
                        Zombie leftover = threat(level, retreatThreat);
                        if (leftover != null) leftover.discard();
                        note("RETREAT OBSERVED hp=" + body.getHealth() + " " + summary(level));
                        next();
                        return;
                    }
                    if (phaseTick < 400) return;
                    throw new AssertionError("low-HP retreat failed retreat=" + sawRetreat
                            + " recover=" + sawGradualRecover + " hp=" + body.getHealth() + " " + summary(level));
                }
                case 11 -> {
                    if (phaseTick < 80) return;
                    CitizenRecord victim = officers().getFirst();
                    CitizenEntity body = citizen(level, victim);
                    check(body != null, "death victim entity missing");
                    deadOfficer = victim.entityId;
                    boolean hurt = body.hurt(level.damageSources().genericKill(), 100.0F);
                    note("DEATH officer=" + victim.name + " hurt=" + hurt + " alive=" + body.isAlive()
                            + " recordAlive=" + victim.alive);
                    next();
                }
                case 12 -> {
                    if (phaseTick < 80) return;
                    CitizenRecord dead = town.citizens.get(deadOfficer);
                    check(dead != null && !dead.alive, "officer record still alive after death");
                    check(dead.policeStationId == null, "dead officer still bound to station");
                    check(policeCount() == 2, "slot not refilled after death, police=" + policeCount());
                    boolean replacement = false;
                    for (CitizenRecord r : officers()) {
                        check(station.id.equals(r.policeStationId), "replacement unbound");
                        if (!r.entityId.equals(deadOfficer) && spawned.contains(r.entityId)) {
                            replacement = true;
                        }
                    }
                    check(replacement || officers().stream().noneMatch(r -> r.entityId.equals(deadOfficer)),
                            "dead officer still counted as living police");
                    sawReplacement = policeCount() == 2 && officers().stream().noneMatch(r -> r.entityId.equals(deadOfficer));
                    check(sawReplacement, "no replacement officer after death");
                    note("DEATH REPLACED " + summary(level));
                    next();
                }
                case 13 -> {
                    if (phaseTick < 120) return;
                    for (CitizenRecord r : officers()) {
                        check(!PoliceDuty.DUTY_RESPONSE.equals(r.policeDuty), "officer still responding before persist fight");
                    }
                    prepareWorld(server, level);
                    persistThreat = spawnThreat(level, PoliceDuty.patrolPos(station, 0), 1.5D).getUUID();
                    note("PERSIST spawned " + persistThreat);
                    next();
                }
                case 14 -> {
                    Zombie zombie = threat(level, persistThreat);
                    CitizenRecord responder = officers().stream()
                            .filter(r -> PoliceDuty.DUTY_RESPONSE.equals(r.policeDuty)
                                    && persistThreat.equals(r.policeTargetId))
                            .findFirst().orElse(null);
                    if (responder != null && zombie != null && zombie.isAlive() && zombie.getHealth() > 8.0F) {
                        String saved = town.id + "\n" + station.id + "\n" + responder.entityId + "\n"
                                + persistThreat + "\n" + responder.policeDuty + "\n" + zombie.getHealth() + "\n";
                        Files.writeString(Path.of("policetactics-" + run + ".txt"), saved);
                        TownSavedData.saveNow(server);
                        note("SAVE mid-intercept officer=" + responder.name + " target=" + persistThreat
                                + " hp=" + zombie.getHealth() + " " + summary(level));
                        check(sawDistinctTargets && sawLeashDisengage && sawRetreat && sawGradualRecover && sawReplacement,
                                "missing tactics evidence");
                        finish("PASS POLICE-TACTICS STOP tick=" + ticks + " restart fixture ready " + run + "\n" + trace);
                        return;
                    }
                    if (phaseTick < 240) return;
                    throw new AssertionError("could not save mid-intercept: " + summary(level));
                }
                default -> { }
            }
        } catch (Throwable t) {
            Civitas.LOGGER.error("Police tactics smoke failed", t);
            finish("FAIL POLICE-TACTICS phase=" + phase + " " + t + "\n" + trace);
        }
    }

    private void restart(net.minecraft.server.MinecraftServer server, ServerLevel level, ServerPlayer player) throws Exception {
        if (ticks < 5) return;
        List<String> lines = Files.readAllLines(Path.of("policetactics-" + resume + ".txt"));
        Town restored = TownSavedData.get(server).byId(UUID.fromString(lines.get(0).trim()));
        check(restored != null, "town missing after restart");
        town = restored;
        UUID stationId = UUID.fromString(lines.get(1).trim());
        station = restored.buildings.get(stationId);
        check(station != null && PoliceDuty.isEnabled(level, station), "station missing after restart");
        UUID officerId = UUID.fromString(lines.get(2).trim());
        UUID targetId = UUID.fromString(lines.get(3).trim());
        CitizenRecord officer = restored.citizens.get(officerId);
        check(officer != null && PoliceDuty.isPolice(officer), "officer lost after restart");
        Zombie zombie = threat(level, targetId);
        if (ticks == 5) {
            note("RESTART loaded duty=" + officer.policeDuty + " target=" + officer.policeTargetId
                    + " threatAlive=" + (zombie != null && zombie.isAlive())
                    + " threatHp=" + (zombie == null ? -1 : zombie.getHealth()) + " " + summary(level));
            check(PoliceDuty.DUTY_RESPONSE.equals(officer.policeDuty),
                    "officer not still responding after mid-intercept reload: " + officer.policeDuty);
            check(targetId.equals(officer.policeTargetId), "policeTargetId not preserved across reload");
            check(zombie != null && zombie.isAlive(), "living threat missing after reload");
            check(PoliceDuty.stillThreatening(level, town, station, zombie), "reloaded threat outside leash");
        }
        if (zombie != null && zombie.isAlive()) {
            if (ticks < 800) return;
            throw new AssertionError("reloaded intercept did not defeat threat: " + summary(level));
        }
        if (PoliceDuty.DUTY_RESPONSE.equals(officer.policeDuty) || officer.policeTargetId != null) {
            if (ticks < 200) return;
            throw new AssertionError("officer stuck after reloaded intercept: " + officer.policeDuty);
        }
        check(PoliceDuty.onDuty(officer), "officer not on duty after reloaded intercept");
        note("RESTART CLEARED duty=" + officer.policeDuty + " " + summary(level));
        finish("PASS POLICE-TACTICS RESTART tick=" + ticks + " " + summary(level) + "\n" + trace);
    }

    private void observeDistinct(ServerLevel level) {
        Set<UUID> targets = new HashSet<>();
        int responding = 0;
        for (CitizenRecord r : officers()) {
            if (PoliceDuty.DUTY_RESPONSE.equals(r.policeDuty) && r.policeTargetId != null) {
                responding++;
                targets.add(r.policeTargetId);
            }
        }
        if (responding >= 2 && targets.size() >= 2) {
            sawDistinctTargets = true;
        }
    }

    private boolean threatsCleared(ServerLevel level, UUID a, UUID b) {
        Zombie za = threat(level, a);
        Zombie zb = threat(level, b);
        return (za == null || !za.isAlive()) && (zb == null || !zb.isAlive());
    }

    private boolean allReturned() {
        for (CitizenRecord r : officers()) {
            if (!PoliceDuty.DUTY_PATROL.equals(r.policeDuty) && !PoliceDuty.DUTY_STANDBY.equals(r.policeDuty)) {
                return false;
            }
            if (r.policeTargetId != null) return false;
        }
        return officers().size() == 2;
    }

    private void prepareWorld(net.minecraft.server.MinecraftServer server, ServerLevel level) {
        server.setDifficulty(Difficulty.EASY, true);
        level.setDayTime(18000L);
        level.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(false, server);
        level.getGameRules().getRule(GameRules.RULE_DAYLIGHT).set(false, server);
    }

    private Zombie spawnThreat(ServerLevel level, BlockPos near, double dz) {
        Zombie zombie = EntityType.ZOMBIE.create(level);
        check(zombie != null, "zombie create");
        zombie.moveTo(near.getX() + 0.5D, near.getY(), near.getZ() + dz, 0.0F, 0.0F);
        zombie.setPersistenceRequired();
        zombie.setBaby(false);
        check(level.addFreshEntity(zombie), "zombie spawn");
        check(PoliceDuty.isHostileThreat(zombie), "spawned zombie is not hostile");
        check(PoliceDuty.inDetectRange(town, station, zombie), "spawned zombie outside detect range");
        return zombie;
    }

    private Zombie threat(ServerLevel level, UUID id) {
        if (id == null) return null;
        return level.getEntity(id) instanceof Zombie zombie ? zombie : null;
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
            if (!r.alive) {
                sb.append(" | ").append(r.name).append(" DEAD station=").append(r.policeStationId);
                continue;
            }
            CitizenEntity e = citizen(level, r);
            sb.append(" | ").append(r.name).append(" job=").append(r.jobId == null || r.jobId.isBlank() ? "-" : r.jobId)
                    .append(" duty=").append(r.policeDuty)
                    .append(" target=").append(r.policeTargetId == null ? "-" : r.policeTargetId.toString().substring(0, 8))
                    .append(" hp=").append(e == null ? "?" : String.format("%.1f", e.getHealth()))
                    .append(" pos=").append(e == null ? "?" : e.blockPosition().toShortString());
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
