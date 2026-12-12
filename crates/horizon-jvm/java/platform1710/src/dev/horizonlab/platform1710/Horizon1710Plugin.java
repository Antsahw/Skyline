package dev.horizonlab.platform1710;

import java.util.Map;

/**
 * The bridge's way into a Forge 1.7.10 game (docs/java-bridge-1710.md, phase 1), loaded as a
 * coremod by name (`-Dfml.coreMods.load`, the jar on the class path): it runs before the game
 * makes its window. When Horizon started this game (`HORIZON_REMOTE_CONNECT`), the window is
 * made hidden (lwjgl3ify's pre-create event, SDL's `hidden` property) and the conversation with
 * Horizon starts on a thread of its own ({@link Runtime1710}); its first call waits for every
 * mod to load. Started by hand, it does nothing.
 *
 * FML 1.7.10's classes are obfuscated in the jar it ships and renamed while loading, so the
 * platform reaches the game by reflection, by the names they have at run time.
 */
@cpw.mods.fml.relauncher.IFMLLoadingPlugin.SortingIndex(1001)
public final class Horizon1710Plugin implements cpw.mods.fml.relauncher.IFMLLoadingPlugin {
    public Horizon1710Plugin() {
        String connect = System.getenv("HORIZON_REMOTE_CONNECT");
        if (connect == null || connect.isEmpty()) return;
        try {
            Hidden.install();
        } catch (Throwable t) {
            System.err.println("[horizon1710] the window can't be hidden: " + t);
        }
        dev.horizonlab.bridge.remote.Child.serveInGame(new Runtime1710());
    }

    @Override
    public String[] getASMTransformerClass() {
        return new String[] {"dev.horizonlab.platform1710.Transformer1710"};
    }

    @Override
    public String getModContainerClass() {
        return null;
    }

    @Override
    public String getSetupClass() {
        return null;
    }

    @Override
    public void injectData(Map<String, Object> data) {}

    @Override
    public String getAccessTransformerClass() {
        return null;
    }
}
