package com.civitas.town;

import com.civitas.Civitas;
import com.civitas.data.BuildingType;
import com.civitas.data.CivitasData;
import net.minecraft.core.BlockPos;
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
 * Deposits and withdrawals snapshot both real containers and the ledger, and
 * restore all of them on any in-process failure. The persisted journal records
 * committed entries only; true crash recovery of interrupted transactions is
 * not claimed by this slice.</p>
 */
public final class VaultManager {
    public static final double ACCESS_RANGE = 8.0D;
    public static final int MAX_AMOUNT = 1_000_000;
    private static final String VAULT_MARKER = "civitas:vault_town";
    private static volatile String injectedFault;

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
        ServerLevel level = player.serverLevel();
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
        boolean committed = false;
        try {
            Banknotes.Cash cash = Banknotes.take(List.of(main), yuan);
            if (cash == null || cash.paidYuan() != yuan) {
                return fail("无法从背包中准确取出 " + yuan + " 元纸币。");
            }
            if (inject("deposit-after-take")) {
                throw new InjectedFailure("deposit-after-take");
            }
            if (!Banknotes.put(List.of(vault), cash.paid()).isEmpty()) {
                return fail("实体金库已满，无法收下这笔纸币，交易取消。");
            }
            if (!Banknotes.put(List.of(main), cash.looseChange()).isEmpty()) {
                return fail("背包空间不足，无法找零，交易取消。");
            }
            if (!town.creditVault(player.getUUID(), yuan)) {
                return fail("账户金额溢出，交易取消。");
            }
            if (inject("deposit-after-credit")) {
                throw new InjectedFailure("deposit-after-credit");
            }
            if (Banknotes.valueIn(vault) < town.totalVaultAccounts()) {
                return fail("金库备付不足，交易取消。");
            }
            town.rememberVaultRequest(requestId);
            town.recordVaultJournal("COMMITTED|deposit|" + player.getUUID() + "|" + yuan + "|"
                    + requestId + "|tick=" + level.getGameTime());
            TownManager.markDirty(level);
            committed = true;
            return new Result(true, "§a已存入 " + yuan + " 元：实体金库备付 " + Banknotes.valueIn(vault)
                    + " 元，你的账户余额 " + town.vaultBalance(player.getUUID()) + " 元。");
        } catch (InjectedFailure failure) {
            return fail("存款在 " + failure.getMessage() + " 故障点中断，已完整回滚（故障注入）。");
        } finally {
            if (!committed) {
                snapshot.restore(vault, main);
                town.vaultAccounts.put(player.getUUID(), oldBalance);
                if (oldBalance <= 0) {
                    town.vaultAccounts.remove(player.getUUID());
                }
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
        ServerLevel level = player.serverLevel();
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
        boolean committed = false;
        try {
            Banknotes.Cash cash = Banknotes.take(List.of(vault), yuan);
            if (cash == null || cash.paidYuan() != yuan) {
                return fail("实体金库无法准确出钞 " + yuan + " 元。");
            }
            if (inject("withdraw-after-take")) {
                throw new InjectedFailure("withdraw-after-take");
            }
            if (!Banknotes.put(List.of(vault), cash.looseChange()).isEmpty()) {
                return fail("金库容器已满，无法放回找零，取款取消。");
            }
            if (!Banknotes.put(List.of(main), cash.paid()).isEmpty()) {
                return fail("背包空间不足，无法装下 " + yuan + " 元纸币，取款取消。");
            }
            if (!town.debitVault(player.getUUID(), yuan)) {
                return fail("账户扣款失败，取款取消。");
            }
            if (inject("withdraw-after-debit")) {
                throw new InjectedFailure("withdraw-after-debit");
            }
            if (Banknotes.valueIn(vault) < town.totalVaultAccounts()) {
                return fail("金库备付不足，取款取消。");
            }
            town.rememberVaultRequest(requestId);
            town.recordVaultJournal("COMMITTED|withdraw|" + player.getUUID() + "|" + yuan + "|"
                    + requestId + "|tick=" + level.getGameTime());
            TownManager.markDirty(level);
            committed = true;
            return new Result(true, "§a已取出 " + yuan + " 元：你的账户余额 " + town.vaultBalance(player.getUUID())
                    + " 元，实体金库备付 " + Banknotes.valueIn(vault) + " 元。");
        } catch (InjectedFailure failure) {
            return fail("取款在 " + failure.getMessage() + " 故障点中断，已完整回滚（故障注入）。");
        } finally {
            if (!committed) {
                snapshot.restore(vault, main);
                if (oldBalance <= 0) {
                    town.vaultAccounts.remove(player.getUUID());
                } else {
                    town.vaultAccounts.put(player.getUUID(), oldBalance);
                }
            }
        }
    }

    private static final class InjectedFailure extends RuntimeException {
        private InjectedFailure(String point) {
            super(point);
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
