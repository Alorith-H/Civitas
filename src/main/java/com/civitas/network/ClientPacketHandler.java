package com.civitas.network;

import net.minecraft.client.Minecraft;
import net.minecraft.nbt.CompoundTag;

/** Loaded only on the physical client. */
public final class ClientPacketHandler {
    private ClientPacketHandler() {
    }

    public static void handleSnapshot(CompoundTag tag) {
        Minecraft minecraft = Minecraft.getInstance();
        if (tag.getBoolean("passiveUpdate")) {
            if (minecraft.screen instanceof com.civitas.client.TownScreen town) town.update(tag);
            return;
        }
        if (tag.getBoolean("supplyReply")) {
            if (minecraft.screen instanceof com.civitas.client.TownScreen town) town.updateSupplies(tag);
            return;
        }
        if (minecraft.screen instanceof com.civitas.client.BanknoteDetailScreen details) {
            details.update(tag);
        } else if (minecraft.screen instanceof com.civitas.client.TownScreen screen) {
            screen.update(tag);
        } else {
            minecraft.setScreen(new com.civitas.client.TownScreen(tag));
        }
    }
}
