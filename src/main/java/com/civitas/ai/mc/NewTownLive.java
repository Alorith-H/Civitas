package com.civitas.ai.mc;

import com.civitas.ai.core.ClaimToken;
import com.civitas.ai.core.ControlMode;
import com.civitas.ai.mc.build.McBuildModule;
import com.civitas.ai.mc.nav.McNavControl;
import com.civitas.ai.mc.nav.McNavModule;
import com.civitas.ai.mc.need.McNeedLedger;
import com.civitas.ai.mc.need.McNeedModule;
import com.civitas.ai.mc.settle.McSettleModule;
import com.civitas.ai.nav.GridPos;
import com.civitas.ai.nav.StandPoint;
import com.civitas.entity.CitizenEntity;
import com.civitas.town.BuildingInstance;
import com.civitas.town.Town;
import com.civitas.town.TownSavedData;
import com.civitas.town.TownStructures;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/** Builds a live town snapshot and runs {@link NewTownBrain} for every NEW town. */
public final class NewTownLive {
    private static final int RADIUS = 16;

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
        var session = McSettleModule.session(level);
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
            NewTownBrain.tick(true, people, sites, new LiveGrove(level),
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

        @Override
        public void moveTo(int x, int y, int z) {
            BlockPos feet = citizen.blockPosition();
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
            McNavControl.Drive drive = McNavModule.requestMove(level, runtime, citizen, token, stand);
            if (drive != McNavControl.Drive.ACCEPTED) {
                citizen.getNavigation().moveTo(x + 0.5D, y, z + 0.5D, 0.85D);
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

        private LiveSite(ServerLevel level, BuildingInstance building, TownStructures.BuildTarget target) {
            this.level = level;
            this.building = building;
            this.target = target;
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
            return TownStructures.equivalent(level.getBlockState(target.pos()), target.state());
        }

        @Override
        public boolean complete() {
            if (!level.hasChunkAt(target.pos())) {
                return false;
            }
            TownStructures.Placement placement = TownStructures.placeTarget(level, building, target);
            return placement != TownStructures.Placement.BLOCKED;
        }
    }

    private static final class LiveGrove implements NewTownBrain.Grove {
        private final ServerLevel level;

        private LiveGrove(ServerLevel level) {
            this.level = level;
        }

        @Override
        public NewTownBrain.Pos nearestWood(int x, int y, int z) {
            return nearest(x, y, z, true);
        }

        @Override
        public boolean chopWood(NewTownBrain.Pos pos) {
            return clear(pos);
        }

        @Override
        public NewTownBrain.Pos nearestRock(int x, int y, int z) {
            return nearest(x, y, z, false);
        }

        @Override
        public boolean mineRock(NewTownBrain.Pos pos) {
            return clear(pos);
        }

        private NewTownBrain.Pos nearest(int x, int y, int z, boolean wood) {
            NewTownBrain.Pos best = null;
            int bestDistance = Integer.MAX_VALUE;
            for (int dx = -RADIUS; dx <= RADIUS; dx++) {
                for (int dy = -6; dy <= 6; dy++) {
                    for (int dz = -RADIUS; dz <= RADIUS; dz++) {
                        BlockPos pos = new BlockPos(x + dx, y + dy, z + dz);
                        if (!level.hasChunkAt(pos) || !matches(level.getBlockState(pos), wood)) {
                            continue;
                        }
                        int distance = Math.max(Math.abs(dx), Math.max(Math.abs(dy), Math.abs(dz)));
                        if (distance < bestDistance) {
                            bestDistance = distance;
                            best = new NewTownBrain.Pos(pos.getX(), pos.getY(), pos.getZ());
                        }
                    }
                }
            }
            return best;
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

        private static boolean matches(BlockState state, boolean wood) {
            if (wood) {
                return state.is(BlockTags.LOGS);
            }
            return state.is(Blocks.STONE) || state.is(Blocks.COBBLESTONE)
                    || state.is(Blocks.DEEPSLATE) || state.is(Blocks.ANDESITE);
        }
    }
}
