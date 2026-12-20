package com.civitas.town;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;

import java.util.ArrayList;
import java.util.List;

final class MarketImages {
    private MarketImages() {}

    // Index zero is the buyer or seller inventory. The remaining images are physical
    // block entities in the deterministic order used by TownStorage.containersOf.
    static ListTag images(ServerLevel level, List<Container> containers) {
        ListTag all = new ListTag();
        for (Container container : containers) {
            ListTag slots = new ListTag();
            for (int i = 0; i < container.getContainerSize(); i++) {
                slots.add(container.getItem(i).saveOptional(level.registryAccess()));
            }
            all.add(slots);
        }
        return all;
    }

    static List<Container> decode(ServerLevel level, ListTag images, List<Container> live) {
        if (images.size() != live.size()) throw new IllegalArgumentException("container count");
        List<Container> copies = new ArrayList<>();
        for (int i = 0; i < live.size(); i++) {
            ListTag slots = images.getList(i);
            if (slots.size() != live.get(i).getContainerSize()) throw new IllegalArgumentException("slot count");
            Container copy = new SimpleContainer(slots.size());
            for (int j = 0; j < slots.size(); j++) {
                CompoundTag slot = slots.getCompound(j);
                if (!slot.isEmpty()) copy.setItem(j, ItemStack.parse(level.registryAccess(), slot).orElseThrow());
            }
            copies.add(copy);
        }
        if (!images.equals(images(level, copies))) throw new IllegalArgumentException("invalid inventory");
        return copies;
    }

    static void addLayout(CompoundTag tag, List<Container> boxes) {
        ListTag layout = new ListTag();
        for (Container box : boxes) {
            BlockEntity entity = (BlockEntity) box;
            CompoundTag entry = new CompoundTag();
            entry.putLong("pos", entity.getBlockPos().asLong());
            entry.putString("block", entity.getBlockState().toString());
            layout.add(entry);
        }
        tag.put("layout", layout);
    }

    static void flush(ServerLevel level) {
        MinecraftServer server = level.getServer();
        TownManager.markDirty(level);
        server.getPlayerList().saveAll();
        server.saveAllChunks(false, true, false);
        TownSavedData.saveNow(server);
    }

}
