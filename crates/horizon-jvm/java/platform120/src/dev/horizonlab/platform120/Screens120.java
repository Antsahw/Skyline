package dev.horizonlab.platform120;

import net.minecraft.client.gui.GuiGraphics;

/**
 * A mod's screens, drawn into {@link Graphics120} rather than onto a GPU.
 *
 * <p>The drawing a screen does goes through {@code GuiGraphics}, whose calls the mixins take at
 * their head and record, before any of the object's own state is read. So the {@code
 * GuiGraphics} handed to a screen needs no buffers, no pose stack and no client: it is
 * allocated and never filled in, as the mirror's server is.
 */
public final class Screens120 {
    private Screens120() {}

    /** The title of the menu each player last opened: the menu does not keep it. */
    private static final java.util.Map<java.util.UUID, net.minecraft.network.chat.Component> TITLES =
            new java.util.HashMap<>();

    /** A menu opened for `player` with this title (ServerPlayerMenuMixin). */
    /** Before a click: a title from an earlier menu is not this one's. */
    public static void forgetTitle(net.minecraft.server.level.ServerPlayer player) {
        TITLES.remove(player.getUUID());
    }

    public static void opened(net.minecraft.server.level.ServerPlayer player,
            net.minecraft.network.chat.Component title) {
        TITLES.put(player.getUUID(), title);
        titled(player, title);
    }

    /**
     * The title of the menu `player` has open is known only now: a screen made before it, for a packet
     * sent as the menu opened ({@link #shown}), is made again with it.
     */
    private static void titled(net.minecraft.server.level.ServerPlayer player, net.minecraft.network.chat.Component title) {
        var id = player.getUUID();
        var made = SCREENS.get(id);
        if (made != null && MADE_FOR.get(id) == player.containerMenu && !made.getTitle().equals(title)) MADE_FOR.remove(id);
    }

    /**
     * The menu `player` has open that `before` was not, as its type and its title's JSON, or
     * null when the call left them where they were. A menu is open when the player's container
     * menu is not their own inventory's.
     */
    public static String[] openedSince(net.minecraft.server.level.ServerPlayer player,
            net.minecraft.world.inventory.AbstractContainerMenu before) {
        return openedSince(player, before, null);
    }

    /**
     * {@link #openedSince(ServerPlayer, AbstractContainerMenu)}, with where the title comes
     * from when the menu was opened without {@code ServerPlayer.openMenu}: `clicked`, the block
     * entity clicked, when it names its menu ({@code MenuProvider.getDisplayName}). Porting
     * Lib's ports (Farmer's Delight Refabricated) open theirs with their own extended
     * openMenu, which never passes vanilla's.
     */
    public static String[] openedSince(net.minecraft.server.level.ServerPlayer player,
            net.minecraft.world.inventory.AbstractContainerMenu before, Object clicked) {
        var menu = player.containerMenu;
        if (menu != null && menu != before && menu != player.inventoryMenu
                && !TITLES.containsKey(player.getUUID()) && clicked instanceof net.minecraft.world.MenuProvider provider) {
            try {
                TITLES.put(player.getUUID(), provider.getDisplayName());
                titled(player, provider.getDisplayName());
            } catch (RuntimeException e) {
                // No title, then: the screen draws without one.
            }
        }
        if (menu == null || menu == before || menu == player.inventoryMenu) {
            return null;
        }
        String type;
        try {
            var key = net.minecraft.core.registries.BuiltInRegistries.MENU.getKey(menu.getType());
            type = key == null ? "" : key.toString();
        } catch (UnsupportedOperationException e) {
            // A menu with no type (the player's own inventory has none): not one a screen opens.
            return null;
        }
        var title = TITLES.get(player.getUUID());
        String json = title == null ? "" : net.minecraft.network.chat.Component.Serializer.toJson(title);
        return new String[] {type, json};
    }

    /**
     * A {@code GuiGraphics} that records instead of drawing. Allocated, never constructed: its
     * calls are taken before they read its state. The one exception is the pose stack, which a
     * screen translates to draw its slots and labels relative to its own corner, so it gets a
     * real one and the recorder reads where each call really landed.
     */
    public static GuiGraphics recorder() {
        GuiGraphics graphics = Allocate.make(GuiGraphics.class);
        var access = (dev.horizonlab.platform120.mixin.GuiGraphicsAccess) graphics;
        access.horizon$setPose(new com.mojang.blaze3d.vertex.PoseStack());
        access.horizon$setMinecraft(net.minecraft.client.Minecraft.getInstance());
        // For what draws through it rather than the graphics (a block on a menu): RenderTypeMixin records it.
        access.horizon$setBufferSource(buffers());
        return graphics;
    }

    private static final java.util.concurrent.ConcurrentLinkedQueue<Runnable> NEXT = new java.util.concurrent.ConcurrentLinkedQueue<>();

    /** Work the client's tasks left for its next turn. */
    public static void nextTurn(Runnable task) {
        if (NEXT.size() < 4096) NEXT.add(task);
    }

    /** The client's next turn: what was left for it, not what that leaves. */
    static void turn() {
        for (int left = NEXT.size(); left > 0; left--) {
            var task = NEXT.poll();
            if (task != null) net.minecraft.client.Minecraft.getInstance().execute(task);
        }
    }

    /** One for them all: its memory isn't the garbage collector's. */
    private static net.minecraft.client.renderer.MultiBufferSource.BufferSource buffers;

    static net.minecraft.client.renderer.MultiBufferSource.BufferSource buffers() {
        if (buffers == null) {
            buffers = net.minecraft.client.renderer.MultiBufferSource.immediate(new com.mojang.blaze3d.vertex.BufferBuilder(1536));
            Graphics120.batched = buffers;
        }
        return buffers;
    }

    /** Each player's open screen, and the menu it was made for. */
    private static final java.util.Map<java.util.UUID, net.minecraft.client.gui.screens.Screen> SCREENS =
            new java.util.HashMap<>();
    private static final java.util.Map<java.util.UUID, net.minecraft.world.inventory.AbstractContainerMenu> MADE_FOR =
            new java.util.HashMap<>();

    /**
     * The font screens measure their text with. A real one needs the client's resources loaded
     * (the glyph sheets, the font manager), which this runtime does not do: Horizon draws the
     * text, with its own font, at the place the screen chose. What the screen needs from a font
     * is only how wide text is, to centre a title or right-align a count, so this is a font that
     * measures and nothing else: 1.20.1's default glyph widths for ASCII, the commonest width
     * for the rest.
     */
    private static boolean language;

