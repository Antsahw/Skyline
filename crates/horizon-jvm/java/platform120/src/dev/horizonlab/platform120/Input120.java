package dev.horizonlab.platform120;

import com.google.gson.JsonObject;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;

/**
 * A player's clicks, wheel and keys, told to the mods' client half before anything else is done with
 * them (as platform121's Input121): a mod may take one (Create's super glue takes the click that picks
 * a corner), and then neither the game nor the server half sees it. Runs in the stand-in client
 * ({@link Hud120#during}).
 */
final class Input120 {
    private Input120() {}

    /** What a mod said to an input: whether it took it, and whether the arm swings. */
    record Said(boolean taken, boolean swing) {
        static final Said NOTHING = new Said(false, false);
        /** The client's own part is over (an event ended it); the click still goes to the server. */
        static final Said ENDED = new Said(false, false);
    }

    /**
     * The client's part of using what is held on what is looked at (MultiPlayerGameMode.useItemOn and
     * useItem), for the mods' blocks and items: where many open a screen of theirs or send their server
     * half a packet. What it does to the world is dropped, and to the inventory undone.
     */
    private static void use(Minecraft client, InteractionHand hand) {
        var player = client.player;
        var level = client.level;
        if (player == null || level == null || player.isSpectator()) return;
        var inventory = player.getInventory();
        var had = new ItemStack[inventory.getContainerSize()];
        for (int i = 0; i < had.length; i++) {
            had[i] = inventory.getItem(i);
            if (!had[i].isEmpty()) inventory.setItem(i, had[i].copy());
        }
        try {
            var stack = player.getItemInHand(hand);
            boolean theirs = !stack.isEmpty() && modded(BuiltInRegistries.ITEM.getKey(stack.getItem()));
            if (client.hitResult instanceof net.minecraft.world.phys.BlockHitResult hit
                    && hit.getType() == net.minecraft.world.phys.HitResult.Type.BLOCK) {
                var state = level.getBlockState(hit.getBlockPos());
                var context = new net.minecraft.world.item.context.UseOnContext(player, hand, hit);
                if (theirs && Loader120.get().useFirst(stack, context) != net.minecraft.world.InteractionResult.PASS) return;
                boolean passes = player.isSecondaryUseActive()
                        && !(player.getMainHandItem().isEmpty() && player.getOffhandItem().isEmpty());
                if (!passes && modded(BuiltInRegistries.BLOCK.getKey(state.getBlock()))
                        && state.use(level, player, hand, hit).consumesAction()) return;
                if (theirs && stack.useOn(context)
                        != net.minecraft.world.InteractionResult.PASS) return;
            }
            if (theirs && !player.getCooldowns().isOnCooldown(stack.getItem())) stack.use(level, player, hand);
        } finally {
            for (int i = 0; i < had.length; i++) inventory.setItem(i, had[i]);
        }
    }

    private static boolean modded(net.minecraft.resources.ResourceLocation id) {
        return !"minecraft".equals(id.getNamespace());
    }

    /** `input`: `{kind: use|attack, off}`, `{kind: button, button, down}`, `{kind: scroll, x, y}` or `{kind: key, key, down}`. */
    static Said run(ServerPlayer player, JsonObject state, JsonObject input) {
        var said = new Said[] {Said.NOTHING};
        var hit0 = new net.minecraft.world.phys.BlockHitResult[1];
        Hud120.during(player, state, client -> {
            Keys120.holdFor(player.getUUID());
            try {
                var loader = Loader120.get();
                switch (input.get("kind").getAsString()) {
                    case "use" -> {
                        var hand = input.get("off").getAsBoolean() ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
                        said[0] = loader.clientUse(client, hand);
                        if (said[0] == Said.NOTHING) use(client, hand);
                    }
                    case "attack" -> {
                        said[0] = loader.clientAttack(client);
                        if (said[0] == Said.NOTHING && client.hitResult instanceof net.minecraft.world.phys.BlockHitResult hit
                                && hit.getType() == net.minecraft.world.phys.HitResult.Type.BLOCK) hit0[0] = hit;
                    }
                    case "button" -> said[0] = new Said(loader.clientButton(client, input.get("button").getAsInt(),
                            input.get("down").getAsBoolean()), false);
                    case "scroll" -> said[0] = new Said(loader.clientScroll(client, input.get("y").getAsDouble()), false);
                    case "key" -> loader.clientKey(client, input.get("key").getAsInt(), input.get("down").getAsBoolean());
                    default -> {}
                }
            } finally {
                net.minecraft.client.KeyMapping.releaseAll();
            }
        });
        // The server hears of the hit once the client is done with it, with no client standing in.
        if (hit0[0] != null && Loader120.get().serverAttack(player, hit0[0])) return new Said(true, true);
        return said[0];
    }
}
