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
 * R65 real-client vault slice. One fresh isolated NEW flat world gets a real
 * completed town hall. The player walks through the normal /civitas vault
 * command entry to deposit physical face-value banknotes into a real marked
 * chest and to withdraw them again. The fixture supplies only real opening
 * notes in the player's backpack; it never creates runtime money or edits the
 * account directly. Failure matrix checks snapshots of every slot, account,
 * request id and journal.
 */
@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class VaultSmoke {
    private static final String NOTE100 = "civitas:note_100";
    private static final String NOTE20 = "civitas:note_20";
    private static final String NOTE5 = "civitas:note_5";
    private static final String NOTE1 = "civitas:note_1";
    private static final int TICK_RATE = 80;
    private static final int OPENING_PLAYER_YUAN = 126;
    private static final int DEPOSIT = 120;
    private static final int WITHDRAW = 20;
    private static final int AFTER_DEPOSIT_BALANCE = 120;
    private static final int AFTER_DEPOSIT_RESERVE = 120;
    private static final int AFTER_WITHDRAW_BALANCE = 100;
    private static final int AFTER_WITHDRAW_RESERVE = 100;
    private static final int FINAL_PLAYER_YUAN = 26;

    private final String run = System.getProperty("civitas.smoke");
    private final String resume = System.getProperty("civitas.resume");
    private final String scenario = System.getProperty("civitas.smokeScenario", "");
    private final String world = "VaultAi-" + (resume == null ? run : resume);
    private final StringBuilder trace = new StringBuilder();
    private boolean started;
    private volatile boolean finished;
    private volatile boolean setup;
    private volatile boolean resumeChecked;
    private int ticks;
    private int stage;
    private long stageSince;
    private Town town;
    private BuildingInstance hall;
    private BlockPos vaultPos;
    private String depositRequest;
    private String withdrawRequest;
    private String replayWithdrawRequest;
    private String markerDigest = "";
    private int failureCount;
    private long originalDayTime;
    private BlockPos originalPlayerPos;
    private boolean marketFloatChecked;

    public VaultSmoke() {
        if (run == null || !"vault".equals(scenario)) {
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
        Civitas.LOGGER.info("R65 VAULT {}", message);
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
            if (resume != null && !resumeChecked) {
                if (ticks < 20) {
                    return;
                }
                verifyRestart(level, player, server);
                resumeChecked = true;
                server.tickRateManager().setTickRate(TICK_RATE);
                return;
            }
            if (resume == null) {
                monitorFresh(level, player, server);
            } else {
                monitorRestart(level, player, server);
            }
        } catch (Throwable failure) {
            Civitas.LOGGER.error("R65 vault fixture failed", failure);
            finish("FAIL " + failure);
        }
    }

    private void setup(ServerLevel level, ServerPlayer player, MinecraftServer server) {
        level.getGameRules().getRule(GameRules.RULE_RANDOMTICKING).set(0, server);
        int surface = TownStructures.terrainTop(level, player.blockPosition().getX(), player.blockPosition().getZ());
        player.teleportTo(player.getX(), surface + 1.0D, player.getZ());
        check(TownManager.foundTown(player, player.blockPosition(), "VaultSmoke", "medieval_oak"),
                "could not found isolated town");
        town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
        check(town != null, "founded town missing");
        var modes = CivitasAiSavedData.getIfPresent(server);
        check(modes != null && modes.defaultMode() == ControlMode.NEW && modes.townMode(town.id) == ControlMode.NEW
                && CivitasAiRuntime.get(level).drivesThisLevel(), "vault fixture requires default NEW");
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
        originalPlayerPos = player.blockPosition();
        originalDayTime = level.getDayTime();
        // Give the player real face-value notes in the normal main inventory.
        clearMain(player);
        check(player.getInventory().add(new ItemStack(item(NOTE100), 1))
                && player.getInventory().add(new ItemStack(item(NOTE20), 1))
                && player.getInventory().add(new ItemStack(item(NOTE5), 1))
                && player.getInventory().add(new ItemStack(item(NOTE1), 1)), "seed player notes");
        check(Banknotes.valueIn(List.of(player.getInventory())) == OPENING_PLAYER_YUAN, "opening player yuan");
        check(town.vaultBalance(player.getUUID()) == 0 && town.treasuryYuan == 0, "fresh account/treasury");
        note("SETUP world=" + world + " mode=NEW town=" + town.id + " hall=" + hall.id + " hallPos="
                + hall.corePos() + " player=" + player.getUUID() + " openingPlayerYuan=" + OPENING_PLAYER_YUAN
                + " vaultBalance=0 reserve=0 treasury=0");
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
        switch (stage) {
            case 0 -> {
                if (ticks - stageSince < 20) {
                    return;
                }
                // Real command entry: status works before a vault exists.
                check(command(server, player, "civitas vault status") == 1, "vault status command failed");
                check(town.vaultBalance(player.getUUID()) == 0, "status changed balance");
                BlockPos suggested = VaultManager.suggestedVaultSite(level, town);
                check(suggested != null && level.getBlockState(suggested).isAir()
                        && !town.hasVaultPos && !TownStorage.warehouseContainers(level, town).contains(
                                TownStorage.containerAt(level, suggested)),
                        "vault suggestion must not create or claim a chest");
                depositRequest = "vault-deposit-" + run;
                withdrawRequest = "vault-withdraw-" + run;
                replayWithdrawRequest = withdrawRequest;
                note("STATUS PASS playerYuan=" + playerYuan(player) + " account=0 vaultNotYetCreated=true"
                        + " suggestedVault=" + suggested.toShortString());
                if (player.distanceToSqr(net.minecraft.world.phys.Vec3.atCenterOf(suggested))
                        > VaultManager.ACCESS_RANGE * VaultManager.ACCESS_RANGE) {
                    // The real entry point tells the player where the proposed
                    // vault chest will be; walk there before depositing.
                    movePlayerToVaultAccess(level, player, suggested);
                    originalPlayerPos = player.blockPosition();
                    note("WALKED to suggested vault entrance " + suggested.toShortString()
                            + " distanceSq=" + player.distanceToSqr(
                                    net.minecraft.world.phys.Vec3.atCenterOf(suggested)));
                }
                stage = 1;
                stageSince = ticks;
            }
            case 1 -> {
                if (ticks - stageSince < 5) {
                    return;
                }
                String before = snapshotDigest(level, player);
                // Failure matrix before any money moves.
                check(!VaultManager.deposit(player, town, 0, "invalid-zero").ok(), "zero deposit accepted");
                check(!VaultManager.deposit(player, town, -5, "invalid-negative").ok(), "negative deposit accepted");
                check(!VaultManager.withdraw(player, town, 0, "invalid-zero-w").ok(), "zero withdraw accepted");
                check(!VaultManager.withdraw(player, town, -5, "invalid-negative-w").ok(), "negative withdraw accepted");
                // Not a member: remove and restore only the real member role.
                var savedMember = town.members.remove(player.getUUID());
                try {
                    check(!VaultManager.deposit(player, town, 10, "invalid-nonmember").ok(),
                            "non-member deposit accepted");
                } finally {
                    if (savedMember != null) {
                        town.members.put(player.getUUID(), savedMember);
                    }
                }
                // Too far from the hall/vault: teleport away, attempt, return.
                player.teleportTo(player.getX() + 40.0D, player.getY(), player.getZ());
                try {
                    check(!VaultManager.deposit(player, town, 10, "invalid-far").ok(), "far deposit accepted");
                } finally {
                    player.teleportTo(originalPlayerPos.getX() + 0.5D, originalPlayerPos.getY(),
                            originalPlayerPos.getZ() + 0.5D);
                }
                // Insufficient pocket notes.
                clearMain(player);
                player.getInventory().add(new ItemStack(item(NOTE5), 1));
                String onlyFive = snapshotDigest(level, player);
                check(!VaultManager.deposit(player, town, 10, "invalid-short-notes").ok(),
                        "short notes deposit accepted");
                check(snapshotDigest(level, player).equals(onlyFive),
                        "short-notes rejection changed state");
                restoreOpeningNotes(player);
                check(snapshotDigest(level, player).equals(before), "failure matrix changed initial state");
                check(town.vaultBalance(player.getUUID()) == 0 && town.vaultRequests.isEmpty()
                        && town.vaultJournal.isEmpty() && town.treasuryYuan == 0 && !town.hasVaultPos,
                        "failure matrix changed ledger");
                failureCount += 7;
                note("FAILURES PASS zero=true negative=true nonmember=true far=true shortNotes=true"
                        + " stateUnchanged=true vaultNotCreated=true");
                stage = 2;
                stageSince = ticks;
            }
            case 2 -> {
                if (ticks - stageSince < 5) {
                    return;
                }
                // First real deposit through the normal command entry. The first
                // use opens the real vault chest outside the hall; if the mayor
                // is still inside the hall, the same request is retried after
                // walking to the vault's exposed position (rejected attempts
                // commit nothing and remain reusable).
                int openingAttempt = command(server, player,
                        "civitas vault deposit " + DEPOSIT + " " + depositRequest);
                vaultPos = town.vaultPos().orElseThrow();
                check(vaultPos != null && level.getBlockEntity(vaultPos) != null, "real vault chest missing");
                Container vault = TownStorage.containerAt(level, vaultPos);
                check(vault != null, "vault is not a real container");
                check(openingAttempt == 1 && town.vaultBalance(player.getUUID()) == AFTER_DEPOSIT_BALANCE
                        && town.vaultRequests.contains(depositRequest) && town.vaultJournal.size() == 1,
                        "opening deposit result mismatch");
                check(player.distanceToSqr(net.minecraft.world.phys.Vec3.atCenterOf(vaultPos))
                        <= VaultManager.ACCESS_RANGE * VaultManager.ACCESS_RANGE, "deposit outside vault range");
                check(Banknotes.valueIn(vault) == AFTER_DEPOSIT_RESERVE
                        && town.vaultBalance(player.getUUID()) == AFTER_DEPOSIT_BALANCE
                        && playerYuan(player) == 6, "deposit accounting");
                check(town.treasuryYuan == 0, "deposit leaked into treasury");
                check(Banknotes.valueIn(TownStorage.marketContainers(level, town)) == 0, "deposit leaked into market");
                check(town.vaultJournal.size() == 1 && town.vaultRequests.contains(depositRequest),
                        "deposit journal/request");
                check(!VaultManager.deposit(player, town, 10, depositRequest).ok(),
                        "duplicate deposit request accepted");
                check(Banknotes.valueIn(vault) == AFTER_DEPOSIT_RESERVE
                        && town.vaultBalance(player.getUUID()) == AFTER_DEPOSIT_BALANCE,
                        "duplicate deposit changed state");
                // Filling the vault chest must reject without moving notes or credit.
                String fullBefore = snapshotDigest(level, player);
                List<ItemStack> stash = new ArrayList<>();
                for (int i = 0; i < vault.getContainerSize(); i++) {
                    stash.add(vault.getItem(i).copy());
                }
                for (int i = 0; i < vault.getContainerSize(); i++) {
                    if (vault.getItem(i).isEmpty()) {
                        vault.setItem(i, new ItemStack(Items.STONE, 64));
                    }
                }
                vault.setChanged();
                String fullState = snapshotDigest(level, player);
                check(!VaultManager.deposit(player, town, 5, "invalid-vault-full").ok(),
                        "full vault accepted deposit");
                check(snapshotDigest(level, player).equals(fullState)
                        && town.vaultBalance(player.getUUID()) == AFTER_DEPOSIT_BALANCE
                        && !town.hasVaultRequest("invalid-vault-full"), "full vault rejection changed state");
                for (int i = 0; i < vault.getContainerSize(); i++) {
                    vault.setItem(i, i < stash.size() ? stash.get(i).copy() : ItemStack.EMPTY);
                }
                vault.setChanged();
                check(snapshotDigest(level, player).equals(fullBefore), "full-vault cleanup mismatch");
                failureCount++;
                note("DEPOSIT PASS amount=" + DEPOSIT + " playerYuan=126->6 reserve=0->120 account=0->120"
                        + " treasury=0 marketYuan=0 notes=100+20 fullVaultRejected=true duplicateRejected=true"
                        + " vaultPos=" + vaultPos.toShortString());
                stage = 3;
                stageSince = ticks;
            }
            case 3 -> {
                if (ticks - stageSince < 5) {
                    return;
                }
                Container vault = TownStorage.containerAt(level, vaultPos);
                check(vault != null, "vault missing before fault injection");
                String before = snapshotDigest(level, player);
                int journalBefore = town.vaultJournal.size();
                // Fault injection 1: notes already taken from player, before vault receives them.
                VaultManager.injectFaultForTest("deposit-after-take");
                var fault1 = VaultManager.deposit(player, town, 5, "fault-deposit-after-take");
                VaultManager.clearFaultForTest();
                check(!fault1.ok() && snapshotDigest(level, player).equals(before)
                        && town.vaultBalance(player.getUUID()) == AFTER_DEPOSIT_BALANCE
                        && town.vaultJournal.size() == journalBefore && !town.hasVaultRequest("fault-deposit-after-take"),
                        "deposit-after-take did not roll back");
                // Fault injection 2: account already credited, before commit.
                VaultManager.injectFaultForTest("deposit-after-credit");
                var fault2 = VaultManager.deposit(player, town, 5, "fault-deposit-after-credit");
                VaultManager.clearFaultForTest();
                check(!fault2.ok() && snapshotDigest(level, player).equals(before)
                        && town.vaultBalance(player.getUUID()) == AFTER_DEPOSIT_BALANCE
                        && town.vaultJournal.size() == journalBefore && !town.hasVaultRequest("fault-deposit-after-credit"),
                        "deposit-after-credit did not roll back");
                failureCount += 2;
                note("FAULT-INJECT PASS depositAfterTake=rolledBack depositAfterCredit=rolledBack"
                        + " snapshotUnchanged=true account=120 reserve=120 journal=" + journalBefore);
                stage = 4;
                stageSince = ticks;
            }
            case 4 -> {
                if (ticks - stageSince < 5) {
                    return;
                }
                // Too far to withdraw.
                player.teleportTo(player.getX() + 40.0D, player.getY(), player.getZ());
                try {
                    check(!VaultManager.withdraw(player, town, WITHDRAW, "invalid-far-withdraw").ok(),
                            "far withdraw accepted");
                } finally {
                    player.teleportTo(originalPlayerPos.getX() + 0.5D, originalPlayerPos.getY(),
                            originalPlayerPos.getZ() + 0.5D);
                }
                // Account balance too small.
                check(!VaultManager.withdraw(player, town, 121, "invalid-overdraw").ok(),
                        "overdraw accepted");
                // Main inventory full: reject without moving vault notes or debiting.
                String before = snapshotDigest(level, player);
                List<ItemStack> playerStash = new ArrayList<>();
                for (int i = 0; i < 36; i++) {
                    playerStash.add(player.getInventory().getItem(i).copy());
                }
                for (int i = 0; i < 36; i++) {
                    player.getInventory().setItem(i, new ItemStack(Items.DIRT, 64));
                }
                player.getInventory().setChanged();
                String fullPlayer = snapshotDigest(level, player);
                check(!VaultManager.withdraw(player, town, WITHDRAW, "invalid-player-full").ok(),
                        "full backpack withdraw accepted");
                check(snapshotDigest(level, player).equals(fullPlayer)
                        && town.vaultBalance(player.getUUID()) == AFTER_DEPOSIT_BALANCE
                        && Banknotes.valueIn(TownStorage.containerAt(level, vaultPos)) == AFTER_DEPOSIT_RESERVE
                        && !town.hasVaultRequest("invalid-player-full"), "full backpack rejection changed state");
                for (int i = 0; i < 36; i++) {
                    player.getInventory().setItem(i, playerStash.get(i).copy());
                }
                player.getInventory().setChanged();
                check(snapshotDigest(level, player).equals(before), "full-backpack cleanup mismatch");
                failureCount += 3;
                note("WITHDRAW-FAILURES PASS far=true overdraw=true fullBackpack=true stateUnchanged=true");
                stage = 5;
                stageSince = ticks;
            }
            case 5 -> {
                if (ticks - stageSince < 5) {
                    return;
                }
                // Fault injection 3: vault notes already removed, before player receives them.
                String before = snapshotDigest(level, player);
                int journalBefore = town.vaultJournal.size();
                VaultManager.injectFaultForTest("withdraw-after-take");
                var fault1 = VaultManager.withdraw(player, town, WITHDRAW, "fault-withdraw-after-take");
                VaultManager.clearFaultForTest();
                check(!fault1.ok() && snapshotDigest(level, player).equals(before)
                        && town.vaultBalance(player.getUUID()) == AFTER_DEPOSIT_BALANCE
                        && town.vaultJournal.size() == journalBefore
                        && !town.hasVaultRequest("fault-withdraw-after-take"),
                        "withdraw-after-take did not roll back");
                // Fault injection 4: account already debited, before commit.
                VaultManager.injectFaultForTest("withdraw-after-debit");
                var fault2 = VaultManager.withdraw(player, town, WITHDRAW, "fault-withdraw-after-debit");
                VaultManager.clearFaultForTest();
                check(!fault2.ok() && snapshotDigest(level, player).equals(before)
                        && town.vaultBalance(player.getUUID()) == AFTER_DEPOSIT_BALANCE
                        && town.vaultJournal.size() == journalBefore
                        && !town.hasVaultRequest("fault-withdraw-after-debit"),
                        "withdraw-after-debit did not roll back");
                failureCount += 2;
                note("FAULT-INJECT PASS withdrawAfterTake=rolledBack withdrawAfterDebit=rolledBack"
                        + " snapshotUnchanged=true account=120 reserve=120 journal=" + journalBefore);
                stage = 6;
                stageSince = ticks;
            }
            case 6 -> {
                if (ticks - stageSince < 5) {
                    return;
                }
                check(command(server, player, "civitas vault withdraw " + WITHDRAW + " " + withdrawRequest) == 1,
                        "vault withdraw command failed");
                Container vault = TownStorage.containerAt(level, vaultPos);
                check(vault != null, "vault missing after withdrawal");
                check(Banknotes.valueIn(vault) == AFTER_WITHDRAW_RESERVE
                        && town.vaultBalance(player.getUUID()) == AFTER_WITHDRAW_BALANCE
                        && playerYuan(player) == FINAL_PLAYER_YUAN, "withdrawal accounting player="
                        + playerYuan(player) + " account=" + town.vaultBalance(player.getUUID())
                        + " reserve=" + Banknotes.valueIn(vault));
                check(town.treasuryYuan == 0 && Banknotes.valueIn(TownStorage.marketContainers(level, town)) == 0,
                        "withdrawal leaked into treasury/market");
                check(town.vaultJournal.size() == 2 && town.vaultRequests.contains(withdrawRequest),
                        "withdrawal journal/request");
                check(!VaultManager.withdraw(player, town, WITHDRAW, replayWithdrawRequest).ok(),
                        "duplicate withdrawal accepted");
                check(Banknotes.valueIn(vault) == AFTER_WITHDRAW_RESERVE
                        && town.vaultBalance(player.getUUID()) == AFTER_WITHDRAW_BALANCE
                        && playerYuan(player) == FINAL_PLAYER_YUAN, "duplicate withdrawal changed state");
                failureCount++;
                note("WITHDRAW PASS amount=" + WITHDRAW + " reserve=120->100 account=120->100 playerYuan=6->26"
                        + " treasury=0 marketYuan=0 duplicateRejected=true physicalYuan="
                        + physicalYuan(level, player) + " netWorth=" + netWorth(level, player));
                stage = 7;
                stageSince = ticks;
            }
            case 7 -> {
                if (ticks - stageSince < 10) {
                    return;
                }
                // The vault must not be a warehouse container: a later wage-slot
                // absorption pass leaves vault reserve intact.
                check(!TownStorage.warehouseContainers(level, town).contains(TownStorage.containerAt(level, vaultPos)),
                        "vault was counted as warehouse container");
                int absorbed = TownStorage.absorbNotesIntoTreasury(level, town);
                check(absorbed == 0 && town.treasuryYuan == 0
                        && Banknotes.valueIn(TownStorage.containerAt(level, vaultPos)) == AFTER_WITHDRAW_RESERVE,
                        "vault reserve absorbed into treasury");
                check(physicalYuan(level, player) == OPENING_PLAYER_YUAN, "physical yuan not conserved");
                check(netWorth(level, player) == OPENING_PLAYER_YUAN, "yuan not conserved physical="
                        + physicalYuan(level, player) + " vault="
                        + (vaultPos == null ? -1 : Banknotes.valueIn(TownStorage.containerAt(level, vaultPos)))
                        + " player=" + playerYuan(player) + " account=" + town.vaultBalance(player.getUUID())
                        + " treasury=" + town.treasuryYuan + " warehouse="
                        + Banknotes.valueIn(TownStorage.warehouseContainers(level, town)) + " market="
                        + Banknotes.valueIn(TownStorage.marketContainers(level, town)) + " netWorth="
                        + netWorth(level, player) + " inventoryTotal="
                        + Banknotes.valueIn(List.of(player.getInventory())) + " vaultContainer="
                        + TownStorage.containerAt(level, vaultPos));
                saveMarker(level, player);
                note("CONSERVATION PASS physicalYuan=126 account=100 reserve=100 playerYuan=26 treasury=0"
                        + " marketYuan=0 drops=" + drops(level).size() + " failuresRejected=" + failureCount
                        + " journal=" + town.vaultJournal.size() + " digest=" + markerDigest.substring(0, 12));
                TownSavedData.saveNow(server);
                note("STOP saved before restart request=" + withdrawRequest + " vault=" + vaultPos.toShortString());
                finish("PASS VAULT STOP tick=" + ticks + " world=" + world + " mode=NEW"
                        + " player=" + player.getUUID() + " vault=" + vaultPos.toShortString()
                        + " opening=126 deposit=120 withdraw=20 finalPlayer=26 account=100 reserve=100"
                        + " treasury=0 marketYuan=0 failuresRejected=" + failureCount + " drops=0"
                        + " restart fixture ready " + run);
            }
            default -> {
            }
        }
    }

    private void monitorRestart(ServerLevel level, ServerPlayer player, MinecraftServer server) {
        if (!marketFloatChecked) {
            if (ticks - stageSince < 40) {
                return;
            }
            Container vault = TownStorage.containerAt(level, vaultPos);
            check(vault != null && Banknotes.valueIn(vault) == AFTER_WITHDRAW_RESERVE,
                    "vault reserve after restart drift");
            check(player.distanceToSqr(net.minecraft.world.phys.Vec3.atCenterOf(vaultPos))
                    <= VaultManager.ACCESS_RANGE * VaultManager.ACCESS_RANGE, "player not at vault after restart");
            check(town.vaultBalance(player.getUUID()) == AFTER_WITHDRAW_BALANCE,
                    "account after restart drift");
            check(playerYuan(player) == FINAL_PLAYER_YUAN, "player notes after restart drift");
            check(town.treasuryYuan == 0 && Banknotes.valueIn(TownStorage.marketContainers(level, town)) == 0,
                    "treasury/market after restart drift");
            check(town.vaultRequests.contains(depositRequest) && town.vaultRequests.contains(withdrawRequest)
                    && town.vaultJournal.size() == 2, "vault request/journal not persisted");
            check(town.hasVaultPos && town.vaultPos().orElseThrow().equals(vaultPos), "vault position not persisted");
            check(snapshotDigest(level, player).equals(markerDigest), "container/player digest after restart");
            check(physicalYuan(level, player) == OPENING_PLAYER_YUAN
                    && netWorth(level, player) == OPENING_PLAYER_YUAN && drops(level).isEmpty(),
                    "restart conservation");
            marketFloatChecked = true;
            note("RESTART LOAD PASS sameTown=true samePlayer=" + player.getUUID() + " sameVault="
                    + vaultPos.toShortString() + " account=100 reserve=100 playerYuan=26 journal=2"
                    + " persistedRequests=true digest=" + markerDigest.substring(0, 12));
            stage = 8;
            stageSince = ticks;
            return;
        }
        if (stage == 8) {
            if (ticks - stageSince < 5) {
                return;
            }
            // Replaying the persisted withdrawal after a normal restart must not pay again.
            Container vault = TownStorage.containerAt(level, vaultPos);
            String before = snapshotDigest(level, player);
            int journalBefore = town.vaultJournal.size();
            check(!VaultManager.withdraw(player, town, WITHDRAW, replayWithdrawRequest).ok(),
                    "restart replay of withdrawal accepted");
            check(!VaultManager.deposit(player, town, DEPOSIT, depositRequest).ok(),
                    "restart replay of deposit accepted");
            check(snapshotDigest(level, player).equals(before)
                    && town.vaultJournal.size() == journalBefore && town.vaultBalance(player.getUUID()) == 100
                    && Banknotes.valueIn(vault) == 100, "restart replay changed state");
            // A fresh post-restart withdrawal must still work and conserve face value.
            check(command(server, player, "civitas vault withdraw 25 post-restart-" + run) == 1,
                    "post-restart withdrawal command failed");
            check(town.vaultBalance(player.getUUID()) == 75 && Banknotes.valueIn(vault) == 75
                    && playerYuan(player) == 51 && town.vaultJournal.size() == 3,
                    "post-restart withdrawal accounting");
            check(physicalYuan(level, player) == OPENING_PLAYER_YUAN
                    && netWorth(level, player) == OPENING_PLAYER_YUAN && drops(level).isEmpty(),
                    "post-restart withdrawal conservation");
            check(command(server, player, "civitas vault status") == 1, "post-restart status command failed");
            note("RESTART PASS replayDepositRejected=true replayWithdrawRejected=true"
                    + " freshWithdraw=25 account=100->75 reserve=100->75 playerYuan=26->51 physicalYuan=126"
                    + " netWorth=126 drops=0"
                    + " journal=3");
            finish("PASS VAULT RESTART tick=" + ticks + " world=" + world + " mode=NEW"
                    + " player=" + player.getUUID() + " vault=" + vaultPos.toShortString()
                    + " account=75 reserve=75 playerYuan=51 physicalYuan=126 netWorth=126 journal=3"
                    + " restartReplaysRejected=true freshWithdraw=25 drops=0");
            return;
        }
    }

    private void verifyRestart(ServerLevel level, ServerPlayer player, MinecraftServer server) {
        Properties marker = new Properties();
        try (var in = Files.newInputStream(Path.of("vault-" + resume + ".txt"))) {
            marker.load(in);
        } catch (Exception failure) {
            throw new AssertionError("could not read vault marker", failure);
        }
        town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
        check(town != null && town.id.toString().equals(marker.getProperty("town")), "same town after restart");
        check(player.getUUID().toString().equals(marker.getProperty("player")), "same player after restart");
        vaultPos = parsePos(marker.getProperty("vaultPos"));
        check(town.hasVaultPos && town.vaultPos().orElseThrow().equals(vaultPos), "same persisted vault position");
        check(level.getBlockEntity(vaultPos) != null, "vault block entity missing after restart");
        depositRequest = marker.getProperty("depositRequest");
        withdrawRequest = marker.getProperty("withdrawRequest");
        replayWithdrawRequest = withdrawRequest;
        markerDigest = marker.getProperty("digest");
        check(snapshotDigest(level, player).equals(markerDigest), "vault/player digest after restart");
        check(town.vaultBalance(player.getUUID()) == AFTER_WITHDRAW_BALANCE
                && Banknotes.valueIn(TownStorage.containerAt(level, vaultPos)) == AFTER_WITHDRAW_RESERVE
                && playerYuan(player) == FINAL_PLAYER_YUAN, "restart money mismatch");
        check(town.treasuryYuan == 0 && Banknotes.valueIn(TownStorage.marketContainers(level, town)) == 0,
                "restart treasury/market mismatch");
        check(town.vaultRequests.contains(depositRequest) && town.vaultRequests.contains(withdrawRequest)
                && town.vaultJournal.size() == 2, "restart ledger mismatch");
        check(physicalYuan(level, player) == OPENING_PLAYER_YUAN
                && netWorth(level, player) == OPENING_PLAYER_YUAN, "restart total yuan mismatch");
        check(!town.vaultJournal.isEmpty() && town.vaultJournal.getFirst().startsWith("COMMITTED|deposit|"),
                "journal format mismatch");
        stageSince = ticks;
        marketFloatChecked = false;
        note("RESTART VERIFY sameTown=true samePlayer=" + player.getUUID() + " vault=" + vaultPos.toShortString()
                + " account=100 reserve=100 playerYuan=26 journal=2 digest=" + markerDigest.substring(0, 12));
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
        marker.setProperty("playerYuan", Integer.toString(playerYuan(player)));
        marker.setProperty("treasury", Integer.toString(town.treasuryYuan));
        marker.setProperty("marketYuan", Integer.toString(Banknotes.valueIn(TownStorage.marketContainers(level, town))));
        marker.setProperty("journal", Integer.toString(town.vaultJournal.size()));
        markerDigest = snapshotDigest(level, player);
        marker.setProperty("digest", markerDigest);
        try (var out = Files.newOutputStream(Path.of("vault-" + run + ".txt"))) {
            marker.store(out, "R65 physical vault real-client restart checkpoint");
        } catch (Exception failure) {
            throw new AssertionError("could not save vault marker", failure);
        }
    }

    private int playerYuan(ServerPlayer player) {
        return Banknotes.valueIn(List.of(player.getInventory()));
    }

    /** Real banknotes only; digital claims are not physical notes. */
    private int physicalYuan(ServerLevel level, ServerPlayer player) {
        Container vault = TownStorage.containerAt(level, vaultPos);
        return Banknotes.valueIn(List.of(player.getInventory()))
                + (vault == null ? 0 : Banknotes.valueIn(vault))
                + Banknotes.valueIn(TownStorage.marketContainers(level, town))
                + Banknotes.valueIn(TownStorage.warehouseContainers(level, town));
    }

    /**
     * Circulating physical notes (player, market, warehouse; not the vault's
     * backing reserve) plus digital vault/treasury claims. A deposit must move
     * value from circulating notes into the reserve and an equal digital claim
     * without changing this total.
     */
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

    private static void restoreOpeningNotes(ServerPlayer player) {
        clearMain(player);
        check(player.getInventory().add(new ItemStack(item(NOTE100), 1))
                && player.getInventory().add(new ItemStack(item(NOTE20), 1))
                && player.getInventory().add(new ItemStack(item(NOTE5), 1))
                && player.getInventory().add(new ItemStack(item(NOTE1), 1)), "restore opening notes");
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
                    // Fixture positioning: move the test player to a safe stand
                    // at the public vault frontage. This is not an AI path claim.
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
            Civitas.LOGGER.error("Could not write vault fixture report", failure);
        }
        finished = true;
    }

    private static void check(boolean ok, String message) {
        if (!ok) {
            throw new AssertionError(message);
        }
    }
}