    /**
     * The client's language (en_us) from vanilla's and the mods' resources, as a client loads
     * it (ClientLanguage.loadFrom): a screen's labels are the mods' translations rather than
     * their keys. The server's own has vanilla's alone.
     */
    static synchronized void language() {
        if (language) return;
        language = true;
        try {
            net.minecraft.locale.Language.inject(net.minecraft.client.resources.language.ClientLanguage.loadFrom(
                    Loader120.get().clientResources(), java.util.List.of("en_us"), false));
        } catch (RuntimeException | LinkageError e) {
            Mirror120.log("the client's language didn't load: " + e);
        }
    }

    static synchronized net.minecraft.client.gui.Font font() {
        language();
        var minecraft = net.minecraft.client.Minecraft.getInstance();
        if (minecraft.font != null) {
            return minecraft.font;
        }
        net.minecraft.client.gui.Font font = Allocate.make(net.minecraft.client.gui.Font.class);
        var access = (dev.horizonlab.platform120.mixin.FontAccess) font;
        access.horizon$setLineHeight(9);
        access.horizon$setSplitter(new net.minecraft.client.StringSplitter(
                (codePoint, style) -> advance(codePoint) + (style.isBold() ? 1 : 0)));
        var glyphs = MeasureFontSet120.make();
        access.horizon$setFonts(id -> glyphs);
        ((dev.horizonlab.platform120.mixin.MinecraftAccess) minecraft).horizon$setFont(font);
        return font;
    }

    /** How far the default font moves on after a character: its glyph's width and a pixel. */
    static float advance(int codePoint) {
        switch (codePoint) {
            case '!': case ',': case '.': case ':': case ';': case 'i': case '|': case '\'':
                return codePoint == '\'' ? 3 : 2;
            case 'l': case '`':
                return 3;
            case ' ': case 'I': case '[': case ']': case 't':
                return 4;
            case '"': case '(': case ')': case '*': case '<': case '>': case 'f': case 'k':
            case '{': case '}':
                return 5;
            case '@': case '~':
                return 7;
            default:
                return 6;
        }
    }

    /**
     * Builds the screen its mod registered for `player`'s open menu, on the server's menu
     * itself (the screen reads what the menu holds as it is, which in this runtime is the
     * same object a server holds), and lays it out at `width` by `height`. False when the
     * player has no menu open or its mod registered no screen for it.
     */
    public static boolean open(net.minecraft.server.level.ServerPlayer player, int width, int height) {
        var menu = player.containerMenu;
        boolean none = menu == null || menu == player.inventoryMenu;
        var client = CLIENT.get(player.getUUID());
        // One of the mods' own over the menu that is still the one it opened over (JEI's recipes) is what shows; a menu
        // opened since then takes its place.
        if (client != null && !none && CLIENT_OVER.get(player.getUUID()) != menu) {
            CLIENT.remove(player.getUUID());
            gone(client);
            client = null;
        }
        if (none || client != null) {
            if (none) MADE_FOR.remove(player.getUUID());
            if (client == null) {
                SCREENS.remove(player.getUUID());
                return false;
            }
            // The client half's own screen: laid out once, resized when the size changes.
            font();
            options();
            clientPlayer(player);
            var minecraft = net.minecraft.client.Minecraft.getInstance();
            if (CLIENT_LAID_OUT.add(player.getUUID())) {
                laid(client, minecraft, width, height, true);
            } else if (client.width != width || client.height != height) {
                laid(client, minecraft, width, height, false);
            }
            SCREENS.put(player.getUUID(), client);
            return true;
        }
        if (MADE_FOR.get(player.getUUID()) == menu) {
            var screen = SCREENS.get(player.getUUID());
            if (screen != null && (screen.width != width || screen.height != height)) {
                laid(screen, net.minecraft.client.Minecraft.getInstance(), width, height, false);
            }
            return screen != null;
        }
        Object constructor = dev.horizonlab.platform120.mixin.MenuScreensAccess.horizon$screens().get(menu.getType());
        if (constructor == null) {
            return false;
        }
        var title = TITLES.getOrDefault(player.getUUID(), net.minecraft.network.chat.Component.empty());
        try {
            net.minecraft.client.gui.screens.Screen screen;
            try {
                screen = made(constructor, menu, player, title);
            } catch (ReflectiveOperationException | RuntimeException e) {
                // Its code won't have the server's menu: the client's own, then.
                var mine = ClientMenus120.make(player, menu);
                if (mine == null) throw e;
                screen = made(constructor, mine, player, title);
            }
            font();
            options();
            clientPlayer(player);
            try {
                laid(screen, net.minecraft.client.Minecraft.getInstance(), width, height, true);
            } catch (RuntimeException | LinkageError e) {
                System.out.println("Screens120: laying out " + screen.getClass().getName() + " failed:");
                e.printStackTrace(System.out);
                throw e;
            }
            SCREENS.put(player.getUUID(), screen);
            MADE_FOR.put(player.getUUID(), menu);
            return true;
        } catch (ReflectiveOperationException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            throw new IllegalStateException("the screen of "
                    + net.minecraft.core.registries.BuiltInRegistries.MENU.getKey(menu.getType())
                    + " could not be made: " + cause, cause);
        }
    }

    private static net.minecraft.client.gui.screens.Screen made(Object constructor, net.minecraft.world.inventory.AbstractContainerMenu menu,
            net.minecraft.server.level.ServerPlayer player, net.minecraft.network.chat.Component title) throws ReflectiveOperationException {
        var made = (net.minecraft.client.gui.screens.Screen) constructorOf(constructor).invoke(constructor, menu, player.getInventory(), title);
        return Loader120.get().screenOpening(SCREENS.get(player.getUUID()), made);
    }

