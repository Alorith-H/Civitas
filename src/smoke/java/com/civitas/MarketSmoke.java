package com.civitas;

import com.civitas.ai.core.ControlMode;
import com.civitas.ai.mc.CivitasAiRuntime;
import com.civitas.ai.mc.CivitasAiSavedData;
import com.civitas.block.StationBlock;
import com.civitas.client.TownScreen;
import com.civitas.data.BuildingType;
import com.civitas.data.CivitasData;
import com.civitas.town.Banknotes;
import com.civitas.town.BuildingInstance;
import com.civitas.town.BuildingStatus;
import com.civitas.town.MarketManager;
import com.civitas.town.WheatTrade;
import com.civitas.town.SitePlots;
import com.civitas.town.Town;
import com.civitas.town.TownManager;
import com.civitas.town.TownSavedData;
import com.civitas.town.TownStorage;
import com.civitas.town.TownStructures;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientChatReceivedEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * R63 real-client market slice. One fresh isolated NEW flat world contains a
 * real completed market and warehouse. The player trades only through the
 * normal town screen market tab (buy button, then after a save/restart the
 * sell button). Market goods and banknotes are physical container stacks; the
 * fixture never drops, creates or deletes money/goods to make a trade pass.
 */
@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class MarketSmoke {
    private static final String WHEAT = "minecraft:wheat";
    private static final String NOTE10 = "civitas:note_10";
    private static final String NOTE20 = "civitas:note_20";
    private static final String NOTE5 = "civitas:note_5";
    private static final String NOTE1 = "civitas:note_1";
    private static final int TICK_RATE = 80;
    private static final int MARKET_REACH = 24;
    private static final int INITIAL_WHEAT = 17;
    private static final int INITIAL_PLAYER_YUAN = 10;
    private static final int INITIAL_MARKET_YUAN = 20;
    private static final int TOTAL_YUAN = INITIAL_PLAYER_YUAN + INITIAL_MARKET_YUAN;

    private final String run = System.getProperty("civitas.smoke");
    private final String resume = System.getProperty("civitas.resume");
    private final String scenario = System.getProperty("civitas.smokeScenario", "");
    private final String world = "MarketAi-" + (resume == null ? run : resume);
    private final StringBuilder trace = new StringBuilder();
    private final List<String> chat = new CopyOnWriteArrayList<>();
    private boolean started;
    private volatile boolean finished;
    private volatile boolean setup;
    private volatile boolean resumeChecked;
    private volatile boolean guiBuyRequested;
    private volatile boolean guiBuyDone;
    private volatile boolean guiSellRequested;
    private volatile boolean guiSellDone;
    private volatile boolean oldQuoteChecked;
    private volatile boolean replayBuyChecked;
    private volatile boolean replaySellChecked;
    private volatile boolean failureWindowPassed;
    private int failureStage = -1;
    private boolean staleQuoteRequested;
    private boolean replayBuyRequested;
    private volatile boolean postBuyChecked;
    private volatile boolean restartReplayRequested;
    private volatile boolean restartReplayChecked;
    private volatile boolean sellReplayRequested;
    private long deadline;
    private volatile int ticks;
    private volatile int buySentTick = -1;
    private volatile int sellSentTick = -1;
    private int pendingSinceTick = -1;
    private Town town;
    private BuildingInstance market;
    private BuildingInstance warehouse;
    private BlockPos marketStationPos;
    private BlockPos originalPlayerPos;
    private String buyRequestId = "";
    private String sellRequestId = "";
    private String markerDigest = "";
    private String postBuyDigest = "";
    private String sellSettledDigest = "";
    private boolean screenObserved;
    private boolean screenDriveLogged;
    private boolean screenSkipLogged;
    private int screenChecks;
    private boolean screenChildLogged;
    private boolean screenRestartLogged;
    private final Map<String, String> failureReasons = new LinkedHashMap<>();
    private final List<PendingRejection> pendingRejections = new CopyOnWriteArrayList<>();

    private record PendingRejection(String reason, String visibleReason, String expectedDigest, boolean countKind) {
    }

    public MarketSmoke() {
        if (run == null || !("market".equals(scenario) || "market-recovery".equals(scenario))) {
            return;
        }
        if (!UUID.fromString(run).toString().equals(run)) {
            return;
        }
        NeoForge.EVENT_BUS.addListener(this::client);
        NeoForge.EVENT_BUS.addListener(this::clientChat);
        NeoForge.EVENT_BUS.addListener(this::server);
        deadline = System.nanoTime() + 300_000_000_000L;
    }

    private void note(String message) {
        trace.append(ticks).append(' ').append(message).append('\n');
        Civitas.LOGGER.info("R63 MARKET {}", message);
    }

    private void clientChat(ClientChatReceivedEvent event) {
        String text = event.getMessage().getString();
        chat.add(text);
        note("CLIENT CHAT " + text);
    }

    private void client(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        mc.options.pauseOnLostFocus = false;
        if (mc.screen instanceof net.minecraft.client.gui.screens.PauseScreen) {
            mc.setScreen(null);
        }
        if (finished || System.nanoTime() > deadline) {
            mc.stop();
            return;
        }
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
        }
        if (mc.screen instanceof TownScreen screen) {
            try {
                driveMarketScreen(screen);
            } catch (ReflectiveOperationException | AssertionError failure) {
                finish("FAIL market screen " + failure);
            }
        } else if (setup && ticks >= 40 && !screenObserved) {
            screenObserved = true;
            note("CLIENT screen after open=" + (mc.screen == null ? "null" : mc.screen.getClass().getName())
                    + " player=" + (mc.player != null));
        }
    }

    private void driveMarketScreen(TownScreen screen) throws ReflectiveOperationException {
        if (!screenDriveLogged) {
            screenDriveLogged = true;
            note("CLIENT TownScreen seen tab=" + screen.isMarketTab() + " setup=" + setup + " ticks=" + ticks);
        }
        if (!screen.isMarketTab()) {
            press(screen, "市场");
            note("CLIENT pressed market tab button");
            return;
        }
        if ((!setup && resume == null) || finished) {
            return;
        }
        var snapshotField = TownScreen.class.getDeclaredField("snapshot");
        snapshotField.setAccessible(true);
        CompoundTag snapshot = (CompoundTag) snapshotField.get(screen);
        CompoundTag wheat = wheatRow(snapshot);
        if (!screenSkipLogged && ticks > 160) {
            screenSkipLogged = true;
            note("CLIENT market screen state failureWindowPassed=" + failureWindowPassed
                    + " pending=" + pendingRejections.size() + " wheatStock=" + wheat.getInt("stock")
                    + " price=" + wheat.getInt("price") + " ticks=" + ticks);
        }
        if (resume == null) {
            if (!guiBuyRequested && failureWindowPassed && pendingRejections.isEmpty() && ticks >= 40
                    && wheat.getInt("stock") == INITIAL_WHEAT
                    && wheat.getInt("price") == 3) {
                check(snapshot.getBoolean("marketOpen"), "marketOpen false");
                check(snapshot.getInt("playerCurrency") == INITIAL_PLAYER_YUAN, "initial UI currency");
                check(screen.children().stream().anyMatch(child -> child instanceof Button button
                        && "买".equals(button.getMessage().getString())), "market page has no buy button");
                check(screen.children().stream().anyMatch(child -> child instanceof Button button
                        && "卖".equals(button.getMessage().getString())), "market page has no sell button");
                if (!screenChildLogged) {
                    screenChildLogged = true;
                    StringBuilder labels = new StringBuilder();
                    for (var child : screen.children()) {
                        labels.append(child.getClass().getSimpleName()).append(':')
                                .append(child instanceof Button button ? button.getMessage().getString() : "-")
                                .append(' ');
                    }
                    note("CLIENT market widgets " + labels);
                }
                note("CLIENT UI marketOpen=true wheatStock=" + wheat.getInt("stock")
                        + " wheatPrice=" + wheat.getInt("price")
                        + " playerYuan=" + snapshot.getInt("playerCurrency")
                        + " noticeBefore=" + screen.marketNotice()
                        + " icons=itemStacks from market snapshot rows=" + snapshot.getList("market", 10).size());
                pressItemButton(screen, "买", WHEAT, MarketManager.goods().indexOf(WHEAT));
                if (!screenChildLogged) {
                    screenChildLogged = true;
                    StringBuilder labels = new StringBuilder();
                    for (var child : screen.children()) {
                        labels.append(child.getClass().getSimpleName()).append(':')
                                .append(child instanceof Button button ? button.getMessage().getString() : "-")
                                .append(' ');
                    }
                    note("CLIENT market widgets " + labels);
                }
                buyRequestId = screen.lastMarketRequestId();
                check(!buyRequestId.isBlank(), "buy request id");
                guiBuyRequested = true;
                buySentTick = ticks;
                note("CLIENT pressed market buy button for wheat; request=" + buyRequestId);
            }
        } else if (!guiSellRequested && resumeChecked && restartReplayChecked && pendingRejections.isEmpty()
                && wheat.getInt("stock") == 16 && wheat.getInt("price") == 4) {
            check(snapshot.getInt("playerCurrency") == 7, "restart UI currency");
            note("CLIENT UI after restart wheatStock=" + wheat.getInt("stock")
                    + " wheatPrice=" + wheat.getInt("price")
                    + " playerYuan=" + snapshot.getInt("playerCurrency")
                    + " noticeAfterReplay=" + screen.marketNotice());
            pressItemButton(screen, "卖", WHEAT, MarketManager.goods().indexOf(WHEAT));
            sellRequestId = screen.lastMarketRequestId();
            check(!sellRequestId.isBlank() && !sellRequestId.equals(buyRequestId), "sell request id");
            guiSellRequested = true;
            sellSentTick = ticks;
            note("CLIENT pressed market sell button for wheat; request=" + sellRequestId);
        } else if (ticks > 100 && !screenRestartLogged) {
            screenRestartLogged = true;
            note("CLIENT restart market screen waiting sell: resumeChecked=" + resumeChecked
                    + " replayChecked=" + restartReplayChecked + " pending=" + pendingRejections.size()
                    + " stock=" + wheat.getInt("stock") + " price=" + wheat.getInt("price")
                    + " playerCurrency=" + snapshot.getInt("playerCurrency"));
        }
    }

    private static CompoundTag wheatRow(CompoundTag snapshot) {
        for (var element : snapshot.getList("market", 10)) {
            CompoundTag row = (CompoundTag) element;
            if (WHEAT.equals(row.getString("item"))) {
                return row;
            }
        }
        throw new AssertionError("market snapshot missing wheat");
    }

    private static void press(TownScreen screen, String label) {
        for (var child : screen.children()) {
            if (child instanceof Button button && button.active && label.equals(button.getMessage().getString())) {
                button.onPress();
                return;
            }
        }
        throw new AssertionError("missing button " + label);
    }

    /**
     * The market page lists goods in rules order; wheat is the second good.
     * Buy is the first of the two buttons on that row and sell the second.
     * Find the row through the button's own press callback position instead of
     * assuming a hard-coded widget index.
     */
    private static void pressItemButton(TownScreen screen, String label, String item, int itemIndex) {
        List<Button> buttons = new ArrayList<>();
        for (var child : screen.children()) {
            if (child instanceof Button button && label.equals(button.getMessage().getString())) {
                buttons.add(button);
            }
        }
        check(buttons.size() > itemIndex, "missing market button " + label + " for " + item);
        buttons.get(itemIndex).onPress();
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
            if ("market-recovery".equals(scenario)) {
                if (ticks == 40) recovery(level, player);
                return;
            }
            if (resume == null && !setup) {
                if (ticks < 20) {
                    return;
                }
                setup(level, player, server);
                setup = true;
                server.tickRateManager().setTickRate(TICK_RATE);
                TownManager.openNearest(player, 4);
                return;
            }
            if (resume != null && !resumeChecked) {
                if (ticks < 20) {
                    return;
                }
                verifyRestart(level, player);
                resumeChecked = true;
                server.tickRateManager().setTickRate(TICK_RATE);
                openViaMarketStation(level, player);
                return;
            }
            if (!pendingRejections.isEmpty()) {
                flushRejections(level, player);
            }
            if (resume == null) {
                monitorFresh(level, player);
            } else {
                monitorRestart(level, player);
            }
            if (resume == null && setup && !failureWindowPassed) {
                runFailures(level, player);
            }
        } catch (Throwable failure) {
            Civitas.LOGGER.error("R63 market fixture failed", failure);
            finish("FAIL " + failure);
        }
    }

    private void recovery(ServerLevel level, ServerPlayer player) throws Exception {
        String mode = System.getProperty("civitas.marketRecoveryMode");
        boolean committed = "committed".equals(mode);
        check(committed || "buy".equals(mode) || "sell".equals(mode), "unknown market recovery mode");
        boolean buy = committed || mode.equals("buy");
        String key = "r68-" + mode + "-" + (resume == null ? run : resume);
        if (resume == null) {
            setup(level, player, level.getServer());
            if (!buy) {
                check(MarketManager.playerBuy(player, town, WHEAT + "|17|3|seed-" + run, 1), "prepare sale");
                assertTrade(level, player, 16, 23, 4);
            }
            WheatTrade.setTestHook(point -> {
                if (!point.equals(committed ? "committed" : buy ? "player" : "both")) return;
                check(town.marketPending != null && key.equals(town.marketPending.getString("request"))
                        && town.hasMarketRequest(key) == committed, "unexpected order status");
                var boxes = TownStorage.marketContainers(level, town);
                int bagYuan = Banknotes.valueIn(List.of(player.getInventory()));
                int marketYuan = Banknotes.valueIn(boxes);
                check(bagYuan == (buy ? 7 : 11) && marketYuan == (committed ? 23 : buy ? 20 : 19)
                        && player.getInventory().countItem(Items.WHEAT) == (buy ? 1 : 0)
                        && MarketManager.stock(level, town, WHEAT) == (committed ? 16 : 17), "wrong crash state");
                level.getServer().getPlayerList().saveAll();
                level.getServer().saveAllChunks(false, true, false);
                TownSavedData.saveNow(level.getServer());
                try {
                    Files.writeString(Path.of("result-" + run + ".txt"), "CRASH MARKET " + key + " point=" + point
                            + " playerYuan=" + bagYuan + " marketYuan=" + marketYuan + " marketWheat=" + MarketManager.stock(level, town, WHEAT) + " playerWheat="
                            + player.getInventory().countItem(Items.WHEAT) + " player=" + player.getUUID()
                            + " restart fixture ready " + run + "\n" + trace);
                } catch (java.io.IOException ex) {
                    throw new AssertionError(ex);
                }
                // Only this explicitly opted-in isolated smoke JVM, never a running game.
                Runtime.getRuntime().halt(68);
            });
            try {
                CompoundTag action = new CompoundTag();
                action.putString("action", buy ? "market_buy" : "market_sell");
                action.putString("arg", WHEAT + (buy ? "|17|3|" : "|16|4|") + key);
                TownManager.handleAction(player, action);
                throw new AssertionError("missing crash checkpoint");
            } finally {
                WheatTrade.setTestHook(null);
            }
        }
        town = TownSavedData.get(level.getServer()).findTownOfPlayer(player.getUUID());
        check(town != null && town.marketPending == null && town.hasMarketRequest(key), "automatic recovery");
        assertTrade(level, player, buy ? 16 : 17, buy ? 23 : 19, buy ? 4 : 3);
        var boxes = TownStorage.marketContainers(level, town);
        String digest = slotDigest(boxes, player);
        String quote = WHEAT + (buy ? "|16|4|" : "|17|3|");
        check(!(buy ? MarketManager.playerBuy(player, town, quote + key, 1)
                : MarketManager.playerSell(player, town, quote + key, 1)), "replay accepted");
        // Supply an incomplete intent and verify both directions remain locked.
        town.marketPending = new CompoundTag();
        check(!MarketManager.playerBuy(player, town, quote + run, 1)
                && !MarketManager.playerSell(player, town, quote + run, 1)
                && digest.equals(slotDigest(boxes, player)), "missing evidence changed inventory");
        town.marketPending = null;
        check(buy ? MarketManager.playerSell(player, town, quote + run, 1)
                : MarketManager.playerBuy(player, town, quote + run, 1), "new trade failed");
        assertTrade(level, player, buy ? 17 : 16, buy ? 19 : 22, buy ? 3 : 4);
        check(town.marketRequests.size() == (buy ? 2 : 3) && town.hasMarketRequest(run), "receipt count");
        if (committed) {
            for (int i = 0; i < 257; i++) town.rememberMarketRequest("fixture-" + i);
            check(!town.marketRequests.contains(key) && town.hasMarketRequest(key)
                    && !MarketManager.playerBuy(player, town, WHEAT + "|17|3|" + key, 1), "evicted replay");
            assertTrade(level, player, 17, 19, 3);
            note("replay after eviction rejected");
        }
        finish("PASS MARKET RECOVERY " + key + " replayRejected missingEvidenceBlocked continued player=" + player.getUUID());
    }

    private void assertTrade(ServerLevel level, ServerPlayer player, int stock, int yuan, int price) {
        check(MarketManager.stock(level, town, WHEAT) == stock && MarketManager.price(level, town, WHEAT) == price
                && Banknotes.valueIn(TownStorage.marketContainers(level, town)) == yuan && drops(level).isEmpty()
                && goodsTotal(level, player) == INITIAL_WHEAT && yuanTotal(level, player) == TOTAL_YUAN,
                "settlement mismatch " + stock + "/" + yuan + "/" + price);
        note("marketWheat=" + stock + " marketYuan=" + yuan + " price=" + price + " wheatTotal=17 yuanTotal=30 drops=0");
    }

    private void setup(ServerLevel level, ServerPlayer player, MinecraftServer server) {
        level.getGameRules().getRule(GameRules.RULE_RANDOMTICKING).set(0, server);
        int surface = TownStructures.terrainTop(level, player.blockPosition().getX(), player.blockPosition().getZ());
        player.teleportTo(player.getX(), surface + 1.0D, player.getZ());
        check(TownManager.foundTown(player, player.blockPosition(), "MarketSmoke", "medieval_oak"),
                "could not found isolated town");
        town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
        check(town != null, "founded town missing");
        var modes = CivitasAiSavedData.getIfPresent(server);
        check(modes != null && modes.defaultMode() == ControlMode.NEW && modes.townMode(town.id) == ControlMode.NEW
                && CivitasAiRuntime.get(level).drivesThisLevel(), "market fixture requires default NEW");
        // The fixture uses a completed market to isolate the player-facing
        // trade UI; no villager needs to be spawned or employed for a player trade.
        for (var record : new ArrayList<>(town.citizens.values())) {
            var entity = level.getEntity(record.entityId);
            if (entity != null) {
                entity.discard();
            }
        }
        town.citizens.clear();
        BuildingInstance hall = town.buildingList().stream()
                .filter(b -> BuildingType.isKind(b.typeId, "town_hall")).findFirst().orElseThrow();
        for (BuildingInstance existing : new ArrayList<>(town.buildings.values())) {
            if (existing != hall && existing.type() != null) {
                TownStructures.clearSite(level, existing, false);
            }
        }
        SitePlots.removeSiteFence(level, hall);
        town.buildings.clear();
        town.proposals.clear();
        town.stock.clear();
        town.stockMigrated = true;
        warehouse = placeCompleted(level, town, "warehouse", town.center.getX() - 42, town.center.getZ() - 8);
        market = placeCompleted(level, town, "market", town.center.getX() + 4, town.center.getZ() - 8);
        check(town.market() != null && market.isOperational(), "completed market is not operational");
        List<Container> marketContainers = TownStorage.marketContainers(level, town);
        check(!marketContainers.isEmpty(), "market has no physical containers");
        check(TownStorage.count(marketContainers, WHEAT) == 0, "market wheat not initially empty");
        // Prepare only the real opening state: stock in the market's own
        // containers and banknotes in the player's normal main inventory.
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            player.getInventory().setItem(i, ItemStack.EMPTY);
        }
        check(TownStorage.insert(marketContainers, new ItemStack(Items.WHEAT, INITIAL_WHEAT)) == 0, "seed wheat");
        check(TownStorage.insert(marketContainers, new ItemStack(Banknotes.compose(INITIAL_MARKET_YUAN).getFirst()
                .getItem(), 1)) == 0, "seed market notes");
        check(player.getInventory().add(new ItemStack(Banknotes.compose(INITIAL_PLAYER_YUAN).getFirst().getItem(), 1)),
                "seed player note");
        check(TownStorage.count(marketContainers, WHEAT) == INITIAL_WHEAT, "initial market wheat");
        check(Banknotes.valueIn(marketContainers) == INITIAL_MARKET_YUAN, "initial market yuan");
        check(Banknotes.valueIn(List.of(player.getInventory())) == INITIAL_PLAYER_YUAN, "initial player yuan");
        check(MarketManager.stock(level, town, WHEAT) == INITIAL_WHEAT
                && MarketManager.price(level, town, WHEAT) == 3, "initial price");
        originalPlayerPos = player.blockPosition();
        marketStationPos = findStation(level, market);
        check(marketStationPos != null, "market station missing");
        note("SETUP world=" + world + " mode=NEW town=" + town.id + " market=" + market.id
                + " containers=" + marketContainers.size() + " station=" + marketStationPos
                + " wheat=" + INITIAL_WHEAT + " price=3 playerYuan=" + INITIAL_PLAYER_YUAN
                + " marketYuan=" + INITIAL_MARKET_YUAN + " warehouseContainers="
                + TownStorage.warehouseContainers(level, town).size());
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

    private static BlockPos findStation(ServerLevel level, BuildingInstance building) {
        int[] size = building.footprint();
        for (int x = 0; x < size[0]; x++) {
            for (int z = 0; z < size[1]; z++) {
                for (int y = 0; y < building.type().sizeY(); y++) {
                    BlockPos pos = new BlockPos(building.originX + x, building.originY + y, building.originZ + z);
                    if (level.getBlockState(pos).getBlock() instanceof StationBlock station
                            && "market".equals(station.kind())) {
                        return pos.immutable();
                    }
                }
            }
        }
        return null;
    }

    /**
     * Open the market through its real station block, the same right-click path
     * a player uses. The station sets guiTab=4 and sends the normal snapshot.
     */
    private void openViaMarketStation(ServerLevel level, ServerPlayer player) {
        check(level.getBlockState(marketStationPos).getBlock() instanceof StationBlock, "market station missing");
        var result = level.getBlockState(marketStationPos).useWithoutItem(level, player,
                new BlockHitResult(Vec3.atCenterOf(marketStationPos), Direction.UP, marketStationPos, false));
        check(result.consumesAction(), "station interaction did not open market UI");
        note("ENTRY station right-click handled at " + marketStationPos + " result=" + result);
    }

    /**
     * Drive the rejection matrix one request at a time. Server feedback reaches
     * the client chat on a later tick, so each request is queued and confirmed
     * asynchronously before the scratch inventory is restored and the next case
     * is staged. Every request still goes through TownManager.handleAction.
     */
    private void runFailures(ServerLevel level, ServerPlayer player) {
        if (!pendingRejections.isEmpty()) {
            return;
        }
        List<Container> marketContainers = TownStorage.marketContainers(level, town);
        int next = failureStage + 1;
        if (openingPlayer == null) {
            openingPlayer = copySlots(player.getInventory());
            openingMarket = copyContainers(marketContainers);
            openingPlayerPos = player.position();
            openingDigest = slotDigest(marketContainers, player);
        } else {
            // Every case starts again from the exact opening snapshot; no
            // temporary fixture state from a previous rejection can leak on.
            restoreContainers(marketContainers, openingMarket);
            restoreSlots(player.getInventory(), openingPlayer);
            player.teleportTo(openingPlayerPos.x, openingPlayerPos.y, openingPlayerPos.z);
            check(slotDigest(marketContainers, player).equals(openingDigest),
                    "could not restore opening state before failure case " + next);
        }
        String state;
        switch (next) {
            case 0 -> {
                // 1. Not a market good.
                state = slotDigest(marketContainers, player);
                requestRejection(level, player, "market_buy", "minecraft:bedrock", state, "不出售或收购", true);
            }
            case 1 -> {
                // 2. Player cannot afford 3 yuan (no notes at all).
                clearMain(player);
                state = slotDigest(marketContainers, player);
                requestRejection(level, player, "market_buy", WHEAT + "|17|3|r63-nofunds-" + run, state,
                        "你只有 0 元", true);
            }
            case 2 -> {
                // 3. Market has no wheat to sell.
                TownStorage.extract(marketContainers, WHEAT, INITIAL_WHEAT);
                state = slotDigest(marketContainers, player);
                requestRejection(level, player, "market_buy", WHEAT + "|0|5|r63-nostock-" + run, state,
                        "库存不足", true);
            }
            case 3 -> {
                // 4. Market containers full: no room for the payment notes.
                fillContainers(marketContainers);
                marketContainers.getFirst().setItem(0, new ItemStack(Items.WHEAT, INITIAL_WHEAT));
                state = slotDigest(marketContainers, player);
                requestRejection(level, player, "market_buy", WHEAT + "|17|3|r63-marketfull-" + run, state,
                        "市场容器已满", true);
            }
            case 4 -> {
                // 5. Market has no money to buy the player's wheat.
                TownStorage.extract(marketContainers, NOTE20, 1);
                player.getInventory().add(new ItemStack(Items.WHEAT, 1));
                state = slotDigest(marketContainers, player);
                requestRejection(level, player, "market_sell", WHEAT + "|17|3|r63-marketbroke-" + run, state,
                        "市场没有足够的钞票", true);
            }
            case 5 -> {
                // 6. Player backpack full: cannot accept the sale proceeds.
                for (int i = 0; i < 36; i++) {
                    player.getInventory().setItem(i, new ItemStack(Items.DIRT, 64));
                }
                // Keep two wheat in slot 0 so removing one still leaves the slot
                // occupied; the player then has no empty or mergeable slot for notes.
                player.getInventory().setItem(0, new ItemStack(Items.WHEAT, 2));
                state = slotDigest(marketContainers, player);
                requestRejection(level, player, "market_sell", WHEAT + "|17|3|r63-playerfull-" + run, state,
                        "背包已满", true);
            }
            case 6 -> {
                // 7. Non-member cannot trade, even with valid stock/money/distance.
                town.members.remove(player.getUUID());
                state = slotDigest(marketContainers, player);
                requestRejection(level, player, "market_buy", WHEAT + "|17|3|r63-visitor-" + run, state,
                        "只有城镇成员", true);
            }
            case 7 -> {
                // 8. Distance boundary: 25 blocks from the market core is rejected.
                town.members.put(player.getUUID(), new com.civitas.town.Member(player.getUUID(),
                        player.getName().getString(), com.civitas.town.Member.Role.FOUNDER));
                BlockPos far = market.corePos().offset(25, 0, 0);
                player.teleportTo(far.getX() + 0.5D, originalPlayerPos.getY(), far.getZ() + 0.5D);
                state = slotDigest(marketContainers, player);
                requestRejection(level, player, "market_buy", WHEAT + "|17|3|r63-far-" + run, state,
                        "离市场太远", true);
            }
            case 8 -> {
                // 9. A stale GUI quote (stock was 17, now the market has 16) must
                // not execute at the stale price; the live request is not recorded.
                TownStorage.extract(marketContainers, WHEAT, 1);
                state = slotDigest(marketContainers, player);
                requestRejection(level, player, "market_buy", WHEAT + "|17|3|r63-stale-" + run, state,
                        "报价已过期", true);
            }
            default -> {
                // The last case deliberately changed the market stock to make
                // its quote stale. Put the real opening stacks back before
                // opening the screen, so the UI is not left showing that
                // temporary fixture state.
                restoreContainers(marketContainers, openingMarket);
                restoreSlots(player.getInventory(), openingPlayer);
                player.teleportTo(openingPlayerPos.x, openingPlayerPos.y, openingPlayerPos.z);
                check(slotDigest(marketContainers, player).equals(openingDigest),
                        "failure matrix did not restore the opening state");
                check(!town.hasMarketRequest("r63-stale-" + run) && town.marketRequests.isEmpty(),
                        "failed requests must not be recorded");
                failureWindowPassed = true;
                note("FAILURE MATRIX PASS rejected=9 reasonKinds=" + failureReasons.size()
                        + " stateDigestUnchanged=true market=" + marketContainers.size()
                        + " containers openingDigest=" + openingDigest.substring(0, 12));
                TownManager.openNearest(player, 4);
            }
        }
    }

    private List<ItemStack> openingPlayer;
    private List<ItemStack> openingMarket;
    private Vec3 openingPlayerPos;
    private String openingDigest;

    private void requestRejection(ServerLevel level, ServerPlayer player, String action, String arg,
                                  String expectedState, String reason, boolean countKind) {
        requestRejection(level, player, action, arg, expectedState, reason, reason, countKind);
    }

    private void requestRejection(ServerLevel level, ServerPlayer player, String action, String arg,
                                  String expectedState, String reason, String visibleReason, boolean countKind) {
        List<Container> marketContainers = TownStorage.marketContainers(level, town);
        String digestBefore = slotDigest(marketContainers, player);
        check(digestBefore.equals(expectedState), "setup digest for " + reason);
        CompoundTag tag = new CompoundTag();
        tag.putString("action", action);
        tag.putString("target", "");
        tag.putString("arg", arg);
        chat.clear();
        TownManager.handleAction(player, tag);
        String digestAfter = slotDigest(marketContainers, player);
        check(digestBefore.equals(digestAfter), "rejected request changed inventory for " + reason);
        pendingRejections.add(new PendingRejection(reason, visibleReason, expectedState, countKind));
        pendingSinceTick = ticks;
        note("REJECT SENT " + reason + " immediateDigestUnchanged=true");
    }

    private void flushRejections(ServerLevel level, ServerPlayer player) {
        PendingRejection pending = pendingRejections.get(0);
        String reasonLine = chat.stream().filter(line -> line.contains(pending.visibleReason()))
                .findFirst().orElse(null);
        if (reasonLine == null) {
            check(ticks - pendingSinceTick < 100, "missing visible reason '" + pending.visibleReason()
                    + "' for " + pending.reason() + " in " + chat);
            return;
        }
        List<Container> marketContainers = TownStorage.marketContainers(level, town);
        String digestNow = slotDigest(marketContainers, player);
        check(digestNow.equals(pending.expectedDigest()), "rejected request changed state later: " + pending.reason());
        if (pending.countKind()) {
            failureReasons.put(pending.reason(), reasonLine);
        }
        pendingRejections.remove(0);
        pendingSinceTick = -1;
        failureStage++;
        note("REJECT PASS " + pending.reason() + " message=" + reasonLine + " digestUnchanged=true");
    }

    private void monitorFresh(ServerLevel level, ServerPlayer player) {
        List<Container> marketContainers = TownStorage.marketContainers(level, town);
        if (!guiBuyRequested) {
            check(ticks < 240, "market screen never exposed the buy button");
            return;
        }
        if (!guiBuyDone) {
            if (ticks < buySentTick + 120) {
                return;
            }
            check(ticks < buySentTick + 400, "buy did not settle");
            check(MarketManager.stock(level, town, WHEAT) == 16, "bought wheat stock");
            check(player.getInventory().countItem(Items.WHEAT) == 1, "bought wheat in player inventory");
            check(Banknotes.valueIn(marketContainers) == 23, "market money after buy");
            check(Banknotes.valueIn(List.of(player.getInventory())) == 7, "player money after buy");
            check(MarketManager.price(level, town, WHEAT) == 4, "price after buy");
            check(drops(level).isEmpty(), "buy dropped items");
            check(goodsTotal(level, player) == INITIAL_WHEAT && yuanTotal(level, player) + town.treasuryYuan == TOTAL_YUAN,
                    "buy conservation");
            check(town.hasMarketRequest(buyRequestId), "successful GUI request not recorded");
            check(chat.stream().anyMatch(line -> line.contains("买入 1 ×") && line.contains("花费 3 元")),
                    "buy success chat");
            guiBuyDone = true;
            postBuyDigest = slotDigest(marketContainers, player);
            note("BUY PASS via TownScreen button item=wheat qty=1 price=3 total=3"
                    + " marketWheat=16 playerWheat=1 marketYuan=23 playerYuan=7 newPrice=4 drops=0"
                    + " wheatTotal=17 yuanTotal=30 request=" + buyRequestId);
        }
        if (guiBuyDone && !oldQuoteChecked) {
            oldQuoteChecked = true;
            requestRejection(level, player, "market_buy", WHEAT + "|17|3|r63-oldquote-" + run, postBuyDigest,
                    "报价已过期", false);
            return;
        }
        if (guiBuyDone && oldQuoteChecked && !replayBuyChecked) {
            if (!pendingRejections.isEmpty()) {
                return;
            }
            replayBuyChecked = true;
            requestRejection(level, player, "market_buy", WHEAT + "|16|4|" + buyRequestId, postBuyDigest,
                    "重复的交易请求", false);
            return;
        }
        if (guiBuyDone && replayBuyChecked && !postBuyChecked) {
            if (!pendingRejections.isEmpty()) {
                return;
            }
            postBuyChecked = true;
            check(slotDigest(marketContainers, player).equals(postBuyDigest), "replay changed state");
            note("IDEMPOTENCY PASS oldQuoteRejected=true replayRejected=true digestUnchanged=true");
            saveMarker(level, player);
            note("STOP saved before restart request=" + buyRequestId + " digest=" + markerDigest.substring(0, 12));
            TownSavedData.saveNow(level.getServer());
            finish("PASS MARKET STOP tick=" + ticks + " world=" + world + " mode=NEW"
                    + " marketWheat=16 playerWheat=1 marketYuan=23 playerYuan=7 price=4"
                    + " drops=0 wheatTotal=17 yuanTotal=30 request=" + buyRequestId
                    + " restart fixture ready " + run);
        }
    }

    private void saveMarker(ServerLevel level, ServerPlayer player) {
        Properties marker = new Properties();
        marker.setProperty("mode", "market-bought");
        marker.setProperty("worldId", run);
        marker.setProperty("town", town.id.toString());
        marker.setProperty("market", market.id.toString());
        marker.setProperty("marketStation", marketStationPos.getX() + "," + marketStationPos.getY() + "," + marketStationPos.getZ());
        marker.setProperty("player", player.getUUID().toString());
        marker.setProperty("buyRequestId", buyRequestId);
        marker.setProperty("playerX", Double.toString(player.getX()));
        marker.setProperty("playerY", Double.toString(player.getY()));
        marker.setProperty("playerZ", Double.toString(player.getZ()));
        markerDigest = slotDigest(TownStorage.marketContainers(level, town), player);
        marker.setProperty("digest", markerDigest);
        marker.setProperty("marketWheat", Integer.toString(MarketManager.stock(level, town, WHEAT)));
        marker.setProperty("price", Integer.toString(MarketManager.price(level, town, WHEAT)));
        marker.setProperty("marketYuan", Integer.toString(Banknotes.valueIn(TownStorage.marketContainers(level, town))));
        marker.setProperty("playerYuan", Integer.toString(Banknotes.valueIn(List.of(player.getInventory()))));
        marker.setProperty("playerWheat", Integer.toString(player.getInventory().countItem(Items.WHEAT)));
        marker.setProperty("wheatTotal", Integer.toString(goodsTotal(level, player)));
        marker.setProperty("yuanTotal", Integer.toString(yuanTotal(level, player)));
        marker.setProperty("drops", Integer.toString(drops(level).size()));
        try (var out = Files.newOutputStream(Path.of("market-" + run + ".txt"))) {
            marker.store(out, "R63 market real-client restart checkpoint");
        } catch (Exception failure) {
            throw new AssertionError("could not save market marker", failure);
        }
    }

    private void verifyRestart(ServerLevel level, ServerPlayer player) {
        Properties marker = new Properties();
        try (var in = Files.newInputStream(Path.of("market-" + resume + ".txt"))) {
            marker.load(in);
        } catch (Exception failure) {
            throw new AssertionError("could not read market marker", failure);
        }
        TownSavedData data = TownSavedData.get(level.getServer());
        town = data.findTownOfPlayer(player.getUUID());
        check(town != null && town.id.toString().equals(marker.getProperty("town")), "same town after restart");
        market = town.market();
        check(market != null && market.id.toString().equals(marker.getProperty("market"))
                && market.isOperational(), "same completed market after restart");
        List<Container> marketContainers = TownStorage.marketContainers(level, town);
        check(!marketContainers.isEmpty(), "market containers after restart");
        String actualDigest = slotDigest(marketContainers, player);
        if (!actualDigest.equals(marker.getProperty("digest"))) {
            note("RESTART DIGEST MISMATCH expected=" + marker.getProperty("digest") + " actual=" + actualDigest
                    + " marketSlots=" + containerDetails(marketContainers)
                    + " playerSlots=" + inventoryDetails(player));
            throw new AssertionError("slot digest after restart");
        }
        check(MarketManager.stock(level, town, WHEAT) == 16 && MarketManager.price(level, town, WHEAT) == 4,
                "stock/price after restart");
        check(Banknotes.valueIn(marketContainers) == 23 && Banknotes.valueIn(List.of(player.getInventory())) == 7,
                "yuan after restart");
        check(player.getInventory().countItem(Items.WHEAT) == 1, "player wheat after restart");
        check(goodsTotal(level, player) == 17 && yuanTotal(level, player) == 30 && drops(level).isEmpty(),
                "conservation after restart");
        buyRequestId = marker.getProperty("buyRequestId");
        check(town.hasMarketRequest(buyRequestId), "buy request id was not persisted");
        markerDigest = marker.getProperty("digest");
        marketStationPos = findStation(level, market);
        check(marketStationPos != null, "market station after restart");
        note("RESTART PASS sameTown=true sameMarket=true samePlayer=" + player.getUUID()
                + " digest=" + marker.getProperty("digest").substring(0, 12)
                + " marketWheat=16 playerWheat=1 marketYuan=23 playerYuan=7 price=4 drops=0"
                + " persistedRequest=true");
        restartReplayRequested = true;
        requestRejection(level, player, "market_buy", WHEAT + "|16|4|" + buyRequestId, markerDigest,
                "重复的交易请求", false);
    }

    private void monitorRestart(ServerLevel level, ServerPlayer player) {
        List<Container> marketContainers = TownStorage.marketContainers(level, town);
        if (resumeChecked && restartReplayRequested && !restartReplayChecked) {
            if (!pendingRejections.isEmpty()) {
                return;
            }
            restartReplayChecked = true;
            check(slotDigest(marketContainers, player).equals(markerDigest), "restart replay changed state");
            note("RESTART IDEMPOTENCY PASS persisted request replay rejected without inventory change");
            return;
        }
        if (!guiSellRequested) {
            check(ticks < 240, "market screen never exposed the sell button after restart");
            return;
        }
        if (!guiSellDone) {
            if (ticks < sellSentTick + 120) {
                return;
            }
            check(ticks < sellSentTick + 400, "sell did not settle");
            check(MarketManager.stock(level, town, WHEAT) == INITIAL_WHEAT, "sold wheat stock");
            check(player.getInventory().countItem(Items.WHEAT) == 0, "sold wheat removed from player");
            check(Banknotes.valueIn(marketContainers) == 19, "market money after sell");
            check(Banknotes.valueIn(List.of(player.getInventory())) == 10, "player money after sell");
            check(MarketManager.price(level, town, WHEAT) == 3, "price after sell");
            check(drops(level).isEmpty(), "sell dropped items");
            check(goodsTotal(level, player) == INITIAL_WHEAT
                            && yuanTotal(level, player) + town.treasuryYuan == TOTAL_YUAN,
                    "sell conservation");
            check(town.hasMarketRequest(sellRequestId) && !sellRequestId.equals(buyRequestId),
                    "sell request not recorded");
            // The sell button quoted the live post-buy price (4 yuan), so the
            // sale must settle at that price, not the fixture's old 3 yuan.
            check(chat.stream().anyMatch(line -> line.contains("卖出 1 ×") && line.contains("净得 3 元") && line.contains("税 1 元")),
                    "sell success chat");
            guiSellDone = true;
            sellSettledDigest = slotDigest(marketContainers, player);
            note("SELL PASS via TownScreen button item=wheat qty=1 price=4 total=4"
                    + " marketWheat=17 playerWheat=0 marketYuan=19 playerYuan=10 treasury=1 newPrice=3 drops=0"
                    + " wheatTotal=17 yuanTotal=30 request=" + sellRequestId);
        }
        if (guiSellDone && !replaySellChecked) {
            if (!sellReplayRequested) {
                sellReplayRequested = true;
                requestRejection(level, player, "market_sell", WHEAT + "|17|3|" + sellRequestId,
                        sellSettledDigest, "重复的交易请求", false);
                return;
            }
            if (!pendingRejections.isEmpty()) {
                return;
            }
            replaySellChecked = true;
            check(slotDigest(marketContainers, player).equals(sellSettledDigest), "sell replay changed state");
            note("SELL IDEMPOTENCY PASS replay rejected without inventory change");
            finish("PASS MARKET RESTART tick=" + ticks + " world=" + world + " mode=NEW"
                    + " buy=wheat*1@3 sell=wheat*1@4 marketWheat=17 playerWheat=0"
                    + " marketYuan=19 playerYuan=10 treasury=1 price=3 drops=0 wheatTotal=17 yuanTotal=30"
                    + " guiButtons=2 stationEntry=handled buyRequest=" + buyRequestId
                    + " sellRequest=" + sellRequestId);
        }
    }

    private int goodsTotal(ServerLevel level, ServerPlayer player) {
        return MarketManager.stock(level, town, WHEAT) + player.getInventory().countItem(Items.WHEAT);
    }

    private int yuanTotal(ServerLevel level, ServerPlayer player) {
        return Banknotes.valueIn(TownStorage.marketContainers(level, town))
                + Banknotes.valueIn(List.of(player.getInventory()));
    }

    private static List<ItemEntity> drops(ServerLevel level) {
        return level.getEntitiesOfClass(ItemEntity.class, new AABB(level.getSharedSpawnPos()).inflate(256),
                e -> !e.isRemoved());
    }

    private static void fillContainers(List<Container> containers) {
        for (Container container : containers) {
            for (int i = 0; i < container.getContainerSize(); i++) {
                container.setItem(i, new ItemStack(Items.DIRT, 64));
            }
            container.setChanged();
        }
    }

    private static List<ItemStack> copySlots(Container container) {
        List<ItemStack> copy = new ArrayList<>();
        for (int i = 0; i < container.getContainerSize(); i++) {
            copy.add(container.getItem(i).copy());
        }
        return copy;
    }

    private static void restoreSlots(Container container, List<ItemStack> slots) {
        for (int i = 0; i < container.getContainerSize(); i++) {
            container.setItem(i, i < slots.size() ? slots.get(i).copy() : ItemStack.EMPTY);
        }
        container.setChanged();
    }

    private static List<ItemStack> copyContainers(List<Container> containers) {
        List<ItemStack> copy = new ArrayList<>();
        for (Container container : containers) {
            copy.addAll(copySlots(container));
        }
        return copy;
    }

    private static void restoreContainers(List<Container> containers, List<ItemStack> stacks) {
        int index = 0;
        for (Container container : containers) {
            for (int i = 0; i < container.getContainerSize(); i++) {
                container.setItem(i, index < stacks.size() ? stacks.get(index).copy() : ItemStack.EMPTY);
                index++;
            }
            container.setChanged();
        }
    }

    private static void clearMain(ServerPlayer player) {
        for (int i = 0; i < 36; i++) {
            player.getInventory().setItem(i, ItemStack.EMPTY);
        }
        player.getInventory().setChanged();
    }

    private static String slotDigest(List<Container> market, ServerPlayer player) {
        // Short stable fingerprint. Properties.store escapes ':' and '=' in
        // values, which made the old raw digest hard to compare after load;
        // a hex digest also keeps the checkpoint file small and auditable.
        StringBuilder raw = new StringBuilder();
        for (Container container : market) {
            for (int i = 0; i < container.getContainerSize(); i++) {
                ItemStack stack = container.getItem(i);
                raw.append(container.getClass().getSimpleName()).append(':').append(i).append('=')
                        .append(stack.isEmpty() ? "-" : stack.getItem() + "*" + stack.getCount()).append(';');
            }
        }
        raw.append("|player|");
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            ItemStack stack = player.getInventory().getItem(i);
            raw.append(i).append('=').append(stack.isEmpty() ? "-" : stack.getItem() + "*" + stack.getCount()).append(';');
        }
        try {
            byte[] hash = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(raw.toString().getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(hash);
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static String containerDetails(List<Container> market) {
        StringBuilder raw = new StringBuilder();
        for (int c = 0; c < market.size(); c++) {
            Container container = market.get(c);
            for (int i = 0; i < container.getContainerSize(); i++) {
                ItemStack stack = container.getItem(i);
                if (!stack.isEmpty()) {
                    raw.append(c).append(':').append(i).append('=')
                            .append(stack.getItem() + "*" + stack.getCount()).append('|');
                }
            }
        }
        return raw.toString();
    }

    private static String inventoryDetails(ServerPlayer player) {
        StringBuilder raw = new StringBuilder();
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (!stack.isEmpty()) {
                raw.append(i).append('=').append(stack.getItem() + "*" + stack.getCount()).append('|');
            }
        }
        return raw.toString();
    }

    private void freezeAndFinish(MinecraftServer server, String outcome) {
        server.tickRateManager().setFrozen(true);
        finish(outcome);
    }

    private void finish(String outcome) {
        try {
            Files.writeString(Path.of("result-" + run + ".txt"), outcome + "\n" + trace, StandardCharsets.UTF_8);
        } catch (Exception failure) {
            Civitas.LOGGER.error("Could not write market fixture report", failure);
        }
        finished = true;
    }

    private static void check(boolean ok, String message) {
        if (!ok) {
            throw new AssertionError(message);
        }
    }
}
