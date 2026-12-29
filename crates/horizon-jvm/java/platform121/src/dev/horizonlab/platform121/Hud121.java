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
        // NeoForge's overlays stack on the heights its `gui` keeps.
        Render121.hollowGui();
        Screens121.size(width, height);
        Client121.enter(player, s);
        try {
            Client121.tick(player);
            // The time since the last frame, for what moves by it (Jade's box growing to its text).
            Screens121.frameTime();
            String[] world = new String[1];
            part("what the mods draw in the world", () -> world[0] = World121.frame());
            Graphics121 recording = Graphics121.begin();
            StringBuilder ops = new StringBuilder("[");
            try {
                var graphics = Screens121.recorder();
                Screens121.drawing(graphics);
                part("the mods' HUD", () -> Loader121.get().hud(graphics));
                // As text at once: it is only sent on, and what draws in the world is long.
                String drawn = recording.finish().toString();
                ops.append(drawn, 1, drawn.length() - 1);
            } finally {
                Screens121.drawing(null);
                recording.finish();
            }
            if (world[0] != null) ops.append(ops.length() > 1 ? "," : "").append(world[0]);
            double[] view = {1.0};
            part("the field of view", () -> view[0] = fovFactor(net.minecraft.client.Minecraft.getInstance()));
            if (Math.abs(view[0] - 1.0) > 1e-3) {
                ops.append(ops.length() > 1 ? "," : "").append("{\"op\":\"fov\",\"factor\":").append(view[0]).append('}');
            }
            if (Client121.letGo != 0) {
                ops.append(ops.length() > 1 ? "," : "").append("{\"op\":\"let_go\",\"keys\":").append(Client121.letGo).append('}');
            }
            return ops.append(']').toString();
        } finally {
            Client121.leave();
        }
    }

    /**
     * The field of view the mods make, over the player's setting: GameRenderer.getFov with what they put into it (Zoomify), the
     * renderer's own modifier at 1, so only theirs is left (and vanilla's in water and lava, which Horizon applies itself: left out).
     */
    private static double fovFactor(net.minecraft.client.Minecraft client) {
        if (client == null || client.gameRenderer == null || client.options == null) return 1.0;
        var renderer = (dev.horizonlab.platform121.mixin.GameRendererAccess) client.gameRenderer;
        renderer.horizon$setFov(1f);
        renderer.horizon$setOldFov(1f);
        var camera = client.gameRenderer.getMainCamera();
        double vanilla = client.options.fov().get();
        double made = renderer.horizon$getFov(camera, 1f, true);
        var fluid = camera.getFluidInCamera();
        if (fluid == net.minecraft.world.level.material.FogType.WATER || fluid == net.minecraft.world.level.material.FogType.LAVA) {
            vanilla *= net.minecraft.util.Mth.lerp(client.options.fovEffectScale().get(), 1.0, 0.85714287F);
        }
        return vanilla > 0 && Double.isFinite(made) && made > 0 ? made / vanilla : 1.0;
    }

    /** One part of the HUD: one that fails is left out, the others draw. */
    static void part(String name, Runnable draw) {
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
    static void stats(ServerPlayer player, JsonObject s) {
        if (s.has("health")) player.setHealth((float) s.get("health").getAsDouble());
        if (s.has("food")) player.getFoodData().setFoodLevel(s.get("food").getAsInt());
        if (s.has("saturation")) player.getFoodData().setSaturation((float) s.get("saturation").getAsDouble());
        if (s.has("permission")) Mirror121.permission(player.getUUID(), s.get("permission").getAsInt());
        if (s.has("exhaustion")) player.getFoodData().setExhaustion((float) s.get("exhaustion").getAsDouble());
        if (s.has("absorption")) player.setAbsorptionAmount((float) s.get("absorption").getAsDouble());
        if (s.has("effects")) {
            var active = player.getActiveEffectsMap();
            active.clear();
            for (var e : s.getAsJsonArray("effects")) {
                var o = e.getAsJsonObject();
                var effect = net.minecraft.core.registries.BuiltInRegistries.MOB_EFFECT.getHolder(
                        net.minecraft.resources.ResourceLocation.parse(o.get("id").getAsString()));
                if (effect.isEmpty()) continue;
                active.put(effect.get(), new net.minecraft.world.effect.MobEffectInstance(effect.get(),
                        o.get("duration").getAsInt(), o.get("amplifier").getAsInt()));
            }
        }
        if (s.has("air")) player.setAirSupply(s.get("air").getAsInt());
        if (s.has("xp_level")) player.experienceLevel = s.get("xp_level").getAsInt();
        if (s.has("xp_progress")) player.experienceProgress = (float) s.get("xp_progress").getAsDouble();
        PlayerWatch121.given(player);
    }
}
