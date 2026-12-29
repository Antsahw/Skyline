package dev.horizonlab.platform121;

import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;

/**
 * The client's own copy of a menu. One menu serves both halves here, the server's, and most screens never know. One whose
 * code keeps something on the client's copy alone (ComputerCraft's terminal) can't be made from it: that screen gets a menu
 * made as a client makes it, from what the server sends as it opens, and shown the server's slots before each frame.
 * Clicks go to the server's.
 */
public final class ClientMenus121 {
    private ClientMenus121() {}

    private record Opening(MenuProvider provider, Consumer<?> data) {}

    private static final Map<UUID, Opening> OPENING = new ConcurrentHashMap<>();
    /** The server's menus that have one, with it. */
    private static final Map<AbstractContainerMenu, AbstractContainerMenu> MADE = new WeakHashMap<>();

    /** A menu is being opened for `player`: who gives it, and what writes the data its client is sent (null without). */
    public static void opening(ServerPlayer player, MenuProvider provider, Consumer<?> data) {
        if (provider != null) OPENING.put(player.getUUID(), new Opening(provider, data));
    }

    /** The client's copy of `menu`, made now; null when there can be none. */
    static AbstractContainerMenu make(ServerPlayer player, AbstractContainerMenu menu) {
        var opening = OPENING.get(player.getUUID());
        if (opening == null) return null;
        try {
            var made = Loader121.get().clientMenu(menu.getType(), menu.containerId, player, opening.provider, opening.data);
            if (made == null || made.slots.size() != menu.slots.size()) return null;
            synchronized (MADE) {
                MADE.put(menu, made);
            }
            sync(menu);
            return made;
        } catch (Exception | LinkageError e) {
            System.out.println("ClientMenus121: the client's own "
                    + net.minecraft.core.registries.BuiltInRegistries.MENU.getKey(menu.getType()) + " can't be made: "
                    + (e.getCause() == null ? e : e.getCause()));
            return null;
        }
    }

    /** What the client has open where the server has `menu`: its own copy, or that very one. */
    public static AbstractContainerMenu shown(AbstractContainerMenu menu) {
        synchronized (MADE) {
            var made = menu == null ? null : MADE.get(menu);
            return made != null ? made : menu;
        }
    }

    /** The server's menu behind the one a screen shows. */
    public static AbstractContainerMenu server(ServerPlayer player, AbstractContainerMenu shown) {
        return shown(player.containerMenu) == shown ? player.containerMenu : shown;
    }

    /** The client's copy of `menu`, if it has one, brought up to it: its slots, its numbers and the stack on the cursor. */
    static void sync(AbstractContainerMenu menu) {
        var mine = shown(menu);
        if (mine == menu) return;
        for (int i = 0; i < menu.slots.size() && i < mine.slots.size(); i++) {
            var slot = mine.slots.get(i);
            // (The player's own inventory is one object for both.)
            if (slot.container instanceof net.minecraft.world.entity.player.Inventory) continue;
            var want = menu.slots.get(i).getItem();
            if (!ItemStack.matches(slot.getItem(), want)) mine.setItem(i, menu.getStateId(), want.copy());
        }
        var theirs = ((dev.horizonlab.platform121.mixin.MenuDataAccess) menu).horizon$dataSlots();
        var ours = ((dev.horizonlab.platform121.mixin.MenuDataAccess) mine).horizon$dataSlots();
        for (int i = 0; i < theirs.size() && i < ours.size(); i++) {
            int value = theirs.get(i).get();
            if (ours.get(i).get() != value) mine.setData(i, value);
        }
        if (!ItemStack.matches(mine.getCarried(), menu.getCarried())) mine.setCarried(menu.getCarried().copy());
    }
}
