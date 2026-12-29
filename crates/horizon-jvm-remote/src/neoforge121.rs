//! NeoForge 1.21.1 with unmodified mods, in a JVM of its own beside the Fabric 1.21.1 one
//! (`docs/java-bridge-121.md`, M7). NeoForge's client is started as a launcher starts it
//! (`tools/java_bridge/fetch121neo.py` wrote its arguments to `neoforge/launch.json`), with the
//! bridge's platform (`tools/java_bridge/build121neo.sh`'s `platform121-neoforge.jar`) among
//! the mods. Once the client has loaded, the platform hides its window, connects back
//! (`Child.serveInGame`) and answers Horizon's calls, so [`start`] gives a [`Runtime121`] as
//! the Fabric child does.
//!
//! NeoForge is run as it ships, never read or shipped: the player's machine fetches it.

use crate::boot120::{Loader, Runtime120};
use crate::boot121::Runtime121;
use crate::child::{self, Log};
use crate::forge120::{Launch, game_args, parse_launch, prepare_as};
use std::path::{Path, PathBuf};
use std::time::Duration;

/// What `NeoMod121` says it runs.
pub const RUNTIME: &str = "dev.horizonlab.platform121.NeoRuntime121";

/// The folder Horizon reads the player's NeoForge 1.21.1 mods from.
pub const MODS_FOLDER: &str = "mods-java-neoforge-1.21.1";

/// A Java NeoForge 1.21.1 runs on: `HORIZON_NEOFORGE_JAVA_HOME`, else an installed 21, else the
/// one the Fabric 1.21.1 child uses.
pub fn find_java() -> PathBuf {
    if let Some(home) = std::env::var_os("HORIZON_NEOFORGE_JAVA_HOME") {
        return PathBuf::from(home).join("bin").join("java");
    }
    for dir in [
        "/usr/lib/jvm/java-21-openjdk",
        "/usr/lib/jvm/java-21-openjdk-amd64",
        "/usr/lib/jvm/jdk-21",
    ] {
        let java = Path::new(dir).join("bin").join("java");
        if java.exists() {
            return java;
        }
    }
    crate::boot121::java()
}

/// What [`start`] runs.
pub struct NeoForge121 {
    /// A Java 21 (or newer) for NeoForge.
    pub java: PathBuf,
    /// `fetch120.py --runtime fabric121`'s folder for 1.21.1, with `fetch121neo.py`'s `neoforge/` in it.
    pub install: PathBuf,
    /// The NeoForge game folder: `mods/`, `config/`; the socket's folder.
    pub game_dir: PathBuf,
    /// The bridge's platform as a NeoForge mod; copied into `<game_dir>/mods`.
    pub platform: PathBuf,
    /// The mods' jars; copied into `<game_dir>/mods`, in place of the jars there before.
    pub mods: Vec<PathBuf>,
    /// The child's heap (`-Xmx`).
    pub max_heap: String,
    pub jvm_args: Vec<String>,
    /// How long the boot (NeoForge's whole client start) and any later call may take.
    pub timeout: Duration,
    pub log: Log,
}

/// Reads `install/neoforge/launch.json`.
pub fn launch(install: &Path) -> Result<Launch, String> {
    let file = install.join("neoforge").join("launch.json");
    let text = std::fs::read_to_string(&file).map_err(|e| {
        format!(
            "{}: {e} (run tools/java_bridge/fetch121neo.py first)",
            file.display()
        )
    })?;
    parse_launch(&text)
}

/// The jars of a mods folder (`mods-java-neoforge-1.21.1/`), sorted.
pub fn mod_jars(folder: &Path) -> Vec<PathBuf> {
    let mut jars: Vec<PathBuf> = std::fs::read_dir(folder)
        .into_iter()
        .flatten()
        .flatten()
        .map(|e| e.path())
        .filter(|p| p.extension().is_some_and(|e| e == "jar"))
        .collect();
    jars.sort();
    jars
}

