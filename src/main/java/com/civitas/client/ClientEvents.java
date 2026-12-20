package com.civitas.client;

import com.civitas.entity.CitizenMenu;
import com.civitas.registry.CivitasRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.neoforged.neoforge.client.event.ClientChatReceivedEvent;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import net.neoforged.neoforge.client.event.RegisterMenuScreensEvent;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

public final class ClientEvents {
    private ClientEvents() {
    }

    /** Show the server's market result on the market page as well as in chat. */
    public static void onClientChat(ClientChatReceivedEvent event) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.screen instanceof TownScreen screen && screen.isMarketTab()) {
            String text = event.getMessage().getString();
            if (text.contains("买入 ") || text.contains("卖出 ") || text.contains("交易")
                    || text.contains("市场") || text.contains("背包") || text.contains("钞票")
                    || text.contains("报价") || text.contains("重复")) {
                screen.setMarketNotice(text);
            }
        }
    }

    public static void registerRenderers(EntityRenderersEvent.RegisterRenderers event) {
        event.registerEntityRenderer(CivitasRegistry.CITIZEN.get(), CitizenRenderer::new);
        event.registerEntityRenderer(CivitasRegistry.SITE_FENCE_ENTITY.get(), SiteFenceEntityRenderer::new);
    }

    /**
     * MenuScreens.ScreenConstructor is private at compile time and public after
     * NeoForge's access transformer. A proxy can implement it once the game is running.
     */
    public static void registerScreens(RegisterMenuScreensEvent event) {
        try {
            Method register = null;
            for (Method method : RegisterMenuScreensEvent.class.getMethods()) {
                if ("register".equals(method.getName()) && method.getParameterCount() == 2) {
                    register = method;
                    break;
                }
            }
            if (register == null) {
                throw new IllegalStateException("RegisterMenuScreensEvent.register is missing");
            }
            Class<?> screenConstructor = register.getParameterTypes()[1];
            Object factory = Proxy.newProxyInstance(
                    screenConstructor.getClassLoader(),
                    new Class<?>[]{screenConstructor},
                    (proxy, method, args) -> {
                        if (args != null && args.length == 3 && args[0] instanceof AbstractContainerMenu menu) {
                            return new CitizenScreen((CitizenMenu) menu, (Inventory) args[1], (Component) args[2]);
                        }
                        return null;
                    });
            register.invoke(event, CivitasRegistry.CITIZEN_MENU.get(), factory);
        } catch (Throwable failure) {
            throw new IllegalStateException("Could not register the citizen screen", failure);
        }
    }
}
