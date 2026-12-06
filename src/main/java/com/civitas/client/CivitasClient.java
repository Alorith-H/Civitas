package com.civitas.client;

import com.civitas.Civitas;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;

@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class CivitasClient {
    public CivitasClient(IEventBus modEventBus) {
        modEventBus.addListener(ClientEvents::registerRenderers);
        modEventBus.addListener(ClientEvents::registerScreens);
    }
}
