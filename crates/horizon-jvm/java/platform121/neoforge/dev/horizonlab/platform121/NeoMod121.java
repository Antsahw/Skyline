package dev.horizonlab.platform121;

/**
 * The platform as a NeoForge mod (its META-INF/neoforge.mods.toml names it): made by NeoForge as
 * it loads the mods, beside them. When Horizon started this game, once the client has finished
 * loading (its first resource reload: every mod constructed, the models baked), it keeps that
 * client's resources and models (NeoLoader121.real), hides its window (the game is Horizon's to
 * show), parks it headless (Loader121.goHeadless: no more frames, ticks or GL) and answers
 * Horizon's calls (NeoRuntime121), as ForgeMod120 does for Forge 1.20.1.
 */
@net.neoforged.fml.common.Mod("horizon_platform121")
public final class NeoMod121 {
    public NeoMod121(net.neoforged.bus.api.IEventBus modBus) {
        System.out.println("[horizon] platform loaded under NeoForge (" + Loader121.get().getClass().getSimpleName() + ")");
        if (System.getenv("HORIZON_REMOTE_CONNECT") == null) return;
        Loader121.whenLoaded(() -> {
            var minecraft = net.minecraft.client.Minecraft.getInstance();
            NeoLoader121.real = minecraft;
            org.lwjgl.glfw.GLFW.glfwHideWindow(minecraft.getWindow().getWindow());
            Loader121.goHeadless();
            System.out.println("[horizon] connecting to Horizon");
            dev.horizonlab.bridge.remote.Child.serveInGame(new NeoRuntime121());
        });
    }
}
