package com.civitas.town;

import com.civitas.Civitas;
import com.civitas.data.BuildingType;
import com.civitas.registry.CivitasRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.loading.FMLPaths;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Headless developer bridge used while testing on a real client session.
 *
 * <p>Two flag files in the instance directory:
 * <ul>
 *   <li>{@code civitas-bridge-cmd.txt} — one command per line (leading {@code /} optional),
 *       executed as the first player with permission level 4, skipped lines starting with {@code #}.</li>
 *   <li>{@code civitas-bridge.flag} — write the diagnostic snapshot.</li>
 * </ul>
 * The snapshot (and the command result lines) are written to {@code civitas-bridge-out.txt}.
 * Removing the files after reading keeps this out of the simulation when nobody asks.
 */
public final class DevBridge {
    private DevBridge() {
    }

    public static void tick(MinecraftServer server) {
        Path dir = FMLPaths.GAMEDIR.get();
        Path flag = dir.resolve("civitas-bridge.flag");
        Path cmdFile = dir.resolve("civitas-bridge-cmd.txt");
        boolean wantSnapshot = Files.exists(flag);
        if (!wantSnapshot && !Files.exists(cmdFile)) {
            return;
        }
        List<ServerPlayer> players = server.getPlayerList().getPlayers();
        if (players.isEmpty()) {
            return;
        }
        ServerPlayer player = players.get(0);
        StringBuilder out = new StringBuilder(8192);
        out.append("BRIDGE tick=").append(server.getTickCount()).append('\n');

        if (Files.exists(cmdFile)) {
            List<String> lines = new ArrayList<>();
            try {
                lines = Files.readAllLines(cmdFile, StandardCharsets.UTF_8);
            } catch (Exception ex) {
                out.append("ERR read commands: ").append(ex).append('\n');
            }
            try {
                Files.deleteIfExists(cmdFile);
            } catch (Exception ignored) {
            }
            for (String rawLine : lines) {
                String line = rawLine == null ? "" : rawLine.trim();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                String command = line.startsWith("/") ? line.substring(1) : line;
                if (command.equals("feed")) {
                    int fed = feedCitizens(player.serverLevel(), player);
                    out.append("CMD fed=").append(fed).append('\n');
                    continue;
                }
                if (command.startsWith("devdump ")) {
                    dumpBlocks(player, command, out);
                    out.append("CMD done /").append(command).append('\n');
                    continue;
                }
                try {
                    server.getCommands().performPrefixedCommand(new Capture(player, out), command);
                    out.append("CMD done /").append(command).append('\n');
                } catch (Exception ex) {
                    out.append("CMD FAIL /").append(command).append(" : ").append(ex).append('\n');
                }
            }
        }

        if (wantSnapshot) {
            try {
                Files.deleteIfExists(flag);
            } catch (Exception ignored) {
            }
            try {
                snapshot(server, player, out);
            } catch (Exception ex) {
                out.append("ERR snapshot: ").append(ex).append('\n');
            }
        }

        try {
            Files.writeString(dir.resolve("civitas-bridge-out.txt"), out.toString(), StandardCharsets.UTF_8);
        } catch (Exception ex) {
            Civitas.LOGGER.warn("DevBridge could not write report: {}", ex.toString());
        }
    }

    /** {@code /feed} — top up hunger and energy of every citizen near the player (dev testing). */
    private static int feedCitizens(ServerLevel level, ServerPlayer player) {
        int fed = 0;
        for (com.civitas.entity.CitizenEntity citizen
                : level.getEntitiesOfClass(com.civitas.entity.CitizenEntity.class,
                player.getBoundingBox().inflate(512.0D))) {
            citizen.setHunger(100);
            citizen.setEnergy(100);
            fed++;
        }
        return fed;
    }

    /** {@code /devdump x y z r} — list non-air blocks in a cube, for geometry debugging. */
    private static void dumpBlocks(ServerPlayer player, String command, StringBuilder out) {
        try {
            String[] parts = command.substring("devdump ".length()).trim().split("\\s+");
            int x = Integer.parseInt(parts[0]);
            int y = Integer.parseInt(parts[1]);
            int z = Integer.parseInt(parts[2]);
            int r = parts.length > 3 ? Integer.parseInt(parts[3]) : 3;
            ServerLevel level = player.serverLevel();
            for (int dy = -r; dy <= r; dy++) {
                for (int dz = -r; dz <= r; dz++) {
                    for (int dx = -r; dx <= r; dx++) {
                        BlockPos pos = new BlockPos(x + dx, y + dy, z + dz);
                        BlockState state = level.getBlockState(pos);
                        if (state.isAir()) {
                            continue;
                        }
                        out.append("D ").append(pos.toShortString()).append(' ')
                                .append(BuiltInRegistries.BLOCK.getKey(state.getBlock())).append('\n');
                    }
                }
            }
            out.append("DUMP ").append(x).append(',').append(y).append(',').append(z)
                    .append(" r=").append(r).append('\n');
        } catch (Exception ex) {
            out.append("ERR devdump: ").append(ex).append('\n');
        }
    }

    private static void snapshot(MinecraftServer server, ServerPlayer player, StringBuilder out) {        TownSavedData data = TownSavedData.get(server);
        ServerLevel level = player.serverLevel();
        Town town = data.findTownOfPlayer(player.getUUID());
        if (town == null) {
            town = data.findNear(level.dimension(), player.getX(), player.getZ(), 512.0D);
        }
        out.append("towns=").append(data.count()).append('\n');
        if (town == null) {
            out.append("NO_TOWN near ").append(player.blockPosition().toShortString()).append('\n');
            return;
        }
        out.append("TOWN name=").append(town.name).append(" id=").append(town.id)
                .append(" buildings=").append(town.buildings.size())
                .append(" citizens=").append(town.citizenCount())
                .append(" beds=").append(town.bedsUsed()).append('/').append(town.housingCapacity())
                .append(" treasury=").append(town.treasuryYuan)
                .append(" era=").append(town.cityEra)
                .append(" auto=").append(town.autoApprove)
                .append(" | world day=").append(level.getDayTime() / 24000L)
                .append(" time=").append(level.getDayTime() % 24000L)
                .append(" daylight=").append(level.isDay())
                .append(" food=").append(TownManager.foodCount(level, town))
                .append(" stockTotal=").append(town.stockTotal())
                .append('\n');

        out.append("--BUILDINGS--\n");
        for (BuildingInstance building : town.buildingList()) {
            out.append("B kind=").append(building.type() == null ? "?" : building.type().kind())
                    .append(" type=").append(building.typeId)
                    .append(" status=").append(building.status.name())
                    .append(" level=").append(building.level)
                    .append(" progress=").append(Math.round(building.progress() * 100)).append('%')
                    .append(" steps=").append(building.placedSteps).append('/').append(building.totalSteps)
                    .append(" core=").append(building.corePos().toShortString())
                    .append(" rings=").append(building.ringPosts.size())
                    .append(" ramp=").append(building.ramp.built()).append('/').append(building.ramp.size())
                    .append(" next=").append(building.ramp.next()).append(" issue=").append(building.ramp.issue())
                    .append(" entry=").append(building.ramp.entry()).append(" deck=").append(building.ramp.landing())
                    .append(" tasks=").append(building.buildTasks.size())
                    .append(" claimed=").append(claimedTasks(building))
                    .append(" owners=").append(building.taskOwner.size())
                    .append(" siteChest=").append(building.hasSiteChest)
                    .append(" sitePos=").append(building.hasSiteChest
                            ? building.siteChestX + "," + building.siteChestY + "," + building.siteChestZ : "-")
                    .append(" siteItems=").append(chestSummary(level, building))
                    .append(" oakLog=").append(TownStorage.countSite(level, building, "minecraft:oak_log"))
                    .append(" storage=").append(TownStorage.total(TownStorage.containersFor(level, building)))
                    .append('\n');
            if (building.status != BuildingStatus.COMPLETE) {
                BlockPos core = building.corePos();
                out.append("   tables16=").append(countTables(level, core))
                        .append(" fences32=").append(countFences(level, core))
                        .append(" drops24=").append(drops(level, core)).append('\n');
                out.append("   buffer=").append(building.buffer)
                        .append(" paid=").append(building.paidMaterials).append('\n');
                for (com.civitas.city.BuildTask task : building.buildTasks) {
                    out.append("   T phase=").append(task.phase)
                            .append(" steps=").append(task.steps.size())
                            .append(" done=").append(task.done)
                            .append(" claim=").append(task.claim == null ? "null"
                                    : task.claim.toString().substring(0, 8) + "(" + citizenName(town, task.claim) + ")")
                            .append(" until=").append(task.claimUntil)
                            .append(" retry=").append(task.retryAfter)
                            .append(" now=").append(level.getGameTime()).append('\n');
                }
                probeSteps(level, building, out);
            }
        }

        out.append("--CITIZENS--\n");
        for (CitizenRecord record : town.citizenList()) {
            var entity = level.getEntity(record.entityId);
            out.append("C name=").append(record.name)
                    .append(" id=").append(record.entityId.toString().substring(0, 8))
                    .append(" job=").append(record.jobId)
                    .append(" hunger=").append(record.hunger)
                    .append(" energy=").append(record.energy)
                    .append(" sat=").append(record.satisfaction)
                    .append(" home=").append(town.buildingName(record.homeId))
                    .append(" activity=").append(record.activity == null ? "" : record.activity)
                    .append(" state=").append(stateOf(entity))
                        .append(" detail=").append(goalDetail(entity))
                    .append(" pos=").append(entity == null ? "unloaded" : entity.blockPosition().toShortString())
                    .append(" savings=").append(record.savings)
                    .append('\n');
        }

        out.append("--PROPOSALS--\n");
        for (Proposal proposal : town.proposalList()) {
            out.append("P type=").append(proposal.typeName())
                    .append(" @").append(proposal.originX).append(',').append(proposal.originY).append(',').append(proposal.originZ)
                    .append(" materials=").append(proposal.materials)
                    .append('\n');
        }

        out.append("--MARKET--\n");
        BuildingInstance market = town.market();
        if (market != null) {
            out.append("market total=").append(TownStorage.total(TownStorage.marketContainers(level, town))).append('\n');
            Map<String, Integer> contents = TownStorage.aggregate(TownStorage.marketContainers(level, town));
            out.append("market contents=").append(contents).append('\n');
        } else {
            out.append("market=none\n");
        }
        BuildingInstance warehouse = town.warehouse();
        if (warehouse != null) {
            Map<String, Integer> contents = TownStorage.aggregate(TownStorage.warehouseContainers(level, town));
            out.append("warehouse total=").append(TownStorage.total(TownStorage.warehouseContainers(level, town)))
                    .append(" contents=").append(contents).append('\n');
        } else {
            out.append("warehouse=none\n");
        }
        out.append("--END--\n");
    }

    /** For every unfinished task, show its first cells and whether any stand can reach them with clear line of sight. */
    private static void probeSteps(ServerLevel level, BuildingInstance building, StringBuilder out) {
        if (building.type() == null) {
            return;
        }
        int view = building.status == BuildingStatus.UPGRADING && building.upgradeTarget > 0
                ? building.upgradeTarget : Math.max(1, building.level);
        List<BuildingType.BuildStep> steps = building.type().buildSteps(view);
        for (com.civitas.city.BuildTask task : building.buildTasks) {
            if (task.done || task.steps.isEmpty()) {
                continue;
            }
            int shown = 0;
            for (int index : task.steps) {
                if (shown++ >= 3 || index < 0 || index >= steps.size()) {
                    break;
                }
                BuildingType.BuildStep step = steps.get(index);
                BlockPos pos = TownStructures.worldPos(building, step.x(), step.y(), step.z());
                BlockState now = level.getBlockState(pos);
                int stands = 0;
                BlockPos best = null;
                double bestDist = Double.MAX_VALUE;
                for (int radius = 1; radius <= 4; radius++) {
                    for (int dx = -radius; dx <= radius; dx++) {
                        for (int dz = -radius; dz <= radius; dz++) {
                            if (Math.max(Math.abs(dx), Math.abs(dz)) != radius) {
                                continue;
                            }
                            for (int dy = 4; dy >= -2; dy--) {
                                BlockPos stand = new BlockPos(pos.getX() + dx, pos.getY() + dy, pos.getZ() + dz);
                                if (!canStand(level, stand) || !com.civitas.entity.CitizenBlocks.couldReach(stand, pos)) {
                                    continue;
                                }
                                if (!sightClear(level, stand, pos)) {
                                    continue;
                                }
                                stands++;
                                double d = stand.distSqr(pos);
                                if (d < bestDist) {
                                    bestDist = d;
                                    best = stand;
                                }
                            }
                        }
                    }
                }
                out.append("   S ").append(pos.toShortString())
                        .append(" want=").append(step.state().getBlock())
                        .append(" now=").append(now.getBlock())
                        .append(" stands=").append(stands)
                        .append(" best=").append(best == null ? "-" : best.toShortString())
                        .append('\n');
            }
        }
    }

    private static boolean canStand(ServerLevel level, BlockPos pos) {
        if (!level.getBlockState(pos).getCollisionShape(level, pos).isEmpty()) {
            return false;
        }
        BlockPos head = pos.above();
        if (!level.getBlockState(head).getCollisionShape(level, head).isEmpty()) {
            return false;
        }
        BlockPos floor = pos.below();
        return !level.getBlockState(floor).getCollisionShape(level, floor).isEmpty();
    }

    private static boolean sightClear(ServerLevel level, BlockPos stand, BlockPos block) {
        Vec3 eye = new Vec3(stand.getX() + 0.5D, stand.getY() + 1.62D, stand.getZ() + 0.5D);
        Vec3 aim = Vec3.atCenterOf(block);
        Vec3 delta = aim.subtract(eye);
        double length = delta.length();
        if (length < 1.0E-4D || length > 4.6D) {
            return false;
        }
        Vec3 step = delta.scale(0.1D / length);
        Vec3 at = eye;
        for (double walked = 0.0D; walked <= length; walked += 0.1D) {
            BlockPos pos = BlockPos.containing(at);
            if (block.equals(pos)) {
                return true;
            }
            BlockState here = level.getBlockState(pos);
            if (!here.getCollisionShape(level, pos).isEmpty()) {
                return false;
            }
            at = at.add(step);
        }
        return true;
    }

    private static String chestSummary(ServerLevel level, BuildingInstance building) {
        var chest = TownStorage.siteContainer(level, building);
        if (chest == null) {
            return "-";
        }
        StringBuilder sb = new StringBuilder();
        int shown = 0;
        for (int i = 0; i < chest.getContainerSize() && shown < 6; i++) {
            var stack = chest.getItem(i);
            if (stack.isEmpty()) {
                continue;
            }
            if (shown > 0) {
                sb.append(',');
            }
            sb.append(net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath())
                    .append(':').append(stack.getCount());
            shown++;
        }
        return sb.length() == 0 ? "empty" : sb.toString();
    }

    private static String goalDetail(net.minecraft.world.entity.Entity entity) {
        if (!(entity instanceof com.civitas.entity.CitizenEntity citizen)) {
            return "-";
        }
        return citizen.civitasGoal.debugDetail();
    }

    private static String stateOf(net.minecraft.world.entity.Entity entity) {
        if (!(entity instanceof com.civitas.entity.CitizenEntity citizen)) {
            return "-";
        }
        return citizen.civitasGoal.debugStateName();
    }

    private static String citizenName(Town town, java.util.UUID id) {
        if (town == null || id == null) {
            return "?";
        }
        for (CitizenRecord record : town.citizenList()) {
            if (id.equals(record.entityId)) {
                return record.name == null ? "?" : record.name;
            }
        }
        return "?";
    }

    private static int claimedTasks(BuildingInstance building) {
        int claimed = 0;
        for (com.civitas.city.BuildTask task : building.buildTasks) {
            if (!task.done && task.claim != null) {
                claimed++;
            }
        }
        return claimed;
    }

    private static int countTables(ServerLevel level, BlockPos core) {
        int count = 0;
        for (int dx = -16; dx <= 16; dx++) {
            for (int dy = -3; dy <= 5; dy++) {
                for (int dz = -16; dz <= 16; dz++) {
                    BlockState state = level.getBlockState(core.offset(dx, dy, dz));
                    if (state.is(Blocks.CRAFTING_TABLE)) {
                        count++;
                    }
                }
            }
        }
        return count;
    }

    private static int countFences(ServerLevel level, BlockPos core) {
        int count = 0;
        for (int dx = -32; dx <= 32; dx += 1) {
            for (int dy = -8; dy <= 24; dy++) {
                for (int dz = -32; dz <= 32; dz += 1) {
                    BlockState state = level.getBlockState(core.offset(dx, dy, dz));
                    if (state.is(CivitasRegistry.SITE_FENCE.get())) {
                        count++;
                    }
                }
            }
        }
        return count;
    }

    private static String drops(ServerLevel level, BlockPos core) {
        AABB box = new AABB(core).inflate(24.0D, 12.0D, 24.0D);
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (ItemEntity item : level.getEntitiesOfClass(ItemEntity.class, box)) {
            ResourceLocation id = BuiltInRegistries.ITEM.getKey(item.getItem().getItem());
            counts.merge(id.toString(), item.getItem().getCount(), Integer::sum);
        }
        return counts.toString();
    }

    /** Command source that copies command feedback into the bridge report instead of chat. */
    private static final class Capture extends net.minecraft.commands.CommandSourceStack {
        private final StringBuilder sink;

        private Capture(ServerPlayer player, StringBuilder sink) {
            super(player, player.position(), player.getRotationVector(), player.serverLevel(), 4,
                    player.getName().getString(), player.getDisplayName(), player.getServer(), player);
            this.sink = sink;
        }

        @Override
        public void sendSuccess(java.util.function.Supplier<net.minecraft.network.chat.Component> messageSupplier,
                                boolean allowLogging) {
            if (messageSupplier != null) {
                sink.append("  > ").append(messageSupplier.get().getString()).append('\n');
            }
        }

        @Override
        public void sendFailure(net.minecraft.network.chat.Component message) {
            sink.append("  ! ").append(message == null ? "" : message.getString()).append('\n');
        }
    }
}


