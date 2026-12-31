package com.civitas.entity;

import com.civitas.Civitas;
import com.civitas.data.CivitasData;
import com.civitas.data.JobType;
import com.civitas.registry.CivitasRegistry;
import com.civitas.town.Town;
import com.civitas.ai.mc.NewTownLive;
import com.civitas.ai.mc.nav.McNavPace;
import com.civitas.town.TownManager;
import com.civitas.town.TownSavedData;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.entity.ai.goal.OpenDoorGoal;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;

import java.util.UUID;

public final class CitizenEntity extends PathfinderMob {
    private UUID townId;
    private String citizenName = "市民";
    private static final EntityDataAccessor<String> JOB =
            SynchedEntityData.defineId(CitizenEntity.class, EntityDataSerializers.STRING);

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(JOB, "");
    }
    private UUID homeId;
    private int hunger = 80;
    private int hungerTicks;
    private static final int HUNGER_INTERVAL = 200;
    private int energy = 80;
    private int satisfaction = 60;
    /** Personal bank balance in yuan. Wages and market income go here, not into the backpack. */
    private int savings;
    private int variant;
    private String activity = "刚迁入";
    /** 诊断通道读取市民行为状态用。 */
    public final CitizenGoal civitasGoal;
    /** A real 27-slot backpack. Cargo and crafting ingredients live here as ItemStacks. */
    private final SimpleContainer inventory = new SimpleContainer(27);

    public CitizenEntity(EntityType<? extends CitizenEntity> type, Level level) {
        super(type, level);
        setPersistenceRequired();
        setCustomNameVisible(true);
        this.goalSelector.addGoal(0, new FloatGoal(this));
        this.goalSelector.addGoal(1, new OpenDoorGoal(this, true));
        // The legacy goal is instantiated only for retained pad/replant data
        // and diagnostics. It is never added to the goal selector.
        this.civitasGoal = new CitizenGoal(this);
        this.xpReward = 0;
        if (this.getNavigation() instanceof net.minecraft.world.entity.ai.navigation.GroundPathNavigation ground) {
            ground.setCanOpenDoors(true);
            ground.setCanPassDoors(true);
        }
    }

    public static AttributeSupplier.Builder createAttributes() {
        return Mob.createMobAttributes()
                .add(Attributes.MAX_HEALTH, 20.0D)
                .add(Attributes.MOVEMENT_SPEED, 0.28D)
                .add(Attributes.FOLLOW_RANGE, 48.0D)
                .add(Attributes.STEP_HEIGHT, 1.0D)
                .add(Attributes.ATTACK_DAMAGE, 4.0D);
    }

    /** A 0.6-wide citizen can fall into the 0.75-wide pocket between four posts. */
    public boolean caughtBetweenFences() {
        if (!onGround() || getY() != getBlockY() || Math.abs(getX() - Math.rint(getX())) > 0.08
                || Math.abs(getZ() - Math.rint(getZ())) > 0.08) return false;
        var corner = net.minecraft.core.BlockPos.containing(Math.rint(getX()), getY(), Math.rint(getZ()));
        for (int dx = -1; dx <= 0; dx++) for (int dz = -1; dz <= 0; dz++) {
            if (!(level().getBlockState(corner.offset(dx, 0, dz)).getBlock()
                    instanceof net.minecraft.world.level.block.FenceBlock)) return false;
        }
        return true;
    }

    @Override
    public float maxUpStep() {
        float step = super.maxUpStep();
        if (step == 1.0F && caughtBetweenFences()) return 1.5F;
        // A dirt path sits 1/16 below its block's top. Jumping that extra
        // fraction wedges a 1.95-high citizen under a two-block porch.
        if (step == 1.0F && onGround() && getY() - getBlockY() == 0.9375D
                && level().getBlockState(blockPosition()).is(net.minecraft.world.level.block.Blocks.DIRT_PATH)) {
            return step + 0.0625F;
        }
        return step;
    }

    @Override
    public void tick() {
        super.tick();
        if (!level().isClientSide) {
            // Follow the current path DEV_SPEED times per game tick. This is still
            // walking the path; CitizenGoal.fail() does not teleport.
            var navigation = getNavigation();
            for (int step = 1; step < com.civitas.Civitas.DEV_SPEED && !navigation.isDone(); step++) {
                navigation.tick();
            }
            if (tickCount % 10 == 0) {
                pickupNearbyItems();
            }
            if (tickCount % 20 == 0) {
                TownManager.syncCitizen(this);
            }
            // Sprint when far from navigation target; crouch near doors.
            if (!navigation.isDone() && navigation.getTargetPos() != null) {
                double distSq = distanceToSqr(navigation.getTargetPos().getX() + 0.5D,
                        getY(), navigation.getTargetPos().getZ() + 0.5D);
                boolean indoors = false;
                com.civitas.town.Town town = town();
                if (town != null) {
                    for (com.civitas.town.BuildingInstance building : town.buildings.values()) {
                        if (building.contains(blockPosition())) {
                            indoors = true;
                            break;
                        }
                    }
                }
                boolean far = distSq > 36.0D;
                boolean liquid = isInWater() || isInLava();
                boolean climbing = onClimbable();
                setSprinting(far && !liquid && !climbing && energy > McNavPace.MIN_ENERGY
                        && hunger() > McNavPace.MIN_HUNGER);
                boolean nearDoor = level().getBlockState(blockPosition())
                        .getBlock() instanceof net.minecraft.world.level.block.DoorBlock
                        || level().getBlockState(blockPosition().above())
                        .getBlock() instanceof net.minecraft.world.level.block.DoorBlock;
                setShiftKeyDown(nearDoor);
                if (horizontalCollision && onGround() && distSq > 4.0D && !nearDoorway()) {
                    var overHead = level().getBlockState(blockPosition().above(2));
                    if (overHead.isAir() || overHead.canBeReplaced()) {
                        getJumpControl().jump();
                    }
                }
            } else {
                setSprinting(false);
                setShiftKeyDown(false);
            }
        }
    }

    private boolean nearDoorway() {
        net.minecraft.core.BlockPos feet = blockPosition();
        for (net.minecraft.core.Direction dir : net.minecraft.core.Direction.Plane.HORIZONTAL) {
            net.minecraft.core.BlockPos side = feet.relative(dir);
            if (level().getBlockState(side).getBlock() instanceof net.minecraft.world.level.block.DoorBlock
                    || level().getBlockState(side.above()).getBlock() instanceof net.minecraft.world.level.block.DoorBlock) {
                return true;
            }
        }
        return level().getBlockState(feet).getBlock() instanceof net.minecraft.world.level.block.DoorBlock
                || level().getBlockState(feet.above()).getBlock() instanceof net.minecraft.world.level.block.DoorBlock;
    }
    public AABB pickupBounds() {
        // Vertically a bit taller than vanilla: construction digs one block down into terrain and
        // the drop then sits at the worker's feet level, one block below the box. With the old
        // 0.75 the worker stood right next to it, added it to the "cannot reach" blacklist and
        // left the site dirty.
        return getBoundingBox().inflate(1.6D, 1.2D, 1.6D);
    }

    private void pickupNearbyItems() {
        if (!(level() instanceof ServerLevel)) {
            return;
        }
        AABB box = pickupBounds();
        for (net.minecraft.world.entity.item.ItemEntity item
                : level().getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, box)) {
            if (!item.isAlive() || item.hasPickUpDelay()) {
                continue;
            }
            ItemStack stack = item.getItem();
            if (stack.isEmpty()) {
                item.discard();
                continue;
            }
            // Ignore player-dropped building supplies, but never ignore edible
            // drops: a starving citizen must be able to pick up a nearby loaf.
            if (isReserved(stack) || (CitizenBlocks.isPlayerDrop(item) && !CitizenBlocks.edible(stack))) {
                continue;
            }
            if (stack.is(Items.DRIED_KELP) && NewTownLive.yieldCampfireDrop(this, item)) continue;
            int before = stack.getCount();
            ItemStack leftover = addItem(stack);
            int taken = before - (leftover.isEmpty() ? 0 : leftover.getCount());
            if (taken <= 0) {
                continue;
            }
            stack.shrink(taken);
            if (stack.isEmpty()) {
                item.discard();
            } else {
                item.setItem(stack);
            }
            setActivity("拾取地面物品");
        }
    }

    @Override
    public net.minecraft.world.InteractionResult mobInteract(
            net.minecraft.world.entity.player.Player player, net.minecraft.world.InteractionHand hand) {
        if (level().isClientSide) {
            return net.minecraft.world.InteractionResult.SUCCESS;
        }
        if (!(player instanceof net.minecraft.server.level.ServerPlayer serverPlayer)) {
            return net.minecraft.world.InteractionResult.PASS;
        }
        String jobId = jobId();
        JobType job = CivitasData.jobOrNull(jobId);
        String jobName = job == null ? (jobId == null || jobId.isBlank() ? "待业" : jobId) : job.name();
        serverPlayer.sendSystemMessage(Component.literal("§6=== " + citizenName + " ==="));
        serverPlayer.sendSystemMessage(Component.literal("§7职业：" + jobName
                + "  饥饿：" + hunger + "  精力：" + energy
                + "  满意度：" + satisfaction));
        serverPlayer.sendSystemMessage(Component.literal("§7存款：" + savings + " 元  活动："
                + (activity == null ? "-" : activity)));
        serverPlayer.sendSystemMessage(Component.literal("§7背包：" + carriedSummary()));
        ((net.neoforged.neoforge.common.extensions.IPlayerExtension) serverPlayer).openMenu(
                new net.minecraft.world.SimpleMenuProvider(
                        (id, inv, p) -> new CitizenMenu(id, inv, this),
                        Component.literal(citizenName + " 的背包")),
                buf -> {
                    buf.writeVarInt(getId());
                });
        return net.minecraft.world.InteractionResult.CONSUME;
    }

    @Override
    public void die(DamageSource source) {
        TownManager.onCitizenDeath(this, source);
        super.die(source);
    }

    @Override
    public boolean removeWhenFarAway(double distanceToClosestPlayer) {
        return false;
    }

    @Override
    public boolean canFreeze() {
        return false;
    }

    @Override
    public boolean isInvulnerableTo(DamageSource source) {
        // The first-pass planner can occasionally place a citizen inside a
        // freshly cleared or rising wall. Citizens are simulation units, so
        // they are protected from environment damage instead of dying to it.
        return source.is(DamageTypes.FREEZE)
                || source.is(DamageTypes.IN_WALL)
                || source.is(DamageTypes.FALL)
                || source.is(DamageTypes.DROWN)
                || super.isInvulnerableTo(source);
    }

    @Override
    public boolean fireImmune() {
        return false;
    }

    @Override
    public boolean isPersistenceRequired() {
        return true;
    }

    /**
     * Citizens share narrow doorways. They do not shove each other, so a crowd
     * can walk through a corner instead of locking into one block. This is not
     * a teleport: each citizen still follows a path on foot.
     */
    @Override
    public boolean isPushable() {
        return false;
    }

    @Override
    public boolean canBeCollidedWith() {
        return false;
    }

    @Override
    public boolean canCollideWith(net.minecraft.world.entity.Entity entity) {
        return false;
    }

    @Override
    public void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        civitasGoal.replants.save(tag);
        civitasGoal.savePads(tag);
        if (townId != null) {
            tag.putUUID("townId", townId);
        }
        tag.putString("citizenName", citizenName);
        tag.putString("jobId", jobId());
        if (homeId != null) {
            tag.putUUID("homeId", homeId);
        }
        tag.putInt("hunger", hunger);
        tag.putInt("hungerTicks", hungerTicks);
        tag.putInt("energy", energy);
        tag.putInt("satisfaction", satisfaction);
        tag.putInt("savings", Math.max(0, savings));
        tag.putInt("variant", variant);
        tag.putString("activity", activity == null ? "" : activity);
        tag.put("inventory", inventory.createTag(registryAccess()));
    }

    @Override
    public void readAdditionalSaveData(CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        civitasGoal.replants.load(tag);
        civitasGoal.loadPads(tag);
        townId = tag.contains("townId") ? tag.getUUID("townId") : null;
        citizenName = tag.getString("citizenName");
        if (citizenName.isBlank()) {
            citizenName = "市民";
        }
        entityData.set(JOB, tag.getString("jobId"));
        homeId = tag.contains("homeId") ? tag.getUUID("homeId") : null;
        hunger = tag.getInt("hunger");
        hungerTicks = Math.clamp(tag.getInt("hungerTicks"), 0, HUNGER_INTERVAL - 1);
        energy = tag.getInt("energy");
        satisfaction = tag.getInt("satisfaction");
        savings = tag.getInt("savings");
        variant = tag.getInt("variant");
        activity = tag.getString("activity");
        inventory.fromTag(tag.getList("inventory", 10), registryAccess());
        com.civitas.town.Banknotes.migrate(inventory);
        // Older prototype saves kept a numeric cargo map. Convert it to real ItemStacks
        // once instead of silently discarding the cargo.
        CompoundTag carriedTag = tag.getCompound("carried");
        for (String key : carriedTag.getAllKeys()) {
            var id = net.minecraft.resources.ResourceLocation.tryParse(key);
            var item = id == null ? null : net.minecraft.core.registries.BuiltInRegistries.ITEM.get(id);
            if (item != null) {
                inventory.addItem(new ItemStack(item, carriedTag.getInt(key)));
            }
        }
        updateDisplayName();
    }

    public void configure(UUID townId, String name, int variant, String jobId, UUID homeId) {
        this.townId = townId;
        this.citizenName = name;
        this.variant = variant;
        entityData.set(JOB, jobId == null ? "" : jobId);
        this.homeId = homeId;
        this.setPersistenceRequired();
        updateDisplayName();
    }

    public void updateDisplayName() {
        String jobId = jobId();
        String job = "待业";
        if (jobId != null && !jobId.isBlank()) {
            JobType type = CivitasData.jobOrNull(jobId);
            job = type == null ? jobId : type.name();
        }
        String label = citizenName + " §7[" + job + "]";
        if (activity != null && !activity.isBlank() && !"刚迁入".equals(activity)) {
            String shortAct = activity.length() > 12 ? activity.substring(0, 12) + "…" : activity;
            label = label + " §8" + shortAct;
        }
        setCustomName(Component.literal(label));
        setCustomNameVisible(true);
    }

    public Town town() {
        if (townId == null || !(level() instanceof ServerLevel serverLevel)) {
            return null;
        }
        TownSavedData data = TownSavedData.get(serverLevel.getServer());
        return data.byId(townId);
    }

    public void setActivity(String activity) {
        this.activity = activity;
        updateDisplayName();
    }

    public String activity() {
        return activity;
    }

    public UUID townId() {
        return townId;
    }

    /** NEW-only runtime: the legacy goal is permanently detached. */
    public boolean civitasNavSuppressing() {
        return true;
    }

    /** Diagnostic/test view: whether the retired goal is still scheduled. */
    public boolean civitasLegacyGoalScheduled() {
        return this.goalSelector.getAvailableGoals().stream()
                .anyMatch(wrapped -> wrapped.getGoal() == this.civitasGoal);
    }

    public String citizenName() {
        return citizenName;
    }

    public String jobId() {
        return entityData.get(JOB);
    }

    public void setJobId(String jobId) {
        entityData.set(JOB, jobId == null ? "" : jobId);
        updateDisplayName();
    }

    public UUID homeId() {
        return homeId;
    }

    public void setHomeId(UUID homeId) {
        this.homeId = homeId;
    }

    public int hunger() {
        return hunger;
    }

    /** Count active NEW simulation ticks. Sleeping through a night or reloading does not advance this clock. */
    public boolean tickNewHunger() {
        if (++hungerTicks < HUNGER_INTERVAL) return false;
        hungerTicks = 0;
        if (hunger <= 0) return false;
        setHunger(hunger - 1);
        return true;
    }

    public int energy() {
        return energy;
    }

    public int satisfaction() {
        return satisfaction;
    }

    public void setHunger(int hunger) {
        this.hunger = Math.max(0, Math.min(100, hunger));
    }

    public void setEnergy(int energy) {
        this.energy = Math.max(0, Math.min(100, energy));
    }

    public void setSatisfaction(int satisfaction) {
        this.satisfaction = Math.max(0, Math.min(100, satisfaction));
    }

    public int savings() {
        return savings;
    }

    public void setSavings(int value) {
        this.savings = Math.max(0, value);
    }

    public void addSavings(int amount) {
        if (amount != 0) {
            this.savings = Math.max(0, this.savings + amount);
        }
    }

    public int variant() {
        return variant;
    }

    public void adjustSatisfaction(int delta) {
        setSatisfaction(this.satisfaction + delta);
    }

    public SimpleContainer inventory() {
        return inventory;
    }

    /** @return what did not fit. The inserted part is only what the backpack actually kept. */
    public ItemStack addItem(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return ItemStack.EMPTY;
        }
        return inventory.addItem(stack.copy());
    }

    /**
     * Player-renamed stacks are reserved for the player. NPC automation must never count or
     * consume them, otherwise a "named material" mixed into a shared chest silently disappears
     * into a building.
     */
    public static boolean isReserved(ItemStack stack) {
        return !stack.isEmpty() && stack.has(net.minecraft.core.component.DataComponents.CUSTOM_NAME);
    }

    /** Counts only non-reserved stacks; renamed items are invisible to automation. */
    public int countItem(String itemId) {
        var id = net.minecraft.resources.ResourceLocation.tryParse(itemId);
        var item = id == null ? null : net.minecraft.core.registries.BuiltInRegistries.ITEM.get(id);
        if (item == null) {
            return 0;
        }
        int total = 0;
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            ItemStack stack = inventory.getItem(i);
            if (stack.isEmpty() || !stack.is(item) || isReserved(stack)) {
                continue;
            }
            total += stack.getCount();
        }
        return total;
    }

    /** Removes only non-reserved stacks. Returns what was actually taken. */
    public ItemStack removeItem(String itemId, int count) {
        var id = net.minecraft.resources.ResourceLocation.tryParse(itemId);
        var item = id == null ? null : net.minecraft.core.registries.BuiltInRegistries.ITEM.get(id);
        if (item == null || count <= 0) {
            return ItemStack.EMPTY;
        }
        int remaining = count;
        ItemStack result = ItemStack.EMPTY;
        for (int i = 0; i < inventory.getContainerSize() && remaining > 0; i++) {
            ItemStack stack = inventory.getItem(i);
            if (stack.isEmpty() || !stack.is(item) || isReserved(stack)) {
                continue;
            }
            ItemStack removed = inventory.removeItem(i, Math.min(remaining, stack.getCount()));
            if (removed.isEmpty()) {
                continue;
            }
            if (result.isEmpty()) {
                result = removed.copy();
            } else {
                result.grow(removed.getCount());
            }
            remaining -= removed.getCount();
        }
        return result;
    }

    public boolean hasItem(String itemId, int count) {
        return countItem(itemId) >= count;
    }

    public ItemStack mainHandItem() {
        return getMainHandItem();
    }

    public void setMainHandItem(ItemStack stack) {
        setItemSlot(EquipmentSlot.MAINHAND, stack == null ? ItemStack.EMPTY : stack);
    }

    public boolean isCarryingCargo() {
        return !inventory.isEmpty();
    }

    public String carriedSummary() {
        if (inventory.isEmpty()) {
            return "空手";
        }
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            ItemStack stack = inventory.getItem(i);
            if (stack.isEmpty()) {
                continue;
            }
            if (!builder.isEmpty()) {
                builder.append("、");
            }
            builder.append(stack.getHoverName().getString()).append("×").append(stack.getCount());
        }
        return builder.toString();
    }

    /** Stable arm style from the entity UUID. Same citizen forever, no network lookup. */
    public boolean isSlim() {
        long hash = getUUID().getMostSignificantBits() ^ Long.rotateLeft(getUUID().getLeastSignificantBits(), 17);
        hash ^= hash >>> 33;
        hash *= 0xff51afd7ed558ccdL;
        hash ^= hash >>> 33;
        return (hash & 1L) == 0L;
    }

    public static CitizenEntity create(ServerLevel level, UUID townId, String name, int variant,
                                       String jobId, UUID homeId) {
        CitizenEntity entity = CivitasRegistry.CITIZEN.get().create(level);
        if (entity == null) {
            Civitas.LOGGER.error("Could not create citizen entity");
            return null;
        }
        entity.configure(townId, name, variant, jobId, homeId);
        return entity;
    }
}
