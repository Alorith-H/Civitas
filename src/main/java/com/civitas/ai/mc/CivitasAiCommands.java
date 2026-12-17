package com.civitas.ai.mc;

import com.civitas.ai.core.ControlMode;
import com.civitas.ai.supply.OwnerRegistry;
import com.civitas.town.Town;
import com.civitas.town.TownSavedData;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import java.util.List;
import java.util.UUID;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

/** {@code /civitas ai} status, mode, and read-only diagnostics. */
public final class CivitasAiCommands {
    private CivitasAiCommands() {
    }

    public static LiteralArgumentBuilder<CommandSourceStack> branch() {
        return Commands.literal("ai")
                .then(Commands.literal("status").executes(CivitasAiCommands::status))
                .then(Commands.literal("diag").executes(CivitasAiCommands::diag))
                .then(Commands.literal("mode")
                        .requires(source -> source.hasPermission(2))
                        .then(Commands.literal("legacy")
                                .executes(ctx -> mode(ctx, ControlMode.LEGACY)))
                        .then(Commands.literal("new")
                                .executes(ctx -> mode(ctx, ControlMode.NEW))));
    }

    private static int status(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        ServerLevel level = player.serverLevel();
        Town town = findTown(player);
        CivitasAiRuntime runtime = CivitasAiRuntime.get(level);
        CivitasAiSavedData data = CivitasAiSavedData.getIfPresent(player.server);
        ControlMode fallback = CivitasAiRuntime.defaultMode(player.server);
        ControlMode townMode = town == null ? fallback : runtime.isNewAiEnabled(town.id)
                ? ControlMode.NEW
                : modeOf(data, town.id, fallback);
        int ready = CivitasAiRuntime.readyModuleCount();
        say(player, "§6=== Civitas AI ===");
        say(player, "§7维度：§f" + level.dimension().location() + " §7默认 §f" + fallback.name());
        if (town == null) {
            say(player, "§7城镇：§f无 §7（当前没有可绑定的城镇，显示维度默认 §f" + fallback.name() + "§7）");
        } else {
            say(player, "§7城镇：§f" + town.name + " §7模式 §f" + townMode.name());
        }
        say(player, "§7接入范围：§f" + ready + "/6 就绪"
                + (ready == 6 ? "§a（六个模块都已挂上）" : ready == 1 ? "§7，§e2–6 待接入" : ""));
        say(player, "§a - 1 控制路由与存档 §f就绪");
        for (AiModuleSlot slot : AiModuleSlot.values()) {
            boolean attached = CivitasAiRuntime.isModuleReady(slot);
            say(player, (attached ? "§a - " : "§e - ") + slot.index() + " " + slot.displayName()
                    + (attached ? " §f就绪" : " §f待接入"));
        }
        say(player, "§7Owner 计数：§f" + runtime.owners().holders().size());
        say(player, "§7活动栈：§f" + com.civitas.ai.mc.need.McNeedModule.depth(level)
                + " §7玩家锁：§f" + com.civitas.ai.mc.need.McNeedModule.playerHolds(level)
                + " §7结算义务：§f" + com.civitas.ai.mc.settle.McSettleModule.openObligations(level));
        say(player, "§7SavedData：§f" + savedSummary(data, fallback));
        return 1;
    }

    private static int diag(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        ServerLevel level = player.serverLevel();
        CivitasAiRuntime runtime = CivitasAiRuntime.get(level);
        CivitasAiSavedData data = CivitasAiSavedData.getIfPresent(player.server);
        say(player, "§6=== Civitas AI 诊断（只读）===");
        if (CivitasAiRuntime.modules().isEmpty()) {
            say(player, "§7活跃模块：§f仅底座（无世界模块在 tick）");
        } else {
            StringBuilder names = new StringBuilder();
            for (CivitasWorldModule module : CivitasAiRuntime.modules()) {
                if (!names.isEmpty()) {
                    names.append("，");
                }
                names.append(module.index()).append(' ').append(module.displayName());
            }
            say(player, "§7活跃模块：§f" + names);
        }
        say(player, "§7本维度驱动新 AI：§f" + (runtime.drivesThisLevel() ? "是" : "否"));
        say(player, "§7活动栈深度：§f" + com.civitas.ai.mc.need.McNeedModule.depth(level)
                + " §7玩家施工锁：§f" + com.civitas.ai.mc.need.McNeedModule.playerHolds(level)
                + " §7未完成入库义务：§f" + com.civitas.ai.mc.settle.McSettleModule.openObligations(level));
        say(player, "§7最近保存：§f" + saveStatus(data));
        List<OwnerRegistry.Holder> holders = runtime.owners().holders();
        say(player, "§7Owner 列表：§f" + holders.size() + " §7（只在内存，不写入存档）");
        int shown = 0;
        for (OwnerRegistry.Holder holder : holders) {
            if (shown >= 12) {
                break;
            }
            shown++;
            say(player, "§7 - " + holder.scope().name() + " " + holder.ownerId()
                    + " " + holder.ownerSystem().name() + " task=" + holder.taskId());
        }
        if (holders.size() > shown) {
            say(player, "§7… 另有 " + (holders.size() - shown) + " 条");
        }
        int bytes = data == null ? 0 : data.persistSnapshotBytes();
        say(player, "§7快照大小：§f" + bytes + " §7字节");
        say(player, "§7协议槽：");
        for (AiModuleSlot slot : AiModuleSlot.values()) {
            CompoundTag slotTag = data == null ? new CompoundTag() : data.moduleSlot(slot);
            String size = slotTag.isEmpty() ? "空" : slotTag.sizeInBytes() + " 字节";
            say(player, "§7 - " + slot.index() + " " + slot.id() + " §f" + size);
        }
        return 1;
    }

