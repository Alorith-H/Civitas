package com.civitas;

import com.civitas.town.Member;
import com.civitas.town.Town;
import com.civitas.town.TownChronicle;
import com.civitas.town.TownManager;
import com.civitas.town.TownRoles;
import com.civitas.town.TownSavedData;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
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
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * R107 isolated NEW smoke: mayor officer appointment, officer vs mayor actions,
 * invalid appointment rejection, and save/reload of persisted officer roles.
 * No second client exists, so the officer is a registered member UUID and
 * officer actions are exercised by temporarily treating the live player as that officer.
 */
@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class TownRolesSmoke {
    private static final String OFFICER_NAME = "候选官员";
    private static final UUID OFFICER_ID = UUID.fromString("00000000-0000-4000-8000-00000000a107");
    private final String run = System.getProperty("civitas.smoke");
    private final String resume = System.getProperty("civitas.resume");
    private final String world = "TownRolesAi-" + (resume == null ? run : resume);
    private boolean started;
    private boolean finished;
    private int ticks;
    private int phase;
    private int phaseTick;
    private final StringBuilder trace = new StringBuilder();
    private final List<String> chat = new CopyOnWriteArrayList<>();
    private Town town;
    private boolean restartCommandsSent;
    private UUID savedMayor;
    private Member savedMayorMember;

    public TownRolesSmoke() {
        if (run == null || !UUID.fromString(run).toString().equals(run)
                || !"town-roles".equals(System.getProperty("civitas.smokeScenario", ""))) {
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
            prepareWorld(server, level);
            phaseTick++;
            switch (phase) {
                case 0 -> {
                    if (ticks < 20) return;
                    if (town == null) {
                        TownManager.foundTown(player, player.blockPosition(), "TownRolesSmoke");
                        town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
                    }
                    check(town != null, "town missing");
                    town.immigrationEnabled = false;
                    Member officer = new Member(OFFICER_ID, OFFICER_NAME, Member.Role.CITIZEN);
                    officer.joinedAt = level.getGameTime();
                    town.members.put(OFFICER_ID, officer);
                    next();
                }
                case 1 -> {
                    chat.clear();
                    command(server, player, "civitas role");
                    next();
                }
                case 2 -> {
                    if (phaseTick < 8) return;
                    check(chatHas("你的身份：镇长") || chatHas("身份：镇长"), "mayor role missing, chat=" + chat);
                    checkRoleSnapshot(player, TownRoles.Kind.MAYOR, true, true);
                    int officers = officerCount();
                    int chronicle = town.chronicle.size();
                    command(server, player, "civitas role officer add 不存在的人");
                    command(server, player, "civitas role officer add " + player.getName().getString());
                    check(officerCount() == officers, "invalid appointment mutated officers");
                    check(town.chronicle.size() == chronicle, "invalid appointment wrote chronicle");
                    command(server, player, "civitas role officer add " + OFFICER_NAME);
                    check(town.members.get(OFFICER_ID).role == Member.Role.OFFICIAL, "officer not appointed");
                    command(server, player, "civitas role officer add " + OFFICER_NAME);
                    check(town.members.get(OFFICER_ID).role == Member.Role.OFFICIAL, "duplicate appointment mutated");
                    check(countText("任命官员 " + OFFICER_NAME) == 1, "appointment chronicle count");
                    next();
                }
                case 3 -> {
                    asOfficer(player);
                    checkRoleSnapshot(player, TownRoles.Kind.OFFICER, true, true);
                    boolean immigration = town.immigrationEnabled;
                    int tax = town.marketTaxPercent;
                    boolean gathering = town.gatheringEnabled;
                    command(server, player, "civitas social immigration on");
                    check(town.immigrationEnabled != immigration, "officer immigration toggle failed");
                    command(server, player, "civitas finance tax 11");
                    command(server, player, "civitas decree gathering off");
                    command(server, player, "civitas role officer add " + OFFICER_NAME);
                    check(town.marketTaxPercent == tax, "officer mutated tax");
                    check(town.gatheringEnabled == gathering, "officer mutated decree");
                    Member actor = town.members.get(player.getUUID());
                    actor.role = Member.Role.CITIZEN;
                    checkRoleSnapshot(player, TownRoles.Kind.MEMBER, true, false);
                    town.members.remove(player.getUUID());
                    try {
                        checkRoleSnapshot(player, TownRoles.Kind.VISITOR, false, false);
                    } finally {
                        restoreMayor(player);
                    }
                    command(server, player, "civitas social immigration off");
                    next();
                }
                case 4 -> {
                    command(server, player, "civitas role officer remove " + OFFICER_NAME);
                    check(town.members.get(OFFICER_ID).role == Member.Role.CITIZEN, "officer not removed");
                    check(!TownRoles.isManager(town, OFFICER_ID), "removed officer still manager");
                    check(countText("罢免官员 " + OFFICER_NAME) == 1, "removal chronicle count");
                    command(server, player, "civitas role officer remove " + OFFICER_NAME);
                    check(town.members.get(OFFICER_ID).role == Member.Role.CITIZEN, "second removal mutated");
                    command(server, player, "civitas role officer add " + OFFICER_NAME);
                    check(town.members.get(OFFICER_ID).role == Member.Role.OFFICIAL, "officer not reappointed for save");
                    next();
                }
                case 5 -> {
                    chat.clear();
                    command(server, player, "civitas role");
                    next();
                }
                case 6 -> {
                    if (phaseTick < 8) return;
                    check(chatHas(OFFICER_NAME), "role list missing officer, chat=" + chat);
                    String saved = town.id + "\n" + OFFICER_ID + "\n" + town.chronicle.size() + "\n";
                    Files.writeString(Path.of("townroles-" + run + ".txt"), saved);
                    TownSavedData.saveNow(server);
                    finish("PASS TOWN-ROLES STOP tick=" + ticks
                            + " officer=1 appointed=1 removed=1 chronicle=" + town.chronicle.size()
                            + " restart fixture ready " + run + "\n" + trace);
                }
                default -> { }
            }
        } catch (Throwable t) {
            restoreMayor(server.getPlayerList().getPlayers().isEmpty()
                    ? null : server.getPlayerList().getPlayers().getFirst());
            Civitas.LOGGER.error("Town roles smoke failed", t);
            finish("FAIL TOWN-ROLES phase=" + phase + " " + t + "\n" + trace);
        }
    }

    private void restart(net.minecraft.server.MinecraftServer server, ServerLevel level, ServerPlayer player)
            throws Exception {
        if (ticks < 5) return;
        List<String> lines = Files.readAllLines(Path.of("townroles-" + resume + ".txt"));
        Town restored = TownSavedData.get(server).byId(UUID.fromString(lines.get(0).trim()));
        check(restored != null, "town missing after restart");
        town = restored;
        UUID officerId = UUID.fromString(lines.get(1).trim());
        int savedChronicle = Integer.parseInt(lines.get(2).trim());
        prepareWorld(server, level);
        if (ticks < 20) return;
        check(town.members.get(officerId) != null, "officer member missing after restart");
        check(town.members.get(officerId).role == Member.Role.OFFICIAL, "officer role drifted");
        check(TownRoles.of(town, officerId) == TownRoles.Kind.OFFICER, "officer kind drifted");
        check(TownRoles.of(town, player.getUUID()) == TownRoles.Kind.MAYOR, "mayor kind drifted");
        checkRoleSnapshot(player, TownRoles.Kind.MAYOR, true, true);
        check(town.chronicle.size() == savedChronicle, "reload chronicle size "
                + savedChronicle + " -> " + town.chronicle.size());
        check(countText("任命官员 " + OFFICER_NAME) == 2, "reload appointment chronicle");
        check(countText("罢免官员 " + OFFICER_NAME) == 1, "reload removal chronicle");
        if (!restartCommandsSent) {
            chat.clear();
            command(server, player, "civitas role");
            restartCommandsSent = true;
            return;
        }
        if (ticks < 40) return;
        check(chatHas(OFFICER_NAME), "reload role list missing officer, chat=" + chat);
        check(town.chronicle.size() == savedChronicle, "reload commands duplicated chronicle");
        finish("PASS TOWN-ROLES RESTART tick=" + ticks
                + " officer=1 chronicle=" + town.chronicle.size() + "\n" + trace);
    }

    private void checkRoleSnapshot(ServerPlayer player, TownRoles.Kind kind, boolean member, boolean manager) {
        var snapshot = TownManager.createSnapshot(player, town);
        check(snapshot.getString("role").equals(TownRoles.display(kind)), "snapshot role " + kind);
        check(snapshot.getBoolean("member") == member, "snapshot membership " + kind);
        check(snapshot.getBoolean("canManage") == manager, "snapshot management " + kind);
        for (String key : List.of("treasuryYuan", "wagesPaid", "citizens", "members", "marketOrders")) {
            check(snapshot.contains(key) == member, "snapshot access " + kind + " " + key);
        }
        note("SNAPSHOT " + kind + " member=" + member + " manager=" + manager);
    }

    private void asOfficer(ServerPlayer player) {
        savedMayor = town.founder;
        savedMayorMember = town.members.get(player.getUUID());
        town.founder = OFFICER_ID;
        Member live = town.members.get(player.getUUID());
        if (live != null) {
            live.role = Member.Role.OFFICIAL;
        }
        check(TownRoles.of(town, player.getUUID()) == TownRoles.Kind.OFFICER, "live player not officer");
    }

    private void restoreMayor(ServerPlayer player) {
        if (town == null) {
            return;
        }
        if (savedMayor != null) {
            town.founder = savedMayor;
        }
        if (player != null && savedMayorMember != null) {
            savedMayorMember.role = Member.Role.FOUNDER;
            town.members.put(player.getUUID(), savedMayorMember);
        }
    }

    private int officerCount() {
        return TownRoles.officers(town).size();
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

    private void prepareWorld(net.minecraft.server.MinecraftServer server, ServerLevel level) {
        server.setDifficulty(Difficulty.PEACEFUL, true);
        level.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(false, server);
        level.getGameRules().getRule(GameRules.RULE_DAYLIGHT).set(false, server);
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
