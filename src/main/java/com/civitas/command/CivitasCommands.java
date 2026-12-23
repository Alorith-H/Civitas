package com.civitas.command;

import com.civitas.ai.mc.CivitasAiCommands;
import com.civitas.town.SupplyReport;
import com.civitas.data.CivitasData;
import com.civitas.data.JobType;
import com.civitas.town.Member;
import com.civitas.town.Town;
import com.civitas.town.TownManager;
import com.civitas.town.TownSavedData;
import net.minecraft.nbt.CompoundTag;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.ResourceLocationArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import com.civitas.block.SiteFenceBlock;


public final class CivitasCommands {
    private CivitasCommands() {
    }

    private static boolean interactHook;

    public static void register(RegisterCommandsEvent event) {
        if (!interactHook) {
            interactHook = true;
            NeoForge.EVENT_BUS.addListener(CivitasCommands::onSiteHint);
        }
        CommandDispatcher<CommandSourceStack> dispatcher = event.getDispatcher();
        dispatcher.register(Commands.literal("civitas")
                .then(Commands.literal("found")
                        .requires(source -> source.hasPermission(2))
                        .then(Commands.literal("style")
                                .then(Commands.argument("style", StringArgumentType.word())
                                        .then(Commands.argument("name", StringArgumentType.greedyString())
                                                .executes(ctx -> {
                                                    ServerPlayer player = ctx.getSource().getPlayerOrException();
                                                    String style = StringArgumentType.getString(ctx, "style");
                                                    String name = StringArgumentType.getString(ctx, "name");
                                                    TownManager.foundTown(player, player.blockPosition(), name, style);
                                                    return 1;
                                                }))))
                        .then(Commands.argument("name", StringArgumentType.greedyString())
                                .executes(ctx -> {
                                    ServerPlayer player = ctx.getSource().getPlayerOrException();
                                    String name = StringArgumentType.getString(ctx, "name");
                                    TownManager.foundTown(player, player.blockPosition(), name);
                                    return 1;
                                })))
                .then(Commands.literal("styles")
                        .executes(ctx -> {
                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                            player.sendSystemMessage(Component.literal("§6=== 殖民地风格包 ==="));
                            if (CivitasData.allStyles().isEmpty()) {
                                player.sendSystemMessage(Component.literal("§e尚未加载风格包（检查 data/civitas/styles）。"));
                                return 1;
                            }
                            for (var pack : CivitasData.allStyles()) {
                                player.sendSystemMessage(Component.literal("§e" + pack.id() + " §f— " + pack.name()
                                        + "§7：" + pack.description()));
                            }
                            player.sendSystemMessage(Component.literal(
                                    "§7建城：§f/civitas found style <id> <城镇名> §7或 §f/civitas found <城镇名>§7（按周围林木选风格）"));
                            return 1;
                        }))
                .then(Commands.literal("join")
                        .executes(ctx -> {
                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                            Town town = findNear(player);
                            if (town == null) {
                                TownManager.msg(player, "§c附近没有可加入的城镇。");
                                return 0;
                            }
                            TownManager.commandJoin(player, town);
                            return 1;
                        }))
                .then(Commands.literal("gui")
                        .executes(ctx -> {
                            TownManager.openNearest(ctx.getSource().getPlayerOrException());
                            return 1;
                        })
                        .then(Commands.argument("tab", IntegerArgumentType.integer(0, 7))
                                .executes(ctx -> {
                                    TownManager.openNearest(ctx.getSource().getPlayerOrException(),
                                            IntegerArgumentType.getInteger(ctx, "tab"));
                                    return 1;
                                })))
                .then(Commands.literal("shortages")
                        .executes(ctx -> shortages(ctx.getSource().getPlayerOrException())))
                .then(Commands.literal("finance")
                        .executes(ctx -> {
                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                            Town town = ownedTown(player);
                            if (town == null) {
                                TownManager.msg(player, "§c你还没有城镇，无法查看财政。");
                                return 0;
                            }
                            if (!com.civitas.town.TownRoles.canView(town, player.getUUID())) {
                                TownManager.msg(player, "§c你不是该城镇成员，无法查看财政。");
                                return 0;
                            }
                            TownManager.msg(player, TownManager.financeSummary(player.serverLevel(), town, player.getUUID()));
                            return 1;
                        })
                        .then(Commands.literal("donate")
                                .then(Commands.argument("amount", IntegerArgumentType.integer())
                                        .executes(ctx -> {
                                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                                            Town town = ownedTown(player);
                                            if (town == null) {
                                                TownManager.msg(player, "§c你还没有城镇，无法向金库捐赠。");
                                                return 0;
                                            }
                                            int amount = IntegerArgumentType.getInteger(ctx, "amount");
                                            return TownManager.donateToTreasury(player, town, amount) ? 1 : 0;
                                        })))
                        .then(Commands.literal("relief")
                                .then(Commands.argument("citizenName", StringArgumentType.string())
                                        .then(Commands.argument("amount", IntegerArgumentType.integer())
                                                .executes(ctx -> {
                                                    ServerPlayer player = ctx.getSource().getPlayerOrException();
                                                    Town town = ownedTown(player);
                                                    if (town == null) {
                                                        TownManager.msg(player, "§c你还没有城镇，无法发放救济。");
                                                        return 0;
                                                    }
                                                    String citizenName = StringArgumentType.getString(ctx, "citizenName");
                                                    int amount = IntegerArgumentType.getInteger(ctx, "amount");
                                                    return TownManager.grantRelief(player, town, citizenName, amount) ? 1 : 0;
                                                }))))
                        .then(Commands.literal("procure")
                                .then(Commands.argument("itemId", ResourceLocationArgument.id())
                                        .then(Commands.argument("count", IntegerArgumentType.integer())
                                                .then(Commands.argument("unitPrice", IntegerArgumentType.integer())
                                                        .executes(ctx -> {
                                                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                                                            Town town = ownedTown(player);
                                                            if (town == null) {
                                                                TownManager.msg(player, "§c你还没有城镇，无法进行公共采购。");
                                                                return 0;
                                                            }
                                                            String itemId = ResourceLocationArgument.getId(ctx, "itemId").toString();
                                                            int count = IntegerArgumentType.getInteger(ctx, "count");
                                                            int unitPrice = IntegerArgumentType.getInteger(ctx, "unitPrice");
                                                            return TownManager.procureGoods(player, town, itemId, count, unitPrice) ? 1 : 0;
                                                        })))))
                        .then(Commands.literal("tax")
                                .then(Commands.argument("percent", IntegerArgumentType.integer())
                                        .executes(ctx -> {
                                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                                            Town town = ownedTown(player);
                                            if (town == null) {
                                                TownManager.msg(player, "§c你还没有城镇，无法调整税率。");
                                                return 0;
                                            }
                                            int percent = IntegerArgumentType.getInteger(ctx, "percent");
                                            return TownManager.setMarketTax(player, town, percent) ? 1 : 0;
                                        })))
                        .then(Commands.literal("budget")
                                .then(Commands.argument("category", StringArgumentType.word())
                                        .then(Commands.literal("off")
                                                .executes(ctx -> {
                                                    ServerPlayer player = ctx.getSource().getPlayerOrException();
                                                    Town town = ownedTown(player);
                                                    if (town == null) {
                                                        TownManager.msg(player, "§c你还没有城镇，无法调整财政预算。");
                                                        return 0;
                                                    }
                                                    String category = StringArgumentType.getString(ctx, "category");
                                                    return TownManager.setFinanceBudget(player, town, category, null, true) ? 1 : 0;
                                                }))
                                        .then(Commands.argument("amount", IntegerArgumentType.integer())
                                                .executes(ctx -> {
                                                    ServerPlayer player = ctx.getSource().getPlayerOrException();
                                                    Town town = ownedTown(player);
                                                    if (town == null) {
                                                        TownManager.msg(player, "§c你还没有城镇，无法调整财政预算。");
                                                        return 0;
                                                    }
                                                    String category = StringArgumentType.getString(ctx, "category");
                                                    int amount = IntegerArgumentType.getInteger(ctx, "amount");
                                                    return TownManager.setFinanceBudget(player, town, category, amount, false) ? 1 : 0;
                                                })))))
                .then(Commands.literal("citizens")
                        .executes(ctx -> citizens(ctx.getSource().getPlayerOrException(), 1))
                        .then(Commands.argument("page", IntegerArgumentType.integer(1))
                                .executes(ctx -> citizens(ctx.getSource().getPlayerOrException(),
                                        IntegerArgumentType.getInteger(ctx, "page")))))
                .then(Commands.literal("social")
                        .executes(ctx -> social(ctx.getSource().getPlayerOrException()))
                        .then(Commands.literal("immigration")
                                .then(Commands.argument("toggle", StringArgumentType.word())
                                        .executes(ctx -> socialImmigration(ctx.getSource().getPlayerOrException(),
                                                StringArgumentType.getString(ctx, "toggle"))))))
                .then(Commands.literal("chronicle")
                        .executes(ctx -> chronicle(ctx.getSource().getPlayerOrException(), 1))
                        .then(Commands.argument("page", IntegerArgumentType.integer(1))
                                .executes(ctx -> chronicle(ctx.getSource().getPlayerOrException(),
                                        IntegerArgumentType.getInteger(ctx, "page")))))
                .then(Commands.literal("decree")
                        .executes(ctx -> decreeList(ctx.getSource().getPlayerOrException()))
                        .then(Commands.argument("name", StringArgumentType.word())
                                .then(Commands.argument("value", StringArgumentType.word())
                                        .executes(ctx -> decreeSet(ctx.getSource().getPlayerOrException(),
                                                StringArgumentType.getString(ctx, "name"),
                                                StringArgumentType.getString(ctx, "value"))))))
                .then(Commands.literal("role")
                        .executes(ctx -> roleList(ctx.getSource().getPlayerOrException()))
                        .then(Commands.literal("officer")
                                .then(Commands.literal("add")
                                        .then(Commands.argument("player", StringArgumentType.greedyString())
                                                .executes(ctx -> roleOfficer(ctx.getSource().getPlayerOrException(),
                                                        StringArgumentType.getString(ctx, "player"), true))))
                                .then(Commands.literal("remove")
                                        .then(Commands.argument("player", StringArgumentType.greedyString())
                                                .executes(ctx -> roleOfficer(ctx.getSource().getPlayerOrException(),
                                                        StringArgumentType.getString(ctx, "player"), false))))))
                .then(Commands.literal("status")
                        .executes(ctx -> {
                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                            Town town = ownedTown(player);
                            if (town == null) {
                                TownManager.msg(player, "§e你还没有城镇。");
                                return 0;
                            }
                            Member member = town.members.get(player.getUUID());
                            player.sendSystemMessage(Component.literal("§6=== " + town.name + " ==="));
                            player.sendSystemMessage(Component.literal("§7身份：" + (member == null ? "访客" : member.role.display())
                                    + "  人口：" + town.citizenCount() + "  成员：" + town.members.size()
                                    + "  床位：" + town.bedsUsed() + "/" + town.housingCapacity()));
                            player.sendSystemMessage(Component.literal("§7食物：" + TownManager.foodCount(player.serverLevel(), town)
                                    + "  仓库物品：" + TownManager.stockTotal(player.serverLevel(), town)
                                    + "  金库：" + town.treasuryYuan + "元"
                                    + "  自动审批：" + (town.autoApprove ? "开" : "关")));
                            var stylePack = CivitasData.styleOrNull(town.colonyStyle);
                            String styleLabel = stylePack == null ? town.colonyStyle : stylePack.name();
                            player.sendSystemMessage(Component.literal("§7风格：§f" + styleLabel
                                    + "§7（" + town.colonyStyle + "）  时代："
                                    + com.civitas.city.EraManager.getEra(town).display()
                                    + "  城区：" + town.districts.size()
                                    + "  建筑：" + town.buildings.size()
                                    + "  待审批：" + town.proposals.size()));
                            player.sendSystemMessage(Component.literal("§7规划：" + town.plannerStatus));
                            for (var proposal : town.proposalList()) {
                                player.sendSystemMessage(Component.literal("§e - " + proposal.typeName() + " @ "
                                        + proposal.originX + "," + proposal.originY + "," + proposal.originZ
                                        + "：" + proposal.reason));
                            }
                            return 1;
                        }))
                .then(Commands.literal("era")
                        .executes(ctx -> {
                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                            Town town = ownedTown(player);
                            if (town == null) {
                                return 0;
                            }
                            com.civitas.city.Era era = com.civitas.city.EraManager.getEra(town);
                            TownManager.msg(player, "§e当前时代：§f" + era.display()
                                    + "§e。人口 " + town.citizenCount()
                                    + "，金库 " + town.treasuryYuan + " 元。");
                            if (com.civitas.city.EraManager.canAdvance(town)) {
                                TownManager.msg(player, "§a已满足演进条件，下一次规划时会自动尝试晋级。");
                            }
                            return 1;
                        })
                        .then(Commands.literal("advance")
                                .requires(source -> source.hasPermission(2))
                                .executes(ctx -> {
                                    ServerPlayer player = ctx.getSource().getPlayerOrException();
                                    Town town = ownedTown(player);
                                    if (town == null) {
                                        return 0;
                                    }
                                    if (com.civitas.city.EraManager.tryAdvance(town)) {
                                        TownManager.msg(player, "§a时代已演进至 §f"
                                                + com.civitas.city.EraManager.getEra(town).display());
                                        TownManager.markDirty(player.serverLevel());
                                        return 1;
                                    }
                                    TownManager.msg(player, "§c尚不满足演进条件（人口/金库）。");
                                    return 0;
                                })))
                .then(Commands.literal("districts")
                        .executes(ctx -> {
                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                            Town town = ownedTown(player);
                            if (town == null) {
                                return 0;
                            }
                            com.civitas.city.DistrictManager.ensureDefaultDistricts(town);
                            TownManager.msg(player, "§6=== 城区 ===");
                            for (com.civitas.city.District d : town.districts) {
                                TownManager.msg(player, "§e" + d.name + "§7 [" + d.type.name()
                                        + "] r=" + d.radius
                                        + " 保护=" + d.protectionLevel
                                        + " 风格=" + d.stylePreference.display());
                            }
                            return 1;
                        }))
                .then(Commands.literal("auto")
                        .then(Commands.literal("on").executes(ctx -> setAuto(ctx.getSource(), true)))
                        .then(Commands.literal("off").executes(ctx -> setAuto(ctx.getSource(), false)))
                        .executes(ctx -> {
                            Town town = ownedTown(ctx.getSource().getPlayerOrException());
                            if (town == null) {
                                return 0;
                            }
                            TownManager.msg(ctx.getSource().getPlayerOrException(), "§e自动审批当前："
                                    + (town.autoApprove ? "§a开" : "§c关") + "§e。使用 /civitas auto on|off 修改。");
                            return 1;
                        }))
                .then(Commands.literal("plan")
                        .requires(source -> source.hasPermission(2))
                        .executes(ctx -> {
                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                            Town town = ownedTown(player);
                            if (town == null) {
                                return 0;
                            }
                            TownManager.forcePlanning(player.serverLevel(), town);
                            TownManager.msg(player, "§a已请求规划者重新评估需求，数秒内生成新提案。");
                            return 1;
                        }))
                .then(Commands.literal("supplies")
                        .requires(source -> source.hasPermission(2))
                        .executes(ctx -> {
                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                            Town town = ownedTown(player);
                            if (town == null) {
                                TownManager.msg(player, "§c附近没有你的城镇。");
                                return 0;
                            }
                            TownManager.giveSupplies(player, town);
                            return 1;
                        }))
                .then(Commands.literal("resite")
                        .requires(source -> source.hasPermission(2))
                        .executes(ctx -> {
                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                            Town town = ownedTown(player);
                            if (town == null) {
                                TownManager.msg(player, "§c附近没有你的城镇。");
                                return 0;
                            }
                            return TownManager.resiteTown(player, town);
                        }))
                .then(Commands.literal("relayout")
                        .requires(source -> source.hasPermission(2))
                        .executes(ctx -> {
                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                            Town town = ownedTown(player);
                            if (town == null) {
                                TownManager.msg(player, "§c附近没有你的城镇。");
                                return 0;
                            }
                            return TownManager.relayoutTown(player, town);
                        }))
                .then(Commands.literal("roads")
                        .requires(source -> source.hasPermission(2))
                        .executes(ctx -> {
                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                            Town town = ownedTown(player);
                            if (town == null) {
                                TownManager.msg(player, "§c附近没有你的城镇。");
                                return 0;
                            }
                            TownManager.repaveRoads(player, town);
                            return 1;
                        }))
                .then(Commands.literal("approve")
                        .requires(source -> source.hasPermission(2))
                        .executes(ctx -> {
                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                            Town town = ownedTown(player);
                            if (town == null) {
                                return 0;
                            }
                            return TownManager.debugApproveFirst(player, town) ? 1 : 0;
                        }))
                .then(Commands.literal("reject")
                        .requires(source -> source.hasPermission(2))
                        .executes(ctx -> {
                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                            Town town = ownedTown(player);
                            if (town == null) {
                                return 0;
                            }
                            return TownManager.debugRejectFirst(player, town) ? 1 : 0;
                        }))
                .then(Commands.literal("spawn")
                        .requires(source -> source.hasPermission(2))
                        .executes(ctx -> spawnCitizen(ctx.getSource(), ""))
                        .then(Commands.argument("job", StringArgumentType.word())
                                .suggests((ctx, builder) -> {
                                    for (JobType job : CivitasData.allJobs()) {
                                        builder.suggest(job.id().getPath());
                                    }
                                    return builder.buildFuture();
                                })
                                .executes(ctx -> spawnCitizen(ctx.getSource(),
                                        StringArgumentType.getString(ctx, "job")))))
                .then(Commands.literal("save")
                        .requires(source -> source.hasPermission(2))
                        .executes(ctx -> {
                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                            TownSavedData.saveNow(player.server);
                            TownManager.msg(player, "§a城镇数据已保存到世界存档。");
                            return 1;
                        }))
                .then(Commands.literal("propose")
                        .requires(source -> source.hasPermission(2))
                        .then(Commands.argument("building", StringArgumentType.word())
                                .suggests((ctx, builder) -> {
                                    for (var building : CivitasData.allBuildings()) {
                                        builder.suggest(building.id().getPath());
                                    }
                                    return builder.buildFuture();
                                })
                                .executes(ctx -> {
                                    ServerPlayer player = ctx.getSource().getPlayerOrException();
                                    Town town = ownedTown(player);
                                    if (town == null) {
                                        TownManager.msg(player, "§c附近没有你的城镇。");
                                        return 0;
                                    }
                                    return TownManager.debugPropose(player, town,
                                            StringArgumentType.getString(ctx, "building")) ? 1 : 0;
                                })))
                .then(Commands.literal("innrate")
                        .then(Commands.argument("yuan", IntegerArgumentType.integer(1, 5000))
                                .executes(ctx -> {
                                    ServerPlayer player = ctx.getSource().getPlayerOrException();
                                    Town town = ownedTown(player);
                                    if (town == null) {
                                        TownManager.msg(player, "§e你还没有城镇。");
                                        return 0;
                                    }
                                    int yuan = IntegerArgumentType.getInteger(ctx, "yuan");
                                    TownManager.setInnRate(player, town, yuan);
                                    return 1;
                                }))
                        .executes(ctx -> {
                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                            Town town = ownedTown(player);
                            if (town == null) {
                                return 0;
                            }
                            TownManager.msg(player, "§e当前旅馆房价：每晚 " + town.innNightlyRate
                                    + " 元。用法：/civitas innrate <元>");
                            return 1;
                        }))
                .then(Commands.literal("rank")
                        .requires(source -> source.hasPermission(2))
                        .then(Commands.argument("level", IntegerArgumentType.integer(1, 4))
                                .executes(ctx -> rankBuildings(ctx.getSource(),
                                        IntegerArgumentType.getInteger(ctx, "level"), false)))
                        .then(Commands.literal("all")
                                .then(Commands.argument("level", IntegerArgumentType.integer(1, 4))
                                        .executes(ctx -> rankBuildings(ctx.getSource(),
                                                IntegerArgumentType.getInteger(ctx, "level"), true)))))
                .then(Commands.literal("upgrade")
                        .requires(source -> source.hasPermission(2))
                        .executes(ctx -> {
                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                            Town town = ownedTown(player);
                            if (town == null) {
                                TownManager.msg(player, "§c附近没有你的城镇。");
                                return 0;
                            }
                            TownManager.upgradeNearest(player, town, player.serverLevel());
                            return 1;
                        }))
                .then(orderBranch())
                .then(Commands.literal("market")
                        .then(Commands.literal("buy")
                                .then(Commands.argument("item", StringArgumentType.word())
                                        .executes(ctx -> {
                                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                                            Town town = ownedTown(player);
                                            if (town == null) {
                                                TownManager.msg(player, "§c附近没有你的城镇。");
                                                return 0;
                                            }
                                            String item = normalizeItem(StringArgumentType.getString(ctx, "item"));
                                            return com.civitas.town.MarketManager.playerBuy(player, town, item, 1) ? 1 : 0;
                                        })))
                        .then(Commands.literal("sell")
                                .then(Commands.argument("item", StringArgumentType.word())
                                        .executes(ctx -> {
                                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                                            Town town = ownedTown(player);
                                            if (town == null) {
                                                TownManager.msg(player, "§c附近没有你的城镇。");
                                                return 0;
                                            }
                                            String item = normalizeItem(StringArgumentType.getString(ctx, "item"));
                                            return com.civitas.town.MarketManager.playerSell(player, town, item, 1) ? 1 : 0;
                                        }))))
                .then(vaultBranch())
                .then(Commands.literal("work")
                        .executes(ctx -> {
                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                            Town town = ownedTown(player);
                            if (town == null) {
                                TownManager.msg(player, "§c附近没有你的城镇。");
                                return 0;
                            }
                            TownManager.commandWork(player);
                            return 1;
                        }))
                .then(Commands.literal("hungry")
                        .requires(source -> source.hasPermission(2))
                        .executes(ctx -> {
                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                            Town town = ownedTown(player);
                            if (town == null) {
                                TownManager.msg(player, "§c附近没有城镇。");
                                return 0;
                            }
                            TownManager.debugMakeHungry(player, town);
                            return 1;
                        }))
                .then(Commands.literal("abandon")
                        .requires(source -> source.hasPermission(2))
                        .executes(ctx -> {
                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                            Town town = ownedTown(player);
                            if (town == null) {
                                return 0;
                            }
                            return TownManager.debugAbandon(player, town) ? 1 : 0;
                        }))
                .then(Commands.literal("debug")
                        .requires(source -> source.hasPermission(2))
                        .executes(ctx -> {                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                            Town town = ownedTown(player);
                            if (town == null) {
                                TownManager.msg(player, "§c附近没有城镇。");
                                return 0;
                            }
                            player.sendSystemMessage(Component.literal("§6=== 建筑 (" + town.buildings.size() + ") ==="));
                            for (var building : town.buildingList()) {
                                player.sendSystemMessage(Component.literal("§7- " + building.typeName()
                                        + " [" + building.status.display() + "] "
                                        + Math.round(building.progress() * 100) + "% @ "
                                        + building.corePos().getX() + "," + building.corePos().getY() + ","
                                        + building.corePos().getZ() + " level=" + building.level
                                        + " stored=" + com.civitas.town.TownStorage.total(
                                        com.civitas.town.TownStorage.containersFor(player.serverLevel(), building))));
                            }
                            player.sendSystemMessage(Component.literal("§6=== 市民 (" + town.citizenCount() + ") ==="));
                            for (var record : town.citizenList()) {
                                var entity = player.serverLevel().getEntity(record.entityId);
                                String pos = entity == null ? "未加载" : entity.blockPosition().toShortString();
                                player.sendSystemMessage(Component.literal("§7- " + record.name + " "
                                        + town.jobDisplayName(record.jobId) + " 饥饿" + record.hunger
                                        + " 精力" + record.energy + " 满意" + record.satisfaction
                                        + " 家=" + town.buildingName(record.homeId)
                                        + " 状态=" + record.activity + " 位置=" + pos));
                            }
                            player.sendSystemMessage(Component.literal("§6=== 提案 (" + town.proposals.size() + ") ==="));
                            for (var proposal : town.proposalList()) {
                                player.sendSystemMessage(Component.literal("§7- " + proposal.typeName() + " @ "
                                        + proposal.originX + "," + proposal.originY + "," + proposal.originZ
                                        + " 材料=" + proposal.materials));
                            }
                            return 1;
                        }))
                .then(Commands.literal("job")
                        .then(Commands.argument("job", StringArgumentType.word())
                                .suggests((ctx, builder) -> {
                                    for (JobType job : CivitasData.allJobs()) {
                                        builder.suggest(job.id().getPath());
                                    }
                                    return builder.buildFuture();
                                })
                                .executes(ctx -> {
                                    ServerPlayer player = ctx.getSource().getPlayerOrException();
                                    Town town = ownedTown(player);
                                    if (town == null) {
                                        TownManager.msg(player, "§c附近没有你的城镇。");
                                        return 0;
                                    }
                                    String job = normalizeJob(StringArgumentType.getString(ctx, "job"));
                                    return TownManager.commandTakeJob(player, town, job) ? 1 : 0;
                                })))
                .then(CivitasAiCommands.branch())
                .then(Commands.literal("help")
                        .executes(ctx -> {
                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                            player.sendSystemMessage(Component.literal("§6Civitas 指令"));
                            player.sendSystemMessage(Component.literal("§f/civitas found <名称> §7（需权限 2）以当前位置为大厅奠基"));
                            player.sendSystemMessage(Component.literal("§f/civitas join §7登记为附近城镇市民"));
                            player.sendSystemMessage(Component.literal("§f/civitas gui [页] §7打开界面；页 0 总览 1 提案 2 市民 3 工作 4 市场 5 工地 6 补货 7 订单"));
                            player.sendSystemMessage(Component.literal("§f/civitas status §7查看城镇状态和提案"));
                            player.sendSystemMessage(Component.literal("§f/civitas auto on|off §7开关自动审批"));
                            player.sendSystemMessage(Component.literal("§f/civitas decree [名称 值] §7查看法令；镇长可修改聚集、宵禁、救济、税率、移民、自动审批与采购/救济预算"));
                            player.sendSystemMessage(Component.literal("§f/civitas role §7查看自己的身份、镇长与官员；镇长可 officer add|remove <成员>"));
                            player.sendSystemMessage(Component.literal("§f/civitas plan §7立即刷新规划（权限 2）"));
                            player.sendSystemMessage(Component.literal("§f/civitas shortages §7镇长查看共享调拨工地当前一步的补货清单"));
                            player.sendSystemMessage(Component.literal("§f/civitas supplies §7发放调试物资（权限 2）"));
                            player.sendSystemMessage(Component.literal("§f/civitas relayout §7重排整地并重建开局建筑（权限 2）"));
                            player.sendSystemMessage(Component.literal("§f/civitas roads §7重铺门到中心的土径与路灯（权限 2）"));
                            player.sendSystemMessage(Component.literal("§f/civitas spawn [职业] §7生成一名调试市民（权限 2）"));
                            player.sendSystemMessage(Component.literal("§f/civitas approve|reject §7处理第一个提案（权限 2）"));
                            player.sendSystemMessage(Component.literal("§f/civitas save §7立即保存城镇数据（权限 2）"));
                            player.sendSystemMessage(Component.literal("§f/civitas job <职业> §7让玩家接取工作"));
                            player.sendSystemMessage(Component.literal("§f/civitas work §7在建筑附近贡献一次工作"));
                            player.sendSystemMessage(Component.literal("§f/civitas propose <建筑> §7强制生成规划提案（权限 2）"));
                            player.sendSystemMessage(Component.literal("§f/civitas upgrade §7升级附近可升级建筑（权限 2）"));
                            player.sendSystemMessage(Component.literal("§f/civitas rank <1-4> §7立刻把附近建筑换成该等级蓝图（权限 2）"));
                            player.sendSystemMessage(Component.literal("§f/civitas rank all <1-4> §7立刻把全镇建筑换成该等级（权限 2）"));
                            player.sendSystemMessage(Component.literal("§f/civitas market buy|sell <物品> §7与市场按浮动价格交易"));
                            player.sendSystemMessage(Component.literal("§f/civitas order §7查看线上配送订单"));
                            player.sendSystemMessage(Component.literal("§f/civitas order cancel <订单号> §7买家、镇长或官员取消未完成订单并原路退款"));
                            player.sendSystemMessage(Component.literal("§f/civitas vault [status] §7查看个人金库账户、实体备付和位置"));
                            player.sendSystemMessage(Component.literal("§f/civitas vault deposit|withdraw <元> [请求号] §7在实体金库存入/取出真实纸币"));
                            player.sendSystemMessage(Component.literal("§f/civitas hungry §7调试：让市民变饿（权限 2）"));
                            player.sendSystemMessage(Component.literal("§f/civitas abandon §7调试：移除当前城镇数据（权限 2）"));
                            player.sendSystemMessage(Component.literal("§f/civitas ai status|mode|diag §7新 AI 协议层控制（mode 需权限 2）"));
                            return 1;
                        })));
    }

