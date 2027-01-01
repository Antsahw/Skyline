// game-module-visibility: pub(crate)
//! Whether the older versions' Java mods listen to one of Horizon's events, for the places that ask the native mods first:
//! with none of those, the event wasn't even built, and no Java mod heard of it.

/// Whether some 1.21.1 or 1.20.1 mod listens to event `name` (`java_mods_121::events`).
pub(crate) fn java_listens(name: &str) -> bool {
    #[cfg(feature = "java-mods-121")]
    return super::java_mods_121::events::listens(name);
    #[cfg(not(feature = "java-mods-121"))]
    {
        let _ = name;
        false
    }
}

/// Whether what a player takes ("picked") is told to them: 1.21.1's runtime sorts that out itself.
pub(crate) fn java_hears_takes() -> bool {
    #[cfg(feature = "java-mods-121")]
    return super::java_mods_121::up() || java_listens("picked");
    #[cfg(not(feature = "java-mods-121"))]
    false
}
