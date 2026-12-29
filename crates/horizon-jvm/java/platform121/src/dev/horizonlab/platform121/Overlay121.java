package dev.horizonlab.platform121;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.InventoryMenu;

/**
 * What the mods draw beside Horizon's own inventory (a recipe viewer's list and its search): a container screen of the
 * player's inventory that draws nothing itself, open while Horizon's is, for them to lay out beside as beside any other.
 * (The 26.3 bridge's HorizonOverlayScreen.)
 */
public final class Overlay121 extends AbstractContainerScreen<InventoryMenu> {
    private static final Map<UUID, Overlay121> OPEN = new ConcurrentHashMap<>();

    /** The call that is running is for it, not for a menu's screen (Mirror121.overlayFrame, overlayInput). */
    static boolean asked;

    private Overlay121(InventoryMenu menu, Inventory inventory) {
        super(menu, inventory, Component.translatable("container.crafting"));
    }

    /** Where Horizon's window is, and how large: the inventory's, moved by the recipe book, a chest's, the creative one. */
    private static int left, top, wide = 176, high = 166;
    private static boolean moved;

    static void panel(int x, int y, int width, int height) {
        moved |= x != left || y != top || width != wide || height != high;
        left = x;
        top = y;
        wide = width;
        high = height;
    }

    /** Whether it is elsewhere since this was last asked: the mods lay out beside it again. */
    static boolean moved() {
        boolean was = moved;
        moved = false;
        return was;
    }

    @Override
    protected void init() {
        imageWidth = wide;
        imageHeight = high;
        super.init();
        leftPos = left;
        topPos = top;
    }

    @Override
    protected void renderBg(GuiGraphics graphics, float partial, int x, int y) {}

    @Override
    protected void renderLabels(GuiGraphics graphics, int x, int y) {}

    @Override
    public void renderTransparentBackground(GuiGraphics graphics) {}

    @Override
    protected void renderBlurredBackground(float partial) {}

    @Override
    protected void renderSlot(GuiGraphics graphics, net.minecraft.world.inventory.Slot slot) {}

    /** Horizon has the mouse over its own slots, and says which one a key is for ({@link #over}). */
    @Override
    protected boolean isHovering(int x, int y, int width, int height, double mouseX, double mouseY) {
        return false;
    }

    /** The input that is given now was Horizon's own inventory's: the mods hear of it, and the screen does nothing. */
    static boolean only;
    /** A character typed came through to the screen: no mod took it before. */
    static boolean reached;

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        return !only && super.mouseClicked(x, y, button);
    }

    @Override
    public boolean mouseReleased(double x, double y, int button) {
        return !only && super.mouseReleased(x, y, button);
    }

    @Override
    public boolean mouseScrolled(double x, double y, double h, double v) {
        return !only && super.mouseScrolled(x, y, h, v);
    }

    @Override
    public boolean keyPressed(int key, int scancode, int mods) {
        return !only && super.keyPressed(key, scancode, mods);
    }

    @Override
    public boolean charTyped(char typed, int mods) {
        reached = true;
        return !only && super.charTyped(typed, mods);
    }

    /** The menu's slot the mouse is over on Horizon's inventory (a recipe viewer's R and U), or none. */
    void over(int slot) {
        hoveredSlot = slot >= 0 && slot < menu.slots.size() ? menu.slots.get(slot) : null;
    }

    static Overlay121 of(ServerPlayer player) {
        return OPEN.computeIfAbsent(player.getUUID(), id -> new Overlay121(player.inventoryMenu, player.getInventory()));
    }

    static Overlay121 close(ServerPlayer player) {
        typed = false;
        return OPEN.remove(player.getUUID());
    }

    /** The text box the keyboard went to last (EditBoxMixin): a mod's own is often none of its screen's widgets. */
    private static java.lang.ref.WeakReference<EditBox> box = new java.lang.ref.WeakReference<>(null);
    /** A mod took the last character typed before the screen saw it: it has a box of its own, until the next click. */
    static boolean typed;

    public static void focused(EditBox which, boolean on) {
        if (on) box = new java.lang.ref.WeakReference<>(which);
        else if (box.get() == which) box.clear();
    }

    /** Whether something the mods drew has the keyboard: every key is its own then. */
    static boolean typing() {
        var last = box.get();
        return typed || last != null && last.isFocused() && last.isVisible();
    }
}