/// Turns off NeoForge's early loading window (`config/fml.toml`'s `earlyWindowControl`): FML
/// opens it, shown, before any mod or mixin loads, which no hiding can reach (the window that
/// flashed at every start). The client then makes its own window, hidden (`NeoWindowHiddenMixin`).
fn no_early_window(game_dir: &Path) -> Result<(), String> {
    let file = game_dir.join("config").join("fml.toml");
    let text = std::fs::read_to_string(&file).unwrap_or_default();
    let mut lines: Vec<String> = text
        .lines()
        .filter(|l| !l.trim_start().starts_with("earlyWindowControl"))
        .map(str::to_owned)
        .collect();
    // A top-level key: before any table.
    let at = lines.iter().position(|l| l.trim_start().starts_with('[')).unwrap_or(lines.len());
    lines.insert(at, "earlyWindowControl = false".to_owned());
    let wanted = lines.join("\n") + "\n";
    if wanted == text {
        return Ok(());
    }
    std::fs::create_dir_all(file.parent().unwrap_or(game_dir)).map_err(|e| format!("{}: {e}", file.display()))?;
    std::fs::write(&file, wanted).map_err(|e| format!("{}: {e}", file.display()))
}

/// Starts NeoForge's client with the mods and waits for the platform to connect. Returns the
/// runtime and its report (JSON: the mods NeoForge loaded and what is registered).
pub fn start(config: &NeoForge121) -> Result<(Runtime121, String), String> {
    let launch = launch(&config.install)?;
    prepare_as(
        &config.game_dir,
        &config.platform,
        "horizon-platform121-neoforge.jar",
        &config.mods,
    )?;
    no_early_window(&config.game_dir)?;
    let mut jvm_args = vec![format!("-Xmx{}", config.max_heap)];
    jvm_args.extend(launch.jvm_args.iter().cloned());
    jvm_args.extend(child::no_display_args(&config.install));
    jvm_args.extend(config.jvm_args.iter().cloned());
    let child_config = child::Config {
        name: "neoforge-1.21.1".into(),
        java: config.java.clone(),
        jvm_args,
        class_path: launch.class_path.clone(),
        runtime: RUNTIME.into(),
        main: Some((
            launch.main_class.clone(),
            game_args(&launch, &config.game_dir),
        )),
        runtime_args: Vec::new(),
        dir: config.game_dir.clone(),
        tcp: false,
        // The whole client start, every mod's loading, comes before the platform connects.
        connect_timeout: config.timeout,
        read_timeout: Some(config.timeout),
        log: config.log.clone(),
        gives_up: Some(child::crash_report),
        env: Vec::new(),
    };
    let child = child::spawn(&child_config)?;
    let mut runtime = Runtime121::over_neoforge(Runtime120 {
        child,
        log: config.log.clone(),
        // A ModLauncher game, as Forge 1.20.1's (Loader is the 1.20.1 runtimes' own list).
        loader: Loader::Forge,
    });
    let report = runtime.call("start")?;
    Ok((runtime, report))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_early_window_is_turned_off_and_the_rest_kept() {
        let dir = std::env::temp_dir().join(format!("horizon-neo-fml-{}", std::process::id()));
        std::fs::create_dir_all(dir.join("config")).unwrap();
        std::fs::write(dir.join("config/fml.toml"), "earlyWindowControl = true\nmaxThreads = 2\n[dependencyOverrides]\n").unwrap();
        no_early_window(&dir).unwrap();
        let text = std::fs::read_to_string(dir.join("config/fml.toml")).unwrap();
        assert_eq!(text, "maxThreads = 2\nearlyWindowControl = false\n[dependencyOverrides]\n");
        no_early_window(&dir).unwrap();
        assert_eq!(std::fs::read_to_string(dir.join("config/fml.toml")).unwrap(), text);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn a_mods_folder_gives_its_jars_sorted() {
        let dir = std::env::temp_dir().join(format!("horizon-neo-mods-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        for f in ["b.jar", "a.jar", "notes.txt"] {
            std::fs::write(dir.join(f), "").unwrap();
        }
        let jars = mod_jars(&dir);
        assert_eq!(jars, vec![dir.join("a.jar"), dir.join("b.jar")]);
        let _ = std::fs::remove_dir_all(&dir);
    }
}
