package com.civitas.ai.mc;

import com.civitas.ai.core.ClaimToken;
import com.civitas.ai.core.ControlMode;
import com.civitas.ai.mc.build.McBuildModule;
import com.civitas.ai.mc.nav.McNavControl;
import com.civitas.ai.mc.nav.McNavModule;
import com.civitas.ai.mc.nav.McNavPace;
import com.civitas.ai.mc.need.McNeedLedger;
import com.civitas.ai.mc.need.McNeedModule;
import com.civitas.ai.mc.settle.McSettleModule;
import com.civitas.ai.nav.GridPos;
import com.civitas.ai.nav.StandPoint;
import com.civitas.entity.CitizenEntity;
import com.civitas.data.BuildingType;
import com.civitas.town.BuildingInstance;
import com.civitas.town.Town;
import com.civitas.town.TownSavedData;
import com.civitas.town.TownStructures;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FenceBlock;
import net.minecraft.world.level.block.WallBlock;
import net.minecraft.world.level.block.state.BlockState;

/** Builds a live town snapshot and runs {@link NewTownBrain} for every NEW town. */
public final class NewTownLive {
    private static final Map<ServerLevel, NewTownScan.Memory> GROVES = new IdentityHashMap<>();
    private static final Set<String> LEVELLED = new HashSet<>();

    private NewTownLive() {
    }

    public static void tick(ServerLevel level, CivitasAiRuntime runtime) {
        if (level == null || runtime == null || !runtime.drivesThisLevel()) {
            return;
        }
        TownSavedData towns = TownSavedData.get(level.getServer());
        List<CitizenEntity> citizens = new ArrayList<>();
        for (CitizenEntity citizen : level.getEntities(
                net.minecraft.world.level.entity.EntityTypeTest.forClass(CitizenEntity.class),
                entity -> true)) {
            citizens.add(citizen);
        }
        McNeedLedger ledger = McNeedModule.ledger(level);
        ledger.beginFrame();
        var session = McSettleModule.session(level);
        NewTownScan.Memory memory = GROVES.computeIfAbsent(level, ignored -> new NewTownScan.Memory());
        for (Town town : towns.towns()) {
            if (town == null || town.dimension == null || !town.dimension.equals(level.dimension())) {
                continue;
            }
            if (!runtime.isNewAiEnabled(town.id)) {
                continue;
            }
            String townKey = town.id.toString();
            List<NewTownBrain.Body> people = new ArrayList<>();
            for (CitizenEntity citizen : citizens) {
                if (town.id.equals(citizen.townId())) {
                    people.add(new LiveBody(level, runtime, citizen, townKey));
                }
            }
            List<NewTownBrain.Site> sites = new ArrayList<>();
            for (BuildingInstance building : town.buildings.values()) {
                if (building == null || building.status == null || !building.status.underWorks()) {
                    continue;
                }
                TownStructures.BuildTarget target = TownStructures.currentBuildTarget(building);
                if (target == null || target.itemId() == null || target.itemId().isBlank()) {
                    continue;
                }
                McBuildModule.noteSite(level, building.id.toString(), target.itemId());
                sites.add(new LiveSite(level, building, target));
            }
            BlockPos origin = town.center != null ? town.center
                    : people.isEmpty() ? BlockPos.ZERO : ((LiveBody) people.get(0)).feet();
            NewTownBrain.tick(true, people, sites, new LiveGrove(level, memory, origin, level.getGameTime()),
                    runtime.owners(), ledger, session, townKey);
            if (!people.isEmpty()) {
                McNeedModule.note(level);
            }
        }
    }

    private static final class LiveBody implements NewTownBrain.Body {
        private final ServerLevel level;
        private final CivitasAiRuntime runtime;
        private final CitizenEntity citizen;
        private final String townKey;
        private int goalX = Integer.MIN_VALUE;
        private int goalY;
        private int goalZ;
        private int stuck;
        private BlockPos lastFeet;

