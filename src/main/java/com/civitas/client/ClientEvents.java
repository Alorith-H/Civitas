package com.civitas.client;

import com.civitas.registry.CivitasRegistry;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;

public final class ClientEvents {
    private ClientEvents() {
    }

    public static void registerRenderers(EntityRenderersEvent.RegisterRenderers event) {
        event.registerEntityRenderer(CivitasRegistry.CITIZEN.get(), CitizenRenderer::new);
    }
}
