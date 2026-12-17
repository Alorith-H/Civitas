package com.civitas.ai.mc.nav;

import com.civitas.ai.core.ClaimToken;
import com.civitas.ai.core.ControlMode;
import com.civitas.ai.core.TargetKey;
import com.civitas.ai.mc.AiModuleSlot;
import com.civitas.ai.mc.CivitasAiRuntime;
import com.civitas.ai.mc.CivitasWorldModule;
import com.civitas.ai.nav.AccessRegistry;
import com.civitas.ai.nav.BuildTargetRegistry;
import com.civitas.ai.nav.FailureCooldown;
import com.civitas.ai.nav.NavVec;
import com.civitas.ai.nav.NavigationAdapter;
import com.civitas.ai.nav.SpatialReservationManager;
import com.civitas.ai.nav.StallDetector;
import com.civitas.ai.nav.StandPoint;
import com.civitas.ai.nav.StandSelector;
import com.civitas.ai.nav.TemporaryAccess;
import com.civitas.entity.CitizenEntity;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;

/**
 * Module 2. It is registered as {@code nav} and stores corridor state in
 * {@link AiModuleSlot#NAV}.
 *
 * <p>{@link #tick} runs only after the bridge has already decided this
 * dimension may drive NEW control. Each citizen is checked again with
 * {@link CivitasAiRuntime#isNewAiEnabled(UUID)}. LEGACY citizens are not
 * pathed, and their {@code CitizenGoal} stays attached.</p>
 *
 * <p>Module 3 should take recovered corridor items from {@link #pendingRefunds}
 * and should not issue a second {@code moveTo} while this module owns a NEW
 * citizen. Settlement state belongs in {@link AiModuleSlot#SETTLE}.</p>
 */
public final class McNavModule implements CivitasWorldModule {
    private static final Map<ServerLevel, LevelNav> LEVELS = new IdentityHashMap<>();

    private McNavModule() {
    }

    public static void install() {
        if (CivitasAiRuntime.isModuleReady(AiModuleSlot.NAV)) {
            return;
        }
        CivitasAiRuntime.registerModule(new McNavModule());
    }

    public static void onLevelUnloaded(net.neoforged.neoforge.event.level.LevelEvent.Unload event) {
        if (event.getLevel() instanceof ServerLevel level) {
            flush(level);
        }
    }

    public static void onServerStopping(net.neoforged.neoforge.event.server.ServerStoppingEvent event) {
        for (ServerLevel level : List.copyOf(LEVELS.keySet())) {
            flush(level);
        }
        LEVELS.clear();
    }

    public static List<String> pendingRefunds(ServerLevel level) {
        LevelNav nav = LEVELS.get(level);
        return nav == null ? List.of() : List.copyOf(nav.refunds);
    }

    /**
     * Hands corridor refunds to settlement exactly once. The caller must place
     * every returned item into a backpack or a tracked drop.
     */
    public static List<String> drainPendingRefunds(ServerLevel level) {
        LevelNav nav = LEVELS.get(level);
        return nav == null ? List.of() : nav.drainRefunds();
    }

    /**
     * The only movement entry for later modules. Supply and construction call
     * this; they do not touch {@code PathNavigation} themselves.
     */
    public static McNavControl.Drive requestMove(
            ServerLevel level,
            CivitasAiRuntime runtime,
            CitizenEntity citizen,
            com.civitas.ai.core.ClaimToken token,
            com.civitas.ai.nav.StandPoint stand) {
        return requestMove(level, runtime, citizen, token, stand, McNavPace.WALK_SPEED);
    }

    public static McNavControl.Drive requestMove(
            ServerLevel level,
            CivitasAiRuntime runtime,
            CitizenEntity citizen,
            com.civitas.ai.core.ClaimToken token,
            com.civitas.ai.nav.StandPoint stand,
            double speed) {
        if (level == null || runtime == null || citizen == null || token == null || stand == null) {
            return McNavControl.Drive.SKIPPED_LEGACY;
        }
        return nav(level).request(level, runtime, citizen, token, stand, speed);
    }

    static LevelNav nav(ServerLevel level) {
        return LEVELS.computeIfAbsent(level, LevelNav::new);
    }

