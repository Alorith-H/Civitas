package com.civitas;

import com.civitas.client.TownScreen;
import net.minecraft.client.gui.components.Button;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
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

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import com.civitas.ai.core.ControlMode;
import com.civitas.ai.mc.CivitasAiRuntime;
import com.civitas.ai.mc.CivitasAiSavedData;
import com.civitas.data.CivitasData;
import com.civitas.town.*;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;

@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class PlayerWorkSmoke {
    private final String run = System.getProperty("civitas.smoke");
    private final String resume = System.getProperty("civitas.resume");
    private final String world = "PlayerWorkAi-" + (resume == null ? run : resume);
    private boolean started;
    private volatile boolean finished;
    private int shutdownDelay;
    private int ticks;
    private final boolean extraction = "player-extraction".equals(System.getProperty("civitas.smokeScenario"));
    private volatile boolean requestHelp;
    private volatile boolean received;
    private volatile Throwable guiFailure;
    private long beforeHelp;
    private boolean sent;
    private boolean resigned;
    private boolean delivered;
    private volatile boolean readyToHaul;
    private Town town;
    private Member member;
    private BuildingInstance farm;
    private final StringBuilder trace = new StringBuilder();

    public PlayerWorkSmoke() {
        if (run == null || !extraction && !"player-work".equals(System.getProperty("civitas.smokeScenario"))) return;
        NeoForge.EVENT_BUS.addListener(this::client);
        NeoForge.EVENT_BUS.addListener(this::server);
    }

    private void client(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        mc.options.pauseOnLostFocus = false;
        if (finished) {
            // Allow pending chunk loads after the last teleport to settle before disconnect.
            if (++shutdownDelay >= 80) mc.stop();
            return;
        }
        if (requestHelp && mc.screen instanceof TownScreen screen) {
            try {
                var field = TownScreen.class.getDeclaredField("snapshot");
                field.setAccessible(true);
                var snap = (CompoundTag) field.get(screen);
                if (sent) {
                    long earned = snap.getLong("playerContribution") - beforeHelp;
                    String job = snap.getString("playerJobId");
                    if (!resigned && earned == 1 && job.equals("civitas:hauler")) {
                        button(screen, "辞去本职").onPress();
                        resigned = true;
                    } else if (readyToHaul && job.isBlank() && !delivered) {
                        check(button(screen, "辞去本职") == null && earned == 1, "resignation");
                        button(screen, "工作").onPress();
                        if (button(screen, "帮运一次") == null) button(screen, "下一页").onPress();
                        button(screen, "帮运一次").onPress();
                        delivered = true;
                    } else if (delivered && earned == 2 && job.isBlank()) {
                        received = true;
                    }
                } else if (snap.contains("openTab") && snap.getLong("playerContribution") == beforeHelp) {
                    button(screen, "工作").onPress();
                    button(screen, "下一页").onPress();
                    button(screen, "上一页").onPress();
                    if (button(screen, "帮农一次") == null) button(screen, "下一页").onPress();
                    button(screen, "帮农一次").onPress();
                    sent = true;
                }
            } catch (Throwable error) {
                guiFailure = error;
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

    private Button button(TownScreen screen, String text) {
        return screen.children().stream().filter(Button.class::isInstance).map(Button.class::cast)
                .filter(b -> b.active && text.equals(b.getMessage().getString())).findFirst().orElse(null);
    }

    private void server(ServerTickEvent.Post event) {
        var server = event.getServer();
        if (finished || !world.equals(server.getWorldData().getLevelName())
                || server.getPlayerList().getPlayers().isEmpty() || ++ticks < 24) return;
        var player = server.getPlayerList().getPlayers().getFirst();
        var level = server.overworld();
        try {
            check(!player.hasPermissions(2), "not a regular player");
            var data = TownSavedData.get(server);
            town = data.findTownOfPlayer(player.getUUID());
            if (resume == null && ticks == 24) {
                level.getGameRules().getRule(GameRules.RULE_RANDOMTICKING).set(0, server);
                town = new Town(UUID.randomUUID(), "Work", UUID.randomUUID(), level.dimension(), player.blockPosition());
                town.immigrationEnabled = false;
                town.members.put(player.getUUID(), new Member(player.getUUID(), "Dev", Member.Role.CITIZEN));
                CivitasAiRuntime.registerNewTown(level, town.id, level.dimension().location().toString(), "Dev");
                data.add(town);
                if (extraction) {
                    place(level, "mine", 5);
                    place(level, "lumber_camp", -28);
                } else farm = place(level, "farm", 5);
                return;
            }
            check(town != null && CivitasAiSavedData.getIfPresent(server).townMode(town.id) == ControlMode.NEW
                    && CivitasAiRuntime.get(level).drivesThisLevel(), "NEW town missing");
            member = town.members.get(player.getUUID());
            if (extraction) {
                extract(player, level);
                return;
            }
            farm = town.buildings.values().stream().filter(b -> b.typeId.getPath().equals("farm")).findFirst().orElseThrow();
            if (resume == null && !requestHelp) {
                harvest(player);
                sow(player);
                haul(player);
                prepareHelp(player);
                return;
            }
            if (guiFailure != null) throw guiFailure;
            check(ticks < 600, "player work timeout");
            if (resume == null && !received) {
                if (member.jobId.isBlank() && !readyToHaul) {
                    check(member.contribution == beforeHelp + 1 && town.workers("civitas:hauler") == 0,
                            "vacancy or contribution");
                    player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.WHEAT));
                    readyToHaul = true;
                }
                return;
            }
            int carrots = TownStorage.countWarehouse(level, town, "minecraft:carrot");
            check((resume == null ? member.jobId.isBlank() : member.jobId.equals("civitas:smelter"))
                    && town.workers("civitas:farmer") == 0 && town.workers("civitas:hauler") == 0
                    && member.contribution == 24 + carrots * 2 && town.totalContribution == member.contribution
                    && TownStorage.count(barrels(level), "minecraft:wheat") == 0
                    && TownStorage.countWarehouse(level, town, "minecraft:wheat") == 22, "temporary job settlement");
            if (resume == null) trace.append("resigned, helped haul, warehouse wheat=22").append('\n');
            if (!smelt(player, level)) return;
            TownSavedData.saveNow(server);
            finish("PASS PLAYER-WORK " + (resume == null ? "STOP restart fixture ready " + run : "RESTART " + resume)
                    + " tick=" + ticks + " contribution=" + member.contribution + "\n" + trace);
        } catch (Throwable t) {
            Civitas.LOGGER.error("Player work smoke failed", t);
            finish("FAIL PLAYER-WORK " + t + "\n" + trace);
        }
    }

    private BuildingInstance place(ServerLevel level, String kind, int dx) {
        var type = CivitasData.resolveBuilding(town, kind);
        var b = new BuildingInstance(UUID.randomUUID(), type.id(), town.center.getX() + dx,
                town.center.getY(), town.center.getZ(), 0, BuildingStatus.COMPLETE);
        b.totalSteps = type.buildSteps(1).size();
        TownStructures.placeInstant(level, b);
        b.status = BuildingStatus.COMPLETE;
        town.buildings.put(b.id, b);
        return b;
    }

    private void command(ServerPlayer player, String text) {
        player.server.getCommands().performPrefixedCommand(player.createCommandSourceStack(), "civitas " + text);
        trace.append(text).append(" job=").append(member.jobId).append(" contribution=").append(member.contribution).append('\n');
    }

    private List<Container> barrels(ServerLevel level) {
        return farm.type().buildSteps(1).stream().filter(step -> step.state().is(Blocks.BARREL))
                .map(step -> (Container) level.getBlockEntity(TownStructures.worldPos(farm, step.x(), step.y(), step.z())))
                .distinct().toList();
    }

    private BlockPos plot(CropBlock crop) {
        var step = farm.type().buildSteps(1).stream().filter(s -> s.state().is(crop)).findFirst().orElseThrow();
        return TownStructures.worldPos(farm, step.x(), step.y(), step.z());
    }

    private void aim(ServerPlayer player, BlockPos pos) {
        player.teleportTo(pos.getX() + 0.5, pos.getY() - 1, pos.getZ() - 2.5);
        player.setYRot(0);
        player.setXRot(0);
    }

    private int dropped(ServerLevel level, BlockPos pos, net.minecraft.world.item.Item item) {
        return level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class,
                new net.minecraft.world.phys.AABB(pos).inflate(2)).stream()
                .filter(e -> e.getItem().is(item)).mapToInt(e -> e.getItem().getCount()).sum();
    }

    private void extract(ServerPlayer player, ServerLevel level) {
        var mine = town.mine();
        var ore = mine.corePos().offset(-10, 1, 0);
        check(!mine.contains(ore), "mine fixture overlaps building");
        var log = town.center.offset(0, 1, -6);
        var hand = InteractionHand.MAIN_HAND;
        if (resume == null) {
            command(player, "job miner");
            check("civitas:miner".equals(member.jobId), "miner");
            level.setBlockAndUpdate(ore, Blocks.IRON_ORE.defaultBlockState());
            aim(player, ore);
            player.setItemInHand(hand, new ItemStack(Items.WOODEN_PICKAXE));
            command(player, "work");
            check(level.getBlockState(ore).is(Blocks.IRON_ORE) && member.contribution == 0, "tool tier");
            var pick = new ItemStack(Items.IRON_PICKAXE);
            player.setItemInHand(hand, pick);
            level.setBlockAndUpdate(ore.north(), Blocks.DIRT.defaultBlockState());
            command(player, "work");
            check(pick.getDamageValue() == 0 && level.getBlockState(ore).is(Blocks.IRON_ORE), "occlusion");
            level.removeBlock(ore.north(), false);
            command(player, "work");
            check(level.isEmptyBlock(ore) && pick.getDamageValue() == 1 && dropped(level, ore, Items.RAW_IRON) == 1
                    && member.contribution == 1, "real ore");
            player.getInventory().setItem(8, pick);
            command(player, "job lumberjack");
            var axe = new ItemStack(Items.IRON_AXE);
            player.setItemInHand(hand, axe);
            var protectedPos = new BlockPos(mine.originX + 2, mine.originY + 1, mine.originZ);
            check(mine.contains(protectedPos), "protected fixture outside mine");
            level.setBlockAndUpdate(protectedPos, Blocks.OAK_LOG.defaultBlockState());
            aim(player, protectedPos);
            command(player, "work");
            check(axe.getDamageValue() == 0 && level.getBlockState(protectedPos).is(Blocks.OAK_LOG), "building");
            aim(player, log);
            level.setBlockAndUpdate(log, Blocks.BIRCH_LOG.defaultBlockState());
            command(player, "work");
            check(level.getBlockState(log).is(Blocks.BIRCH_LOG) && axe.getDamageValue() == 0, "wrong log");
            level.setBlockAndUpdate(log, Blocks.OAK_LOG.defaultBlockState());
            command(player, "work");
            command(player, "work");
            check(dropped(level, log, Items.OAK_LOG) == 1, "log drop");
        }
        check(member.jobId.equals("civitas:lumberjack") && member.contribution == 2 && town.totalContribution == 2
                && level.isEmptyBlock(ore) && level.isEmptyBlock(log) && player.getMainHandItem().getDamageValue() == 1
                && player.getInventory().getItem(8).getDamageValue() == 1, "extraction state");
        TownSavedData.saveNow(player.server);
        finish("PASS EXTRACTION " + (resume == null ? "STOP restart fixture ready " + run : "RESTART " + resume)
                + " contribution=2 durability=1/1\n" + trace);
    }

    private boolean smelt(ServerPlayer player, ServerLevel level) {
        var warehouse = town.warehouse();
        var storage = TownStorage.warehouseContainers(level, town);
        var pos = new BlockPos(warehouse.originX + 4, warehouse.originY + 2, warehouse.originZ + 4);
        long before = member.contribution;
        if (resume == null) {
            command(player, "job smelter");
            check(member.jobId.equals("civitas:smelter"), "smelter");
            player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
            check(TownStorage.insertUnreserved(storage, new ItemStack(Items.RAW_IRON, 2)) == 0, "ore fixture");
            command(player, "work");
            check(TownStorage.count(storage, "minecraft:raw_iron") == 2, "remote smelt");
            check(!(level.getBlockEntity(pos) instanceof Container), "furnace fixture collision");
            level.setBlockAndUpdate(pos, Blocks.FURNACE.defaultBlockState());
            player.teleportTo(pos.getX() + 1.5, pos.getY(), pos.getZ() + 0.5);
            command(player, "work");
            check(TownStorage.count(storage, "minecraft:raw_iron") == 2, "no coal");
            var cold = (Container) level.getBlockEntity(pos);
            cold.setItem(0, TownStorage.extract(storage, "minecraft:raw_iron", 2));
            var reserved = new ItemStack(Items.COAL);
            reserved.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,
                    net.minecraft.network.chat.Component.literal("reserved"));
            TownStorage.insertUnreserved(storage, reserved);
            command(player, "work");
            check(cold.getItem(1).isEmpty() && cold.getItem(0).is(Items.RAW_IRON), "reserved coal");
            TownStorage.insertUnreserved(storage, new ItemStack(Items.CHARCOAL, 2));
            command(player, "work");
            command(player, "work");
            var furnace = (Container) level.getBlockEntity(pos);
            var live = TownStorage.warehouseContainers(level, town);
            check(!live.contains(furnace) && TownStorage.extract(live, "minecraft:raw_iron", 1).isEmpty()
                    && TownStorage.count(live, "minecraft:charcoal") == 1
                    && furnace.getItem(0).getCount() == 2, "warehouse accessed in-process stock");
            check(furnace.getItem(0).is(Items.RAW_IRON) && furnace.getItem(1).is(Items.CHARCOAL)
                    && TownStorage.count(storage, "minecraft:charcoal") == 1 && before == member.contribution, "load");
            return true;
        }
        var furnace = (Container) level.getBlockEntity(pos);
        if (furnace.getItem(2).getCount() < 2) return false;
        check(!storage.contains(furnace) && TownStorage.extract(storage, "minecraft:iron_ingot", 1).isEmpty(),
                "unclaimed output leaked to warehouse");
        check(furnace.getItem(2).is(Items.IRON_INGOT) && furnace.getItem(0).isEmpty(), "vanilla output");
        var fillers = new java.util.ArrayList<Runnable>();
        Runnable partial = null;
        for (var box : storage) {
            if (box == furnace) continue;
            for (int i = 0; i < box.getContainerSize(); i++) {
                if (!box.getItem(i).isEmpty()) continue;
                int slot = i;
                if (partial == null) partial = () -> box.setItem(slot, new ItemStack(Items.IRON_INGOT, 63));
                box.setItem(i, new ItemStack(Items.DIRT, 64));
                fillers.add(() -> box.setItem(slot, ItemStack.EMPTY));
            }
        }
        command(player, "work");
        check(!fillers.isEmpty() && furnace.getItem(2).is(Items.IRON_INGOT)
                && member.contribution == before, "full storage retained output");
        partial.run();
        command(player, "work");
        check(furnace.getItem(2).getCount() == 1 && member.contribution == before + 1
                && TownStorage.countWarehouse(level, town, "minecraft:iron_ingot") == 64, "partial smelt");
        fillers.removeFirst();
        fillers.forEach(Runnable::run);
        command(player, "work");
        command(player, "work");
        check(furnace.getItem(2).isEmpty() && TownStorage.count(storage, "minecraft:iron_ingot") == 65
                && TownStorage.count(storage, "minecraft:charcoal") == 1 && before + 2 == member.contribution
                && member.contribution == town.totalContribution, "smelt delivery");
        return true;
    }

    private void prepareHelp(ServerPlayer player) {
        var level = player.serverLevel();
        var pos = plot((CropBlock) Blocks.WHEAT);
        level.setBlockAndUpdate(pos, ((CropBlock) Blocks.WHEAT).getStateForAge(7));
        player.teleportTo(pos.getX() + 0.5, pos.getY() + 0.1, pos.getZ() + 0.5);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.IRON_HOE));
        beforeHelp = member.contribution;
        CompoundTag packet = new CompoundTag();
        packet.putString("action", "help_job");
        packet.putString("target", "civitas:farmer");
        packet.putString("townId", UUID.randomUUID().toString());
        TownManager.handleAction(player, packet);
        packet.putString("townId", town.id.toString());
        var leave = new CompoundTag();
        leave.putString("action", "leave_job");
        leave.putString("townId", town.id.toString());
        leave.putString("target", "civitas:farmer");
        TownManager.handleAction(player, leave);
        leave.putString("target", "civitas:hauler");
        leave.putString("townId", UUID.randomUUID().toString());
        TownManager.handleAction(player, leave);
        check(member.jobId.equals("civitas:hauler"), "stale resignation");
        var temporary = new java.util.ArrayList<UUID>();
        while (town.workers("civitas:farmer") < town.jobSlots("civitas:farmer")) {
            var id = UUID.randomUUID();
            Member farmer = new Member(id, "Busy", Member.Role.CITIZEN);
            farmer.jobId = "civitas:farmer";
            temporary.add(id);
            town.members.put(id, farmer);
        }
        TownManager.handleAction(player, packet);
        temporary.forEach(town.members::remove);
        check(member.contribution == beforeHelp && player.getMainHandItem().getDamageValue() == 0
                && TownStorage.count(barrels(level), "minecraft:wheat") == 0, "wrong town/full job");
        TownManager.openNearest(player, 0);
        requestHelp = true;
    }

    private void haul(ServerPlayer player) {
        var level = player.serverLevel();
        var source = barrels(level).getFirst();
        var hand = InteractionHand.MAIN_HAND;
        place(level, "warehouse", -28);
        command(player, "job hauler");
        check("civitas:hauler".equals(member.jobId), "hauler");
        var storage = TownStorage.warehouseContainers(level, town);
        check(!storage.isEmpty() && storage.stream().allMatch(Container::isEmpty), "warehouse fixture");
        int last = source.getContainerSize() - 1;
        var reserved = new ItemStack(Items.CARROT, 8);
        reserved.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,
                net.minecraft.network.chat.Component.literal("reserved"));
        source.setItem(last, reserved);
        long before = member.contribution;
        int carrots = TownStorage.count(barrels(level), "minecraft:carrot");
        player.setItemInHand(hand, new ItemStack(Items.CARROT, 1));
        var core = farm.corePos();
        player.teleportTo(core.getX(), core.getY() + 1, core.getZ());
        for (var box : storage) {
            for (int i = 0; i < box.getContainerSize(); i++) box.setItem(i, new ItemStack(Items.STONE, 64));
        }
        command(player, "work");
        check(member.contribution == before && TownStorage.count(barrels(level), "minecraft:carrot") == carrots,
                "full warehouse");
        storage.getFirst().setItem(0, new ItemStack(Items.CARROT, 63));
        command(player, "work");
        check(member.contribution == before + 1 && TownStorage.countWarehouse(level, town, "minecraft:carrot") == 64
                && TownStorage.count(barrels(level), "minecraft:carrot") == carrots - 1, "partial transfer");
        storage.forEach(Container::clearContent);
        storage.getFirst().setItem(0, new ItemStack(Items.CARROT, 1));
        command(player, "work");
        command(player, "work");
        check(member.contribution == before + carrots && source.getItem(last).getCount() == 8
                && TownStorage.countWarehouse(level, town, "minecraft:carrot") == carrots, "reserved stack");
        check(TownStorage.count(barrels(level), "minecraft:wheat") == 1, "filter");
        source.setItem(last - 1, new ItemStack(Items.WHEAT, 20));
        player.setItemInHand(hand, new ItemStack(Items.WHEAT));
        for (int i = 0; i < 3; i++) {
            long start = member.contribution;
            command(player, "work");
            check(member.contribution - start <= 16, "batch limit");
        }
        source.setChanged();
        check(carrots > 0 && TownStorage.countWarehouse(level, town, "minecraft:wheat") == 21
                && TownStorage.count(barrels(level), "minecraft:wheat") == 0
                && TownStorage.count(barrels(level), "minecraft:carrot") == 0, "warehouse stock");
        check(TownStorage.isReserved(source.getItem(source.getContainerSize() - 1))
                && source.getItem(source.getContainerSize() - 1).getCount() == 8, "named goods");
        check(member.contribution == 22 + carrots * 2 && town.totalContribution == member.contribution
                && player.getMainHandItem().is(Items.WHEAT) && player.getMainHandItem().getCount() == 1, "haul accounting");
        command(player, "work");
        check(member.contribution == 22 + carrots * 2, "empty haul");
        trace.append("warehouse wheat=21 carrots=").append(carrots).append('\n');
    }

    private void sow(ServerPlayer player) {
        var level = player.serverLevel();
        var carrots = (CropBlock) Blocks.CARROTS;
        var wheat = (CropBlock) Blocks.WHEAT;
        var row = plot(carrots);
        var grain = plot(wheat);
        var hoe = player.getMainHandItem();
        for (var crop : List.of(wheat, carrots)) {
            var pos = plot(crop);
            level.setBlockAndUpdate(pos.below(), Blocks.FARMLAND.defaultBlockState());
            level.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
            player.teleportTo(pos.getX() + 0.5, pos.getY() + 0.1, pos.getZ() + 0.5);
            var seed = new ItemStack(crop == wheat ? Items.WHEAT_SEEDS : Items.CARROT, 2);
            player.setItemInHand(InteractionHand.MAIN_HAND, seed);
            seed.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,
                    net.minecraft.network.chat.Component.literal("reserved"));
            command(player, "work");
            check(seed.getCount() == 2 && level.isEmptyBlock(pos), "reserved seed");
            seed.remove(net.minecraft.core.component.DataComponents.CUSTOM_NAME);
            command(player, "work");
            check(seed.getCount() == 1 && level.getBlockState(pos).equals(crop.getStateForAge(0)), "planting");
            command(player, "work");
            check(seed.getCount() == 1 && member.contribution == 1, "duplicate planting");
            player.getInventory().setItem(crop == wheat ? 7 : 8, seed);
        }
        player.setItemInHand(InteractionHand.MAIN_HAND, hoe);
        command(player, "work");
        check(hoe.getDamageValue() == 1 && member.contribution == 1, "immature harvest");
        for (int i = 0; i < 6 && !carrots.isMaxAge(level.getBlockState(row)); i++) {
            net.minecraft.world.item.BoneMealItem.growCrop(new ItemStack(Items.BONE_MEAL), level, row);
        }
        check(carrots.isMaxAge(level.getBlockState(row)), "vanilla growth");
        command(player, "work");
        int count = TownStorage.count(barrels(level), "minecraft:carrot");
        check(count > 0 && member.contribution == 1 + count && town.totalContribution == member.contribution,
                "net carrot output");
        check(level.getBlockState(row).equals(carrots.getStateForAge(0))
                && level.getBlockState(grain).equals(wheat.getStateForAge(0)), "replanted crops");
        check(player.getInventory().getItem(7).getCount() == 1 && player.getInventory().getItem(8).getCount() == 1
                && player.getMainHandItem().getDamageValue() == 2, "seed/tool persistence");
        trace.append("carrots=").append(count).append('\n');
    }

    private void harvest(ServerPlayer player) {
        var level = player.serverLevel();
        var boxes = barrels(level);
        check(!boxes.isEmpty(), "barrels");
        var crop = (CropBlock) Blocks.WHEAT;
        BlockPos pos = plot(crop);
        var ripe = crop.getStateForAge(7);
        command(player, "job farmer");
        check("civitas:farmer".equals(member.jobId), "farmer");
        level.setBlockAndUpdate(pos.below(), Blocks.FARMLAND.defaultBlockState());
        level.setBlockAndUpdate(pos, ripe);
        player.teleportTo(pos.getX() + 0.5, pos.getY() + 0.1, pos.getZ() + 0.5);
        command(player, "work");
        check(level.getBlockState(pos).equals(ripe) && member.contribution == 0, "missing hoe");
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.IRON_HOE));
        for (var box : boxes) {
            check(box.isEmpty(), "initial barrel");
            for (int i = 0; i < box.getContainerSize(); i++) box.setItem(i, new ItemStack(Items.STONE, 64));
        }
        command(player, "work");
        check(level.getBlockState(pos).equals(ripe) && member.contribution == 0
                && player.getMainHandItem().getDamageValue() == 0, "full barrel changed crop");
        boxes.forEach(Container::clearContent);
        command(player, "work");
        check(level.getBlockState(pos).equals(crop.getStateForAge(0)) || level.getBlockState(pos).isAir(), "plot state");
        check(TownStorage.count(boxes, "minecraft:wheat") == 1, "harvest stock");
        command(player, "work");
        check(member.contribution == 1 && town.totalContribution == 1 && player.getMainHandItem().getDamageValue() == 1
                && TownStorage.count(boxes, "minecraft:wheat") == 1, "duplicate harvest");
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
