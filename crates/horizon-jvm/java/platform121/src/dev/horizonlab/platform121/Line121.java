package dev.horizonlab.platform121;

import java.util.function.Consumer;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;

/**
 * What a stand-in player's packets run over (Client121.line): open, and nothing of it is a network. What a mod sends
 * through it itself goes where the player's own listener sends.
 */
public final class Line121 extends Connection {
    private final Consumer<Packet<?>> sends;

    Line121(PacketFlow takes, Consumer<Packet<?>> sends) {
        super(takes);
        this.sends = sends;
    }

    @Override
    public void send(Packet<?> packet, PacketSendListener then, boolean flush) {
        sends.accept(packet);
    }
}