    private static void flush(ServerLevel level) {
        LevelNav nav = LEVELS.remove(level);
        if (nav == null || level.getServer() == null) {
            return;
        }
        CivitasAiRuntime runtime = CivitasAiRuntime.get(level);
        nav.flush(runtime);
    }

    @Override
    public String id() {
        return "nav";
    }

    @Override
    public int index() {
        return 2;
    }

    @Override
    public String displayName() {
        return "寻路与攀爬";
    }

    @Override
    public void tick(ServerLevel level, CivitasAiRuntime runtime) {
        LevelNav nav = nav(level);
        nav.ensureLoaded(runtime);
        for (CitizenEntity citizen : level.getEntities(
                net.minecraft.world.level.entity.EntityTypeTest.forClass(CitizenEntity.class),
                entity -> true)) {
            UUID townId = citizen.townId();
            if (townId == null || !runtime.isNewAiEnabled(townId)) {
                continue;
            }
            nav.tickCitizen(level, runtime, citizen);
        }
        nav.flush(runtime);
    }

    /**
     * Per-dimension protocol objects. Tests reach this through package methods
     * so save/load and ownership can be checked without a live entity path.
     */
    static final class LevelNav {
        private final AccessRegistry registry = new AccessRegistry();
        private final BuildTargetRegistry buildTargets = new BuildTargetRegistry();
        private final SpatialReservationManager reservations = new SpatialReservationManager();
        private final StandSelector stands = new StandSelector(buildTargets, reservations);
        private final FailureCooldown cooldowns = new FailureCooldown(20L, 200L);
        private final List<TemporaryAccess> corridors = new ArrayList<>();
        private final List<String> refunds = new ArrayList<>();
        private final List<TargetKey> targetKeys = new ArrayList<>();
        private final List<String> targetTasks = new ArrayList<>();
        private final Map<String, NavigationAdapter> adapters = new java.util.LinkedHashMap<>();
        private final Map<String, StallDetector> stalls = new java.util.LinkedHashMap<>();
        private final Map<String, Long> stallSequence = new java.util.LinkedHashMap<>();
        private boolean loaded;
        private boolean dirty;

        LevelNav(ServerLevel level) {
        }

        void ensureLoaded(CivitasAiRuntime runtime) {
            if (loaded) {
                return;
            }
            CompoundTag slot = runtime.moduleSlot(AiModuleSlot.NAV);
            McNavAccess.Bundle bundle = McNavAccess.readBundle(slot);
            corridors.clear();
            corridors.addAll(bundle.corridors());
            for (TemporaryAccess access : corridors) {
                registry.register(access);
            }
            refunds.clear();
            refunds.addAll(bundle.refunds());
            targetKeys.clear();
            targetTasks.clear();
            loaded = true;
            dirty = false;
        }

        void flush(CivitasAiRuntime runtime) {
            if (!loaded || !dirty) {
                return;
            }
            runtime.putModuleSlot(AiModuleSlot.NAV, McNavAccess.writeBundle(
                    corridors, refunds, targetKeys, targetTasks, cooldowns));
            dirty = false;
        }

