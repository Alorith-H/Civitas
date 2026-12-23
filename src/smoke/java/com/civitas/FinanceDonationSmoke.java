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
import net.minecraft.world.item.ItemStack;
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
 * R91 isolated NEW smoke: fiscal crisis warning, rejected invalid donations,
 * real banknote donation into the treasury, arrears back-pay, and save/reload
 * without duplicate credit or crisis spam.
 */
@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class FinanceDonationSmoke {
    private static final long WAGE_PERIOD = 24000L;
    private static final int POLICE_WAGE = 180;
    private static final int PLAYER_NOTES = 250;
    private static final int DONATION = 200;
    private final String run = System.getProperty("civitas.smoke");
    private final String resume = System.getProperty("civitas.resume");
    private final String world = "FinanceDonationAi-" + (resume == null ? run : resume);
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
    private int officerSavingsBefore;
    private int othersDue;
    private int crisisAtTick = -1;

    public FinanceDonationSmoke() {
        if (run == null || !UUID.fromString(run).toString().equals(run)
                || !"finance-donation".equals(System.getProperty("civitas.smokeScenario", ""))) return;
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
                        TownManager.foundTown(player, player.blockPosition(), "FinanceDonationSmoke");
                        town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
                    }
                    check(town != null, "town missing");
                    prepareWorld(server, level);
                    spawn(level, "警员候选1", 4);
                    next();
                }
                case 1 -> {
                    if (phaseTick < 40) return;
                    station = place(level, town.center.getX() + 30, town.center.getZ());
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
                    drainNotes(level);
                    othersDue = dueWagesExcept(level, officerId);
                    town.treasuryYuan = othersDue;
                    officerSavingsBefore = officer.savings;
                    check(othersDue > 0, "starter workers missing wages");
                    long nextSlot = Banknotes.wageSlot(level.getDayTime()) + 1;
                    level.setDayTime(nextSlot * WAGE_PERIOD);
                    note("EMPTY-OFFICER PAY slot=" + nextSlot + " othersDue=" + othersDue);
                    next();
                }
                case 3 -> {
                    if (town.lastWageDay != Banknotes.wageSlot(level.getDayTime()) && phaseTick < 80) return;
                    CitizenRecord officer = town.citizens.get(officerId);
                    check(officer.wageArrears == POLICE_WAGE, "officer arrears " + officer.wageArrears);
                    check(officer.savings == officerSavingsBefore, "officer savings changed");
                    check(town.treasuryYuan == 0, "treasury " + town.treasuryYuan);
                    check(town.totalWageArrears() == POLICE_WAGE, "town arrears " + town.totalWageArrears());
                    check("危机".equals(town.fiscalStatus(TownManager.activeDailyWageObligations(level, town))),
                            "expected crisis, got " + town.fiscalStatus(TownManager.activeDailyWageObligations(level, town)));
                    command(server, player, "civitas finance");
                    next();
                }
                case 4 -> {
                    if (crisisAtTick < 0 && crisisCount() >= 1) {
                        crisisAtTick = ticks;
                        note("CRISIS WARNING first tick=" + ticks + " chat=" + chat);
                    }
                    if (crisisAtTick < 0) {
                        if (phaseTick < 40) return;
                        throw new AssertionError("mayor crisis warning missing, chat=" + chat);
                    }
                    if (ticks - crisisAtTick < 40) return;
                    check(crisisCount() == 1, "crisis warning duplicated, count=" + crisisCount() + " chat=" + chat);
                    check(chat.stream().anyMatch(line -> line.contains("财政状态") && line.contains("危机")),
                            "finance chat missing crisis, chat=" + chat);
                    check(town.fiscalCrisisWarned, "crisis warning flag not persisted");
                    note("CRISIS HOLD warnings=" + crisisCount());
                    next();
                }
                case 5 -> {
                    clearPlayerNotes(player);
                    int notes = Banknotes.valueIn(List.of(player.getInventory()));
                    int treasury = town.treasuryYuan;
                    long donations = town.donationIncome;
                    int arrears = town.citizens.get(officerId).wageArrears;
                    command(server, player, "civitas finance donate 0");
                    command(server, player, "civitas finance donate -5");
                    command(server, player, "civitas finance donate 50");
                    check(Banknotes.valueIn(List.of(player.getInventory())) == notes, "invalid donate mutated notes");
                    check(town.treasuryYuan == treasury, "invalid donate mutated treasury");
                    check(town.donationIncome == donations, "invalid donate mutated donationIncome");
                    check(town.citizens.get(officerId).wageArrears == arrears, "invalid donate mutated arrears");
                    note("INVALID DONATE rejected notes=" + notes + " treasury=" + treasury);
                    givePlayerNotes(player, PLAYER_NOTES);
                    check(Banknotes.valueIn(List.of(player.getInventory())) == PLAYER_NOTES, "failed to give notes");
                    next();
                }
                case 6 -> {
                    if (phaseTick < 4) return;
                    int notesBefore = Banknotes.valueIn(List.of(player.getInventory()));
                    command(server, player, "civitas finance donate " + DONATION);
                    check(Banknotes.valueIn(List.of(player.getInventory())) == notesBefore - DONATION,
                            "player notes " + Banknotes.valueIn(List.of(player.getInventory()))
                                    + " expected " + (notesBefore - DONATION));
                    check(town.donationIncome == DONATION, "donationIncome " + town.donationIncome);
                    check(town.treasuryYuan == DONATION, "treasury after donate " + town.treasuryYuan);
                    note("DONATE notes=" + Banknotes.valueIn(List.of(player.getInventory()))
                            + " treasury=" + town.treasuryYuan + " donationIncome=" + town.donationIncome);
                    next();
                }
                case 7 -> {
                    CitizenRecord officer = town.citizens.get(officerId);
                    if ((officer.wageArrears != 0 || town.treasuryYuan != DONATION - POLICE_WAGE) && phaseTick < 80) {
                        return;
                    }
                    check(officer.wageArrears == 0, "arrears not settled " + officer.wageArrears);
                    check(officer.savings == officerSavingsBefore + POLICE_WAGE,
                            "officer savings " + officer.savings);
                    check(town.treasuryYuan == DONATION - POLICE_WAGE, "treasury after back-pay " + town.treasuryYuan);
                    check(town.donationIncome == DONATION, "donationIncome drifted");
                    String status = town.fiscalStatus(TownManager.activeDailyWageObligations(level, town));
                    check(!"危机".equals(status), "still in crisis after donation, status=" + status);
                    check(!town.fiscalCrisisWarned, "crisis flag not reset after recovery");
                    chat.clear();
                    command(server, player, "civitas finance");
                    next();
                }
                case 8 -> {
                    if (phaseTick < 8) return;
                    check(chat.stream().anyMatch(line -> line.contains("累计捐赠") && line.contains(DONATION + " 元")),
                            "finance chat missing donationIncome, chat=" + chat);
                    check(chat.stream().anyMatch(line -> line.contains("财政状态") && !line.contains("危机")),
                            "finance chat still crisis, chat=" + chat);
                    String saved = town.id + "\n" + station.id + "\n" + officerId + "\n"
                            + town.citizens.get(officerId).savings + "\n"
                            + town.citizens.get(officerId).wageArrears + "\n"
                            + town.treasuryYuan + "\n" + town.donationIncome + "\n"
                            + town.wageExpense + "\n" + town.fiscalCrisisWarned + "\n"
                            + Banknotes.valueIn(List.of(player.getInventory())) + "\n";
                    Files.writeString(Path.of("financedonation-" + run + ".txt"), saved);
                    TownSavedData.saveNow(server);
                    note("SAVE " + saved.replace('\n', '|'));
                    finish("PASS FINANCE-DONATION STOP tick=" + ticks + " restart fixture ready " + run + "\n" + trace);
                }
                default -> { }
            }
        } catch (Throwable t) {
            Civitas.LOGGER.error("Finance donation smoke failed", t);
            finish("FAIL FINANCE-DONATION phase=" + phase + " " + t + "\n" + trace);
        }
    }

    private void restart(net.minecraft.server.MinecraftServer server, ServerLevel level, ServerPlayer player) throws Exception {
        if (ticks < 5) return;
        List<String> lines = Files.readAllLines(Path.of("financedonation-" + resume + ".txt"));
        Town restored = TownSavedData.get(server).byId(UUID.fromString(lines.get(0).trim()));
        check(restored != null, "town missing after restart");
        town = restored;
        station = restored.buildings.get(UUID.fromString(lines.get(1).trim()));
        CitizenRecord officer = restored.citizens.get(UUID.fromString(lines.get(2).trim()));
        check(officer != null, "officer lost after restart");
        int savings = Integer.parseInt(lines.get(3).trim());
        int arrears = Integer.parseInt(lines.get(4).trim());
        int treasury = Integer.parseInt(lines.get(5).trim());
        long donations = Long.parseLong(lines.get(6).trim());
        long expense = Long.parseLong(lines.get(7).trim());
        boolean warned = Boolean.parseBoolean(lines.get(8).trim());
        int notes = Integer.parseInt(lines.get(9).trim());
        if (ticks == 5) {
            note("RESTART savings=" + officer.savings + " arrears=" + officer.wageArrears
                    + " treasury=" + town.treasuryYuan + " donationIncome=" + town.donationIncome
                    + " warned=" + town.fiscalCrisisWarned);
            check(officer.savings == savings, "savings changed after restart");
            check(officer.wageArrears == arrears, "arrears changed after restart");
            check(town.treasuryYuan == treasury, "treasury changed after restart");
            check(town.donationIncome == donations, "donationIncome changed after restart");
            check(town.wageExpense == expense, "wageExpense changed after restart");
            check(town.fiscalCrisisWarned == warned, "crisis flag changed after restart");
            check(Banknotes.valueIn(List.of(player.getInventory())) == notes, "player notes changed after restart");
        }
        if (ticks < 45) return;
        check(officer.savings == savings, "duplicate back-pay after restart");
        check(officer.wageArrears == arrears, "arrears drifted after restart");
        check(town.treasuryYuan == treasury, "treasury drifted after restart");
        check(town.donationIncome == donations, "donationIncome drifted after restart");
        check(crisisCount() == 0, "crisis warning respammed after restart, chat=" + chat);
        command(server, player, "civitas finance");
        finish("PASS FINANCE-DONATION RESTART tick=" + ticks + " savings=" + officer.savings
                + " arrears=" + officer.wageArrears + " treasury=" + town.treasuryYuan
                + " donationIncome=" + town.donationIncome + "\n" + trace);
    }

    private int crisisCount() {
        int count = 0;
        for (String line : chat) {
            if (line.contains("财政危机")) count++;
        }
        return count;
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
        return due;
    }

    private void drainNotes(ServerLevel level) {
        TownStorage.absorbNotesIntoTreasury(level, town);
        town.treasuryYuan = 0;
    }

    private void givePlayerNotes(ServerPlayer player, int yuan) {
        clearPlayerNotes(player);
        for (ItemStack stack : Banknotes.compose(yuan)) {
            check(player.getInventory().add(stack), "inventory full while giving notes");
        }
    }

    private void clearPlayerNotes(ServerPlayer player) {
        var inventory = player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            if (Banknotes.isMoney(inventory.getItem(i))) {
                inventory.setItem(i, ItemStack.EMPTY);
            }
        }
        inventory.setChanged();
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

    private BuildingInstance place(ServerLevel level, int x, int z) {
        BuildingType type = CivitasData.resolveBuilding(town, "police_station");
        check(type != null, "police blueprint missing");
        BuildingInstance b = new BuildingInstance(UUID.randomUUID(), type.id(), x, town.center.getY(), z, 0, BuildingStatus.COMPLETE);
        b.level = 1;
        b.totalSteps = type.buildSteps(1).size();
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
