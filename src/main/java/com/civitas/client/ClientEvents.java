package com.civitas.client;

import com.civitas.entity.CitizenMenu;
import com.civitas.registry.CivitasRegistry;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import net.neoforged.neoforge.client.event.RegisterMenuScreensEvent;

import java.lang.invoke.LambdaMetafactory;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;

public final class ClientEvents {
    private ClientEvents() {
    }

    public static void registerRenderers(EntityRenderersEvent.RegisterRenderers event) {
        event.registerEntityRenderer(CivitasRegistry.CITIZEN.get(), CitizenRenderer::new);
    }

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
            Method factory = null;
            for (Method method : screenConstructor.getDeclaredMethods()) {
                if (method.getParameterCount() == 3) {
                    factory = method;
                    break;
                }
            }
            if (factory == null) {
                throw new IllegalStateException("Screen constructor factory is missing");
            }
            MethodHandles.Lookup lookup = MethodHandles.privateLookupIn(screenConstructor, MethodHandles.lookup());
            MethodType sam = MethodType.methodType(factory.getReturnType(), factory.getParameterTypes());
            var implemented = LambdaMetafactory.metafactory(
                    lookup,
                    factory.getName(),
                    MethodType.methodType(screenConstructor),
                    sam,
                    MethodHandles.lookup().findStatic(ClientEvents.class, "openCitizen",
                            MethodType.methodType(CitizenScreen.class, AbstractContainerMenu.class,
                                    Inventory.class, Component.class)),
                    MethodType.methodType(CitizenScreen.class, AbstractContainerMenu.class,
                            Inventory.class, Component.class))
                    .getTarget()
                    .invoke();
            register.invoke(event, CivitasRegistry.CITIZEN_MENU.get(), implemented);
        } catch (Throwable failure) {
            throw new IllegalStateException("Could not register the citizen screen", failure);
        }
    }

    @SuppressWarnings("unused")
    private static CitizenScreen openCitizen(AbstractContainerMenu menu, Inventory inventory, Component title) {
        return new CitizenScreen((CitizenMenu) menu, inventory, title);
    }
}