    private static int rankBuildings(CommandSourceStack source, int level, boolean all)
            throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerPlayer player = source.getPlayerOrException();
        Town town = ownedTown(player);
        if (town == null) {
            TownManager.msg(player, "§c附近没有你的城镇。");
            return 0;
        }
        return TownManager.rankBuildings(player, town, level, all);
    }

    private static int spawnCitizen(CommandSourceStack source, String job) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerPlayer player = source.getPlayerOrException();
        Town town = ownedTown(player);
        if (town == null) {
            TownManager.msg(player, "§c附近没有你的城镇。");
            return 0;
        }
        return TownManager.debugSpawnCitizen(player, town, normalizeJob(job)) ? 1 : 0;
    }

    private static String normalizeJob(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        return raw.contains(":") ? raw : "civitas:" + raw;
    }

    private static String normalizeItem(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        return raw.contains(":") ? raw : "minecraft:" + raw;
    }

    private static int setAuto(CommandSourceStack source, boolean value) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerPlayer player = source.getPlayerOrException();
        Town town = ownedTown(player);
        if (town == null) {
            TownManager.msg(player, "§c附近没有你的城镇。");
            return 0;
        }
        if (!com.civitas.town.TownRoles.isManager(town, player.getUUID()) && !source.hasPermission(2)) {
            TownManager.msg(player, "§c只有创始人、官员或管理员可以修改自动审批。");
            return 0;
        }
        TownManager.setAutoApprove(town, value, player, player.serverLevel());
        return 1;
    }

    private static int shortages(ServerPlayer player) {
        Town town = ownedTown(player);
        if (!SupplyReport.allowed(player, town)) {
            TownManager.msg(player, "请由镇长在本镇所在维度查询。");
            return 0;
        }
        var groups = SupplyReport.groups(player, town);
        String prefix = "§6[工地补给] §f";
        if (groups.isEmpty()) {
            player.sendSystemMessage(Component.literal(prefix + "当前没有待送的共享调拨请求。"));
            return 1;
        }
        for (int i = 0; i < groups.size(); i++) {
            CompoundTag group = groups.getCompound(i);
            String item = group.getString("item");
            var id = ResourceLocation.tryParse(item);
            Component label = id == null ? Component.literal(item) : BuiltInRegistries.ITEM.getOptional(id)
                    .map(value -> value.getDescription()).orElse(Component.literal(item));
            var sites = group.getList("sites", 10);
            for (int j = 0; j < sites.size(); j++) {
                var row = sites.getCompound(j);
                player.sendSystemMessage(Component.literal(prefix + row.getString("location") + " ").append(label)
                        .append(row.getBoolean("carried") ? "×1 §b在途" : "×1 §e待送"));
            }
            int demand = sites.size();
            int transit = group.getInt("transit");
            int stock = group.getInt("stock");
            int missing = group.getInt("missing");
            String destination = "";
            if (missing > 0) {
                destination = !group.contains("box") ? " §e暂未确认可达仓箱，请稍后再查或直接补到对应工地箱"
                        : " §b建议投放箱 (" + group.getString("box") + ")";
            }
            player.sendSystemMessage(Component.literal(prefix + item + " 当前步需求 " + demand + " 在途 " + transit
                    + " 共享仓库存量 " + stock + " §a还需补入共享仓库 " + missing + destination));
        }
        return 1;
    }

    private static int citizens(ServerPlayer player, int page) {
        Town town = ownedTown(player);
        if (town == null) {
            TownManager.msg(player, "§c你还没有城镇，无法查看市民。");
            return 0;
        }
        if (!com.civitas.town.TownRoles.canView(town, player.getUUID())) {
            TownManager.msg(player, "§c你不是该城镇成员，无法查看市民。");
            return 0;
        }
        com.civitas.town.CitizenHappiness.refreshTown(player.serverLevel(), town);
        var records = town.citizenList();
        int pageSize = 5;
        int pages = Math.max(1, (records.size() + pageSize - 1) / pageSize);
        page = Math.min(page, pages);
        TownManager.msg(player, "§6=== 市民与就业（" + records.size() + "）第 " + page + "/" + pages + " 页 ===");
        if (records.isEmpty()) {
            TownManager.msg(player, "§e当前没有已登记市民。");
            return 1;
        }
        int from = (page - 1) * pageSize;
        int to = Math.min(records.size(), from + pageSize);
        for (var record : records.subList(from, to)) {
            var job = record.jobId == null || record.jobId.isBlank() ? "待业" : record.jobId;
            var activity = record.activity == null || record.activity.isBlank() ? "等待状态未知" : record.activity;
            var entity = player.serverLevel().getEntity(record.entityId);
            String position = entity == null ? "区块未加载" : entity.blockPosition().toShortString();
            TownManager.msg(player, "§f" + record.name + " §7职业=" + job + " §7位置=" + position);
            String arrears = record.wageArrears > 0 ? " §8欠薪 " + record.wageArrears : "";
            TownManager.msg(player, "§8状态=" + activity + " §8工资存款=" + record.savings
                    + " 元" + arrears + " §8饥饿=" + record.hunger + " §8满意度 " + record.satisfaction
                    + " §8最近消费="
                    + (activity.contains("买") || activity.contains("吃") ? activity : "暂无记录"));
            int friends = com.civitas.town.CitizenRelations.friendCount(town, record.entityId);
            String topFriend = com.civitas.town.CitizenRelations.topFriendName(town, record.entityId);
            TownManager.msg(player, "§8朋友 " + friends
                    + (topFriend.isEmpty() ? "" : " §8挚友 " + topFriend));
            String police = com.civitas.town.PoliceDuty.overviewLine(player.serverLevel(), town, record);
            if (!police.isEmpty()) {
                TownManager.msg(player, police);
            }
        }
        return 1;
    }

    private static com.mojang.brigadier.builder.LiteralArgumentBuilder<CommandSourceStack> orderBranch() {
        return Commands.literal("order")
                .executes(ctx -> listOrders(ctx.getSource().getPlayerOrException()))
                .then(Commands.literal("cancel")
                        .then(Commands.argument("orderId", StringArgumentType.string())
                                .executes(ctx -> {
                                    ServerPlayer player = ctx.getSource().getPlayerOrException();
                                    Town town = ownedTown(player);
                                    if (town == null) {
                                        TownManager.msg(player, "§c你还没有城镇，无法取消配送订单。");
                                        return 0;
                                    }
                                    String orderId = StringArgumentType.getString(ctx, "orderId");
                                    return com.civitas.town.MarketDelivery.cancel(player, town, orderId) ? 1 : 0;
                                })));
    }

    private static int listOrders(ServerPlayer player) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        Town town = ownedTown(player);
        if (town == null) {
            TownManager.msg(player, "§c你还没有城镇，无法查看配送订单。");
            return 0;
        }
        return com.civitas.town.MarketDelivery.list(player, town) ? 1 : 0;
    }

    private static int social(ServerPlayer player) {
        TownSavedData data = TownSavedData.get(player.server);
        Town town = data.findTownOfPlayer(player.getUUID());
        if (town == null) {
            Town nearby = data.findNear(player.serverLevel().dimension(), player.getX(), player.getZ(), 96.0D);
            if (nearby != null) {
                TownManager.msg(player, "§c你不是该城镇成员，无法查看社会状况。");
            } else {
                TownManager.msg(player, "§c你还没有城镇，无法查看社会状况。");
            }
            return 0;
        }
        if (!town.isMember(player.getUUID())) {
            TownManager.msg(player, "§c你不是该城镇成员，无法查看社会状况。");
            return 0;
        }
        com.civitas.town.CitizenHappiness.refreshTown(player.serverLevel(), town);
        var snap = com.civitas.town.CitizenHappiness.snapshot(town);
        boolean safety = com.civitas.town.CitizenHappiness.policeSafetyActive(player.serverLevel(), town);
        int officers = 0;
        for (var record : town.aliveCitizens()) {
            if (com.civitas.town.PoliceDuty.onDuty(record)) {
                officers++;
            }
        }
        TownManager.msg(player, "§6=== " + town.name + " 社会状况 ===");
        TownManager.msg(player, "§7城镇平均满意度：§f" + snap.average
                + " §7市民人数：§f" + snap.citizens
                + " §7幸福档位：§f" + snap.band);
        TownManager.msg(player, "§7住房：有房 " + snap.housed + " / 无房 " + snap.homeless);
        TownManager.msg(player, "§7食物：温饱 " + snap.wellFed + " / 饥饿 " + snap.hungry);
        TownManager.msg(player, "§7就业：在职 " + snap.employed + " / 待业 " + snap.unemployed
                + " / 欠薪 " + snap.arrears);
        TownManager.msg(player, "§7治安：" + (safety ? "运营中（在岗警察 " + officers + "）" : "未形成执勤"));
        TownManager.msg(player, "§7关系：朋友对 " + com.civitas.town.CitizenRelations.friendPairCount(town)
                + " / 对立对 " + com.civitas.town.CitizenRelations.rivalPairCount(town));
        var gathering = com.civitas.town.CitizenGathering.socialLines(player.serverLevel(), town);
        if (gathering.isEmpty()) {
            TownManager.msg(player, "§7公共场所：无");
        } else {
            TownManager.msg(player, "§7公共场所：");
            for (String line : gathering) {
                TownManager.msg(player, "§8- " + line);
            }
        }
        int spare = Math.max(0, town.housingCapacity() - town.citizenCount());
        boolean eligible = com.civitas.town.CitizenMigration.immigrationEligible(player.serverLevel(), town);
        TownManager.msg(player, "§7空余住房：" + spare
                + " §7移民：" + (town.immigrationEnabled ? "开" : "关")
                + " §7今日可迁入：" + (eligible ? "是" : "否")
                + " §7上次移民日：" + town.lastImmigrationDay);
        var grace = com.civitas.town.CitizenMigration.graceLines(town, player.serverLevel().getDayTime());
        if (grace.isEmpty()) {
            TownManager.msg(player, "§7低满意度观察：无");
        } else {
            TownManager.msg(player, "§7低满意度观察：");
            for (String line : grace) {
                TownManager.msg(player, "§8- " + line);
            }
        }
        TownManager.msg(player, "§7最近事件：");
        var latest = com.civitas.town.TownChronicle.latest(town, 3);
        if (latest.isEmpty()) {
            TownManager.msg(player, "§8- 暂无记录");
        } else {
            for (var entry : latest) {
                TownManager.msg(player, "§8- " + entry.line());
            }
        }
        return 1;
    }

    private static int chronicle(ServerPlayer player, int page) {
        TownSavedData data = TownSavedData.get(player.server);
        Town town = data.findTownOfPlayer(player.getUUID());
        if (town == null) {
            Town nearby = data.findNear(player.serverLevel().dimension(), player.getX(), player.getZ(), 96.0D);
            if (nearby != null) {
                TownManager.msg(player, "§c你不是该城镇成员，无法查看城镇日志。");
            } else {
                TownManager.msg(player, "§c你还没有城镇，无法查看城镇日志。");
            }
            return 0;
        }
        if (!town.isMember(player.getUUID())) {
            TownManager.msg(player, "§c你不是该城镇成员，无法查看城镇日志。");
            return 0;
        }
        int pages = com.civitas.town.TownChronicle.pageCount(town);
        int safe = Math.max(1, Math.min(page, pages));
        TownManager.msg(player, "§6=== " + town.name + " 城镇日志 第 " + safe + "/" + pages + " 页 ===");
        var entries = com.civitas.town.TownChronicle.page(town, safe);
        if (entries.isEmpty()) {
            TownManager.msg(player, "§e暂无城镇事件。");
            return 1;
        }
        for (var entry : entries) {
            TownManager.msg(player, "§7" + entry.line());
        }
        return 1;
    }

    private static int decreeList(ServerPlayer player) {
        TownSavedData data = TownSavedData.get(player.server);
        Town town = data.findTownOfPlayer(player.getUUID());
        if (town == null) {
            Town nearby = data.findNear(player.serverLevel().dimension(), player.getX(), player.getZ(), 96.0D);
            if (nearby != null) {
                TownManager.msg(player, "§c你不是该城镇成员，无法查看法令。");
            } else {
                TownManager.msg(player, "§c你还没有城镇，无法查看法令。");
            }
            return 0;
        }
        if (!com.civitas.town.TownDecrees.canView(town, player.getUUID())) {
            TownManager.msg(player, "§c你不是该城镇成员，无法查看法令。");
            return 0;
        }
        TownManager.msg(player, "§6=== " + town.name + " 法令 ===");
        for (String line : com.civitas.town.TownDecrees.listLines(town)) {
            TownManager.msg(player, "§7" + line);
        }
        TownManager.msg(player, "§8镇长可用 /civitas decree <名称> <值> 修改。成员只能查看。");
        return 1;
    }

    private static int decreeSet(ServerPlayer player, String name, String value) {
        TownSavedData data = TownSavedData.get(player.server);
        Town town = data.findTownOfPlayer(player.getUUID());
        if (town == null) {
            TownManager.msg(player, "§c你还没有城镇，无法修改法令。");
            return 0;
        }
        var outcome = com.civitas.town.TownDecrees.apply(town, player.getUUID(), name, value,
                player.serverLevel().getGameTime());
        if (!outcome.ok) {
            TownManager.msg(player, "§c" + outcome.message);
            return 0;
        }
        if (outcome.changed) {
            com.civitas.town.TownChronicle.record(player.serverLevel(), town, "decree",
                    outcome.chronicleKey, outcome.chronicleText);
            TownManager.markDirty(player.serverLevel());
        }
        TownManager.msg(player, "§a" + outcome.message);
        return 1;
    }

    private static int roleList(ServerPlayer player) {
        TownSavedData data = TownSavedData.get(player.server);
        Town town = data.findTownOfPlayer(player.getUUID());
        com.civitas.town.TownRoles.Kind kind = town == null
                ? com.civitas.town.TownRoles.Kind.VISITOR
                : com.civitas.town.TownRoles.of(town, player.getUUID());
        if (town == null) {
            Town nearby = data.findNear(player.serverLevel().dimension(), player.getX(), player.getZ(), 96.0D);
            if (nearby != null) {
                town = nearby;
                kind = com.civitas.town.TownRoles.Kind.VISITOR;
            } else {
                TownManager.msg(player, "§c附近没有城镇，无法查看身份。");
                return 0;
            }
        }
        TownManager.msg(player, "§6=== " + town.name + " 身份 ===");
        TownManager.msg(player, "§7你的身份：§f" + com.civitas.town.TownRoles.display(kind));
        Member mayor = town.founder == null ? null : town.members.get(town.founder);
        TownManager.msg(player, "§7镇长：§f" + (mayor == null ? String.valueOf(town.founder) : mayor.name));
        var officers = com.civitas.town.TownRoles.officers(town);
        if (officers.isEmpty()) {
            TownManager.msg(player, "§7官员：无");
        } else {
            TownManager.msg(player, "§7官员：");
            for (Member officer : officers) {
                TownManager.msg(player, "§8- " + officer.name);
            }
        }
        return 1;
    }

    private static int roleOfficer(ServerPlayer player, String target, boolean add) {
        TownSavedData data = TownSavedData.get(player.server);
        Town town = data.findTownOfPlayer(player.getUUID());
        if (town == null) {
            TownManager.msg(player, "§c你还没有城镇，无法任免官员。");
            return 0;
        }
        long tick = player.serverLevel().getGameTime();
        var outcome = add
                ? com.civitas.town.TownRoles.appointOfficer(town, player.getUUID(), target, tick)
                : com.civitas.town.TownRoles.removeOfficer(town, player.getUUID(), target, tick);
        if (!outcome.ok) {
            TownManager.msg(player, "§c" + outcome.message);
            return 0;
        }
        if (outcome.changed) {
            com.civitas.town.TownChronicle.record(player.serverLevel(), town, "role",
                    outcome.chronicleKey, outcome.chronicleText);
            TownManager.markDirty(player.serverLevel());
        }
        TownManager.msg(player, "§a" + outcome.message);
        return 1;
    }

    private static int socialImmigration(ServerPlayer player, String toggle) {
        TownSavedData data = TownSavedData.get(player.server);
        Town town = data.findTownOfPlayer(player.getUUID());
        if (town == null) {
            TownManager.msg(player, "§c你还没有城镇，无法调整移民。");
            return 0;
        }
        if (!com.civitas.town.TownRoles.isManager(town, player.getUUID())) {
            TownManager.msg(player, "§c只有镇长或官员可以调整移民。");
            return 0;
        }
        boolean enable;
        if ("on".equalsIgnoreCase(toggle) || "开".equals(toggle)) {
            enable = true;
        } else if ("off".equalsIgnoreCase(toggle) || "关".equals(toggle)) {
            enable = false;
        } else {
            TownManager.msg(player, "§c用法：/civitas social immigration <on|off>");
            return 0;
        }
        town.immigrationEnabled = enable;
        TownManager.markDirty(player.serverLevel());
        TownManager.msg(player, "§a移民已" + (enable ? "开启" : "关闭") + "。");
        return 1;
    }

    private static Town ownedTown(ServerPlayer player) {
        TownSavedData data = TownSavedData.get(player.server);
        Town town = data.findTownOfPlayer(player.getUUID());
        if (town != null) {
            return town;
        }
        return data.findNear(player.serverLevel().dimension(), player.getX(), player.getZ(), 96.0D);
    }

    private static com.mojang.brigadier.builder.LiteralArgumentBuilder<CommandSourceStack> vaultBranch() {
        return Commands.literal("vault")
                .executes(ctx -> vaultStatus(ctx.getSource().getPlayerOrException()))
                .then(Commands.literal("status")
                        .executes(ctx -> vaultStatus(ctx.getSource().getPlayerOrException())))
                .then(Commands.literal("deposit")
                        .then(Commands.argument("yuan", IntegerArgumentType.integer(
                                1, com.civitas.town.VaultManager.MAX_AMOUNT))
                                .executes(ctx -> vaultDeposit(ctx.getSource().getPlayerOrException(),
                                        IntegerArgumentType.getInteger(ctx, "yuan"), null))
                                .then(Commands.argument("requestId", StringArgumentType.word())
                                        .executes(ctx -> vaultDeposit(ctx.getSource().getPlayerOrException(),
                                                IntegerArgumentType.getInteger(ctx, "yuan"),
                                                StringArgumentType.getString(ctx, "requestId"))))))
                .then(Commands.literal("withdraw")
                        .then(Commands.argument("yuan", IntegerArgumentType.integer(
                                1, com.civitas.town.VaultManager.MAX_AMOUNT))
                                .executes(ctx -> vaultWithdraw(ctx.getSource().getPlayerOrException(),
                                        IntegerArgumentType.getInteger(ctx, "yuan"), null))
                                .then(Commands.argument("requestId", StringArgumentType.word())
                                        .executes(ctx -> vaultWithdraw(ctx.getSource().getPlayerOrException(),
                                                IntegerArgumentType.getInteger(ctx, "yuan"),
                                                StringArgumentType.getString(ctx, "requestId"))))));
    }

    private static int vaultStatus(ServerPlayer player) {
        Town town = ownedTown(player);
        if (town == null) {
            TownManager.msg(player, "§e你还没有城镇。");
            return 0;
        }
        var result = com.civitas.town.VaultManager.status(player, town);
        TownManager.msg(player, result.message());
        return result.ok() ? 1 : 0;
    }

    private static int vaultDeposit(ServerPlayer player, int yuan, String requestId) {
        Town town = ownedTown(player);
        if (town == null) {
            TownManager.msg(player, "§e你还没有城镇。");
            return 0;
        }
        var result = com.civitas.town.VaultManager.deposit(player, town, yuan,
                requestId == null ? newVaultRequestId(player) : requestId);
        TownManager.msg(player, result.message());
        return result.ok() ? 1 : 0;
    }

    private static int vaultWithdraw(ServerPlayer player, int yuan, String requestId) {
        Town town = ownedTown(player);
        if (town == null) {
            TownManager.msg(player, "§e你还没有城镇。");
            return 0;
        }
        var result = com.civitas.town.VaultManager.withdraw(player, town, yuan,
                requestId == null ? newVaultRequestId(player) : requestId);
        TownManager.msg(player, result.message());
        return result.ok() ? 1 : 0;
    }

    private static final java.util.concurrent.atomic.AtomicLong VAULT_REQUEST_SEQ =
            new java.util.concurrent.atomic.AtomicLong();

    private static String newVaultRequestId(ServerPlayer player) {
        return "vault-" + player.getUUID() + "-" + player.serverLevel().getGameTime()
                + "-" + VAULT_REQUEST_SEQ.incrementAndGet();
    }

    private static Town findNear(ServerPlayer player) {
        return TownSavedData.get(player.server).findNear(player.serverLevel().dimension(),
                player.getX(), player.getZ(), 96.0D);
    }

    private static void onSiteHint(PlayerInteractEvent.RightClickBlock event) {
        if (event.getLevel().isClientSide() || event.getHand() != net.minecraft.world.InteractionHand.MAIN_HAND) {
            return;
        }
        if (!(event.getEntity() instanceof ServerPlayer player)) {
            return;
        }
        BlockPos pos = event.getPos();
        var state = event.getLevel().getBlockState(pos);
        if (!(state.getBlock() instanceof SiteFenceBlock) && !state.is(Blocks.CHEST)) {
            return;
        }
        TownManager.hintSiteAt(player, pos);
    }
}
