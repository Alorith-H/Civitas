package com.civitas.client;

import com.civitas.Civitas;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;

@Mod(value = Civitas.MODID, dist = Dist.CLIENT)
public final class CivitasClient {
    public CivitasClient(IEventBus modEventBus) {
        modEventBus.addListener(ClientEvents::registerRenderers);
        modEventBus.addListener(ClientEvents::registerScreens);
        NeoForge.EVENT_BUS.addListener(ClientEvents::onClientChat);
    }
}