        void tickCitizen(ServerLevel level, CivitasAiRuntime runtime, CitizenEntity citizen) {
            NavigationAdapter adapter = adapters.get(citizen.getStringUUID());
            if (adapter == null) {
                return;
            }
            adapter.tick();
            NavigationAdapter.Request active = adapter.activeRequest();
            if (active == null) {
                return;
            }
            openNextDoor(level, citizen);
            if (citizen.townId() == null || !runtime.isNewAiEnabled(citizen.townId())
                    || !McNavControl.controlsOwned(adapter.control(), active.claim())) {
                citizen.getNavigation().stop();
                adapter.stop(active.claim(), active.sequence(), "nav released");
                return;
            }
            NavVec actual = new NavVec(citizen.getX(), citizen.getY(), citizen.getZ());
            double distance = actual.distanceTo(active.targetStand().center());
            boolean moving = !citizen.getNavigation().isDone();
            boolean face = McNavPassage.canStand(level, new net.minecraft.core.BlockPos(
                    active.targetStand().cell().x(), active.targetStand().cell().y(),
                    active.targetStand().cell().z()));
            var arrival = McNavControl.arrive(
                    active.targetStand(), actual, active.arrival().tolerance(),
                    active.targetStand().targetKey(), active.arrival().requireLineOfSight(),
                    moving || distance <= active.arrival().tolerance(), face);
            if (arrival.arrived()) {
                adapter.markProgress();
                citizen.getNavigation().stop();
                adapter.stop(active.claim(), active.sequence(), "arrived");
                return;
            }
            String id = citizen.getStringUUID();
            StallDetector stall = stalls.computeIfAbsent(id,
                    ignored -> new StallDetector(20, 3, 0.05D, 0.05D));
            if (!Long.valueOf(active.sequence()).equals(stallSequence.get(id))) {
                stall.reset(level.getGameTime(), actual, distance);
                stallSequence.put(id, active.sequence());
            }
            StallDetector.Decision decision = stall.observe(
                    level.getGameTime(), actual, distance,
                    moving ? StallDetector.PathState.PROGRESSING : StallDetector.PathState.BLOCKED);
            if (decision.failed()) {
                cooldowns.recordFailure(active.targetStand().targetKey(),
                        FailureCooldown.Reason.UNREACHABLE, 0L, level.getGameTime());
                dirty = true;
                citizen.getNavigation().stop();
                adapter.stop(active.claim(), active.sequence(), "stall failed");
            }
        }

