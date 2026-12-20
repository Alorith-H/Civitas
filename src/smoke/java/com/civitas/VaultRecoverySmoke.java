package com.civitas;

import com.civitas.ai.core.ControlMode;
import com.civitas.ai.mc.CivitasAiRuntime;
import com.civitas.ai.mc.CivitasAiSavedData;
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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import net.minecraft.client.Minecraft;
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
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * R67 isolated real-client crash-recovery fixture. Each fresh run is its own
 * Gradle-launched Java client, a new flat NEW world under an isolated gameDir,
 * and deliberately terminates only that dedicated client at a named vault
 * transaction point via the test hook. The production path never calls halt.
 * The same save is then reopened to prove one automatic recovery and continued
 * trading. This is controlled process termination, not physical power loss.
 */
@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class VaultRecoverySmoke {
    private static final String NOTE100 = "civitas:note_100";
    private static final String NOTE20 = "civitas:note_20";
    private static final String NOTE5 = "civitas:note_5";
    private static final String NOTE1 = "civitas:note_1";
    private static final int TICK_RATE = 80;
    private static final int OPENING_PLAYER_YUAN = 126;
    private static final int SEED_DEPOSIT = 120;
    private static final int SEED_BALANCE = 120;
    private static final int SEED_RESERVE = 120;
    private static final int SEED_PLAYER_YUAN = 6;
    private static final String[] MODES = {"deposit-take", "withdraw-take", "deposit-put", "withdraw-debit"};

    private final String run = System.getProperty("civitas.smoke");
    private final String resume = System.getProperty("civitas.resume");
    private final String scenario = System.getProperty("civitas.smokeScenario", "");
    private final String mode = System.getProperty("civitas.vaultRecoveryMode", "deposit-take");
    private final String world = "VaultRecoveryAi-" + (resume == null ? run : resume);
    private final StringBuilder trace = new StringBuilder();
    private volatile boolean finished;
    private volatile boolean setup;
    private volatile boolean resumed;
    private boolean started;
    private int ticks;
    private int stage;
    private long stageSince;
    private boolean hookInstalled;
    private Town town;
    private BuildingInstance hall;
    private BlockPos vaultPos;
    private String seedRequest;
    private String crashRequest;
    private String markerDigest = "";
    private boolean recoverySeen;

    public VaultRecoverySmoke() {
        if (run == null || !"vault-recovery".equals(scenario)) {
            return;
        }
        if (!UUID.fromString(run).toString().equals(run)) {
            return;
        }
        NeoForge.EVENT_BUS.addListener(this::client);
        NeoForge.EVENT_BUS.addListener(this::server);
    }

    private void note(String message) {
        trace.append(ticks).append(' ').append(message).append('\n');
        Civitas.LOGGER.info("R67 VAULT-RECOVERY {}", message);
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
            if (resume == null && !setup) {
                if (ticks < 20) {
                    return;
                }
                setup(level, player, server);
                setup = true;
                server.tickRateManager().setTickRate(TICK_RATE);
                return;
            }
            if (resume != null && !resumed) {
                if (ticks < 20) {
                    return;
                }
                verifyRestartStart(level, player, server);
                resumed = true;
                server.tickRateManager().setTickRate(TICK_RATE);
                return;
            }
            if (resume == null) {
                monitorFresh(level, player, server);
            } else {
                monitorRestart(level, player, server);
            }
        } catch (Throwable failure) {
            Civitas.LOGGER.error("R67 vault recovery fixture failed", failure);
            finish("FAIL " + failure);
        }
    }

    private void setup(ServerLevel level, ServerPlayer player, MinecraftServer server) {
        check(java.util.Arrays.asList(MODES).contains(mode), "unknown recovery mode " + mode);
        level.getGameRules().getRule(GameRules.RULE_RANDOMTICKING).set(0, server);
        int surface = TownStructures.terrainTop(level, player.blockPosition().getX(), player.blockPosition().getZ());
        player.teleportTo(player.getX(), surface + 1.0D, player.getZ());
        check(TownManager.foundTown(player, player.blockPosition(), "VaultRecoverySmoke", "medieval_oak"),
                "could not found isolated town");
        town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
        check(town != null, "founded town missing");
        var modes = CivitasAiSavedData.getIfPresent(server);
        check(modes != null && modes.defaultMode() == ControlMode.NEW && modes.townMode(town.id) == ControlMode.NEW
                && CivitasAiRuntime.get(level).drivesThisLevel(), "vault recovery fixture requires default NEW");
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
        clearMain(player);
        check(player.getInventory().add(new ItemStack(item(NOTE100), 1))
                && player.getInventory().add(new ItemStack(item(NOTE20), 1))
                && player.getInventory().add(new ItemStack(item(NOTE5), 1))
                && player.getInventory().add(new ItemStack(item(NOTE1), 1)), "seed player notes");
        check(Banknotes.valueIn(List.of(player.getInventory())) == OPENING_PLAYER_YUAN, "opening player yuan");
        note("SETUP world=" + world + " mode=NEW town=" + town.id + " hall=" + hall.id + " hallPos="
                + hall.corePos() + " player=" + player.getUUID() + " recoveryMode=" + mode
                + " openingPlayerYuan=" + OPENING_PLAYER_YUAN + " treasury=0 marketYuan=0");
        stage = 0;
        stageSince = ticks;
    }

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
        if (stage == 0) {
            if (ticks - stageSince < 20) {
                return;
            }
            // Real player entry for the seed deposit. The first attempt may
            // report the proposed chest location; walk to the public frontage
            // and retry the same request id, exactly as in R65/R66.
            BlockPos suggested = VaultManager.suggestedVaultSite(level, town);
            check(suggested != null && !town.hasVaultPos, "no suggested vault site");
            movePlayerToVaultAccess(level, player, suggested);
            seedRequest = "r67-seed-" + run;
            int result = command(server, player, "civitas vault deposit " + SEED_DEPOSIT + " " + seedRequest);
            vaultPos = town.vaultPos().orElse(null);
            if (result != 1 || vaultPos == null) {
                // If first-use placement picked a neighbouring site, walk to it
                // and retry; rejected attempts commit nothing.
                BlockPos actual = VaultManager.suggestedVaultSite(level, town);
                if (actual == null) {
                    throw new AssertionError("seed deposit failed and no vault site is available");
                }
                movePlayerToVaultAccess(level, player, actual);
                result = command(server, player, "civitas vault deposit " + SEED_DEPOSIT + " " + seedRequest);
                vaultPos = town.vaultPos().orElse(null);
            }
            Container vault = vaultPos == null ? null : TownStorage.containerAt(level, vaultPos);
            check(result == 1 && vault != null && town.vaultBalance(player.getUUID()) == SEED_BALANCE
                    && Banknotes.valueIn(vault) == SEED_RESERVE && playerYuan(player) == SEED_PLAYER_YUAN
                    && town.vaultJournal.size() == 1 && town.vaultRequests.contains(seedRequest)
                    && town.vaultPending == null, "seed deposit state mismatch result=" + result
                    + " vault=" + vaultPos + " account=" + town.vaultBalance(player.getUUID())
                    + " reserve=" + (vault == null ? -1 : Banknotes.valueIn(vault))
                    + " playerYuan=" + playerYuan(player) + " journal=" + town.vaultJournal.size());
            check(town.treasuryYuan == 0 && Banknotes.valueIn(TownStorage.marketContainers(level, town)) == 0
                    && drops(level).isEmpty(), "seed deposit leaked or dropped");
            check(player.distanceToSqr(net.minecraft.world.phys.Vec3.atCenterOf(vaultPos))
                    <= VaultManager.ACCESS_RANGE * VaultManager.ACCESS_RANGE, "player outside vault range");
            markerDigest = snapshotDigest(level, player);
            note("SEED PASS vault=" + vaultPos.toShortString() + " playerYuan=" + OPENING_PLAYER_YUAN + "->"
                    + playerYuan(player) + " reserve=0->" + SEED_RESERVE + " account=0->" + SEED_BALANCE
                    + " journal=1 treasury=0 marketYuan=0 drops=0 digest=" + markerDigest.substring(0, 12));
            stage = 1;
            stageSince = ticks;
            return;
        }
        if (stage == 1) {
            if (ticks - stageSince < 5) {
                return;
            }
            crashRequest = "r67-crash-" + mode + "-" + run;
            String crashPoint;
            switch (mode) {
                case "deposit-take" -> {
                    crashPoint = "deposit-after-take";
                    note("CRASH-POINT mode=" + mode + " command=civitas vault deposit 5 " + crashRequest
                            + " expectation=rollback-to-before");
                }
                case "withdraw-take" -> {
                    crashPoint = "withdraw-after-take";
                    note("CRASH-POINT mode=" + mode + " command=civitas vault withdraw 20 " + crashRequest
                            + " expectation=rollback-to-before");
                }
                case "deposit-put" -> {
                    crashPoint = "deposit-after-put";
                    note("CRASH-POINT mode=" + mode + " command=civitas vault deposit 5 " + crashRequest
                            + " expectation=roll-forward-after");
                }
                case "withdraw-debit" -> {
                    crashPoint = "withdraw-after-debit";
                    note("CRASH-POINT mode=" + mode + " command=civitas vault withdraw 20 " + crashRequest
                            + " expectation=roll-forward-after");
                }
                default -> throw new AssertionError("unknown recovery mode " + mode);
            }
            hookInstalled = true;
            VaultManager.setTestHook(point -> {
                if (hookInstalled && crashPoint.equals(point)) {
                    hookInstalled = false;
                    controlledTermination(level, player, crashPoint);
                }
            });
            int commandResult;
            if (mode.startsWith("deposit")) {
                int amount = "deposit-take".equals(mode) ? 5 : 5;
                commandResult = command(server, player, "civitas vault deposit " + amount + " " + crashRequest);
            } else {
                commandResult = command(server, player, "civitas vault withdraw 20 " + crashRequest);
            }
            VaultManager.clearTestHook();
            throw new AssertionError("controlled crash point " + crashPoint + " was not reached; commandResult="
                    + commandResult);
        }
    }

    /**
     * Dedicated fixture JVM only: flush the durable state that production
     * wrote before this named point, write a CRASH report, then halt without
     * running Minecraft's normal save/shutdown hooks.
     */
    private void controlledTermination(ServerLevel level, ServerPlayer player, String point) {
        VaultManager.flushForTest(level);
        CompoundTag pending = town.vaultPending;
        check(pending != null && !pending.isEmpty(), "crash point has no durable pending intent");
        check(pending.getString("requestId").equals(crashRequest), "pending request mismatch");
        saveCrashMarker(level, player, point, pending);
        String outcome = "CRASH VAULT-RECOVERY mode=" + mode + " point=" + point + " world=" + world
                + " run=" + run + " player=" + player.getUUID() + " vault=" + vaultPos.toShortString()
                + " pendingRequest=" + pending.getString("requestId") + " pendingOp=" + pending.getString("op")
                + " pendingOldBalance=" + pending.getInt("oldBalance") + " pendingNewBalance="
                + pending.getInt("newBalance") + " playerYuanNow=" + playerYuan(player) + " reserveNow="
                + Banknotes.valueIn(TownStorage.containerAt(level, vaultPos)) + " accountNow="
                + town.vaultBalance(player.getUUID()) + " restart fixture ready " + run;
        try {
            Files.writeString(Path.of("result-" + run + ".txt"), outcome + "\n" + trace, StandardCharsets.UTF_8);
        } catch (Exception failure) {
            throw new AssertionError("could not write controlled crash report", failure);
        }
        Civitas.LOGGER.warn("R67 controlled test-client termination at {} (dedicated isolated JVM, not a user process)",
                point);
        // Intentional abrupt exit of this Gradle-launched test client only.
        Runtime.getRuntime().halt(0);
    }

    private void saveCrashMarker(ServerLevel level, ServerPlayer player, String point, CompoundTag pending) {
        Properties marker = new Properties();
        marker.setProperty("run", run);
        marker.setProperty("mode", mode);
        marker.setProperty("point", point);
        marker.setProperty("world", world);
        marker.setProperty("town", town.id.toString());
        marker.setProperty("player", player.getUUID().toString());
        marker.setProperty("vaultPos", vaultPos.toShortString());
        marker.setProperty("seedRequest", seedRequest);
        marker.setProperty("crashRequest", crashRequest);
        marker.setProperty("op", pending.getString("op"));
        marker.setProperty("yuan", Integer.toString(pending.getInt("yuan")));
        marker.setProperty("oldBalance", Integer.toString(pending.getInt("oldBalance")));
        marker.setProperty("newBalance", Integer.toString(pending.getInt("newBalance")));
        marker.setProperty("playerYuanAtCrash", Integer.toString(playerYuan(player)));
        marker.setProperty("reserveAtCrash", Integer.toString(Banknotes.valueIn(TownStorage.containerAt(level, vaultPos))));
        marker.setProperty("accountAtCrash", Integer.toString(town.vaultBalance(player.getUUID())));
        marker.setProperty("journalAtCrash", Integer.toString(town.vaultJournal.size()));
        marker.setProperty("seedDigest", markerDigest);
        try (var out = Files.newOutputStream(Path.of("vault-recovery-" + run + ".txt"))) {
            marker.store(out, "R67 controlled termination checkpoint");
        } catch (Exception failure) {
            throw new AssertionError("could not save vault recovery marker", failure);
        }
    }

    private void verifyRestartStart(ServerLevel level, ServerPlayer player, MinecraftServer server) {
        Properties marker = new Properties();
        try (var in = Files.newInputStream(Path.of("vault-recovery-" + resume + ".txt"))) {
            marker.load(in);
        } catch (Exception failure) {
            throw new AssertionError("could not read vault recovery marker", failure);
        }
        check(mode.equals(marker.getProperty("mode")), "recovery mode mismatch");
        town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
        check(town != null && town.id.toString().equals(marker.getProperty("town")), "same town after crash restart");
        check(player.getUUID().toString().equals(marker.getProperty("player")), "same player after crash restart");
        vaultPos = parsePos(marker.getProperty("vaultPos"));
        check(town.hasVaultPos && town.vaultPos().orElseThrow().equals(vaultPos), "same persisted vault position");
        seedRequest = marker.getProperty("seedRequest");
        crashRequest = marker.getProperty("crashRequest");
        markerDigest = marker.getProperty("seedDigest");
        // Automatic recovery runs in VaultManager.onServerTick before town
        // simulation; by this point the durable intent must be resolved.
        check(town.vaultPending == null || town.vaultPending.isEmpty(), "automatic recovery did not clear intent");
        recoverySeen = true;
        Container vault = TownStorage.containerAt(level, vaultPos);
        check(vault != null && level.getBlockEntity(vaultPos) != null, "vault block/container missing after restart");
        String op = marker.getProperty("op");
        boolean deposit = "deposit".equals(op);
        int yuan = Integer.parseInt(marker.getProperty("yuan"));
        int oldBalance = Integer.parseInt(marker.getProperty("oldBalance"));
        int newBalance = Integer.parseInt(marker.getProperty("newBalance"));
        boolean rollForward = mode.equals("deposit-put") || mode.equals("withdraw-debit");
        int expectedBalance = rollForward ? newBalance : oldBalance;
        int expectedReserve = rollForward ? (deposit ? SEED_RESERVE + yuan : SEED_RESERVE - yuan) : SEED_RESERVE;
        int expectedPlayer = rollForward ? (deposit ? SEED_PLAYER_YUAN - yuan : SEED_PLAYER_YUAN + yuan)
                : SEED_PLAYER_YUAN;
        check(town.vaultBalance(player.getUUID()) == expectedBalance, "recovered account mismatch expected="
                + expectedBalance + " actual=" + town.vaultBalance(player.getUUID()));
        check(Banknotes.valueIn(vault) == expectedReserve, "recovered reserve mismatch expected=" + expectedReserve
                + " actual=" + Banknotes.valueIn(vault));
        check(playerYuan(player) == expectedPlayer, "recovered player notes mismatch expected=" + expectedPlayer
                + " actual=" + playerYuan(player));
        check(town.vaultRequests.contains(seedRequest), "seed request missing after recovery");
        if (rollForward) {
            check(town.vaultRequests.contains(crashRequest), "rolled-forward request id missing");
            check(town.vaultJournal.size() == 2, "rolled-forward journal expected 2 entries but got "
                    + town.vaultJournal.size());
            check(town.vaultJournal.get(1).startsWith("COMMITTED|" + op + "|")
                    && town.vaultJournal.get(1).contains("|" + crashRequest + "|"), "recovered journal format");
        } else {
            check(!town.vaultRequests.contains(crashRequest), "rolled-back request must not be committed");
            check(town.vaultJournal.size() == 1, "rolled-back journal must stay at 1");
        }
        check(town.treasuryYuan == 0, "treasury changed during vault recovery");
        check(Banknotes.valueIn(TownStorage.marketContainers(level, town)) == 0, "market float changed");
        check(physicalYuan(level, player) == OPENING_PLAYER_YUAN, "physical yuan not conserved after recovery");
        check(netWorth(level, player) == OPENING_PLAYER_YUAN, "net worth not conserved after recovery");
        check(drops(level).isEmpty(), "items dropped during crash/recovery");
        note("RECOVERY PASS mode=" + mode + " op=" + op + " yuan=" + yuan + " expected="
                + (rollForward ? "roll-forward" : "rollback") + " pendingCleared=true sameTown=true samePlayer="
                + player.getUUID() + " sameVault=" + vaultPos.toShortString() + " playerYuan=" + expectedPlayer
                + " reserve=" + expectedReserve + " account=" + expectedBalance + " journal="
                + town.vaultJournal.size() + " physicalYuan=" + OPENING_PLAYER_YUAN + " netWorth="
                + netWorth(level, player) + " drops=0");
        stage = 2;
        stageSince = ticks;
    }

    private void monitorRestart(ServerLevel level, ServerPlayer player, MinecraftServer server) {
        if (stage == 2) {
            if (ticks - stageSince < 5) {
                return;
            }
            // The earlier committed seed is always a committed request. The
            // crashed request is committed only when recovery rolled forward;
            // in rollback modes it is a valid uncommitted retry that must be
            // applied exactly once, with every later replay rejected.
            boolean rolledForward = mode.equals("deposit-put") || mode.equals("withdraw-debit");
            boolean depositCrash = mode.startsWith("deposit");
            int journalBefore = town.vaultJournal.size();
            int reserveBefore = Banknotes.valueIn(TownStorage.containerAt(level, vaultPos));
            int balanceBefore = town.vaultBalance(player.getUUID());
            int playerBefore = playerYuan(player);
            String stateBefore = snapshotDigest(level, player);
            check(!VaultManager.deposit(player, town, SEED_DEPOSIT, seedRequest).ok(), "replayed seed deposit accepted");
            if (rolledForward) {
                if (depositCrash) {
                    check(!VaultManager.deposit(player, town, 5, crashRequest).ok(),
                            "replayed committed crash deposit accepted");
                } else {
                    check(!VaultManager.withdraw(player, town, 20, crashRequest).ok(),
                            "replayed committed crash withdraw accepted");
                }
                check(snapshotDigest(level, player).equals(stateBefore), "committed replay changed state");
                note("REPLAY PASS recovery=roll-forward crashRequestRejected=true seedRequestRejected=true"
                        + " digestUnchanged=true account=" + balanceBefore + " reserve=" + reserveBefore
                        + " playerYuan=" + playerBefore + " journal=" + journalBefore);
            } else {
                // Retry the rolled-back request once. It must commit exactly
                // one transaction, and its next replay must be rejected.
                var retry = depositCrash ? VaultManager.deposit(player, town, 5, crashRequest)
                        : VaultManager.withdraw(player, town, 20, crashRequest);
                check(retry.ok(), "retry of rolled-back request failed: " + retry.message());
                int expectedBalance = depositCrash ? balanceBefore + 5 : balanceBefore - 20;
                int expectedReserve = depositCrash ? reserveBefore + 5 : reserveBefore - 20;
                int expectedPlayer = depositCrash ? playerBefore - 5 : playerBefore + 20;
                check(town.vaultBalance(player.getUUID()) == expectedBalance
                        && Banknotes.valueIn(TownStorage.containerAt(level, vaultPos)) == expectedReserve
                        && playerYuan(player) == expectedPlayer && town.vaultJournal.size() == journalBefore + 1
                        && town.vaultRequests.contains(crashRequest), "rolled-back retry accounting mismatch");
                String afterRetry = snapshotDigest(level, player);
                var second = depositCrash ? VaultManager.deposit(player, town, 5, crashRequest)
                        : VaultManager.withdraw(player, town, 20, crashRequest);
                check(!second.ok(), "second replay of retried crash request accepted");
                check(snapshotDigest(level, player).equals(afterRetry), "second replay changed state");
                check(physicalYuan(level, player) == OPENING_PLAYER_YUAN
                        && netWorth(level, player) == OPENING_PLAYER_YUAN && drops(level).isEmpty(),
                        "retry after rollback broke conservation");
                note("REPLAY PASS recovery=rollback retryCommittedOnce=true secondReplayRejected=true"
                        + " seedRequestRejected=true account=" + balanceBefore + "->" + expectedBalance
                        + " reserve=" + reserveBefore + "->" + expectedReserve + " playerYuan=" + playerBefore
                        + "->" + expectedPlayer + " journal=" + journalBefore + "->"
                        + (journalBefore + 1) + " physicalYuan=" + OPENING_PLAYER_YUAN + " drops=0");
            }
            stage = 3;
            stageSince = ticks;
            return;
        }
        if (stage == 3) {
            if (ticks - stageSince < 5) {
                return;
            }
            // A fresh, distinct request must still be able to trade and
            // conserve the same opening 126 yuan afterwards.
            int journalBefore = town.vaultJournal.size();
            boolean depositNext = mode.startsWith("withdraw");
            String nextRequest = "r67-after-recovery-" + run;
            int rc = depositNext
                    ? command(server, player, "civitas vault deposit 5 " + nextRequest)
                    : command(server, player, "civitas vault withdraw 10 " + nextRequest);
            check(rc == 1, "post-recovery transaction failed rc=" + rc);
            int balance = town.vaultBalance(player.getUUID());
            int reserve = Banknotes.valueIn(TownStorage.containerAt(level, vaultPos));
            int pocket = playerYuan(player);
            check(balance == reserve, "post-recovery account/reserve mismatch account=" + balance + " reserve="
                    + reserve);
            check(town.vaultRequests.contains(nextRequest) && town.vaultJournal.size() == journalBefore + 1,
                    "post-recovery request/journal mismatch");
            check(physicalYuan(level, player) == OPENING_PLAYER_YUAN
                    && netWorth(level, player) == OPENING_PLAYER_YUAN && drops(level).isEmpty(),
                    "post-recovery conservation failed physical=" + physicalYuan(level, player) + " netWorth="
                    + netWorth(level, player));
            note("CONTINUE PASS afterRecovery=" + (depositNext ? "deposit 5" : "withdraw 10") + " account="
                    + balance + " reserve=" + reserve + " playerYuan=" + pocket + " physicalYuan="
                    + physicalYuan(level, player) + " netWorth=" + netWorth(level, player) + " journal="
                    + town.vaultJournal.size() + " drops=0");
            TownSavedData.saveNow(server);
            finish("PASS VAULT-RECOVERY tick=" + ticks + " world=" + world + " mode=NEW recoveryMode=" + mode
                    + " controlledTermination=true pendingCleared=true player=" + player.getUUID() + " vault="
                    + vaultPos.toShortString() + " account=" + balance + " reserve=" + reserve + " playerYuan="
                    + pocket + " physicalYuan=126 netWorth=126 treasury=0 marketYuan=0 replayRejected=true"
                    + " continuedTrade=true journal=" + town.vaultJournal.size() + " drops=0");
        }
    }

    private int playerYuan(ServerPlayer player) {
        return Banknotes.valueIn(List.of(player.getInventory()));
    }

    private int physicalYuan(ServerLevel level, ServerPlayer player) {
        Container vault = TownStorage.containerAt(level, vaultPos);
        return Banknotes.valueIn(List.of(player.getInventory()))
                + (vault == null ? 0 : Banknotes.valueIn(vault))
                + Banknotes.valueIn(TownStorage.marketContainers(level, town))
                + Banknotes.valueIn(TownStorage.warehouseContainers(level, town));
    }

    private int netWorth(ServerLevel level, ServerPlayer player) {
        Container vault = TownStorage.containerAt(level, vaultPos);
        int reserve = vault == null ? 0 : Banknotes.valueIn(vault);
        return physicalYuan(level, player) - reserve + town.vaultBalance(player.getUUID()) + town.treasuryYuan;
    }

    private static List<net.minecraft.world.entity.item.ItemEntity> drops(ServerLevel level) {
        return level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class,
                new net.minecraft.world.phys.AABB(level.getSharedSpawnPos()).inflate(256),
                e -> !e.isRemoved());
    }

    private static void clearMain(ServerPlayer player) {
        for (int i = 0; i < 36; i++) {
            player.getInventory().setItem(i, ItemStack.EMPTY);
        }
        player.getInventory().setChanged();
    }

    private String snapshotDigest(ServerLevel level, ServerPlayer player) {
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
                .append("|treasury=").append(town.treasuryYuan);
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
                    if (player.distanceToSqr(net.minecraft.world.phys.Vec3.atCenterOf(feet)) > 4096.0D) {
                        continue;
                    }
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
            Civitas.LOGGER.error("Could not write vault recovery fixture report", failure);
        }
        finished = true;
    }

    private static void check(boolean ok, String message) {
        if (!ok) {
            throw new AssertionError(message);
        }
    }
}