    /**
     * The method that makes a screen from a menu, on a mod's registered constructor. Found by
     * what it takes -- the menu, the inventory and the title -- because its
     * interface is package-private and every name in this runtime is intermediary.
     */
    private static java.lang.reflect.Method constructorOf(Object constructor) {
        for (Class<?> type = constructor.getClass(); type != null; type = type.getSuperclass()) {
            for (Class<?> each : type.getInterfaces()) {
                for (var method : each.getMethods()) {
                    // (By what it takes alone: a mod's factory may have others of three, and this one made already: Reborn Core's.)
                    if (java.util.Arrays.equals(method.getParameterTypes(), new Class<?>[] {
                            net.minecraft.world.inventory.AbstractContainerMenu.class, net.minecraft.world.entity.player.Inventory.class,
                            net.minecraft.network.chat.Component.class})) {
                        method.setAccessible(true);
                        return method;
                    }
                }
            }
        }
        throw new IllegalStateException("no screen constructor on " + constructor.getClass());
    }

    /**
     * One frame of `player`'s open screen, drawn at `width` by `height` with the mouse at
     * (`mouseX`, `mouseY`), as the operations Horizon's screen drawing reads. Null when no
     * screen is open for them.
     */
    public static String frame(net.minecraft.server.level.ServerPlayer player, int width, int height,
            int mouseX, int mouseY) {
        if (Overlay120.asked) return overlay(player, width, height, mouseX, mouseY);
        // A server closes a menu its player can no longer use (ServerPlayer.tick): walked
        // away from it, or the block broken under it.
        var menu = player.containerMenu;
        if (menu != null && menu != player.inventoryMenu && !menu.stillValid(player)) {
            close(player);
            return null;
        }
        if (!open(player, width, height)) {
            return null;
        }
        var screen = SCREENS.get(player.getUUID());
        if (menu != null) ClientMenus120.sync(menu);
        clientPlayer(player);
        pointer(width, height, mouseX, mouseY);
        Graphics120 recording = Graphics120.begin();
        try {
            tickScreen(screen);
            over(screen, () -> Loader120.get().drawScreen(screen, recorder(), mouseX, mouseY, 0f));
            if (screen.isPauseScreen()) recording.pausing();
            return recording.finish().toString();
        } catch (RuntimeException | LinkageError e) {
            // The whole stack, in the runtime's log: the error that reaches Horizon carries only
            // the message, and which of the screen's own methods threw is what says what the
            // headless client is missing.
            System.out.println("Screens120: a frame of " + screen.getClass().getName() + " failed:");
            e.printStackTrace(System.out);
            throw e;
        } finally {
            // A screen that threw leaves nothing recording: the next frame starts clean.
            if (Graphics120.current() == recording) {
                recording.finish();
            }
        }
    }

    /** When each open screen last ticked (a time of System.nanoTime's), and those whose tick failed. */
    private static final java.util.Map<net.minecraft.client.gui.screens.Screen, Long> SCREEN_TICKS = new java.util.WeakHashMap<>();

    /**
     * An open screen's own ticks since its last frame, as the client ticks it 20 times a second (a
     * panel that opens, a cursor that blinks, a list that fills). Not counted by frames: more are
     * drawn than ticks pass while the mouse moves.
     */
    private static void tickScreen(net.minecraft.client.gui.screens.Screen screen) {
        long now = System.nanoTime(), tick = 50_000_000L;
        Long last = SCREEN_TICKS.putIfAbsent(screen, now);
        if (last == null || last == Long.MAX_VALUE) return;
        long due = (now - last) / tick;
        if (due <= 0) return;
        SCREEN_TICKS.put(screen, due > 10 ? now : last + due * tick);
        try {
            for (long i = 0; i < Math.min(due, 10); i++) {
                Loader120.get().screenTick(screen, () -> {
                    if (screen instanceof dev.horizonlab.platform120.mixin.ContainerScreenAccess container) container.horizon$containerTick();
                    else screen.tick();
                });
            }
        } catch (RuntimeException | LinkageError e) {
            SCREEN_TICKS.put(screen, Long.MAX_VALUE);
            System.out.println("Screens120: " + screen.getClass().getName() + " failed in its tick, and ticks no more: " + e);
        }
    }

    /** Players whose screen opened under a button still held, which they haven't pressed or let go of since. */
    private static final java.util.Set<java.util.UUID> HELD_OPEN = new java.util.HashSet<>();

    /** The screen just opened for `player` came of a click whose button is still down. */
    static void openedHeld(net.minecraft.server.level.ServerPlayer player) {
        HELD_OPEN.add(player.getUUID());
    }

    /**
     * Whether this is only that click's end: the button let go with the mouse where the screen
     * put it, its middle. Java moves the mouse onto the value set now, so there it changes
     * nothing; here it would pick whatever is in the middle.
     */
    private static boolean endsOpeningClick(net.minecraft.server.level.ServerPlayer player, net.minecraft.client.gui.screens.Screen screen,
            String kind, double x, double y) {
        if (!kind.equals("press") && !kind.equals("release")) return false;
        return HELD_OPEN.remove(player.getUUID()) && kind.equals("release")
                && Math.abs(x - screen.width / 2.0) <= 2 && Math.abs(y - screen.height / 2.0) <= 2;
    }

    /** The player whose input a screen is taking now: a slot click lands on their menu. */
    private static net.minecraft.server.level.ServerPlayer acting;
    /** The modifier keys held with that input, as GLFW's bits: 1 shift, 2 control, 4 alt. */
    private static int heldMods;
    /** The screen asked to close (its onClose) while taking the input. */
    private static boolean closeAsked;
    /** The input kinds that failed once, said once each. */
    private static final java.util.Set<String> INPUT_FAILED = new java.util.HashSet<>();

    /** The player a screen's input is for, while it is taken; null otherwise. */
    public static net.minecraft.server.level.ServerPlayer acting() {
        return acting;
    }

    /** The modifiers held while something outside a screen's input asks (GLFW's bits). */
    static void held(int mods) {
        heldMods = mods;
    }

    /**
     * Whether a key is held, for the screen asking (InputConstants.isKeyDown): only the
     * modifiers the input came with. A shift-click moves a stack across, which is the screen
     * asking whether shift is down, not the event saying it.
     */
    public static boolean keyDown(int key) {
        if (Keys120.down(key)) return true;
        return switch (key) {
            case 340, 344 -> (heldMods & 1) != 0;
            case 341, 345 -> (heldMods & 2) != 0;
            case 342, 346 -> (heldMods & 4) != 0;
            default -> false;
        };
    }

    /** The screen closes itself (Escape, the inventory key): AbstractContainerScreenMixin. */
    public static void closeAsked() {
        closeAsked = true;
    }

