//! The older Minecraft versions' mods run for an account that owns the game (`horizon_jvm::gate`,
//! `older_versions`), as the 26.3 ones do. A dedicated server has no account and isn't asked, nor is
//! a developer's build (`java-mods-dev`).

/// Goes on when the mods may run; else the game stops, as it does when 26.3 mods can't start: a world
/// opened without its mods would lose their blocks and items.
#[cfg(all(feature = "java-mods", not(feature = "java-mods-dev")))]
pub(in crate::game) fn require() {
    use horizon_jvm::gate::{ask_services, older_versions, Record};
    static ASKED: std::sync::Once = std::sync::Once::new();
    ASKED.call_once(|| {
        if std::env::args().any(|a| a == "--dedicated") {
            return;
        }
        let session = horizon_client::auth::current().map(|s| Record {
            uuid: format!("{:032x}", s.uuid),
            access_token: s.access_token().to_owned(),
        });
        let home = std::env::var_os(if cfg!(windows) { "USERPROFILE" } else { "HOME" });
        let memory = std::path::PathBuf::from(home.unwrap_or_default())
            .join(".cache/horizon-owner/confirmed.json");
        let now = std::time::SystemTime::now();
        let Err(why) = older_versions(session.as_ref(), &memory, now, ask_services) else {
            return;
        };
        let said = "Mods for older Minecraft versions need an account that owns Minecraft: Java \
                    Edition. Start the game from the launcher, signed in with Microsoft, once while online";
        log::error!("Java mods: {said} ({})", why.detail());
        log::logger().flush();
        eprintln!("{said} ({}).", why.detail());
        std::process::exit(horizon_jvm::NOT_STARTED_EXIT)
    });
}

#[cfg(not(all(feature = "java-mods", not(feature = "java-mods-dev"))))]
pub(in crate::game) fn require() {}
