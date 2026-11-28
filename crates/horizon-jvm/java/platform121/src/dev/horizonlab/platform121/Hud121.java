package dev.horizonlab.platform121;

import com.google.gson.JsonObject;
import net.minecraft.server.level.ServerPlayer;

/**
 * What the 1.21.1 mods draw on a player's HUD (docs/java-bridge-121.md, M6): a mod's
 * {@code HudRenderCallback} (Fabric's, fired from its own handler at the end of {@code Gui.render}).
 * Horizon draws the HUD itself, so only what the mods draw is kept: the callback runs here with
 * the player's numbers as Horizon has them, into the recorder.
 */
public final class Hud121 {
    private Hud121() {}

    private static final java.util.Map<String, Integer> FAILURES = new java.util.HashMap<>();

    /**
     * The mods' HUD for `player` at a `width`x`height` GUI: the frame's operations as JSON.
     * `state` is the player as Horizon has them (health, food, air, experience).
     */
    public static synchronized String frame(ServerPlayer player, String state, int width, int height) {
        JsonObject s = com.google.gson.JsonParser.parseString(state).getAsJsonObject();
        stats(player, s);
        var client = Screens121.minecraft();
        var access = (dev.horizonlab.platform121.mixin.MinecraftAccess) client;
        // The client's player, as the mirror's has it: what the mods' overlays read.
        var local = Mirror121.clientPlayerLike(player, client.player);
        access.horizon$setPlayer(local);
        Graphics121 recording = Graphics121.begin();
        try {
            var graphics = Screens121.recorder();
            part("HudRenderCallback", () -> net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback.EVENT.invoker()
                    .onHudRender(graphics, net.minecraft.client.DeltaTracker.ONE));
            return recording.finish().toString();
        } finally {
            recording.finish();
        }
    }

    private static void part(String name, Runnable draw) {
        try {
            draw.run();
        } catch (RuntimeException | LinkageError e) {
            if (FAILURES.merge(name, 1, Integer::sum) <= 3) {
                System.out.println("Hud121: " + name + " failed: " + e);
                int shown = 0;
                for (StackTraceElement at : e.getStackTrace()) {
                    System.out.println("    at " + at);
                    if (++shown >= 8 || at.getClassName().startsWith("dev.horizonlab")) break;
                }
            }
        }
    }

    /** The player's numbers as Horizon has them. */
    private static void stats(ServerPlayer player, JsonObject s) {
        if (s.has("health")) player.setHealth((float) s.get("health").getAsDouble());
        if (s.has("food")) player.getFoodData().setFoodLevel(s.get("food").getAsInt());
        if (s.has("saturation")) player.getFoodData().setSaturation((float) s.get("saturation").getAsDouble());
        if (s.has("air")) player.setAirSupply(s.get("air").getAsInt());
        if (s.has("xp_level")) player.experienceLevel = s.get("xp_level").getAsInt();
        if (s.has("xp_progress")) player.experienceProgress = (float) s.get("xp_progress").getAsDouble();
    }
}
