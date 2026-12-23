package com.civitas;

import com.civitas.entity.CitizenEntity;
import com.civitas.town.Banknotes;
import com.civitas.town.CitizenRecord;
import com.civitas.town.Town;
import com.civitas.town.TownManager;
import com.civitas.town.TownSavedData;
import com.civitas.town.TownStorage;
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
 * R92 isolated NEW smoke: mayor-only limited relief from real treasury,
 * poverty and cap rejections, persisted per-citizen cooldown, and save/reload
 * that cannot bypass lastReliefTick.
 */
@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class FinanceReliefSmoke {
    private static final long WAGE_PERIOD = 24000L;
    private static final int TREASURY = 200;
    private static final int GRANT = 60;
    private static final String NEEDY = "救济对象";
    private static final String WEALTHY = "富裕对照";
    private final String run = System.getProperty("civitas.smoke");
    private final String resume = System.getProperty("civitas.resume");
    private final String world = "FinanceReliefAi-" + (resume == null ? run : resume);
    private boolean started;
    private boolean finished;
    private int ticks;
    private int phase;
    private int phaseTick;
    private final StringBuilder trace = new StringBuilder();
    private final List<String> chat = new CopyOnWriteArrayList<>();
    private Town town;
    private UUID needyId;
    private UUID wealthyId;

    public FinanceReliefSmoke() {
        if (run == null || !UUID.fromString(run).toString().equals(run)
                || !"finance-relief".equals(System.getProperty("civitas.smokeScenario", ""))) return;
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
                        TownManager.foundTown(player, player.blockPosition(), "FinanceReliefSmoke");
                        town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
                    }
                    check(town != null, "town missing");
                    prepareWorld(server, level);
                    spawn(level, NEEDY, 4, 0);
                    spawn(level, WEALTHY, 6, 150);
                    next();
                }
                case 1 -> {
                    if (phaseTick < 40) return;
                    CitizenRecord needy = find(NEEDY);
                    CitizenRecord wealthy = find(WEALTHY);
                    check(needy != null && wealthy != null, "spawned citizens missing");
                    needyId = needy.entityId;
                    wealthyId = wealthy.entityId;
                    setSavings(level, needy, 0);
                    setSavings(level, wealthy, 150);
                    freezeTreasury(level, TREASURY);
                    check(needy.savings == 0, "needy savings " + needy.savings);
                    check(wealthy.savings == 150, "wealthy savings " + wealthy.savings);
                    check(town.treasuryYuan == TREASURY, "treasury " + town.treasuryYuan);
                    check(town.reliefExpense == 0, "reliefExpense " + town.reliefExpense);
                    next();
                }
                case 2 -> {
                    Snapshot before = snapshot(level);
                    command(server, player, "civitas finance relief \"" + NEEDY + "\" 0");
                    command(server, player, "civitas finance relief \"" + NEEDY + "\" -5");
                    command(server, player, "civitas finance relief \"" + NEEDY + "\" 101");
                    command(server, player, "civitas finance relief \"不存在的人\" 60");
                    command(server, player, "civitas finance relief \"" + WEALTHY + "\" 60");
                    town.treasuryYuan = 10;
                    command(server, player, "civitas finance relief \"" + NEEDY + "\" 60");
                    town.treasuryYuan = TREASURY;
                    assertUnchanged(level, before, "rejected relief mutated state");
                    check(town.citizens.get(needyId).lastReliefTick < 0, "rejected relief wrote cooldown");
                    note("REJECT invalid/over-cap/unknown/wealthy/insufficient treasury=" + town.treasuryYuan
                            + " needy=" + town.citizens.get(needyId).savings
                            + " wealthy=" + town.citizens.get(wealthyId).savings
                            + " relief=" + town.reliefExpense);
                    next();
                }
                case 3 -> {
                    command(server, player, "civitas finance relief \"" + NEEDY + "\" " + GRANT);
                    CitizenRecord needy = town.citizens.get(needyId);
                    check(town.treasuryYuan == TREASURY - GRANT, "treasury after grant " + town.treasuryYuan);
                    check(needy.savings == GRANT, "needy savings after grant " + needy.savings);
                    check(entitySavings(level, needy) == GRANT, "entity savings after grant");
                    check(town.reliefExpense == GRANT, "reliefExpense " + town.reliefExpense);
                    check(needy.lastReliefTick >= 0, "lastReliefTick not set");
                    check(town.citizens.get(wealthyId).savings == 150, "wealthy savings drifted");
                    note("GRANT treasury=" + town.treasuryYuan + " savings=" + needy.savings
                            + " relief=" + town.reliefExpense + " lastReliefTick=" + needy.lastReliefTick);
                    next();
                }
                case 4 -> {
                    Snapshot before = snapshot(level);
                    command(server, player, "civitas finance relief \"" + NEEDY + "\" " + GRANT);
                    assertUnchanged(level, before, "cooldown relief mutated state");
                    check(town.citizens.get(needyId).lastReliefTick == before.lastReliefTick,
                            "cooldown changed lastReliefTick");
                    note("COOLDOWN rejected treasury=" + town.treasuryYuan
                            + " savings=" + town.citizens.get(needyId).savings
                            + " relief=" + town.reliefExpense);
                    chat.clear();
                    command(server, player, "civitas finance");
                    next();
                }
                case 5 -> {
                    if (phaseTick < 8) return;
                    check(chat.stream().anyMatch(line -> line.contains("累计救济") && line.contains(GRANT + " 元")),
                            "finance chat missing reliefExpense, chat=" + chat);
                    CitizenRecord needy = town.citizens.get(needyId);
                    String saved = town.id + "\n" + needyId + "\n" + wealthyId + "\n"
                            + needy.savings + "\n" + town.citizens.get(wealthyId).savings + "\n"
                            + town.treasuryYuan + "\n" + town.reliefExpense + "\n"
                            + needy.lastReliefTick + "\n";
                    Files.writeString(Path.of("financerelief-" + run + ".txt"), saved);
                    TownSavedData.saveNow(server);
                    note("SAVE " + saved.replace('\n', '|'));
                    finish("PASS FINANCE-RELIEF STOP tick=" + ticks + " restart fixture ready " + run + "\n" + trace);
                }
                default -> { }
            }
        } catch (Throwable t) {
            Civitas.LOGGER.error("Finance relief smoke failed", t);
            finish("FAIL FINANCE-RELIEF phase=" + phase + " " + t + "\n" + trace);
        }
    }

    private void restart(net.minecraft.server.MinecraftServer server, ServerLevel level, ServerPlayer player) throws Exception {
        if (ticks < 5) return;
        prepareWorld(server, level);
        List<String> lines = Files.readAllLines(Path.of("financerelief-" + resume + ".txt"));
        Town restored = TownSavedData.get(server).byId(UUID.fromString(lines.get(0).trim()));
        check(restored != null, "town missing after restart");
        town = restored;
        CitizenRecord needy = restored.citizens.get(UUID.fromString(lines.get(1).trim()));
        CitizenRecord wealthy = restored.citizens.get(UUID.fromString(lines.get(2).trim()));
        check(needy != null && wealthy != null, "citizens lost after restart");
        needyId = needy.entityId;
        wealthyId = wealthy.entityId;
        int savings = Integer.parseInt(lines.get(3).trim());
        int wealthySavings = Integer.parseInt(lines.get(4).trim());
        int treasury = Integer.parseInt(lines.get(5).trim());
        long relief = Long.parseLong(lines.get(6).trim());
        long lastReliefTick = Long.parseLong(lines.get(7).trim());
        if (ticks == 5) {
            note("RESTART savings=" + needy.savings + " treasury=" + town.treasuryYuan
                    + " relief=" + town.reliefExpense + " lastReliefTick=" + needy.lastReliefTick);
            check(needy.savings == savings, "savings changed after restart");
            check(wealthy.savings == wealthySavings, "wealthy savings changed after restart");
            check(town.treasuryYuan == treasury, "treasury changed after restart");
            check(town.reliefExpense == relief, "reliefExpense changed after restart");
            check(needy.lastReliefTick == lastReliefTick, "lastReliefTick changed after restart");
        }
        if (ticks < 20) return;
        Snapshot before = snapshot(level);
        command(server, player, "civitas finance relief \"" + NEEDY + "\" " + GRANT);
        assertUnchanged(level, before, "reload cooldown relief mutated state");
        check(needy.lastReliefTick == lastReliefTick, "reload cooldown changed lastReliefTick");
        check(needy.savings == savings, "savings drifted after restart");
        check(town.treasuryYuan == treasury, "treasury drifted after restart");
        check(town.reliefExpense == relief, "reliefExpense drifted after restart");
        command(server, player, "civitas finance");
        finish("PASS FINANCE-RELIEF RESTART tick=" + ticks + " savings=" + needy.savings
                + " treasury=" + town.treasuryYuan + " reliefExpense=" + town.reliefExpense
                + " lastReliefTick=" + needy.lastReliefTick + "\n" + trace);
    }

    private Snapshot snapshot(ServerLevel level) {
        CitizenRecord needy = town.citizens.get(needyId);
        CitizenRecord wealthy = town.citizens.get(wealthyId);
        return new Snapshot(town.treasuryYuan, town.reliefExpense, needy.savings, wealthy.savings,
                entitySavings(level, needy), entitySavings(level, wealthy), needy.lastReliefTick);
    }

    private void assertUnchanged(ServerLevel level, Snapshot before, String message) {
        Snapshot now = snapshot(level);
        check(now.treasury == before.treasury, message + " treasury " + now.treasury);
        check(now.relief == before.relief, message + " relief " + now.relief);
        check(now.needySavings == before.needySavings, message + " needy savings " + now.needySavings);
        check(now.wealthySavings == before.wealthySavings, message + " wealthy savings " + now.wealthySavings);
        check(now.needyEntity == before.needyEntity, message + " needy entity " + now.needyEntity);
        check(now.wealthyEntity == before.wealthyEntity, message + " wealthy entity " + now.wealthyEntity);
        check(now.lastReliefTick == before.lastReliefTick, message + " lastReliefTick " + now.lastReliefTick);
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

    private int entitySavings(ServerLevel level, CitizenRecord record) {
        CitizenEntity citizen = citizen(level, record);
        return citizen == null ? record.savings : citizen.savings();
    }

    private CitizenEntity citizen(ServerLevel level, CitizenRecord record) {
        Entity entity = level.getEntity(record.entityId);
        return entity instanceof CitizenEntity citizen ? citizen : null;
    }

    private void freezeTreasury(ServerLevel level, int treasury) {
        TownStorage.absorbNotesIntoTreasury(level, town);
        town.treasuryYuan = treasury;
        town.lastWageDay = Banknotes.wageSlot(level.getDayTime());
    }

    private void prepareWorld(net.minecraft.server.MinecraftServer server, ServerLevel level) {
        server.setDifficulty(Difficulty.PEACEFUL, true);
        long slot = Banknotes.wageSlot(level.getDayTime());
        level.setDayTime(1000L + slot * WAGE_PERIOD);
        level.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(false, server);
        level.getGameRules().getRule(GameRules.RULE_DAYLIGHT).set(false, server);
        if (town != null) {
            town.lastMigrationTick = level.getGameTime();
            town.lastWageDay = slot;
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

    private record Snapshot(int treasury, long relief, int needySavings, int wealthySavings,
                            int needyEntity, int wealthyEntity, long lastReliefTick) { }
}
