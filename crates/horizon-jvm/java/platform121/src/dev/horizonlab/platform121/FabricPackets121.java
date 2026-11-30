package dev.horizonlab.platform121;

import io.netty.buffer.Unpooled;
import net.fabricmc.fabric.api.networking.v1.PacketSender;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.fabric.impl.networking.PayloadTypeRegistryImpl;
import net.fabricmc.fabric.impl.networking.server.ServerNetworkingImpl;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

/**
 * Payload networking (docs/java-bridge-121.md, M3) as mods use it through Fabric API: what a mod
 * sends a mirror player (ServerPlayNetworking.send) is taken as a {@code packet} event for Horizon
 * to deliver to the real player's client half (channel id and the payload as the mod's codec writes
 * it), and what that client half sends back ({@link #receive}) is decoded with the mod's codec and
 * handed to the receiver the mod registered, as a server's packet listener would.
 */
final class FabricPackets121 {
    private FabricPackets121() {}

    /** A packet a mod sent {@code player}: only custom payloads travel; the rest is Horizon's own. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    static void sent(ServerPlayer player, Packet<?> packet) {
        if (!(packet instanceof ClientboundCustomPayloadPacket custom)) return;
        CustomPacketPayload payload = custom.payload();
        ResourceLocation id = payload.type().id();
        var registered = PayloadTypeRegistryImpl.PLAY_S2C.get(id);
        if (registered == null) {
            System.err.println("Mirror121: a payload " + id + " was sent with no S2C type registered");
            return;
        }
        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), Server121.registries());
        ((net.minecraft.network.codec.StreamCodec) registered.codec()).encode(buf, payload);
        byte[] body = new byte[buf.readableBytes()];
        buf.readBytes(body);
        Mirror121.emit("packet", new Object[] {player.getUUID().toString(), id.toString(), body});
    }

    /**
     * A payload the real player's client half sent to the server: decoded with the mod's C2S
     * codec and given to the mod's receiver. Answers whether a receiver took it.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    static boolean receive(ServerPlayer player, String channel, byte[] body) {
        ResourceLocation id = ResourceLocation.parse(channel);
        var handler = (ServerPlayNetworking.PlayPayloadHandler) ServerNetworkingImpl.PLAY.getHandler(id);
        var registered = PayloadTypeRegistryImpl.PLAY_C2S.get(id);
        if (handler == null || registered == null) return false;
        var buf = new RegistryFriendlyByteBuf(Unpooled.wrappedBuffer(body), Server121.registries());
        CustomPacketPayload payload = (CustomPacketPayload) ((net.minecraft.network.codec.StreamCodec) registered.codec()).decode(buf);
        handler.receive(payload, new ServerPlayNetworking.Context() {
            @Override
            public net.minecraft.server.MinecraftServer server() {
                return player.getServer();
            }

            @Override
            public ServerPlayer player() {
                return player;
            }

            @Override
            public PacketSender responseSender() {
                return sender(player);
            }
        });
        return true;
    }

    /** The sender a mod's handler answers through: the player's connection (swallowed into events). */
    static PacketSender sender(ServerPlayer player) {
        return new PacketSender() {
            @Override
            public Packet<?> createPacket(CustomPacketPayload payload) {
                return ServerNetworkingImpl.createS2CPacket(payload);
            }

            @Override
            public void sendPacket(Packet<?> packet, PacketSendListener listener) {
                player.connection.send(packet);
            }

            @Override
            public void disconnect(Component reason) {}
        };
    }

    /**
     * A payload a mod's client half sends (ClientPlayNetworking.send): encoded with its C2S codec
     * and said as a `serverPacket` event, for Horizon to give the server half's receiver.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static void clientSend(CustomPacketPayload payload) {
        ResourceLocation id = payload.type().id();
        var registered = PayloadTypeRegistryImpl.PLAY_C2S.get(id);
        if (registered == null) {
            System.err.println("Mirror121: a payload " + id + " was sent with no C2S type registered");
            return;
        }
        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), Server121.registries());
        ((net.minecraft.network.codec.StreamCodec) registered.codec()).encode(buf, payload);
        byte[] body = new byte[buf.readableBytes()];
        buf.readBytes(body);
        Mirror121.emit("serverPacket", new Object[] {"", id.toString(), body});
    }

    /**
     * A payload Horizon's server half sent the player, for the mods' client half in this JVM: decoded
     * with the S2C codec and given to the receiver the mod registered with ClientPlayNetworking.
     * Answers whether one took it.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    static boolean clientReceive(String channel, byte[] body) {
        ResourceLocation id = ResourceLocation.parse(channel);
        var handler = (net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking.PlayPayloadHandler)
                net.fabricmc.fabric.impl.networking.client.ClientNetworkingImpl.PLAY.getHandler(id);
        var registered = PayloadTypeRegistryImpl.PLAY_S2C.get(id);
        if (handler == null || registered == null) return false;
        var buf = new RegistryFriendlyByteBuf(Unpooled.wrappedBuffer(body), Server121.registries());
        CustomPacketPayload payload = (CustomPacketPayload) ((net.minecraft.network.codec.StreamCodec) registered.codec()).decode(buf);
        handler.receive(payload, new net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking.Context() {
            @Override
            public net.minecraft.client.Minecraft client() {
                return Screens121.minecraft();
            }

            @Override
            public net.minecraft.client.player.LocalPlayer player() {
                return null;
            }

            @Override
            public PacketSender responseSender() {
                return new PacketSender() {
                    @Override
                    public Packet<?> createPacket(CustomPacketPayload p) {
                        return ServerNetworkingImpl.createS2CPacket(p);
                    }

                    @Override
                    public void sendPacket(Packet<?> packet, PacketSendListener listener) {}

                    @Override
                    public void disconnect(Component reason) {}
                };
            }
        });
        return true;
    }
}