    private static int mode(CommandContext<CommandSourceStack> ctx, ControlMode mode)
            throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        Town town = findTown(player);
        if (town == null) {
            say(player, "§c附近没有你的城镇，不能切换 /civitas ai mode。");
            return 0;
        }
        String dimension = town.dimension == null
                ? player.serverLevel().dimension().location().toString()
                : town.dimension.location().toString();
        String actor = player.getScoreboardName();
        if (actor == null || actor.isBlank()) {
            actor = player.getUUID().toString();
        }
        CivitasAiRuntime.ModeSwitch result = CivitasAiRuntime.switchTownMode(
                player.serverLevel(), town.id, dimension, mode, actor);
        if (!result.changed()) {
            say(player, "§e" + town.name + " 已经是 " + result.to().name() + "，未改动存档。");
            return 1;
        }
        say(player, "§6[Civitas AI] §f" + town.name + " §7控制模式 §f"
                + result.from().name() + " §7→ §f" + result.to().name());
        say(player, "§7已释放旧路由归属 §f" + result.releasedOwners()
                + " §7条，并写入存档，避免新旧双重执行。");
        int ready = CivitasAiRuntime.readyModuleCount();
        say(player, "§7当前接入范围：§f" + ready + "/6 就绪"
                + "§7（控制路由、SavedData、/civitas ai）。"
                + (ready == 1 ? "§e2–6 待接入§7，寻路、结算、供应链、施工和需求仍走原路径。" : ""));
        return 1;
    }

    private static Town findTown(ServerPlayer player) {
        TownSavedData data = TownSavedData.get(player.server);
        Town town = data.findTownOfPlayer(player.getUUID());
        if (town != null) {
            return town;
        }
        return data.findNear(player.serverLevel().dimension(), player.getX(), player.getZ(), 96.0D);
    }

    private static ControlMode modeOf(CivitasAiSavedData data, UUID townId, ControlMode fallback) {
        if (data == null || townId == null) {
            return fallback;
        }
        ControlMode mode = data.townMode(townId);
        if (mode == ControlMode.SHADOW) {
            return ControlMode.SHADOW;
        }
        return mode;
    }

    private static String savedSummary(CivitasAiSavedData data, ControlMode fallback) {
        if (data == null) {
            return "尚未创建（当前默认 " + fallback.name() + "，新建城镇会自动落盘）";
        }
        String dirty = data.isDirty() ? "§c脏" : "§a干净";
        String recovered = data.recovered() ? " §e已兜底" : "";
        return "已加载 " + CivitasAiSavedData.DATA_NAME + " " + dirty + recovered
                + " §7城镇开关 §f" + data.towns().size()
                + " §7快照 §f" + data.persistSnapshotBytes() + " §7字节";
    }

    private static String saveStatus(CivitasAiSavedData data) {
        if (data == null) {
            return "尚未创建存档（新建城镇首次落盘）";
        }
        if (data.lastSaveTick() < 0L) {
            return "已加载，还没有成功写盘记录" + (data.isDirty() ? "（当前有未写盘改动）" : "");
        }
        return "tick " + data.lastSaveTick() + " " + data.lastSaveReason()
                + (data.isDirty() ? "（当前有未写盘改动）" : "");
    }

    private static void say(ServerPlayer player, String text) {
        player.sendSystemMessage(Component.literal(text));
    }
}
