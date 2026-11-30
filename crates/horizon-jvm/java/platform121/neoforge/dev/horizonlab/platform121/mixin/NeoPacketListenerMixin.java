package dev.horizonlab.platform121.mixin;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;

/**
 * A mirror player's packet listener under NeoForge (ServerCommonPacketListenerMixin swallows what
 * it is sent): it has no connection, so NeoForge's questions of one (which payload channels the
 * client has, what kind of client it is) are answered as for a NeoForge client with every channel:
 * what a mod sends it then goes out, to Horizon (Loader121.sent). NeoForge's jar only.
 */
@Mixin(ServerCommonPacketListenerImpl.class)
public abstract class NeoPacketListenerMixin implements net.neoforged.neoforge.common.extensions.ICommonPacketListener {
    @Override
    public boolean hasChannel(ResourceLocation channel) {
        return true;
    }

    @Override
    public net.neoforged.neoforge.network.connection.ConnectionType getConnectionType() {
        return net.neoforged.neoforge.network.connection.ConnectionType.NEOFORGE;
    }
}
