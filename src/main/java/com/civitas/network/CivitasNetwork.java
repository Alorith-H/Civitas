package com.civitas.network;

import com.civitas.Civitas;
import com.civitas.town.TownManager;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

public final class CivitasNetwork {
    private CivitasNetwork() {
    }

    public static void register(RegisterPayloadHandlersEvent event) {
        PayloadRegistrar registrar = event.registrar("1");
        registrar.playToClient(SnapshotPayload.TYPE, SnapshotPayload.CODEC,
                CivitasNetwork::handleSnapshot);
        registrar.playToServer(ActionPayload.TYPE, ActionPayload.CODEC,
                CivitasNetwork::handleAction);
    }

    private static void handleSnapshot(SnapshotPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (FMLEnvironment.dist.isClient()) {
                ClientPacketHandler.handleSnapshot(payload.tag());
            }
        });
    }

    private static void handleAction(ActionPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player) {
                TownManager.handleAction(player, payload.tag());
            }
        });
    }

    public static void sendSnapshot(ServerPlayer player, CompoundTag tag) {
        PacketDistributor.sendToPlayer(player, new SnapshotPayload(tag));
    }

    public static void sendAction(CompoundTag tag) {
        PacketDistributor.sendToServer(new ActionPayload(tag));
    }

    public record SnapshotPayload(CompoundTag tag) implements CustomPacketPayload {
        public static final Type<SnapshotPayload> TYPE = new Type<>(
                ResourceLocation.fromNamespaceAndPath(Civitas.MODID, "town_snapshot"));
        public static final StreamCodec<RegistryFriendlyByteBuf, SnapshotPayload> CODEC =
                StreamCodec.composite(ByteBufCodecs.COMPOUND_TAG, SnapshotPayload::tag,
                        SnapshotPayload::new).cast();

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record ActionPayload(CompoundTag tag) implements CustomPacketPayload {
        public static final Type<ActionPayload> TYPE = new Type<>(
                ResourceLocation.fromNamespaceAndPath(Civitas.MODID, "town_action"));
        public static final StreamCodec<RegistryFriendlyByteBuf, ActionPayload> CODEC =
                StreamCodec.composite(ByteBufCodecs.COMPOUND_TAG, ActionPayload::tag,
                        ActionPayload::new).cast();

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }
}
