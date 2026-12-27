package com.civitas;

import com.civitas.data.BuildingType;
import com.civitas.data.CivitasData;
import com.civitas.entity.CitizenEntity;
import com.civitas.town.BuildingInstance;
import com.civitas.town.BuildingStatus;
import com.civitas.town.CitizenGathering;
import com.civitas.town.CitizenHappiness;
import com.civitas.town.CitizenMigration;
import com.civitas.town.CitizenRecord;
import com.civitas.town.CitizenRelations;
import com.civitas.town.SitePlots;
import com.civitas.town.Town;
import com.civitas.town.TownManager;
import com.civitas.town.TownSavedData;
import com.civitas.town.TownStorage;
import com.civitas.town.TownStructures;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.monster.Enemy;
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
import net.neoforged.neoforge.client.event.ClientChatReceivedEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * R104 isolated NEW smoke: idle citizens walk to a real market and gather,
 * working/sleeping citizens stay put, and save/reload keeps scores.
 */
@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class CitizenGatheringSmoke {
    private final String run = System.getProperty("civitas.smoke");
    private final String resume = System.getProperty("civitas.resume");
    private final String world = "CitizenGatheringAi-" + (resume == null ? run : resume);
    private boolean started;
    private boolean finished;
    private int ticks;
    private volatile int socialStep;
    private int clicked;
    private volatile int gatheringStep;
    private int beforeJoin;
    private int phase;
    private int phaseTick;
    private final StringBuilder trace = new StringBuilder();
    private final List<String> chat = new CopyOnWriteArrayList<>();
    private Town town;
    private BuildingInstance house;
    private BuildingInstance market;
    private BuildingInstance warehouse;
    private UUID leftId;
    private UUID rightId;
    private UUID workerId;
    private UUID sleeperId;
    private boolean restartCommandsSent;
    private final boolean competition = "gather-work".equals(System.getProperty("civitas.smokeScenario"));
    private int samples, busySamples, idleSamples, assignedSamples, maxGuests, assignedBusy, merchantSamples;
    private BuildingInstance hall;

    public CitizenGatheringSmoke() {
        if (run == null || !UUID.fromString(run).toString().equals(run)
                || (!competition && !"citizen-gathering".equals(System.getProperty("civitas.smokeScenario", "")))) {
            return;
        }
        NeoForge.EVENT_BUS.addListener(this::client);
        NeoForge.EVENT_BUS.addListener(this::clientChat);
        NeoForge.EVENT_BUS.addListener(this::server);
    }

    private void clientChat(ClientChatReceivedEvent event) {
        chat.add(strip(event.getMessage().getString()));
    }

    private static String strip(String text) {
        return text == null ? "" : text.replaceAll("§.", "");
    }

    private boolean chatHas(String fragment) {
        return chat.stream().anyMatch(line -> strip(line).contains(fragment));
    }

    private void client(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        mc.options.pauseOnLostFocus = false;
        if (gatheringStep > 0 && mc.screen instanceof com.civitas.client.TownScreen townScreen) {
            String label = switch (gatheringStep) {
                case 1 -> "城镇集会";
                case 2 -> "参加集会";
                default -> "";
            };
            var hit = townScreen.children().stream().filter(net.minecraft.client.gui.components.Button.class::isInstance)
                    .map(net.minecraft.client.gui.components.Button.class::cast)
                    .filter(b -> b.active && b.getMessage().getString().equals(label)).findFirst();
            if (hit.isPresent()) {
                gatheringStep++;
                hit.get().onPress();
            } else if (gatheringStep == 3 && townScreen.children().stream()
                    .anyMatch(b -> b instanceof net.minecraft.client.gui.components.Button button
                            && !button.active && button.getMessage().getString().equals("参加集会"))) {
                gatheringStep = 4;
            }
        }
        int step = socialStep;
        if (step > clicked && mc.screen instanceof com.civitas.client.CitizenScreen screen) {
            var button = screen.children().stream().filter(net.minecraft.client.gui.components.Button.class::isInstance)
                    .map(net.minecraft.client.gui.components.Button.class::cast)
                    .filter(b -> b.getMessage().getString().equals(step == 3 ? "共餐" : "送花")).findFirst();
            if (button.isPresent()) {
                clicked = step;
                button.get().onPress();
            }
        }
        if (finished) {
            mc.stop();
            return;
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

    private void server(ServerTickEvent.Post event) {
        var server = event.getServer();
        if (finished || !world.equals(server.getWorldData().getLevelName())
                || server.getPlayerList().getPlayers().isEmpty()) {
            return;
        }
        try {
            ticks++;
            ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
            ServerLevel level = server.overworld();
            town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
            if (competition) {
                observeWork(level, player);
                return;
            }
            if (resume != null) {
                restart(server, level, player);
                return;
            }
            prepareWorld(server, level);
            clearHostiles(level);
            pinRoles(level);
            phaseTick++;
            switch (phase) {
                case 0 -> {
                    if (ticks < 20) return;
                    if (town == null) {
                        TownManager.foundTown(player, player.blockPosition(), "CitizenGatheringSmoke");
                        town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
                    }
                    check(town != null, "town missing");
                    // Founding now starts a construction site. Its crew cannot be idle guests.
                    for (BuildingInstance site : town.buildings.values()) {
                        SitePlots.removeSiteFence(level, site);
                        TownStructures.clearSite(level, site, false);
                    }
                    town.buildings.clear();
                    town.proposals.clear();
                    town.immigrationEnabled = false;
                    next();
                }
                case 1 -> {
                    if (phaseTick < 20) return;
                    house = place(level, "house_family", town.center.getX() - 20, town.center.getZ());
                    market = place(level, "market", town.center.getX() + 12, town.center.getZ());
                    warehouse = place(level, "house", town.center.getX() - 20, town.center.getZ() + 16);
                    TownStorage.ensureContainers(level, town, market);
                    check(TownStorage.insert(TownStorage.marketContainers(level, town),
                            new ItemStack(Items.BREAD, 32)) == 0, "bread insert");
                    spawnExtra(level, "聚集丙", 4);
                    spawnExtra(level, "聚集丁", 6);
                    pickCitizens();
                    pinRoles(level);
                    next();
                }
                case 2 -> {
                    pinRoles(level);
                    if (phaseTick % 50 == 0) {
                        level.setDayTime(level.getDayTime() + CitizenMigration.DAY_TICKS);
                        note("market=" + market.anchorPos() + " left=" + gatherState(level, leftId)
                                + " right=" + gatherState(level, rightId));
                        note("DAY " + CitizenMigration.minecraftDay(level.getDayTime())
                                + " score=" + CitizenRelations.score(town, leftId, rightId)
                                + " gathered=" + CitizenGathering.gatheredCount(level, town, market));
                    }
                    int gathered = CitizenGathering.gatheredCount(level, town, market);
                    int score = CitizenRelations.score(town, leftId, rightId);
                    if ((gathered < 2 || score <= 0) && phaseTick < 700) return;
                    check(gathered == 2, "gathered " + gathered);
                    note("arrived=" + gathered + " score=" + score);
                    check(score > 0, "gathering did not raise score, score=" + score
                            + " leftTarget=" + town.citizens.get(leftId).gatherPlaceId
                            + " rightTarget=" + town.citizens.get(rightId).gatherPlaceId
                            + " leftAct=" + town.citizens.get(leftId).activity
                            + " rightAct=" + town.citizens.get(rightId).activity);
                    check(town.citizens.get(leftId).gatherPlaceId != null
                            && town.citizens.get(leftId).gatherPlaceId.equals(market.id),
                            "left gather target missing");
                    check(town.citizens.get(rightId).gatherPlaceId != null
                            && town.citizens.get(rightId).gatherPlaceId.equals(market.id),
                            "right gather target missing");
                    check(town.citizens.get(workerId).gatherPlaceId == null, "worker was pulled to gather");
                    check(town.citizens.get(sleeperId).gatherPlaceId == null, "sleeper was pulled to gather");
                    next();
                }
                case 3 -> {
                    pinRoles(level);
                    chat.clear();
                    command(server, player, "civitas social");
                    next();
                }
                case 4 -> {
                    if (phaseTick < 8) return;
                    check(chatHas("公共场所"), "social gathering header missing, chat=" + chat);
                    check(chatHas("聚集 "), "social gathered count missing, chat=" + chat);
                    pinRoles(level);
                    approach(player, rightId);
                    player.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, new ItemStack(Items.POPPY, 3));
                    var target = TownManager.getCitizenPublic(level, rightId);
                    target.mobInteract(player, net.minecraft.world.InteractionHand.MAIN_HAND);
                    socialStep = 1;
                    next();
                }
                case 5 -> {
                    check(phaseTick < 160, "menu timeout " + socialStep);
                    var menu = (com.civitas.entity.CitizenMenu) player.containerMenu;
                    if (socialStep == 1 && menu.feedback() == 1) {
                        check(town.citizens.get(rightId).giftUntil > 0 && town.citizens.get(leftId).giftUntil == 0, "gift target");
                        socialStep = 2;
                    } else if (socialStep == 2 && menu.feedback() == -1) {
                        check(player.getMainHandItem().getCount() == 2, "repeat flower");
                        player.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, new ItemStack(Items.BREAD, 4));
                        player.getFoodData().setFoodLevel(10);
                        TownManager.getCitizenPublic(level, rightId).setHunger(55);
                        town.citizens.get(rightId).hunger = 55;
                        menu.broadcastChanges();
                        socialStep = 3;
                    } else if (socialStep == 3 && menu.feedback() == 2) {
                        check(player.getMainHandItem().getCount() == 2 && player.getFoodData().getFoodLevel() >= 15
                                && town.citizens.get(rightId).hunger == 100, "menu meal");
                        note("GUI gift, duplicate refusal and meal passed");
                        player.closeContainer();
                        next();
                    }
                }
                case 6 -> {
                    joinGathering(player, false);
                    TownManager.openNearest(player, 2);
                    gatheringStep = 1;
                    next();
                }
                case 7 -> {
                    check(phaseTick < 180, "gather GUI timeout " + gatheringStep);
                    if (gatheringStep != 4) return;
                    check(CitizenRelations.score(town, leftId, rightId) >= beforeJoin + CitizenGathering.GATHER_GAIN, "GUI gain");
                    joinGathering(player, true);
                    note("GUI join, disabled after settlement");
                    int score = CitizenRelations.score(town, leftId, rightId);
                    int gathered = CitizenGathering.gatheredCount(level, town, market);
                    gift(player, false);
                    meal(player, false);
                    String saved = town.id + "\n" + leftId + "\n" + rightId + "\n" + workerId + "\n"
                            + sleeperId + "\n" + market.id + "\n" + score + "\n" + gathered + "\n";
                    Files.writeString(Path.of("citizengathering-" + run + ".txt"), saved);
                    TownSavedData.saveNow(server);
                    finish("PASS CITIZEN-GATHERING STOP tick=" + ticks
                            + " gathered=" + gathered + " score=" + score
                            + " restart fixture ready " + run + "\n" + trace);
                }
                default -> { }
            }
        } catch (Throwable t) {
            Civitas.LOGGER.error("Citizen gathering smoke failed", t);
            finish("FAIL CITIZEN-GATHERING phase=" + phase + " " + t + "\n" + trace);
        }
    }

    private void restart(net.minecraft.server.MinecraftServer server, ServerLevel level, ServerPlayer player)
            throws Exception {
        if (ticks < 5) return;
        List<String> lines = Files.readAllLines(Path.of("citizengathering-" + resume + ".txt"));
        Town restored = TownSavedData.get(server).byId(UUID.fromString(lines.get(0).trim()));
        check(restored != null, "town missing after restart");
        town = restored;
        leftId = UUID.fromString(lines.get(1).trim());
        rightId = UUID.fromString(lines.get(2).trim());
        workerId = UUID.fromString(lines.get(3).trim());
        sleeperId = UUID.fromString(lines.get(4).trim());
        UUID marketId = UUID.fromString(lines.get(5).trim());
        int savedScore = Integer.parseInt(lines.get(6).trim());
        market = town.buildings.get(marketId);
        prepareWorld(server, level);
        town.immigrationEnabled = false;
        pinRoles(level);
        if (ticks < 20) return;
        int score = CitizenRelations.score(town, leftId, rightId);
        check(score >= savedScore, "reload score dropped " + savedScore + " -> " + score);
        check(score <= savedScore + CitizenRelations.DAILY_GAIN_CAP,
                "reload score jumped " + savedScore + " -> " + score);
        check(town.citizens.get(workerId).gatherPlaceId == null, "reload worker gathering");
        check(town.citizens.get(sleeperId).gatherPlaceId == null, "reload sleeper gathering");
        if (ticks < 40) return;
        int later = CitizenRelations.score(town, leftId, rightId);
        check(later <= savedScore + CitizenRelations.DAILY_GAIN_CAP,
                "reload duplicated gains " + savedScore + " -> " + later);
        if (!restartCommandsSent) {
            chat.clear();
            command(server, player, "civitas social");
            check(town.citizens.get(rightId).giftUntil > 0, "menu gift lost");
            gift(player, true);
            meal(player, true);
            joinGathering(player, true);
            restartCommandsSent = true;
            return;
        }
        if (ticks < 48) return;
        check(chatHas("公共场所"), "reload social missing gathering, chat=" + chat);
        finish("PASS CITIZEN-GATHERING RESTART tick=" + ticks
                + " savedScore=" + savedScore + " score=" + later + "\n" + trace);
    }

    private void approach(ServerPlayer player, UUID id) {
        CitizenEntity target = TownManager.getCitizenPublic(player.serverLevel(), id);
        check(target != null, "missing target");
        player.teleportTo(target.getX(), target.getY(), target.getZ());
    }

    private void interact(ServerPlayer player, String action) {
        check(!player.hasPermissions(2), "expected non-OP");
        player.server.getCommands().performPrefixedCommand(player.createCommandSourceStack(), "civitas social " + action);
        note("PLAYER social " + action);
    }

    private void gift(ServerPlayer player, boolean reload) {
        var record = town.citizens.get(leftId);
        var level = player.serverLevel();
        var hand = net.minecraft.world.InteractionHand.MAIN_HAND;
        if (!reload) {
            player.setItemInHand(hand, new ItemStack(Items.POPPY, 3));
            approach(player, workerId);
            interact(player, "gift " + town.citizens.get(workerId).name);
            interact(player, "gift " + record.name);
            check(player.getMainHandItem().getCount() == 3 && record.giftUntil == 0, "busy/distant gift");
            approach(player, leftId);
            int before = CitizenHappiness.apply(level, town, record);
            interact(player, "gift " + record.name);
            check(record.satisfaction == before + 5 && record.giftUntil == level.getGameTime() + 24000, "gift mood");
        }
        check(player.getMainHandItem().is(Items.POPPY) && player.getMainHandItem().getCount() == 2, "gift inventory");
        long until = record.giftUntil;
        check(until > level.getGameTime(), "missing gift");
        approach(player, leftId);
        interact(player, "gift " + record.name);
        check(player.getMainHandItem().getCount() == 2 && record.giftUntil == until, "duplicate gift");
        if (reload) {
            int active = CitizenHappiness.apply(level, town, record);
            record.giftUntil = level.getGameTime();
            check(CitizenHappiness.apply(level, town, record) == active - 5, "gift expiry");
            record.giftUntil = until;
            CitizenHappiness.apply(level, town, record);
        }
    }

    private void meal(ServerPlayer player, boolean reload) {
        var record = town.citizens.get(rightId);
        var citizen = TownManager.getCitizenPublic(player.serverLevel(), rightId);
        var food = player.getFoodData();
        var hand = net.minecraft.world.InteractionHand.MAIN_HAND;
        var flowers = player.getMainHandItem();
        String action = "meal " + record.name;
        if (reload) {
            var remaining = player.getInventory().getItem(8);
            check(remaining.is(Items.BREAD) && remaining.getCount() == 2, "meal inventory on restart");
            check(record.hunger >= 95 && citizen.hunger() == record.hunger, "meal hunger on restart " + record.hunger);
            return;
        }
        approach(player, rightId);
        citizen.setHunger(55);
        record.hunger = 55;
        food.setFoodLevel(10);
        player.setItemInHand(hand, new ItemStack(Items.BREAD, 1));
        interact(player, action);
        check(player.getMainHandItem().getCount() == 1 && citizen.hunger() == 55 && food.getFoodLevel() == 10,
                "one loaf changed meal state");
        player.setItemInHand(hand, new ItemStack(Items.BREAD, 4));
        food.setFoodLevel(20);
        interact(player, action);
        check(player.getMainHandItem().getCount() == 4 && citizen.hunger() == 55, "full player ate");
        food.setFoodLevel(10);
        interact(player, action);
        check(player.getMainHandItem().getCount() == 2 && food.getFoodLevel() == 15
                && citizen.hunger() == 100 && record.hunger == 100, "shared meal settlement");
        interact(player, action);
        check(player.getMainHandItem().getCount() == 2 && food.getFoodLevel() == 15, "full citizen ate");
        check(player.getInventory().getItem(8).isEmpty(), "fixture slot occupied");
        player.getInventory().setItem(8, player.getMainHandItem());
        player.setItemInHand(hand, flowers);
    }

    private void joinGathering(ServerPlayer player, boolean reload) {
        var level = player.serverLevel();
        var member = town.members.get(player.getUUID());
        if (!reload) level.setDayTime((CitizenMigration.minecraftDay(level.getDayTime()) + 1) * 24000L + 1000);
        long day = CitizenMigration.minecraftDay(level.getDayTime());
        String key = "gathering:" + player.getUUID() + ":" + day;
        int score = CitizenRelations.score(town, leftId, rightId);
        int entries = town.chronicle.size();
        BlockPos pos = market.anchorPos();
        if (!reload) {
            approach(player, workerId);
            interact(player, "join");
            player.teleportTo(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5);
            town.gatheringEnabled = false;
            interact(player, "join");
            town.gatheringEnabled = true;
            town.curfewEnabled = true;
            level.setDayTime(day * 24000L + 15000);
            interact(player, "join");
            level.setDayTime(day * 24000L + 1000);
            town.curfewEnabled = false;
            var right = town.citizens.get(rightId);
            right.gatherPlaceId = null;
            interact(player, "join");
            right.gatherPlaceId = market.id;
            town.members.remove(player.getUUID());
            try {
                interact(player, "join");
            } finally {
                town.members.put(player.getUUID(), member);
            }
            check(member.lastGatheringDay == -1 && entries == town.chronicle.size()
                    && score == CitizenRelations.score(town, leftId, rightId), "invalid gathering");
            var stale = new net.minecraft.nbt.CompoundTag();
            stale.putString("townId", town.id.toString());
            stale.putString("action", "gathering");
            stale.putString("arg", "join");
            stale.putString("target", UUID.randomUUID().toString());
            TownManager.handleAction(player, stale);
            check(member.lastGatheringDay == -1 && entries == town.chronicle.size()
                    && score == CitizenRelations.score(town, leftId, rightId), "stale gathering");
            beforeJoin = score;
            return;
        }
        check(member.lastGatheringDay == day && town.chronicle.stream().filter(e -> key.equals(e.key)).count() == 1,
                "missing attendance or chronicle");
        player.teleportTo(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5);
        interact(player, "join");
        check(entries == town.chronicle.size() && score == CitizenRelations.score(town, leftId, rightId),
                "duplicate gathering");
        note("JOIN day=" + day + " score=" + score + " reload=" + reload);
    }

    /** Leave construction, employment, navigation and the clock under production control. */
    private void observeWork(ServerLevel level, ServerPlayer player) {
        if (ticks < 20) return;
        if (ticks == 20) {
            check(TownManager.foundTown(player, player.blockPosition(), "GatherWork"), "found town");
            town = TownSavedData.get(level.getServer()).findTownOfPlayer(player.getUUID());
            hall = town.buildings.values().stream().filter(b -> BuildingType.isKind(b.typeId, "town_hall"))
                    .findFirst().orElseThrow();
            market = place(level, "market", town.center.getX() + 18, town.center.getZ() - 8);
            TownStorage.ensureContainers(level, town, market);
            for (int i = 0; i < 3; i++) spawnExtra(level, "访客" + i, 3 + 2 * i);
            return;
        }
        if (ticks % 20 != 0) return;
        check(CitizenGathering.isPublicPlace(market) && !hall.isOperational(), "competition baseline");
        samples++;
        int gathered = 0;
        for (CitizenRecord c : town.aliveCitizens()) {
            if ((c.jobId == null || c.jobId.isBlank()) && market.id.equals(c.gatherPlaceId)
                    && !CitizenGathering.busy(town, c, level) && CitizenGathering.gatheredAt(level, c, market)) gathered++;
        }
        maxGuests = Math.max(maxGuests, gathered);
        if (town.workers("civitas:merchant") > 0) merchantSamples++;
        for (CitizenRecord c : town.aliveCitizens()) {
            boolean busy = CitizenGathering.busy(town, c, level);
            if (busy) busySamples++;
            else idleSamples++;
            if (market.id.equals(c.gatherPlaceId)) {
                assignedSamples++;
                if (busy) assignedBusy++;
            }
            if (ticks % 200 == 0) note(c.name + " job=" + c.jobId + " " + gatherState(level, c.entityId));
        }
        if (ticks < 1200) return;
        check(merchantSamples > 0 && busySamples > 0 && town.citizenCount() >= 6, "missing competition");
        check(maxGuests >= 2, "unassigned residents did not gather, peak=" + maxGuests);
        finish("PASS GATHER-WORK RUN ticks=" + ticks + " samples=" + samples + " merchant=" + merchantSamples
                + " busy=" + busySamples + " idle=" + idleSamples + " targets=" + assignedSamples
                + " busyTargets=" + assignedBusy + " peak=" + maxGuests + " hall=" + hall.placedSteps + "\n" + trace);
    }

    private void pickCitizens() {
        List<CitizenRecord> list = town.citizenList();
        check(list.size() >= 5, "need 5 citizens, got " + list.size());
        leftId = list.get(0).entityId;
        rightId = list.get(1).entityId;
        workerId = list.get(2).entityId;
        sleeperId = list.get(3).entityId;
    }

    private String gatherState(ServerLevel level, UUID id) {
        CitizenRecord record = town.citizens.get(id);
        CitizenEntity entity = TownManager.getCitizenPublic(level, id);
        if (entity == null) return "unloaded";
        var path = entity.getNavigation().getPath();
        return entity.blockPosition() + " target=" + (market.id.equals(record.gatherPlaceId) ? "market" : record.gatherPlaceId)
                + " busy=" + CitizenGathering.busy(town, record, level) + " activity=" + entity.activity()
                + " path=" + (path == null ? "none" : path.getTarget() + "/" + path.canReach() + "/" + path.isDone());
    }

    private void pinRoles(ServerLevel level) {
        if (town == null || leftId == null || market == null) {
            return;
        }
        town.immigrationEnabled = false;
        bindIdle(level, leftId);
        bindIdle(level, rightId);
        bindBusy(level, workerId, "civitas:builder", "前往工地施工", town.center.offset(-8, 1, 8));
        bindBusy(level, sleeperId, "civitas:builder", "睡觉中", town.center.offset(-8, 1, -8));
        // Fill the vacancy without introducing a third guest into the two-person check.
        for (CitizenRecord other : town.aliveCitizens()) {
            UUID id = other.entityId;
            if (!id.equals(leftId) && !id.equals(rightId) && !id.equals(workerId) && !id.equals(sleeperId)) {
                bindBusy(level, id, "civitas:merchant", "前往工作", town.center.offset(0, 1, -8));
            }
        }
        CitizenHappiness.refreshTown(level, town);
    }

    private void bindIdle(ServerLevel level, UUID id) {
        CitizenRecord record = town.citizens.get(id);
        if (record == null) {
            return;
        }
        record.homeId = id.equals(leftId)
                ? (house == null ? record.homeId : house.id)
                : (warehouse == null ? record.homeId : warehouse.id);
        record.tenure = "OWN";
        record.jobId = "";
        boolean keepMeal = (resume != null || phase == 5 && socialStep == 3) && id.equals(rightId);
        if (!keepMeal) record.hunger = 80;
        record.wageArrears = 0;
        if (record.activity == null || CitizenGathering.working(record.activity)
                || CitizenGathering.sleeping(record.activity)) {
            record.activity = "在城镇内闲逛";
        }
        CitizenEntity entity = TownManager.getCitizenPublic(level, id);
        if (entity != null) {
            entity.setHomeId(record.homeId);
            entity.setJobId("");
            if (!keepMeal) entity.setHunger(80);
        }
    }

    private void bindBusy(ServerLevel level, UUID id, String job, String activity, BlockPos stand) {
        CitizenRecord record = town.citizens.get(id);
        if (record == null) {
            return;
        }
        record.homeId = house == null ? record.homeId : house.id;
        record.tenure = "OWN";
        record.jobId = job;
        record.hunger = 80;
        record.wageArrears = 0;
        record.activity = activity;
        record.gatherPlaceId = null;
        CitizenEntity entity = TownManager.getCitizenPublic(level, id);
        if (entity != null) {
            entity.setHomeId(record.homeId);
            entity.setJobId(job);
            entity.setHunger(80);
            entity.setActivity(activity);
            entity.getNavigation().stop();
            entity.moveTo(stand.getX() + 0.5, stand.getY(), stand.getZ() + 0.5, 0, 0);
        }
    }

    private void spawnExtra(ServerLevel level, String name, int dz) {
        CitizenEntity citizen = CitizenEntity.create(level, town.id, name, town.citizenCount() + 8, "", null);
        check(citizen != null, "citizen create");
        citizen.moveTo(town.center.getX() + 4.5, town.center.getY(), town.center.getZ() + dz + 0.5, 0, 0);
        CitizenRecord record = new CitizenRecord(citizen.getUUID(), name, town.citizenCount() + 8);
        record.jobId = "";
        record.hunger = 80;
        town.citizens.put(record.entityId, record);
        check(level.addFreshEntity(citizen), "spawn");
    }

    private void prepareWorld(net.minecraft.server.MinecraftServer server, ServerLevel level) {
        server.setDifficulty(Difficulty.PEACEFUL, true);
        level.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(false, server);
        level.getGameRules().getRule(GameRules.RULE_DAYLIGHT).set(false, server);
    }

    private void clearHostiles(ServerLevel level) {
        List<Entity> drop = new ArrayList<>();
        for (Entity entity : level.getAllEntities()) {
            if (entity instanceof Enemy && entity.isAlive() && !(entity instanceof CitizenEntity)) {
                drop.add(entity);
            }
        }
        for (Entity entity : drop) {
            entity.discard();
        }
    }

    private BuildingInstance place(ServerLevel level, String kind, int x, int z) {
        BuildingType type = CivitasData.resolveBuilding(town, kind);
        check(type != null, kind + " blueprint missing");
        BuildingInstance building = new BuildingInstance(UUID.randomUUID(), type.id(), x, town.center.getY(), z,
                0, BuildingStatus.COMPLETE);
        building.level = 1;
        building.totalSteps = type.buildSteps(1).size();
        TownStructures.placeInstant(level, building);
        building.status = BuildingStatus.COMPLETE;
        town.buildings.put(building.id, building);
        return building;
    }

    private void command(net.minecraft.server.MinecraftServer server, ServerPlayer player, String command) {
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withEntity(player), command);
        note("CMD /" + command);
    }

    private void next() {
        phase++;
        phaseTick = 0;
    }

    private void note(String message) {
        trace.append(ticks).append(" [p").append(phase).append("] ").append(message).append("\n");
        Civitas.LOGGER.info("SMOKE {} {}", ticks, message);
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
