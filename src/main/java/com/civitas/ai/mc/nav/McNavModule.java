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
                            NavigationAdapter.ArrivalCondition.standard(),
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
