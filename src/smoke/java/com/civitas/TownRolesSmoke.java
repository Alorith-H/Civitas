package com.civitas;

import com.civitas.client.TownScreen;
import com.civitas.town.TownDecrees;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Button;
import net.minecraft.nbt.CompoundTag;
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
    private volatile boolean finished;
    private volatile String pendingButton;
    private record Edit(String key, String value, String button, boolean rejected) {}
    private static final List<Edit> EDITS = List.of(
            new Edit("tax", "26", "设置税率", true),
            new Edit("tax", "-1", "设置税率", true),
            new Edit("tax", "0", "设置税率", false),
            new Edit("tax", "25", "设置税率", false),
            new Edit("tax", "25", "设置税率", false),
            new Edit("procurement_budget", "-1", "设置采购预算", true),
            new Edit("procurement_budget", "0", "设置采购预算", false),
            new Edit("procurement_budget", "off", "不限", false),
            new Edit("procurement_budget", "2147483647", "设置采购预算", false),
            new Edit("relief_budget", "2147483648", "设置救济预算", true),
            new Edit("relief_budget", "0", "设置救济预算", false),
            new Edit("immigration", "on", "开启移民", false),
            new Edit("auto", "on", "开启自动审批", false),
            new Edit("gathering", "off", "关闭聚集", false),
            new Edit("curfew", "on", "开启宵禁", false),
            new Edit("relief", "off", "关闭救济", false));
    private volatile TownRoles.Kind pendingView;
    private volatile Edit pendingEdit;
    private volatile Throwable guiFailure;
    private CompoundTag sentFrom;
    private int editIndex;
    private int beforeEntries;
    private CompoundTag expected;
    private UUID proposalId;
    private int buildingCount;

    private static Button button(TownScreen screen, String label) {
        return screen.children().stream().filter(Button.class::isInstance).map(Button.class::cast)
                .filter(b -> b.active && strip(b.getMessage().getString()).equals(label))
                .findFirst().orElse(null);
    }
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
        if ((pendingView != null || pendingEdit != null) && mc.screen instanceof TownScreen screen) {
            try {
                driveDecrees(screen);
            } catch (Throwable failure) {
                guiFailure = failure;
            }
        }
        String label = pendingButton;
        if (label != null && mc.screen instanceof TownScreen screen) {
            String tab = label.endsWith("官员") ? "权限" : "提案";
            Button action = button(screen, label);
            if (action == null) {
                button(screen, tab).onPress();
                action = button(screen, label);
            }
            if (action != null) {
                action.onPress();
                pendingButton = null;
            }
        }
        if (resume == null && !started && mc.screen instanceof TitleScreen title) {
            started = true;
            var settings = new LevelSettings(world, GameType.SURVIVAL, false, Difficulty.PEACEFUL,
                    false, new GameRules(), WorldDataConfiguration.DEFAULT);
            mc.createWorldOpenFlows().createFreshLevel(world, settings, new WorldOptions(42L, false, false),
                    access -> access.registryOrThrow(net.minecraft.core.registries.Registries.WORLD_PRESET)
                            .getOrThrow(WorldPresets.FLAT).createWorldDimensions(), title);
        }
    }

    private void click(TownScreen screen, AbstractWidget widget) throws ReflectiveOperationException {
        check(widget != null, "missing decree widget");
        var field = TownScreen.class.getDeclaredField("scale");
        field.setAccessible(true);
        float scale = field.getFloat(screen);
        double x = scale * (widget.getX() + widget.getWidth() / 2.0);
        double y = scale * (widget.getY() + widget.getHeight() / 2.0);
        check(screen.mouseClicked(x, y, 0), "click failed " + widget.getMessage());
        screen.mouseReleased(x, y, 0);
    }

    private void driveDecrees(TownScreen screen) throws ReflectiveOperationException {
        var field = TownScreen.class.getDeclaredField("snapshot");
        field.setAccessible(true);
        CompoundTag snap = (CompoundTag) field.get(screen);
        TownRoles.Kind view = pendingView;
        if (view != null) {
            if (!snap.getString("role").equals(TownRoles.display(view)) || !snap.contains("openTab")) return;
            click(screen, button(screen, "权限"));
            Button entry = button(screen, "城镇法令");
            if (view == TownRoles.Kind.VISITOR) {
                check(entry == null && !snap.contains("decrees"), "visitor decree leak");
            } else {
                click(screen, entry);
                check(button(screen, "返回权限") != null && expected.equals(snap.getCompound("decrees")), "decree view");
                boolean mayor = view == TownRoles.Kind.MAYOR;
                check((button(screen, "设置税率") != null) == mayor, "tax control");
                check(screen.children().stream().filter(EditBox.class::isInstance).count() == (mayor ? 3 : 0), "inputs");
                if (!mayor) check(screen.children().size() == 12, "unexpected read-only controls");
            }
            pendingView = null;
            return;
        }
        Edit edit = pendingEdit;
        if (edit == null) return;
        if (sentFrom == null) {
            Button submit = button(screen, edit.button);
            if (edit.button.startsWith("设置")) {
                var input = screen.children().stream().filter(EditBox.class::isInstance).map(EditBox.class::cast)
                        .filter(box -> box.getY() == submit.getY()).findFirst().orElseThrow();
                click(screen, input);
                for (char ch : edit.value.toCharArray()) {
                    screen.keyPressed(ch, 0, 0);
                    screen.charTyped(ch, 0);
                }
                check(edit.value.equals(input.getValue()), "numeric shortcut intercepted");
            }
            sentFrom = snap;
            click(screen, submit);
        } else if (snap != sentFrom) {
            check(snap.getString("decreeNotice").startsWith(edit.rejected ? "修改被拒绝" : "已确认"), "GUI result " + edit);
            check(expected.equals(snap.getCompound("decrees")), "GUI readback " + edit);
            sentFrom = null;
            pendingEdit = null;
        }
    }

    private CompoundTag values() {
        CompoundTag values = new CompoundTag();
        for (String key : TownDecrees.names()) values.putString(key, TownDecrees.currentValue(town, key));
        return values;
    }

    private void view(ServerPlayer player, TownRoles.Kind kind) {
        expected = values();
        TownManager.openNearest(player, 0);
        pendingView = kind;
        next();
    }

    private void server(ServerTickEvent.Post event) {
        var server = event.getServer();
        if (finished || !world.equals(server.getWorldData().getLevelName())
                || server.getPlayerList().getPlayers().isEmpty()) {
            return;
        }
        try {
            ticks++;
            if (guiFailure != null) throw guiFailure;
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
            check(phaseTick < 300, "GUI timeout " + pendingButton);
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
                    failedRemoval(player, UUID.randomUUID().toString());
                    TownManager.openNearest(player, 0);
                    pendingButton = "任命官员";
                    next();
                }
                case 3 -> {
                    if (pendingButton != null || officerCount() != 1) return;
                    failedRemoval(player, UUID.randomUUID().toString());
                    note("GUI appointed");
                    check(town.members.get(OFFICER_ID).role == Member.Role.OFFICIAL, "officer not appointed");
                    command(server, player, "civitas role officer add " + OFFICER_NAME);
                    check(town.members.get(OFFICER_ID).role == Member.Role.OFFICIAL, "duplicate appointment mutated");
                    check(countText("任命官员 " + OFFICER_NAME) == 1, "appointment chronicle count");
                    next();
                }
                case 4 -> {
                    asOfficer(player);
                    checkRoleSnapshot(player, TownRoles.Kind.OFFICER, true, true);
                    boolean immigration = town.immigrationEnabled;
                    int tax = town.marketTaxPercent;
                    boolean gathering = town.gatheringEnabled;
                    command(server, player, "civitas social immigration on");
                    check(town.immigrationEnabled == immigration, "officer changed immigration");
                    command(server, player, "civitas finance tax 11");
                    command(server, player, "civitas decree gathering off");
                    command(server, player, "civitas role officer add " + OFFICER_NAME);
                    check(town.marketTaxPercent == tax, "officer mutated tax");
                    check(town.gatheringEnabled == gathering, "officer mutated decree");
                    check(!player.hasPermissions(2), "officer has OP permissions");
                    check(town.proposals.isEmpty(), "unexpected pending proposal");
                    buildingCount = town.buildings.size();
                    propose(player, "驳回");
                    next();
                }
                case 5 -> {
                    if (pendingButton != null || town.proposals.containsKey(proposalId)) return;
                    check(town.buildings.size() == buildingCount, "reject built a site");
                    if (phaseTick < 8) return;
                    note("GUI non-OP officer rejected");
                    propose(player, "批准");
                    next();
                }
                case 6 -> {
                    if (pendingButton != null || town.proposals.containsKey(proposalId)) return;
                    check(town.buildings.size() == buildingCount + 1, "approval missing site");
                    note("GUI non-OP officer approved");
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
                case 7 -> {
                    TownManager.openNearest(player, 0);
                    pendingButton = "罢免官员";
                    next();
                }
                case 8 -> {
                    if (pendingButton != null || town.members.get(OFFICER_ID).role != Member.Role.CITIZEN) return;
                    note("GUI removed");
                    check(!TownRoles.isManager(town, OFFICER_ID), "removed officer still manager");
                    check(countText("罢免官员 " + OFFICER_NAME) == 1, "removal chronicle count");
                    command(server, player, "civitas role officer remove " + OFFICER_NAME);
                    check(town.members.get(OFFICER_ID).role == Member.Role.CITIZEN, "second removal mutated");
                    command(server, player, "civitas role officer add " + OFFICER_NAME);
                    check(town.members.get(OFFICER_ID).role == Member.Role.OFFICIAL, "officer not reappointed for save");
                    next();
                }
                case 9 -> {
                    asOfficer(player);
                    command(server, player, "civitas auto on");
                    check(!town.autoApprove, "auto command bypass");
                    view(player, TownRoles.Kind.OFFICER);
                }
                case 10 -> {
                    if (pendingView != null) return;
                    town.members.get(player.getUUID()).role = Member.Role.CITIZEN;
                    view(player, TownRoles.Kind.MEMBER);
                }
                case 11 -> {
                    if (pendingView != null) return;
                    town.members.remove(player.getUUID());
                    view(player, TownRoles.Kind.VISITOR);
                }
                case 12 -> {
                    if (pendingView != null) return;
                    restoreMayor(player);
                    unchanged(player, UUID.randomUUID().toString(), "tax", "24");
                    unchanged(player, town.id.toString(), "unknown", "on");
                    unchanged(player, town.id.toString(), "curfew", "invalid");
                    view(player, TownRoles.Kind.MAYOR);
                }
                case 13 -> {
                    if (pendingView != null || pendingEdit != null) return;
                    if (editIndex > 0) {
                        check(expected.equals(values()) && beforeEntries == town.chronicle.size(), "state/chronicle mismatch");
                        note("GUI readback " + EDITS.get(editIndex - 1));
                    }
                    if (editIndex < EDITS.size()) {
                        Edit edit = EDITS.get(editIndex++);
                        expected = values();
                        beforeEntries = town.chronicle.size();
                        if (!edit.rejected && !expected.getString(edit.key).equals(edit.value)) {
                            expected.putString(edit.key, edit.value);
                            beforeEntries++;
                        }
                        pendingEdit = edit;
                        return;
                    }
                    next();
                }
                case 14 -> {
                    chat.clear();
                    command(server, player, "civitas role");
                    next();
                }
                case 15 -> {
                    if (phaseTick < 8) return;
                    check(chatHas(OFFICER_NAME), "role list missing officer, chat=" + chat);
                    String saved = town.id + "\n" + OFFICER_ID + "\n" + town.chronicle.size() + "\n" + values() + "\n";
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
            check(values().toString().equals(lines.get(3)), "saved decree drift");
            view(player, TownRoles.Kind.MAYOR);
            restartCommandsSent = true;
            return;
        }
        check(ticks < 300, "restart GUI timeout");
        if (ticks < 40 || pendingView != null) return;
        check(chatHas(OFFICER_NAME), "reload role list missing officer, chat=" + chat);
        check(town.chronicle.size() == savedChronicle, "reload commands duplicated chronicle");
        finish("PASS TOWN-ROLES RESTART tick=" + ticks
                + " officer=1 chronicle=" + town.chronicle.size() + "\n" + trace);
    }

    private void unchanged(ServerPlayer player, String townId, String key, String value) {
        CompoundTag before = values();
        int entries = town.chronicle.size();
        CompoundTag packet = new CompoundTag();
        packet.putString("action", "decree");
        packet.putString("townId", townId);
        packet.putString("target", key);
        packet.putString("arg", value);
        TownManager.handleAction(player, packet);
        check(before.equals(values()) && entries == town.chronicle.size(), "invalid decree mutation " + key);
    }

    private void checkRoleSnapshot(ServerPlayer player, TownRoles.Kind kind, boolean member, boolean manager) {
        var snapshot = TownManager.createSnapshot(player, town);
        check(snapshot.getString("role").equals(TownRoles.display(kind)), "snapshot role " + kind);
        check(snapshot.getBoolean("member") == member, "snapshot membership " + kind);
        check(snapshot.getBoolean("canManage") == manager, "snapshot management " + kind);
        for (String key : List.of("treasuryYuan", "wagesPaid", "citizens", "members", "marketOrders")) {
            check(snapshot.contains(key) == member, "snapshot access " + kind + " " + key);
        }
        check(snapshot.contains("decrees") == member && !snapshot.contains("autoApprove"), "decree privacy");
        boolean mayor = kind == TownRoles.Kind.MAYOR;
        check(snapshot.getBoolean("canAssign") == mayor, "assignment permission " + kind);
        if (mayor) {
            var rows = snapshot.getList("members", 10);
            check(rows.stream().map(CompoundTag.class::cast).anyMatch(row ->
                    OFFICER_ID.toString().equals(row.getString("playerId"))
                    && row.getBoolean("officer") == TownRoles.isOfficer(town, OFFICER_ID)), "role row");
        } else {
            failedRemoval(player, town.id.toString());
            unchanged(player, town.id.toString(), "tax", "13");
        }
        note("SNAPSHOT " + kind + " member=" + member + " manager=" + manager);
    }

    private void propose(ServerPlayer player, String label) {
        var type = com.civitas.data.CivitasData.resolveBuilding(town, "warehouse");
        check(TownManager.debugPropose(player, town, type.id().toString()), "proposal fixture failed");
        proposalId = town.proposalList().getFirst().id;
        TownManager.openNearest(player, 0);
        pendingButton = label;
    }

    private void failedRemoval(ServerPlayer player, String townId) {
        int before = town.chronicle.size();
        CompoundTag packet = new CompoundTag();
        packet.putString("action", "officer_remove");
        packet.putString("arg", townId);
        packet.putString("target", OFFICER_ID.toString());
        Member.Role old = town.members.get(OFFICER_ID).role;
        TownManager.handleAction(player, packet);
        check(town.members.get(OFFICER_ID).role == old && town.chronicle.size() == before,
                "unauthorized removal");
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
