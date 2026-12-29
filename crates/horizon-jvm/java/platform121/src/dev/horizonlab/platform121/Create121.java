package dev.horizonlab.platform121;

import java.lang.reflect.Method;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Create's value boxes (a creative motor's speed, a filter's count). In Java the server only
 * cancels the click; the client counts how long the key stays down, from a client tick that reads
 * the block it looks at in its own level, then opens Create's screen or sends a short click. This
 * runtime has no client level, so the click itself does it: an empty hand (or a box that only
 * scrolls) opens Create's own screen, any other is the short click. Releasing the right button on
 * the screen saves, as in Java.
 */
final class Create121 {
    private Create121() {}

    private static final String BEHAVIOUR = "com.simibubi.create.foundation.blockEntity.behaviour.";

    /** After a click the mods took on the block at `hit`: its value box, when it was on one. */
    static void valueBox(ServerPlayer player, Level level, InteractionHand hand, BlockHitResult hit) {
        // Where the client half hears the click, Create's own code does all this.
        if (Loader121.get().hearsClicks()) return;
        if (player.isSpectator() || player.isShiftKeyDown()) return;
        var entity = level.getBlockEntity(hit.getBlockPos());
        if (entity == null) return;
        try {
            Class<?> smart = type("com.simibubi.create.foundation.blockEntity.SmartBlockEntity");
            if (!smart.isInstance(entity)) return;
            Class<?> settings = type(BEHAVIOUR + "ValueSettingsBehaviour");
            Class<?> sided = type(BEHAVIOUR + "ValueBoxTransform$Sided");
            Class<?> perSide = type(BEHAVIOUR + "filtering.SidedFilteringBehaviour");
            Direction face = hit.getDirection();
            for (Object behaviour : (Iterable<?>) smart.getMethod("getAllBehaviours").invoke(entity)) {
                if (!settings.isInstance(behaviour)) continue;
                if (perSide.isInstance(behaviour)) {
                    behaviour = perSide.getMethod("get", Direction.class).invoke(behaviour, face);
                    if (behaviour == null) continue;
                }
                if (!claims(settings, sided, behaviour, player, hand, entity.getBlockState(), hit)) continue;
                // One that takes no value settings had its short click on the server already.
                if (!(boolean) call(settings, behaviour, "acceptsValueSettings")) return;
                boolean scrolls = type(BEHAVIOUR + "scrollValue.ScrollValueBehaviour").isInstance(behaviour);
                if (player.getItemInHand(hand).isEmpty() || scrolls) {
                    open(settings, behaviour, player, hit);
                } else {
                    settings.getMethod("onShortInteract", net.minecraft.world.entity.player.Player.class,
                                    InteractionHand.class, Direction.class, BlockHitResult.class)
                            .invoke(behaviour, player, hand, face, hit);
                }
                return;
            }
        } catch (ClassNotFoundException e) {
            // Not installed.
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            System.out.println("Create121: the value box at " + hit.getBlockPos().toShortString() + " failed: " + e);
            e.printStackTrace(System.out);
        }
    }

    /** Whether the click is on this behaviour's box, by the tests Create's own handler makes. */
    private static boolean claims(Class<?> settings, Class<?> sided, Object behaviour, ServerPlayer player,
            InteractionHand hand, BlockState state, BlockHitResult hit) throws ReflectiveOperationException {
        var held = net.minecraft.world.item.ItemStack.class;
        var someone = net.minecraft.world.entity.player.Player.class;
        if ((boolean) settings.getMethod("bypassesInput", held).invoke(behaviour, player.getMainHandItem())) return false;
        if (!(boolean) settings.getMethod("mayInteract", someone).invoke(behaviour, player)) return false;
        if (!(boolean) call(settings, behaviour, "isActive")) return false;
        if ((boolean) call(settings, behaviour, "onlyVisibleWithWrench")
                && !player.getItemInHand(hand).is(net.minecraft.tags.TagKey.create(
                        net.minecraft.core.registries.Registries.ITEM,
                        net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("c", "tools/wrench")))) {
            return false;
        }
        Object slot = call(settings, behaviour, "getSlotPositioning");
        if (sided.isInstance(slot)) {
            Method active = sided.getDeclaredMethod("isSideActive", BlockState.class, Direction.class);
            active.setAccessible(true);
            if (!(boolean) active.invoke(slot, state, hit.getDirection())) return false;
            sided.getMethod("fromSide", Direction.class).invoke(slot, hit.getDirection());
        }
        return (boolean) settings.getMethod("testHit", Vec3.class).invoke(behaviour, hit.getLocation());
    }

    private static void open(Class<?> settings, Object behaviour, ServerPlayer player, BlockHitResult hit)
            throws ReflectiveOperationException {
        Object board = settings.getMethod("createBoard", net.minecraft.world.entity.player.Player.class,
                BlockHitResult.class).invoke(behaviour, player, hit);
        Consumer<Object> hovered = value -> {};
        Class<?> screen = type(BEHAVIOUR + "ValueSettingsScreen");
        Object made = screen.getConstructor(BlockPos.class, type(BEHAVIOUR + "ValueSettingsBoard"),
                        type(BEHAVIOUR + "ValueSettingsBehaviour$ValueSettings"), Consumer.class, int.class)
                .newInstance(hit.getBlockPos(), board, call(settings, behaviour, "getValueSettings"), hovered,
                        call(settings, behaviour, "netId"));
        Screens121.clientFor(player);
        try {
            Screens121.setFree((net.minecraft.client.gui.screens.Screen) made);
            Screens121.openedHeld(player);
        } finally {
            Screens121.clientFor(null);
        }
    }

    private static Object call(Class<?> on, Object self, String name) throws ReflectiveOperationException {
        return on.getMethod(name).invoke(self);
    }

    private static Class<?> type(String name) throws ClassNotFoundException {
        return Class.forName(name, true, Create121.class.getClassLoader());
    }
}
