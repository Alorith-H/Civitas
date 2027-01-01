package com.civitas;

import com.civitas.ai.core.ControlMode;
import com.civitas.ai.mc.CivitasAiSavedData;
import com.civitas.registry.CivitasRegistry;
import com.civitas.town.TownSavedData;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.*;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.VanillaGameEvent;
import net.neoforged.neoforge.event.level.ExplosionEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.nio.file.Files;
import java.nio.file.Path;

/** The default charter run is unassisted. Requested flower supplies use a separate receipt. */
@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class SurvivalLoopSmoke {
    private final String run = System.getProperty("civitas.smoke");
    private final String resume = System.getProperty("civitas.resume");
    private final String world = "SurvivalLoop-" + (resume == null ? run : resume);
    private final boolean freshStart = Boolean.getBoolean("civitas.survivalStart");
    private final FoundingSeedSmoke seedTrial = Boolean.getBoolean("civitas.seedHandoff") ? new FoundingSeedSmoke() : null;
    private final FoundingRationSmoke rationSupply = FoundingRationSmoke.create(run, resume, freshStart);
    private final FoundingNuggetSmoke nuggetSupply = Boolean.getBoolean("civitas.supplyNuggets")
            ? new FoundingNuggetSmoke() : null;
    private final FoundingLanternSmoke lanternSupply = FoundingLanternSmoke.create(run, resume, freshStart);
    private final FoundingSupplySmoke flowerSupply = FoundingSupplySmoke.create(run, resume, freshStart);
    private boolean started;
    private volatile boolean finished;
    private int ticks, age, wait, stage, stop;
    private BlockPos target;
    private BlockPos watch;
    private int minimum;
    private boolean pauseKiln, resumeKiln;
    private int testRate = 20, rateStart;
    private long startedAt;

    private static void checkRecipe(net.minecraft.server.level.ServerLevel level, int width,
                                    net.minecraft.world.item.Item expected, int count,
                                    net.minecraft.world.item.Item... ingredients) {
        var cells = java.util.Arrays.stream(ingredients)
                .map(i -> i == Items.AIR ? net.minecraft.world.item.ItemStack.EMPTY : i.getDefaultInstance()).toList();
        var input = net.minecraft.world.item.crafting.CraftingInput.of(width, cells.size() / width, cells);
        var match = level.getRecipeManager().getRecipeFor(net.minecraft.world.item.crafting.RecipeType.CRAFTING,
                input, level).orElseThrow().value();
        var result = match.assemble(input, level.registryAccess());
        if (!(match instanceof net.minecraft.world.item.crafting.ShapedRecipe)
                || !result.is(expected) || result.getCount() != count)
            throw new AssertionError("unexpected fitting " + result);
        Civitas.LOGGER.info("Fitting recipe {}", result);
    }
    private boolean depotCheck;
    private boolean accessSave, accessResume, accessNegative;
    private boolean editAccess;
    private boolean waitWool;
    private BlockPos edited;
    private int editStock;
    private String accessItem;
    private java.util.List<BlockPos> accessCells = java.util.List.of();
    private int accessBalance = -1;
    private boolean negativePrepared;
    private int negativeInitial;
    private java.util.Set<BlockPos> negativeBlocks = java.util.Set.of();
    private final boolean creativeCopy = Path.of("").toAbsolutePath().normalize().endsWith(Path.of("r142-creative", "game"));
    private final boolean nestedCopy = creativeCopy && !Path.of("").toAbsolutePath().normalize()
            .getParent().getParent().getFileName().toString().equals("build");
    private boolean waitLectern;
    private int initialLogs = -1;
    private int duration = 1250;
    private int initial = -1;
    private BlockPos placed;
    private String expected;
    private volatile String failure;
    private volatile boolean rejected;
    private boolean sawOverview;
    private int deadTicks;
    private volatile int reading;
    private volatile int approval;
    private boolean approveWarehouse, checkWarehouse;
    private final boolean afterHall = Boolean.getBoolean("civitas.afterHall");
    private int warehouseInitial = -1;
    /** After-hall resume already had an operational warehouse; next step is hut approval. */
    private boolean warehouseAlreadyComplete;
    private boolean approveHut, checkHut;
    private boolean replanHut;
    private boolean cutterCopy, cutterResume;
    private boolean cutterRetry;
    private boolean ironCopy, ironResume;
    private boolean returnCopy, resumeReturn;
    private volatile int ironGui;
    private boolean approveHouse, checkHouse;
    private volatile boolean doubleHome;
    private final DoubleHouseSmoke doubleChecks = new DoubleHouseSmoke();
    private final ProductionLoopSmoke production = Path.of("").toAbsolutePath().normalize()
            .endsWith(Path.of("r208-farm", "game")) ? new ProductionLoopSmoke() : null;
    private final boolean pairCopy = Path.of("").toAbsolutePath().normalize().endsWith(Path.of("r207-pair", "game"));
    private boolean observeNight;
    private final boolean porchCopy = Path.of("").toAbsolutePath().normalize().endsWith(Path.of("r205-porch", "game"));
    private record HousingRequest(String path, int amount) {}
    private final java.util.concurrent.atomic.AtomicReference<HousingRequest> housingRequest = new java.util.concurrent.atomic.AtomicReference<>();
    private volatile int landPrice;
    private java.util.UUID pendingHouse;
    private long beforeSavings;
    private long beforeWages;
    private int priorTreasury;
    private java.util.UUID pendingHut, untouchedHouse;
    private boolean probePlanner;
    private boolean warehouseStarted;
    private boolean checkStone;
    private boolean repairWarehouse;
    private boolean blastCopy;
    private int repairStart;
    private java.util.Set<Integer> knownDamage = java.util.Set.of();
    private boolean seedCopy;
    private boolean glassCopy, feltCopy;
    private boolean feltMeal;
    private boolean compostCopy;
    private boolean compostStock;
    private final java.util.List<net.minecraft.world.entity.item.ItemEntity> seedDrops = new java.util.ArrayList<>();
    private java.util.UUID pendingWarehouse;
    private volatile boolean salvage;
    private int salvageTicks;
    private boolean salvageOpened;
    private volatile BlockPos supplyBox;
    private int bookTick;
    private final boolean harvest = Path.of("").toAbsolutePath().normalize().endsWith(Path.of("r137-cane", "game"));
    private final boolean binding = harvest || Path.of("").toAbsolutePath().normalize().endsWith(Path.of("r136-binding", "game"));

    private volatile boolean hutRequested, anvilRequested, lanternRequested;
    private int sleptTicks;
    private boolean resumedWork;
    private void chat(net.neoforged.neoforge.client.event.ClientChatReceivedEvent event) {
        var text = event.getMessage().getString();
        if (freshStart) SurvivalStartSmoke.chat(text);
        if (production != null) production.chat(text);
        if (doubleHome && text.contains("镇长补给请求") && text.contains("双人住宅")) {
            var match = java.util.regex.Pattern.compile("([a-z_]+)×([1-8])(?![0-9])").matcher(text.replaceAll("§.", ""));
            if (match.find()) housingRequest.set(new HousingRequest(match.group(1),Integer.parseInt(match.group(2))));
        }
        if (text.contains("镇长补给请求") && text.contains("建筑工小屋") && text.contains("铁锭 ×1（制作灯笼")) lanternRequested = true;
        if (text.contains("镇长补给请求") && text.contains("建筑工小屋") && text.contains("铁锭 ×31（制作铁砧")) anvilRequested = true;
        if (text.contains("镇长补给请求") && text.contains("建筑工小屋") && text.contains("制作切石机")) hutRequested = true;
        if (event.getMessage().getString().contains("你已经属于一座城镇")) rejected = true;
    }

    public SurvivalLoopSmoke() {
        if (run == null || !"survival-loop".equals(System.getProperty("civitas.smokeScenario"))) return;
        NeoForge.EVENT_BUS.addListener(this::client);
        NeoForge.EVENT_BUS.addListener(this::chat);
        if (porchCopy) NeoForge.EVENT_BUS.addListener(doubleChecks::beforeMove);
        NeoForge.EVENT_BUS.addListener(this::serverPre);
        NeoForge.EVENT_BUS.addListener(this::server);
        if (freshStart) {
            NeoForge.EVENT_BUS.addListener(this::sandBreak);
            NeoForge.EVENT_BUS.addListener(this::sandBlast);
        }
    }

    // Only observe the server. Detonate lists candidate blocks, not guaranteed drops.
    private void sandBlast(ExplosionEvent.Detonate event) {
        Level level = event.getLevel();
        if (level.isClientSide() || !event.getExplosion().interactsWithBlocks()) return;
        var sand = event.getAffectedBlocks().stream().filter(p -> level.hasChunkAt(p)
                && level.getBlockState(p).is(Blocks.SAND)).distinct().sorted().toList();
        if (sand.isEmpty()) return;
        var source = event.getExplosion().getDirectSourceEntity();
        Civitas.LOGGER.info("SURVIVAL sand blast tick={} source={} center={} candidates={} positions={}",
                level.getGameTime(), source == null ? "unknown" : source.getType().getDescriptionId(),
                BlockPos.containing(event.getExplosion().center()), sand.size(), sand);
    }

    private void sandBreak(VanillaGameEvent event) {
        if (event.getLevel().isClientSide() || !event.getVanillaEvent().equals(GameEvent.BLOCK_DESTROY)
                || !(event.getCause() instanceof com.civitas.entity.CitizenEntity worker)) return;
        var state = event.getContext().affectedState();
        if (state != null && state.is(Blocks.SAND)) {
            Civitas.LOGGER.info("SURVIVAL sand break tick={} worker={} pos={}", event.getLevel().getGameTime(),
                    worker.getUUID(), BlockPos.containing(event.getEventPosition()));
        }
    }

    private void client(ClientTickEvent.Post event) {
        var mc = Minecraft.getInstance();
        mc.options.pauseOnLostFocus = false;
        if (finished) {
            mc.options.keyUp.setDown(false);
            mc.options.keyJump.setDown(false);
            if (++stop > 60) mc.stop();
            return;
        }
        if (resume != null) {
            if (production != null && approval == 6) production.client(mc);
            if (ironGui == 1 && mc.player != null && mc.screen == null) {
                mc.player.connection.sendCommand("civitas gui");
                ironGui = 2;
            } else if (ironGui == 2 && mc.screen instanceof com.civitas.client.TownScreen screen) {
                for (var child : screen.children()) {
                    if (child instanceof net.minecraft.client.gui.components.Button b && b.active
                            && b.getMessage().getString().equals("工地")) {
                        b.onPress();
                        ironGui = 3;
                        break;
                    }
                }
            } else if (ironGui == 3 && mc.screen instanceof com.civitas.client.TownScreen screen) {
                try {
                    var field = screen.getClass().getDeclaredField("snapshot");
                    field.setAccessible(true);
                    var site = ((net.minecraft.nbt.CompoundTag) field.get(screen)).getList("sites", 10).getCompound(0);
                    if (site.getString("cutterBox").isBlank() || !site.getString("cutterNotice").contains("粗铁")) return;
                    Civitas.LOGGER.info("Cutter GUI {} {}", site.getString("cutterBox"), site.getString("cutterNotice"));
                    screen.onClose();
                    ironGui = 4;
                } catch (ReflectiveOperationException ex) { throw new IllegalStateException(ex); }
            }
            if (approval == 1 && mc.screen instanceof com.civitas.client.TownScreen open) {
                // Replan after a grade failure resets approval to 1 while the
                // proposals tab is still open; close before reopening /civitas gui.
                open.onClose();
            } else if (approval == 1 && mc.player != null && mc.screen == null) {
                mc.player.connection.sendCommand("civitas gui");
                approval = 2;
            } else if ((approval == 2 || approval == 3) && mc.screen instanceof com.civitas.client.TownScreen screen) {
                for (var child : screen.children()) {
                    if (child instanceof net.minecraft.client.gui.components.Button b && b.active
                            && b.getMessage().getString().equals(approval == 2 ? "提案" : "§a批准")) {
                        if (approveHouse && approval == 3) {
                            try {
                                var field = screen.getClass().getDeclaredField("snapshot");
                                field.setAccessible(true);
                                var first = ((net.minecraft.nbt.CompoundTag) field.get(screen)).getList("proposals", 10).getCompound(0);
                                if (!first.getUUID("id").equals(pendingHouse) || first.getInt("landPrice") != landPrice
                                        || !first.getBoolean("landBuyer") || first.getBoolean("landVaultFull")) return;
                                Civitas.LOGGER.info("Residential GUI area={} price={}", first.getInt("landArea"), landPrice);
                            } catch (ReflectiveOperationException ex) { throw new IllegalStateException(ex); }
                        }
                        approval++;
                        b.onPress();
                        break;
                    }
                }
            } else if (approval == 5 && mc.screen instanceof com.civitas.client.TownScreen screen) {
                screen.onClose();
                approval = 6;
            }
            if (salvage && mc.player != null && mc.gameMode != null) {
                mc.options.keyUp.setDown(false);
                mc.options.keyJump.setDown(false);
                if (++salvageTicks > 240) {
                    salvage = false;
                    failure = "salvage timeout";
                } else if (salvageOpened && mc.player.containerMenu instanceof net.minecraft.world.inventory.ChestMenu menu) {
                    for (int i = menu.getRowCount() * 9; i < menu.slots.size(); i++) {
                        var stack = menu.getSlot(i).getItem();
                        if (stack.is(Items.COBBLESTONE) || stack.is(Items.OAK_PLANKS)) {
                            Civitas.LOGGER.info("SALVAGE transfer {}", stack);
                            mc.gameMode.handleInventoryMouseClick(menu.containerId, i, 0, ClickType.QUICK_MOVE, mc.player);
                            return;
                        }
                    }
                    mc.player.closeContainer();
                    salvage = false;
                } else if (mc.screen == null && !salvageOpened) {
                    var delta = Vec3.atCenterOf(placed).subtract(mc.player.getEyePosition());
                    mc.player.setYRot((float)Math.toDegrees(Math.atan2(-delta.x, delta.z)));
                    mc.player.setXRot((float)-Math.toDegrees(Math.atan2(delta.y, delta.horizontalDistance())));
                    if (delta.horizontalDistance() > 0.8) {
                        mc.options.keyUp.setDown(true);
                        mc.options.keyJump.setDown(mc.player.horizontalCollision);
                    } else if (salvageTicks > 55 && mc.player.pick(mc.player.blockInteractionRange(), 1, false)
                            instanceof BlockHitResult hit && hit.getBlockPos().equals(placed)) {
                        salvageOpened = mc.gameMode.useItemOn(mc.player, InteractionHand.MAIN_HAND, hit).consumesAction();
                    }
                }
            }
            if (reading > 0 && reading < 4 && mc.player != null && mc.gameMode != null) {
                if (reading == 1 && mc.screen == null) {
                    var delta = Vec3.atCenterOf(supplyBox).subtract(mc.player.getEyePosition());
                    mc.player.setYRot((float)Math.toDegrees(Math.atan2(-delta.x, delta.z)));
                    mc.player.setXRot((float)-Math.toDegrees(Math.atan2(delta.y, delta.horizontalDistance())));
                    if (mc.player.pick(mc.player.blockInteractionRange(), 1, false) instanceof BlockHitResult hit
                            && hit.getBlockPos().equals(supplyBox)) {
                        mc.gameMode.useItemOn(mc.player, InteractionHand.MAIN_HAND, hit);
                        reading = 2;
                    }
                } else if (mc.player.containerMenu instanceof net.minecraft.world.inventory.ChestMenu menu) {
                    for (int i = menu.getRowCount() * 9; i < menu.slots.size(); i++) {
                        if (menu.getSlot(i).getItem().is(binding ? Items.LEATHER : Items.BOOK)) {
                            mc.gameMode.handleInventoryMouseClick(menu.containerId, i, 0, ClickType.QUICK_MOVE, mc.player);
                            reading++;
                            if (reading == 4) mc.player.closeContainer();
                            break;
                        }
                    }
                }
            }
            if (mc.screen instanceof net.minecraft.client.gui.screens.DeathScreen death) {
                for (var child : death.children()) {
                    if (child instanceof net.minecraft.client.gui.components.Button button && button.active
                            && button.getMessage().getString().equals(net.minecraft.network.chat.Component.translatable("deathScreen.respawn").getString())) {
                        button.onPress();
                        break;
                    }
                }
            }
            return;
        }
        if (!started && mc.screen instanceof TitleScreen title) {
            started = true;
            var settings = new LevelSettings(world, GameType.SURVIVAL, false, Difficulty.NORMAL,
                    false, new GameRules(), WorldDataConfiguration.DEFAULT);
            mc.createWorldOpenFlows().createFreshLevel(world, settings, new WorldOptions(1L, true, false),
                    access -> access.registryOrThrow(net.minecraft.core.registries.Registries.WORLD_PRESET)
                            .getOrThrow(WorldPresets.NORMAL).createWorldDimensions(), title);
        }
        if (stage == 3 && mc.screen instanceof com.civitas.client.TownScreen screen) {
            if (freshStart && !sawOverview) {
                try {
                    SurvivalStartSmoke.inspect(screen);
                } catch (Exception | AssertionError error) {
                    failure = error.toString();
                }
                sawOverview = true;
                wait = 5;
                return;
            }
            if (freshStart && wait-- > 0) return;
            sawOverview = true;
            screen.onClose();
            wait = 5;
            return;
        }
        if (mc.player == null || mc.gameMode == null || mc.screen != null || ++age < 50 || failure != null) return;
        try {
            play(mc);
        } catch (Throwable t) {
            failure = t.toString();
        }
    }

    private void play(Minecraft mc) {
        var p = mc.player;
        var menu = p.inventoryMenu;
        int log = -1, dirt = -1, charter = -1;
        for (int i = 9; i < 45; i++) {
            var item = menu.getSlot(i).getItem();
            if (item.is(ItemTags.LOGS)) log = i;
            if (item.is(Items.DIRT)) dirt = i;
            if (item.is(CivitasRegistry.TOWN_CHARTER.get())) charter = i;
        }
        mc.options.keyUp.setDown(false);
        mc.options.keyJump.setDown(false);
        if (wait-- > 0 || stage >= 4 || stage == 3 && !sawOverview) return;
        if (age % 100 == 0) Civitas.LOGGER.info("SURVIVAL player={} target={} stage={} slots={}/{}/{}", p.blockPosition(), target, stage, log, dirt, charter);
        if (stage == 0 && (log < 0 || dirt < 0)) {
            boolean wood = log < 0;
            if (target == null) {
                var base = p.blockPosition();
                // Normal spawning can vary within the spawn radius. Prefer the old
                // local search, then walk to a more distant tree on higher ground.
                boolean wider = freshStart && wood && age >= 70;
                int r = wider ? 48 : wood ? 28 : 2;
                double best = Double.MAX_VALUE;
                for (var pos : BlockPos.betweenClosed(base.offset(-r, -14, -r), base.offset(r, wider ? 12 : 3, r))) {
                    var state = mc.level.getBlockState(pos);
                    if (wood ? !state.is(BlockTags.LOGS) : !(state.is(net.minecraft.world.level.block.Blocks.GRASS_BLOCK)
                            || state.is(net.minecraft.world.level.block.Blocks.DIRT))) continue;
                    double d = pos.distSqr(base);
                    if (d < best) {
                        best = d;
                        target = pos.immutable();
                    }
                }
                if (target == null && freshStart && wood && age < 100) {
                    wait = 4;
                    return;
                }
                if (target == null) throw new AssertionError("no resource wood=" + wood + " at " + base);
            }
            var delta = Vec3.atCenterOf(target).subtract(p.getEyePosition());
            p.setYRot((float) Math.toDegrees(Math.atan2(-delta.x, delta.z)));
            p.setXRot((float) -Math.toDegrees(Math.atan2(delta.y, delta.horizontalDistance())));
            if (delta.horizontalDistance() > (wood ? 1.3 : 0.55) || delta.y > 0.6) {
                mc.options.keyUp.setDown(true);
                mc.options.keyJump.setDown(p.horizontalCollision || p.isInWater());
            }
            if (p.horizontalCollision && delta.y > 0.6) p.setXRot(0);
            var hit = p.pick(p.blockInteractionRange(), 1, false);
            if (hit instanceof BlockHitResult block && hit.getType() == HitResult.Type.BLOCK
                    && (block.getBlockPos().equals(target) || mc.level.getBlockState(block.getBlockPos()).is(BlockTags.LEAVES)
                    || mc.level.getBlockState(block.getBlockPos()).is(BlockTags.DIRT)
                    || mc.level.getBlockState(block.getBlockPos()).canBeReplaced())) {
                mc.gameMode.continueDestroyBlock(block.getBlockPos(), block.getDirection());
                if (mc.level.isEmptyBlock(target)) {
                    target = null;
                    wait = 16;
                }
            }
            return;
        }
        if (stage == 0) {
            Civitas.LOGGER.info("SURVIVAL collected {} and {}", menu.getSlot(log).getItem(), menu.getSlot(dirt).getItem());
            mc.gameMode.stopDestroyBlock();
            for (int slot : new int[]{log, dirt}) {
                mc.gameMode.handleInventoryMouseClick(0, slot, 0, ClickType.PICKUP, p);
                mc.gameMode.handleInventoryMouseClick(0, slot == log ? 1 : 2, 1, ClickType.PICKUP, p);
                if (!menu.getCarried().isEmpty()) mc.gameMode.handleInventoryMouseClick(0, slot, 0, ClickType.PICKUP, p);
            }
            stage++;
            wait = 10;
        } else if (stage == 1 && menu.getSlot(0).getItem().is(CivitasRegistry.TOWN_CHARTER.get())) {
            mc.gameMode.handleInventoryMouseClick(0, 0, 0, ClickType.QUICK_MOVE, p);
            stage++;
            wait = 10;
        } else if (stage >= 2 && charter >= 36) {
            p.getInventory().selected = charter - 36;
            p.setXRot(75);
            if (p.pick(p.blockInteractionRange(), 1, false) instanceof BlockHitResult block && block.getType() == HitResult.Type.BLOCK) {
                mc.gameMode.useItemOn(p, InteractionHand.MAIN_HAND, block);
                stage++;
            }
        }
    }

    private void server(ServerTickEvent.Post event) {
        var server = event.getServer();
        if (finished || !world.equals(server.getWorldData().getLevelName()) || server.getPlayerList().getPlayers().isEmpty()) return;
        var player = server.getPlayerList().getPlayers().getFirst();
        try {
            if (++ticks == 1 && resume != null) {
                Path path = Path.of("watch-" + resume + ".txt");
                if (freshStart) {
                    if (Files.exists(path)) throw new AssertionError("unexpected fixture control");
                    duration = Integer.getInteger("civitas.startTicks", duration);
                    testRate = Integer.getInteger("civitas.startRate", 20);
                    minimum = Integer.getInteger("civitas.startSteps", 0);
                    if (afterHall) {
                        if (minimum != 1153 || (testRate != 20 && testRate != 120)
                                || duration < 100 || duration > 48000)
                            throw new AssertionError("invalid after-hall charter settings");
                        approveWarehouse = true;
                        checkWarehouse = true;
                    } else if ((testRate != 20 && testRate != 120) || duration < 100 || duration > 48000
                            || (testRate != 20 && minimum <= 0))
                        throw new AssertionError("invalid charter settings");
                }
                if (Files.exists(path)) {
                    String[] xyz = Files.readString(path).trim().split(" ");
                    watch = new BlockPos(Integer.parseInt(xyz[0]), Integer.parseInt(xyz[1]), Integer.parseInt(xyz[2]));
                    if (xyz.length >= 9) {
                        waitLectern = xyz.length > 9 && xyz[9].equals("lectern");
                        pauseKiln = xyz.length > 9 && xyz[9].equals("kiln");
                        resumeKiln = xyz.length > 9 && xyz[9].equals("resumeKiln");
                        depotCheck = waitLectern || pauseKiln || resumeKiln || xyz.length > 9 && xyz[9].equals("depot");
                        duration = Integer.parseInt(xyz[3]);
                        minimum = Integer.parseInt(xyz[4]);
                        placed = new BlockPos(Integer.parseInt(xyz[5]), Integer.parseInt(xyz[6]), Integer.parseInt(xyz[7]));
                        expected = xyz[8];
                        if (depotCheck && xyz.length >= 11)
                            testRate = Math.clamp(Integer.parseInt(xyz[10]), 20, 200);
                        if (xyz.length >= 12) {
                            accessSave = xyz[11].equals("accesssave");
                            accessResume = xyz[11].equals("accessresume");
                            accessNegative = xyz[11].equals("accessnegative");
                            editAccess = xyz[11].equals("accessedit");
                            waitWool = xyz[11].equals("waitwool");
                            salvage = xyz[11].equals("salvage");
                            approveWarehouse = xyz[11].equals("approveWarehouse");
                            seedCopy = xyz[11].equals("seedCopy");
                            glassCopy = xyz[11].equals("glassCopy");
                            feltMeal = xyz[11].equals("feltMeal");
                            compostStock = xyz[11].equals("compostStock");
                            compostCopy = compostStock || xyz[11].equals("compostCopy");
                            feltCopy = feltMeal || compostCopy || xyz[11].equals("feltCopy");
                            if (feltCopy && !Path.of("").toRealPath().endsWith(Path.of("r161-felt", "game")))
                                throw new AssertionError("felt fixture requires isolated copy");
                            if (glassCopy && !Path.of("").toRealPath().endsWith(Path.of("r160-glass", "game")))
                                throw new AssertionError("glass fixture requires isolated copy");
                            if (seedCopy && !Path.of("").toRealPath().endsWith(Path.of("r158-seeds", "game")))
                                throw new AssertionError("seed fixture requires isolated copy");
                            repairWarehouse = xyz[11].equals("repairWarehouse");
                            blastCopy = xyz[11].equals("blastCopy");
                            if (blastCopy && !Path.of("").toRealPath().endsWith(Path.of("r166-blast", "game")))
                                throw new AssertionError("blast requires disposable copy");
                            replanHut = xyz[11].equals("replanHut");
                            approveHut = replanHut || xyz[11].equals("approveHut");
                            cutterCopy = xyz[11].equals("cutterCopy");
                            cutterRetry = xyz[11].equals("cutterRetry");
                            cutterResume = cutterRetry || xyz[11].equals("cutterResume");
                            if ((cutterCopy || cutterResume) && !Path.of("").toRealPath().endsWith(Path.of("r174-cutter", "game")))
                                throw new AssertionError("stonecutter test requires an isolated copy");
                            ironCopy = xyz[11].equals("ironCopy");
                            ironResume = xyz[11].equals("ironResume");
                            if ((ironCopy || ironResume) && !Path.of("").toRealPath().endsWith(Path.of("r176-iron", "game")))
                                throw new AssertionError("iron test requires isolated copy");
                            observeNight = pairCopy && xyz.length > 13 && xyz[13].equals("pairNight");
                            doubleHome = xyz[11].equals("approveDouble") && (production != null || pairCopy || porchCopy || Path.of("").toAbsolutePath().normalize().endsWith(Path.of("r199-double", "game")) || Path.of("").toAbsolutePath().normalize().endsWith(Path.of("r200-fed", "game")));
                            approveHouse = xyz[11].equals("approveHouse") || doubleHome;
                            resumeReturn = xyz[11].equals("resumeReturn");
                            returnCopy = resumeReturn || xyz[11].equals("returnCopy");
                            if (returnCopy && !Path.of("").toRealPath().endsWith(Path.of("r178-return", "game")))
                                throw new AssertionError("return test requires isolated copy");
                            checkHouse = returnCopy || approveHouse || xyz[11].equals("checkHouse");
                            checkHut = checkHouse || ironCopy || ironResume || cutterCopy || cutterResume || approveHut || xyz[11].equals("checkHut");
                            checkStone = checkHut || blastCopy || repairWarehouse || seedCopy || xyz[11].equals("checkStone");
                            if (checkStone && xyz.length >= 13)
                                knownDamage = java.util.Arrays.stream(xyz[12].split(",")).map(Integer::valueOf)
                                        .collect(java.util.stream.Collectors.toUnmodifiableSet());
                            warehouseStarted = checkStone || glassCopy || feltCopy || xyz[11].equals("warehouseStarted");
                            checkWarehouse = warehouseStarted || xyz[11].equals("checkWarehouse");
                            probePlanner = xyz[11].equals("probePlanner");
                            if ((editAccess || accessNegative) && !nestedCopy) throw new AssertionError("nested copy only");
                            if (waitWool && nestedCopy) {
                                var fixture = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
                                for (var citizen : fixture.aliveCitizens())
                                    if (server.overworld().getEntity(citizen.entityId) instanceof com.civitas.entity.CitizenEntity w)
                                        w.removeItem("minecraft:poppy", w.countItem("minecraft:poppy"));
                            }
                        }
                    }
                }
            }
            if (doubleHome && porchCopy) {
                var town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
                doubleChecks.checkPorch(server.overworld(), town, ticks, duration);
            }
            if (ticks < 20 && !(accessResume && ticks == 1)) return;
            if ((testRate > 20 || production != null || freshStart) && startedAt == 0 && player.isAlive()) {
                if (testRate == 20 && server.tickRateManager().tickrate() != 20)
                    throw new AssertionError("survival did not start at normal speed");
                server.tickRateManager().setTickRate(testRate);
                rateStart = ticks;
                startedAt = System.nanoTime();
            }
            if (resume != null && !player.isAlive()) {
                if (startedAt != 0 && deadTicks == 0) server.tickRateManager().setTickRate(20);
                if (++deadTicks <= 160) return;
            } else if (deadTicks > 0) {
                deadTicks = 0;
                if (startedAt != 0) server.tickRateManager().setTickRate(testRate);
            }
            if (creativeCopy && resume != null && !player.isCreative()) player.setGameMode(GameType.CREATIVE);
            if (failure != null || player.hasPermissions(2) || (creativeCopy ? !player.isCreative() : !player.gameMode.isSurvival()) || !player.isAlive())
                throw new AssertionError("survival " + failure);
            var data = TownSavedData.get(server);
            var town = data.findTownOfPlayer(player.getUUID());
            if (town == null) {
                if (ticks > 1600 || resume != null) throw new AssertionError("founding stage " + stage + " at " + player.blockPosition());
                return;
            }
            if (CivitasAiSavedData.getIfPresent(server).townMode(town.id) != ControlMode.NEW || data.count() != 1)
                throw new AssertionError("mode/count");
            if (watch != null && (ticks == 20 || ticks % 100 == 0)) {
                int logs = 0;
                for (var record : town.aliveCitizens()) {
                    if (server.overworld().getEntity(record.entityId) instanceof com.civitas.entity.CitizenEntity worker)
                        logs += worker.inventory().countItem(Items.BIRCH_LOG);
                }
                Civitas.LOGGER.info("WATCH {} {} {} birchLogs={}", ticks, watch, server.overworld().getBlockState(watch), logs);
            }
            var hall = town.buildingList().getFirst();
            if (freshStart) {
                if (afterHall) {
                    if (minimum != 1153 || !hall.isOperational() || hall.placedSteps != hall.totalSteps
                            || hall.totalSteps != 1153 || town.foundingGrant != 500_000)
                        throw new AssertionError("after-hall requires completed v27 hall");
                    var stores = town.buildingList().stream()
                            .filter(b -> b.typeId.toString().equals("civitas:warehouse")).toList();
                    if (approveWarehouse && approval == 0 && ticks >= 20 && stores.size() == 1) {
                        var store = stores.getFirst();
                        pendingWarehouse = store.id;
                        warehouseInitial = store.placedSteps;
                        warehouseAlreadyComplete = store.isOperational();
                        if (warehouseAlreadyComplete) {
                            var existingHuts = town.buildingList().stream()
                                    .filter(b -> b.typeId.getPath().endsWith("builder_hut")).toList();
                            if (!existingHuts.isEmpty()) {
                                // Prior round already approved the hut; resume construction.
                                approval = 5;
                                Civitas.LOGGER.info("AFTER-HALL resume complete warehouse {} {}/{} with hut {} {}/{}",
                                        store.id, store.placedSteps, store.totalSteps,
                                        existingHuts.getFirst().id, existingHuts.getFirst().placedSteps,
                                        existingHuts.getFirst().totalSteps);
                            } else {
                                // Drive the mayor GUI to approve the pending builder hut.
                                var hut = town.proposalList().stream()
                                        .filter(p -> p.typeId.getPath().endsWith("builder_hut"))
                                        .findFirst().orElse(null);
                                if (hut == null)
                                    throw new AssertionError("expected builder_hut proposal after warehouse complete");
                                pendingHut = hut.id;
                                approval = 1;
                                Civitas.LOGGER.info("AFTER-HALL resume complete warehouse {} {}/{} -> approve hut {}",
                                        store.id, store.placedSteps, store.totalSteps, hut.id);
                            }
                        } else {
                            approval = 5;
                            Civitas.LOGGER.info("AFTER-HALL resume warehouse {} {}/{} status={}",
                                    store.id, store.placedSteps, store.totalSteps, store.status);
                        }
                    }
                    if (approveWarehouse && approval == 0 && ticks >= 30) {
                        var first = town.proposalList().isEmpty() ? null : town.proposalList().getFirst();
                        if (first == null || !"civitas:warehouse".equals(first.typeId.toString()))
                            throw new AssertionError("expected warehouse as first proposal");
                        pendingWarehouse = first.id;
                        approval = 1;
                        Civitas.LOGGER.info("AFTER-HALL approve warehouse {} @ {},{},{}",
                                first.id, first.originX, first.originY, first.originZ);
                    }
                    if (approveWarehouse && approval >= 4 && approval < 5 && pendingHut != null) {
                        var hutsNow = town.buildingList().stream()
                                .filter(b -> b.typeId.getPath().endsWith("builder_hut")).toList();
                        if (hutsNow.size() == 1) {
                            approval = 5;
                            Civitas.LOGGER.info("AFTER-HALL hut site {} {}/{} status={}",
                                    hutsNow.getFirst().id, hutsNow.getFirst().placedSteps,
                                    hutsNow.getFirst().totalSteps, hutsNow.getFirst().status);
                        } else if (!town.proposals.containsKey(pendingHut)) {
                            // Grade failure replaces the proposal with a new site
                            // ("请查看后重新批准"); reopen the mayor GUI on the new id.
                            var next = town.proposalList().stream()
                                    .filter(p -> p.typeId.getPath().endsWith("builder_hut"))
                                    .findFirst().orElse(null);
                            if (next != null) {
                                Civitas.LOGGER.info("AFTER-HALL hut replan {} -> {} @ {},{}",
                                        pendingHut, next.id, next.originX, next.originZ);
                                pendingHut = next.id;
                                approval = 1;
                            }
                        }
                    }
                    if (approveWarehouse && approval >= 4 && approval < 5
                            && pendingHut == null
                            && !town.proposals.containsKey(pendingWarehouse) && stores.size() == 1) {
                        approval = 5;
                        if (warehouseInitial < 0) warehouseInitial = stores.getFirst().placedSteps;
                        Civitas.LOGGER.info("AFTER-HALL warehouse site {} {}/{} status={}",
                                stores.getFirst().id, stores.getFirst().placedSteps,
                                stores.getFirst().totalSteps, stores.getFirst().status);
                    }
                    long emigrated = town.chronicle.stream()
                            .filter(e -> e.key.startsWith("emigrate:")).count();
                    if (ticks % 200 == 0 || ticks > duration) {
                        Civitas.LOGGER.info("AFTER-HALL gui={} residents={} emigrate={} proposals={} stores={}",
                                approval, town.citizenCount(), emigrated,
                                town.proposalList().stream().map(p -> p.typeId.toString()).toList(),
                                stores.stream().map(b -> b.status + " " + b.placedSteps + "/" + b.totalSteps
                                        + " chest=" + b.hasSiteChest).toList());
                        for (var record : town.aliveCitizens())
                            Civitas.LOGGER.info("AFTER-HALL resident {} hunger={} mood={} arrears={} job={} activity={}",
                                    record.entityId, record.hunger, record.satisfaction, record.wageArrears,
                                    record.jobId, record.activity);
                    }
                    if (ticks > duration) {
                        SurvivalStartSmoke.verify(server.overworld(), town, hall, run, resume, testRate, true);
                        if (stores.size() != 1 || approval < 5)
                            throw new AssertionError("after-hall warehouse approval " + approval
                                    + " stores=" + stores.size());
                        var store = stores.getFirst();
                        if (!store.status.underWorks() && !store.isOperational())
                            throw new AssertionError("warehouse not under construction");
                        if (warehouseInitial < 0) warehouseInitial = 0;
                        if (store.placedSteps < warehouseInitial)
                            throw new AssertionError("warehouse rolled back " + warehouseInitial
                                    + " -> " + store.placedSteps);
                        var huts = town.buildingList().stream()
                                .filter(b -> b.typeId.getPath().endsWith("builder_hut")).toList();
                        if (store.isOperational()) {
                            // Completed warehouse: no step advance possible. When this round
                            // resumed an already-complete store, the mayor must have approved
                            // the builder hut (R349+).
                            if (warehouseAlreadyComplete && huts.isEmpty())
                                throw new AssertionError("builder_hut not approved after warehouse complete");
                        } else {
                            if (warehouseInitial == 0 && store.placedSteps < 1 && !store.hasSiteChest)
                                throw new AssertionError("warehouse made no real progress");
                            // Long after-hall continuations must advance an existing site;
                            // short 20 TPS reloads only require no rollback.
                            if (warehouseInitial > 0 && duration > 2000
                                    && store.placedSteps <= warehouseInitial)
                                throw new AssertionError("warehouse made no new progress "
                                        + warehouseInitial + " -> " + store.placedSteps);
                        }
                        Files.writeString(Path.of("warehouse-" + resume + ".txt"),
                                store.id + "\n" + store.placedSteps + "/" + store.totalSteps
                                        + " status=" + store.status + " chest=" + store.hasSiteChest
                                        + " residents=" + town.citizenCount()
                                        + " emigrate=" + emigrated
                                        + " initial=" + warehouseInitial
                                        + " huts=" + huts.size()
                                        + (huts.isEmpty() ? "" : " hut=" + huts.getFirst().placedSteps
                                        + "/" + huts.getFirst().totalSteps));
                        Civitas.LOGGER.info("AFTER-HALL PASS warehouse={} {}/{} residents={} chronicleEmigrate={} huts={}",
                                store.id, store.placedSteps, store.totalSteps, town.citizenCount(),
                                emigrated, huts.size());
                    }
                }
                if (Boolean.getBoolean("civitas.stopAtGlass")) {
                    if (minimum <= 0 || resume == null || lanternSupply != null || flowerSupply != null
                            || rationSupply != null || seedTrial != null || Boolean.getBoolean("civitas.stopAtCampfire"))
                        throw new AssertionError("isolated glass continuation required");
                    if (ticks > duration) throw new AssertionError("no live glass batch after progress");
                    if (ticks % 20 == 0 && hall.placedSteps > initial
                            && SurvivalStartSmoke.smeltingGlass(server.overworld(), hall)) duration = ticks - 1;
                }
                if (Boolean.getBoolean("civitas.stopAtCampfire")) {
                    if (minimum <= 0 || resume == null || lanternSupply != null || flowerSupply != null
                            || rationSupply != null || seedTrial != null)
                        throw new AssertionError("unassisted campfire continuation required");
                    if (ticks > duration) throw new AssertionError("no cooking checkpoint after progress");
                    if (ticks % 20 == 0 && hall.placedSteps > initial
                            && SurvivalStartSmoke.cooking(server.overworld(), hall)) duration = ticks - 1;
                }
                if (nuggetSupply != null) {
                    if (minimum <= 0 || resume == null || testRate != 20 || lanternSupply != null
                            || rationSupply != null || flowerSupply != null || seedTrial != null
                            || Boolean.getBoolean("civitas.stopAtGlass") || Boolean.getBoolean("civitas.stopAtCampfire"))
                        throw new AssertionError("isolated nugget continuation required");
                    nuggetSupply.tick(server.overworld(), player, town, hall, resume, run, ticks, duration);
                }
                if (lanternSupply != null) {
                    if (rationSupply != null || flowerSupply != null || seedTrial != null || testRate != 20)
                        throw new AssertionError("isolated lantern case at 20 TPS required");
                    String proof = lanternSupply.tick(server.overworld(), player, town, hall, ticks, duration, minimum);
                    if (proof != null) {
                        SurvivalStartSmoke.verify(server.overworld(), town, hall, run, resume, testRate);
                        finish(proof);
                        return;
                    }
                }
                if (rationSupply != null) {
                    if (flowerSupply != null || seedTrial != null) throw new AssertionError("mixed supply cases");
                    String proof = rationSupply.tick(server.overworld(), player, town, hall, ticks, duration, minimum);
                    if (proof != null) {
                        SurvivalStartSmoke.verify(server.overworld(), town, hall, run, resume, testRate);
                        finish(proof);
                        return;
                    }
                }
                if (seedTrial != null) {
                    if (flowerSupply != null || minimum <= 0) throw new AssertionError("isolated charter copy required");
                    String transfer = seedTrial.tick(server.overworld(), town, hall, run, resume, ticks, duration);
                    if (transfer != null) {
                        SurvivalStartSmoke.verify(server.overworld(), town, hall, run, resume, testRate);
                        finish(transfer);
                        return;
                    }
                }
                if (flowerSupply != null && flowerSupply.tick(server.overworld(), player, town, hall, ticks,
                        duration, minimum, testRate)) {
                    SurvivalStartSmoke.verify(server.overworld(), town, hall, run, resume, testRate);
                    finish(flowerSupply.result(town, hall));
                    return;
                }
                if (ticks % 1000 == 0 || ticks == 20 || ticks > (resume == null ? 2400 : duration))
                    SurvivalStartSmoke.observe(server.overworld(), town, hall);
                if (!afterHall && (ticks == 20 && resume != null || resume == null && ticks > 2400
                        || resume != null && ticks > duration)) {
                    SurvivalStartSmoke.verify(server.overworld(), town, hall, run, resume, testRate);
                    // Completed halls may reload at normal speed with no further placement.
                    if (minimum > 0 && ticks > duration && hall.placedSteps <= initial
                            && !hall.isOperational())
                        throw new AssertionError("no new hall work " + initial + " -> " + hall.placedSteps);
                }
            }
            if (seedCopy && ticks == 20) {
                var level = server.overworld();
                for (var record : town.aliveCitizens())
                    if (level.getEntity(record.entityId) instanceof com.civitas.entity.CitizenEntity w)
                        w.removeItem("minecraft:spruce_sapling", w.countItem("minecraft:spruce_sapling"));
                for (int i = 0; i < 3; i++) {
                    var stack = Items.SPRUCE_SAPLING.getDefaultInstance();
                    if (i == 0) stack.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,
                            net.minecraft.network.chat.Component.literal("Reserved"));
                    var drop = new net.minecraft.world.entity.item.ItemEntity(level, 151.5, 69.1, 180.5, stack);
                    if (i == 1) {
                        drop.setThrower(player);
                        drop.setPos(148.5, 71.1, 180.5);
                    }
                    drop.setDeltaMovement(0, 0, 0);
                    if (!level.addFreshEntity(drop)) throw new AssertionError("seed spawn");
                    seedDrops.add(drop);
                }
            }
            if (seedCopy && ticks > duration) {
                for (int i = 0; i < 2; i++)
                    if (!seedDrops.get(i).isAlive() || seedDrops.get(i).getItem().getCount() != 1)
                        throw new AssertionError("protected seed lost " + i);
                if (seedDrops.get(2).isAlive()) throw new AssertionError("unclaimed seed");
                Civitas.LOGGER.info("Seed copy recovered loose seed, named and player drops intact");
            }
            if (probePlanner && ticks == 20) {
                int before = town.proposals.size();
                var hut = town.proposals.values().stream().filter(p -> p.typeId.getPath().endsWith("builder_hut"))
                        .findFirst().orElseThrow();
                var level = server.overworld();
                var trial = com.civitas.town.Planner.propose(level, town, hut.type(), "smoke");
                if (trial == null) throw new AssertionError("no candidate");
                var size = hut.type().rotateSize(trial.facing);
                if (town.proposals.size() != before || trial.originY != com.civitas.town.TownStructures.resolveFloorY(
                        level, hut.type(), trial.originX, trial.originZ, trial.facing,
                        com.civitas.town.TownStructures.groundY(level, trial.originX + size[0]/2, trial.originZ + size[1]/2)))
                    throw new AssertionError("planner mismatch");
                Civitas.LOGGER.info("Planner verified {}", trial.typeId);
            }
            if (creativeCopy && resume != null && hall.placedSteps < hall.totalSteps) {
                var level = server.overworld();
                if (initial < 0 && hall.placedSteps == 441 && !Files.exists(Path.of("flower-fixture.txt"))) {
                    int n = 0;
                    for (var pos : BlockPos.betweenClosed(town.center.offset(-9,-5,6), town.center.offset(12,5,16))) {
                        var flower = (n < 10 ? net.minecraft.world.level.block.Blocks.POPPY :
                                net.minecraft.world.level.block.Blocks.DANDELION).defaultBlockState();
                        if (level.isEmptyBlock(pos) && flower.canSurvive(level, pos) && level.setBlockAndUpdate(pos, flower)) n++;
                        if (n == 14) break;
                    }
                    Files.writeString(Path.of("flower-fixture.txt"), "" + n);
                    Civitas.LOGGER.info("CREATIVE planted {} flowers", n);
                }
                var target = com.civitas.town.TownStructures.currentBuildTarget(hall);
                if (!waitWool && target != null && hall.placedSteps >= 457 && ticks % 20 == 0 && hall.hasSiteChest) {
                    String key = target.itemId();
                    if (key != null && !key.equals("minecraft:torch") && com.civitas.town.TownStorage.countSite(level,hall,key) == 0) {
                        var item = net.minecraft.core.registries.BuiltInRegistries.ITEM.get(net.minecraft.resources.ResourceLocation.parse(key));
                        if (item != Items.AIR) {
                            int amount = Math.min(4,item.getDefaultMaxStackSize());
                            int left = com.civitas.town.TownStorage.insert(com.civitas.town.TownStorage.siteContainers(level,hall),
                                    new net.minecraft.world.item.ItemStack(item, amount));
                            if (left < amount) Civitas.LOGGER.info("CREATIVE supplied {} x{}", key, amount-left);
                        }
                    }
                }
            }
            if (binding || Path.of("").toAbsolutePath().normalize().endsWith(Path.of("r135-books", "game"))) {
                var level = server.overworld();
                var marker = Path.of("books-" + resume + ".txt");
                var station = new BlockPos(131, 71, 157);
                boolean built = level.getBlockState(station).getBlock() instanceof com.civitas.block.StationBlock;
                int books = com.civitas.town.TownStorage.countSite(level, hall, "minecraft:book");
                int supplied = binding ? com.civitas.town.TownStorage.countSite(level, hall, "minecraft:leather") : books;
                int cane = com.civitas.town.TownStorage.countSite(level, hall, "minecraft:sugar_cane");
                int sheets = com.civitas.town.TownStorage.countSite(level, hall, "minecraft:paper");
                if (harvest) {
                    int tips = 0;
                    for (int x = 129; x <= 131; x++) {
                        var root = new BlockPos(x, 71, 180);
                        var reed = net.minecraft.world.level.block.Blocks.SUGAR_CANE;
                        if (ticks == 20 && !Files.exists(marker)) {
                            level.setBlockAndUpdate(root.below().south(), net.minecraft.world.level.block.Blocks.WATER.defaultBlockState());
                            level.setBlockAndUpdate(root.below(), net.minecraft.world.level.block.Blocks.DIRT.defaultBlockState());
                            level.setBlockAndUpdate(root, reed.defaultBlockState());
                            level.setBlockAndUpdate(root.above(), reed.defaultBlockState());
                            level.removeBlock(root.above(2), false);
                        }
                        if (!level.getBlockState(root).is(reed)) throw new AssertionError("lost cane root");
                        if (level.getBlockState(root.above()).is(reed)) tips++;
                    }
                    if (built && tips != 2 || bookTick > 0 && ticks <= bookTick + 60 && tips != 3)
                        throw new AssertionError("cane tips " + tips);
                }
                if (Files.exists(marker)) {
                    if (!built || books != 0 || supplied != 0 || binding && (cane != 0 || sheets != 0)
                            || hall.placedSteps < 342) throw new AssertionError("lost desk");
                    finish("PASS SURVIVAL BOOKS restored " + hall.placedSteps);
                    return;
                }
                if (ticks == 20) {
                    if (books != 0 || built || hall.placedSteps != 341) throw new AssertionError("book setup");
                    supplyBox = new BlockPos(hall.siteChestX, hall.siteChestY, hall.siteChestZ);
                    player.teleportTo(132.5, 70, 178.5);
                    player.getInventory().clearContent();
                    if (binding) {
                        var box = com.civitas.town.TownStorage.siteContainer(level, hall);
                        com.civitas.town.TownStorage.insert(java.util.List.of(box), new net.minecraft.world.item.ItemStack(Items.SUGAR_CANE, harvest ? 5 : 6));
                        com.civitas.town.TownStorage.insert(java.util.List.of(box), new net.minecraft.world.item.ItemStack(Items.PAPER, 3));
                    }
                    player.getInventory().setItem(1, new net.minecraft.world.item.ItemStack(binding ? Items.LEATHER : Items.BOOK, 2));
                    player.inventoryMenu.broadcastChanges();
                    reading = 1;
                }
                if (reading == 3 && supplied == 2 && bookTick == 0) bookTick = ticks;
                if (bookTick > 0 && ticks <= bookTick + 60) {
                    if (supplied != 2 || binding && (cane != (harvest ? 5 : 6) || sheets != 3 || books != 0) || built)
                        throw new AssertionError("partial book debit");
                    if (ticks == bookTick + 60) {
                        player.getInventory().setItem(2, new net.minecraft.world.item.ItemStack(binding ? Items.LEATHER : Items.BOOK));
                        player.containerMenu.broadcastChanges();
                    }
                }
                if (built && reading == 4 && books == 0 && supplied == 0 && (!binding || cane == 0 && sheets == 0) && bookTick > 0) {
                    Files.writeString(marker, hall.id.toString());
                    finish("PASS SURVIVAL BOOKS chest 2+1 binding=" + binding + " station " + hall.placedSteps);
                } else if (ticks > 1000) throw new AssertionError("book timeout " + reading + "/" + books);
                return;
            }
            if (Path.of("").toAbsolutePath().normalize().endsWith(Path.of("r133-quarry", "game"))) {
                quarry(server.overworld(), town, hall);
                return;
            }
            if (initial < 0) {
                initial = hall.placedSteps;
                if (initial < minimum) throw new AssertionError("lost progress " + initial);
                if (depotCheck && minimum >= 333) {
                    var steps = hall.type().buildSteps(hall.level);
                    if (minimum >= 441 && minimum < 457) {
                        var level = server.overworld();
                        var flora = new java.util.HashMap<String,Integer>();
                        for (var p : BlockPos.betweenClosed(town.center.offset(-96,-16,-96), town.center.offset(96,24,96))) {
                            if (!level.isLoaded(p)) continue;
                            var state = level.getBlockState(p);
                            if (state.is(BlockTags.SMALL_FLOWERS)) {
                                String key = state.getBlock() + (p.distSqr(town.center) <= 4096 ? " near" : " far");
                                flora.merge(key, 1, Integer::sum);
                            }
                        }
                        Civitas.LOGGER.info("Flora {}", flora);
                    }
                    if (minimum >= 457) {
                        int logs = 0;
                        for (int i = 476; i < minimum; i++) {
                            var step = com.civitas.town.TownStructures.targetFor(hall, steps.get(i));
                            if ((i >= 697 && i < 712 || i >= 785 && i <= 788 || i >= 818 && i < 844
                                    || i >= 884 && i < 901 || i >= 1088 && i < 1099)
                                    && !server.overworld().getBlockState(step.pos()).is(step.state().getBlock()))
                                throw new AssertionError("lost roof " + i);
                            if (step.state().is(net.minecraft.world.level.block.Blocks.RED_WOOL)
                                    && !server.overworld().getBlockState(step.pos()).is(step.state().getBlock()))
                                throw new AssertionError("lost wool " + i);
                            if (!step.state().is(BlockTags.LOGS)) continue;
                            if (knownDamage.contains(i) && server.overworld().getBlockState(step.pos()).isAir()) continue;
                            if (!server.overworld().getBlockState(step.pos()).is(step.state().getBlock()))
                                throw new AssertionError("lost timber " + i);
                            logs++;
                        }
                        Civitas.LOGGER.info("RESTORED timber count={} through={}", logs, minimum - 1);
                        int flowers = 0;
                        for (int i = 441; i < Math.min(476, minimum); i++) {
                            var fit = com.civitas.town.TownStructures.targetFor(hall, steps.get(i));
                            if (fit.state().is(BlockTags.SMALL_FLOWERS)) flowers++;
                            if (knownDamage.contains(i) && server.overworld().getBlockState(fit.pos()).isAir()) continue;
                            if (!server.overworld().getBlockState(fit.pos()).is(fit.state().getBlock()))
                                throw new AssertionError("lost garden " + i);
                        }
                        if (flowers != 14) throw new AssertionError("garden count " + flowers);
                        Civitas.LOGGER.info("RESTORED garden flowers={} through={}", flowers, Math.min(476, minimum)-1);
                    }
                    if (minimum >= 367) {
                        var level = server.overworld();
                        var p = Items.OAK_PLANKS;
                        var s = Items.STICK;
                        var l = Items.OAK_LOG;
                        checkRecipe(level, 1, s, 4, p,p);
                        checkRecipe(level, 2, Items.OAK_DOOR, 3, p,p,p,p,p,p);
                        checkRecipe(level, 3, Items.OAK_FENCE, 3, p,s,p,p,s,p);
                        checkRecipe(level, 3, Items.CAMPFIRE, 1, Items.AIR,s,Items.AIR,s,Items.CHARCOAL,s,l,l,l);
                        checkRecipe(level, 1, Items.TORCH, 4, Items.CHARCOAL,s);
                        for (int i : new int[]{402,422,424,441,443,498}) {
                            if (minimum <= i) continue;
                            var target = com.civitas.town.TownStructures.targetFor(hall, steps.get(i));
                            if (!level.getBlockState(target.pos()).is(target.state().getBlock()))
                                throw new AssertionError("lost fitting " + i);
                            if (i == 402 && !level.getBlockState(target.pos().above()).is(net.minecraft.world.level.block.Blocks.OAK_DOOR))
                                throw new AssertionError("missing upper door");
                            Civitas.LOGGER.info("RESTORED fitting {} {}", i, target.pos());
                        }
                    }
                    if (minimum >= 342) {
                        var lectern = com.civitas.town.TownStructures.targetFor(hall, steps.get(341));
                        if (!"minecraft:lectern".equals(lectern.itemId())
                                || !server.overworld().getBlockState(lectern.pos()).is(lectern.state().getBlock()))
                            throw new AssertionError("missing lectern " + lectern.pos());
                        Civitas.LOGGER.info("RESTORED lectern {}", lectern.pos());
                    }
                    if (minimum >= 350) {
                        var furnace = com.civitas.town.TownStructures.targetFor(hall, steps.get(349));
                        if (!server.overworld().getBlockState(furnace.pos()).is(net.minecraft.world.level.block.Blocks.FURNACE)
                                || !(server.overworld().getBlockEntity(furnace.pos()) instanceof net.minecraft.world.level.block.entity.FurnaceBlockEntity))
                            throw new AssertionError("missing furnace " + furnace.pos());
                        Civitas.LOGGER.info("RESTORED furnace {}", furnace.pos());
                        for (int i = 353; i < Math.min(356, minimum); i++) {
                            var step = com.civitas.town.TownStructures.targetFor(hall, steps.get(i));
                            var state = server.overworld().getBlockState(step.pos());
                            if (!state.is(step.state().getBlock())) throw new AssertionError("lost block " + i);
                            Civitas.LOGGER.info("RESTORED step {} {}", i, state);
                        }
                        if (initial < 355) {
                            int spruce = 0;
                            var level = server.overworld();
                            int r = Math.min(96, town.radius);
                            for (var p : BlockPos.betweenClosed(town.center.offset(-r,-10,-r), town.center.offset(r,16,r)))
                                if (level.isLoaded(p) && level.getBlockState(p).is(net.minecraft.world.level.block.Blocks.SPRUCE_LOG))
                                    spruce++;
                            Civitas.LOGGER.info("Loaded spruce logs={} survey radius={}", spruce, r);
                        }
                    }
                    for (int i = 330; i < Math.min(334, minimum); i++) {
                        var target = com.civitas.town.TownStructures.targetFor(hall, steps.get(i));
                        var actual = server.overworld().getBlockState(target.pos());
                        if (!actual.is(target.state().getBlock())) throw new AssertionError("lost joinery " + i);
                        Civitas.LOGGER.info("RESTORED joinery {} {}", target.pos(), actual);
                    }
                }
                if (placed != null && !hall.status.operational()) {
                    var state = server.overworld().getBlockState(placed);
                    Civitas.LOGGER.info("RESTORED {} {} steps={}", placed, state, initial);
                    if (!net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString().equals(expected))
                        throw new AssertionError("lost block " + placed);
                }
            }
            String status = town.id + " " + hall.id + " " + hall.placedSteps + "/" + hall.totalSteps;
            if (editAccess) {
                var level = server.overworld();
                var entry = com.civitas.ai.mc.NewTownAccessSavedData.get(server).find(hall.id);
                if (edited == null && entry != null && entry.owned().size() >= 2
                        && level.getEntity(entry.builderId()) instanceof com.civitas.entity.CitizenEntity builder
                        && builder.blockPosition().equals(entry.owned().getLast().above())) {
                    edited = entry.owned().getFirst();
                    editStock = temporaryStock(level, town, hall, entry.itemId()) + entry.owned().size() - 1;
                    player.teleportTo(edited.getX()+2.5, edited.getY()+1, edited.getZ()+0.5);
                    if (!player.gameMode.destroyBlock(edited)) throw new AssertionError("break");
                    player.setShiftKeyDown(true);
                    player.setItemInHand(InteractionHand.MAIN_HAND, Items.COBBLESTONE.getDefaultInstance());
                    var face = java.util.Arrays.stream(net.minecraft.core.Direction.values())
                            .filter(dir -> !level.getBlockState(edited.relative(dir.getOpposite())).canBeReplaced())
                            .findFirst().orElseThrow();
                    var hit = new BlockHitResult(Vec3.atCenterOf(edited).relative(face,-0.5), face, edited.relative(face.getOpposite()), false);
                    player.gameMode.useItemOn(player,level,player.getMainHandItem(),InteractionHand.MAIN_HAND,hit);
                    player.setShiftKeyDown(false);
                    Civitas.LOGGER.info("ACCESS EDIT {} stock expected {}", edited, editStock);
                }
                if (edited != null && !level.getBlockState(edited).is(net.minecraft.world.level.block.Blocks.COBBLESTONE))
                    throw new AssertionError("replacement absent " + edited);
                if (edited != null && entry == null) {
                    if (temporaryStock(level,town,hall,"minecraft:cobblestone") != editStock)
                        throw new AssertionError("foreign refund");
                    Files.writeString(Path.of("edit-cell.txt"), edited.asLong()+"");
                    stop = 100;
                    finish("PASS CREATIVE EDIT " + edited + " stock=" + editStock);
                    return;
                }
                if (ticks > duration) throw new AssertionError("edit timeout");
            }
            if (creativeCopy && Files.exists(Path.of("edit-cell.txt")) && !editAccess) {
                var cell = BlockPos.of(Long.parseLong(Files.readString(Path.of("edit-cell.txt"))));
                if (!server.overworld().getBlockState(cell).is(net.minecraft.world.level.block.Blocks.COBBLESTONE))
                    throw new AssertionError("lost replacement");
            }
            if (accessResume && ticks == 1) {
                captureAccessResume(server, town, hall);
            }
            if (accessNegative) {
                negativeAccess(server, town, hall);
            }
            if (accessSave) {
                captureAccessBoundary(server.overworld(), town, hall);
            }
            if (accessResume && ticks > 20 && accessBalance >= 0
                    && com.civitas.ai.mc.NewTownAccessSavedData.get(server).find(hall.id) == null
                    && hall.placedSteps > initial) {
                verifyAccessCleaned(server, town, hall);
                finish("PASS SURVIVAL ACCESS RESUMED " + resume + " " + status
                        + " balance=" + accessBalance);
                return;
            }
            if (depotCheck && hall.status.operational()) {
                if (checkStone && (ticks == 20 || ticks > duration)) {
                    var plan = hall.type().buildSteps(hall.level);
                    var missing = new java.util.TreeSet<Integer>();
                    for (int i = 0; i < plan.size(); i++) {
                        var t = com.civitas.town.TownStructures.targetFor(hall, plan.get(i));
                        if (t != null && server.overworld().getBlockState(t.pos()).isAir()) missing.add(i);
                        if (t != null && (i == 417 || missing.contains(i) && !knownDamage.contains(i)))
                            Civitas.LOGGER.info("Hall check {} {} actual={}", i, t, server.overworld().getBlockState(t.pos()));
                    }
                    Civitas.LOGGER.info("Hall vacancies {}", missing);
                    if (!knownDamage.containsAll(missing)) throw new AssertionError("new hall damage " + missing);
                    if (!knownDamage.isEmpty() && placed != null) {
                        var actual = server.overworld().getBlockState(placed);
                        if (!net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(actual.getBlock()).toString().equals(expected))
                            throw new AssertionError("lost access repair " + placed + " " + actual);
                        Civitas.LOGGER.info("Entrance verified {} {}", placed, actual);
                    }
                }
                if (hall.placedSteps != hall.totalSteps || hall.totalSteps != 1116) throw new AssertionError("unfinished hall");
                if (ticks == 1 || ticks > duration) {
                    var steps = hall.type().buildSteps(hall.level);
                    for (int i = 1104; i < hall.totalSteps; i++) {
                        var roof = com.civitas.town.TownStructures.targetFor(hall, steps.get(i));
                        if (!server.overworld().getBlockState(roof.pos()).is(roof.state().getBlock()))
                            throw new AssertionError("missing ridge " + i);
                    }
                    Civitas.LOGGER.info("HALL operational {} roof verified {}", hall.status, status);
                    Civitas.LOGGER.info("HALL proposals {}", town.proposals.size());
                }
                if (approveWarehouse || checkWarehouse) {
                    if (approveWarehouse && approval == 0 && ticks >= 30) {
                        var first = town.proposals.values().iterator().next();
                        if (!first.typeId.toString().equals("civitas:warehouse")) throw new AssertionError("unexpected first proposal");
                        pendingWarehouse = first.id;
                        approval = 1;
                    }
                    var stores = town.buildingList().stream().filter(b -> b.typeId.toString().equals("civitas:warehouse")).toList();
                    if (checkHut && ticks >= 20) {
                        var huts = town.buildingList().stream().filter(b -> b.typeId.getPath().endsWith("builder_hut")).toList();
                        if (checkHouse) {
                            var houses = town.buildingList().stream().filter(b -> b.typeId.getPath().equals(doubleHome ? "house_double" : "house")).toList();
                            if (Path.of("").toAbsolutePath().normalize().endsWith(Path.of("r197-proof", "game"))) {
                                var level = server.overworld();
                                var store = stores.getFirst();
                                var tile = com.civitas.town.TownStructures.targetFor(store, store.type().buildSteps(store.level).get(970));
                                var actor = (com.civitas.entity.CitizenEntity)level.getEntity(java.util.UUID.fromString("492ee4a5-fff2-4548-9a37-d5c23250e314"));
                                var marker = Path.of("repair-boundary.txt");
                                var access = com.civitas.ai.mc.NewTownAccessSavedData.get(server).find(store.id);
                                if (ticks == 20 && !Files.exists(marker)) {
                                    if (!level.getBlockState(tile.pos()).equals(tile.state()) || !level.removeBlock(tile.pos(),false))
                                        throw new AssertionError("missing fixture slab");
                                    actor.addItem(new net.minecraft.world.item.ItemStack(Items.SPRUCE_SLAB));
                                    Civitas.LOGGER.info("Fixture cobble={} slab={}",actor.countItem("minecraft:cobblestone"),actor.countItem("minecraft:spruce_slab"));
                                }
                                if (access != null && !access.owned().isEmpty() && !Files.exists(marker)) {
                                    Files.writeString(marker, (actor.countItem(access.itemId())+access.owned().size())+" "+access.itemId()+" "+
                                            access.planned().stream().map(p->Long.toString(p.asLong())).collect(java.util.stream.Collectors.joining(" ")));
                                    server.tickRateManager().setFrozen(true);
                                    finish("PASS REPAIR BOUNDARY " + access);
                                    return;
                                }
                                if (ticks == 20 && Files.exists(marker)) Civitas.LOGGER.info("Repair resume {}",access);
                                if (ticks > duration) {
                                    var parts = Files.readString(marker).split(" ");
                                    if (access != null || !level.getBlockState(tile.pos()).equals(tile.state())
                                            || actor.countItem(parts[1]) != Integer.parseInt(parts[0]) || actor.countItem("minecraft:spruce_slab") != 0)
                                        throw new AssertionError("repair balance " + actor.inventory());
                                    for (int j=2;j<parts.length;j++) if (!level.isEmptyBlock(BlockPos.of(Long.parseLong(parts[j]))))
                                        throw new AssertionError("repair debris");
                                    Civitas.LOGGER.info("Repair balance verified {}",Files.readString(marker));
                                }
                            }
                            if (Path.of("").toAbsolutePath().normalize().endsWith(Path.of("r184-home", "game"))) {
                                var level = server.overworld();
                                var home = houses.getFirst();
                                if ((ticks == 20 || ticks % 1000 == 0) && huts.getFirst().placedSteps >= 85) {
                                    if (ticks == 20 || ticks % 5000 == 0) {
                                        for (var c : town.aliveCitizens()) {
                                            var entity = level.getEntity(c.entityId);
                                            if (entity == null) continue;
                                            var plotData = ((net.neoforged.neoforge.common.extensions.IEntityExtension)entity).getPersistentData();
                                            for (long cell : plotData.getLongArray("civitas_seed_plot_" + huts.getFirst().id)) {
                                                var pos = BlockPos.of(cell);
                                                Civitas.LOGGER.info("Seed check {} {} {}", pos,level.getBlockState(pos),level.getBlockState(pos.above()));
                                            }
                                        }
                                    }
                                    var bin = com.civitas.town.SitePlots.findWorkBlock(level, huts.getFirst(),
                                            net.minecraft.world.level.block.Blocks.COMPOSTER, 8);
                                    for (var c : town.aliveCitizens())
                                        if (level.getEntity(c.entityId) instanceof com.civitas.entity.CitizenEntity e)
                                            Civitas.LOGGER.info("Forage {} bin={} oak={} seeds={} meal={} flower={} air={} hp={}",
                                                    e.getUUID(), bin == null ? "absent" : level.getBlockState(bin),
                                                    e.countItem("minecraft:oak_sapling"), e.countItem("minecraft:wheat_seeds"),
                                                    e.countItem("minecraft:bone_meal"), e.countItem("minecraft:poppy"), e.getAirSupply(), e.getHealth());
                                }
                                if (ticks > duration && Files.exists(Path.of("expect-store-repair.txt"))
                                        && (!level.getBlockState(new BlockPos(160,74,151)).is(net.minecraft.world.level.block.Blocks.SPRUCE_PLANKS)
                                        || !level.getBlockState(new BlockPos(161,71,153)).is(net.minecraft.world.level.block.Blocks.SPRUCE_LOG)))
                                    throw new AssertionError("warehouse plank not repaired");
                                if (ticks > duration && Files.exists(Path.of("expect-store-repair.txt"))) {
                                    var depot = stores.getFirst();
                                    var slab = com.civitas.town.TownStructures.targetFor(depot,depot.type().buildSteps(depot.level).get(970));
                                    if (!level.getBlockState(slab.pos()).equals(slab.state())) throw new AssertionError("warehouse slab mismatch");
                                }
                                if (ticks > duration && Files.exists(Path.of("expect-pot.txt"))) {
                                    var hutSite = huts.getFirst();
                                    var cell = com.civitas.town.TownStructures.targetFor(hutSite, hutSite.type().buildSteps(hutSite.level).get(85));
                                    var state = level.getBlockState(cell.pos());
                                    Civitas.LOGGER.info("Pot check {} {} prefix={}", cell.pos(), state, hutSite.placedSteps);
                                    if (hutSite.placedSteps <= 85 || !state.is(net.minecraft.world.level.block.Blocks.POTTED_POPPY))
                                        throw new AssertionError("potted poppy incomplete");
                                }
                                if (Files.exists(Path.of("expect-lantern.txt"))) {
                                    var paid = Path.of("lantern-iron-" + resume + ".txt");
                                    var hutSite = huts.getFirst();
                                    int index = hutSite.placedSteps;
                                    var stepsForHut = hutSite.type().buildSteps(hutSite.level);
                                    var receiptForStep = index == 104 ? paid : Path.of("lantern-iron-" + resume + "-" + index + ".txt");
                                    if (lanternRequested && index >= 104 && index < stepsForHut.size()
                                            && stepsForHut.get(index).state().is(net.minecraft.world.level.block.Blocks.LANTERN)
                                            && !Files.exists(receiptForStep)) {
                                        lanternRequested = false;
                                        var boxes = com.civitas.town.TownStorage.warehouseContainers(level, town);
                                        if (com.civitas.town.TownStorage.count(boxes, "minecraft:iron_ingot") > 0
                                                || com.civitas.town.TownStorage.insert(boxes, new net.minecraft.world.item.ItemStack(Items.IRON_INGOT)) != 0)
                                            throw new AssertionError("lantern supply");
                                        Files.writeString(receiptForStep,"1");
                                        Civitas.LOGGER.info("Mayor lantern supplied 1 step={}", index);
                                    }
                                    if (ticks > duration) {
                                        var cell = com.civitas.town.TownStructures.targetFor(hutSite, hutSite.type().buildSteps(hutSite.level).get(104));
                                        if (!Files.exists(paid) || hutSite.placedSteps <= 104 || !level.getBlockState(cell.pos()).is(net.minecraft.world.level.block.Blocks.LANTERN))
                                            throw new AssertionError("lantern incomplete");
                                        for (int j = 104; j < index; j++) {
                                            if (!stepsForHut.get(j).state().is(net.minecraft.world.level.block.Blocks.LANTERN)) continue;
                                            var lamp = com.civitas.town.TownStructures.targetFor(hutSite, stepsForHut.get(j));
                                            if (!level.getBlockState(lamp.pos()).is(net.minecraft.world.level.block.Blocks.LANTERN))
                                                throw new AssertionError("lost lantern " + j);
                                            Civitas.LOGGER.info("Lantern verified {} {}",j,lamp.pos());
                                        }
                                    }
                                }
                                var anvilReceipt = Path.of("anvil-iron-" + resume + ".txt");
                                if (anvilRequested && !Files.exists(anvilReceipt)) {
                                    var boxes = com.civitas.town.TownStorage.warehouseContainers(level, town);
                                    if (com.civitas.town.TownStorage.count(boxes, "minecraft:iron_ingot") != 0
                                            || com.civitas.town.TownStorage.insert(boxes, new net.minecraft.world.item.ItemStack(Items.IRON_INGOT, 31)) != 0)
                                        throw new AssertionError("anvil supply");
                                    Files.writeString(anvilReceipt, "31");
                                    Civitas.LOGGER.info("Mayor anvil request supplied 31");
                                }
                                if (ticks > duration && (Files.exists(anvilReceipt) || Files.exists(Path.of("expect-anvil.txt")))) {
                                    if (!Files.exists(anvilReceipt)) throw new AssertionError("anvil request missing");
                                    var hutSite = huts.getFirst();
                                    var cell = com.civitas.town.TownStructures.targetFor(hutSite, hutSite.type().buildSteps(hutSite.level).get(65));
                                    if (!level.getBlockState(cell.pos()).is(net.minecraft.world.level.block.Blocks.ANVIL))
                                        throw new AssertionError("anvil not placed");
                                }
                                if (ticks > duration && Files.exists(Path.of("expect-grindstone.txt"))) {
                                    var hutSite = huts.getFirst();
                                    var cell = com.civitas.town.TownStructures.targetFor(hutSite, hutSite.type().buildSteps(hutSite.level).get(71));
                                    if (hutSite.placedSteps <= 71 || !level.getBlockState(cell.pos()).is(net.minecraft.world.level.block.Blocks.GRINDSTONE))
                                        throw new AssertionError("grindstone not placed");
                                    Civitas.LOGGER.info("Grindstone verified {}", cell.pos());
                                }
                                var receipt = Path.of("requested-iron-" + resume + ".txt");
                                if (ticks == 20 && (!Files.exists(receipt) || Files.exists(Path.of("check-night.txt")))) level.setDayTime(level.getDayTime() / 24000 * 24000 + 13500);
                                var owner = town.citizens.get(home.ownerId);
                                if (ticks >= 20 && (owner == null || !home.id.equals(owner.homeId) || !home.landPaid
                                        || town.homeOccupancy().getOrDefault(home.id, 0) != 1 || town.wageExpense != 6160))
                                    throw new AssertionError("home ownership or settlement");
                                if (ticks >= 20 && level.getEntity(home.ownerId) instanceof com.civitas.entity.CitizenEntity resident) {
                                    if (!home.id.equals(resident.homeId())) throw new AssertionError("resident mismatch");
                                    if (resident.isSleeping()) {
                                        if (!resident.getSleepingPos().orElseThrow().equals(new BlockPos(158,70,164)))
                                            throw new AssertionError("wrong bed");
                                        if (++sleptTicks == 100) {
                                            Civitas.LOGGER.info("Home sleep verified {}", resident.getSleepingPos());
                                            level.setDayTime((level.getDayTime()/24000 + 1)*24000 + 1000);
                                        }
                                    } else if (sleptTicks >= 100 || Files.exists(receipt) && !Files.exists(Path.of("check-night.txt"))) {
                                        if (resident.activity().contains("工地") || resident.activity().contains("交接") || resident.activity().contains("砍树") || resident.activity().contains("采苗")
                                                || resident.activity().contains("砌筑") || resident.activity().contains("切石机")) resumedWork = true;
                                        if (hutRequested && !Files.exists(receipt)) {
                                            var boxes = com.civitas.town.TownStorage.warehouseContainers(level, town);
                                            if (com.civitas.town.TownStorage.count(boxes, "minecraft:iron_ingot") != 0
                                                    || com.civitas.town.TownStorage.insert(boxes, new net.minecraft.world.item.ItemStack(Items.IRON_INGOT)) != 0)
                                                throw new AssertionError("iron supply");
                                            Files.writeString(receipt, home.ownerId.toString());
                                            Civitas.LOGGER.info("Mayor request supplied iron=1");
                                        }
                                    }
                                }
                                if (ticks > duration) {
                                    for (var c : town.aliveCitizens())
                                        if (level.getEntity(c.entityId) instanceof com.civitas.entity.CitizenEntity e)
                                            Civitas.LOGGER.info("Home stock {} saplings={} sticks={} wool={} carpet={} energy={} savings={}",
                                                    e.getUUID(), e.countItem("minecraft:oak_sapling"), e.countItem("minecraft:stick"),
                                                    e.countItem("minecraft:white_wool"), e.countItem("minecraft:white_carpet"), e.energy(), c.savings);
                                    Civitas.LOGGER.info("Home check sleep={} work={} request={} hut={}", sleptTicks, resumedWork, hutRequested, huts.getFirst().placedSteps);
                                    var hut = huts.getFirst();
                                    var cell = com.civitas.town.TownStructures.targetFor(hut, hut.type().buildSteps(hut.level).get(57));
                                    if (!level.getBlockState(cell.pos()).is(net.minecraft.world.level.block.Blocks.STONECUTTER)
                                            || !Files.readString(receipt).equals(home.ownerId.toString())
                                            || home.history.stream().filter(entry -> "completed".equals(entry.event)).count() != 1)
                                        throw new AssertionError("cutter or ownership lost");
                                    if (Files.exists(Path.of("check-night.txt"))) {
                                        var rug = com.civitas.town.TownStructures.targetFor(hut, hut.type().buildSteps(hut.level).get(64));
                                        if (sleptTicks < 100 || !hut.hasSiteChest || hut.placedSteps <= 64 || owner.savings != 34695
                                                || !level.getBlockState(rug.pos()).is(net.minecraft.world.level.block.Blocks.WHITE_CARPET))
                                            throw new AssertionError("night, carpet, or savings");
                                    }
                                    boolean finishedHut = Files.exists(Path.of("expect-complete.txt"));
                                    if (finishedHut) {
                                        var fire = com.civitas.town.TownStructures.targetFor(hut, hut.type().buildSteps(hut.level).get(245));
                                        var box = com.civitas.town.TownStorage.siteContainer(level,hut);
                                        if (!hut.isOperational() || hut.placedSteps != 246 || box == null
                                                || !level.getBlockState(fire.pos()).is(net.minecraft.world.level.block.Blocks.CAMPFIRE)
                                                || hut.history.stream().filter(h->"completed".equals(h.event)).count()!=1
                                                || town.aliveCitizens().stream().filter(c->"civitas:builder".equals(c.jobId)).count()!=2
                                                || town.aliveCitizens().stream().filter(c->"civitas:hauler".equals(c.jobId)).count()!=1
                                                || town.proposalList().stream().filter(p->p.typeId.getPath().equals("house_double")).count()!=1
                                                || com.civitas.ai.mc.NewTownAccessSavedData.get(server).find(hut.id)!=null
                                                || !(level.getEntity(owner.entityId) instanceof com.civitas.entity.CitizenEntity awake)
                                                || awake.isSleeping() || !("待命".equals(awake.activity()) || resumedWork))
                                            throw new AssertionError("completed hut or morning duty");
                                        Civitas.LOGGER.info("Hut verified fire={} duty={} cobble={} campfire={} wage={} savings={}",fire.pos(),awake.activity(),
                                                com.civitas.town.TownStorage.count(java.util.List.of(box),"minecraft:cobblestone"),
                                                com.civitas.town.TownStorage.count(java.util.List.of(box),"minecraft:campfire"),town.wageExpense,owner.savings);
                                    }
                                    if (!Files.exists(receipt) || (!finishedHut && !resumedWork) || huts.getFirst().placedSteps <= 57)
                                        throw new AssertionError("home cycle incomplete");
                                }
                                if (ticks % 500 == 0 || ticks == 20)
                                    for (var c : town.aliveCitizens())
                                        if (level.getEntity(c.entityId) instanceof com.civitas.entity.CitizenEntity e)
                                            Civitas.LOGGER.info("Resident {} owner={} home={} entity={} tenure={} sleep={} pos={} act={}",
                                                    level.getDayTime()%24000, c.entityId.equals(home.ownerId), home.id.equals(c.homeId),
                                                    home.id.equals(e.homeId()), c.tenure, e.isSleeping(), e.blockPosition(), e.activity());
                            }
                            boolean mixed = Path.of("").toAbsolutePath().normalize().endsWith(Path.of("r180-mixed", "game"));
                            if (mixed && !houses.isEmpty() && ticks >= 20 && houses.getFirst().placedSteps == 83) {
                                var boxes = com.civitas.town.TownStorage.warehouseContainers(server.overworld(), town);
                                if (com.civitas.town.TownStorage.count(boxes, "minecraft:spruce_log") != 1)
                                    throw new AssertionError("spruce taken during oak step");
                            }
                            if (!houses.isEmpty() && (ticks == 20 || ticks % 200 == 0 || ticks > duration)) {
                                var h = houses.getFirst();
                                var stock = com.civitas.town.TownStorage.warehouseContainers(server.overworld(), town);
                                var dir = Path.of("").toAbsolutePath().normalize();
                                if (dir.endsWith(Path.of("r181-survival", "game")) && (ticks == 20 || ticks % 2000 == 0)) {
                                    var world = server.overworld();
                                    Civitas.LOGGER.info("Replant watch {} {} {} {} compost={}", ticks,
                                            world.getBlockState(new BlockPos(139, 66, 203)), world.getBlockState(new BlockPos(132, 68, 193)),
                                            world.getBlockState(new BlockPos(161, 69, 177)), world.getBlockState(new BlockPos(147, 70, 169)));
                                }
                                if (ticks == 20 && dir.endsWith(Path.of("r181-survival", "game"))) {
                                    for (var record : town.aliveCitizens())
                                        if (server.overworld().getEntity(record.entityId) instanceof com.civitas.entity.CitizenEntity worker)
                                            Civitas.LOGGER.info("Bed stock {} saplings={} poppy={} meal={} wool={} apples={} cane={}",
                                                    worker.getUUID(), worker.countItem("minecraft:oak_sapling"), worker.countItem("minecraft:poppy"),
                                                    worker.countItem("minecraft:bone_meal"), worker.countItem("minecraft:red_wool"),
                                                    worker.countItem("minecraft:apple"), worker.countItem("minecraft:sugar_cane"));
                                    var world = server.overworld();
                                    int radius = Math.min(town.radius, 96);
                                    int exposed = 0, columns = 0;
                                    for (int x = -radius; x <= radius; x++) for (int z = -radius; z <= radius; z++) {
                                        if (x*x + z*z > radius*radius) continue;
                                        var column = town.center.offset(x, 0, z);
                                        if (!world.hasChunkAt(column)) continue;
                                        columns++;
                                        var surface = world.getHeightmapPos(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE, column).below();
                                        for (var side : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                                            var wall = surface.relative(side);
                                            if (!world.hasChunkAt(wall)) continue;
                                            for (int dy = 1; dy <= 8; dy++) {
                                                if (world.getBlockState(wall.above(dy)).is(BlockTags.IRON_ORES))
                                                    Civitas.LOGGER.info("Cliff iron {} visible from {}", wall.above(dy), surface.above());
                                            }
                                        }
                                        if (world.getBlockState(surface).is(BlockTags.IRON_ORES)) {
                                            if (exposed++ == 0) Civitas.LOGGER.info("Surface iron {}", surface);
                                        }
                                    }
                                    Civitas.LOGGER.info("Iron survey radius={} loaded={} exposed={} raw={} ingots={} inventory={}",
                                            radius, columns, exposed, com.civitas.town.TownStorage.count(stock, "minecraft:raw_iron"),
                                            com.civitas.town.TownStorage.count(stock, "minecraft:iron_ingot"),
                                            player.getInventory().items.stream().filter(s -> !s.isEmpty()).toList());
                                }
                                if (dir.endsWith(Path.of("r183-finish", "game"))) {
                                    var marker = Path.of("house-kit-" + resume + ".txt");
                                    var world = server.overworld();
                                    var steps = h.type().buildSteps(h.level);
                                    if (ticks == 20 && !Files.exists(marker)) {
                                        if (h.placedSteps != 92 || !h.hasSiteChest) throw new AssertionError("house kit baseline");
                                        var boxes = com.civitas.town.TownStorage.siteContainers(world, h);
                                        var kit = new java.util.LinkedHashMap<String, Integer>();
                                        for (int i = h.placedSteps; i < steps.size(); i++) {
                                            var target = com.civitas.town.TownStructures.targetFor(h, steps.get(i));
                                            if (target != null && target.itemId() != null && !target.itemId().isBlank()
                                                    && !target.itemId().equals("minecraft:air")) kit.merge(target.itemId(), 1, Integer::sum);
                                        }
                                        Civitas.LOGGER.info("House test kit {}", kit);
                                        for (var entry : kit.entrySet()) {
                                            var material = net.minecraft.core.registries.BuiltInRegistries.ITEM.get(
                                                    net.minecraft.resources.ResourceLocation.parse(entry.getKey()));
                                            if (material == Items.AIR || com.civitas.town.TownStorage.insert(boxes,
                                                    new net.minecraft.world.item.ItemStack(material, entry.getValue())) != 0)
                                                throw new AssertionError("house kit capacity " + entry);
                                        }
                                        Files.writeString(marker, kit.toString());
                                    }
                                    if (ticks % 1000 == 0 || ticks > duration)
                                        Civitas.LOGGER.info("Finish check {} {} target={}", h.placedSteps, h.status,
                                                com.civitas.town.TownStructures.currentBuildTarget(h));
                                    if (ticks > duration) {
                                        if (!Files.exists(marker) || !h.isOperational() || h.placedSteps != steps.size())
                                            throw new AssertionError("house incomplete " + h.placedSteps);
                                        if (h.history.stream().filter(entry -> "completed".equals(entry.event)).count() != 1)
                                            throw new AssertionError("house completion history");
                                        var gaps = new java.util.ArrayList<Integer>();
                                        for (int i = 0; i < steps.size(); i++) {
                                            var placed = com.civitas.town.TownStructures.targetFor(h, steps.get(i));
                                            if (placed != null && !placed.state().isAir() && world.getBlockState(placed.pos()).isAir())
                                                gaps.add(i);
                                        }
                                        if (!gaps.isEmpty()) throw new AssertionError("house gaps " + gaps);
                                        Civitas.LOGGER.info("House verified history=1 gaps=0 freeBed={}",
                                                com.civitas.town.TownStructures.findFreeBed(world, h));
                                        var bed = com.civitas.town.TownStructures.targetFor(h, steps.get(85));
                                        var head = bed.pos().relative(bed.state().getValue(net.minecraft.world.level.block.BedBlock.FACING));
                                        if (!world.getBlockState(bed.pos()).is(net.minecraft.world.level.block.Blocks.RED_BED)
                                                || !world.getBlockState(head).is(net.minecraft.world.level.block.Blocks.RED_BED)
                                                || !world.getBlockState(bed.pos().east()).is(net.minecraft.world.level.block.Blocks.SPRUCE_LOG))
                                            throw new AssertionError("bed or column lost");
                                    }
                                }
                                if (dir.endsWith(Path.of("r182-shelf", "game"))) {
                                    var marker = Path.of("shelf-input-" + resume + ".txt");
                                    var location = com.civitas.town.TownStructures.targetFor(h, h.type().buildSteps(h.level).get(89)).pos();
                                    if (ticks == 20 && !Files.exists(marker)) {
                                        if (h.placedSteps != 89 || com.civitas.town.TownStorage.count(stock, "minecraft:bookshelf") != 0
                                                || com.civitas.town.TownStorage.insert(stock, new net.minecraft.world.item.ItemStack(
                                                net.minecraft.world.item.Items.BOOK, 3)) != 0)
                                            throw new AssertionError("shelf inputs");
                                        Files.writeString(marker, "3");
                                    }
                                    if (ticks > duration) {
                                        if (!Files.exists(marker) || h.placedSteps <= 89 || !server.overworld().getBlockState(location)
                                                .is(net.minecraft.world.level.block.Blocks.BOOKSHELF))
                                            throw new AssertionError("shelf missing " + h.placedSteps);
                                        Civitas.LOGGER.info("Shelf verified {} oak={} books={}", location,
                                                com.civitas.town.TownStorage.count(stock, "minecraft:oak_planks"),
                                                com.civitas.town.TownStorage.count(stock, "minecraft:book"));
                                    }
                                }
                                if (dir.endsWith(Path.of("r182-barrel", "game"))) {
                                    var marker = Path.of("barrel-input-" + resume + ".txt");
                                    var world = server.overworld();
                                    var location = com.civitas.town.TownStructures.targetFor(h, h.type().buildSteps(h.level).get(86)).pos();
                                    if (ticks == 20 && !Files.exists(marker)) {
                                        if (h.placedSteps != 86 || com.civitas.town.TownStorage.count(stock, "minecraft:barrel") != 0
                                                || com.civitas.town.TownStorage.count(stock, "minecraft:oak_planks") != 0
                                                || com.civitas.town.TownStorage.insert(stock, new net.minecraft.world.item.ItemStack(
                                                net.minecraft.world.item.Items.OAK_PLANKS, 9)) != 0)
                                            throw new AssertionError("barrel inputs");
                                        Files.writeString(marker, "9");
                                    }
                                    if (ticks > duration) {
                                        if (!Files.exists(marker) || h.placedSteps <= 86 || !(world.getBlockEntity(location)
                                                instanceof net.minecraft.world.level.block.entity.BarrelBlockEntity))
                                            throw new AssertionError("barrel missing " + h.placedSteps);
                                        Civitas.LOGGER.info("Barrel verified {} oak={}", location,
                                                com.civitas.town.TownStorage.count(stock, "minecraft:oak_planks"));
                                    }
                                }
                                boolean readyBed = dir.endsWith(Path.of("r181-ready", "game"));
                                if (readyBed || dir.endsWith(Path.of("r181-craft", "game"))) {
                                    var marker = Path.of("bed-input-" + resume + ".txt");
                                    var levelForBed = server.overworld();
                                    var target = com.civitas.town.TownStructures.targetFor(h, h.type().buildSteps(h.level).get(85));
                                    var facing = target.state().getValue(net.minecraft.world.level.block.BedBlock.FACING);
                                    if (!levelForBed.getBlockState(target.pos().east()).is(net.minecraft.world.level.block.Blocks.SPRUCE_LOG))
                                        throw new AssertionError("bed replaced spruce column");
                                    var foot = levelForBed.getBlockState(target.pos());
                                    var head = levelForBed.getBlockState(target.pos().relative(facing));
                                    if (ticks == 20 && !Files.exists(marker)) {
                                        if (h.placedSteps != 85 || foot.is(net.minecraft.world.level.block.Blocks.RED_BED)
                                                || com.civitas.town.TownStorage.count(stock, "minecraft:red_bed") != 0)
                                            throw new AssertionError("bed baseline");
                                        var inputs = readyBed ? java.util.List.of(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.RED_BED))
                                                : java.util.List.of(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.RED_WOOL, 3),
                                                new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.OAK_PLANKS, 3));
                                        for (var stack : inputs) if (com.civitas.town.TownStorage.insert(stock, stack) != 0)
                                            throw new AssertionError("bed input overflow");
                                        Files.writeString(marker, "85");
                                    }
                                    if (ticks > duration) {
                                        if (!Files.exists(marker) || h.placedSteps <= 85 || !foot.equals(target.state())
                                                || !head.equals(target.state().setValue(net.minecraft.world.level.block.BedBlock.PART,
                                                net.minecraft.world.level.block.state.properties.BedPart.HEAD))
                                                || com.civitas.town.TownStorage.count(stock, "minecraft:red_bed") != 0)
                                            throw new AssertionError("bed " + h.placedSteps + " " + foot + " " + head);
                                        Civitas.LOGGER.info("Bed verified {} {} wool={} boards={}", foot, head,
                                                com.civitas.town.TownStorage.count(stock, "minecraft:red_wool"),
                                                com.civitas.town.TownStorage.count(stock, "minecraft:oak_planks"));
                                    }
                                }
                                boolean trunk = Path.of("").toAbsolutePath().normalize().endsWith(Path.of("r180-trunk", "game"));

                                if (mixed || trunk || Path.of("").toAbsolutePath().normalize().endsWith(Path.of("r180-log", "game"))) {
                                    int start = mixed ? 83 : trunk ? 77 : 54;
                                    int logsInStore = com.civitas.town.TownStorage.count(stock, "minecraft:oak_log");
                                    if (mixed && h.placedSteps > start) {
                                        var target = com.civitas.town.TownStructures.targetFor(h, h.type().buildSteps(h.level).get(start));
                                        if (!server.overworld().getBlockState(target.pos()).is(net.minecraft.world.level.block.Blocks.OAK_LOG))
                                            throw new AssertionError("oak missing at " + target.pos());
                                        Civitas.LOGGER.info("Timber check steps={} oak={} spruce={} next={}", h.placedSteps, logsInStore,
                                                com.civitas.town.TownStorage.count(stock, "minecraft:spruce_log"),
                                                com.civitas.town.TownStructures.currentBuildTarget(h));
                                    }
                                    var supplied = Path.of("oak-supplied-" + resume + ".txt");
                                    if (ticks == 20 && !Files.exists(supplied)) {
                                        if (!h.hasSiteChest || h.placedSteps != start || logsInStore != 0
                                                || com.civitas.town.TownStorage.count(stock, "minecraft:oak_planks") != 0
                                                || com.civitas.town.TownStorage.insert(stock, new net.minecraft.world.item.ItemStack(
                                                net.minecraft.world.item.Items.OAK_LOG, 1)) != 0)
                                            throw new AssertionError("log fixture initial stock");
                                        Files.writeString(supplied, Integer.toString(start));
                                    }
                                    if (ticks > duration && (!Files.exists(supplied) || logsInStore != 0
                                            || h.placedSteps < start + (mixed || trunk ? 1 : 4)))
                                        throw new AssertionError("log delivery " + logsInStore + " steps=" + h.placedSteps);
                                }
                                if (Path.of("").toAbsolutePath().normalize().endsWith(Path.of("r179-wood", "game"))) {
                                    if (h.placedSteps < 34) throw new AssertionError("house rollback");
                                    if (ticks == 200 && !h.hasSiteChest) {
                                        if (com.civitas.town.TownStorage.count(stock, "minecraft:oak_planks") != 0
                                                || com.civitas.town.TownStorage.insert(stock, new net.minecraft.world.item.ItemStack(
                                                net.minecraft.world.item.Items.OAK_PLANKS, 32)) != 0)
                                            throw new AssertionError("wood fixture initial stock");
                                    }
                                    if (ticks > duration && (!h.hasSiteChest || h.placedSteps <= 34))
                                        throw new AssertionError("house did not resume " + h.hasSiteChest + " " + h.placedSteps);
                                }
                                Civitas.LOGGER.info("House supply status={} chest={} wood={} workers={}", h.status, h.hasSiteChest,
                                        com.civitas.town.TownStorage.count(stock, "minecraft:oak_planks"),
                                        town.aliveCitizens().stream().map(c -> c.activity).toList());
                            }
                            var file = Path.of("house-" + resume + ".txt");
                            if (returnCopy && (ticks == 300 || ticks > duration)) {
                                var boxes = com.civitas.town.TownStorage.warehouseContainers(server.overworld(), town);
                                var hut = huts.getFirst();
                                int iron = com.civitas.town.TownStorage.count(boxes, "minecraft:iron_ingot");
                                if (houses.getFirst().placedSteps < 34) throw new AssertionError("house rollback");
                                if (ticks == 300 && resumeReturn) {
                                    if (iron != 1) throw new AssertionError("duplicated iron pickup");
                                } else if (ticks == 300) {
                                    if (iron != 0 || hut.placedSteps != 57 || com.civitas.town.TownStorage.insert(boxes,
                                            new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.IRON_INGOT, 2)) != 0)
                                        throw new AssertionError("return copy initial state");
                                } else {
                                    var pos = com.civitas.town.TownStructures.targetFor(hut, hut.type().buildSteps(hut.level).get(57)).pos();
                                    if (iron != 1 || hut.placedSteps <= 57
                                            || !server.overworld().getBlockState(pos).is(net.minecraft.world.level.block.Blocks.STONECUTTER))
                                        throw new AssertionError("hut did not resume");
                                }
                                Civitas.LOGGER.info("Return test iron={} hut={} house={}", iron, hut.placedSteps, houses.getFirst().placedSteps);
                            }
                            if (production != null && doubleHome)
                                production.server(server.overworld(), town, ticks, duration);
                            if (pairCopy && doubleHome)
                                doubleChecks.checkFamily(server.overworld(), town, houses.getFirst(), ticks, duration, observeNight);
                            if (doubleHome && houses.size()==1 && Path.of("").toAbsolutePath().normalize().endsWith(Path.of("r200-fed", "game"))) {
                                var request = housingRequest.getAndSet(null);
                                if (request != null) supplyHousingRequest(server.overworld(),town,houses.getFirst(),request);
                            }
                            if (doubleHome && !houses.isEmpty() && (ticks == 20 || ticks % 1000 == 0 || ticks > duration)) {
                                var project = houses.getFirst();
                                var level = server.overworld();
                                var stock = com.civitas.town.TownStorage.warehouseContainers(level,town);
                                Civitas.LOGGER.info("Double {} steps={} chest={} siteBoards={} warehouseBoards={} warehouseLogs={} next={}",project.status,project.placedSteps,project.hasSiteChest,
                                        com.civitas.town.TownStorage.countSite(level,project,"minecraft:oak_planks"),
                                        com.civitas.town.TownStorage.count(stock,"minecraft:oak_planks"),com.civitas.town.TownStorage.count(stock,"minecraft:oak_log"),
                                        com.civitas.town.TownStructures.currentBuildTarget(project));
                                for (var c : town.aliveCitizens()) if(level.getEntity(c.entityId) instanceof com.civitas.entity.CitizenEntity e)
                                    Civitas.LOGGER.info("Timber {} at={} feet={} path={} pineBoards={} stock={} site={} spruce={} pine={} logs={} boards={} seedlings={} job={}",c.entityId,e.position(),level.getBlockState(e.blockPosition()),e.getNavigation().getTargetPos(),e.countItem("minecraft:spruce_planks"),com.civitas.town.TownStorage.count(stock,"minecraft:spruce_planks"),com.civitas.town.TownStorage.countSite(level,project,"minecraft:spruce_planks"),e.countItem("minecraft:spruce_log"),e.countItem("minecraft:spruce_sapling"),e.countItem("minecraft:oak_log"),
                                            e.countItem("minecraft:oak_planks"),e.countItem("minecraft:oak_sapling"),e.activity());
                            }
                            if (doubleHome) {
                                file = Path.of("double-home-" + resume + ".txt");
                                if (Files.exists(file) && approval == 0) {
                                    approveHouse = false;
                                    approval = 6;
                                }
                                var original = town.buildingList().stream().filter(b->b.typeId.getPath().equals("house")).findFirst().orElseThrow();
                                if (!original.isOperational() || !original.landPaid || original.ownerId == null
                                        || !original.ownerId.toString().equals("1e504845-da60-416d-8165-41126b473b44")
                                        || houses.stream().anyMatch(b->original.ownerId.equals(b.ownerId)))
                                    throw new AssertionError("double home ownership conflict");
                            }
                            if (approveHouse && approval == 0 && ticks >= 30) {
                                var home = town.proposalList().getFirst();
                                if (!houses.isEmpty() || !home.typeId.getPath().equals(doubleHome ? "house_double" : "house"))
                                    throw new AssertionError("unexpected residential offer");
                                pendingHouse = home.id;
                                landPrice = com.civitas.town.TownEconomy.landCost(home.type());
                                priorTreasury = town.treasuryYuan;
                                beforeSavings = town.aliveCitizens().stream().mapToLong(c -> c.savings).sum();
                                beforeWages = town.wageExpense;
                                approval = 1;
                            }
                            if (approval == 4 && !town.proposals.containsKey(pendingHouse)) {
                                long wages = town.wageExpense - beforeWages;
                                long paid = beforeSavings - town.aliveCitizens().stream().mapToLong(c -> c.savings).sum() + wages;
                                Civitas.LOGGER.info("Residential settlement paid={} credited={} wages={} houses={}", paid,
                                        town.treasuryYuan - priorTreasury + wages, wages, houses.size());
                                if (houses.isEmpty() && paid == 0 && town.treasuryYuan == priorTreasury) {
                                    approval = 5;
                                } else {
                                    if (houses.size() != 1 || !houses.getFirst().landPaid || houses.getFirst().ownerId == null
                                            || paid != landPrice || town.treasuryYuan - priorTreasury + wages != landPrice)
                                        throw new AssertionError("land settlement");
                                    Files.writeString(file, houses.getFirst().id.toString());
                                    approval = 5;
                                }
                            }
                            if (ticks % 200 == 0 || ticks > duration) Civitas.LOGGER.info("HOUSE gui={} balance={} homes={}",
                                    approval, town.treasuryYuan, houses.stream().map(b -> b.id + " " + b.placedSteps + "/" + b.totalSteps).toList());
                            if (ticks > duration || !approveHouse && ticks == 20) {
                                if (houses.size() != 1 || !houses.getFirst().landPaid || houses.getFirst().ownerId == null
                                        || !houses.getFirst().id.toString().equals(Files.readString(file).trim()))
                                    throw new AssertionError("house identity or approval " + approval);
                                var house = houses.getFirst();
                                if (doubleHome && ticks > duration && (approval != 6 || town.wageExpense != 14800
                                        || town.treasuryYuan != 0 || !house.ownerId.toString().equals("492ee4a5-fff2-4548-9a37-d5c23250e314")
                                        || town.aliveCitizens().stream().mapToLong(c->c.savings).sum() != 56288
                                        || town.proposalList().stream().anyMatch(p->p.typeId.getPath().equals("house_double"))))
                                    throw new AssertionError("double house settlement changed");
                                if (doubleHome && house.placedSteps > 142) {
                                    for(int index : new int[]{118,119,130,132,133,142}) {
                                        var cell = com.civitas.town.TownStructures.targetFor(house,house.type().buildSteps(house.level).get(index));
                                        if(!server.overworld().getBlockState(cell.pos()).is(cell.state().getBlock()))
                                            throw new AssertionError("missing double home component "+index);
                                    }
                                    Civitas.LOGGER.info("Double home beds, stone, timber and station verified");
                                }
                                if (doubleHome && house.placedSteps > 318) {
                                    var level = server.overworld();
                                    var steps = house.type().buildSteps(house.level);
                                    for (int i = 318; i < house.placedSteps; i++) {
                                        var cell = com.civitas.town.TownStructures.targetFor(house, steps.get(i));
                                        if (!com.civitas.town.TownStructures.equivalent(level.getBlockState(cell.pos()), cell.state()))
                                            throw new AssertionError("missing double roof step " + i + " " + cell.pos());
                                    }
                                    Civitas.LOGGER.info("Double roof checked through {}, access={}, homes={}, pending={} planner={}",
                                            house.placedSteps - 1, com.civitas.ai.mc.NewTownAccessSavedData.get(server).find(house.id),
                                            town.homeOccupancy(), town.proposalList().stream().map(p -> p.typeId).toList(), town.plannerStatus);
                                }
                                var nextHome = com.civitas.town.TownStructures.currentBuildTarget(house);
                                Civitas.LOGGER.info("House paid owner={} steps={} next={} wages={}", house.ownerId, house.placedSteps,
                                        nextHome == null ? "done" : nextHome.itemId(), town.wageExpense);
                            }
                        }
                        if (ironCopy && ticks == 30) ironGui = 1;
                        if (ironCopy && ironGui == 4) {
                            var stock = com.civitas.town.TownStorage.warehouseContainers(server.overworld(), town);
                            if (huts.getFirst().placedSteps != 57 || com.civitas.town.TownStorage.count(stock, "minecraft:raw_iron") != 0
                                    || com.civitas.town.TownStorage.insert(stock, new net.minecraft.world.item.ItemStack(
                                    net.minecraft.world.item.Items.RAW_IRON, 2)) != 0) throw new AssertionError("iron fixture setup");
                            ironGui = 5;
                        }
                        if ((ironCopy || ironResume) && (ticks > duration || ironResume && ticks == 20)) {
                            var hut = huts.getFirst();
                            var stock = com.civitas.town.TownStorage.warehouseContainers(server.overworld(), town);
                            var pos = com.civitas.town.TownStructures.targetFor(hut, hut.type().buildSteps(hut.level).get(57)).pos();
                            if (ironCopy && ironGui != 5 || com.civitas.town.TownStorage.count(stock, "minecraft:raw_iron") != 1
                                    || !server.overworld().getBlockState(pos).is(net.minecraft.world.level.block.Blocks.STONECUTTER))
                                throw new AssertionError("iron delivery gui=" + ironGui + " steps=" + hut.placedSteps);
                            Civitas.LOGGER.info("Iron verified raw=1 cutter={}", pos);
                        }
                        if ((cutterCopy || cutterResume) && (ticks == 20 || ticks == 200 || ticks > duration)) {
                            var stock = com.civitas.town.TownStorage.warehouseContainers(server.overworld(), town);
                            var hut = huts.getFirst();
                            int stone = com.civitas.town.TownStorage.count(stock, "minecraft:stone");
                            int iron = com.civitas.town.TownStorage.count(stock, "minecraft:iron_ingot");
                            if (cutterRetry && ticks <= 200) {
                                if (stone > 4 || iron > 2) throw new AssertionError("cutter stock grew");
                            } else if (cutterCopy && ticks <= 200) {
                                if (hut.placedSteps != 57 || iron != 0 || stone != (ticks == 20 ? 0 : 4))
                                    throw new AssertionError("partial recipe changed stock or progress");
                                var stack = ticks == 20 ? new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.STONE, 4)
                                        : new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.IRON_INGOT, 2);
                                if (com.civitas.town.TownStorage.insert(stock, stack) != 0) throw new AssertionError("fixture storage full");
                            } else {
                                var pos = com.civitas.town.TownStructures.targetFor(hut, hut.type().buildSteps(hut.level).get(57)).pos();
                                if (stone != 1 || iron != 1 || hut.placedSteps <= 57
                                        || !server.overworld().getBlockState(pos).is(net.minecraft.world.level.block.Blocks.STONECUTTER))
                                    throw new AssertionError("stonecutter settlement stone=" + stone + " iron=" + iron + " progress=" + hut.placedSteps);
                            }
                            Civitas.LOGGER.info("Cutter stock tick={} stone={} iron={} progress={}", ticks, stone, iron, hut.placedSteps);
                        }
                        if (stores.size() != 1 || !stores.getFirst().isOperational()
                                || (ticks > duration || !Files.exists(Path.of("expect-store-repair.txt"))) && com.civitas.ai.mc.NewTownAccessSavedData.get(server).find(stores.getFirst().id) != null)
                            throw new AssertionError("warehouse not ready");
                        if (approveHut && approval == 0 && ticks >= 30) {
                            var first = town.proposalList().getFirst();
                            if (!huts.isEmpty() || !first.typeId.getPath().endsWith("builder_hut"))
                                throw new AssertionError("unexpected hut proposal");
                            priorTreasury = town.treasuryYuan;
                            pendingHut = first.id;
                            untouchedHouse = town.proposals.values().stream().filter(p -> p.typeId.getPath().equals("house"))
                                    .findFirst().orElseThrow().id;
                            approval = 1;
                        }
                        if (approveHut && approval == 4 && !town.proposals.containsKey(pendingHut) && (replanHut || huts.size() == 1)) approval = 5;
                        if (ticks % 200 == 0 || ticks > duration)
                            Civitas.LOGGER.info("HUT gui={} sites={}", approval, huts.stream().map(b -> b.id + " " + b.status
                                    + " " + b.placedSteps + "/" + b.totalSteps + " chest=" + b.hasSiteChest
                                    + " tasks=" + b.buildTasks.size()).toList());
                        if (replanHut && ticks > duration) {
                            var changed = town.proposalList().getFirst();
                            if (approval < 5 || !huts.isEmpty() || town.treasuryYuan != priorTreasury
                                    || !town.proposals.containsKey(untouchedHouse) || !changed.typeId.getPath().endsWith("builder_hut")
                                    || changed.id.equals(pendingHut) || !com.civitas.town.TownStructures.gradeable(
                                            server.overworld(), changed.type(), changed.originX, changed.originZ, changed.facing))
                                throw new AssertionError("unsafe replan " + approval);
                            Civitas.LOGGER.info("Replanned {} -> {} x={} z={} treasury={}", pendingHut,
                                    changed.id, changed.originX, changed.originZ, town.treasuryYuan);
                        } else if (ticks > duration || !approveHut && ticks == 20) {
                            if (huts.size() != 1 || approveHut && (approval < 5 || !town.proposals.containsKey(untouchedHouse)))
                                throw new AssertionError("hut approval " + approval);
                            var file = Path.of("hut-" + resume + ".txt");
                            if (approveHut) Files.writeString(file, huts.getFirst().id.toString());
                            else if (!Files.readString(file).trim().equals(huts.getFirst().id.toString()))
                                throw new AssertionError("hut identity changed");
                            if (!approveHut && huts.getFirst().placedSteps < 11)
                                throw new AssertionError("hut lost first construction steps");
                            var hut = huts.getFirst();
                            var steps = hut.type().buildSteps(hut.level);
                            int stairs = 0;
                            int benches = 0;
                            for (int index = 0; index < hut.placedSteps; index++) {
                                var t = com.civitas.town.TownStructures.targetFor(hut, steps.get(index));
                                if (t != null && t.state().is(net.minecraft.world.level.block.Blocks.CRAFTING_TABLE)) {
                                    if (!server.overworld().getBlockState(t.pos()).is(net.minecraft.world.level.block.Blocks.CRAFTING_TABLE))
                                        throw new AssertionError("lost hut workbench " + t.pos());
                                    benches++;
                                }
                                if (t == null || !(t.state().getBlock() instanceof net.minecraft.world.level.block.StairBlock)) continue;
                                var state = server.overworld().getBlockState(t.pos());
                                if (!state.is(t.state().getBlock()))
                                    throw new AssertionError("hut stair missing " + index + " " + t.pos());
                                if (stairs++ == 0) Civitas.LOGGER.info("Hut stair {} {} {}", index, t.pos(), state);
                            }
                            for (var c : town.aliveCitizens())
                                if (server.overworld().getEntity(c.entityId) instanceof com.civitas.entity.CitizenEntity e)
                                    Civitas.LOGGER.info("Hut worker {} log={} coal={} sticks={} campfire={} job={} savings={}",e.getUUID(),
                                            e.countItem("minecraft:oak_log"),e.countItem("minecraft:charcoal"),e.countItem("minecraft:stick"),e.countItem("minecraft:campfire"),c.jobId,c.savings);
                            Civitas.LOGGER.info("Hut audit {} {}/{} jobs={} chest={} box={} proposals={} history={}", hut.status,hut.placedSteps,hut.totalSteps,
                                    town.aliveCitizens().stream().map(c->c.jobId).toList(), hut.hasSiteChest,
                                    com.civitas.town.TownStorage.siteContainer(server.overworld(),hut) != null,
                                    town.proposalList().stream().map(p->p.typeId).toList(),hut.history.stream().filter(h->"completed".equals(h.event)).count());
                            var nextHut = com.civitas.town.TownStructures.currentBuildTarget(hut);
                            Civitas.LOGGER.info("Hut verified stairs={} benches={} next={}", stairs, benches, nextHut == null ? "done" : nextHut.itemId());
                        }
                    }
                    if (approveWarehouse && approval == 4 && !town.proposals.containsKey(pendingWarehouse) && stores.size() == 1) approval = 5;
                    if (ticks % 100 == 0 || ticks > duration) Civitas.LOGGER.info("WAREHOUSE gui={} stores={}", approval,
                            stores.stream().map(b -> b.id + " " + b.status + " " + b.placedSteps + "/" + b.totalSteps
                                    + " chest=" + b.hasSiteChest + " tasks=" + b.buildTasks.size()).toList());
                    if (checkWarehouse && ticks == 20 && stores.size() == 1
                            && !stores.getFirst().id.toString().equals(Files.readString(Path.of("warehouse-" + resume + ".txt")).trim()))
                        throw new AssertionError("warehouse identity changed");
                    if (approveWarehouse && ticks > duration && stores.size() == 1)
                        Files.writeString(Path.of("warehouse-" + resume + ".txt"), stores.getFirst().id.toString());
                    if (warehouseStarted && (ticks == 20 || ticks > duration)) {
                        var store = stores.getFirst();
                        if (blastCopy && ticks == 20) {
                            var world = server.overworld();
                            var mob = net.minecraft.world.entity.EntityType.CREEPER.create(world);
                            var glass = net.minecraft.world.level.block.Blocks.GLASS;
                            var pane = store.type().buildSteps(store.level).stream()
                                    .filter(step -> step.state().is(net.minecraft.world.level.block.Blocks.GLASS_PANE))
                                    .findFirst().orElseThrow();
                            var window = com.civitas.town.TownStructures.targetFor(store, pane).pos();
                            var box = new BlockPos(store.siteChestX, store.siteChestY, store.siteChestZ);
                            if (!store.hasSiteChest || !(world.getBlockEntity(box) instanceof net.minecraft.world.Container))
                                throw new AssertionError("missing blast test chest");
                            var outside = window.above(40);
                            if (!world.isEmptyBlock(outside) || !world.setBlockAndUpdate(outside, glass.defaultBlockState()))
                                throw new AssertionError("outside setup");
                            for (var point : java.util.List.of(outside, window, box)) {
                                var before = world.getBlockState(point);
                                var entity = world.getBlockEntity(point);
                                world.explode(mob, point.getX()+0.5, point.getY()+0.5, point.getZ()+0.5,
                                        3F, net.minecraft.world.level.Level.ExplosionInteraction.MOB);
                                if (before.isAir() || (point.equals(outside) ? !world.isEmptyBlock(point)
                                        : !world.getBlockState(point).equals(before) || world.getBlockEntity(point) != entity))
                                    throw new AssertionError("creeper protection " + point);
                                Civitas.LOGGER.info("Blast checked {} {} -> {}", point, before, world.getBlockState(point));
                            }
                            var control = new BlockPos(store.originX + 3, store.originY + store.type().sizeY() - 1, store.originZ + 3);
                            if (!world.isEmptyBlock(control) || !world.setBlockAndUpdate(control, glass.defaultBlockState()))
                                throw new AssertionError("control setup");
                            world.explode(null, control.getX()+0.5, control.getY()+0.5, control.getZ()+0.5,
                                    1F, net.minecraft.world.level.Level.ExplosionInteraction.BLOCK);
                            if (!world.isEmptyBlock(control)) throw new AssertionError("other explosion was blocked");
                            Civitas.LOGGER.info("Non-creeper blast checked {}", control);
                        }
                        if (glassCopy || feltCopy) {
                            var material = feltCopy ? net.minecraft.world.level.block.Blocks.WHITE_WOOL
                                    : net.minecraft.world.level.block.Blocks.GLASS_PANE;
                            var steps = store.type().buildSteps(store.level);
                            int index = 0;
                            while (!steps.get(index).state().is(material)) index++;
                            var sample = com.civitas.town.TownStructures.targetFor(store, steps.get(index)).pos();
                            if (ticks == 20 && store.placedSteps < index) store.placedSteps = index;
                            if ((feltMeal || compostStock) && ticks == 20) {
                                if (store.placedSteps != index + 1 || temporaryStock(server.overworld(), town, store,
                                        "minecraft:bone_meal") != 0) throw new AssertionError("expected stalled red felt");
                                var box = com.civitas.town.TownStorage.siteContainer(server.overworld(), store);
                                int slot = 0;
                                while (slot < box.getContainerSize() && !box.getItem(slot).isEmpty()) slot++;
                                if (slot == box.getContainerSize()) throw new AssertionError("no empty slot");
                                box.setItem(slot, compostStock ? new net.minecraft.world.item.ItemStack(Items.OAK_SAPLING, 32)
                                        : Items.BONE_MEAL.getDefaultInstance());
                                box.setChanged();
                            }
                            if ((feltMeal || compostCopy) && ticks > duration) {
                                var next = com.civitas.town.TownStructures.targetFor(store, steps.get(index + 1));
                                if (store.placedSteps <= index + 1 || !server.overworld().getBlockState(next.pos())
                                        .is(net.minecraft.world.level.block.Blocks.RED_WOOL)
                                        || temporaryStock(server.overworld(), town, store, "minecraft:bone_meal") != 0)
                                    throw new AssertionError("red felt recovery");
                                if (compostCopy && com.civitas.town.SitePlots.countWorkBlocks(server.overworld(), store,
                                        net.minecraft.world.level.block.Blocks.COMPOSTER, 6) != 1)
                                    throw new AssertionError("expected one composter");
                            }
                            Civitas.LOGGER.info("Material fixture {} target={} placed={} block={}", material, index,
                                    store.placedSteps, server.overworld().getBlockState(sample));
                            if (ticks > duration && (store.placedSteps <= index || !server.overworld().getBlockState(sample).is(material)))
                                throw new AssertionError("not placed " + material);
                        }
                        if (store.isOperational()) {
                            var local = com.civitas.town.TownStorage.containersOf(server.overworld(), store);
                            var shared = com.civitas.town.TownStorage.warehouseContainers(server.overworld(), town);
                            boolean access = com.civitas.ai.mc.NewTownAccessSavedData.get(server).find(store.id) != null;
                            if (store.placedSteps != store.totalSteps || local.isEmpty() || !shared.containsAll(local))
                                throw new AssertionError("warehouse not connected to storage");
                            Civitas.LOGGER.info("Warehouse operational containers={} access={} proposals={}", local.size(),
                                    access, town.proposals.values().stream().map(p -> p.typeId.toString()).toList());
                        } else if (store.placedSteps < 70 || !com.civitas.town.TownStorage.foundationDepot(server.overworld(), store)
                                || com.civitas.town.SitePlots.countWorkBlocks(server.overworld(), store,
                                net.minecraft.world.level.block.Blocks.CRAFTING_TABLE, 6) != 1)
                            throw new AssertionError("warehouse equipment or progress");
                        var next = com.civitas.town.TownStructures.currentBuildTarget(store);
                        if (checkStone) {
                            if (store.placedSteps > 121) {
                                var soil = com.civitas.town.TownStructures.targetFor(store, store.type().buildSteps(store.level).get(121));
                                var actual = server.overworld().getBlockState(soil.pos());
                                if (!soil.state().is(net.minecraft.world.level.block.Blocks.GRASS_BLOCK)
                                        || !com.civitas.town.TownStructures.equivalent(actual, soil.state()))
                                    throw new AssertionError("lost warehouse soil");
                                Civitas.LOGGER.info("Warehouse soil {} {}", soil.pos(), actual);
                            }
                            if (store.placedSteps < 97) throw new AssertionError("warehouse rollback");
                            int smooth = 0;
                            var steps = store.type().buildSteps(store.level);
                            int spruce = 0, windows = 0, felt = 0, redFelt = 0;
                            int chests = 0, barrels = 0;
                            if (ticks == 20) repairStart = store.placedSteps;
                            if (store.placedSteps < repairStart) throw new AssertionError("warehouse prefix shrank");
                            for (int i = 0; i < store.placedSteps; i++) {
                                var t = com.civitas.town.TownStructures.targetFor(store, steps.get(i));
                                if (t != null && !t.state().isAir() && server.overworld().getBlockState(t.pos()).isAir()) {
                                    Civitas.LOGGER.info("Warehouse vacancy {} {} {}", i, t.pos(), t.itemId());
                                    if (ticks == 20 && Files.exists(Path.of("expect-store-repair.txt"))
                                            && (i == 684 || i == 404 || i == 970)) continue;
                                    if (repairWarehouse && ticks == 20) continue;
                                    throw new AssertionError("warehouse vacancy " + i);
                                }
                                if (t != null && (t.state().is(net.minecraft.world.level.block.Blocks.GLASS_PANE)
                                        || t.state().is(net.minecraft.world.level.block.Blocks.RED_WOOL)
                                        || t.state().is(net.minecraft.world.level.block.Blocks.WHITE_WOOL))) {
                                    if (!server.overworld().getBlockState(t.pos()).is(t.state().getBlock()))
                                        throw new AssertionError("lost window or felt " + i);
                                    if (t.state().is(net.minecraft.world.level.block.Blocks.GLASS_PANE)) windows++;
                                    else if (t.state().is(net.minecraft.world.level.block.Blocks.RED_WOOL)) redFelt++;
                                    else felt++;
                                }
                                if (t != null && (t.state().is(net.minecraft.world.level.block.Blocks.CHEST)
                                        || t.state().is(net.minecraft.world.level.block.Blocks.BARREL))) {
                                    if (!server.overworld().getBlockState(t.pos()).is(t.state().getBlock())
                                            || !(server.overworld().getBlockEntity(t.pos()) instanceof net.minecraft.world.Container))
                                        throw new AssertionError("lost storage container " + i + " " + t.pos());
                                    if (t.state().is(net.minecraft.world.level.block.Blocks.CHEST)) chests++;
                                    else barrels++;
                                }
                                if (t != null && t.state().is(net.minecraft.world.level.block.Blocks.SPRUCE_LOG)) {
                                    if (!server.overworld().getBlockState(t.pos()).is(t.state().getBlock()))
                                        throw new AssertionError("lost warehouse spruce log " + i);
                                    spruce++;
                                }
                                if (t == null || !t.state().is(net.minecraft.world.level.block.Blocks.SMOOTH_STONE)) continue;
                                if (!server.overworld().getBlockState(t.pos()).is(t.state().getBlock()))
                                    throw new AssertionError("lost smooth stone " + i);
                                smooth++;
                            }
                            Civitas.LOGGER.info("Warehouse smooth stone verified {}", smooth);
                            Civitas.LOGGER.info("Warehouse spruce logs verified {}", spruce);
                            Civitas.LOGGER.info("Warehouse containers verified chests={} barrels={}", chests, barrels);
                            Civitas.LOGGER.info("Warehouse verified windows={} white={} red={}", windows, felt, redFelt);
                            if (smooth == 0) throw new AssertionError("no smooth stone");
                        }
                        Civitas.LOGGER.info("Warehouse next {} mspt={}", next == null ? "done" : next.itemId(),
                                server.getAverageTickTimeNanos() / 1e6);
                    }
                    if (ticks > duration && (stores.size() != 1 || approveWarehouse && approval < 5))
                        throw new AssertionError("warehouse approval " + approval);
                }
            } else if (depotCheck) {
                var level = server.overworld();
                if (ticks % 100 == 0) Civitas.LOGGER.info("KIT {} {} tasks={} outside={}", hall.typeId, hall.status,
                        hall.buildTasks.size(), com.civitas.town.SitePlots.outsideEntrance(hall));
                int tables = com.civitas.town.SitePlots.countWorkBlocks(level, hall,
                        net.minecraft.world.level.block.Blocks.CRAFTING_TABLE, 6);
                if (tables != 1 || !hall.hasSiteChest || !placed.equals(new BlockPos(hall.siteChestX, hall.siteChestY, hall.siteChestZ)))
                    throw new AssertionError("equipment tables=" + tables + " chest=" + hall.hasSiteChest
                            + " at " + hall.siteChestX + "," + hall.siteChestY + "," + hall.siteChestZ + " expected=" + placed);
                if (ticks == 20 || ticks == duration) {
                    var box = com.civitas.town.TownStorage.siteContainer(level, hall);
                    if (box == null) throw new AssertionError("missing container");
                    for (String material : java.util.List.of("cobblestone", "oak_log", "oak_planks", "scaffolding", "spruce_planks", "spruce_slab"))
                        Civitas.LOGGER.info("STOCK {} {} total={}", ticks, material,
                                com.civitas.town.TownStorage.countSite(level, hall, "minecraft:" + material));
                    for (var record : town.aliveCitizens()) {
                        if (level.getEntity(record.entityId) instanceof com.civitas.entity.CitizenEntity worker)
                            Civitas.LOGGER.info("MINING {} hand={} wear={} cobble={} leather={} paper={} birch={}", worker.getUUID(),
                                    worker.getMainHandItem(), worker.getMainHandItem().getDamageValue(),
                                    worker.countItem("minecraft:cobblestone"), worker.countItem("minecraft:leather"),
                                    worker.countItem("minecraft:paper"), worker.countItem("minecraft:birch_log"));
                    }
                }
                if (waitWool) {
                    int logs = temporaryStock(level, town, hall, "minecraft:oak_log");
                    if (initialLogs < 0) initialLogs = logs;
                    if (logs != initialLogs || hall.placedSteps != initial
                            || temporaryStock(level,town,hall,"minecraft:red_wool") != 0
                            || !"minecraft:red_wool".equals(com.civitas.town.TownStructures.currentBuildTarget(hall).itemId()))
                        throw new AssertionError("wool wait changed stock/progress");
                    if (ticks == duration) Civitas.LOGGER.info("Wool wait logs={} steps={}", logs, initial);
                }
                if (waitLectern) {
                    int logs = town.aliveCitizens().stream().mapToInt(c ->
                            ((com.civitas.entity.CitizenEntity)level.getEntity(c.entityId)).countItem("minecraft:oak_log")).sum();
                    if (initialLogs < 0) initialLogs = logs;
                    if (logs != initialLogs || hall.placedSteps != initial ||
                            !"minecraft:lectern".equals(com.civitas.town.TownStructures.currentBuildTarget(hall).itemId()))
                        throw new AssertionError("lectern wait changed stock/progress");
                }
                if (pauseKiln || resumeKiln) {
                    var pos = com.civitas.town.TownStructures.targetFor(hall, hall.type().buildSteps(hall.level).get(349)).pos();
                    var kiln = (net.minecraft.world.level.block.entity.FurnaceBlockEntity) level.getBlockEntity(pos);
                    var tag = ((net.neoforged.neoforge.common.extensions.IBlockEntityExtension) kiln).getPersistentData();
                    boolean burning = tag.hasUUID("civitas_charcoal_site") && tag.getUUID("civitas_charcoal_site").equals(hall.id)
                            && kiln.getItem(0).is(Items.OAK_LOG) && kiln.getItem(1).isEmpty() && kiln.getItem(2).isEmpty()
                            && level.getBlockState(pos).getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.LIT);
                    if (resumeKiln && !burning) throw new AssertionError("lost active kiln");
                    if (pauseKiln && !burning && ticks > duration) throw new AssertionError("no active kiln");
                    if (burning) {
                        Civitas.LOGGER.info("KILN {} {} tick={}", pauseKiln ? "pause" : "restored", pos, ticks);
                        resumeKiln = false;
                        if (pauseKiln) duration = ticks - 1;
                    }
                }
                if (ticks > duration && !accessNegative && !accessSave && !accessResume
                        && (!com.civitas.town.TownStorage.foundationDepot(level, hall)
                        || !waitWool && !waitLectern && !pauseKiln && hall.placedSteps <= initial))
                    throw new AssertionError("equipment/progress tables=" + tables + " " + status);
            }
            if (ticks % 100 == 0) Civitas.LOGGER.info("LOOP {} {} chest={} tasks={}", ticks, status, hall.hasSiteChest,
                    town.aliveCitizens().stream().map(c -> {
                        var entity = server.overworld().getEntity(c.entityId);
                        return c.activity + "/" + (entity instanceof com.civitas.entity.CitizenEntity e ? e.activity() : "-")
                                + "@" + (entity == null ? "missing" : entity.blockPosition().toShortString());
                    }).toList());
            if (ticks % 100 == 0) {
                var task = com.civitas.town.TownStructures.currentBuildTarget(hall);
                if (task != null) Civitas.LOGGER.info("NEXT {} {} {} current={} mspt={}", task.itemId(), task.pos(), task.state(),
                        server.overworld().getBlockState(task.pos()), server.getAverageTickTimeNanos() / 1e6);
                if (creativeCopy && task != null && ticks % 500 == 0) {
                    for (var c : town.aliveCitizens()) {
                        if (server.overworld().getEntity(c.entityId) instanceof com.civitas.entity.CitizenEntity worker)
                            Civitas.LOGGER.info("CARGO {} {} {}", c.activity, task.itemId(), worker.inventory());
                    }
                }
                for (var record : town.aliveCitizens()) {
                    if (record.activity.contains("整地") && !record.activity.startsWith("配合")
                            && server.overworld().getEntity(record.entityId) instanceof com.civitas.entity.CitizenEntity worker)
                        survey(server.overworld(), town, town.buildingList().stream().filter(b -> b.status.underWorks())
                                .findFirst().orElse(hall), worker);
                }
            }
            if (resume == null && ticks > 2400) {
                Files.writeString(Path.of("loop-" + run + ".txt"), town.id + " " + hall.id);
                if (!rejected) throw new AssertionError("duplicate charter not refused");
                finish("PASS SURVIVAL STOP restart fixture ready " + run + " " + status);
            } else if (resume != null && ticks > duration) {
                if (accessSave) throw new AssertionError("access boundary timeout " + hall.placedSteps);
                if (accessResume) throw new AssertionError("access resume timeout " + hall.placedSteps);
                if (watch != null && (!server.overworld().isLoaded(watch) || server.overworld().getBlockState(watch).is(BlockTags.LOGS)))
                    throw new AssertionError("trunk still present " + watch);
                if (!status.startsWith(Files.readString(Path.of("loop-" + resume + ".txt")))) throw new AssertionError("identity");
                if (accessNegative) {
                    finish("PASS SURVIVAL ACCESS NEGATIVE " + resume + " " + status);
                    return;
                }
                finish((creativeCopy ? "PASS CREATIVE COPY " : "PASS SURVIVAL RESTART ") + resume + " " + status);
            }
        } catch (Throwable t) {
            finish("FAIL SURVIVAL " + t);
        } finally {
            if (finished && startedAt != 0) {
                server.tickRateManager().setTickRate(20);
                Civitas.LOGGER.info("TEST RATE target={} actual={} restored={}", testRate,
                        (ticks - rateStart) * 1e9 / (System.nanoTime() - startedAt), server.tickRateManager().tickrate());
            }
        }
    }

    private void serverPre(ServerTickEvent.Pre event) {
        var server = event.getServer();
        if (!nestedCopy || finished || resume == null || ticks != 0 || negativePrepared
                || !world.equals(server.getWorldData().getLevelName())
                || server.getPlayerList().getPlayers().isEmpty()) return;
        try {
            Path path = Path.of("watch-" + resume + ".txt");
            if (!Files.exists(path)) return;
            String[] xyz = Files.readString(path).trim().split(" ");
            if (xyz.length < 12 || !xyz[11].equals("accessnegative")) return;
            var player = server.getPlayerList().getPlayers().getFirst();
            var town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
            if (town == null || town.buildingList().isEmpty()) return;
            negativeAccess(server, town, town.buildingList().getFirst());
        } catch (Throwable t) {
            finish("FAIL SURVIVAL " + t);
        }
    }

    private int temporaryStock(net.minecraft.server.level.ServerLevel level,
                               com.civitas.town.Town town,
                               com.civitas.town.BuildingInstance hall, String item) {
        int stock = com.civitas.town.TownStorage.countSite(level, hall, item);
        for (var record : town.aliveCitizens()) {
            if (level.getEntity(record.entityId) instanceof com.civitas.entity.CitizenEntity worker)
                stock += worker.countItem(item);
        }
        return stock;
    }

    private int worldAccessBlocks(net.minecraft.server.level.ServerLevel level,
                                  java.util.List<BlockPos> cells, String item) {
        var id = net.minecraft.resources.ResourceLocation.parse(item);
        var block = net.minecraft.core.registries.BuiltInRegistries.BLOCK.get(id);
        int count = 0;
        for (BlockPos cell : cells)
            if (level.getBlockState(cell).is(block)) count++;
        return count;
    }

    private void captureAccessBoundary(net.minecraft.server.level.ServerLevel level,
                                       com.civitas.town.Town town,
                                       com.civitas.town.BuildingInstance hall) throws java.io.IOException {
        var server = level == null ? null : level.getServer();
        if (server == null) return;
        var saved = com.civitas.ai.mc.NewTownAccessSavedData.get(server).find(hall.id);
        var task = com.civitas.town.TownStructures.currentBuildTarget(hall);
        if (saved == null || task == null || saved.planned().isEmpty()
                || saved.owned().size() != saved.planned().size()
                || !task.pos().equals(saved.target())
                || com.civitas.town.TownStructures.equivalent(level.getBlockState(saved.target()), task.state())) {
            return;
        }
        if (new java.util.HashSet<>(saved.owned()).size() != saved.owned().size()
                || saved.owned().size() != new java.util.HashSet<>(saved.planned()).size()
                || !saved.planned().containsAll(saved.owned())) {
            throw new AssertionError("duplicate access ownership " + saved.owned());
        }
        if (com.civitas.ai.mc.NewTownAccessSavedData.get(server).entries().size() != 1)
            throw new AssertionError("duplicate access entries");
        int placed = worldAccessBlocks(level, saved.owned(), saved.itemId());
        if (placed != saved.owned().size())
            throw new AssertionError("access boundary blocks " + placed + "/" + saved.owned().size());
        int stock = temporaryStock(level, town, hall, saved.itemId());
        int balance = stock + placed;
        String marker = String.join(" ", hall.id.toString(),
                Integer.toString(saved.target().getX()), Integer.toString(saved.target().getY()),
                Integer.toString(saved.target().getZ()),
                Integer.toString(saved.baseStand().getX()), Integer.toString(saved.baseStand().getY()),
                Integer.toString(saved.baseStand().getZ()),
                saved.itemId(), Integer.toString(saved.planned().size()),
                Integer.toString(saved.owned().size()), Integer.toString(balance));
        Files.writeString(Path.of("access-boundary-" + resume + ".txt"), marker);
        Civitas.LOGGER.info("ACCESSBOUNDARY {} owned={} stock={} balance={} steps={}",
                saved.target(), saved.owned(), stock, balance, hall.placedSteps);
        server.tickRateManager().setTickRate(1);
        stop = 100;
        finish("PASS SURVIVAL ACCESS BOUNDARY " + resume + " steps=" + hall.placedSteps
                + " owned=" + saved.owned().size() + " balance=" + balance);
        accessSave = false;
    }

    private void captureAccessResume(net.minecraft.server.MinecraftServer server,
                                     com.civitas.town.Town town,
                                     com.civitas.town.BuildingInstance hall) throws java.io.IOException {
        Path marker = Path.of("access-boundary-" + resume + ".txt");
        if (!Files.exists(marker)) throw new AssertionError("missing access boundary marker");
        String[] p = Files.readString(marker).trim().split(" ");
        if (p.length != 11 || !p[0].equals(hall.id.toString()))
            throw new AssertionError("bad access marker " + Files.readString(marker));
        BlockPos target = new BlockPos(Integer.parseInt(p[1]), Integer.parseInt(p[2]), Integer.parseInt(p[3]));
        BlockPos base = new BlockPos(Integer.parseInt(p[4]), Integer.parseInt(p[5]), Integer.parseInt(p[6]));
        String item = p[7];
        int planned = Integer.parseInt(p[8]), owned = Integer.parseInt(p[9]), balance = Integer.parseInt(p[10]);
        var saved = com.civitas.ai.mc.NewTownAccessSavedData.get(server).find(hall.id);
        if (saved == null) throw new AssertionError("temporary access not restored after reopen");
        if (!saved.target().equals(target) || !saved.baseStand().equals(base)
                || !saved.itemId().equals(item) || saved.planned().size() != planned
                || saved.owned().size() != owned) {
            throw new AssertionError("restored access identity " + saved);
        }
        var level = server.overworld();
        int inWorld = worldAccessBlocks(level, saved.planned(), item);
        int stock = temporaryStock(level, town, hall, item);
        if (inWorld != owned || stock + inWorld != balance)
            throw new AssertionError("restored access conservation inWorld=" + inWorld
                    + " stock=" + stock + " balance=" + balance);
        accessItem = item;
        accessCells = java.util.List.copyOf(saved.planned());
        accessBalance = balance;
        Civitas.LOGGER.info("ACCESSRESUMED target={} owned={}/{} stock={} balance={}",
                target, saved.owned().size(), saved.planned().size(), stock, balance);
    }

    private void verifyAccessCleaned(net.minecraft.server.MinecraftServer server,
                                     com.civitas.town.Town town,
                                     com.civitas.town.BuildingInstance hall) throws java.io.IOException {
        var level = server.overworld();
        if (com.civitas.ai.mc.NewTownAccessSavedData.get(server).find(hall.id) != null)
            throw new AssertionError("temporary access record remained");
        for (BlockPos cell : accessCells) {
            if (!level.getBlockState(cell).isAir())
                throw new AssertionError("temporary block remained at " + cell
                        + " state=" + level.getBlockState(cell));
        }
        int stock = temporaryStock(level, town, hall, accessItem);
        if (stock != accessBalance)
            throw new AssertionError("temporary material not returned " + stock + "/" + accessBalance);
        Civitas.LOGGER.info("ACCESSFINAL targetCells={} item={} stock={} balance={} steps={}",
                accessCells, accessItem, stock, accessBalance, hall.placedSteps);
    }

    private void negativeAccess(net.minecraft.server.MinecraftServer server,
                                com.civitas.town.Town town,
                                com.civitas.town.BuildingInstance hall) {
        var level = server.overworld();
        var containers = com.civitas.town.TownStorage.siteContainers(level, hall);
        if (!negativePrepared) {
            for (String item : java.util.List.of("minecraft:cobblestone", "minecraft:dirt")) {
                for (var record : town.aliveCitizens()) {
                    if (level.getEntity(record.entityId) instanceof com.civitas.entity.CitizenEntity worker) {
                        int count = worker.countItem(item);
                        if (count > 0) worker.removeItem(item, count);
                    }
                }
                com.civitas.town.TownStorage.extract(containers, item, Integer.MAX_VALUE);
            }
            if (com.civitas.ai.mc.NewTownAccessSavedData.get(server).find(hall.id) != null)
                throw new AssertionError("negative fixture already has temporary access");
            if (temporaryStock(level, town, hall, "minecraft:cobblestone") != 0
                    || temporaryStock(level, town, hall, "minecraft:dirt") != 0) {
                throw new AssertionError("negative fixture still has temporary material");
            }
            negativeInitial = hall.placedSteps;
            negativeBlocks = negativeSnapshot(level, hall);
            negativePrepared = true;
            Civitas.LOGGER.info("ACCESSNEGATIVE prepared steps={} cobble=0 dirt=0 baseline={}",
                    negativeInitial, negativeBlocks.size());
            return;
        }
        if (hall.placedSteps != negativeInitial)
            throw new AssertionError("no-material access advanced " + hall.placedSteps + "/" + negativeInitial);
        if (com.civitas.ai.mc.NewTownAccessSavedData.get(server).find(hall.id) != null)
            throw new AssertionError("no-material access claimed blocks");
        int cobble = temporaryStock(level, town, hall, "minecraft:cobblestone");
        int dirt = temporaryStock(level, town, hall, "minecraft:dirt");
        if (cobble != 0 || dirt != 0)
            throw new AssertionError("no-material access gained stock " + cobble + "/" + dirt);
        java.util.Set<BlockPos> now = negativeSnapshot(level, hall);
        if (!now.equals(negativeBlocks))
            throw new AssertionError("no-material access changed blocks " + now);
    }

    private java.util.Set<BlockPos> negativeSnapshot(net.minecraft.server.level.ServerLevel level,
                                                       com.civitas.town.BuildingInstance hall) {
        java.util.Set<BlockPos> found = new java.util.HashSet<>();
        int[] footprint = hall.footprint();
        int maxX = hall.originX + footprint[0] - 1;
        int maxY = hall.originY + hall.type().sizeY() - 1;
        int maxZ = hall.originZ + footprint[1] - 1;
        for (BlockPos pos : BlockPos.betweenClosed(hall.originX, hall.originY, hall.originZ,
                maxX, maxY, maxZ)) {
            var state = level.getBlockState(pos);
            if (state.is(net.minecraft.world.level.block.Blocks.COBBLESTONE)
                    || state.is(net.minecraft.world.level.block.Blocks.DIRT))
                found.add(pos.immutable());
        }
        return java.util.Set.copyOf(found);
    }

    // Sample the same site survey used by the live worker, without changing the site.
    private void survey(net.minecraft.server.level.ServerLevel level, com.civitas.town.Town town,
                        com.civitas.town.BuildingInstance hall,
                        com.civitas.entity.CitizenEntity worker) throws Exception {
        var survey = Class.forName("com.civitas.ai.mc.NewTownLive$Survey");
        var of = survey.getDeclaredMethod("of", net.minecraft.server.level.ServerLevel.class,
                com.civitas.town.Town.class, com.civitas.town.BuildingInstance.class, BlockPos.class,
                com.civitas.entity.CitizenEntity.class);
        of.setAccessible(true);
        var result = of.invoke(null, level, town, hall, worker.blockPosition(), worker);
        var clutter = survey.getDeclaredMethod("clutter");
        clutter.setAccessible(true);
        var target = (com.civitas.ai.mc.NewTownBrain.Pos) clutter.invoke(result);
        if (target == null) {
            Civitas.LOGGER.info("LEVEL {}", result);
            return;
        }
        var pos = new BlockPos(target.x(), target.y(), target.z());
        Civitas.LOGGER.info("LEVEL worker={} target={} block={} reachable={} cargo={}",
                worker.blockPosition(), pos, level.getBlockState(pos),
                com.civitas.entity.CitizenBlocks.inReach(worker, pos), worker.carriedSummary());
    }

    private BlockPos rock, wrong, repair;
    private void quarry(net.minecraft.server.level.ServerLevel level, com.civitas.town.Town town,
                        com.civitas.town.BuildingInstance hall) throws java.io.IOException {
        var workers = town.aliveCitizens().stream().map(c -> (com.civitas.entity.CitizenEntity)level.getEntity(c.entityId)).toList();
        var marker = Path.of("quarry-" + resume + ".txt");
        if (Files.exists(marker)) {
            var owner = workers.stream().filter(w -> w.getMainHandItem().is(Items.WOODEN_PICKAXE)).findFirst().orElseThrow();
            if (!Files.readString(marker).equals(owner.getStringUUID()) || owner.getMainHandItem().getDamageValue() != 1
                    || !level.getBlockState(new BlockPos(129, 70, 169)).is(net.minecraft.world.level.block.Blocks.COBBLESTONE))
                throw new AssertionError("quarry resume");
            finish("PASS SURVIVAL QUARRY RESTORED " + owner.getStringUUID() + " wear=1");
            return;
        }
        var chest = com.civitas.town.TownStorage.siteContainer(level, hall);
        if (ticks == 20) {
            hall.placedSteps = 238;
            repair = com.civitas.town.TownStructures.currentBuildTarget(hall).pos();
            if (!level.getBlockState(repair).is(net.minecraft.world.level.block.Blocks.COBBLESTONE))
                throw new AssertionError("fixture step " + repair);
            level.removeBlock(repair, false);
            chest.clearContent();
            for (var w : workers) {
                w.inventory().clearContent();
                w.setMainHandItem(net.minecraft.world.item.ItemStack.EMPTY);
                w.setMainHandItem(net.minecraft.world.item.ItemStack.EMPTY);
                w.addItem(new net.minecraft.world.item.ItemStack(Items.OAK_LOG, 2));
            }
            rock = new BlockPos(131, 70, 180);
            wrong = rock.east();
            level.setBlockAndUpdate(rock, net.minecraft.world.level.block.Blocks.STONE.defaultBlockState());
            level.setBlockAndUpdate(wrong, net.minecraft.world.level.block.Blocks.ANDESITE.defaultBlockState());
            level.removeBlock(rock.above(), false);
            level.removeBlock(wrong.above(), false);
        }
        int wear = workers.stream().mapToInt(w -> w.getMainHandItem().getDamageValue()).sum();
        int mined = chest.countItem(Items.COBBLESTONE) + workers.stream().mapToInt(w -> w.countItem("minecraft:cobblestone")).sum();
        boolean built = level.getBlockState(repair).is(net.minecraft.world.level.block.Blocks.COBBLESTONE);
        if (!level.getBlockState(wrong).is(net.minecraft.world.level.block.Blocks.ANDESITE)
                || wear != mined + (built ? 1 : 0)) throw new AssertionError("wear=" + wear + " stock=" + mined);
        if (ticks % 100 == 0) Civitas.LOGGER.info("QUARRY {} wear={} tasks={}", ticks, wear, town.aliveCitizens().stream().map(c -> c.activity).toList());
        if (built && wear == 1) {
            int wood = workers.stream().mapToInt(w -> 4 * w.countItem("minecraft:oak_log") + w.countItem("minecraft:oak_planks")).sum();
            int sticks = workers.stream().mapToInt(w -> w.countItem("minecraft:stick")).sum();
            if (wood != 19 || sticks != 2 || workers.stream().filter(w -> w.getMainHandItem().is(Items.WOODEN_PICKAXE)).count() != 1)
                throw new AssertionError("tool bill " + wood + "/" + sticks);
            Files.writeString(marker, workers.stream().filter(w -> w.getMainHandItem().is(Items.WOODEN_PICKAXE)).findFirst().orElseThrow().getStringUUID());
            stop = 60;
            finish("PASS SURVIVAL QUARRY repair=" + repair + " wear=1 stock=0 andesite intact wood=19 sticks=2 localStone=" + level.isEmptyBlock(rock));
        }
        else if (ticks > 900) throw new AssertionError("quarry timeout " + wear);
    }

    private void supplyHousingRequest(net.minecraft.server.level.ServerLevel level, com.civitas.town.Town town,
                                      com.civitas.town.BuildingInstance house, HousingRequest request) throws java.io.IOException {
        var target = com.civitas.town.TownStructures.currentBuildTarget(house);
        String item = "minecraft:" + request.path();
        if (target == null || !item.equals(target.itemId())) return;
        String key = switch (request.path()) {
            case "red_bed" -> "bed";
            case "spruce_log" -> "pine";
            default -> request.path();
        };
        var receipt = Path.of("request-"+key+"-"+house.id+"-"+house.placedSteps+".txt");
        if (Files.exists(receipt) || com.civitas.town.TownStorage.count(
                com.civitas.town.TownStorage.siteAndWarehouse(level,town,house),item)>0) return;
        var material = switch (request.path()) {
            case "red_bed" -> Items.RED_BED;
            case "spruce_log" -> Items.SPRUCE_LOG;
            case "oak_log" -> Items.OAK_LOG;
            case "lectern" -> Items.LECTERN;
            case "flowering_azalea_leaves" -> Items.FLOWERING_AZALEA_LEAVES;
            case "polished_deepslate" -> Items.POLISHED_DEEPSLATE;
            default -> null;
        };
        if (material == null) return;
        if (com.civitas.town.TownStorage.insert(com.civitas.town.TownStorage.warehouseContainers(level,town),
                new net.minecraft.world.item.ItemStack(material,request.amount()))!=0) throw new AssertionError("housing supply");
        Files.writeString(receipt,Integer.toString(request.amount()));
        Civitas.LOGGER.info("Mayor delivered {} x{} step={}",item,request.amount(),house.placedSteps);
    }

    private void finish(String result) {
        try {
            Files.writeString(Path.of("result-" + run + ".txt"), result);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        finished = true;
    }
}