        private LiveBody(ServerLevel level, CivitasAiRuntime runtime, CitizenEntity citizen, String townKey) {
            this.level = level;
            this.runtime = runtime;
            this.citizen = citizen;
            this.townKey = townKey;
        }

        @Override
        public String id() {
            return citizen.getStringUUID();
        }

        @Override
        public String job() {
            return citizen.jobId() == null ? "" : citizen.jobId();
        }

        @Override
        public int x() {
            return citizen.blockPosition().getX();
        }

        @Override
        public int y() {
            return citizen.blockPosition().getY();
        }

        @Override
        public int z() {
            return citizen.blockPosition().getZ();
        }

        @Override
        public int count(String itemId) {
            return citizen.countItem(itemId);
        }

        @Override
        public void give(String itemId, int count) {
            net.minecraft.resources.ResourceLocation id = net.minecraft.resources.ResourceLocation.tryParse(itemId);
            var item = id == null ? null : net.minecraft.core.registries.BuiltInRegistries.ITEM.get(id);
            if (item == null || count <= 0) {
                return;
            }
            citizen.addItem(new ItemStack(item, count));
        }

        @Override
        public boolean take(String itemId, int count) {
            return !citizen.removeItem(itemId, count).isEmpty();
        }

        private BlockPos feet() {
            return citizen.blockPosition();
        }

        @Override
        public void moveTo(int x, int y, int z) {
            BlockPos feet = citizen.blockPosition();
            int horizontal = Math.max(Math.abs(x - feet.getX()), Math.abs(z - feet.getZ()));
            boolean liquid = citizen.isInWater() || citizen.isInLava();
            boolean climbing = citizen.onClimbable();
            double speed = McNavPace.speed(horizontal, climbing, liquid, citizen.hunger(), citizen.energy());
            citizen.setSprinting(McNavPace.sprint(horizontal, climbing, liquid, citizen.hunger(), citizen.energy()));
            if (horizontal > 32) {
                var follow = citizen.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.FOLLOW_RANGE);
                if (follow != null) {
                    follow.setBaseValue(Math.min(128.0D, horizontal + 16.0D));
                }
            }
            boolean sameGoal = goalX == x && goalY == y && goalZ == z;
            if (sameGoal && feet.equals(lastFeet)) {
                stuck++;
            } else {
                stuck = 0;
            }
            lastFeet = feet.immutable();
            if (stuck >= 20) {
                nudge(feet);
                stuck = 0;
                return;
            }
            if (sameGoal && !citizen.getNavigation().isDone()) {
                return;
            }
            goalX = x;
            goalY = y;
            goalZ = z;
            ClaimToken token = new ClaimToken("new-town-" + townKey, citizen.getStringUUID(),
                    1L, 0L, 1_000_000_000L, ControlMode.NEW);
            StandPoint stand = new StandPoint(level.dimension().location().toString(), new GridPos(x, y, z));
            McNavControl.Drive drive = McNavModule.requestMove(level, runtime, citizen, token, stand, speed);
            if (drive != McNavControl.Drive.ACCEPTED) {
                citizen.getNavigation().moveTo(x + 0.5D, y, z + 0.5D, speed);
            }
        }

        private void nudge(BlockPos feet) {
            citizen.getNavigation().stop();
            int step = citizen.tickCount % 4;
            int ox = step == 0 ? 1 : step == 1 ? -1 : 0;
            int oz = step == 2 ? 1 : step == 3 ? -1 : 0;
            BlockPos side = feet.offset(ox, 0, oz);
            boolean sideBlocked = !level.getBlockState(side).isAir();
            boolean headRoom = level.getBlockState(feet.above()).isAir();
            if (sideBlocked && headRoom) {
                citizen.setJumping(true);
                citizen.getNavigation().moveTo(feet.getX() + 0.5D, feet.getY() + 1.0D, feet.getZ() + 0.5D, 0.85D);
                return;
            }
            citizen.getNavigation().moveTo(side.getX() + 0.5D, side.getY(), side.getZ() + 0.5D, 0.85D);
        }

