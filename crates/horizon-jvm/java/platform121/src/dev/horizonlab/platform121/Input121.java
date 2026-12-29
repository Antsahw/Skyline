package dev.horizonlab.platform121;

import com.google.gson.JsonObject;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;

/**
 * A player's clicks, wheel and keys, told to the mods' client half before anything else is done
 * with them, as the game's mouse and keyboard handlers would: a mod may take one (Create's super
 * glue takes the click that picks a corner, its schematic the wheel), and then neither the game
 * nor the server half sees it. Runs in the player's stand-in client ({@link Client121}).
 */
final class Input121 {
    private Input121() {}

    /** What a mod said to an input: whether it took it, and whether the arm swings. */
    record Said(boolean taken, boolean swing) {
        static final Said NOTHING = new Said(false, false);
        /** The client's own part is over (an event ended it); the click still goes to the server. */
        static final Said ENDED = new Said(false, false);
    }

    /** While a click's client part runs: its sounds and particles are the server half's to make here. */
    static boolean quiet;

    /**
     * The client's part of using what is held on what is looked at (MultiPlayerGameMode.useItemOn and
     * useItem), for the mods' blocks and items: where many open a screen of theirs (a station, a
     * clipboard) or send their server half a payload. What it does to the world is dropped, and the
     * client's copy of the inventory is Horizon's again after.
     */
    private static void use(net.minecraft.client.Minecraft client, InteractionHand hand) {
        var player = client.player;
        var level = client.level;
        if (player == null || level == null || player.isSpectator()) return;
        var stack = player.getItemInHand(hand);
        boolean theirs = !stack.isEmpty() && modded(net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.getItem()));
        if (client.hitResult instanceof net.minecraft.world.phys.BlockHitResult hit
                && hit.getType() == net.minecraft.world.phys.HitResult.Type.BLOCK) {
            var state = level.getBlockState(hit.getBlockPos());
            var context = new net.minecraft.world.item.context.UseOnContext(player, hand, hit);
            if (theirs && Loader121.get().useFirst(stack, context) != net.minecraft.world.InteractionResult.PASS) return;
            boolean passes = player.isSecondaryUseActive()
                    && !(player.getMainHandItem().isEmpty() && player.getOffhandItem().isEmpty());
            if (!passes && modded(net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock()))) {
                var said = state.useItemOn(stack, level, player, hand, hit);
                if (said.consumesAction()) return;
                if (said == net.minecraft.world.ItemInteractionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION && hand == InteractionHand.MAIN_HAND
                        && state.useWithoutItem(level, player, hit).consumesAction()) return;
            }
            if (theirs && stack.useOn(context)
                    != net.minecraft.world.InteractionResult.PASS) return;
        }
        if (theirs && !player.getCooldowns().isOnCooldown(stack.getItem())) stack.use(level, player, hand);
    }

    private static boolean modded(net.minecraft.resources.ResourceLocation id) {
        return !"minecraft".equals(id.getNamespace());
    }

    /** `input`: `{kind: use|attack|pick, off}`, `{kind: button, button, down}`, `{kind: scroll, x, y}` or `{kind: key, key, down}`. */
    static Said run(ServerPlayer player, JsonObject state, JsonObject input) {
        Client121.enter(player, state);
        // For what asks the block entity's level too, which is the server's own here (ProjectRed's generator took the
        // client's click for the server's).
        var side = (dev.horizonlab.platform121.mixin.LevelAccess) player.serverLevel();
        side.horizon$setClientSide(true);
        try {
            Keys121.hold(player.getUUID(), false);
            var said = new Said[] {Said.NOTHING};
            var client = Screens121.minecraft();
            var loader = Loader121.get();
            Hud121.part("a player's input", () -> {
                switch (input.get("kind").getAsString()) {
                    case "use" -> {
                        var hand = input.get("off").getAsBoolean() ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
                        said[0] = loader.clientUse(client, hand);
                        if (said[0] != Said.NOTHING) return;
                        quiet = true;
                        try {
                            use(client, hand);
                        } finally {
                            quiet = false;
                            Client121.carriedChanged(player.getUUID());
                        }
                    }
                    case "attack" -> said[0] = loader.clientAttack(client);
                    case "button" -> said[0] = new Said(loader.clientButton(client, input.get("button").getAsInt(),
                            input.get("down").getAsBoolean()), false);
                    case "scroll" -> said[0] = new Said(loader.clientScroll(client, input.get("x").getAsDouble(),
                            input.get("y").getAsDouble()), false);
                    case "key" -> loader.clientKey(client, input.get("key").getAsInt(), input.get("down").getAsBoolean());
                    case "config" -> said[0] = new Said(Config121.open(input.get("mod").getAsString()), false);
                    default -> {}
                }
            });
            return said[0];
        } finally {
            side.horizon$setClientSide(false);
            Keys121.release();
            Client121.leave();
        }
    }
}
