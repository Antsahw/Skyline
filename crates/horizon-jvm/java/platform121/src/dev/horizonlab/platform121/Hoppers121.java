package dev.horizonlab.platform121;

import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.WorldlyContainer;
import net.minecraft.world.item.ItemStack;

/**
 * Horizon's hoppers and droppers moving items into and out of a 1.21.1 mod's block (a
 * machine fed from above, emptied from below). Horizon keeps the block entity as the mod's
 * opaque NBT, so its hopper asks here; the loader's own way first ({@link Loader121#hopperInsert}:
 * Fabric's Transfer API, NeoForge's item handler capability), a plain {@link Container} as
 * vanilla's hopper takes it otherwise. One item a call, as a hopper moves. The block entity is
 * the mirror's live one, so what moved goes back to Horizon as every call's changes do.
 */
public final class Hoppers121 {
    private Hoppers121() {}

    /** No storage on that face. */
    public static final int NO_STORAGE = -2;
    /** A storage, and nothing moved. */
    public static final int NOTHING = -1;

    /** The block entity at {@code pos} as a container, when it is one. */
    public static Container container(ServerLevel level, BlockPos pos, int face) {
        return level.getBlockEntity(pos) instanceof Container c ? c : null;
    }

    /** Vanilla's hopper into a container ({@code HopperBlockEntity.addItem}), one item. */
    public static int insert(Container target, List<ItemStack> stacks) {
        return insert(target, -1, stacks);
    }

    public static int insert(Container target, int face, List<ItemStack> stacks) {
        if (target == null) return NO_STORAGE;
        Direction side = face < 0 ? null : Direction.from3DDataValue(face);
        for (int i = 0; i < stacks.size(); i++) {
            ItemStack stack = stacks.get(i);
            if (stack.isEmpty()) continue;
            ItemStack one = stack.copyWithCount(1);
            for (int slot : slots(target, side)) {
                if (!target.canPlaceItem(slot, one)) continue;
                if (target instanceof WorldlyContainer w && !w.canPlaceItemThroughFace(slot, one, side)) continue;
                ItemStack there = target.getItem(slot);
                if (there.isEmpty()) {
                    target.setItem(slot, one);
                } else if (ItemStack.isSameItemSameComponents(there, one)
                        && there.getCount() < Math.min(there.getMaxStackSize(), target.getMaxStackSize(there))) {
                    there.grow(1);
                } else {
                    continue;
                }
                target.setChanged();
                return i;
            }
        }
        return NOTHING;
    }

    /** Vanilla's hopper out of a container ({@code HopperBlockEntity.tryTakeInItemFromSlot}). */
    public static ItemStack extract(Container source, boolean anyRoom, List<ItemStack> partial) {
        return extract(source, -1, anyRoom, partial);
    }

    public static ItemStack extract(Container source, int face, boolean anyRoom, List<ItemStack> partial) {
        if (source == null) return null;
        Direction side = face < 0 ? null : Direction.from3DDataValue(face);
        for (int slot : slots(source, side)) {
            ItemStack there = source.getItem(slot);
            if (there.isEmpty()) continue;
            if (source instanceof WorldlyContainer w && !w.canTakeItemThroughFace(slot, there, side)) continue;
            if (!anyRoom && partial.stream().noneMatch(r -> ItemStack.isSameItemSameComponents(r, there))) continue;
            ItemStack one = source.removeItem(slot, 1);
            if (one.isEmpty()) continue;
            source.setChanged();
            return one;
        }
        return ItemStack.EMPTY;
    }

    private static int[] slots(Container c, Direction side) {
        if (c instanceof WorldlyContainer w && side != null) return w.getSlotsForFace(side);
        int[] all = new int[c.getContainerSize()];
        for (int i = 0; i < all.length; i++) all[i] = i;
        return all;
    }
}
