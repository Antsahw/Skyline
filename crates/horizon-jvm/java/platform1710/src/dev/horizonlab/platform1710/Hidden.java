package dev.horizonlab.platform1710;

/**
 * The game's window made hidden before it is made (as NeoWindowHiddenMixin does for NeoForge):
 * lwjgl3ify creates it with SDL from a set of properties it shows its listeners first. (It turns every mod's
 * `org.lwjgl` into its own `org.lwjglx`, which has no SDL, unless told the class knows LWJGL 3.)
 */
@me.eigenraven.lwjgl3ify.api.Lwjgl3Aware
final class Hidden {
    private Hidden() {}

    static void install() {
        me.eigenraven.lwjgl3ify.api.DisplayEvents.addPreWindowCreateListener(context ->
                org.lwjgl.sdl.SDLProperties.SDL_SetBooleanProperty(context.props(), "SDL.window.create.hidden", true));
    }
}