    /**
     * The headless client's options. A container screen reads its key bindings from them --
     * the pick-block button, the inventory key, the hotbar keys -- and whether the touchscreen
     * mode is on. Real ones, built as the client builds them, from a file that isn't there:
     * every option at vanilla's default, which is what a player who never opened the settings
     * has, and nothing written anywhere.
     */
    private static synchronized void options() {
        var minecraft = net.minecraft.client.Minecraft.getInstance();
        if (minecraft.options != null) {
            return;
        }
        try {
            java.io.File none = java.nio.file.Files.createTempDirectory("horizon-options120").toFile();
            none.deleteOnExit();
            ((dev.horizonlab.platform120.mixin.MinecraftAccess) minecraft)
                    .horizon$setOptions(new net.minecraft.client.Options(minecraft, none));
        } catch (java.io.IOException e) {
            throw new IllegalStateException("no folder for the client's options: " + e, e);
        }
    }

    /** The server player the headless client's player stands in for now. */
    private static volatile net.minecraft.server.level.ServerPlayer standingIn;

    private static final java.util.Set<String> CLIENT_OPENED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * The client half opened a screen itself (MinecraftMixin). A container screen is the one
     * {@link #open} makes from the server's menu; any other kind is said once per class: not
     * shown on Horizon yet.
     */
    public static void clientOpened(net.minecraft.client.gui.screens.Screen screen) {
        var player = standingIn;
        // (Back to what lies beside Horizon's inventory: the inventory comes back, and it with that.)
        if (screen == null || screen instanceof Overlay120) {
            // setScreen(null): the client closes its screen (a screen's own onClose).
            var closed = player == null ? null : CLIENT.remove(player.getUUID());
            if (closed != null) {
                SCREENS.remove(player.getUUID());
                closeAsked = true;
                gone(closed);
            } else if (acting != null) {
                // A menu's screen closing itself as it takes an input (Waystones' Done).
                closeAsked = true;
            }
            return;
        }
        if (screen instanceof net.minecraft.client.gui.screens.inventory.AbstractContainerScreen<?> container) {
            if (player != null && player.containerMenu != null && player.containerMenu != player.inventoryMenu) back(player, container);
            return;
        }
        if (player == null) {
            if (CLIENT_OPENED.add(screen.getClass().getName())) {
                System.out.println("Screens120: a mod's client opened " + screen.getClass().getName()
                        + " for nobody in particular; not shown");
            }
            return;
        }
        // A screen of the mod's own (a guide book, a config page, a sign editor): this player's
        // screen from now on, laid out on the next frame at their size.
        var before = CLIENT.put(player.getUUID(), screen);
        if (before != screen) gone(before);
        CLIENT_LAID_OUT.remove(player.getUUID());
        if (player.containerMenu != null) CLIENT_OVER.put(player.getUUID(), player.containerMenu);
        CLIENT_NEW.add(player.getUUID());
    }

    /** The open menu's screen comes back from under a mod's own (JEI's recipes, closed): shown again, laid out as a client lays one out. */
    private static void back(net.minecraft.server.level.ServerPlayer player, net.minecraft.client.gui.screens.inventory.AbstractContainerScreen<?> screen) {
        var id = player.getUUID();
        var over = CLIENT.remove(id);
        if (over == null) return;
        gone(over);
        if (ClientMenus120.shown(player.containerMenu) != screen.getMenu()) {
            // Another menu's: the one that is open has its screen made.
            SCREENS.remove(id);
            MADE_FOR.remove(id);
            return;
        }
        SCREENS.put(id, screen);
        MADE_FOR.put(id, player.containerMenu);
        if (screen.width > 0 && screen.height > 0) laid(screen, net.minecraft.client.Minecraft.getInstance(), screen.width, screen.height, true);
    }

    private static boolean making;

    /**
     * The screen `player`'s client shows now, which is `Minecraft.screen` to a packet's receiver (a
     * menu's numbers a mod sends itself are for the screen that is open): the menu's, made if no
     * frame of it was drawn yet, or one the client half opened. Null while playing.
     */
    static net.minecraft.client.gui.screens.Screen shown(net.minecraft.server.level.ServerPlayer player) {
        if (player == null) return null;
        var id = player.getUUID();
        var free = CLIENT.get(id);
        if (free != null) return free;
        var menu = player.containerMenu;
        if (menu == null || menu == player.inventoryMenu) return null;
        if (MADE_FOR.get(id) != menu) {
            if (making) return null;
            making = true;
            try {
                if (!open(player, 427, 240)) return null;
            } catch (RuntimeException | LinkageError e) {
                return null;
            } finally {
                making = false;
            }
        }
        return SCREENS.get(id);
    }

    private static final java.util.UUID NOBODY = new java.util.UUID(0, 0);

    /** What the server half sent a player while it was opening their menu: a client has the menu's screen before any of it. */
    private static java.util.List<Runnable> opening;

    /** A menu is being opened (ServerPlayer.openMenu's start), until {@link #openingOver}. */
    public static void opening() {
        if (opening == null) opening = new java.util.ArrayList<>();
    }

    public static void openingOver() {
        var held = opening;
        opening = null;
        if (held != null) held.forEach(Runnable::run);
    }

    /** A packet of the server half's to `player`'s client half, which shows the screen it shows. */
    public static void toClient(net.minecraft.server.level.ServerPlayer player, net.minecraft.network.protocol.Packet<?> packet) {
        // The one who acts where no player does has no game to tell.
        if (player != null && player.getUUID().equals(NOBODY) && player.server.getPlayerList().getPlayers().size() > 1) return;
        if (player == null) {
            Dropped120.note(Dropped120.Kind.LOST, "packet to the client " + packet.getClass().getSimpleName(), "for no player");
            return;
        }
        if (opening != null) {
            opening.add(() -> toClient(player, packet));
            return;
        }
        var minecraft = net.minecraft.client.Minecraft.getInstance();
        if (minecraft == null) {
            Loader120.get().toClient(player, packet);
            return;
        }
        var before = minecraft.screen;
        minecraft.screen = shown(player);
        try {
            Loader120.get().toClient(player, packet);
        } finally {
            minecraft.screen = before;
        }
    }

    /**
     * A mod's own screen goes, closed or for another: told so as Minecraft.setScreen tells one,
     * which is where many save what was set in them (a station's name, a schedule).
     */
    private static void gone(net.minecraft.client.gui.screens.Screen screen) {
        if (screen == null) return;
        try {
            Loader120.get().screenClosing(screen);
            screen.removed();
        } catch (RuntimeException | LinkageError e) {
            System.out.println("Screens120: " + screen.getClass().getName() + " failed as it closed: " + e);
        }
    }

    /** The client half's own screens, by player: not a container's, so no menu behind them. */
    private static final java.util.Map<java.util.UUID, net.minecraft.client.gui.screens.Screen> CLIENT =
            new java.util.concurrent.ConcurrentHashMap<>();
    /** What each was opened over: the player's menu then. */
    private static final java.util.Map<java.util.UUID, net.minecraft.world.inventory.AbstractContainerMenu> CLIENT_OVER =
            new java.util.concurrent.ConcurrentHashMap<>();
    /** Client screens laid out (init) already. */
    private static final java.util.Set<java.util.UUID> CLIENT_LAID_OUT = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** Players a client screen opened for since it was last asked ({@link #clientOpenedSince}). */
    private static final java.util.Set<java.util.UUID> CLIENT_NEW = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * The class of the client screen opened for `player` since the last asking, or null: for a
     * click or a use to tell Horizon a screen opened, as it tells it a menu did.
     */
    /** The players a client screen opened for since the last asking, outside a click's own answer (a key's). */
    static String takeOpened() {
        var opened = new java.util.ArrayList<String>();
        for (var id : java.util.List.copyOf(CLIENT_NEW)) if (CLIENT_NEW.remove(id)) opened.add(id.toString());
        return String.join(",", opened);
    }

    public static String clientOpenedSince(net.minecraft.server.level.ServerPlayer player) {
        if (!CLIENT_NEW.remove(player.getUUID())) return null;
        var screen = CLIENT.get(player.getUUID());
        return screen == null ? null : screen.getClass().getName();
    }

    /** Who the client half is, for what it sends (Packets120.fromClient). */
    /** {@link #standingIn}, for what the client says. */
    public static net.minecraft.server.level.ServerPlayer speaking() {
        return standingIn;
    }

    static net.minecraft.server.level.ServerPlayer standingIn() {
        return standingIn;
    }

    /** The headless client's player (see {@link #clientPlayer}). */
    private static net.minecraft.client.player.LocalPlayer local;

    /**
     * The headless client's own player, standing in for `player` while their screen is laid
     * out, drawn or used: a screen with vanilla's recipe book (every furnace-like machine, and
     * Farmer's Delight Refabricated's cooking pot) reads the client's player for its recipe
     * book, its inventory and its open menu. Allocated once, never constructed, with an empty
     * recipe book of its own (the book's contents are the player's unlocked recipes, which
     * Horizon doesn't send yet: the book shows none), and the server player's inventory and
     * menus, so it sees what the menu moves.
     */
    private static net.minecraft.network.Connection clientConnection;

    /**
     * The headless client's connection: no channel behind it (a netty one with nothing at the
     * other end, for what asks its attributes), its listener the client's; what is sent through
     * it goes to the server half (ConnectionMixin).
     */
    public static synchronized net.minecraft.network.Connection clientConnection() {
        if (clientConnection == null) {
            var connection = Allocate.make(net.minecraft.network.Connection.class);
            ((dev.horizonlab.platform120.mixin.ConnectionAccess) connection)
                    .horizon$setChannel(new io.netty.channel.embedded.EmbeddedChannel());
            clientConnection = connection;
        }
        var listener = net.minecraft.client.Minecraft.getInstance().getConnection();
        if (listener != null) ((dev.horizonlab.platform120.mixin.ConnectionAccess) clientConnection).horizon$setListener(listener);
        return clientConnection;
    }

    /** The client's connection, or null before one is made. */
    public static net.minecraft.network.Connection clientConnectionIfMade() {
        return clientConnection;
    }

    /** Those the client's tab list has (ClientPacketListener.getOnlinePlayers). */
    private static final java.util.Map<java.util.UUID, net.minecraft.client.multiplayer.PlayerInfo> PLAYERS_LISTED =
            new java.util.concurrent.ConcurrentHashMap<>();

    public static synchronized void clientPlayer(net.minecraft.server.level.ServerPlayer player) {
        var minecraft = net.minecraft.client.Minecraft.getInstance();
        if (local == null) {
            local = Allocate.make(net.minecraft.client.player.LocalPlayer.class);
            ((dev.horizonlab.platform120.mixin.LocalPlayerAccess) local)
                    .horizon$setRecipeBook(new net.minecraft.client.ClientRecipeBook());
            // The client it is in (LocalPlayer.minecraft): what it says goes to its chat (Mekanism's greeting on a holiday).
            ((dev.horizonlab.platform120.mixin.LocalPlayerAccess) local).horizon$setMinecraft(minecraft);
            // Its connection (Minecraft.getConnection): what the client half sends through,
            // handed to the server half (ClientPacketListenerMixin, Packets120).
            var connection = Allocate.make(net.minecraft.client.multiplayer.ClientPacketListener.class);
            Allocate.put(connection, net.minecraft.client.multiplayer.ClientPacketListener.class,
                    net.minecraft.client.multiplayer.ClientAdvancements.class, advancements(minecraft));
            // The game's parts that are on: with none, no creative tab has an item (JEI's list).
            Allocate.put(connection, net.minecraft.client.multiplayer.ClientPacketListener.class,
                    net.minecraft.world.flag.FeatureFlagSet.class, player.level().enabledFeatures());
            // What a joined client's connection always has: JEI asks its id, others its recipes.
            var type = net.minecraft.client.multiplayer.ClientPacketListener.class;
            Allocate.put(connection, type, java.util.UUID.class, java.util.UUID.randomUUID());
            Allocate.put(connection, type, net.minecraft.util.RandomSource.class, net.minecraft.util.RandomSource.create());
            if (player.getServer() != null) {
                Allocate.put(connection, type, net.minecraft.world.item.crafting.RecipeManager.class, player.getServer().getRecipeManager());
            }
            Allocate.put(connection, type, java.util.Map.class, PLAYERS_LISTED);
            try {
                Allocate.put(connection, type, net.minecraft.core.LayeredRegistryAccess.class,
                        net.minecraft.client.multiplayer.ClientRegistryLayer.createRegistryAccess().replaceFrom(
                                net.minecraft.client.multiplayer.ClientRegistryLayer.REMOTE, new Remote120(player.level().registryAccess())));
            } catch (RuntimeException | LinkageError e) {
                Mirror120.log("the client's connection has no registries: " + e);
            }
            ((dev.horizonlab.platform120.mixin.LocalPlayerAccess) local).horizon$setConnection(connection);
        }
        for (var each : Mirror120.present(player.level())) {
            PLAYERS_LISTED.computeIfAbsent(each.getUUID(), id -> new net.minecraft.client.multiplayer.PlayerInfo(each.getGameProfile(), false));
        }
        standingIn = player;
        if (!player.getUUID().equals(local.getUUID())) local.setUUID(player.getUUID());
        if (local.getGameProfile() != player.getGameProfile()) {
            ((dev.horizonlab.platform120.mixin.PlayerAccess) local).horizon$setGameProfile(player.getGameProfile());
        }
        mixinFieldsFrom(player, local);
        ((dev.horizonlab.platform120.mixin.PlayerAccess) local).horizon$setInventory(player.getInventory());
        ((dev.horizonlab.platform120.mixin.PlayerAccess) local).horizon$setInventoryMenu(player.inventoryMenu);
        local.containerMenu = ClientMenus120.shown(player.containerMenu);
        // Who the client says it is signed in as (Minecraft.getUser): the player; no token is with it.
        var had = minecraft.getUser();
        var profile = player.getGameProfile();
        if (profile.getId() != null && (had == null || !profile.getName().equals(had.getName()))) {
            Allocate.put(minecraft, net.minecraft.client.Minecraft.class, net.minecraft.client.User.class,
                    new net.minecraft.client.User(profile.getName(), profile.getId().toString().replace("-", ""), "",
                            java.util.Optional.empty(), java.util.Optional.empty(), net.minecraft.client.User.Type.LEGACY));
        }
        minecraft.player = local;
        // The client's world is the player's dimension (Hud120.clientLevel), with the client
        // player in it: what client code reaches through Minecraft.level or player.level()
        // (Trinkets' and Cardinal Components' sync packets at join).
        var level = Hud120.clientLevel(player.serverLevel());
        minecraft.level = level;
        // Where else a client keeps its connection (REI asks its level).
        if (minecraft.level != null) {
            Allocate.put(minecraft.level, net.minecraft.client.multiplayer.ClientLevel.class,
                    net.minecraft.client.multiplayer.ClientPacketListener.class, local.connection);
        }
        ((dev.horizonlab.platform120.mixin.EntityAccess) (Object) local).horizon$setLevel(level);
        ((dev.horizonlab.platform120.mixin.AbstractClientPlayerAccess) local).horizon$setClientLevel(level);
        var players = level.players();
        if (players.size() != 1 || players.get(0) != local) {
            players.clear();
            players.add(local);
        }
    }

    /**
     * What mods' mixins add to entities and players (Cardinal Components' container, which
     * Trinkets reads in a tooltip), which the client player, made without a constructor, has
     * none of: the server player's, shared, where the client player's is empty. Only fields
     * a mixin added or a constructor sets for good, of the classes both are.
     */
    private static void mixinFieldsFrom(net.minecraft.server.level.ServerPlayer from, net.minecraft.client.player.LocalPlayer to) {
        for (Class<?> c = net.minecraft.world.entity.player.Player.class; c != null && c != Object.class; c = c.getSuperclass()) {
            for (var field : c.getDeclaredFields()) {
                // Added by a mixin: a '$' in its name, or any name but an intermediary one on a
                // Minecraft class (Allocate.mixinCollections' rule: Cardinal Components' plain
                // `components`).
                boolean added = field.getName().indexOf('$') >= 0
                        || (c.getName().startsWith("net.minecraft.") && !field.getName().startsWith("field_"));
                // What every entity's constructor makes once (its random, its synched data, its
                // attributes): a crossbow's use reads the random. Not the cooldowns: one the
                // client half starts would refuse the server half's use of the same click.
                boolean made = java.lang.reflect.Modifier.isFinal(field.getModifiers())
                        && field.getType() != net.minecraft.world.item.ItemCooldowns.class;
                if (java.lang.reflect.Modifier.isStatic(field.getModifiers()) || field.getType().isPrimitive() || !(added || made)) {
                    continue;
                }
                try {
                    field.setAccessible(true);
                    if (field.get(to) == null) {
                        Object value = field.get(from);
                        if (value != null) Allocate.put(to, field, value);
                    }
                } catch (ReflectiveOperationException | RuntimeException e) {
                    // A field it keeps to itself.
                }
            }
        }
    }

    /**
     * The window a screen asks for, to ask GLFW which keys are held: allocated, never opened.
     * Its handle is 0, and the one question asked with it is answered by {@link #keyDown}.
     */
    private static com.mojang.blaze3d.platform.Window window;
    private static net.minecraft.client.MouseHandler mouse;

    /** The window's height in pixels, as {@link #pointer} last set it. */
    static int windowHeight() {
        return window == null ? 0 : window.getHeight();
    }

    /**
     * The window as big as the frame (GUI scale 1) and the client's mouse where the frame's
     * is: screens that ask the client for the mouse rather than take what render is given
     * (Cloth Config's, through the window's scale) get the same point.
     */
    static synchronized void pointer(int width, int height, int mouseX, int mouseY) {
        var w = (dev.horizonlab.platform120.mixin.WindowAccess) (Object) window();
        w.horizon$setWidth(width);
        w.horizon$setHeight(height);
        w.horizon$setFramebufferWidth(width);
        w.horizon$setFramebufferHeight(height);
        w.horizon$setGuiScaledWidth(width);
        w.horizon$setGuiScaledHeight(height);
        w.horizon$setGuiScale(1.0);
        var minecraft = net.minecraft.client.Minecraft.getInstance();
        if (mouse == null) {
            mouse = Allocate.make(net.minecraft.client.MouseHandler.class);
            if (minecraft.mouseHandler == null) {
                ((dev.horizonlab.platform120.mixin.MinecraftAccess) minecraft).horizon$setMouseHandler(mouse);
            }
            // What Minecraft's constructor sets: lists ask it to tell a click from a key press.
            ((dev.horizonlab.platform120.mixin.MinecraftAccess) minecraft).horizon$setLastInputType(
                    net.minecraft.client.InputType.MOUSE);
            if (minecraft.getSoundManager() == null) {
                ((dev.horizonlab.platform120.mixin.MinecraftAccess) minecraft).horizon$setSoundManager(
                        Allocate.make(net.minecraft.client.sounds.SoundManager.class));
            }
        }
        var m = (dev.horizonlab.platform120.mixin.MouseHandlerAccess) (Object) minecraft.mouseHandler;
        m.horizon$setX(mouseX);
        m.horizon$setY(mouseY);
    }

    public static synchronized com.mojang.blaze3d.platform.Window window() {
        if (window == null) {
            window = Allocate.make(com.mojang.blaze3d.platform.Window.class);
            Glfw120.answer(window);
        }
        return window;
    }

    /** Every input a mod's screen is given, in the log (HORIZON_SCREEN_DUMP). */
    private static final boolean TRACE_INPUT = System.getenv("HORIZON_SCREEN_DUMP") != null;

    /** An input given to the screen itself: whether it did something with it. */
    private static boolean taken(net.minecraft.client.gui.screens.Screen screen, Loader120.ScreenInput in) {
        return switch (in.kind()) {
            case "press" -> screen.mouseClicked(in.x(), in.y(), in.button());
            case "release" -> screen.mouseReleased(in.x(), in.y(), in.button());
            case "drag" -> screen.mouseDragged(in.x(), in.y(), in.button(), in.dx(), in.dy());
            case "move" -> {
                screen.mouseMoved(in.x(), in.y());
                yield false;
            }
            case "scroll" -> screen.mouseScrolled(in.x(), in.y(), in.scroll());
            case "key" -> screen.keyPressed(in.key(), in.scancode(), in.mods());
            case "char" -> screen.charTyped(in.typed(), in.mods());
            default -> false;
        };
    }

    /** One frame of what the mods draw beside Horizon's inventory; "" while a screen of theirs is open instead. */
    private static String overlay(net.minecraft.server.level.ServerPlayer player, int width, int height, int mouseX, int mouseY) {
        if (player.containerMenu != player.inventoryMenu || SCREENS.containsKey(player.getUUID())) return "";
        var screen = Overlay120.of(player);
        font();
        options();
        clientPlayer(player);
        pointer(width, height, mouseX, mouseY);
        var client = net.minecraft.client.Minecraft.getInstance();
        if (Overlay120.moved() | (screen.width != width || screen.height != height)) {
            over(screen, () -> {
                if (screen.width == 0) {
                    Loader120.get().screenOpening(null, screen);
                    screen.init(client, width, height);
                } else {
                    screen.resize(client, width, height);
                }
            });
        }
        screen.over(-1);
        Graphics120 recording = Graphics120.begin();
        try {
            tickScreen(screen);
            var drawing = recorder();
            over(screen, () -> Loader120.get().drawScreen(screen, drawing, mouseX, mouseY, 0f));
            if (Overlay120.typing()) recording.typing();
            return recording.finish().toString();
        } finally {
            if (Graphics120.current() == recording) recording.finish();
            
        }
    }

    /** One input for them: `horizon` says Horizon's own inventory took it, and they only hear of it. */
    private static boolean overlayInput(net.minecraft.server.level.ServerPlayer player, com.google.gson.JsonObject o) {
        String kind = o.has("kind") ? o.get("kind").getAsString() : "";
        if (kind.equals("close")) {
            var gone = Overlay120.close(player);
            if (gone != null) over(gone, () -> Loader120.get().screenClosing(gone));
            return false;
        }
        var screen = Overlay120.of(player);
        if (screen.width == 0) return true;
        int button = (int) num(o, "button");
        if (button >= 0 && button < 31) {
            if (kind.equals("press")) Glfw120.buttons |= 1 << button;
            else if (kind.equals("release")) Glfw120.buttons &= ~(1 << button);
        }
        clientPlayer(player);
        options();
        heldMods = (int) num(o, "mods");
        closeAsked = false;
        screen.over(o.has("slot") ? (int) num(o, "slot") : -1);
        if (kind.equals("press")) Overlay120.typed = false;
        boolean only = o.has("horizon") && o.get("horizon").getAsBoolean();
        var in = new Loader120.ScreenInput(kind, num(o, "x"), num(o, "y"), button, num(o, "dx"), num(o, "dy"), num(o, "v"), (int) num(o, "key"),
                (int) num(o, "scancode"), heldMods, (char) num(o, "char"));
        if (TRACE_INPUT) System.out.println("Screens120: input " + in + " beside the inventory");
        Overlay120.only = only;
        Overlay120.reached = false;
        try {
            over(screen, () -> Inputs120.give(screen, in, () -> taken(screen, in)));
            if (kind.equals("char")) Overlay120.typed = !Overlay120.reached;
        } catch (RuntimeException | LinkageError e) {
            if (INPUT_FAILED.add("beside " + kind)) {
                System.out.println("Screens120: a mod beside the inventory couldn't take a " + kind + ":");
                e.printStackTrace(System.out);
            }
        } finally {
            Overlay120.only = false;
            
            heldMods = 0;
            closeAsked = false;
        }
        return true;
    }

    /** Laid out, for the first time or for another size, as the client's open screen, which is what mods ask for meanwhile. */
    private static void laid(net.minecraft.client.gui.screens.Screen screen, net.minecraft.client.Minecraft client, int width, int height, boolean first) {
        over(screen, () -> {
            if (first) screen.init(client, width, height);
            else screen.resize(client, width, height);
        });
    }

    /** `code` with `screen` the one the client has open (Minecraft.screen), as mods ask in its events. */
    private static void over(net.minecraft.client.gui.screens.Screen screen, Runnable code) {
        var client = net.minecraft.client.Minecraft.getInstance();
        var before = client.screen;
        client.screen = screen;
        try {
            code.run();
        } finally {
            if (client.screen == screen) client.screen = before;
        }
    }

    /**
     * One input of `player`'s on their open screen, as the screen's own handlers take it: a
     * click, a release, a drag, the mouse moving, a scroll, a key, a typed character, or the
     * screen being closed. The coordinates are the screen's, the buttons and keys GLFW's.
     *
     * <p>A slot click goes where the screen sends it, to the menu, and here that is the
     * server's menu itself (AbstractContainerScreenMixin): a client would send it as a packet
     * for the server to run the same method. True when the screen is still open after.
     */
    public static boolean input(net.minecraft.server.level.ServerPlayer player, String json) {
        var o = com.google.gson.JsonParser.parseString(json).getAsJsonObject();
        if (Overlay120.asked) return overlayInput(player, o);
        String kind = o.has("kind") ? o.get("kind").getAsString() : "";
        if (kind.equals("close")) {
            close(player);
            return false;
        }
        var screen = SCREENS.get(player.getUUID());
        boolean client = screen != null && screen == CLIENT.get(player.getUUID());
        if (screen == null || (!client && MADE_FOR.get(player.getUUID()) != player.containerMenu)) {
            // No frame drawn for this menu yet: nothing on the player's screen to take it.
            return player.containerMenu != null && player.containerMenu != player.inventoryMenu;
        }
        int button = (int) num(o, "button");
        if (button >= 0 && button < 31) {
            if (kind.equals("press")) Glfw120.buttons |= 1 << button;
            else if (kind.equals("release")) Glfw120.buttons &= ~(1 << button);
        }
        double x = num(o, "x"), y = num(o, "y");
        if (endsOpeningClick(player, screen, kind, x, y)) return true;
        acting = player;
        clientPlayer(player);
        heldMods = (int) num(o, "mods");
        closeAsked = false;
        options();
        try {
            var in = new Loader120.ScreenInput(kind, x, y, button, num(o, "dx"), num(o, "dy"), num(o, "v"), (int) num(o, "key"),
                    (int) num(o, "scancode"), heldMods, (char) num(o, "char"));
            if (TRACE_INPUT) System.out.println("Screens120: input " + in + " on " + screen.getClass().getSimpleName());
            over(screen, () -> Inputs120.give(screen, in, () -> taken(screen, in)));
        } catch (RuntimeException | LinkageError e) {
            // Said once per kind: a screen that can't take a key can't take any key.
            if (INPUT_FAILED.add(screen.getClass().getName() + " " + kind)) {
                System.out.println("Screens120: " + screen.getClass().getName() + " couldn't take a " + kind + ":");
                e.printStackTrace(System.out);
            }
        } finally {
            acting = null;
            heldMods = 0;
        }
        // It opened another (AE2 asks how many to craft): that one's screen is made for the next frame.
        if (!client && player.containerMenu != null && player.containerMenu != player.inventoryMenu
                && MADE_FOR.get(player.getUUID()) != player.containerMenu) return true;
        // Closed by the screen, or by the server as it took what the screen sent (the menu the
        // screen was made for is no longer the player's).
        if (closeAsked || (!client && MADE_FOR.get(player.getUUID()) != player.containerMenu)) {
            close(player);
            return false;
        }
        return true;
    }

    private static double num(com.google.gson.JsonObject o, String key) {
        return o.has(key) && o.get(key).isJsonPrimitive() ? o.get(key).getAsDouble() : 0;
    }

    /**
     * `player` closes their open screen: the menu closes as the server closes one
     * (ServerPlayer.doCloseContainer), so what was carried on the cursor goes back into the
     * inventory and the block behind it hears it was closed.
     */
    public static void close(net.minecraft.server.level.ServerPlayer player) {
        HELD_OPEN.remove(player.getUUID());
        var open = SCREENS.remove(player.getUUID());
        if (open instanceof net.minecraft.client.gui.screens.inventory.AbstractContainerScreen<?>) {
            try {
                Loader120.get().screenClosing(open);
            } catch (RuntimeException | LinkageError e) {
                System.out.println("Screens120: a mod failed as " + open.getClass().getName() + " closed: " + e);
            }
        }
        MADE_FOR.remove(player.getUUID());
        var client = CLIENT.remove(player.getUUID());
        CLIENT_LAID_OUT.remove(player.getUUID());
        if (client != null) {
            clientPlayer(player);
            gone(client);
        }
        if (player.containerMenu != null && player.containerMenu != player.inventoryMenu) {
            player.doCloseContainer();
        }
    }

    /**
     * Draws the shapes a screen draws and gives back what was recorded, as the frame JSON
     * Horizon's screen drawing reads. Proves the recording works end to end -- the mixins bound
     * to the right methods, the operations carry what Horizon needs -- without a mod, a screen
     * or a window, none of which exist this early.
     *
     * <p>If a mixin had not bound, the call would reach vanilla's own drawing and fail on the
     * allocated object's null state instead of returning operations.
     */
    public static Object[] probe() {
        Graphics120 recording = Graphics120.begin();
        GuiGraphics graphics = recorder();
        // What a container screen draws: its background, its border, a label, a slot's item.
        graphics.fill(10, 20, 110, 70, 0xFF202020);
        graphics.fillGradient(10, 20, 110, 24, 0xFFFFFFFF, 0xFF000000);
        graphics.enableScissor(10, 20, 110, 70);
        graphics.drawString(null, "Cooking Pot", 14, 24, 0xFF404040, false);
        graphics.disableScissor();
        return new Object[] {recording.finish().toString()};
    }

    /**
     * While the client's half takes a packet of its server's. Both halves are one program here, as in singleplayer:
     * a config sent across isn't put over the server's own (Minecraft.isLocalServer, which mods ask then).
     */
    public static volatile boolean receiving;

    static void receiving(Runnable take) {
        receiving = true;
        try {
            take.run();
        } finally {
            receiving = false;
        }
    }

    /** The advancements there are, none of them made yet (Patchouli's locked pages). */
    private static net.minecraft.client.multiplayer.ClientAdvancements advancements(net.minecraft.client.Minecraft minecraft) {
        var type = net.minecraft.client.multiplayer.ClientAdvancements.class;
        var known = Allocate.make(type);
        Allocate.put(known, type, net.minecraft.client.Minecraft.class, minecraft);
        Allocate.put(known, type, java.util.Map.class, new java.util.HashMap<>());
        var list = new net.minecraft.advancements.AdvancementList();
        try {
            for (var field : net.minecraft.server.ServerAdvancementManager.class.getDeclaredFields()) {
                if (field.getType() != net.minecraft.advancements.AdvancementList.class) continue;
                field.setAccessible(true);
                list = (net.minecraft.advancements.AdvancementList) field.get(Mirror120.data().getAdvancements());
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            // None known, then.
        }
        Allocate.put(known, type, net.minecraft.advancements.AdvancementList.class, list);
        return known;
    }
}