        private static void openNextDoor(ServerLevel level, CitizenEntity citizen) {
            var path = citizen.getNavigation().getPath();
            if (path == null || path.isDone()) return;
            int from = Math.max(0, path.getNextNodeIndex());
            int to = Math.min(path.getNodeCount(), from + 2);
            for (int i = from; i < to; i++) {
                var node = path.getNode(i);
                for (int yOffset = 0; yOffset <= 1; yOffset++) {
                    tryOpenDoor(level, citizen, new net.minecraft.core.BlockPos(
                            node.x, node.y + yOffset, node.z));
                }
            }
            // DoorInteractGoal inspects only two path nodes and can miss a
            // recessed doorway once our exact path starts a few tiles away.
            // Open adjacent wooden doors along the current NEW route too.
            net.minecraft.core.BlockPos feet = citizen.blockPosition();
            for (int dy = 0; dy <= 1; dy++) {
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        tryOpenDoor(level, citizen, feet.offset(dx, dy, dz));
                    }
                }
            }
        }

        private static void tryOpenDoor(ServerLevel level, CitizenEntity citizen,
                                        net.minecraft.core.BlockPos doorPos) {
            net.minecraft.world.level.block.state.BlockState state = level.getBlockState(doorPos);
            if (!(state.getBlock() instanceof net.minecraft.world.level.block.DoorBlock door)
                    || !net.minecraft.world.level.block.DoorBlock.isWoodenDoor(state)) {
                return;
            }
            if (citizen.distanceToSqr(doorPos.getX() + 0.5D, citizen.getY(),
                    doorPos.getZ() + 0.5D) > 6.25D) {
                return;
            }
            net.minecraft.core.BlockPos lower = state.getValue(net.minecraft.world.level.block.DoorBlock.HALF)
                    == net.minecraft.world.level.block.state.properties.DoubleBlockHalf.LOWER
                    ? doorPos : doorPos.below();
            net.minecraft.world.level.block.state.BlockState lowerState = level.getBlockState(lower);
            if (lowerState.getBlock() instanceof net.minecraft.world.level.block.DoorBlock lowerDoor
                    && net.minecraft.world.level.block.DoorBlock.isWoodenDoor(lowerState)
                    && !lowerState.getValue(net.minecraft.world.level.block.DoorBlock.OPEN)) {
                lowerDoor.setOpen(citizen, level, lowerState, lower, true);
            }
            net.minecraft.core.BlockPos upper = lower.above();
            net.minecraft.world.level.block.state.BlockState upperState = level.getBlockState(upper);
            if (upperState.getBlock() instanceof net.minecraft.world.level.block.DoorBlock upperDoor
                    && net.minecraft.world.level.block.DoorBlock.isWoodenDoor(upperState)
                    && !upperState.getValue(net.minecraft.world.level.block.DoorBlock.OPEN)) {
                upperDoor.setOpen(citizen, level, upperState, upper, true);
            }
        }

        McNavControl.Drive request(
                ServerLevel level,
                CivitasAiRuntime runtime,
                CitizenEntity citizen,
                ClaimToken token,
                StandPoint stand,
                double speed) {
            boolean enabled = citizen.townId() != null && runtime.isNewAiEnabled(citizen.townId());
            boolean owned = enabled && McNavControl.tryOwn(
                    runtime.owners(), token.citizenId(), token.taskId(), ControlMode.NEW, level.getGameTime());
            NavigationAdapter adapter = adapter(citizen, level);
            boolean controls = false;
            if (enabled && owned && token.ownerSystem() == ControlMode.NEW) {
                try {
                    long sequence = adapter.activeRequest() == null
                            ? adapter.pathComputeCount() + 1L
                            : adapter.activeRequest().sequence() + 1L;
                    NavigationAdapter.Speed pace = speed >= McNavPace.SPRINT_SPEED
                            ? NavigationAdapter.Speed.SPRINT : NavigationAdapter.Speed.WALK;
                    adapter.requestPath(new NavigationAdapter.Request(
                            token, stand, pace,
                            // 0.75 would accept the previous cell's edge before
                            // blockPosition() crosses into a one-block-adjacent stand.
                            new NavigationAdapter.ArrivalCondition(true, false, 0.5D),
                            null, Math.max(1L, sequence),
                            200L, level.getGameTime(), NavigationAdapter.MoveKind.PATH));
                    controls = McNavControl.controlsOwned(adapter.control(), token);
                } catch (RuntimeException failure) {
                    controls = false;
                }
            }
            boolean face = McNavPassage.canStand(level, new net.minecraft.core.BlockPos(
                    stand.cell().x(), stand.cell().y(), stand.cell().z()));
            McNavControl.Drive drive = McNavControl.decide(enabled, owned, controls, face, face);
            if (drive != McNavControl.Drive.ACCEPTED) {
                if (adapter.activeRequest() != null) {
                    adapter.stop(token, adapter.activeRequest().sequence(), "nav gate");
                }
                return drive;
            }
            boolean moved = McNavWorld.moveToStand(citizen, adapter.control(), token, stand,
                    speed > 0.0D ? speed : McNavPace.WALK_SPEED);
            if (!moved) {
                NavigationAdapter.Request active = adapter.activeRequest();
                if (active != null) {
                    adapter.stop(token, active.sequence(), "moveTo rejected");
                }
                return McNavControl.Drive.ARRIVAL_REJECTED;
            }
            return McNavControl.Drive.ACCEPTED;
        }

        StandSelector stands() {
            return stands;
        }

        BuildTargetRegistry buildTargets() {
            return buildTargets;
        }

        void protectTarget(TargetKey key, String taskId) {
            buildTargets.activate(key, taskId);
            targetKeys.add(key);
            targetTasks.add(taskId);
            dirty = true;
        }

        void addCorridor(TemporaryAccess access) {
            registry.register(access);
            corridors.add(access);
            dirty = true;
        }

        List<String> refunds() {
            return refunds;
        }

        void addRefund(String itemId) {
            if (McNavMaterials.allowedCorridorItem(itemId)) {
                refunds.add(itemId);
                dirty = true;
            }
        }

        List<String> drainRefunds() {
            if (refunds.isEmpty()) {
                return List.of();
            }
            List<String> taken = List.copyOf(refunds);
            refunds.clear();
            dirty = true;
            return taken;
        }

        private NavigationAdapter adapter(CitizenEntity citizen, ServerLevel level) {
            String id = citizen.getStringUUID();
            return adapters.computeIfAbsent(id, ignored -> new NavigationAdapter(
                    id,
                    token -> token.ownerSystem() == ControlMode.NEW,
                    new com.civitas.ai.nav.ControlArbiter(),
                    level::getGameTime));
        }
    }
}
