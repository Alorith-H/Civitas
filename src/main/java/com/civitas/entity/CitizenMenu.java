package com.civitas.entity;

import com.civitas.registry.CivitasRegistry;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.SimpleContainer;

/**
 * Backpack plus the citizen's real hands and armor. Equipment slots read and
 * write {@link net.minecraft.world.entity.LivingEntity#getItemBySlot}.
 */
public final class CitizenMenu extends AbstractContainerMenu {
    private final CitizenEntity citizen;
    private final int backpackSlots;
    private final net.minecraft.world.inventory.DataSlot feedback = net.minecraft.world.inventory.DataSlot.standalone();

    public int feedback() {
        return feedback.get();
    }

    @Override
    public boolean clickMenuButton(Player player, int action) {
        if (!(player instanceof net.minecraft.server.level.ServerPlayer sender)
                || sender.containerMenu != this || !stillValid(sender) || !getCarried().isEmpty()
                || action < 0 || action > 1) return false;
        String id = citizen.getUUID().toString();
        int result = action == 0 ? com.civitas.town.PlayerSocial.gift(sender, id)
                : com.civitas.town.PlayerSocial.meal(sender, id);
        feedback.set(result == 1 ? action + 1 : -1);
        broadcastChanges();
        return true;
    }

    public CitizenMenu(int windowId, Inventory playerInventory, CitizenEntity citizen) {
        super(CivitasRegistry.CITIZEN_MENU.get(), windowId);
        this.citizen = citizen;
        addDataSlot(feedback);
        int next = 0;
        if (citizen != null) {
            for (int row = 0; row < 3; row++) {
                for (int col = 0; col < 9; col++) {
                    addSlot(new Slot(citizen.inventory(), col + row * 9, 8 + col * 18, 18 + row * 18));
                    next++;
                }
            }
            addSlot(new EquipmentView(citizen, EquipmentSlot.MAINHAND, 8, 78));
            addSlot(new EquipmentView(citizen, EquipmentSlot.OFFHAND, 26, 78));
            addSlot(new EquipmentView(citizen, EquipmentSlot.HEAD, 62, 78));
            addSlot(new EquipmentView(citizen, EquipmentSlot.CHEST, 80, 78));
            addSlot(new EquipmentView(citizen, EquipmentSlot.LEGS, 98, 78));
            addSlot(new EquipmentView(citizen, EquipmentSlot.FEET, 116, 78));
            next += 6;
        }
        this.backpackSlots = next;
        int playerY = 104;
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 9; col++) {
                addSlot(new Slot(playerInventory, col + row * 9 + 9, 8 + col * 18, playerY + row * 18));
            }
        }
        for (int col = 0; col < 9; col++) {
            addSlot(new Slot(playerInventory, col, 8 + col * 18, playerY + 58));
        }
    }

    public static CitizenMenu fromNetwork(int windowId, Inventory inventory, RegistryFriendlyByteBuf data) {
        int entityId = data.readVarInt();
        var entity = inventory.player.level().getEntity(entityId);
        CitizenEntity citizen = entity instanceof CitizenEntity living ? living : null;
        return new CitizenMenu(windowId, inventory, citizen);
    }

    public CitizenEntity citizen() {
        return citizen;
    }

    @Override
    public boolean stillValid(Player player) {
        return citizen != null && citizen.isAlive() && !citizen.isRemoved()
                && player.distanceToSqr(citizen) < 64.0D;
    }

    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        Slot slot = slots.get(index);
        if (slot == null || !slot.hasItem()) {
            return ItemStack.EMPTY;
        }
        ItemStack stack = slot.getItem();
        ItemStack copy = stack.copy();
        int playerStart = backpackSlots;
        int playerEnd = slots.size();
        if (index < playerStart) {
            if (!moveItemStackTo(stack, playerStart, playerEnd, true)) {
                return ItemStack.EMPTY;
            }
        } else if (!moveItemStackTo(stack, 0, playerStart, false)) {
            return ItemStack.EMPTY;
        }
        if (stack.isEmpty()) {
            slot.set(ItemStack.EMPTY);
        } else {
            slot.setChanged();
        }
        return copy;
    }

    /** A slot bound to one of the citizen's equipment stacks, not a separate inventory. */
    private static final class EquipmentView extends Slot {
        private final CitizenEntity citizen;
        private final EquipmentSlot equipment;

        private EquipmentView(CitizenEntity citizen, EquipmentSlot equipment, int x, int y) {
            super(new SimpleContainer(1), 0, x, y);
            this.citizen = citizen;
            this.equipment = equipment;
        }

        @Override
        public ItemStack getItem() {
            return citizen.getItemBySlot(equipment);
        }

        @Override
        public void set(ItemStack stack) {
            citizen.setItemSlot(equipment, stack);
            setChanged();
        }

        @Override
        public ItemStack remove(int amount) {
            ItemStack current = getItem();
            if (current.isEmpty()) {
                return ItemStack.EMPTY;
            }
            ItemStack split = current.split(amount);
            set(current);
            return split;
        }

        @Override
        public boolean hasItem() {
            return !getItem().isEmpty();
        }

        @Override
        public boolean mayPlace(ItemStack stack) {
            if (stack.isEmpty()) {
                return true;
            }
            if (equipment.getType() == EquipmentSlot.Type.HUMANOID_ARMOR) {
                return citizen.getEquipmentSlotForItem(stack) == equipment;
            }
            return true;
        }

        @Override
        public int getMaxStackSize() {
            return equipment.getType() == EquipmentSlot.Type.HUMANOID_ARMOR ? 1 : 64;
        }

        @Override
        public void setChanged() {
            citizen.inventory().setChanged();
        }
    }
}
