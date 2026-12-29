//! `horizon-launcher skyline`: the checkout's own game as a version (`horizon_launcher::skyline`).
use super::*;
use horizon_launcher::{i18n::trf, skyline};

#[derive(Subcommand)]
pub(super) enum SkylineCmd {
    /// Add Skyline's version, and an instance for each folder of the checkout with Java mods
    Add {
        /// The checkout (default: the one this launcher was built in)
        #[arg(long)]
        checkout: Option<PathBuf>,
    },
    /// Make a game folder an instance that plays Skyline: its worlds and mods stay where they are
    Link {
        folder: PathBuf,
        /// The instance's name (default: the folder's)
        #[arg(long)]
        name: Option<String>,
    },
}

pub(super) fn run(action: SkylineCmd, as_json: bool) -> Result<(), String> {
    let made = match action {
        SkylineCmd::Add { checkout } => skyline::add(checkout.as_deref())?,
        SkylineCmd::Link { folder, name } => vec![skyline::link(&folder, name.as_deref())?],
    };
    if as_json {
        json(serde_json::json!({
            "version": skyline::TAG,
            "instances": made.iter().map(|i| &i.id).collect::<Vec<_>>(),
        }));
        return Ok(());
    }
    println!(
        "{}",
        trf(
            "Skyline is installed as {version}.",
            &[("version", skyline::TAG)]
        )
    );
    for i in &made {
        println!("{}", trf("New instance: {name}", &[("name", &i.name)]));
    }
    Ok(())
}
