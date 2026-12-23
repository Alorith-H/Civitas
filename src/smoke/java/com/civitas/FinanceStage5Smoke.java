package com.civitas;

import com.civitas.data.BuildingType;
import com.civitas.data.CivitasData;
import com.civitas.entity.CitizenEntity;
import com.civitas.town.Banknotes;
import com.civitas.town.BuildingInstance;
import com.civitas.town.BuildingStatus;
import com.civitas.town.CitizenRecord;
import com.civitas.town.MarketManager;
import com.civitas.town.PoliceDuty;
import com.civitas.town.Town;
import com.civitas.town.TownEconomy;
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
 * R95 isolated NEW smoke: Stage 5 Step 5 wrap-up covering live 10% market tax,
 * budget=0 rejection, payroll/arrears priority, donation reputation, limited
 * relief, and save/reload conservation.
 */
@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class FinanceStage5Smoke {
    private static final long WAGE_PERIOD = 24000L;
    private static final int POLICE_WAGE = 180;
    private static final int MARKET_FLOAT = 50;
    private static final int PLAYER_WHEAT = 12;
    private static final int WAREHOUSE_WHEAT = 8;
    private static final int DONATION = 200;
    private static final int RELIEF = 20;
    private static final String OFFICER = "财政警员候选";
    private static final String NEEDY = "财政救济对象";
    private static final String WHEAT = "minecraft:wheat";
    private final String run = System.getProperty("civitas.smoke");
    private final String resume = System.getProperty("civitas.resume");
    private final String world = "FinanceStage5Ai-" + (resume == null ? run : resume);
    private boolean started;
    private boolean finished;
    private int ticks;
    private int phase;
    private int phaseTick;
    private boolean freezeWages = true;
    private final StringBuilder trace = new StringBuilder();
    private final List<String> chat = new CopyOnWriteArrayList<>();
    private Town town;
    private BuildingInstance warehouse;
    private BuildingInstance market;
    private BuildingInstance station;
    private UUID officerId;
    private UUID needyId;
    private int sellTax;
    private int sellNet;
    private int officerSavingsBeforePay;
    private long wageExpenseBeforePay;

    public FinanceStage5Smoke() {
        if (run == null || !UUID.fromString(run).toString().equals(run)
                || !"finance-stage5".equals(System.getProperty("civitas.smokeScenario", ""))) return;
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
            keepNeedyUnemployed();
            prepareWorld(server, level);
            clearHostiles(level);
            phaseTick++;
            switch (phase) {
                case 0 -> {
                    if (ticks < 20) return;
                    if (town == null) {
                        TownManager.foundTown(player, player.blockPosition(), "FinanceStage5Smoke");
                        town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
                    }
                    check(town != null, "town missing");
                    prepareWorld(server, level);
                    spawn(level, OFFICER, 4, 0);
                    spawn(level, NEEDY, 6, 0);
                    next();
                }
                case 1 -> {
                    if (phaseTick < 40) return;
                    warehouse = placeCompleted(level, town, "warehouse",
                            town.center.getX() - 42, town.center.getZ() - 8);
                    market = placeCompleted(level, town, "market",
                            town.center.getX() + 4, town.center.getZ() - 8);
                    station = placeStation(level, town.center.getX() + 30, town.center.getZ());
                    TownStorage.ensureContainers(level, town, warehouse);
                    TownStorage.ensureContainers(level, town, market);
                    warehouse.containersReady = true;
                    market.containersReady = true;
                    check(town.warehouse() != null && warehouse.isOperational(), "warehouse not operational");
                    check(town.market() != null && market.isOperational(), "market not operational");
                    check(PoliceDuty.isEnabled(level, station), "station not enabled");
                    check(!TownStorage.warehouseContainers(level, town).isEmpty(), "warehouse has no containers");
                    check(!TownStorage.marketContainers(level, town).isEmpty(), "market has no containers");
                    next();
                }
                case 2 -> {
                    if (phaseTick < 400) return;
                    check(policeCount() == 1, "expected 1 officer, got " + policeCount());
                    CitizenRecord officer = officers().getFirst();
                    officerId = officer.entityId;
                    check(PoliceDuty.onDuty(officer), "officer not on duty");
                    check(TownEconomy.jobWage(PoliceDuty.POLICE_JOB) == POLICE_WAGE, "police wage is not 180");
                    CitizenRecord needy = find(NEEDY);
                    check(needy != null, "needy citizen missing");
                    needyId = needy.entityId;
                    discardOthers(level, officerId, needyId);
                    officer.jobId = PoliceDuty.POLICE_JOB;
                    needy.jobId = "";
                    setSavings(level, officer, 0);
                    setSavings(level, needy, 0);
                    seedWarehouseWheat(level);
                    seedMarketNotes(level);
                    clearInventory(player);
                    check(player.getInventory().add(new ItemStack(Items.WHEAT, PLAYER_WHEAT)), "seed wheat");
                    freezeTreasury(level, 0);
                    check(town.marketTaxPercent == 5, "default tax " + town.marketTaxPercent);
                    check(town.reputationOf(player.getUUID()) == 0L, "starting reputation");
                    check(town.procurementBudget == -1 && town.reliefBudget == -1, "default budgets not unlimited");
                    next();
                }
                case 3 -> {
                    command(server, player, "civitas finance tax 10");
                    check(town.marketTaxPercent == 10, "tax not updated " + town.marketTaxPercent);
                    BlockPos core = market.corePos();
                    player.teleportTo(core.getX() + 0.5, core.getY(), core.getZ() + 0.5);
                    int price = MarketManager.price(level, town, WHEAT);
                    int gross = price;
                    sellTax = Math.max(1, (gross * 10 + 99) / 100);
                    sellNet = gross - sellTax;
                    int notesBefore = playerNotes(player);
                    int marketNotesBefore = Banknotes.valueIn(TownStorage.marketContainers(level, town));
                    int treasuryBefore = town.treasuryYuan;
                    long taxBefore = town.taxCollected;
                    int wheatBefore = playerWheat(player);
                    command(server, player, "civitas market sell wheat");
                    check(playerWheat(player) == wheatBefore - 1, "player wheat after sell " + playerWheat(player));
                    check(MarketManager.stock(level, town, WHEAT) >= 1, "market wheat after sell");
                    check(playerNotes(player) == notesBefore + sellNet,
                            "seller net " + playerNotes(player) + " expected " + (notesBefore + sellNet));
                    check(Banknotes.valueIn(TownStorage.marketContainers(level, town)) == marketNotesBefore - gross,
                            "market notes after sell");
                    check(town.taxCollected == taxBefore + sellTax, "taxCollected " + town.taxCollected);
                    check(town.treasuryYuan == treasuryBefore + sellTax, "treasury after tax " + town.treasuryYuan);
                    check(town.marketTaxPercent == 10, "tax drifted after sell");
                    note("SELL price=" + price + " tax=" + sellTax + " net=" + sellNet
                            + " taxCollected=" + town.taxCollected + " treasury=" + town.treasuryYuan);
                    next();
                }
                case 4 -> {
                    command(server, player, "civitas finance budget procurement 0");
                    command(server, player, "civitas finance budget relief 40");
                    check(town.procurementBudget == 0, "procurement budget " + town.procurementBudget);
                    check(town.reliefBudget == 40, "relief budget " + town.reliefBudget);
                    freezeTreasury(level, 50);
                    Snapshot before = snapshot(level, player);
                    command(server, player, "civitas finance procure minecraft:wheat 1 4");
                    assertUnchanged(level, player, before, "budget=0 procure mutated state");
                    check(town.procurementBudget == 0, "procurement budget drifted after reject");
                    note("BUDGET0 procure rejected treasury=" + town.treasuryYuan);
                    next();
                }
                case 5 -> {
                    if (phaseTick < 8) return;
                    check(chat.stream().anyMatch(line -> line.contains("采购预算不足")),
                            "budget=0 procure was not rejected by budget, chat=" + chat);
                    next();
                }
                case 6 -> {
                    CitizenRecord officer = town.citizens.get(officerId);
                    officerSavingsBeforePay = officer.savings;
                    wageExpenseBeforePay = town.wageExpense;
                    freezeTreasury(level, POLICE_WAGE);
                    freezeWages = false;
                    long nextSlot = Banknotes.wageSlot(level.getDayTime()) + 1;
                    level.setDayTime(nextSlot * WAGE_PERIOD);
                    note("PAYROLL slot=" + nextSlot + " treasury=" + town.treasuryYuan
                            + " procurementBudget=" + town.procurementBudget);
                    next();
                }
                case 7 -> {
                    if (town.lastWageDay != Banknotes.wageSlot(level.getDayTime()) && phaseTick < 80) return;
                    CitizenRecord officer = town.citizens.get(officerId);
                    check(officer.savings == officerSavingsBeforePay + POLICE_WAGE,
                            "officer savings after payroll " + officer.savings);
                    check(officer.wageArrears == 0, "officer arrears after payroll " + officer.wageArrears);
                    check(town.treasuryYuan == 0, "treasury after payroll " + town.treasuryYuan);
                    check(town.wageExpense == wageExpenseBeforePay + POLICE_WAGE,
                            "wageExpense after payroll " + town.wageExpense);
                    check(town.procurementBudget == 0 && town.reliefBudget == 40, "budgets blocked payroll");
                    freezeTreasury(level, 0);
                    long nextSlot = Banknotes.wageSlot(level.getDayTime()) + 1;
                    level.setDayTime(nextSlot * WAGE_PERIOD);
                    note("ARREARS slot=" + nextSlot);
                    next();
                }
                case 8 -> {
                    if (town.lastWageDay != Banknotes.wageSlot(level.getDayTime()) && phaseTick < 80) return;
                    CitizenRecord officer = town.citizens.get(officerId);
                    check(officer.wageArrears == POLICE_WAGE, "officer arrears " + officer.wageArrears);
                    check(officer.savings == officerSavingsBeforePay + POLICE_WAGE, "officer savings changed on arrears");
                    check(town.citizens.get(needyId).wageArrears == 0, "needy accrued wages");
                    check(town.totalWageArrears() == POLICE_WAGE, "town arrears " + town.totalWageArrears());
                    check(town.treasuryYuan == 0, "treasury during arrears " + town.treasuryYuan);
                    check(town.procurementBudget == 0 && town.reliefBudget == 40, "budgets blocked arrears accrual");
                    freezeWages = true;
                    givePlayerNotes(player, DONATION);
                    Snapshot before = snapshot(level, player);
                    command(server, player, "civitas finance donate 0");
                    command(server, player, "civitas finance donate 500");
                    assertUnchanged(level, player, before, "rejected donate mutated state");
                    check(town.reputationOf(player.getUUID()) == 0L, "rejected donate granted reputation");
                    command(server, player, "civitas finance donate " + DONATION);
                    check(town.donationIncome == DONATION, "donationIncome " + town.donationIncome);
                    check(town.treasuryYuan == DONATION, "treasury after donate " + town.treasuryYuan);
                    check(town.reputationOf(player.getUUID()) == 20L, "reputation after donate "
                            + town.reputationOf(player.getUUID()));
                    freezeWages = false;
                    note("DONATE treasury=" + town.treasuryYuan + " reputation=20 donationIncome=" + town.donationIncome);
                    next();
                }
                case 9 -> {
                    CitizenRecord officer = town.citizens.get(officerId);
                    if ((officer.wageArrears != 0 || town.treasuryYuan != DONATION - POLICE_WAGE) && phaseTick < 80) {
                        return;
                    }
                    check(officer.wageArrears == 0, "arrears not settled " + officer.wageArrears);
                    check(officer.savings == officerSavingsBeforePay + POLICE_WAGE * 2,
                            "officer savings after back-pay " + officer.savings);
                    check(town.treasuryYuan == DONATION - POLICE_WAGE, "treasury after back-pay " + town.treasuryYuan);
                    check(town.wageExpense == wageExpenseBeforePay + POLICE_WAGE * 2,
                            "wageExpense after back-pay " + town.wageExpense);
                    check(town.procurementBudget == 0 && town.reliefBudget == 40, "budgets blocked back-pay");
                    check(town.reputationOf(player.getUUID()) == 20L, "reputation drifted before relief");
                    command(server, player, "civitas finance relief \"" + NEEDY + "\" " + RELIEF);
                    CitizenRecord needy = town.citizens.get(needyId);
                    check(needy.savings == RELIEF, "needy savings after relief " + needy.savings);
                    check(town.reliefExpense == RELIEF, "reliefExpense " + town.reliefExpense);
                    check(town.reliefBudget == 20, "remaining relief budget " + town.reliefBudget);
                    check(town.treasuryYuan == DONATION - POLICE_WAGE - RELIEF,
                            "treasury after relief " + town.treasuryYuan);
                    Snapshot before = snapshot(level, player);
                    command(server, player, "civitas finance relief \"" + NEEDY + "\" " + RELIEF);
                    assertUnchanged(level, player, before, "cooldown relief mutated state");
                    check(drops(level) == 0, "stage5 operations dropped items");
                    chat.clear();
                    command(server, player, "civitas finance");
                    next();
                }
                case 10 -> {
                    if (phaseTick < 8) return;
                    check(chat.stream().anyMatch(line -> line.contains("税率 10%")),
                            "finance chat missing tax 10%, chat=" + chat);
                    check(chat.stream().anyMatch(line -> line.contains("我的声望 20")),
                            "finance chat missing reputation, chat=" + chat);
                    check(chat.stream().anyMatch(line -> line.contains("采购预算 0 元")),
                            "finance chat missing procurement budget 0, chat=" + chat);
                    check(chat.stream().anyMatch(line -> line.contains("救济预算 20 元")),
                            "finance chat missing relief budget, chat=" + chat);
                    CitizenRecord officer = town.citizens.get(officerId);
                    CitizenRecord needy = town.citizens.get(needyId);
                    String saved = town.id + "\n" + warehouse.id + "\n" + market.id + "\n" + station.id + "\n"
                            + officerId + "\n" + needyId + "\n"
                            + town.marketTaxPercent + "\n" + town.taxCollected + "\n"
                            + town.donationIncome + "\n" + town.wageExpense + "\n"
                            + officer.wageArrears + "\n" + town.reliefExpense + "\n"
                            + town.procurementBudget + "\n" + town.reliefBudget + "\n"
                            + town.reputationOf(player.getUUID()) + "\n" + town.treasuryYuan + "\n"
                            + officer.savings + "\n" + needy.savings + "\n"
                            + playerNotes(player) + "\n";
                    Files.writeString(Path.of("financestage5-" + run + ".txt"), saved);
                    TownSavedData.saveNow(server);
                    note("SAVE " + saved.replace('\n', '|'));
                    finish("PASS FINANCE-STAGE5 STOP tick=" + ticks + " restart fixture ready " + run + "\n" + trace);
                }
                default -> { }
            }
        } catch (Throwable t) {
            Civitas.LOGGER.error("Finance stage5 smoke failed", t);
            finish("FAIL FINANCE-STAGE5 phase=" + phase + " " + t + "\n" + trace);
        }
    }

    private void restart(net.minecraft.server.MinecraftServer server, ServerLevel level, ServerPlayer player) throws Exception {
        if (ticks < 5) return;
        prepareWorld(server, level);
        freezeWages = true;
        List<String> lines = Files.readAllLines(Path.of("financestage5-" + resume + ".txt"));
        Town restored = TownSavedData.get(server).byId(UUID.fromString(lines.get(0).trim()));
        check(restored != null, "town missing after restart");
        town = restored;
        warehouse = restored.buildings.get(UUID.fromString(lines.get(1).trim()));
        market = restored.buildings.get(UUID.fromString(lines.get(2).trim()));
        station = restored.buildings.get(UUID.fromString(lines.get(3).trim()));
        check(warehouse != null && warehouse.isOperational(), "warehouse missing after restart");
        check(market != null && market.isOperational(), "market missing after restart");
        check(station != null, "station missing after restart");
        officerId = UUID.fromString(lines.get(4).trim());
        needyId = UUID.fromString(lines.get(5).trim());
        CitizenRecord officer = restored.citizens.get(officerId);
        CitizenRecord needy = restored.citizens.get(needyId);
        check(officer != null && needy != null, "citizens missing after restart");
        int tax = Integer.parseInt(lines.get(6).trim());
        long taxCollected = Long.parseLong(lines.get(7).trim());
        long donationIncome = Long.parseLong(lines.get(8).trim());
        long wageExpense = Long.parseLong(lines.get(9).trim());
        int arrears = Integer.parseInt(lines.get(10).trim());
        long reliefExpense = Long.parseLong(lines.get(11).trim());
        int procurementBudget = Integer.parseInt(lines.get(12).trim());
        int reliefBudget = Integer.parseInt(lines.get(13).trim());
        long reputation = Long.parseLong(lines.get(14).trim());
        int treasury = Integer.parseInt(lines.get(15).trim());
        int officerSavings = Integer.parseInt(lines.get(16).trim());
        int needySavings = Integer.parseInt(lines.get(17).trim());
        int notes = Integer.parseInt(lines.get(18).trim());
        if (ticks == 5) {
            note("RESTART tax=" + town.marketTaxPercent + " taxCollected=" + town.taxCollected
                    + " donationIncome=" + town.donationIncome + " wageExpense=" + town.wageExpense
                    + " arrears=" + officer.wageArrears + " reliefExpense=" + town.reliefExpense
                    + " procurementBudget=" + town.procurementBudget + " reliefBudget=" + town.reliefBudget
                    + " reputation=" + town.reputationOf(player.getUUID()) + " treasury=" + town.treasuryYuan
                    + " officerSavings=" + officer.savings + " needySavings=" + needy.savings);
        }
        if (ticks < 20) return;
        check(town.marketTaxPercent == tax && tax == 10, "tax changed after restart");
        check(town.taxCollected == taxCollected, "taxCollected changed after restart");
        check(town.donationIncome == donationIncome && donationIncome == DONATION, "donationIncome changed after restart");
        check(town.wageExpense == wageExpense, "wageExpense changed after restart");
        check(officer.wageArrears == arrears && arrears == 0, "arrears changed after restart");
        check(town.reliefExpense == reliefExpense && reliefExpense == RELIEF, "reliefExpense changed after restart");
        check(town.procurementBudget == procurementBudget && procurementBudget == 0,
                "procurementBudget changed after restart");
        check(town.reliefBudget == reliefBudget && reliefBudget == 20, "reliefBudget changed after restart");
        check(town.reputationOf(player.getUUID()) == reputation && reputation == 20L,
                "reputation changed after restart");
        check(town.treasuryYuan == treasury, "treasury changed after restart");
        check(officer.savings == officerSavings, "officer savings changed after restart");
        check(needy.savings == needySavings && needySavings == RELIEF, "needy savings changed after restart");
        check(playerNotes(player) == notes, "notes changed after restart");
        command(server, player, "civitas finance");
        finish("PASS FINANCE-STAGE5 RESTART tick=" + ticks + " tax=" + town.marketTaxPercent
                + " taxCollected=" + town.taxCollected + " donationIncome=" + town.donationIncome
                + " wageExpense=" + town.wageExpense + " arrears=" + officer.wageArrears
                + " reliefExpense=" + town.reliefExpense + " procurementBudget=" + town.procurementBudget
                + " reliefBudget=" + town.reliefBudget + " reputation=" + town.reputationOf(player.getUUID())
                + " treasury=" + town.treasuryYuan + " officerSavings=" + officer.savings
                + " needySavings=" + needy.savings + "\n" + trace);
    }

    private Snapshot snapshot(ServerLevel level, ServerPlayer player) {
        CitizenRecord officer = officerId == null ? null : town.citizens.get(officerId);
        CitizenRecord needy = needyId == null ? null : town.citizens.get(needyId);
        return new Snapshot(town.marketTaxPercent, town.taxCollected, town.donationIncome, town.wageExpense,
                town.reliefExpense, town.procurementBudget, town.reliefBudget, town.reputationOf(player.getUUID()),
                town.treasuryYuan, playerWheat(player), warehouseWheat(level), playerNotes(player),
                officer == null ? -1 : officer.savings, officer == null ? -1 : officer.wageArrears,
                needy == null ? -1 : needy.savings, drops(level));
    }

    private void assertUnchanged(ServerLevel level, ServerPlayer player, Snapshot before, String message) {
        Snapshot now = snapshot(level, player);
        check(now.tax == before.tax, message + " tax " + now.tax);
        check(now.taxCollected == before.taxCollected, message + " taxCollected");
        check(now.donationIncome == before.donationIncome, message + " donationIncome");
        check(now.wageExpense == before.wageExpense, message + " wageExpense");
        check(now.reliefExpense == before.reliefExpense, message + " reliefExpense");
        check(now.procurementBudget == before.procurementBudget, message + " procurementBudget");
        check(now.reliefBudget == before.reliefBudget, message + " reliefBudget");
        check(now.reputation == before.reputation, message + " reputation " + now.reputation);
        check(now.treasury == before.treasury, message + " treasury " + now.treasury);
        check(now.playerWheat == before.playerWheat, message + " player wheat " + now.playerWheat);
        check(now.warehouseWheat == before.warehouseWheat, message + " warehouse wheat " + now.warehouseWheat);
        check(now.notes == before.notes, message + " notes " + now.notes);
        check(now.officerSavings == before.officerSavings, message + " officer savings");
        check(now.officerArrears == before.officerArrears, message + " officer arrears");
        check(now.needySavings == before.needySavings, message + " needy savings");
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

    private BuildingInstance placeStation(ServerLevel level, int x, int z) {
        BuildingType type = CivitasData.resolveBuilding(town, "police_station");
        check(type != null, "police blueprint missing");
        BuildingInstance building = new BuildingInstance(UUID.randomUUID(), type.id(), x, town.center.getY(), z,
                0, BuildingStatus.COMPLETE);
        building.level = 1;
        building.totalSteps = type.buildSteps(1).size();
        TownStructures.placeInstant(level, building);
        building.status = BuildingStatus.COMPLETE;
        town.buildings.put(building.id, building);
        return building;
    }

    private void keepNeedyUnemployed() {
        if (town == null || needyId == null) {
            return;
        }
        CitizenRecord needy = town.citizens.get(needyId);
        if (needy != null) {
            needy.jobId = "";
        }
    }

    private void discardOthers(ServerLevel level, UUID keepOfficer, UUID keepNeedy) {
        for (var record : new ArrayList<>(town.citizens.values())) {
            if (keepOfficer.equals(record.entityId) || keepNeedy.equals(record.entityId)) {
                continue;
            }
            var entity = level.getEntity(record.entityId);
            if (entity != null) {
                entity.discard();
            }
            town.citizens.remove(record.entityId);
        }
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

    private List<CitizenRecord> officers() {
        List<CitizenRecord> list = new ArrayList<>();
        for (CitizenRecord r : town.aliveCitizens()) if (PoliceDuty.isPolice(r)) list.add(r);
        return list;
    }

    private int policeCount() { return officers().size(); }

    private void seedWarehouseWheat(ServerLevel level) {
        check(TownStorage.insert(TownStorage.warehouseContainers(level, town),
                new ItemStack(Items.WHEAT, WAREHOUSE_WHEAT)) == 0, "seed warehouse wheat");
    }

    private void seedMarketNotes(ServerLevel level) {
        List<net.minecraft.world.Container> containers = TownStorage.marketContainers(level, town);
        for (ItemStack stack : Banknotes.compose(MARKET_FLOAT)) {
            check(TownStorage.insert(containers, stack) == 0, "seed market notes");
        }
        check(Banknotes.valueIn(containers) == MARKET_FLOAT, "market float " + Banknotes.valueIn(containers));
    }

    private void clearInventory(ServerPlayer player) {
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            player.getInventory().setItem(i, ItemStack.EMPTY);
        }
    }

    private void givePlayerNotes(ServerPlayer player, int yuan) {
        for (ItemStack stack : Banknotes.compose(yuan)) {
            check(player.getInventory().add(stack), "inventory full while giving notes");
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
        if (freezeWages) {
            level.setDayTime(1000L + slot * WAGE_PERIOD);
        }
        level.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(false, server);
        level.getGameRules().getRule(GameRules.RULE_DAYLIGHT).set(false, server);
        if (town != null) {
            town.lastMigrationTick = level.getGameTime();
            if (freezeWages) {
                town.lastWageDay = slot;
            }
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

    private record Snapshot(int tax, long taxCollected, long donationIncome, long wageExpense, long reliefExpense,
                            int procurementBudget, int reliefBudget, long reputation, int treasury, int playerWheat,
                            int warehouseWheat, int notes, int officerSavings, int officerArrears, int needySavings,
                            int drops) { }
}