        @Override
        public void activity(String text) {
            citizen.setActivity(text);
        }
    }

    private static final class LiveSite implements NewTownBrain.Site {
        private final ServerLevel level;
        private final BuildingInstance building;
        private final TownStructures.BuildTarget target;
        private Survey survey;

        private LiveSite(ServerLevel level, BuildingInstance building, TownStructures.BuildTarget target) {
            this.level = level;
            this.building = building;
            this.target = target;
        }

        private Survey survey() {
            if (survey == null) {
                survey = Survey.of(level, building);
            }
            return survey;
        }

        @Override
        public String id() {
            return building.id.toString();
        }

        @Override
        public String itemId() {
            return target.itemId();
        }

        @Override
        public int x() {
            return target.pos().getX();
        }

        @Override
        public int y() {
            return target.pos().getY();
        }

        @Override
        public int z() {
            return target.pos().getZ();
        }

        @Override
        public boolean alreadyBuilt() {
            boolean same = TownStructures.equivalent(level.getBlockState(target.pos()), target.state());
            if (same) {
                McBuildModule.releasePlayerLock(level, target.pos().getX(), target.pos().getY(), target.pos().getZ());
            }
            return same;
        }

        @Override
        public boolean complete() {
            if (!level.hasChunkAt(target.pos())) {
                return false;
            }
            TownStructures.Placement placement = TownStructures.placeTarget(level, building, target);
            return placement != TownStructures.Placement.BLOCKED;
        }

        @Override
        public boolean needsLeveling() {
            if (LEVELLED.contains(building.id.toString())) {
                return false;
            }
            Survey found = survey();
            if (found.clutter == null && found.locked == null && found.hole == null) {
                LEVELLED.add(building.id.toString());
                return false;
            }
            return true;
        }

        @Override
        public boolean waitingOnPlayer() {
            Survey found = survey();
            return found.clutter == null && found.locked != null;
        }

        @Override
        public NewTownBrain.Pos clutter() {
            return survey().clutter;
        }

        @Override
        public String clutterDrop() {
            return dropAt(survey().clutter);
        }

        @Override
        public boolean digClutter() {
            return dig(survey().clutter);
        }

        @Override
        public NewTownBrain.Pos hole() {
            return survey().hole;
        }

        @Override
        public boolean fillHole(String itemId) {
            NewTownBrain.Pos hole = survey().hole;
            if (hole == null) {
                return false;
            }
            BlockPos pos = new BlockPos(hole.x(), hole.y(), hole.z());
            if (!level.hasChunkAt(pos) || McBuildModule.playerLocked(level, pos.getX(), pos.getY(), pos.getZ())) {
                return false;
            }
            BlockState fill = NewTownBrain.COBBLE.equals(itemId)
                    ? Blocks.COBBLESTONE.defaultBlockState()
                    : Blocks.DIRT.defaultBlockState();
            boolean placed = level.setBlock(pos, fill, 3);
            survey = null;
            return placed;
        }

        @Override
        public boolean obstructed() {
            if (alreadyBuilt() || !level.hasChunkAt(target.pos())) {
                return false;
            }
            BlockState state = level.getBlockState(target.pos());
            return !state.isAir() && !protectedBlock(building, target.pos(), state);
        }

        @Override
        public boolean cellLocked() {
            BlockPos pos = focus();
            return pos != null && McBuildModule.playerLocked(level, pos.getX(), pos.getY(), pos.getZ());
        }

        @Override
        public String obstructionDrop() {
            if (!level.hasChunkAt(target.pos())) {
                return null;
            }
            return dropId(level.getBlockState(target.pos()));
        }

        @Override
        public boolean digObstruction() {
            if (!obstructed() || cellLocked()) {
                return false;
            }
            BlockState state = level.getBlockState(target.pos());
            if (unbreakable(level, target.pos(), state)) {
                return false;
            }
            return level.setBlock(target.pos(), Blocks.AIR.defaultBlockState(), 3);
        }

        private BlockPos focus() {
            if (survey != null && survey.clutter != null) {
                return new BlockPos(survey.clutter.x(), survey.clutter.y(), survey.clutter.z());
            }
            return target.pos();
        }

        private String dropAt(NewTownBrain.Pos pos) {
            if (pos == null) {
                return null;
            }
            BlockPos block = new BlockPos(pos.x(), pos.y(), pos.z());
            if (!level.hasChunkAt(block)) {
                return null;
            }
            return dropId(level.getBlockState(block));
        }

        private boolean dig(NewTownBrain.Pos pos) {
            if (pos == null) {
                return false;
            }
            BlockPos block = new BlockPos(pos.x(), pos.y(), pos.z());
            if (!level.hasChunkAt(block) || McBuildModule.playerLocked(level, block.getX(), block.getY(), block.getZ())) {
                return false;
            }
            BlockState state = level.getBlockState(block);
            if (unbreakable(level, block, state) || protectedBlock(building, block, state)) {
                return false;
            }
            boolean cleared = level.setBlock(block, Blocks.AIR.defaultBlockState(), 3);
            survey = null;
            return cleared;
        }
    }

    private record Survey(NewTownBrain.Pos clutter, NewTownBrain.Pos locked, NewTownBrain.Pos hole) {
        private static Survey of(ServerLevel level, BuildingInstance building) {
            BuildingType type = building.type();
            if (type == null) {
                return new Survey(null, null, null);
            }
            int[] size = building.footprint();
            int height = Math.max(1, type.sizeY());
            Set<BlockPos> keep = new HashSet<>();
            for (BuildingType.BuildStep step : type.buildSteps(building.level)) {
                TownStructures.BuildTarget planned = TownStructures.targetFor(building, step);
                if (planned != null && level.hasChunkAt(planned.pos())
                        && TownStructures.equivalent(level.getBlockState(planned.pos()), planned.state())) {
                    keep.add(planned.pos());
                }
            }
            keep.addAll(building.ringPosts);
            if (building.hasSiteChest) {
                keep.add(new BlockPos(building.siteChestX, building.siteChestY, building.siteChestZ));
            }
            NewTownBrain.Pos clutter = null;
            NewTownBrain.Pos locked = null;
            NewTownBrain.Pos hole = null;
            int spanX = Math.min(size[0], 48);
            int spanZ = Math.min(size[1], 48);
            int spanY = Math.min(height, 32);
            for (int dx = 0; dx < spanX; dx++) {
                for (int dz = 0; dz < spanZ; dz++) {
                    int x = building.originX + dx;
                    int z = building.originZ + dz;
                    BlockPos below = new BlockPos(x, building.originY - 1, z);
                    if (hole == null && level.hasChunkAt(below)) {
                        BlockState under = level.getBlockState(below);
                        if ((under.isAir() || !under.getFluidState().isEmpty())
                                && !McBuildModule.playerLocked(level, x, below.getY(), z)) {
                            hole = new NewTownBrain.Pos(x, below.getY(), z);
                        }
                    }
                    for (int dy = 0; dy < spanY; dy++) {
                        BlockPos pos = new BlockPos(x, building.originY + dy, z);
                        if (!level.hasChunkAt(pos) || keep.contains(pos)) {
                            continue;
                        }
                        BlockState state = level.getBlockState(pos);
                        if (state.isAir() || protectedBlock(building, pos, state)) {
                            continue;
                        }
                        NewTownBrain.Pos spot = new NewTownBrain.Pos(pos.getX(), pos.getY(), pos.getZ());
                        if (McBuildModule.playerLocked(level, pos.getX(), pos.getY(), pos.getZ())
                                || unbreakable(level, pos, state)) {
                            if (locked == null) {
                                locked = spot;
                            }
                            continue;
                        }
                        if (clutter == null) {
                            clutter = spot;
                        }
                    }
                }
            }
            return new Survey(clutter, locked, hole);
        }
    }

    private static boolean protectedBlock(BuildingInstance building, BlockPos pos, BlockState state) {
        if (state.getBlock() instanceof FenceBlock || state.getBlock() instanceof WallBlock) {
            return true;
        }
        if (state.is(Blocks.CHEST) || state.is(Blocks.TRAPPED_CHEST) || state.is(Blocks.BARREL)) {
            return true;
        }
        if (building.hasSiteChest && pos.getX() == building.siteChestX
                && pos.getY() == building.siteChestY && pos.getZ() == building.siteChestZ) {
            return true;
        }
        for (BlockPos post : building.ringPosts) {
            if (pos.equals(post)) {
                return true;
            }
        }
        return false;
    }

    private static boolean unbreakable(ServerLevel level, BlockPos pos, BlockState state) {
        return state.is(Blocks.BEDROCK) || state.getDestroySpeed(level, pos) < 0.0F;
    }

    private static String dropId(BlockState state) {
        if (state == null || state.isAir() || !state.getFluidState().isEmpty()) {
            return null;
        }
        if (state.is(Blocks.STONE) || state.is(Blocks.DEEPSLATE)) {
            return NewTownBrain.COBBLE;
        }
        Item item = state.getBlock().asItem();
        if (item == null || item == Items.AIR) {
            return null;
        }
        var id = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(item);
        return id == null ? null : id.toString();
    }

    private static final class LiveGrove implements NewTownBrain.Grove {
        private final ServerLevel level;
        private final NewTownScan.Memory memory;
        private final BlockPos origin;
        private final long now;

        private LiveGrove(ServerLevel level, NewTownScan.Memory memory, BlockPos origin, long now) {
            this.level = level;
            this.memory = memory;
            this.origin = origin;
            this.now = now;
        }

        @Override
        public NewTownBrain.Pos nearestWood(int x, int y, int z) {
            return adapt(memory.nearestWood(now, origin.getX(), origin.getY(), origin.getZ(), probe()));
        }

        @Override
        public boolean chopWood(NewTownBrain.Pos pos) {
            return clear(pos);
        }

        @Override
        public NewTownBrain.Pos nearestRock(int x, int y, int z) {
            return adapt(memory.nearestRock(now, origin.getX(), origin.getY(), origin.getZ(), probe()));
        }

        @Override
        public boolean mineRock(NewTownBrain.Pos pos) {
            return clear(pos);
        }

        private NewTownScan.Probe probe() {
            return new NewTownScan.Probe() {
                @Override
                public boolean loaded(int x, int y, int z) {
                    return level.hasChunkAt(new BlockPos(x, y, z));
                }

                @Override
                public boolean wood(int x, int y, int z) {
                    return level.getBlockState(new BlockPos(x, y, z)).is(BlockTags.LOGS);
                }

                @Override
                public boolean rock(int x, int y, int z) {
                    BlockState state = level.getBlockState(new BlockPos(x, y, z));
                    return state.is(Blocks.STONE) || state.is(Blocks.COBBLESTONE)
                            || state.is(Blocks.DEEPSLATE) || state.is(Blocks.ANDESITE);
                }
            };
        }

        private static NewTownBrain.Pos adapt(NewTownScan.Pos pos) {
            return pos == null ? null : new NewTownBrain.Pos(pos.x(), pos.y(), pos.z());
        }

        private boolean clear(NewTownBrain.Pos pos) {
            if (pos == null) {
                return false;
            }
            BlockPos block = new BlockPos(pos.x(), pos.y(), pos.z());
            if (!level.hasChunkAt(block)) {
                return false;
            }
            return level.setBlock(block, Blocks.AIR.defaultBlockState(), 3);
        }
    }
}
