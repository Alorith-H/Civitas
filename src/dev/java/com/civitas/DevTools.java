package com.civitas;

import com.civitas.town.CivitasShots;
import com.civitas.town.DevBridge;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

@Mod(Civitas.MODID)
public final class DevTools {
    public DevTools() {
        NeoForge.EVENT_BUS.addListener((ServerTickEvent.Post event) -> {
            CivitasShots.tick(event.getServer());
            DevBridge.tick(event.getServer());
        });
    }
}
