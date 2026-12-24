package com.civitas;

import com.civitas.client.TownScreen;
import net.minecraft.client.gui.components.Button;
import net.minecraft.nbt.CompoundTag;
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
import com.civitas.city.ConstructionManager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import com.civitas.town.*;

@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class SiteDepositSmoke {
    private final String run = System.getProperty("civitas.smoke");
    private final String resume = System.getProperty("civitas.resume");
    private final String world = "SiteDepositAi-" + (resume == null ? run : resume);
    private boolean started;
    private volatile boolean refill;
    private boolean refilled;
    private volatile boolean finished;
    private int shutdownDelay;
    private int ticks;
    private volatile Throwable guiFailure;
    private volatile boolean ready;
    private volatile boolean done;
    private int phase;
    private CompoundTag previous;
    private Town town;
    private String item;
    private int billed;
    private UUID selected;

    public SiteDepositSmoke() {
        if (run == null || !"site-deposit".equals(System.getProperty("civitas.smokeScenario"))) return;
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
        if (ready && !done && mc.screen instanceof TownScreen screen) {
            try {
                var field = TownScreen.class.getDeclaredField("snapshot");
                field.setAccessible(true);
                var snap = (CompoundTag) field.get(screen);
                if (snap != previous && (phase == 0 ? snap.contains("openTab") : phase == 2 ? !snap.contains("supplyNotice") : snap.contains("supplyNotice"))) {
                    previous = snap;
                    drive(screen, snap);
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

    private void drive(TownScreen screen, CompoundTag snap) {
        var rows = snap.getList("sites", 10);
        check(rows.size() == 2 && rows.getCompound(1).getString("siteId").equals(selected.toString()), "site order");
        var mats = rows.getCompound(1).getList("materials", 10);
        int lack = mats.stream().map(CompoundTag.class::cast).filter(m -> item.equals(m.getString("item")))
                .findFirst().orElseThrow().getInt("lack");
        switch (phase++) {
            case 0 -> {
                check(lack == 5, "initial shortage " + lack);
                button(screen, "工地").onPress();
                button(screen, "下一页").onPress();
                button(screen, "交主手").onPress();
            }
            case 1 -> {
                check(lack == 2, "hand delivery " + snap.getString("supplyNotice"));
                refill = true;
            }
            case 2 -> {
                button(screen, "同类补齐").onPress();
            }
            case 3 -> {
                check(lack == 0, "batch delivery " + snap.getString("supplyNotice"));
                done = true;
            }
            default -> throw new AssertionError("unexpected supply reply");
        }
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
                place(level, 0);
                place(level, 1);
            }
            check(town != null && CivitasAiSavedData.getIfPresent(server).townMode(town.id) == ControlMode.NEW, "mode");
            var sites = town.buildingList();
            var site = sites.get(1);
            var inv = player.getInventory();
            if (!ready && resume == null) {
                selected = site.id;
                setup(player, site);
                player.inventoryMenu.broadcastChanges();
                TownManager.openNearest(player, 0);
                ready = true;
                return;
            }
            if (refill && !refilled) {
                check(player.getMainHandItem().isEmpty(), "hand not consumed");
                inv.setItem(inv.selected, inv.removeItem(7, 1));
                player.inventoryMenu.broadcastChanges();
                refilled = true;
                TownManager.sendSnapshot(player, town);
            }
            if (guiFailure != null) throw guiFailure;
            check(ticks < 260, "site GUI timeout " + phase);
            if (resume == null && !done) return;
            if (resume != null) {
                var saved = Files.readAllLines(Path.of("supply-" + resume + ".txt"));
                item = saved.get(0);
                billed = Integer.parseInt(saved.get(1));
                check(site.id.toString().equals(saved.get(2)), "site changed");
            }
            check(TownStorage.countSite(level, site, item) == billed && TownStorage.countSite(level, sites.get(0), item) == 0,
                    "deposit totals");
            check(player.getMainHandItem().isEmpty() && inv.getItem(7).getCount() == 4
                    && inv.getItem(8).getCount() == 3 && TownStorage.isReserved(inv.getItem(8)), "player inventory");
            var neighbor = (Container) level.getBlockEntity(new BlockPos(site.siteChestX, site.siteChestY, site.siteChestZ).west());
            check(neighbor.isEmpty(), "private neighbor");
            if (resume == null) Files.writeString(Path.of("supply-" + run + ".txt"), item + "\n" + billed + "\n" + selected);
            TownSavedData.saveNow(server);
            finish("PASS SITE-DEPOSIT " + (resume == null ? "STOP restart fixture ready " + run : "RESTART " + resume)
                    + " item=" + item + " bill=" + billed + " delivered=5 other=0");
        } catch (Throwable error) {
            Civitas.LOGGER.error("Site deposit failed", error);
            finish("FAIL SITE-DEPOSIT phase=" + phase + " " + error);
        }
    }

    private void place(ServerLevel level, int index) {
        var type = CivitasData.resolveBuilding(town, "house");
        var b = new BuildingInstance(UUID.randomUUID(), type.id(), town.center.getX() + 5,
                town.center.getY(), town.center.getZ() + (index == 0 ? -20 : 4), 0, BuildingStatus.CONSTRUCTION);
        b.createdTick = index + 1;
        b.totalSteps = type.buildSteps(1).size();
        ConstructionManager.ensureTasks(b);
        var box = town.center.offset(index == 0 ? -3 : 3, 0, 0);
        level.setBlockAndUpdate(box, Blocks.CHEST.defaultBlockState());
        b.hasSiteChest = true;
        b.siteChestX = box.getX();
        b.siteChestY = box.getY();
        b.siteChestZ = box.getZ();
        town.buildings.put(b.id, b);
    }

    private void setup(ServerPlayer player, BuildingInstance site) {
        var level = player.serverLevel();
        var box = new BlockPos(site.siteChestX, site.siteChestY, site.siteChestZ);
        level.setBlockAndUpdate(box.west(), Blocks.CHEST.defaultBlockState());
        level.setBlockAndUpdate(box.east(), Blocks.CHEST.defaultBlockState());
        TownStorage.markOverflow(level, site, box.east());
        var chest = (Container) level.getBlockEntity(box);
        var extra = (Container) level.getBlockEntity(box.east());
        var entry = ConstructionManager.outstanding(level, site).entrySet().stream()
                .filter(e -> e.getValue() >= 5 && e.getValue() <= 64
                        && BuiltInRegistries.ITEM.get(ResourceLocation.parse(e.getKey())).getDefaultMaxStackSize() == 64)
                .findFirst().orElseThrow();
        item = entry.getKey();
        billed = entry.getValue();
        var sample = new ItemStack(BuiltInRegistries.ITEM.get(ResourceLocation.parse(item)));
        for (int i = 0; i < chest.getContainerSize(); i++) chest.setItem(i, new ItemStack(Items.BARRIER, 64));
        for (int i = 0; i < extra.getContainerSize(); i++) extra.setItem(i, new ItemStack(Items.BARRIER, 64));
        player.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, sample.copyWithCount(3));
        var inv = player.getInventory();
        inv.setItem(7, sample.copyWithCount(6));
        var named = sample.copyWithCount(3);
        named.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME, net.minecraft.network.chat.Component.literal("reserved"));
        inv.setItem(8, named);
        var tag = new CompoundTag();
        tag.putString("action", "site_supply");
        tag.putString("townId", town.id.toString());
        tag.putString("target", site.id.toString());
        tag.putString("arg", item);
        tag.putLong("box", box.asLong());
        tag.putBoolean("batch", true);
        TownManager.handleAction(player, tag);
        check(player.getMainHandItem().getCount() == 3 && inv.getItem(7).getCount() == 6, "full storage");
        extra.clearContent();
        // Preload all but five in overflow, then fill the primary with unrelated stock.
        check(TownStorage.insertUnreserved(List.of(extra), sample.copyWithCount(billed - 5)) == 0, "seed stock");
        tag.putLong("box", box.west().asLong());
        TownManager.handleAction(player, tag);
        tag.putLong("box", box.asLong());
        tag.putString("townId", UUID.randomUUID().toString());
        TownManager.handleAction(player, tag);
        check(player.getMainHandItem().getCount() == 3 && inv.getItem(7).getCount() == 6, "stale request");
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
