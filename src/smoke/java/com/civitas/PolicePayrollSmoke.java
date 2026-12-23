package com.civitas;

import com.civitas.block.StationBlock;
import com.civitas.data.BuildingType;
import com.civitas.data.CivitasData;
import com.civitas.entity.CitizenEntity;
import com.civitas.town.Banknotes;
import com.civitas.town.BuildingInstance;
import com.civitas.town.BuildingStatus;
import com.civitas.town.CitizenRecord;
import com.civitas.town.PoliceDuty;
import com.civitas.town.Town;
import com.civitas.town.TownEconomy;
import com.civitas.town.TownManager;
import com.civitas.town.TownSavedData;
import com.civitas.town.TownStructures;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.monster.Pillager;
import net.minecraft.world.entity.monster.Skeleton;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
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
 * R89 isolated NEW smoke: police payroll from real treasury funds, the full
 * retreat-recover-reengage loop with UI, Skeleton/Pillager intercepts, and
 * save/reload without a duplicate wage payout.
 */
@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class PolicePayrollSmoke {
    private static final long WAGE_PERIOD = 24000L;
    private static final int POLICE_WAGE = 180;
    private final String run = System.getProperty("civitas.smoke");
    private final String resume = System.getProperty("civitas.resume");
    private final String world = "PolicePayrollAi-" + (resume == null ? run : resume);
    private boolean started;
    private boolean finished;
    private int ticks;
    private int phase;
    private int phaseTick;
    private final StringBuilder trace = new StringBuilder();
    private final List<String> chat = new CopyOnWriteArrayList<>();
    private Town town;
    private BuildingInstance station;
    private final List<UUID> spawned = new ArrayList<>();
    private UUID officerId;
    private UUID retreatThreat;
    private UUID skeletonId;
    private UUID pillagerId;
    private int treasuryBeforePay;
    private int officerSavingsBeforePay;
    private long wageExpenseBeforePay;
    private long wagesPaidBeforePay;
    private int expectedPayout;
    private boolean sawRetreatUi;
    private boolean sawRecovered;
    private boolean sawReengage;
    private boolean sawSkeleton;
    private boolean sawPillager;
    private String pendingClick = "";
    private int clickWait;
    private String savedState = "";

    public PolicePayrollSmoke() {
        if (run == null || !UUID.fromString(run).toString().equals(run)
                || !"police-payroll".equals(System.getProperty("civitas.smokeScenario", ""))) return;
        NeoForge.EVENT_BUS.addListener(this::client);
        NeoForge.EVENT_BUS.addListener(this::clientChat);
        NeoForge.EVENT_BUS.addListener(this::server);
    }

    private void clientChat(ClientChatReceivedEvent event) {
        String text = event.getMessage().getString();
        chat.add(text);
        note("CLIENT CHAT " + text);
    }

    private void client(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        mc.options.pauseOnLostFocus = false;
        if (finished) { mc.stop(); return; }
        if (resume == null && !started && mc.screen instanceof TitleScreen title) {
            started = true;
            var settings = new LevelSettings(world, GameType.CREATIVE, false, Difficulty.EASY,
                    true, new GameRules(), WorldDataConfiguration.DEFAULT);
            mc.createWorldOpenFlows().createFreshLevel(world, settings, new WorldOptions(42L, false, false),
                    access -> access.registryOrThrow(net.minecraft.core.registries.Registries.WORLD_PRESET)
                            .getOrThrow(WorldPresets.FLAT).createWorldDimensions(), title);
        }
    }

    private void server(ServerTickEvent.Post event) {
        var server = event.getServer();
        if (finished || !world.equals(server.getWorldData().getLevelName()) || server.getPlayerList().getPlayers().isEmpty()) return;
        try {
            ticks++;
            ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
            ServerLevel level = server.overworld();
            town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
            if (resume != null) {
                restart(server, level, player);
                return;
            }
            prepareWorld(server, level);
            clearHostiles(level, keptThreat());
            if (clickWait > 0) {
                clickWait--;
                if (clickWait == 0) finishPendingClick(server, level, player);
                return;
            }
            phaseTick++;
            switch (phase) {
                case 0 -> {
                    if (ticks < 20) return;
                    if (town == null) {
                        TownManager.foundTown(player, player.blockPosition(), "PolicePayrollSmoke");
                        town = TownSavedData.get(server).findTownOfPlayer(player.getUUID());
                    }
                    check(town != null, "town missing");
                    prepareWorld(server, level);
                    spawn(level, "警员候选1", 4);
                    note("setup town=" + town.id + " treasury=" + town.treasuryYuan
                            + " lastWageDay=" + town.lastWageDay);
                    next();
                }
                case 1 -> {
                    if (phaseTick < 40) return;
                    station = place(level, 1, 0, town.center.getX() + 30, town.center.getZ());
                    check(PoliceDuty.isEnabled(level, station), "station not enabled");
                    next();
                }
                case 2 -> {
                    if (phaseTick < 400) return;
                    check(policeCount() == 1, "expected 1 officer, got " + policeCount());
                    CitizenRecord officer = officers().getFirst();
                    officerId = officer.entityId;
                    check(PoliceDuty.onDuty(officer), "officer not on duty");
                    check(TownEconomy.jobWage(PoliceDuty.POLICE_JOB) == POLICE_WAGE, "police wage is not 180");
                    town.creditTreasury(5000);
                    treasuryBeforePay = town.treasuryYuan;
                    officerSavingsBeforePay = officer.savings;
                    wageExpenseBeforePay = town.wageExpense;
                    wagesPaidBeforePay = town.wagesPaid;
                    expectedPayout = dueWages(level);
                    check(expectedPayout >= POLICE_WAGE, "expected payout missing police wage");
                    check(treasuryBeforePay >= expectedPayout, "treasury cannot cover wages");
                    long nextSlot = Banknotes.wageSlot(level.getDayTime()) + 1;
                    level.setDayTime(nextSlot * WAGE_PERIOD);
                    note("PAY advance slot=" + nextSlot + " treasury=" + treasuryBeforePay
                            + " officerSavings=" + officerSavingsBeforePay + " expected=" + expectedPayout);
                    next();
                }
                case 3 -> {
                    if (town.lastWageDay != Banknotes.wageSlot(level.getDayTime()) && phaseTick < 80) return;
                    CitizenRecord officer = town.citizens.get(officerId);
                    check(officer.savings == officerSavingsBeforePay + POLICE_WAGE,
                            "officer savings " + officer.savings + " expected " + (officerSavingsBeforePay + POLICE_WAGE));
                    check(town.treasuryYuan == treasuryBeforePay - expectedPayout,
                            "treasury " + town.treasuryYuan + " expected " + (treasuryBeforePay - expectedPayout));
                    check(town.wageExpense == wageExpenseBeforePay + expectedPayout,
                            "wageExpense " + town.wageExpense + " expected " + (wageExpenseBeforePay + expectedPayout));
                    check(town.treasuryYuan >= 0, "treasury went negative");
                    command(server, player, "civitas finance");
                    command(server, player, "civitas citizens");
                    note("PAY RESULT treasury=" + town.treasuryYuan + " officer=" + officer.savings
                            + " wageExpense=" + town.wageExpense + " wagesPaid=" + town.wagesPaid);
                    next();
                }
                case 4 -> {
                    if (phaseTick < 8) return;
                    check(chat.stream().anyMatch(line -> line.contains("财政余额") && line.contains(town.treasuryYuan + " 元")),
                            "finance chat missing treasury, chat=" + chat);
                    check(chat.stream().anyMatch(line -> line.contains("工资支出") && line.contains(town.wageExpense + " 元")),
                            "finance chat missing wageExpense, chat=" + chat);
                    station.status = BuildingStatus.ABANDONED;
                    note("SUSPEND reason=" + PoliceDuty.disabledReason(level, station));
                    next();
                }
                case 5 -> {
                    if (phaseTick < 80) return;
                    CitizenRecord officer = town.citizens.get(officerId);
                    check(PoliceDuty.DUTY_SUSPENDED.equals(officer.policeDuty), "officer not suspended");
                    int savings = officer.savings;
                    int treasury = town.treasuryYuan;
                    long expense = town.wageExpense;
                    int due = dueWages(level);
                    check(due < POLICE_WAGE || !PoliceDuty.eligibleForWage(level, town, officer),
                            "suspended officer still eligible for wage");
                    long nextSlot = Banknotes.wageSlot(level.getDayTime()) + 1;
                    level.setDayTime(nextSlot * WAGE_PERIOD);
                    note("SUSPEND PAY slot=" + nextSlot + " dueWithoutPolice=" + due
                            + " savings=" + savings + " treasury=" + treasury + " expense=" + expense);
                    next();
                }
                case 6 -> {
                    if (town.lastWageDay != Banknotes.wageSlot(level.getDayTime()) && phaseTick < 80) return;
                    CitizenRecord officer = town.citizens.get(officerId);
                    check(officer.savings == officerSavingsBeforePay + POLICE_WAGE,
                            "suspended officer received wage, savings=" + officer.savings);
                    check(town.treasuryYuan >= 0, "treasury negative after suspended cycle");
                    note("SUSPEND PAY RESULT savings=" + officer.savings + " treasury=" + town.treasuryYuan
                            + " wageExpense=" + town.wageExpense);
                    station.status = BuildingStatus.COMPLETE;
                    town.treasuryYuan = 0;
                    note("REENABLE treasury emptied");
                    next();
                }
                case 7 -> {
                    if (phaseTick < 80) return;
                    CitizenRecord officer = town.citizens.get(officerId);
                    check(PoliceDuty.onDuty(officer), "officer not restored");
                    int savings = officer.savings;
                    long nextSlot = Banknotes.wageSlot(level.getDayTime()) + 1;
                    level.setDayTime(nextSlot * WAGE_PERIOD);
                    note("EMPTY PAY slot=" + nextSlot + " savings=" + savings);
                    next();
                }
                case 8 -> {
                    if (town.lastWageDay != Banknotes.wageSlot(level.getDayTime()) && phaseTick < 80) return;
                    CitizenRecord officer = town.citizens.get(officerId);
                    check(town.treasuryYuan == 0, "empty treasury changed to " + town.treasuryYuan);
                    check(officer.savings == officerSavingsBeforePay + POLICE_WAGE,
                            "officer paid from empty treasury, savings=" + officer.savings);
                    note("EMPTY PAY RESULT treasury=0 savings=" + officer.savings
                            + " activity=" + officer.activity);
                    town.creditTreasury(2000);
                    next();
                }
                case 9 -> {
                    prepareWorld(server, level);
                    retreatThreat = spawnZombie(level).getUUID();
                    note("RETREAT spawned " + retreatThreat);
                    next();
                }
                case 10 -> {
                    CitizenRecord officer = town.citizens.get(officerId);
                    if (PoliceDuty.DUTY_RESPONSE.equals(officer.policeDuty)) {
                        CitizenEntity body = citizen(level, officer);
                        Zombie zombie = zombie(level, retreatThreat);
                        check(body != null && zombie != null && zombie.isAlive(), "retreat setup missing");
                        float damage = Math.max(1.0F, body.getHealth() - 6.0F);
                        body.hurt(level.damageSources().mobAttack(zombie), damage);
                        note("RETREAT hurt hp=" + body.getHealth());
                        check(body.getHealth() <= PoliceDuty.LOW_HP + 0.01F, "not below low-HP");
                        next();
                        return;
                    }
                    if (phaseTick < 240) return;
                    throw new AssertionError("officer never intercepted retreat zombie");
                }
                case 11 -> {
                    CitizenRecord officer = town.citizens.get(officerId);
                    CitizenEntity body = citizen(level, officer);
                    check(officer != null && body != null && body.isAlive(), "retreat officer missing");
                    Zombie retreatMob = zombie(level, retreatThreat);
                    if (retreatMob != null && retreatMob.isAlive() && body.getHealth() < PoliceDuty.REENGAGE_HP) {
                        // Keep the leftover threat alive for re-engage, but stop it killing the recovering officer.
                        retreatMob.setNoAi(true);
                    }
                    if (PoliceDuty.DUTY_RETREAT.equals(officer.policeDuty) && !sawRetreatUi) {
                        chat.clear();
                        command(server, player, "civitas citizens");
                        pendingClick = "citizens";
                        clickWait = 8;
                        note("RETREAT UI citizens duty=" + officer.policeDuty + " hp=" + body.getHealth());
                        return;
                    }
                    if (sawRetreatUi && body.getHealth() >= PoliceDuty.REENGAGE_HP) {
                        sawRecovered = true;
                        if (retreatMob != null && retreatMob.isAlive()) retreatMob.setNoAi(false);
                    }
                    if (sawRecovered && PoliceDuty.DUTY_RESPONSE.equals(officer.policeDuty)) {
                        sawReengage = true;
                        Zombie leftover = zombie(level, retreatThreat);
                        check(leftover != null && leftover.isAlive(), "threat died before reengage");
                        check(body.getHealth() >= PoliceDuty.REENGAGE_HP, "reengaged below 14 HP");
                        note("REENGAGE hp=" + body.getHealth() + " " + summary(level));
                        leftover.discard();
                        clearHostiles(level, null);
                        next();
                        return;
                    }
                    if (phaseTick % 40 == 0) {
                        double dist = body.distanceToSqr(station.anchorPos().getX() + 0.5D, body.getY(),
                                station.anchorPos().getZ() + 0.5D);
                        note("RETREAT t=" + phaseTick + " duty=" + officer.policeDuty + " hp=" + body.getHealth()
                                + " dist=" + dist + " ui=" + sawRetreatUi + " recovered=" + sawRecovered);
                    }
                    if (phaseTick < 800) return;
                    throw new AssertionError("retreat-reengage failed ui=" + sawRetreatUi
                            + " recovered=" + sawRecovered + " duty=" + officer.policeDuty
                            + " hp=" + body.getHealth());
                }
                case 12 -> {
                    if (phaseTick < 40) return;
                    prepareWorld(server, level);
                    skeletonId = spawnSkeleton(level).getUUID();
                    note("SKELETON spawned " + skeletonId);
                    next();
                }
                case 13 -> {
                    observeThreat(level, skeletonId, true);
                    Skeleton skeleton = skeleton(level);
                    boolean dead = skeleton == null || !skeleton.isAlive();
                    if (sawSkeleton && dead && officerReturned()) {
                        note("SKELETON CLEARED " + summary(level));
                        next();
                        return;
                    }
                    if (phaseTick < 800) return;
                    throw new AssertionError("skeleton intercept failed saw=" + sawSkeleton + " " + summary(level));
                }
                case 14 -> {
                    CitizenRecord officer = town.citizens.get(officerId);
                    CitizenEntity body = citizen(level, officer);
                    check(officer != null && body != null && body.isAlive(), "officer missing before pillager");
                    if (body.getHealth() < PoliceDuty.REENGAGE_HP) {
                        if (phaseTick < 400) return;
                        throw new AssertionError("officer did not recover before pillager hp=" + body.getHealth());
                    }
                    prepareWorld(server, level);
                    pillagerId = spawnPillager(level).getUUID();
                    note("PILLAGER spawned " + pillagerId + " hp=" + body.getHealth());
                    next();
                }
                case 15 -> {
                    observeThreat(level, pillagerId, false);
                    Pillager pillager = pillager(level);
                    boolean dead = pillager == null || !pillager.isAlive();
                    if (sawPillager && dead && officerReturned()) {
                        note("PILLAGER CLEARED " + summary(level));
                        next();
                        return;
                    }
                    if (phaseTick < 900) return;
                    throw new AssertionError("pillager intercept failed saw=" + sawPillager + " " + summary(level));
                }
                case 16 -> {
                    CitizenRecord officer = town.citizens.get(officerId);
                    savedState = town.id + "\n" + station.id + "\n" + officer.entityId + "\n"
                            + officer.savings + "\n" + town.treasuryYuan + "\n" + town.wageExpense + "\n"
                            + town.wagesPaid + "\n" + town.lastWageDay + "\n" + officer.policeDuty + "\n";
                    Files.writeString(Path.of("policepayroll-" + run + ".txt"), savedState);
                    TownSavedData.saveNow(server);
                    command(server, player, "civitas finance");
                    note("SAVE " + savedState.replace('\n', '|') + " " + summary(level));
                    check(sawRetreatUi && sawRecovered && sawReengage && sawSkeleton && sawPillager,
                            "missing payroll/retreat/ranged evidence");
                    finish("PASS POLICE-PAYROLL STOP tick=" + ticks + " restart fixture ready " + run + "\n" + trace);
                }
                default -> { }
            }
        } catch (Throwable t) {
            Civitas.LOGGER.error("Police payroll smoke failed", t);
            finish("FAIL POLICE-PAYROLL phase=" + phase + " " + t + "\n" + trace);
        }
    }

    private void restart(net.minecraft.server.MinecraftServer server, ServerLevel level, ServerPlayer player) throws Exception {
        if (ticks < 5) return;
        List<String> lines = Files.readAllLines(Path.of("policepayroll-" + resume + ".txt"));
        Town restored = TownSavedData.get(server).byId(UUID.fromString(lines.get(0).trim()));
        check(restored != null, "town missing after restart");
        town = restored;
        station = restored.buildings.get(UUID.fromString(lines.get(1).trim()));
        check(station != null && PoliceDuty.isEnabled(level, station), "station missing after restart");
        CitizenRecord officer = restored.citizens.get(UUID.fromString(lines.get(2).trim()));
        check(officer != null && PoliceDuty.isPolice(officer), "officer lost after restart");
        int savings = Integer.parseInt(lines.get(3).trim());
        int treasury = Integer.parseInt(lines.get(4).trim());
        long expense = Long.parseLong(lines.get(5).trim());
        long wagesPaid = Long.parseLong(lines.get(6).trim());
        long lastWageDay = Long.parseLong(lines.get(7).trim());
        if (ticks == 5) {
            note("RESTART savings=" + officer.savings + " treasury=" + town.treasuryYuan
                    + " wageExpense=" + town.wageExpense + " lastWageDay=" + town.lastWageDay
                    + " duty=" + officer.policeDuty);
            check(officer.savings == savings, "officer savings changed after restart");
            check(town.treasuryYuan == treasury, "treasury changed after restart");
            check(town.wageExpense == expense, "wageExpense changed after restart");
            check(town.wagesPaid == wagesPaid, "wagesPaid changed after restart");
            check(town.lastWageDay == lastWageDay, "lastWageDay changed after restart");
            check(PoliceDuty.onDuty(officer), "officer not on duty after restart");
        }
        if (ticks < 80) return;
        check(officer.savings == savings, "duplicate wage after restart hold");
        check(town.treasuryYuan == treasury, "treasury drifted after restart hold");
        check(town.wageExpense == expense, "wageExpense drifted after restart hold");
        command(server, player, "civitas finance");
        finish("PASS POLICE-PAYROLL RESTART tick=" + ticks + " savings=" + officer.savings
                + " treasury=" + town.treasuryYuan + " wageExpense=" + town.wageExpense + "\n" + trace);
    }

    private void observeThreat(ServerLevel level, UUID id, boolean skeleton) {
        CitizenRecord officer = town.citizens.get(officerId);
        if (officer != null && PoliceDuty.DUTY_RESPONSE.equals(officer.policeDuty)
                && id.equals(officer.policeTargetId)) {
            if (skeleton) sawSkeleton = true;
            else sawPillager = true;
        }
        Mob mob = level.getEntity(id) instanceof Mob m ? m : null;
        CitizenEntity body = citizen(level, officer);
        if (mob != null && body != null && officer != null && PoliceDuty.DUTY_RESPONSE.equals(officer.policeDuty)
                && mob.getHealth() < mob.getMaxHealth() - 0.01F) {
            if (skeleton) sawSkeleton = true;
            else sawPillager = true;
        }
    }

    private boolean officerReturned() {
        CitizenRecord officer = town.citizens.get(officerId);
        return officer != null && (PoliceDuty.DUTY_PATROL.equals(officer.policeDuty)
                || PoliceDuty.DUTY_STANDBY.equals(officer.policeDuty))
                && officer.policeTargetId == null;
    }

    private int dueWages(ServerLevel level) {
        int due = 0;
        for (CitizenRecord record : town.aliveCitizens()) {
            if (record.jobId == null || record.jobId.isBlank()) continue;
            int wage = TownEconomy.jobWage(record.jobId);
            if (wage <= 0) continue;
            if (PoliceDuty.isPolice(record) && !PoliceDuty.eligibleForWage(level, town, record)) continue;
            due += wage;
        }
        for (var member : town.members.values()) {
            if (member.jobId == null || member.jobId.isBlank()) continue;
            int wage = TownEconomy.jobWage(member.jobId);
            if (wage > 0) due += wage;
        }
        return due;
    }

    private void beginDeskClick(ServerLevel level, ServerPlayer player, String kind) {
        BlockPos desk = station.anchorPos();
        check(level.getBlockState(desk).getBlock() instanceof StationBlock, "duty desk missing");
        player.teleportTo(desk.getX() + 0.5D, desk.getY(), desk.getZ() + 1.5D);
        chat.clear();
        BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(desk), Direction.NORTH, desk, false);
        InteractionResult result = player.gameMode.useItemOn(player, level, ItemStack.EMPTY, InteractionHand.MAIN_HAND, hit);
        if (!result.consumesAction()) {
            result = level.getBlockState(desk).useWithoutItem(level, player, hit);
        }
        check(result.consumesAction(), "duty desk right-click not handled result=" + result);
        pendingClick = kind;
        clickWait = 8;
        note("RIGHT-CLICK kind=" + kind + " live=" + PoliceDuty.stationStatus(level, town, station));
    }

    private void finishPendingClick(net.minecraft.server.MinecraftServer server, ServerLevel level, ServerPlayer player) {
        if ("citizens".equals(pendingClick)) {
            pendingClick = "";
            check(chat.stream().anyMatch(line -> line.contains("撤退休整")),
                    "retreat citizens text missing, chat=" + chat);
            note("CITIZENS RESULT retreat chat=" + chat);
            beginDeskClick(level, player, "retreat");
            return;
        }
        pendingClick = "";
        check(chat.stream().anyMatch(line -> line.contains("警察局") && line.contains("撤退")),
                "retreat desk message missing, chat=" + chat);
        sawRetreatUi = true;
        if (town != null && town.center != null) {
            player.teleportTo(town.center.getX() + 0.5D, town.center.getY(), town.center.getZ() + 0.5D);
        }
        note("RIGHT-CLICK RESULT retreat chat=" + chat);
    }

    private UUID keptThreat() {
        if (phase >= 9 && phase <= 11) return retreatThreat;
        if (phase == 12 || phase == 13) return skeletonId;
        if (phase == 14 || phase == 15) return pillagerId;
        return null;
    }

    private void clearHostiles(ServerLevel level, UUID keep) {
        List<Entity> drop = new ArrayList<>();
        for (Entity entity : level.getAllEntities()) {
            if (entity instanceof Enemy && entity.isAlive() && !(entity instanceof CitizenEntity)
                    && (keep == null || !keep.equals(entity.getUUID()))) {
                drop.add(entity);
            }
        }
        for (Entity entity : drop) entity.discard();
    }

    private void prepareWorld(net.minecraft.server.MinecraftServer server, ServerLevel level) {
        server.setDifficulty(Difficulty.EASY, true);
        // Stay inside the current wage slot and keep night so skeletons do not burn.
        long slot = Banknotes.wageSlot(level.getDayTime());
        level.setDayTime(18000L + slot * WAGE_PERIOD);
        level.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(false, server);
        level.getGameRules().getRule(GameRules.RULE_DAYLIGHT).set(false, server);
    }

    private Zombie spawnZombie(ServerLevel level) {
        BlockPos near = PoliceDuty.patrolPos(station, 0);
        Zombie zombie = EntityType.ZOMBIE.create(level);
        check(zombie != null, "zombie create");
        zombie.moveTo(near.getX() + 0.5D, near.getY(), near.getZ() + 1.5D, 0.0F, 0.0F);
        zombie.setPersistenceRequired();
        zombie.setBaby(false);
        check(level.addFreshEntity(zombie), "zombie spawn");
        return zombie;
    }

    private Skeleton spawnSkeleton(ServerLevel level) {
        BlockPos near = PoliceDuty.patrolPos(station, 0);
        Skeleton skeleton = EntityType.SKELETON.create(level);
        check(skeleton != null, "skeleton create");
        skeleton.moveTo(near.getX() + 0.5D, near.getY(), near.getZ() + 1.5D, 0.0F, 0.0F);
        skeleton.setPersistenceRequired();
        check(level.addFreshEntity(skeleton), "skeleton spawn");
        check(PoliceDuty.isHostileThreat(skeleton), "skeleton not hostile");
        check(PoliceDuty.inDetectRange(town, station, skeleton), "skeleton outside detect");
        return skeleton;
    }

    private Pillager spawnPillager(ServerLevel level) {
        BlockPos near = PoliceDuty.patrolPos(station, 1);
        Pillager pillager = EntityType.PILLAGER.create(level);
        check(pillager != null, "pillager create");
        pillager.moveTo(near.getX() + 0.5D, near.getY(), near.getZ() + 1.5D, 0.0F, 0.0F);
        pillager.setPersistenceRequired();
        check(level.addFreshEntity(pillager), "pillager spawn");
        check(PoliceDuty.isHostileThreat(pillager), "pillager not hostile");
        check(PoliceDuty.inDetectRange(town, station, pillager), "pillager outside detect");
        return pillager;
    }

    private Zombie zombie(ServerLevel level, UUID id) {
        return id != null && level.getEntity(id) instanceof Zombie z ? z : null;
    }

    private Skeleton skeleton(ServerLevel level) {
        return skeletonId != null && level.getEntity(skeletonId) instanceof Skeleton s ? s : null;
    }

    private Pillager pillager(ServerLevel level) {
        return pillagerId != null && level.getEntity(pillagerId) instanceof Pillager p ? p : null;
    }

    private List<CitizenRecord> officers() {
        List<CitizenRecord> list = new ArrayList<>();
        for (CitizenRecord r : town.aliveCitizens()) if (PoliceDuty.isPolice(r)) list.add(r);
        return list;
    }

    private int policeCount() { return officers().size(); }

    private CitizenEntity citizen(ServerLevel level, CitizenRecord r) {
        return r != null && level.getEntity(r.entityId) instanceof CitizenEntity c ? c : null;
    }

    private String summary(ServerLevel level) {
        StringBuilder sb = new StringBuilder("treasury=" + town.treasuryYuan);
        for (CitizenRecord r : town.citizenList()) {
            CitizenEntity e = citizen(level, r);
            sb.append(" | ").append(r.name).append(" job=").append(r.jobId)
                    .append(" duty=").append(r.policeDuty).append(" sav=").append(r.savings)
                    .append(" hp=").append(e == null ? "?" : String.format("%.1f", e.getHealth()));
        }
        return sb.toString();
    }

    private BuildingInstance place(ServerLevel level, int lv, int facing, int x, int z) {
        BuildingType type = CivitasData.resolveBuilding(town, "police_station");
        check(type != null, "police blueprint missing");
        BuildingInstance b = new BuildingInstance(UUID.randomUUID(), type.id(), x, town.center.getY(), z, facing, BuildingStatus.COMPLETE);
        b.level = lv;
        b.totalSteps = type.buildSteps(lv).size();
        TownStructures.placeInstant(level, b);
        b.status = BuildingStatus.COMPLETE;
        town.buildings.put(b.id, b);
        return b;
    }

    private void spawn(ServerLevel level, String name, int dz) {
        CitizenEntity c = CitizenEntity.create(level, town.id, name, spawned.size(), "", null);
        check(c != null, "citizen create");
        c.moveTo(town.center.getX() + 6.5, town.center.getY(), town.center.getZ() + dz + 0.5, 0, 0);
        CitizenRecord record = new CitizenRecord(c.getUUID(), name, spawned.size());
        record.jobId = "";
        town.citizens.put(record.entityId, record);
        check(level.addFreshEntity(c), "spawn");
        spawned.add(c.getUUID());
    }

    private void command(net.minecraft.server.MinecraftServer server, ServerPlayer player, String command) {
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withEntity(player), command);
        note("CMD /" + command);
    }

    private void next() { phase++; phaseTick = 0; }

    private void note(String message) {
        trace.append(ticks).append(" [p").append(phase).append("] ").append(message).append("\n");
        Civitas.LOGGER.info("SMOKE {} {}", ticks, message);
    }

    private void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
    private void finish(String result) { try { Files.writeString(Path.of("result-" + run + ".txt"), result + "\n"); } catch (Exception ignored) {} finished = true; }
}
