package dev.horizonlab.hello121;

import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/** A payload a client sends and the server echoes back, as mods' networking does. */
public final class Echo121 {
    private Echo121() {}

    public record Echo(String text) implements CustomPacketPayload {
        public static final Type<Echo> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("hello121", "echo"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Echo> CODEC =
                StreamCodec.of((buf, echo) -> buf.writeUtf(echo.text()), buf -> new Echo(buf.readUtf()));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** A screen a client receiver opens itself (as a config screen is): one red box. */
    public static final class Panel extends net.minecraft.client.gui.screens.Screen {
        Panel() {
            super(net.minecraft.network.chat.Component.literal("Panel"));
        }

        @Override
        public void render(net.minecraft.client.gui.GuiGraphics graphics, int mouseX, int mouseY, float delta) {
            graphics.fill(10, 10, 60, 40, 0xFFCC2222);
            graphics.drawString(this.font, "hello121 panel", 12, 20, 0xFFFFFF);
        }
    }

    private static int ticks;

    public static void register() {
        net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents.JOIN.register((handler, sender, server) ->
                sender.sendPacket(new Echo("joined:" + handler.getPlayer().getGameProfile().getName())));
        net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (++ticks == 1) {
                for (var player : server.getPlayerList().getPlayers()) {
                    ServerPlayNetworking.send(player, new Echo("tick"));
                }
            }
        });
        PayloadTypeRegistry.playC2S().register(Echo.TYPE, Echo.CODEC);
        PayloadTypeRegistry.playS2C().register(Echo.TYPE, Echo.CODEC);
        net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking.registerGlobalReceiver(Echo.TYPE,
                (echo, context) -> {
                    System.out.println("hello121 client got " + echo.text());
                    if (echo.text().equals("screen")) {
                        net.minecraft.client.Minecraft.getInstance().setScreen(new Panel());
                    }
                    if (echo.text().equals("tick")) {
                        net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking.send(new Echo("reply"));
                    }
                });
        ServerPlayNetworking.registerGlobalReceiver(Echo.TYPE,
                (echo, context) -> ServerPlayNetworking.send(context.player(), new Echo("echo:" + echo.text())));
    }
}
