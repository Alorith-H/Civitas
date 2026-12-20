package com.civitas.town;

import com.civitas.Civitas;
import com.civitas.data.BuildingType;
import com.civitas.data.CivitasData;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * R65: the first usable unified-account transaction: physical banknotes in
 * one real vault chest against equal personal digital balances.
 *
 * <p>The vault is an external chest recorded by the town. It is deliberately
 * not a town-hall or warehouse container, so treasury absorption, market
 * float, and wage/shop settlement never count these notes a second time.
 * Deposits and withdrawals snapshot both real containers and the ledger and
 * restore all of them on any in-process failure.</p>
 *
 * <p>R67: before a deposit or withdrawal touches a note or balance, a write-
 * ahead intent containing the exact before/after slot contents, balance and
 * expected commit result is copied into {@link Town#vaultPending} and flushed
 * together with the player and vault chunk. The committed result is likewise
 * flushed before the intent is cleared. On server start (and before any new
 * vault write) a surviving intent is reconciled against the persisted vault
 * and player data: the commit marker and real state decide whether to roll
 * forward or roll back. An unrecognised state is kept and new writes are
 * refused rather than guessed. This is a recoverable intent for vault notes
 * and the single vault account; it is not a claim that every economy write or
 * physical power-loss has been covered.</p>
 */
public final class VaultManager {
    public static final double ACCESS_RANGE = 8.0D;
    public static final int MAX_AMOUNT = 1_000_000;
    private static final String VAULT_MARKER = "civitas:vault_town";
    private static volatile String injectedFault;
    private static long lastUnresolvedLogTick = Long.MIN_VALUE;
    private static String lastUnresolvedLogRequest = "";
    private static final String INTENT_VERSION = "civitas-vault-intent-v1";

    /** Test-only hook for the isolated crash fixture; never installed in normal play. */
    public interface TestHook {
        void at(String point);
    }

    private static volatile TestHook testHook;

    public record Result(boolean ok, String message) {
    }

    private VaultManager() {
    }

    public static void injectFaultForTest(String fault) {
        injectedFault = fault;
    }

    public static void clearFaultForTest() {
        injectedFault = null;
    }

    public static void setTestHook(TestHook hook) {
        testHook = hook;
    }

    public static void clearTestHook() {
        testHook = null;
    }

    private static void hook(String point) {
        TestHook current = testHook;
        if (current != null) {
            current.at(point);
        }
    }

    /**
     * Flush the durable intent/commit state plus both physical containers. It
     * is synchronous and intended to be called on the server thread. The
     * public wrapper exists so the isolated fixture can durably write its
     * controlled termination point using the same path as production.
     */
    public static void flushForTest(ServerLevel level) {
        flushWorld(level);
    }

    private static void flushWorld(ServerLevel level) {
        if (level == null) {
            return;
        }
        var server = level.getServer();
        if (server == null) {
            return;
        }
        TownManager.markDirty(level);
        server.getPlayerList().saveAll();
        server.saveAllChunks(false, true, false);
    }

    /**
     * Called before the normal save of a town. If an intent is durably marked
     * committed (its request id is in the persisted journal), a later normal
     * save must not replace the newer committed player/vault data with stale
     * pre-intent snapshots. The intent is kept until recovery clears it.
     */
    public static void beforeWorldSave(Town town) {
        if (town == null || town.vaultPending == null || town.vaultPending.isEmpty()) {
            return;
        }
        String requestId = town.vaultPending.getString("requestId");
        if (requestId == null || requestId.isBlank() || !town.hasVaultRequest(requestId)) {
            return;
        }
        int newBalance = town.vaultPending.getInt("newBalance");
        try {
            setVaultBalance(town, town.vaultPending.getUUID("player"), newBalance);
        } catch (RuntimeException invalid) {
            // Keep the unresolved intent; recovery will refuse to guess.
        }
    }

    /** Full rollback/roll-forward and commit status for a pending vault intent. */
    public record Recovery(boolean resolved, String outcome, String message) {
    }

    public static Recovery recover(Town town, ServerLevel level, ServerPlayer player) {
        return recoverIntent(town, level, player, false);
    }

    public static void onServerTick(net.minecraft.server.MinecraftServer server) {
        if (server == null) {
            return;
        }
        TownSavedData data = TownSavedData.getIfPresent(server);
        if (data == null) {
            return;
        }
        for (Town town : data.towns()) {
            if (town.vaultPending == null || town.vaultPending.isEmpty()) {
                continue;
            }
            Civitas.LOGGER.info("Checking pending vault intent for town {} request={}", town.name,
                    town.vaultPending.getString("requestId"));
            ServerLevel level = server.getLevel(town.dimension);
            if (level == null) {
                Civitas.LOGGER.warn("Vault intent town {} has no loaded dimension {}", town.name, town.dimension);
                continue;
            }
            UUID playerId = pendingPlayerId(town.vaultPending);
            ServerPlayer player = playerId == null ? null : server.getPlayerList().getPlayer(playerId);
            if (player == null) {
                // The player's saved inventory is the other half of this
                // transaction. Never guess while its owner is offline.
                Civitas.LOGGER.info("Vault intent for town {} waits for owner {} (online={})", town.name, playerId,
                        playerId != null && server.getPlayerList().getPlayer(playerId) != null);
                continue;
            }
            Recovery recovery = recoverIntent(town, level, player, true);
            if (recovery.resolved()) {
                lastUnresolvedLogTick = Long.MIN_VALUE;
                lastUnresolvedLogRequest = "";
                Civitas.LOGGER.info("Recovered vault intent for town {}: {}", town.name, recovery.outcome());
            } else {
                String requestId = town.vaultPending == null ? "" : town.vaultPending.getString("requestId");
                long now = server.overworld().getGameTime();
                if (!requestId.equals(lastUnresolvedLogRequest) || now - lastUnresolvedLogTick >= 200L) {
                    lastUnresolvedLogRequest = requestId;
                    lastUnresolvedLogTick = now;
                    Civitas.LOGGER.error("Vault intent for town {} needs attention: {}", town.name,
                            recovery.message());
                }
            }
        }
    }

    private static boolean inject(String fault) {
        return fault != null && fault.equals(injectedFault);
    }

    private static String fault() {
        String value = injectedFault;
        return value == null ? "" : value;
    }

    private static Result fail(String message) {
        return new Result(false, "§c" + message);
    }

    private static BuildingInstance operationalHall(Town town) {
        BuildingInstance hall = town.townHall();
        if (hall == null || !hall.isOperational()) {
            for (BuildingInstance building : town.buildings.values()) {
                BuildingType type = building.type();
                if (building.isOperational() && type != null && BuildingType.isKind(type.id(), "town_hall")) {
                    return building;
                }
            }
            return null;
        }
        return hall;
    }

    private static BlockPos findVaultSite(ServerLevel level, Town town, BuildingInstance hall) {
        int[] size = hall.footprint();
        // Search the public hall frontage first: the hall faces south, so its
        // outside wall is at z = originZ + size[1]. Keep the chest close enough
        // that a mayor standing at the hall entrance is already in vault range.
        for (int distance = 2; distance <= 4; distance++) {
            int z = hall.originZ + size[1] + distance;
            int centerX = hall.originX + size[0] / 2;
            for (int offset = 0; offset <= 4; offset++) {
                for (int side = -1; side <= 1; side += 2) {
                    if (offset == 0 && side > 0) {
                        continue;
                    }
                    int x = centerX + side * offset;
                    BlockPos candidate = new BlockPos(x, level.getHeight(
                            net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z), z);
                    if (!level.isLoaded(candidate) || !level.hasChunkAt(candidate)) {
                        continue;
                    }
                    if (isFreeVaultSite(level, town, candidate)) {
                        return candidate;
                    }
                }
            }
        }
        for (int distance = 4; distance <= 12; distance++) {
            for (int side = -1; side <= 1; side += 2) {
                int x = side > 0 ? hall.originX + size[0] + distance - 1 : hall.originX - distance;
                for (int offset = -size[1] / 2; offset <= size[1] / 2; offset++) {
                    int z = hall.originZ + size[1] / 2 + offset;
                    BlockPos candidate = new BlockPos(x, level.getHeight(
                            net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z), z);
                    if (!level.isLoaded(candidate) || !level.hasChunkAt(candidate)) {
                        continue;
                    }
                    if (isFreeVaultSite(level, town, candidate)) {
                        return candidate;
                    }
                }
            }
        }
        return null;
    }

    private static boolean isFreeVaultSite(ServerLevel level, Town town, BlockPos pos) {
        BlockPos support = pos.below();
        if (!level.getBlockState(pos).isAir()
                || !level.getBlockState(pos.above()).isAir()
                || !level.getBlockState(support).blocksMotion()
                || level.getBlockState(support).getFluidState().isEmpty() == false) {
            return false;
        }
        for (BuildingInstance building : town.buildings.values()) {
            if (building.type() == null) {
                continue;
            }
            int[] size = building.footprint();
            if (pos.getX() >= building.originX - 2 && pos.getX() <= building.originX + size[0] + 1
                    && pos.getZ() >= building.originZ - 2 && pos.getZ() <= building.originZ + size[1] + 1
                    && pos.getY() >= building.originY - 2
                    && pos.getY() <= building.originY + building.type().sizeY() + 2) {
                return false;
            }
        }
        return true;
    }

    private static BlockPos vaultPos(Town town) {
        return town.hasVaultPos ? new BlockPos(town.vaultX, town.vaultY, town.vaultZ) : null;
    }

    private static Container vaultContainer(ServerLevel level, Town town, BlockPos pos) {
        if (pos == null || level == null || !level.isLoaded(pos)) {
            return null;
        }
        if (!(level.getBlockEntity(pos) instanceof Container container)) {
            return null;
        }
        if (level.getBlockEntity(pos) instanceof BlockEntity block
                && !(block instanceof net.minecraft.world.level.block.entity.ChestBlockEntity)
                && !(block instanceof net.minecraft.world.level.block.entity.BarrelBlockEntity)) {
            return null;
        }
        return container;
    }

    private static void markVault(ServerLevel level, Town town, BlockPos pos) {
        if (level.getBlockEntity(pos) instanceof BlockEntity block
                && block instanceof net.minecraft.world.level.block.entity.ChestBlockEntity chest) {
            ((net.neoforged.neoforge.common.extensions.IBlockEntityExtension) chest)
                    .getPersistentData().putUUID(VAULT_MARKER, town.id);
            chest.setChanged();
        }
    }

    private static boolean isMarkedVault(ServerLevel level, Town town, BlockPos pos) {
        if (level.getBlockEntity(pos) instanceof BlockEntity block
                && block instanceof net.minecraft.world.level.block.entity.ChestBlockEntity chest) {
            var data = ((net.neoforged.neoforge.common.extensions.IBlockEntityExtension) chest).getPersistentData();
            return data.hasUUID(VAULT_MARKER) && town.id.equals(data.getUUID(VAULT_MARKER));
        }
        return false;
    }

    private static Result checkAccess(ServerPlayer player, Town town) {
        if (player == null || town == null) {
            return fail("没有可用的城镇账户。");
        }
        if (!town.isMember(player.getUUID())) {
            return fail("只有本镇成员可以使用实体金库。");
        }
        if (!town.dimension.equals(player.serverLevel().dimension())) {
            return fail("你不在城镇金库所在维度。");
        }
        return new Result(true, "");
    }

    private static BlockPos ensureVault(ServerLevel level, Town town, BlockPos site) {
        if (town.totalVaultAccounts() > 0) {
            // Never recreate an empty chest over outstanding digital claims.
            return null;
        }
        if (site == null || !isFreeVaultSite(level, town, site)) {
            return null;
        }
        if (!level.setBlockAndUpdate(site, Blocks.CHEST.defaultBlockState())) {
            return null;
        }
        markVault(level, town, site);
        if (!isMarkedVault(level, town, site)) {
            level.removeBlock(site, false);
            return null;
        }
        town.setVaultPos(site);
        TownManager.markDirty(level);
        Civitas.LOGGER.info("Created physical vault chest for town {} at {}", town.name, site);
        return site;
    }

    /**
     * Public, side-effect-free location query used by status text and tests.
     * It only reads loaded terrain and never places or marks a block.
     */
    public static BlockPos suggestedVaultSite(ServerLevel level, Town town) {
        if (level == null || town == null) {
            return null;
        }
        BuildingInstance hall = operationalHall(town);
        return hall == null ? null : findVaultSite(level, town, hall);
    }

    private static boolean hallAccessible(ServerLevel level, Town town, BuildingInstance hall, ServerPlayer player) {
        BlockPos core = hall.corePos();
        return core != null && town.dimension.equals(level.dimension())
                && player.distanceToSqr(net.minecraft.world.phys.Vec3.atCenterOf(core))
                <= (ACCESS_RANGE + 16.0D) * (ACCESS_RANGE + 16.0D);
    }

    public static Result status(ServerPlayer player, Town town) {
        Result access = checkAccess(player, town);
        if (!access.ok()) {
            return access;
        }
        ServerLevel level = player.serverLevel();
        int balance = town.vaultBalance(player.getUUID());
        BlockPos pos = vaultPos(town);
        Container vault = vaultContainer(level, town, pos);
        int reserve = vault == null ? -1 : Banknotes.valueIn(vault);
        String where = pos == null ? "未建立" : pos.toShortString();
        if (pos == null) {
            BlockPos suggested = suggestedVaultSite(level, town);
            if (suggested != null) {
                where = "未建立（建议入口 " + suggested.toShortString() + "）";
            }
        }
        return new Result(true, "§6[城镇金库] §f账户 " + balance + " 元 · 实体备付 "
                + (reserve < 0 ? "金库缺失" : reserve + " 元") + " · 位置 " + where
                + " · 城镇财政 " + town.treasuryYuan + " 元（与个人账户隔离）");
    }

    public static Result deposit(ServerPlayer player, Town town, int yuan, String requestId) {
        Result access = checkAccess(player, town);
        if (!access.ok()) {
            return access;
        }
        if (yuan <= 0 || yuan > MAX_AMOUNT) {
            return fail("存款金额必须是 1～" + MAX_AMOUNT + " 元的正整数。");
        }
        if (requestId == null || requestId.isBlank() || requestId.length() > 96) {
            return fail("缺少有效的存款请求号。");
        }
        ServerLevel level = player.serverLevel();
        if (town.vaultPending != null && !town.vaultPending.isEmpty()) {
            Recovery recovery = recover(town, level, player);
            if (!recovery.resolved()) {
                return fail("存在尚未安全恢复的金库事务，已暂停新的存取：" + recovery.message());
            }
        }
        if (town.hasVaultRequest(requestId)) {
            return fail("重复的存款请求，已忽略（不会重复扣款或入账）。");
        }
        PlayerMain main = new PlayerMain(player);
        int available = Banknotes.valueIn(List.of(main));
        if (available < yuan) {
            return fail("背包纸币不足：需要 " + yuan + " 元，现有 " + available + " 元。");
        }
        BuildingInstance hall = operationalHall(town);
        if (hall == null) {
            return fail("城镇还没有已完工的市政厅，不能启用金库。");
        }
        BlockPos pos = vaultPos(town);
        if (pos == null) {
            // Opening a vault is part of a successful deposit only. Find the
            // proposed real chest site, validate the player's range to that
            // site, and create nothing until every precondition has passed.
            if (!hallAccessible(level, town, hall, player)) {
                return fail("离市政厅太远，请走到金库入口附近再操作。");
            }
            BlockPos site = findVaultSite(level, town, hall);
            if (site == null) {
                return fail("附近找不到可放置金库箱的安全位置，或既有金库实体丢失且仍有未兑付余额。");
            }
            if (player.distanceToSqr(net.minecraft.world.phys.Vec3.atCenterOf(site))
                    > ACCESS_RANGE * ACCESS_RANGE) {
                return fail("请走到市政厅外拟建金库入口 " + site.toShortString()
                        + " 的 " + (int) ACCESS_RANGE + " 格内再存款。");
            }
            pos = ensureVault(level, town, site);
            if (pos == null) {
                return fail("无法在该位置建立实体金库箱，交易取消，余额不变。");
            }
        }
        if (!isMarkedVault(level, town, pos)) {
            return fail("金库实体不属于本城镇，或已被替换；交易取消，余额不变。");
        }
        if (player.distanceToSqr(net.minecraft.world.phys.Vec3.atCenterOf(pos)) > ACCESS_RANGE * ACCESS_RANGE) {
            return fail("离实体金库太远，请走到金库 " + (int) ACCESS_RANGE + " 格内再操作。");
        }
        Container vault = vaultContainer(level, town, pos);
        if (vault == null) {
            return fail("实体金库容器不可用，交易取消。");
        }
        if (!(vault instanceof net.minecraft.world.level.block.entity.ChestBlockEntity)
                && !(vault instanceof net.minecraft.world.level.block.entity.BarrelBlockEntity)) {
            return fail("实体金库必须是真实箱子或木桶，交易取消。");
        }
        VaultSnapshot snapshot = VaultSnapshot.capture(vault, main);
        int oldBalance = town.vaultBalance(player.getUUID());
        PendingPlan plan = PendingPlan.prepare("deposit", player.getUUID(), town, level, pos, vault, main,
                yuan, oldBalance, requestId);
        if (plan == null) {
            return fail("实体金库空间不足或无法准确完成这笔存款的找零预演，交易取消，余额不变。");
        }
        boolean committed = false;
        try {
            // R67 write-ahead: the exact before/after note layout and account
            // decision is durable before the first real note moves.
            town.vaultPending = plan.tag.copy();
            TownManager.markDirty(level);
            flushWorld(level);
            hook("deposit-after-intent");
            Banknotes.Cash cash = Banknotes.take(List.of(main), yuan);
            if (cash == null || cash.paidYuan() != yuan) {
                return fail("无法从背包中准确取出 " + yuan + " 元纸币。");
            }
            if (inject("deposit-after-take")) {
                throw new InjectedFailure("deposit-after-take");
            }
            hook("deposit-after-take");
            if (!Banknotes.put(List.of(vault), cash.paid()).isEmpty()) {
                return fail("实体金库已满，无法收下这笔纸币，交易取消。");
            }
            if (!Banknotes.put(List.of(main), cash.looseChange()).isEmpty()) {
                return fail("背包空间不足，无法找零，交易取消。");
            }
            hook("deposit-after-put");
            if (!town.creditVault(player.getUUID(), yuan)) {
                return fail("账户金额溢出，交易取消。");
            }
            if (inject("deposit-after-credit")) {
                throw new InjectedFailure("deposit-after-credit");
            }
            hook("deposit-after-credit");
            if (Banknotes.valueIn(vault) < town.totalVaultAccounts()) {
                return fail("金库备付不足，交易取消。");
            }
            if (!plan.matchesAfter(vault, main, level.registryAccess())) {
                return fail("存款后的真实纸币状态与事务预演不一致，已回滚。");
            }
            town.rememberVaultRequest(requestId);
            town.recordVaultJournal("COMMITTED|deposit|" + player.getUUID() + "|" + yuan + "|"
                    + requestId + "|tick=" + level.getGameTime());
            TownManager.markDirty(level);
            // The commit marker (request + journal + new balance) is durable
            // before the intent is removed.
            flushWorld(level);
            committed = true;
            hook("deposit-after-commit");
            town.vaultPending = null;
            TownManager.markDirty(level);
            flushWorld(level);
            return new Result(true, "§a已存入 " + yuan + " 元：实体金库备付 " + Banknotes.valueIn(vault)
                    + " 元，你的账户余额 " + town.vaultBalance(player.getUUID()) + " 元。");
        } catch (InjectedFailure failure) {
            return fail("存款在 " + failure.getMessage() + " 故障点中断，已完整回滚（故障注入）。");
        } finally {
            if (!committed) {
                snapshot.restore(vault, main);
                setVaultBalance(town, player.getUUID(), oldBalance);
                town.vaultPending = null;
                TownManager.markDirty(level);
                flushWorld(level);
            }
        }
    }

    public static Result withdraw(ServerPlayer player, Town town, int yuan, String requestId) {
        Result access = checkAccess(player, town);
        if (!access.ok()) {
            return access;
        }
        if (yuan <= 0 || yuan > MAX_AMOUNT) {
            return fail("取款金额必须是 1～" + MAX_AMOUNT + " 元的正整数。");
        }
        if (requestId == null || requestId.isBlank() || requestId.length() > 96) {
            return fail("缺少有效的取款请求号。");
        }
        ServerLevel level = player.serverLevel();
        if (town.vaultPending != null && !town.vaultPending.isEmpty()) {
            Recovery recovery = recover(town, level, player);
            if (!recovery.resolved()) {
                return fail("存在尚未安全恢复的金库事务，已暂停新的存取：" + recovery.message());
            }
        }
        if (town.hasVaultRequest(requestId)) {
            return fail("重复的取款请求，已忽略（不会重复出钞或扣账）。");
        }
        BuildingInstance hall = operationalHall(town);
        if (hall == null) {
            return fail("城镇还没有已完工的市政厅，不能使用金库。");
        }
        BlockPos pos = vaultPos(town);
        if (pos == null) {
            return fail("本镇尚未建立实体金库，请先存入纸币。");
        }
        if (!isMarkedVault(level, town, pos)) {
            return fail("实体金库实体缺失、被替换或不属于本城镇；取款取消，账户余额不变。");
        }
        if (player.distanceToSqr(net.minecraft.world.phys.Vec3.atCenterOf(pos)) > ACCESS_RANGE * ACCESS_RANGE) {
            return fail("离实体金库太远，请走到金库 " + (int) ACCESS_RANGE + " 格内再操作。");
        }
        Container vault = vaultContainer(level, town, pos);
        if (vault == null) {
            return fail("实体金库容器不可用，取款取消。");
        }
        int balance = town.vaultBalance(player.getUUID());
        if (balance < yuan) {
            return fail("账户余额不足：需要 " + yuan + " 元，你只有 " + balance + " 元。");
        }
        int reserve = Banknotes.valueIn(vault);
        if (reserve < yuan) {
            return fail("实体金库备付不足：需要 " + yuan + " 元，金库只有 " + reserve + " 元。");
        }
        if (town.totalVaultAccounts() > reserve) {
            return fail("实体金库备付与账户总额不一致，已拒绝取款并保留现场，请核对。");
        }
        PlayerMain main = new PlayerMain(player);
        VaultSnapshot snapshot = VaultSnapshot.capture(vault, main);
        int oldBalance = balance;
        PendingPlan plan = PendingPlan.prepare("withdraw", player.getUUID(), town, level, pos, vault, main,
                yuan, oldBalance, requestId);
        if (plan == null) {
            return fail("实体金库无法准确出钞或背包空间不足，交易取消，余额不变。");
        }
        boolean committed = false;
        try {
            town.vaultPending = plan.tag.copy();
            TownManager.markDirty(level);
            flushWorld(level);
            hook("withdraw-after-intent");
            Banknotes.Cash cash = Banknotes.take(List.of(vault), yuan);
            if (cash == null || cash.paidYuan() != yuan) {
                return fail("实体金库无法准确出钞 " + yuan + " 元。");
            }
            if (inject("withdraw-after-take")) {
                throw new InjectedFailure("withdraw-after-take");
            }
            hook("withdraw-after-take");
            if (!Banknotes.put(List.of(vault), cash.looseChange()).isEmpty()) {
                return fail("金库容器已满，无法放回找零，取款取消。");
            }
            if (!Banknotes.put(List.of(main), cash.paid()).isEmpty()) {
                return fail("背包空间不足，无法装下 " + yuan + " 元纸币，取款取消。");
            }
            hook("withdraw-after-put");
            if (!town.debitVault(player.getUUID(), yuan)) {
                return fail("账户扣款失败，取款取消。");
            }
            if (inject("withdraw-after-debit")) {
                throw new InjectedFailure("withdraw-after-debit");
            }
            hook("withdraw-after-debit");
            if (Banknotes.valueIn(vault) < town.totalVaultAccounts()) {
                return fail("金库备付不足，取款取消。");
            }
            if (!plan.matchesAfter(vault, main, level.registryAccess())) {
                return fail("取款后的真实纸币状态与事务预演不一致，已回滚。");
            }
            town.rememberVaultRequest(requestId);
            town.recordVaultJournal("COMMITTED|withdraw|" + player.getUUID() + "|" + yuan + "|"
                    + requestId + "|tick=" + level.getGameTime());
            TownManager.markDirty(level);
            flushWorld(level);
            committed = true;
            hook("withdraw-after-commit");
            town.vaultPending = null;
            TownManager.markDirty(level);
            flushWorld(level);
            return new Result(true, "§a已取出 " + yuan + " 元：你的账户余额 " + town.vaultBalance(player.getUUID())
                    + " 元，实体金库备付 " + Banknotes.valueIn(vault) + " 元。");
        } catch (InjectedFailure failure) {
            return fail("取款在 " + failure.getMessage() + " 故障点中断，已完整回滚（故障注入）。");
        } finally {
            if (!committed) {
                snapshot.restore(vault, main);
                setVaultBalance(town, player.getUUID(), oldBalance);
                town.vaultPending = null;
                TownManager.markDirty(level);
                flushWorld(level);
            }
        }
    }

    private static void setVaultBalance(Town town, UUID playerId, int balance) {
        if (balance <= 0) {
            town.vaultAccounts.remove(playerId);
        } else {
            town.vaultAccounts.put(playerId, balance);
        }
    }

    private static UUID pendingPlayerId(CompoundTag pending) {
        try {
            return pending.getUUID("player");
        } catch (RuntimeException invalid) {
            return null;
        }
    }

    private static int projectedTotalAccounts(Town town, UUID playerId, int playerBalance) {
        long total = Math.max(0, playerBalance);
        for (var entry : town.vaultAccounts.entrySet()) {
            if (entry.getKey().equals(playerId)) {
                continue;
            }
            Integer balance = entry.getValue();
            if (balance != null && balance > 0) {
                total += balance;
            }
        }
        return total > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) total;
    }

    private static List<ItemStack> readStacks(CompoundTag intent, String key, HolderLookup.Provider provider,
                                              int expectedSize) {
        if (!intent.contains(key, 9)) {
            return null;
        }
        ListTag list = intent.getList(key, 10);
        if (list.size() != expectedSize) {
            Civitas.LOGGER.warn("Vault intent {} size {} != expected {}", key, list.size(), expectedSize);
            return null;
        }
        List<ItemStack> result = new ArrayList<>();
        for (int i = 0; i < expectedSize; i++) {
            CompoundTag slot = list.getCompound(i);
            if (slot.isEmpty()) {
                result.add(ItemStack.EMPTY);
                continue;
            }
            var parsed = ItemStack.parse(provider, slot);
            if (parsed.isEmpty() || parsed.get().isEmpty()) {
                Civitas.LOGGER.warn("Vault intent slot {} in {} could not be parsed: {}", i, key, slot);
                return null;
            }
            result.add(parsed.get());
        }
        return result;
    }

    private static boolean matchesSnapshot(Container container, List<ItemStack> expected,
                                           HolderLookup.Provider provider) {
        if (container.getContainerSize() != expected.size()) {
            return false;
        }
        for (int i = 0; i < expected.size(); i++) {
            var actual = container.getItem(i).saveOptional(provider);
            var wanted = expected.get(i).saveOptional(provider);
            if (!actual.equals(wanted)) {
                return false;
            }
        }
        return true;
    }

    private static boolean compatibleSlot(ItemStack actual, ItemStack before, ItemStack after,
                                          HolderLookup.Provider provider) {
        var current = actual.saveOptional(provider);
        return current.equals(before.saveOptional(provider)) || current.equals(after.saveOptional(provider));
    }

    private static boolean compatibleSnapshot(Container container, List<ItemStack> before, List<ItemStack> after,
                                              HolderLookup.Provider provider) {
        if (container.getContainerSize() != before.size() || before.size() != after.size()) {
            return false;
        }
        for (int i = 0; i < before.size(); i++) {
            if (!compatibleSlot(container.getItem(i), before.get(i), after.get(i), provider)) {
                return false;
            }
        }
        return true;
    }

    private static void writeSnapshot(Container container, List<ItemStack> stacks) {
        for (int i = 0; i < container.getContainerSize(); i++) {
            container.setItem(i, i < stacks.size() ? stacks.get(i).copy() : ItemStack.EMPTY);
        }
        container.setChanged();
    }

    private static Recovery unresolved(String message) {
        return new Recovery(false, "unresolved", message);
    }

    /**
     * Reconcile one durable intent. The commit marker (persisted request id)
     * and the real vault/player slot layouts are the only evidence used; if
     * any of them disagrees with the recorded before/after states the intent
     * is left untouched and new writes are blocked.
     */
    private static Recovery recoverIntent(Town town, ServerLevel level, ServerPlayer player, boolean fromTick) {
        CompoundTag intent = town.vaultPending == null ? null : town.vaultPending.copy();
        if (intent == null || intent.isEmpty()) {
            return new Recovery(true, "none", "没有待恢复的金库事务。");
        }
        if (!INTENT_VERSION.equals(intent.getString("version"))) {
            return unresolved("事务记录版本无法识别。");
        }
        String op = intent.getString("op");
        if (!"deposit".equals(op) && !"withdraw".equals(op)) {
            return unresolved("事务类型无法识别。");
        }
        UUID playerId;
        try {
            playerId = intent.getUUID("player");
        } catch (RuntimeException invalid) {
            return unresolved("事务记录的账户身份损坏。");
        }
        if (!player.getUUID().equals(playerId) || !player.serverLevel().dimension().equals(town.dimension)) {
            return unresolved("事务所属玩家不在城镇金库维度，等待其上线后再核对。");
        }
        int yuan = intent.getInt("yuan");
        int oldBalance = intent.getInt("oldBalance");
        int newBalance = intent.getInt("newBalance");
        if (yuan <= 0 || yuan > MAX_AMOUNT || oldBalance < 0 || newBalance < 0) {
            return unresolved("事务金额记录无效。");
        }
        boolean depositOp = "deposit".equals(op);
        if (depositOp ? newBalance != oldBalance + yuan : oldBalance < yuan || newBalance != oldBalance - yuan) {
            return unresolved("事务余额前后值不一致。");
        }
        String requestId = intent.getString("requestId");
        if (requestId.isBlank() || requestId.length() > 96) {
            return unresolved("事务请求号无效。");
        }
        BlockPos recordedPos = new BlockPos(intent.getInt("vaultX"), intent.getInt("vaultY"),
                intent.getInt("vaultZ"));
        BlockPos currentPos = vaultPos(town);
        if (currentPos == null || !currentPos.equals(recordedPos) || !level.isLoaded(recordedPos)
                || !isMarkedVault(level, town, recordedPos)) {
            return unresolved("金库实体位置或归属与事务记录不一致。");
        }
        Container vault = vaultContainer(level, town, recordedPos);
        if (vault == null) {
            return unresolved("金库容器当前不可用。");
        }
        PlayerMain main = new PlayerMain(player);
        HolderLookup.Provider provider = level.registryAccess();
        int vaultSize = vault.getContainerSize();
        int mainSize = main.getContainerSize();
        List<ItemStack> beforeVault = readStacks(intent, "beforeVault", provider, vaultSize);
        List<ItemStack> afterVault = readStacks(intent, "afterVault", provider, vaultSize);
        List<ItemStack> beforePlayer = readStacks(intent, "beforePlayer", provider, mainSize);
        List<ItemStack> afterPlayer = readStacks(intent, "afterPlayer", provider, mainSize);
        if (beforeVault == null || afterVault == null || beforePlayer == null || afterPlayer == null) {
            return unresolved("事务记录的容器槽位证据不完整或已损坏。");
        }
        boolean vaultBefore = matchesSnapshot(vault, beforeVault, provider);
        boolean vaultAfter = matchesSnapshot(vault, afterVault, provider);
        boolean playerBefore = matchesSnapshot(main, beforePlayer, provider);
        boolean playerAfter = matchesSnapshot(main, afterPlayer, provider);
        boolean exactBefore = vaultBefore && playerBefore;
        boolean exactAfter = vaultAfter && playerAfter;
        boolean compatible = compatibleSnapshot(vault, beforeVault, afterVault, provider)
                && compatibleSnapshot(main, beforePlayer, afterPlayer, provider);
        boolean committedMarker = town.hasVaultRequest(requestId);
        int balance = town.vaultBalance(playerId);

        if (committedMarker) {
            if (balance != newBalance) {
                return unresolved("提交标记与账户余额不一致，拒绝猜测。");
            }
            if (projectedTotalAccounts(town, playerId, newBalance) > Banknotes.valueOf(afterVault)) {
                return unresolved("提交后的金库备付不足以覆盖账户总额。");
            }
            if (!compatible && !exactAfter) {
                return unresolved("提交标记存在，但实体纸币状态与事务记录不符。");
            }
            if (!exactAfter) {
                writeSnapshot(vault, afterVault);
                writeSnapshot(main, afterPlayer);
                if (!matchesSnapshot(vault, afterVault, provider) || !matchesSnapshot(main, afterPlayer, provider)) {
                    return unresolved("补写已提交的实体状态后核对失败。");
                }
            }
            setVaultBalance(town, playerId, newBalance);
            town.vaultPending = null;
            TownManager.markDirty(level);
            flushWorld(level);
            return new Recovery(true, "already-committed", "提交标记已存在，已清除恢复记录，未重复入账。");
        }

        if (balance != oldBalance && balance != newBalance) {
            return unresolved("账户余额既不是事务前值也不是事务后值，拒绝猜测。");
        }
        if (exactBefore) {
            if (balance != oldBalance) {
                return unresolved("实体纸币仍是事务前状态，但账户余额已变化，拒绝猜测。");
            }
            town.vaultPending = null;
            TownManager.markDirty(level);
            flushWorld(level);
            return new Recovery(true, "rolled-back-no-mutation", "实体与账户均未改变，已取消未提交事务。");
        }
        if (exactAfter) {
            if (balance != oldBalance && balance != newBalance) {
                return unresolved("账户余额与事务记录不一致。");
            }
            if (projectedTotalAccounts(town, playerId, newBalance) > Banknotes.valueOf(afterVault)) {
                return unresolved("补提交后的金库备付不足以覆盖账户总额。");
            }
            setVaultBalance(town, playerId, newBalance);
            town.rememberVaultRequest(requestId);
            town.recordVaultJournal("COMMITTED|" + op + "|" + playerId + "|" + yuan + "|" + requestId
                    + "|tick=" + level.getGameTime() + "|recovered=roll-forward");
            TownManager.markDirty(level);
            flushWorld(level);
            town.vaultPending = null;
            TownManager.markDirty(level);
            flushWorld(level);
            return new Recovery(true, "rolled-forward", "实体变更已完成但提交标记缺失，已补记账户与流水一次。");
        }
        if (!compatible) {
            return unresolved("实体纸币状态既不能完整匹配事务前值，也不能由事务前后状态解释，保留现场。");
        }
        if (balance != oldBalance) {
            return unresolved("实体仅部分完成而账户已变为事务后值，证据冲突，拒绝猜测。");
        }
        if (projectedTotalAccounts(town, playerId, oldBalance) > Banknotes.valueOf(beforeVault)) {
            return unresolved("回滚目标的金库备付不足以覆盖原账户总额，保留现场。");
        }
        writeSnapshot(vault, beforeVault);
        writeSnapshot(main, beforePlayer);
        if (!matchesSnapshot(vault, beforeVault, provider) || !matchesSnapshot(main, beforePlayer, provider)) {
            return unresolved("回滚真实纸币后核对失败。");
        }
        setVaultBalance(town, playerId, oldBalance);
        town.vaultPending = null;
        TownManager.markDirty(level);
        flushWorld(level);
        return new Recovery(true, "rolled-back", "发现未提交的半完成实体变更，已按事务前快照完整回滚。");
    }

    private static final class InjectedFailure extends RuntimeException {
        private InjectedFailure(String point) {
            super(point);
        }
    }

    /**
     * Pure preflight of the exact note movement. It runs against copies only;
     * the real containers are never touched until the durable intent exists.
     */
    private record PendingPlan(CompoundTag tag, List<ItemStack> afterVault, List<ItemStack> afterPlayer) {
        static PendingPlan prepare(String op, UUID playerId, Town town, ServerLevel level, BlockPos pos,
                                   Container vault, Container main, int yuan, int oldBalance, String requestId) {
            boolean depositOp = "deposit".equals(op);
            int newBalance = depositOp ? oldBalance + yuan : oldBalance - yuan;
            if (newBalance < 0 || (depositOp && oldBalance > Integer.MAX_VALUE - yuan)) {
                return null;
            }
            HolderLookup.Provider provider = level.registryAccess();
            List<ItemStack> beforeVault = new ArrayList<>();
            List<ItemStack> beforePlayer = new ArrayList<>();
            for (int i = 0; i < vault.getContainerSize(); i++) {
                beforeVault.add(vault.getItem(i).copy());
            }
            for (int i = 0; i < main.getContainerSize(); i++) {
                beforePlayer.add(main.getItem(i).copy());
            }
            SnapshotContainer vaultCopy = new SnapshotContainer(beforeVault);
            SnapshotContainer mainCopy = new SnapshotContainer(beforePlayer);
            if (depositOp) {
                Banknotes.Cash cash = Banknotes.take(List.of(mainCopy), yuan);
                if (cash == null || cash.paidYuan() != yuan) {
                    return null;
                }
                if (!Banknotes.put(List.of(vaultCopy), cash.paid()).isEmpty()
                        || !Banknotes.put(List.of(mainCopy), cash.looseChange()).isEmpty()) {
                    return null;
                }
            } else {
                Banknotes.Cash cash = Banknotes.take(List.of(vaultCopy), yuan);
                if (cash == null || cash.paidYuan() != yuan) {
                    return null;
                }
                if (!Banknotes.put(List.of(vaultCopy), cash.looseChange()).isEmpty()
                        || !Banknotes.put(List.of(mainCopy), cash.paid()).isEmpty()) {
                    return null;
                }
            }
            List<ItemStack> afterVault = vaultCopy.copies();
            List<ItemStack> afterPlayer = mainCopy.copies();
            int reserveAfter = Banknotes.valueOf(afterVault);
            int projectedTotal = projectedTotalAccounts(town, playerId, newBalance);
            if (reserveAfter < projectedTotal) {
                return null;
            }
            CompoundTag tag = new CompoundTag();
            tag.putString("version", INTENT_VERSION);
            tag.putString("op", op);
            tag.putUUID("player", playerId);
            tag.putInt("yuan", yuan);
            tag.putInt("oldBalance", oldBalance);
            tag.putInt("newBalance", newBalance);
            tag.putInt("vaultX", pos.getX());
            tag.putInt("vaultY", pos.getY());
            tag.putInt("vaultZ", pos.getZ());
            tag.putString("requestId", requestId);
            tag.put("beforeVault", saveStacks(beforeVault, provider));
            tag.put("afterVault", saveStacks(afterVault, provider));
            tag.put("beforePlayer", saveStacks(beforePlayer, provider));
            tag.put("afterPlayer", saveStacks(afterPlayer, provider));
            return new PendingPlan(tag, afterVault, afterPlayer);
        }

        boolean matchesAfter(Container vault, Container main, HolderLookup.Provider provider) {
            return matchesSnapshot(vault, afterVault, provider) && matchesSnapshot(main, afterPlayer, provider);
        }
    }

    private static ListTag saveStacks(List<ItemStack> stacks, HolderLookup.Provider provider) {
        ListTag list = new ListTag();
        for (ItemStack stack : stacks) {
            list.add(stack.isEmpty() ? new CompoundTag() : stack.saveOptional(provider));
        }
        return list;
    }

    /** Slot-for-slot scratch container used only to preflight a note movement. */
    private static final class SnapshotContainer implements Container {
        private final List<ItemStack> stacks;

        private SnapshotContainer(List<ItemStack> stacks) {
            this.stacks = new ArrayList<>();
            for (ItemStack stack : stacks) {
                this.stacks.add(stack.copy());
            }
        }

        List<ItemStack> copies() {
            List<ItemStack> result = new ArrayList<>();
            for (ItemStack stack : stacks) {
                result.add(stack.copy());
            }
            return result;
        }

        @Override
        public int getContainerSize() {
            return stacks.size();
        }

        @Override
        public boolean isEmpty() {
            for (ItemStack stack : stacks) {
                if (!stack.isEmpty()) {
                    return false;
                }
            }
            return true;
        }

        @Override
        public ItemStack getItem(int slot) {
            return slot >= 0 && slot < stacks.size() ? stacks.get(slot) : ItemStack.EMPTY;
        }

        @Override
        public ItemStack removeItem(int slot, int count) {
            if (slot < 0 || slot >= stacks.size() || count <= 0) {
                return ItemStack.EMPTY;
            }
            ItemStack stack = stacks.get(slot);
            if (stack.isEmpty()) {
                return ItemStack.EMPTY;
            }
            ItemStack removed = stack.split(count);
            if (stack.isEmpty()) {
                stacks.set(slot, ItemStack.EMPTY);
            }
            return removed;
        }

        @Override
        public ItemStack removeItemNoUpdate(int slot) {
            if (slot < 0 || slot >= stacks.size()) {
                return ItemStack.EMPTY;
            }
            ItemStack removed = stacks.get(slot);
            stacks.set(slot, ItemStack.EMPTY);
            return removed;
        }

        @Override
        public void setItem(int slot, ItemStack stack) {
            if (slot >= 0 && slot < stacks.size()) {
                stacks.set(slot, stack == null ? ItemStack.EMPTY : stack.copy());
            }
        }

        @Override
        public void setChanged() {
        }

        @Override
        public boolean stillValid(Player player) {
            return true;
        }

        @Override
        public void clearContent() {
            for (int i = 0; i < stacks.size(); i++) {
                stacks.set(i, ItemStack.EMPTY);
            }
        }
    }

    private record VaultSnapshot(List<ItemStack> vault, List<ItemStack> main) {
        static VaultSnapshot capture(Container vault, Container main) {
            List<ItemStack> vaultStacks = new ArrayList<>();
            for (int i = 0; i < vault.getContainerSize(); i++) {
                vaultStacks.add(vault.getItem(i).copy());
            }
            List<ItemStack> mainStacks = new ArrayList<>();
            for (int i = 0; i < main.getContainerSize(); i++) {
                mainStacks.add(main.getItem(i).copy());
            }
            return new VaultSnapshot(vaultStacks, mainStacks);
        }

        void restore(Container vault, Container main) {
            for (int i = 0; i < vault.getContainerSize(); i++) {
                vault.setItem(i, i < this.vault.size() ? this.vault.get(i).copy() : ItemStack.EMPTY);
            }
            vault.setChanged();
            for (int i = 0; i < main.getContainerSize(); i++) {
                main.setItem(i, i < this.main.size() ? this.main.get(i).copy() : ItemStack.EMPTY);
            }
            main.setChanged();
        }
    }

    /**
     * The player's real 36-slot main inventory. Equipment and offhand are
     * never consumed, filled, or rolled into vault transactions.
     */
    private static final class PlayerMain implements Container {
        private final ServerPlayer player;

        private PlayerMain(ServerPlayer player) {
            this.player = player;
        }

        @Override
        public int getContainerSize() {
            return 36;
        }

        @Override
        public boolean isEmpty() {
            for (int i = 0; i < 36; i++) {
                if (!player.getInventory().getItem(i).isEmpty()) {
                    return false;
                }
            }
            return true;
        }

        @Override
        public ItemStack getItem(int slot) {
            return slot >= 0 && slot < 36 ? player.getInventory().getItem(slot) : ItemStack.EMPTY;
        }

        @Override
        public ItemStack removeItem(int slot, int count) {
            return slot >= 0 && slot < 36 ? player.getInventory().removeItem(slot, count) : ItemStack.EMPTY;
        }

        @Override
        public ItemStack removeItemNoUpdate(int slot) {
            return slot >= 0 && slot < 36 ? player.getInventory().removeItemNoUpdate(slot) : ItemStack.EMPTY;
        }

        @Override
        public void setItem(int slot, ItemStack stack) {
            if (slot >= 0 && slot < 36) {
                player.getInventory().setItem(slot, stack);
            }
        }

        @Override
        public void setChanged() {
            player.getInventory().setChanged();
        }

        @Override
        public boolean stillValid(Player player) {
            return player == this.player && player.isAlive();
        }

        @Override
        public void clearContent() {
            for (int i = 0; i < 36; i++) {
                player.getInventory().setItem(i, ItemStack.EMPTY);
            }
            player.getInventory().setChanged();
        }
    }
}
