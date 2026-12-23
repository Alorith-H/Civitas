package com.civitas;

import com.civitas.data.BuildingType;
import com.civitas.data.CivitasData;
import com.civitas.entity.CitizenEntity;
import com.civitas.town.Banknotes;
import com.civitas.town.BuildingInstance;
import com.civitas.town.BuildingStatus;
import com.civitas.town.CitizenRecord;
import com.civitas.town.PoliceDuty;
import com.civitas.town.Town;
import com.civitas.town.TownEconomy;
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
 * R90 isolated NEW smoke: unpaid eligible wages accrue on a persisted arrears
 * ledger, suspended/unemployed citizens accrue nothing, finance/citizens show
 * the debt, and real treasury funds settle partial then full back-pay across
 * a normal save/reload without duplicating money.
 */
@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class WageArrearsSmoke {
    private static final long WAGE_PERIOD = 24000L;
    private static final int POLICE_WAGE = 180;
    private static final int PARTIAL = 100;
    private final String run = System.getProperty("civitas.smoke");
    private final String resume = System.getProperty("civitas.resume");
    private final String world = "WageArrearsAi-" + (resume == null ? run : resume);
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
    private UUID unemployedId;
    private int officerSavingsBefore;
    private long wageExpenseBefore;
    private int othersDue;
    private String savedState = "";

    public WageArrearsSmoke() {
        if (run == null || !UUID.fromString(run).toString().equals(run)
                || !"wage-arrears".equals(System.getProperty("civitas.smokeScenario", ""))) return;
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
                        TownManager.foundTown(player, player.blockPosition(), "WageArrearsSmoke");
                        town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
                    }
                    check(town != null, "town missing");
                    prepareWorld(server, level);
                    spawn(level, "警员候选1", 4);
                    note("setup town=" + town.id + " treasury=" + town.treasuryYuan
                            + " lastWageDay=" + town.lastWageDay);
                    next();
                }
                case 1 -> {
                    if (phaseTick < 40) return;
                    station = place(level, 1, 0, town.center.getX() + 30, town.center.getZ());
                    check(PoliceDuty.isEnabled(level, station), "station not enabled");
                    next();
                }
                case 2 -> {
                    if (phaseTick < 400) return;
                    check(policeCount() == 1, "expected 1 officer, got " + policeCount());
                    CitizenRecord officer = officers().getFirst();
                    officerId = officer.entityId;
                    check(PoliceDuty.onDuty(officer), "officer not on duty");
                    check(TownEconomy.jobWage(PoliceDuty.POLICE_JOB) == POLICE_WAGE, "police wage is not 180");
                    spawn(level, "待业对照", 8);
                    unemployedId = spawned.getLast();
                    next();
                }
                case 3 -> {
                    if (phaseTick < 80) return;
                    CitizenRecord unemployed = town.citizens.get(unemployedId);
                    check(unemployed != null, "unemployed missing");
                    check(unemployed.jobId == null || unemployed.jobId.isBlank(),
                            "observer was hired, job=" + unemployed.jobId);
                    drainNotes(level);
                    othersDue = dueWagesExcept(level, officerId);
                    town.treasuryYuan = othersDue;
                    CitizenRecord officer = town.citizens.get(officerId);
                    officerSavingsBefore = officer.savings;
                    wageExpenseBefore = town.wageExpense;
                    check(othersDue > 0, "starter workers missing wages");
                    long nextSlot = Banknotes.wageSlot(level.getDayTime()) + 1;
                    level.setDayTime(nextSlot * WAGE_PERIOD);
                    note("EMPTY-OFFICER PAY slot=" + nextSlot + " othersDue=" + othersDue
                            + " officerSavings=" + officerSavingsBefore);
                    next();
                }
                case 4 -> {
                    if (town.lastWageDay != Banknotes.wageSlot(level.getDayTime()) && phaseTick < 80) return;
                    CitizenRecord officer = town.citizens.get(officerId);
                    CitizenRecord unemployed = town.citizens.get(unemployedId);
                    check(PoliceDuty.onDuty(officer), "officer left duty on unpaid payday");
                    check(officer.wageArrears == POLICE_WAGE,
                            "officer arrears " + officer.wageArrears + " expected " + POLICE_WAGE);
                    check(officer.savings == officerSavingsBefore,
                            "officer savings changed on empty payday " + officer.savings);
                    check(town.treasuryYuan == 0, "treasury " + town.treasuryYuan + " expected 0");
                    check(unemployed.wageArrears == 0, "unemployed accrued arrears " + unemployed.wageArrears);
                    check(town.totalWageArrears() == POLICE_WAGE,
                            "town arrears " + town.totalWageArrears() + " expected " + POLICE_WAGE);
                    check(town.wageExpense == wageExpenseBefore + othersDue,
                            "wageExpense " + town.wageExpense + " expected " + (wageExpenseBefore + othersDue));
                    note("ACCRUAL officerArrears=" + officer.wageArrears + " savings=" + officer.savings
                            + " treasury=0 unemployedArrears=" + unemployed.wageArrears
                            + " duty=" + officer.policeDuty);
                    station.status = BuildingStatus.ABANDONED;
                    note("SUSPEND reason=" + PoliceDuty.disabledReason(level, station));
                    next();
                }
                case 5 -> {
                    if (phaseTick < 80) return;
                    CitizenRecord officer = town.citizens.get(officerId);
                    check(PoliceDuty.DUTY_SUSPENDED.equals(officer.policeDuty), "officer not suspended");
                    drainNotes(level);
                    town.treasuryYuan = 0;
                    long nextSlot = Banknotes.wageSlot(level.getDayTime()) + 1;
                    level.setDayTime(nextSlot * WAGE_PERIOD);
                    note("SUSPEND PAY slot=" + nextSlot + " treasury=0 officerArrears=" + officer.wageArrears);
                    next();
                }
                case 6 -> {
                    if (town.lastWageDay != Banknotes.wageSlot(level.getDayTime()) && phaseTick < 80) return;
                    CitizenRecord officer = town.citizens.get(officerId);
                    CitizenRecord unemployed = town.citizens.get(unemployedId);
                    check(officer.wageArrears == POLICE_WAGE,
                            "suspended officer accrued extra arrears " + officer.wageArrears);
                    check(officer.savings == officerSavingsBefore,
                            "suspended officer savings changed " + officer.savings);
                    check(unemployed.wageArrears == 0, "unemployed accrued after suspend payday");
                    check(town.treasuryYuan == 0, "treasury after suspend payday " + town.treasuryYuan);
                    check(town.totalWageArrears() >= POLICE_WAGE, "town arrears missing officer debt");
                    station.status = BuildingStatus.COMPLETE;
                    note("SUSPEND PAY RESULT officerArrears=" + officer.wageArrears
                            + " townArrears=" + town.totalWageArrears());
                    next();
                }
                case 7 -> {
                    if (phaseTick < 80) return;
                    CitizenRecord officer = town.citizens.get(officerId);
                    check(PoliceDuty.onDuty(officer), "officer not restored");
                    check(officer.wageArrears == POLICE_WAGE, "restore changed arrears");
                    int othersArrears = 0;
                    for (CitizenRecord record : town.aliveCitizens()) {
                        if (!officerId.equals(record.entityId)) {
                            othersArrears += Math.max(0, record.wageArrears);
                        }
                    }
                    if (othersArrears > 0) {
                        town.creditTreasury(othersArrears);
                        note("CLEAR OTHER ARREARS amount=" + othersArrears);
                    }
                    next();
                }
                case 8 -> {
                    CitizenRecord officer = town.citizens.get(officerId);
                    if ((town.totalWageArrears() != POLICE_WAGE || officer.wageArrears != POLICE_WAGE) && phaseTick < 80) {
                        return;
                    }
                    check(officer.wageArrears == POLICE_WAGE, "officer arrears changed while clearing others");
                    check(officer.savings == officerSavingsBefore, "officer savings changed while clearing others");
                    check(town.totalWageArrears() == POLICE_WAGE, "other arrears remain " + town.totalWageArrears());
                    check(town.treasuryYuan == 0, "treasury after clearing others " + town.treasuryYuan);
                    chat.clear();
                    command(server, player, "civitas finance");
                    command(server, player, "civitas citizens");
                    next();
                }
                case 9 -> {
                    if (phaseTick < 8) return;
                    check(chat.stream().anyMatch(line -> line.contains("当前欠薪") && line.contains(POLICE_WAGE + " 元")),
                            "finance chat missing total arrears, chat=" + chat);
                    check(chat.stream().anyMatch(line -> line.contains("欠薪 " + POLICE_WAGE)),
                            "citizens chat missing officer arrears, chat=" + chat);
                    note("UI finance/citizens arrears=" + POLICE_WAGE);
                    wageExpenseBefore = town.wageExpense;
                    officerSavingsBefore = town.citizens.get(officerId).savings;
                    town.creditTreasury(PARTIAL);
                    note("PARTIAL TOPUP treasury=" + town.treasuryYuan);
                    next();
                }
                case 10 -> {
                    CitizenRecord officer = town.citizens.get(officerId);
                    if (officer.wageArrears != POLICE_WAGE - PARTIAL && phaseTick < 80) return;
                    check(officer.wageArrears == POLICE_WAGE - PARTIAL,
                            "partial arrears " + officer.wageArrears + " expected 80");
                    check(officer.savings == officerSavingsBefore + PARTIAL,
                            "partial savings " + officer.savings + " expected " + (officerSavingsBefore + PARTIAL));
                    check(town.treasuryYuan == 0, "partial treasury " + town.treasuryYuan);
                    check(town.wageExpense == wageExpenseBefore + PARTIAL,
                            "partial wageExpense " + town.wageExpense);
                    check(town.totalWageArrears() == POLICE_WAGE - PARTIAL, "partial town arrears");
                    check(conservation(officer), "partial conservation broken");
                    note("PARTIAL RESULT savings=" + officer.savings + " arrears=" + officer.wageArrears
                            + " treasury=0 wageExpense=" + town.wageExpense);
                    savedState = town.id + "\n" + station.id + "\n" + officer.entityId + "\n"
                            + unemployedId + "\n" + officer.savings + "\n" + officer.wageArrears + "\n"
                            + town.treasuryYuan + "\n" + town.wageExpense + "\n" + town.wagesPaid + "\n"
                            + town.lastWageDay + "\n" + officerSavingsBefore + "\n";
                    Files.writeString(Path.of("wagearrears-" + run + ".txt"), savedState);
                    TownSavedData.saveNow(server);
                    command(server, player, "civitas finance");
                    note("SAVE " + savedState.replace('\n', '|'));
                    finish("PASS WAGE-ARREARS STOP tick=" + ticks + " restart fixture ready " + run + "\n" + trace);
                }
                default -> { }
            }
        } catch (Throwable t) {
            Civitas.LOGGER.error("Wage arrears smoke failed", t);
            finish("FAIL WAGE-ARREARS phase=" + phase + " " + t + "\n" + trace);
        }
    }

    private void restart(net.minecraft.server.MinecraftServer server, ServerLevel level, ServerPlayer player) throws Exception {
        if (ticks < 5) return;
        List<String> lines = Files.readAllLines(Path.of("wagearrears-" + resume + ".txt"));
        Town restored = TownSavedData.get(server).byId(UUID.fromString(lines.get(0).trim()));
        check(restored != null, "town missing after restart");
        town = restored;
        station = restored.buildings.get(UUID.fromString(lines.get(1).trim()));
        check(station != null && PoliceDuty.isEnabled(level, station), "station missing after restart");
        CitizenRecord officer = restored.citizens.get(UUID.fromString(lines.get(2).trim()));
        CitizenRecord unemployed = restored.citizens.get(UUID.fromString(lines.get(3).trim()));
        check(officer != null && PoliceDuty.isPolice(officer), "officer lost after restart");
        check(unemployed != null, "unemployed lost after restart");
        int savings = Integer.parseInt(lines.get(4).trim());
        int arrears = Integer.parseInt(lines.get(5).trim());
        int treasury = Integer.parseInt(lines.get(6).trim());
        long expense = Long.parseLong(lines.get(7).trim());
        long wagesPaid = Long.parseLong(lines.get(8).trim());
        long lastWageDay = Long.parseLong(lines.get(9).trim());
        if (ticks == 5) {
            note("RESTART savings=" + officer.savings + " arrears=" + officer.wageArrears
                    + " treasury=" + town.treasuryYuan + " wageExpense=" + town.wageExpense
                    + " lastWageDay=" + town.lastWageDay);
            check(officer.savings == savings, "officer savings changed after restart");
            check(officer.wageArrears == arrears, "wageArrears changed after restart");
            check(arrears == POLICE_WAGE - PARTIAL, "saved arrears was not 80");
            check(town.treasuryYuan == treasury, "treasury changed after restart");
            check(town.wageExpense == expense, "wageExpense changed after restart");
            check(town.wagesPaid == wagesPaid, "wagesPaid changed after restart");
            check(town.lastWageDay == lastWageDay, "lastWageDay changed after restart");
            check(unemployed.wageArrears == 0, "unemployed arrears after restart");
            check(town.totalWageArrears() == arrears, "town arrears after restart");
        }
        if (phase == 0) {
            if (ticks < 80) return;
            check(officer.savings == savings, "duplicate back-pay after restart hold");
            check(officer.wageArrears == arrears, "duplicate accrual after restart hold");
            check(town.treasuryYuan == treasury, "treasury drifted after restart hold");
            check(town.wageExpense == expense, "wageExpense drifted after restart hold");
            town.creditTreasury(arrears);
            note("FULL TOPUP treasury=" + town.treasuryYuan + " remaining=" + arrears);
            phase = 1;
            phaseTick = 0;
            return;
        }
        phaseTick++;
        if (officer.wageArrears != 0 && phaseTick < 80) return;
        check(officer.wageArrears == 0, "full settlement left arrears " + officer.wageArrears);
        check(officer.savings == savings + arrears, "full savings " + officer.savings);
        check(town.treasuryYuan == 0, "full treasury " + town.treasuryYuan);
        check(town.wageExpense == expense + arrears, "full wageExpense " + town.wageExpense);
        check(town.totalWageArrears() == 0, "town arrears not cleared");
        check(unemployed.wageArrears == 0, "unemployed arrears after full settlement");
        command(server, player, "civitas finance");
        finish("PASS WAGE-ARREARS RESTART tick=" + ticks + " savings=" + officer.savings
                + " arrears=" + officer.wageArrears + " treasury=" + town.treasuryYuan
                + " wageExpense=" + town.wageExpense + "\n" + trace);
    }

    private boolean conservation(CitizenRecord officer) {
        return officer.savings + town.treasuryYuan + officer.wageArrears
                == officerSavingsBefore + PARTIAL + (POLICE_WAGE - PARTIAL);
    }

    private int dueWagesExcept(ServerLevel level, UUID skip) {
        int due = 0;
        for (CitizenRecord record : town.aliveCitizens()) {
            if (skip != null && skip.equals(record.entityId)) continue;
            if (record.jobId == null || record.jobId.isBlank()) continue;
            int wage = TownEconomy.jobWage(record.jobId);
            if (wage <= 0) continue;
            if (PoliceDuty.isPolice(record) && !PoliceDuty.eligibleForWage(level, town, record)) continue;
            due += wage;
        }
        for (var member : town.members.values()) {
            if (member.jobId == null || member.jobId.isBlank()) continue;
            int wage = TownEconomy.jobWage(member.jobId);
            if (wage > 0) due += wage;
        }
        return due;
    }

    private void drainNotes(ServerLevel level) {
        TownStorage.absorbNotesIntoTreasury(level, town);
        town.treasuryYuan = 0;
    }

    private void prepareWorld(net.minecraft.server.MinecraftServer server, ServerLevel level) {
        server.setDifficulty(Difficulty.PEACEFUL, true);
        long slot = Banknotes.wageSlot(level.getDayTime());
        level.setDayTime(1000L + slot * WAGE_PERIOD);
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
        for (Entity entity : drop) entity.discard();
    }

    private List<CitizenRecord> officers() {
        List<CitizenRecord> list = new ArrayList<>();
        for (CitizenRecord r : town.aliveCitizens()) if (PoliceDuty.isPolice(r)) list.add(r);
        return list;
    }

    private int policeCount() { return officers().size(); }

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

    private void next() { phase++; phaseTick = 0; }

    private void note(String message) {
        trace.append(ticks).append(" [p").append(phase).append("] ").append(message).append("\n");
        Civitas.LOGGER.info("SMOKE {} {}", ticks, message);
    }

    private void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
    private void finish(String result) { try { Files.writeString(Path.of("result-" + run + ".txt"), result + "\n"); } catch (Exception ignored) {} finished = true; }
}
