package com.civitas;

import com.civitas.ai.mc.CivitasAiLifecycle;
import com.civitas.ai.mc.nav.McNavModule;
import com.civitas.ai.mc.settle.McSettleModule;
import com.civitas.ai.mc.build.McBuildModule;
import com.civitas.ai.mc.need.McNeedModule;
import com.civitas.ai.mc.supply.McSupplyModule;
import com.civitas.command.CivitasCommands;
import com.civitas.data.CivitasDataListeners;
import com.civitas.entity.CitizenEntity;
import com.civitas.network.CivitasNetwork;
import com.civitas.registry.CivitasRegistry;
import com.civitas.town.Town;
import com.civitas.town.TownManager;
import com.civitas.town.TownProtection;
import com.civitas.town.TownSavedData;
import com.civitas.town.VaultManager;
import com.civitas.town.WheatTrade;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.AddReloadListenerEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Mod(Civitas.MODID)
public final class Civitas {
    public static final String MODID = "civitas";
    public static final Logger LOGGER = LoggerFactory.getLogger("Civitas");
    /** Time scale for waits, planning, wages and path steps. 1 is real-time. */
    public static final int DEV_SPEED = 1;

    public static int pace(int ticks) {
        if (ticks <= 1) {
            return Math.max(0, ticks);
        }
        return Math.max(1, ticks / DEV_SPEED);
    }

    public Civitas(IEventBus modEventBus) {
        CivitasRegistry.register(modEventBus);
        modEventBus.addListener(this::commonSetup);
        modEventBus.addListener(Civitas::registerPayloads);
        modEventBus.addListener(Civitas::registerAttributes);

        NeoForge.EVENT_BUS.addListener(Civitas::addReloadListeners);
        NeoForge.EVENT_BUS.addListener(TownProtection::onBreak);
        NeoForge.EVENT_BUS.addListener(TownProtection::onDetonate);
        NeoForge.EVENT_BUS.addListener(CivitasCommands::register);
        McNavModule.install();
        McSettleModule.install();
        McSupplyModule.install();
        McBuildModule.install();
        McNeedModule.install();
        NeoForge.EVENT_BUS.addListener(McNavModule::onLevelUnloaded);
        NeoForge.EVENT_BUS.addListener(McSettleModule::onLevelUnloaded);
        NeoForge.EVENT_BUS.addListener(McSupplyModule::onLevelUnloaded);
        NeoForge.EVENT_BUS.addListener(McBuildModule::onLevelUnloaded);
        NeoForge.EVENT_BUS.addListener(McNeedModule::onLevelUnloaded);
        NeoForge.EVENT_BUS.addListener(McNeedModule::onBreak);
        NeoForge.EVENT_BUS.addListener(McNeedModule::onPlace);
        NeoForge.EVENT_BUS.addListener(McNavModule::onServerStopping);
        NeoForge.EVENT_BUS.addListener(McSettleModule::onServerStopping);
        NeoForge.EVENT_BUS.addListener(McSupplyModule::onServerStopping);
        NeoForge.EVENT_BUS.addListener(McBuildModule::onServerStopping);
        NeoForge.EVENT_BUS.addListener(McNeedModule::onServerStopping);
        NeoForge.EVENT_BUS.addListener(CivitasAiLifecycle::onLevelTick);
        NeoForge.EVENT_BUS.addListener(CivitasAiLifecycle::onLevelUnload);
        NeoForge.EVENT_BUS.addListener(CivitasAiLifecycle::onServerStopping);
        // Recover durable vault intents before ordinary town simulation can
        // mutate the player or vault containers on this server tick.
        NeoForge.EVENT_BUS.addListener((ServerTickEvent.Post event) -> WheatTrade.recover(event.getServer()));
        NeoForge.EVENT_BUS.addListener((ServerTickEvent.Post event) -> VaultManager.onServerTick(event.getServer()));
        NeoForge.EVENT_BUS.addListener((ServerTickEvent.Post event) -> TownManager.tick(event.getServer()));
        NeoForge.EVENT_BUS.addListener(Civitas::onPlayerLogin);
        NeoForge.EVENT_BUS.addListener(net.neoforged.bus.api.EventPriority.LOWEST, com.civitas.town.WorkRamp::onBreak);
        LOGGER.info("Civitas bootstrap: loading town simulation");
    }

    private void commonSetup(FMLCommonSetupEvent event) {
        LOGGER.info("Civitas common setup complete");
    }

    private static void registerPayloads(RegisterPayloadHandlersEvent event) {
        CivitasNetwork.register(event);
    }

    private static void registerAttributes(EntityAttributeCreationEvent event) {
        event.put(CivitasRegistry.CITIZEN.get(), CitizenEntity.createAttributes().build());
    }

    private static void addReloadListeners(AddReloadListenerEvent event) {
        // Buildings first, then style overlays merge into the same registry.
        event.addListener(new CivitasDataListeners.Buildings());
        event.addListener(new CivitasDataListeners.Styles());
        event.addListener(new CivitasDataListeners.Jobs());
        event.addListener(new CivitasDataListeners.Rules());
    }

    private static void onPlayerLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) {
            return;
        }
        TownSavedData data = TownSavedData.get(player.server);
        Town town = data.findTownOfPlayer(player.getUUID());
        if (town != null) {
            player.sendSystemMessage(Component.literal("§6[Civitas] §f欢迎回到 “" + town.name
                    + "”§f。使用 §e/civitas gui §f打开总览。"));
        } else if (data.count() > 0) {
            player.sendSystemMessage(Component.literal("§6[Civitas] §f附近已有城镇。用 §e/civitas join §f登记，"
                    + "或用 §e1 原木 + 1 泥土 §f合成奠基契约，右键地面建立新城镇。"));
        } else {
            player.sendSystemMessage(Component.literal("§6[Civitas] §f欢迎。手持 §e奠基契约 §f右键地面，"
                    + "在背包中用 §e1 原木 + 1 泥土 §f合成契约。"));
        }
    }
}
