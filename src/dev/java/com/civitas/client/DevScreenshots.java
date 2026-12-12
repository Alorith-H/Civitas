package com.civitas.client;

import com.civitas.Civitas;
import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.client.event.ClientTickEvent;

import java.nio.file.Files;
import java.nio.file.Path;

@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class DevScreenshots {
    private static String pendingShot;
    private static int hold;

    public DevScreenshots() {
        NeoForge.EVENT_BUS.addListener(DevScreenshots::onClientTick);
    }

    private static void onClientTick(ClientTickEvent.Post event) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null || minecraft.level == null) {
            return;
        }
        Path go = FMLPaths.GAMEDIR.get().resolve("civitas-shot-go.txt");
        Path done = FMLPaths.GAMEDIR.get().resolve("civitas-shot-done.txt");
        if (pendingShot == null) {
            if (!Files.exists(go)) {
                return;
            }
            try {
                pendingShot = Files.readString(go).trim();
                Files.deleteIfExists(go);
                hold = 40;
            } catch (Exception ex) {
                return;
            }
            return;
        }
        if (hold > 0) {
            hold--;
            return;
        }
        if (Files.exists(done)) {
            return;
        }
        String name = pendingShot;
        pendingShot = null;
        net.minecraft.client.Screenshot.grab(
                minecraft.gameDirectory,
                minecraft.getMainRenderTarget(),
                message -> Civitas.LOGGER.info("Screenshot {}: {}", name, message.getString()));
        try {
            Files.writeString(done, name);
        } catch (Exception ignored) {
        }
    }
}
