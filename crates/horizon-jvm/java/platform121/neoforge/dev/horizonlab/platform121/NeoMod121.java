package dev.horizonlab.platform121;

/**
 * The platform as a NeoForge mod (its META-INF/neoforge.mods.toml names it): made by NeoForge as
 * it loads the mods, beside them. Once the client has finished loading (its first resource
 * reload: every mod constructed, the models baked), and when Horizon started this game, it hides
 * the client's window (the game is Horizon's to show) and answers Horizon's calls
 * (NeoRuntime121), as ForgeMod120 does for Forge 1.20.1.
 */
@net.neoforged.fml.common.Mod("horizon_platform121")
public final class NeoMod121 {
    private static volatile boolean serving;

    public NeoMod121(net.neoforged.bus.api.IEventBus modBus) {
        System.out.println("[horizon] platform loaded under NeoForge");
        if (System.getenv("HORIZON_REMOTE_CONNECT") == null) return;
        // Each client tick until the client has loaded (no overlay left): then once.
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(
                (net.neoforged.neoforge.client.event.ClientTickEvent.Post e) -> loaded());
    }

    private static void loaded() {
        var minecraft = net.minecraft.client.Minecraft.getInstance();
        if (serving || minecraft.getOverlay() != null) return;
        serving = true;
        org.lwjgl.glfw.GLFW.glfwHideWindow(minecraft.getWindow().getWindow());
        System.out.println("[horizon] connecting to Horizon");
        dev.horizonlab.bridge.remote.Child.serveInGame(new NeoRuntime121());
    }
}
