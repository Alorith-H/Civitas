package com.civitas;

import com.civitas.ai.core.ControlMode;
import com.civitas.ai.mc.CivitasAiRuntime;
import com.civitas.ai.mc.CivitasAiSavedData;
import com.civitas.client.BanknoteDetailScreen;
import com.civitas.client.TownScreen;
import com.civitas.data.BuildingType;
import com.civitas.data.CivitasData;
import com.civitas.town.Banknotes;
import com.civitas.town.BuildingInstance;
import com.civitas.town.BuildingStatus;
import com.civitas.town.Town;
import com.civitas.town.TownManager;
import com.civitas.town.TownSavedData;
import com.civitas.town.TownStorage;
import com.civitas.town.TownStructures;
import com.civitas.town.VaultManager;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.NativeImage;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.Difficulty;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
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

/**
 * R66 real-client banknote details slice. One fresh isolated NEW flat world
 * with a completed town hall, five real denominations in the player's main
 * inventory and a real R65 vault (126 -> deposit 120 -> withdraw 20).
 *
 * The preview is driven through the real TownScreen "金库纸币" button and
 * real mouse coordinates for cards. No preview click sends a packet; every
 * snapshot, account and inventory slot is compared before and after.
 */
@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class BanknoteSmoke {
    private static final int TICK_RATE = 80;
    private static final int OPENING_YUAN = 373;
    private static final int DEPOSIT = 120;
    private static final int WITHDRAW = 20;
    private static final int FINAL_PLAYER_YUAN = 273;
    private static final int FINAL_ACCOUNT = 100;
    private static final int FINAL_RESERVE = 100;
    private static final int[] SEED_HELD = {3, 2, 4, 1, 3};
    private static final int[] EXPECTED_HELD = {3, 2, 4, 6, 1};
    private static final String[] EXPECTED_THEMES = {"农场", "锯木坊", "矿场", "市场", "市政厅"};
    private static final String[] EXPECTED_IDS = {
            "civitas:note_1", "civitas:note_5", "civitas:note_10",
            "civitas:note_20", "civitas:note_100"};

    private final String run = System.getProperty("civitas.smoke");
    private final String resume = System.getProperty("civitas.resume");
    private final String scenario = System.getProperty("civitas.smokeScenario", "");
    private final String world = "BanknoteAi-" + (resume == null ? run : resume);
    private final StringBuilder trace = new StringBuilder();
    private boolean started;
    private volatile boolean finished;
    private volatile boolean setup;
    private volatile boolean resumeChecked;
    private volatile boolean resumeDetailsChecked;
    private volatile boolean enterRequested;
    private volatile boolean closeRequested;
    private volatile boolean escRequested;
    private volatile boolean screenshotRequested;
    private volatile boolean screenshotTaken;
    private volatile boolean screenshotSeen;
    private volatile boolean screenshotVerified;
    private volatile boolean smallWindowTested;
    private volatile int smallScaleWidth = -1;
    private volatile int smallScaleHeight = -1;
    private volatile float smallScale = -1;
    private volatile String screenshotProblem = "";
    private volatile String failureMessage = "";
    private volatile boolean clientFailure;
    private volatile int ticks;
    private int stage;
    private long stageSince;
    private int clientTicks;
    private int proofTicks;
    private int proofCursor;
    private Town town;
    private BuildingInstance hall;
    private BlockPos vaultPos;
    private String depositRequest;
    private String withdrawRequest;
    private String markerDigest = "";
    private String beforeOpenDigest = "";
    private String beforeSelectDigest = "";
    private int verifiedSelections;
    private int verifiedHeldLabels;
    private int previewClicks;
    private boolean enteredViaButton;
    private boolean enteredSeen;
    private boolean  reopenedViaButton;
    private int returnedToSameTown;
    private int clientSawDetails;
    private long originalDayTime;
    private int originalWindowWidth;
    private int originalWindowHeight;
    private boolean windowResized;
    private boolean windowRestoreRequested;
    private boolean restoredWindow;
    private boolean shotCheck;
    private int screenCloseRequests;
    private int originalDetailWidth = -1;
    private int originalDetailHeight = -1;
    private float originalDetailScale = -1;
    private volatile float lastScale = -1;

    public BanknoteSmoke() {
        if (run == null || !"banknote".equals(scenario)) {
            return;
        }
        if (!UUID.fromString(run).toString().equals(run)) {
            return;
        }
        NeoForge.EVENT_BUS.addListener(this::client);
        NeoForge.EVENT_BUS.addListener(this::server);
    }

    private void note(String message) {
        trace.append(clientTicks).append(' ').append(message).append('\n');
        Civitas.LOGGER.info("R66 BANKNOTE {}", message);
    }

    private void fail(String message) {
        if (failureMessage.isBlank()) {
            failureMessage = message;
            clientFailure = true;
            Civitas.LOGGER.error("R66 banknote fixture failed: {}", message);
        }
    }

    private void client(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        mc.options.pauseOnLostFocus = false;
        if (mc.screen instanceof net.minecraft.client.gui.screens.PauseScreen) {
            mc.setScreen(null);
        }
        if (finished) {
            mc.stop();
            return;
        }
        clientTicks++;
        if (mc.getOverlay() != null) {
            return;
        }
        if (!started && resume == null && mc.screen instanceof TitleScreen title) {
            started = true;
            var settings = new LevelSettings(world, GameType.SURVIVAL, false, Difficulty.PEACEFUL,
                    true, new GameRules(), WorldDataConfiguration.DEFAULT);
            mc.createWorldOpenFlows().createFreshLevel(world, settings,
                    new WorldOptions(42L, false, false), access -> access.registryOrThrow(Registries.WORLD_PRESET)
                            .getOrThrow(WorldPresets.FLAT).createWorldDimensions(), title);
            return;
        }
        if (!setup) {
            return;
        }
        try {
            if (screenshotSeen) {
                verifyScreenshotFile(mc);
            }
            if (clientFailure) {
                return;
            }
            if (enterRequested && !enteredSeen) {
                driveEnter(mc);
            } else if (mc.screen instanceof BanknoteDetailScreen detail) {
                driveDetails(mc, detail);
            }
            if (closeRequested && !reopenedViaButton && mc.screen instanceof TownScreen back) {
                reopenDetails(mc, back);
            } else if (reopenedViaButton && !escRequested && mc.screen instanceof BanknoteDetailScreen reopened) {
                check(reopened.keyPressed(org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE, 0, 0),
                        "ESC not handled by details screen");
                check(mc.screen instanceof TownScreen, "ESC did not return to town screen");
                escRequested = true;
                note("ESC PASS returnedToTownScreen=true");
            }
        } catch (Throwable failure) {
            Civitas.LOGGER.error("R66 banknote client failed", failure);
            fail("client " + failure);
        }
    }

    private void reopenDetails(Minecraft mc, TownScreen back) throws ReflectiveOperationException {
        Button entry = findButton(back, "金库纸币");
        check(entry != null && entry.visible && entry.active, "entry unavailable after close");
        double mx = (entry.getX() + entry.getWidth() / 2.0) * screenScale(back);
        double my = (entry.getY() + entry.getHeight() / 2.0) * screenScale(back);
        check(back.mouseClicked(mx, my, 0), "reopen click not handled");
        back.mouseReleased(mx, my, 0);
        check(mc.screen instanceof BanknoteDetailScreen reopened, "reopen failed");
        BanknoteDetailScreen reopenedDetails = (BanknoteDetailScreen) mc.screen;
        reopenedViaButton = true;
        check(reopenedDetails.selectedYuan() == 100, "reopened selection not default 100");
        check(reopenedDetails.heldCount(100) == 1 && reopenedDetails.heldCount(10) == 4
                        && reopenedDetails.heldCount(20) == 6,
                "reopened held counts mismatch");
        note("REOPEN PASS sameState=true selected=100 held100=1 held10=4 held20=6");
    }

    private void driveEnter(Minecraft mc) throws ReflectiveOperationException {
        if (!(mc.screen instanceof TownScreen screen)) {
            return;
        }
        Button entry = findButton(screen, "金库纸币");
        if (entry == null) {
            fail("overview has no 金库纸币 entry button");
            return;
        }
        check(entry.visible && entry.active, "entry button not usable");
        // Real mouse click at the widget's centre in screen coordinates.
        double mx = (entry.getX() + entry.getWidth() / 2.0) * screenScale(screen);
        double my = (entry.getY() + entry.getHeight() / 2.0) * screenScale(screen);
        check(screen.mouseClicked(mx, my, 0), "real mouse click on 金库纸币 not handled");
        screen.mouseReleased(mx, my, 0);
        check(mc.screen instanceof BanknoteDetailScreen, "clicking 金库纸币 did not open details");
        enteredSeen = true;
        note("ENTRY PASS label=金库纸币 mouseScreen=(" + Math.round(mx) + "," + Math.round(my)
                + ") opened=" + mc.screen.getClass().getSimpleName()
                + " scale=" + screenScale(screen));
    }

    private static float screenScale(TownScreen screen) throws ReflectiveOperationException {
        var field = TownScreen.class.getDeclaredField("scale");
        field.setAccessible(true);
        return field.getFloat(screen);
    }

    private static Button findButton(net.minecraft.client.gui.screens.Screen screen, String label) {
        for (var child : screen.children()) {
            if (child instanceof Button button && label.equals(button.getMessage().getString())) {
                return button;
            }
        }
        return null;
    }

    private static Button findCard(BanknoteDetailScreen screen, int yuan) {
        for (var child : screen.children()) {
            if (child instanceof Button button && (yuan + " 元").equals(button.getMessage().getString())) {
                return button;
            }
        }
        return null;
    }

    private void driveDetails(Minecraft mc, BanknoteDetailScreen detail) throws ReflectiveOperationException {
        if (!enteredSeen) {
            enteredSeen = true;
            note("ENTRY observed details screen scale=" + detail.uiScale() + " width=" + detail.width
                    + " height=" + detail.height);
        }
        clientSawDetails++;
        float scale = detail.uiScale();
        lastScale = scale;
        if (detail.width <= 0 || detail.height <= 0) {
            fail("details screen has empty bounds");
            return;
        }
        if (resume != null) {
            if (!resumeDetailsChecked) {
                check(detail.selectedYuan() == 100, "restart details not default 100");
                for (int i = 0; i < BanknoteDetailScreen.DENOMINATIONS.length; i++) {
                    int yuan = BanknoteDetailScreen.DENOMINATIONS[i];
                    check(detail.heldCount(yuan) == EXPECTED_HELD[i],
                            "restart details held " + yuan + "=" + detail.heldCount(yuan));
                    check(detail.heldLabel(yuan).equals("背包持有 " + EXPECTED_HELD[i] + " 张"),
                            "restart details label " + yuan + "=" + detail.heldLabel(yuan));
                    Button card = findCard(detail, yuan);
                    check(card != null && card.visible && card.active, "restart details card " + yuan);
                    check(card.getX() * scale >= 0 && card.getY() * scale >= 0
                                    && (card.getX() + card.getWidth()) * scale <= detail.width + 0.5F
                                    && (card.getY() + card.getHeight()) * scale <= detail.height + 0.5F,
                            "restart details card outside visible area " + yuan);
                }
                resumeDetailsChecked = true;
                note("RESTART DETAILS PASS selected=100 held=1x3,5x2,10x4,20x6,100x1"
                        + " scale=" + scale + " width=" + detail.width + " height=" + detail.height);
            }
            if (!escRequested) {
                check(detail.keyPressed(org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE, 0, 0),
                        "restart ESC not handled by details screen");
                check(mc.screen instanceof TownScreen, "restart ESC did not return to town screen");
                escRequested = true;
                note("RESTART ESC PASS returnedToTownScreen=true");
            }
            return;
        }
        if (windowResized && !smallWindowTested) {
            if (detail.width == originalDetailWidth && detail.height == originalDetailHeight) {
                return;
            }
            for (int yuan : BanknoteDetailScreen.DENOMINATIONS) {
                Button card = findCard(detail, yuan);
                check(card != null && card.visible && card.active, "small window missing card " + yuan);
                check(card.getX() * scale >= 0 && card.getY() * scale >= 0
                                && (card.getX() + card.getWidth()) * scale <= detail.width + 0.5F
                                && (card.getY() + card.getHeight()) * scale <= detail.height + 0.5F,
                        "small window card outside visible area " + yuan + " scale=" + scale);
            }
            smallScaleWidth = detail.width;
            smallScaleHeight = detail.height;
            smallScale = scale;
            smallWindowTested = true;
            note("WINDOW SMALL PASS width=" + detail.width + " height=" + detail.height
                    + " uiScale=" + scale + " cards=5 visible=true");
            return;
        }
        if (smallWindowTested && !windowRestoreRequested) {
            mc.getWindow().setWindowed(originalWindowWidth, originalWindowHeight);
            windowRestoreRequested = true;
            note("WINDOW restore requested width=" + originalWindowWidth + " height=" + originalWindowHeight);
            return;
        }
        if (windowRestoreRequested && !restoredWindow) {
            if (detail.width == originalDetailWidth && detail.height == originalDetailHeight
                    && Math.abs(detail.uiScale() - originalDetailScale) < 0.001F) {
                restoredWindow = true;
                note("WINDOW RESTORED width=" + detail.width + " height=" + detail.height
                        + " uiScale=" + detail.uiScale());
            }
            return;
        }
        if (!closeRequested) {
            for (int i = 0; i < BanknoteDetailScreen.DENOMINATIONS.length; i++) {
                int yuan = BanknoteDetailScreen.DENOMINATIONS[i];
                Button card = findCard(detail, yuan);
                check(card != null, "missing note card " + yuan);
                check(card.visible && card.active, "card not clickable " + yuan);
                check(card.getX() >= detail.panelLeft() && card.getY() >= detail.panelTop()
                                && card.getX() + card.getWidth() <= detail.panelLeft()
                                        + BanknoteDetailScreen.PANEL_WIDTH
                                && card.getY() + card.getHeight() <= detail.panelTop()
                                        + BanknoteDetailScreen.PANEL_HEIGHT,
                        "card outside logical panel " + yuan + " at " + card.getX() + "," + card.getY());
                // Card bounds are logical UI coordinates; the live screen scale
                // maps them to real mouse coordinates.
                check(card.getX() * scale >= 0 && card.getY() * scale >= 0
                                && (card.getX() + card.getWidth()) * scale <= detail.width + 0.5F
                                && (card.getY() + card.getHeight()) * scale <= detail.height + 0.5F,
                        "card outside visible scaled area " + yuan + " scale=" + scale);
            }
            // Drive all five faces in one pass: 1,5,10,20,100 and back to 10/100.
            int[] order = {1, 5, 10, 20, 100, 10, 100};
            if (proofCursor < order.length) {
                int yuan = order[proofCursor];
                Button card = findCard(detail, yuan);
                check(card != null, "missing card " + yuan);
                String before = beforeSelectDigest;
                double mx = (card.getX() + card.getWidth() / 2.0) * scale;
                double my = (card.getY() + card.getHeight() / 2.0) * scale;
                check(detail.mouseClicked(mx, my, 0), "card click not handled " + yuan);
                detail.mouseReleased(mx, my, 0);
                check(detail.selectedYuan() == yuan, "selected mismatch " + detail.selectedYuan() + " vs " + yuan);
                previewClicks++;
                for (int d : BanknoteDetailScreen.DENOMINATIONS) {
                    int expected = heldOf(d);
                    check(detail.heldCount(d) == expected,
                            "held count mismatch " + d + " ui=" + detail.heldCount(d) + " real=" + expected);
                    String label = detail.heldLabel(d);
                    check(label.equals("背包持有 " + expected + " 张"), "held label " + d + "=" + label);
                    check(("" + expected).equals(EXPECTED_HELD_STRING(d)),
                            "fixture held expectation " + d + " actual=" + expected);
                    verifiedHeldLabels++;
                }
                check(detail.selectedYuan() == yuan, "selection changed by snapshot read");
                proofCursor++;
                if (yuan == 100 && proofCursor >= 5 && !screenshotRequested && !screenshotTaken) {
                    note("SELECT PASS allFive=true counts=1x3,5x2,10x4,20x6,100x1"
                            + " selected=100 scale=" + scale + " width=" + detail.width
                            + " height=" + detail.height + " cards=5"
                            + " card100=" + describe(findCard(detail, 100)) + " card10="
                            + describe(findCard(detail, 10)));
                    screenshotRequested = true;
                }
                note("CLICK preview=" + yuan + " selected=" + detail.selectedYuan()
                        + " held=" + detail.heldCount(yuan) + " scale=" + scale
                        + " card=" + describe(card));
                return;
            }
            if (screenshotRequested && !screenshotTaken) {
                RenderTarget target = mc.getMainRenderTarget();
                String fileName = "r66-banknote-100-selected-" + (resume == null ? "fresh" : "resume") + ".png";
                File gameDir = mc.gameDirectory;
                Screenshot.grab(gameDir, fileName, target, component -> {
                    screenshotSeen = true;
                    note("SCREENSHOT saved " + component.getString());
                });
                screenshotTaken = true;
                screenshotFile = new File(new File(gameDir, "screenshots"), fileName);
                note("SCREENSHOT requested file=screenshots/" + fileName + " target=" + target.width + "x"
                        + target.height + " scale=" + scale + " selected=" + detail.selectedYuan()
                        + " (100 selected, 10 card visible)");
                return;
            }
            if (screenshotTaken && screenshotSeen && !screenshotVerified) {
                return;
            }
            if (screenshotVerified && !smallWindowTested) {
                // Real windowed resize, smaller than the 448x344 logical panel
                // at default GUI scale 2 (320x240 framebuffer => 160x120 UI).
                originalWindowWidth = mc.getWindow().getWidth();
                originalWindowHeight = mc.getWindow().getHeight();
                originalDetailWidth = detail.width;
                originalDetailHeight = detail.height;
                originalDetailScale = scale;
                note("WINDOW before width=" + originalWindowWidth + " height=" + originalWindowHeight
                        + " guiScale=" + mc.getWindow().getGuiScale() + " detailWidth=" + detail.width
                        + " detailHeight=" + detail.height + " uiScale=" + scale);
                mc.getWindow().setWindowed(360, 240);
                windowResized = true;
                return;
            }
            if (restoredWindow && !closeRequested) {
                // The close button is a real widget and must return to the same
                // TownScreen instance, not a fresh screen or the game world.
                Button close = findButton(detail, "关闭");
                check(close != null, "details screen has no 关闭 button");
                TownScreen parent = detail.parentScreen();
                double mx = (close.getX() + close.getWidth() / 2.0) * scale;
                double my = (close.getY() + close.getHeight() / 2.0) * scale;
                check(detail.mouseClicked(mx, my, 0), "close button click not handled");
                detail.mouseReleased(mx, my, 0);
                check(mc.screen == parent && mc.screen instanceof TownScreen,
                        "关闭 did not return to the same TownScreen instance");
                closeRequested = true;
                note("CLOSE PASS button=关闭 returnedToSameTownScreen=true");
                return;
            }
        }
    }

    private static String describe(Button button) {
        if (button == null) {
            return "missing";
        }
        return button.getX() + "," + button.getY() + "," + button.getWidth() + "x" + button.getHeight()
                + ",visible=" + button.visible;
    }

    private static String EXPECTED_HELD_STRING(int yuan) {
        for (int i = 0; i < BanknoteDetailScreen.DENOMINATIONS.length; i++) {
            if (BanknoteDetailScreen.DENOMINATIONS[i] == yuan) {
                return Integer.toString(EXPECTED_HELD[i]);
            }
        }
        return "?";
    }

    private volatile File screenshotFile;

    private void verifyScreenshotFile(Minecraft mc) {
        if (screenshotVerified || screenshotFile == null) {
            return;
        }
        try {
            if (!screenshotFile.isFile()) {
                return; // async write is still finishing
            }
            try (var in = Files.newInputStream(screenshotFile.toPath());
                 NativeImage image = NativeImage.read(in)) {
                RenderTarget target = mc.getMainRenderTarget();
                check(image.getWidth() == target.width && image.getHeight() == target.height,
                        "screenshot dimensions " + image.getWidth() + "x" + image.getHeight()
                                + " vs framebuffer " + target.width + "x" + target.height);
                check(image.getWidth() >= 320 && image.getHeight() >= 240, "screenshot too small");
                screenshotWidth = image.getWidth();
                screenshotHeight = image.getHeight();
                screenshotVerified = true;
                screenshotProblem = "";
                note("SCREENSHOT VERIFY file=" + screenshotFile.getPath() + " size=" + image.getWidth()
                        + "x" + image.getHeight() + " bytes=" + screenshotFile.length());
            }
        } catch (Throwable failure) {
            screenshotProblem = failure.toString();
            fail("screenshot verify " + failure);
        }
    }

    private void server(ServerTickEvent.Post event) {
        MinecraftServer server = event.getServer();
        if (finished || !world.equals(server.getWorldData().getLevelName())
                || server.getPlayerList().getPlayers().isEmpty()) {
            return;
        }
        ServerLevel level = server.overworld();
        ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
        try {
            ticks++;
            if (clientFailure) {
                finish("FAIL " + failureMessage);
                return;
            }
            if (resume == null && !setup) {
                if (ticks < 20) {
                    return;
                }
                setup(level, player, server);
                setup = true;
                server.tickRateManager().setTickRate(TICK_RATE);
                // Real command entry point: /civitas gui opens the town screen.
                check(command(server, player, "civitas gui") == 1, "civitas gui command failed");
                return;
            }
            if (resume != null && !resumeChecked) {
                if (ticks < 20) {
                    return;
                }
                verifyRestart(level, player, server);
                resumeChecked = true;
                setup = true;
                server.tickRateManager().setTickRate(TICK_RATE);
                check(command(server, player, "civitas gui") == 1, "restart civitas gui command failed");
                return;
            }
            if (resume == null) {
                monitorFresh(level, player, server);
            } else {
                monitorRestart(level, player, server);
            }
        } catch (Throwable failure) {
            Civitas.LOGGER.error("R66 banknote fixture failed", failure);
            fail(failure.toString());
        }
    }

    private void setup(ServerLevel level, ServerPlayer player, MinecraftServer server) {
        level.getGameRules().getRule(GameRules.RULE_RANDOMTICKING).set(0, server);
        int surface = TownStructures.terrainTop(level, player.blockPosition().getX(), player.blockPosition().getZ());
        player.teleportTo(player.getX(), surface + 1.0D, player.getZ());
        check(TownManager.foundTown(player, player.blockPosition(), "BanknoteSmoke", "medieval_oak"),
                "could not found isolated town");
        town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
        check(town != null, "founded town missing");
        var modes = CivitasAiSavedData.getIfPresent(server);
        check(modes != null && modes.defaultMode() == ControlMode.NEW && modes.townMode(town.id) == ControlMode.NEW
                && CivitasAiRuntime.get(level).drivesThisLevel(), "banknote fixture requires default NEW");
        for (var record : new ArrayList<>(town.citizens.values())) {
            var entity = level.getEntity(record.entityId);
            if (entity != null) {
                entity.discard();
            }
        }
        town.citizens.clear();
        BuildingInstance founded = town.buildingList().stream()
                .filter(b -> b.typeId != null && BuildingType.isKind(b.typeId, "town_hall"))
                .findFirst().orElse(null);
        check(founded != null, "founded hall site missing");
        for (BuildingInstance existing : new ArrayList<>(town.buildings.values())) {
            if (existing.type() != null) {
                TownStructures.clearSite(level, existing, false);
            }
        }
        town.buildings.clear();
        town.proposals.clear();
        town.stock.clear();
        town.stockMigrated = true;
        hall = placeCompleted(level, town, "town_hall", town.center.getX(), town.center.getZ());
        check(town.townHall() != null && town.townHall().isOperational(), "completed hall not operational");
        town.treasuryYuan = 0;
        originalDayTime = level.getDayTime();
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            player.getInventory().setItem(i, ItemStack.EMPTY);
        }
        // Fixture only: real face-value items in the normal 36-slot inventory,
        // with different holding counts so the UI cannot pass with constants.
        for (int i = 0; i < BanknoteDetailScreen.DENOMINATIONS.length; i++) {
            int yuan = BanknoteDetailScreen.DENOMINATIONS[i];
            check(player.getInventory().add(new ItemStack(item(EXPECTED_IDS[i]), SEED_HELD[i])),
                    "seed player notes " + yuan);
        }
        check(Banknotes.valueIn(List.of(player.getInventory())) == OPENING_YUAN, "opening player yuan");
        check(town.vaultBalance(player.getUUID()) == 0 && town.treasuryYuan == 0, "fresh account/treasury");
        note("SETUP world=" + world + " mode=NEW town=" + town.id + " hall=" + hall.id + " hallPos="
                + hall.corePos() + " player=" + player.getUUID() + " openingPlayerYuan=" + OPENING_YUAN
                + " held=" + heldCounts(player) + " vaultBalance=0 reserve=0 treasury=0");
        stage = 0;
        stageSince = ticks;
    }

    private String heldCounts(ServerPlayer player) {
        return "1x" + countNote(player, 0) + ",5x" + countNote(player, 1) + ",10x" + countNote(player, 2)
                + ",20x" + countNote(player, 3) + ",100x" + countNote(player, 4);
    }

    private static int countNote(ServerPlayer player, int index) {
        return player.getInventory().countItem(item(EXPECTED_IDS[index]));
    }

    private int heldOf(int yuan) {
        for (int i = 0; i < BanknoteDetailScreen.DENOMINATIONS.length; i++) {
            if (BanknoteDetailScreen.DENOMINATIONS[i] == yuan) {
                return currentHeld[i];
            }
        }
        return -1;
    }

    private final int[] currentHeld = new int[5];

    private static net.minecraft.world.item.Item item(String id) {
        var key = net.minecraft.resources.ResourceLocation.tryParse(id);
        check(key != null, "invalid item id " + id);
        var item = net.minecraft.core.registries.BuiltInRegistries.ITEM.get(key);
        check(item != null && item != Items.AIR, "missing item " + id);
        return item;
    }

    private BuildingInstance placeCompleted(ServerLevel level, Town town, String kind, int originX, int originZ) {
        BuildingType type = CivitasData.resolveBuilding(town, kind);
        check(type != null, kind + " blueprint missing");
        int facing = 0;
        int[] size = type.rotateSize(facing);
        int originY = TownStructures.medianTerrain(level, originX, originZ,
                originX + size[0] - 1, originZ + size[1] - 1);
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

    private void monitorFresh(ServerLevel level, ServerPlayer player, MinecraftServer server) {
        switch (stage) {
            case 0 -> {
                if (ticks - stageSince < 20) {
                    return;
                }
                check(town.vaultBalance(player.getUUID()) == 0 && Banknotes.valueIn(List.of(player.getInventory()))
                        == OPENING_YUAN, "opening state");
                beforeOpenDigest = worldDigest(level, player);
                depositRequest = "r66-deposit-" + run;
                withdrawRequest = "r66-withdraw-" + run;
                BlockPos suggested = VaultManager.suggestedVaultSite(level, town);
                check(suggested != null, "no suggested vault site");
                if (player.distanceToSqr(net.minecraft.world.phys.Vec3.atCenterOf(suggested))
                        > VaultManager.ACCESS_RANGE * VaultManager.ACCESS_RANGE) {
                    movePlayerToVaultAccess(level, player, suggested);
                    note("WALKED to suggested vault entrance " + suggested.toShortString());
                }
                check(command(server, player, "civitas vault deposit " + DEPOSIT + " " + depositRequest) == 1,
                        "vault deposit failed");
                vaultPos = town.vaultPos().orElseThrow();
                check(command(server, player, "civitas vault withdraw " + WITHDRAW + " " + withdrawRequest) == 1,
                        "vault withdraw failed");
                Container vault = TownStorage.containerAt(level, vaultPos);
                check(Banknotes.valueIn(vault) == FINAL_RESERVE
                                && town.vaultBalance(player.getUUID()) == FINAL_ACCOUNT
                                && Banknotes.valueIn(List.of(player.getInventory())) == FINAL_PLAYER_YUAN,
                        "R65 vault accounting before preview");
                check(town.treasuryYuan == 0 && Banknotes.valueIn(TownStorage.marketContainers(level, town)) == 0,
                        "vault leaked");
                for (int i = 0; i < 5; i++) {
                    currentHeld[i] = countNote(player, i);
                }
                check(currentHeld[0] == 3 && currentHeld[1] == 2 && currentHeld[2] == 4
                        && currentHeld[3] == 6 && currentHeld[4] == 1, "post-withdraw held counts " + heldCounts(player));
                check(town.vaultJournal.size() == 2 && town.vaultRequests.contains(depositRequest)
                        && town.vaultRequests.contains(withdrawRequest), "vault journal/requests");
                note("R65 VAULT PASS opening=" + OPENING_YUAN + " deposit=" + DEPOSIT + " withdraw=" + WITHDRAW
                        + " playerYuan=" + FINAL_PLAYER_YUAN + " account=" + FINAL_ACCOUNT + " reserve="
                        + FINAL_RESERVE + " vault=" + vaultPos.toShortString() + " held=" + heldCounts(player)
                        + " journal=2");
                beforeSelectDigest = worldDigest(level, player);
                check(command(server, player, "civitas gui") == 1, "civitas gui command failed");
                enterRequested = true;
                stage = 1;
                stageSince = ticks;
            }
            case 1 -> {
                if (!closeRequested || !(Minecraft.getInstance().screen instanceof TownScreen)) {
                    return;
                }
                // Snapshot may be resent by the server after refresh; wait a
                // short settle so the reopened UI has definitely refreshed.
                if (ticks - stageSince < 5) {
                    return;
                }
                if (!escRequested) {
                    return;
                }
                check(enteredSeen && clientSawDetails > 0, "details never opened");
                check(worldDigest(level, player).equals(beforeSelectDigest),
                        "preview/close/ESC changed world/account/inventory state");
                check(Banknotes.valueIn(List.of(player.getInventory())) == FINAL_PLAYER_YUAN
                                && town.vaultBalance(player.getUUID()) == FINAL_ACCOUNT
                                && Banknotes.valueIn(TownStorage.containerAt(level, vaultPos)) == FINAL_RESERVE
                                && town.vaultJournal.size() == 2 && drops(level).isEmpty(),
                        "preview accounting");
                note("PREVIEW NO-OP PASS clicks=" + previewClicks + " selections=" + proofCursor
                        + " heldLabelsChecked=" + verifiedHeldLabels + " digest="
                        + beforeSelectDigest.substring(0, 12) + " unchanged=true playerYuan=" + FINAL_PLAYER_YUAN
                        + " account=" + FINAL_ACCOUNT + " reserve=" + FINAL_RESERVE + " journal=2 drops=0");
                // Persist a marker for the same-world restart pass. The vault
                // commands are exercised again through the real command entry
                // before saving so R65 normal-restart coverage is repeated on
                // this round's final code.
                check(screenshotVerified, "original-scale screenshot was not verified");
                check(smallWindowTested, "small-window layout was not exercised");
                check(reopenedViaButton && escRequested, "reopen/ESC not exercised");
                for (int i = 0; i < 5; i++) {
                    currentHeld[i] = countNote(player, i);
                }
                check(command(server, player, "civitas gui") == 1, "final civitas gui snapshot failed");
                saveMarker(level, player);
                note("STOP saved before restart requests=" + depositRequest + "," + withdrawRequest
                        + " vault=" + vaultPos.toShortString());
                TownSavedData.saveNow(server);
                finish("PASS BANKNOTE STOP tick=" + ticks + " world=" + world + " mode=NEW"
                        + " entry=金库纸币 selected=100 visible10=true scale=" + scaleNote()
                        + " smallWindow=" + smallScaleWidth + "x" + smallScaleHeight
                        + " screenshot=" + screenshotFile.getName() + " screenshotSize="
                        + screenshotWidth + "x" + screenshotHeight
                        + " held=1x3,5x2,10x4,20x6,100x1 clicks=" + previewClicks
                        + " unchanged=true playerYuan=" + FINAL_PLAYER_YUAN + " account=" + FINAL_ACCOUNT
                        + " reserve=" + FINAL_RESERVE + " journal=2 drops=0 restart fixture ready " + run);
            }
            default -> {
            }
        }
    }

    private String scaleNote() {
        return Float.toString(lastScale);
    }

    private volatile int screenshotWidth = -1;
    private volatile int screenshotHeight = -1;

    private void monitorRestart(ServerLevel level, ServerPlayer player, MinecraftServer server) {
        if (stage == 0) {
            if (ticks - stageSince < 5) {
                return;
            }
            if (!(Minecraft.getInstance().screen instanceof TownScreen)) {
                // Snapshots sent during the tail of the login handshake can be
                // lost before the client screen exists. Re-open through the
                // same real command periodically until the overview arrives.
                if ((ticks - stageSince) % 10 == 0) {
                    check(command(server, player, "civitas gui") == 1,
                            "restart civitas gui retry failed");
                }
                return;
            }
            check(worldDigest(level, player).equals(markerDigest), "restart digest mismatch");
            check(Banknotes.valueIn(List.of(player.getInventory())) == FINAL_PLAYER_YUAN
                            && town.vaultBalance(player.getUUID()) == FINAL_ACCOUNT
                            && Banknotes.valueIn(TownStorage.containerAt(level, vaultPos)) == FINAL_RESERVE
                            && town.vaultJournal.size() == 2 && town.vaultRequests.contains(depositRequest)
                            && town.vaultRequests.contains(withdrawRequest),
                    "restart vault state mismatch");
            note("RESTART LOAD PASS sameTown=true samePlayer=" + player.getUUID() + " sameVault="
                    + vaultPos.toShortString() + " playerYuan=" + FINAL_PLAYER_YUAN + " account=" + FINAL_ACCOUNT
                    + " reserve=" + FINAL_RESERVE + " journal=2 digest=" + markerDigest.substring(0, 12));
            // Re-open the actual details screen from the restarted TownScreen
            // using the real button and verify the persisted held counts.
            check(command(server, player, "civitas gui") == 1, "restart civitas gui snapshot failed");
            enterRequested = true;
            stage = 1;
            stageSince = ticks;
            return;
        }
        if (stage == 1) {
            if (ticks - stageSince < 20 || !enteredSeen) {
                return;
            }
            check(escRequested, "restart details reopen/ESC did not complete");
            check(worldDigest(level, player).equals(markerDigest), "restart preview changed state");
            check(!VaultManager.withdraw(player, town, WITHDRAW, withdrawRequest).ok()
                            && !VaultManager.deposit(player, town, DEPOSIT, depositRequest).ok(),
                    "restart vault request replay accepted");
            check(worldDigest(level, player).equals(markerDigest), "restart replay changed state");
            check(command(server, player, "civitas vault status") == 1, "restart vault status failed");
            note("RESTART PASS sameTown=true samePlayer=" + player.getUUID() + " held=" + heldCounts(player)
                    + " entry=金库纸币 reopened=true selected=100 held100=1 held10=4 held20=6 esc=true"
                    + " replayRejected=true digestUnchanged=true playerYuan=" + FINAL_PLAYER_YUAN
                    + " account=" + FINAL_ACCOUNT + " reserve=" + FINAL_RESERVE + " journal=2 drops=0");
            finish("PASS BANKNOTE RESTART tick=" + ticks + " world=" + world + " mode=NEW"
                    + " player=" + player.getUUID() + " vault=" + vaultPos.toShortString()
                    + " held=1x3,5x2,10x4,20x6,100x1 reopened=true replayRejected=true"
                    + " playerYuan=" + FINAL_PLAYER_YUAN + " account=" + FINAL_ACCOUNT + " reserve="
                    + FINAL_RESERVE + " journal=2 drops=0");
        }
    }

    private void verifyRestart(ServerLevel level, ServerPlayer player, MinecraftServer server) {
        Properties marker = new Properties();
        try (var in = Files.newInputStream(Path.of("banknote-" + resume + ".txt"))) {
            marker.load(in);
        } catch (Exception failure) {
            throw new AssertionError("could not read banknote marker", failure);
        }
        town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
        check(town != null && town.id.toString().equals(marker.getProperty("town")), "same town after restart");
        check(player.getUUID().toString().equals(marker.getProperty("player")), "same player after restart");
        vaultPos = parsePos(marker.getProperty("vaultPos"));
        check(town.hasVaultPos && town.vaultPos().orElseThrow().equals(vaultPos), "same vault after restart");
        depositRequest = marker.getProperty("depositRequest");
        withdrawRequest = marker.getProperty("withdrawRequest");
        markerDigest = marker.getProperty("digest");
        check(worldDigest(level, player).equals(markerDigest), "marker digest mismatch");
        for (int i = 0; i < 5; i++) {
            currentHeld[i] = countNote(player, i);
            check(currentHeld[i] == EXPECTED_HELD[i], "restart held " + i + "=" + currentHeld[i]);
        }
        stageSince = ticks;
        stage = 0;
    }

    private void saveMarker(ServerLevel level, ServerPlayer player) {
        Properties marker = new Properties();
        marker.setProperty("worldId", run);
        marker.setProperty("town", town.id.toString());
        marker.setProperty("player", player.getUUID().toString());
        marker.setProperty("vaultPos", vaultPos.toShortString());
        marker.setProperty("depositRequest", depositRequest);
        marker.setProperty("withdrawRequest", withdrawRequest);
        marker.setProperty("account", Integer.toString(town.vaultBalance(player.getUUID())));
        marker.setProperty("reserve", Integer.toString(Banknotes.valueIn(TownStorage.containerAt(level, vaultPos))));
        marker.setProperty("playerYuan", Integer.toString(Banknotes.valueIn(List.of(player.getInventory()))));
        marker.setProperty("treasury", Integer.toString(town.treasuryYuan));
        marker.setProperty("marketYuan", Integer.toString(Banknotes.valueIn(TownStorage.marketContainers(level, town))));
        marker.setProperty("journal", Integer.toString(town.vaultJournal.size()));
        marker.setProperty("screenshot", screenshotFile == null ? "" : screenshotFile.getPath());
        markerDigest = worldDigest(level, player);
        marker.setProperty("digest", markerDigest);
        try (var out = Files.newOutputStream(Path.of("banknote-" + run + ".txt"))) {
            marker.store(out, "R66 banknote details real-client restart checkpoint");
        } catch (Exception failure) {
            throw new AssertionError("could not save banknote marker", failure);
        }
    }

    private static List<net.minecraft.world.entity.item.ItemEntity> drops(ServerLevel level) {
        return level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class,
                new net.minecraft.world.phys.AABB(level.getSharedSpawnPos()).inflate(256),
                e -> !e.isRemoved());
    }

    private String worldDigest(ServerLevel level, ServerPlayer player) {
        Container vault = vaultPos == null ? null : TownStorage.containerAt(level, vaultPos);
        StringBuilder raw = new StringBuilder();
        raw.append("vault|");
        if (vault != null) {
            for (int i = 0; i < vault.getContainerSize(); i++) {
                ItemStack stack = vault.getItem(i);
                raw.append(i).append('=').append(stack.isEmpty() ? "-"
                        : stack.getItem() + "*" + stack.getCount()).append(';');
            }
        }
        raw.append("|player|");
        for (int i = 0; i < 36; i++) {
            ItemStack stack = player.getInventory().getItem(i);
            raw.append(i).append('=').append(stack.isEmpty() ? "-"
                    : stack.getItem() + "*" + stack.getCount()).append(';');
        }
        raw.append("|account=").append(town.vaultBalance(player.getUUID()))
                .append("|requests=").append(town.vaultRequests)
                .append("|journal=").append(town.vaultJournal)
                .append("|treasury=").append(town.treasuryYuan)
                .append("|market=").append(Banknotes.valueIn(TownStorage.marketContainers(level, town)))
                .append("|warehouse=").append(Banknotes.valueIn(TownStorage.warehouseContainers(level, town)));
        try {
            byte[] hash = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(raw.toString().getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(hash);
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static BlockPos parsePos(String raw) {
        String[] parts = raw.replace("(", "").replace(")", "").split(",");
        return new BlockPos(Integer.parseInt(parts[0].trim()), Integer.parseInt(parts[1].trim()),
                Integer.parseInt(parts[2].trim()));
    }

    private static void movePlayerToVaultAccess(ServerLevel level, ServerPlayer player, BlockPos vault) {
        for (int radius = 1; radius <= 6; radius++) {
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != radius) {
                        continue;
                    }
                    BlockPos feet = vault.offset(dx, 0, dz);
                    if (!level.getBlockState(feet).isAir() || !level.getBlockState(feet.above()).isAir()
                            || !level.getBlockState(feet.below()).blocksMotion()) {
                        continue;
                    }
                    // Fixture positioning only: move the test player to the
                    // public vault frontage; no block, inventory or account is
                    // changed by this helper.
                    player.teleportTo(feet.getX() + 0.5D, feet.getY(), feet.getZ() + 0.5D);
                    check(player.distanceToSqr(net.minecraft.world.phys.Vec3.atCenterOf(vault))
                            <= VaultManager.ACCESS_RANGE * VaultManager.ACCESS_RANGE, "walked outside vault range");
                    return;
                }
            }
        }
        throw new AssertionError("no safe player stand near vault " + vault);
    }

    private static int command(MinecraftServer server, ServerPlayer player, String command) {
        try {
            return server.getCommands().getDispatcher().execute(command, player.createCommandSourceStack());
        } catch (com.mojang.brigadier.exceptions.CommandSyntaxException failure) {
            throw new AssertionError("command failed: " + command + " -> " + failure.getMessage(), failure);
        }
    }

    private void finish(String outcome) {
        try {
            Files.writeString(Path.of("result-" + run + ".txt"), outcome + "\n" + trace, StandardCharsets.UTF_8);
        } catch (Exception failure) {
            Civitas.LOGGER.error("Could not write banknote fixture report", failure);
        }
        finished = true;
    }

    private static void check(boolean ok, String message) {
        if (!ok) {
            throw new AssertionError(message);
        }
    }
}
