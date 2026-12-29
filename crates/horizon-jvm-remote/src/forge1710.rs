//! Forge 1.7.10 with unmodified mods, in a JVM of its own (`docs/java-bridge-1710.md`, phase 1).
//! The game starts as lwjgl3ify's components start it on modern Java
//! (`tools/java_bridge/fetch1710.py` wrote them to `launch.json`: RetroFuturaBootstrap's main
//! class, FML's tweaker, LWJGL 3), with the bridge's platform (`tools/java_bridge/build1710.sh`'s
//! `platform1710.jar`) on its class path as a coremod loaded by name. The platform hides the
//! window and connects back; its first call (`start`) waits for every mod to load and answers
//! with what they registered.
//!
//! Forge, lwjgl3ify and the game are run as they ship, never read or shipped: the player's
//! machine fetches them.

use crate::child::{self, Log};
use crate::peer::{Handler, Peer};
use crate::wire::Value;
use std::path::{Path, PathBuf};
use std::time::Duration;

/// What `Horizon1710Plugin` says it runs.
pub const RUNTIME: &str = "dev.horizonlab.platform1710.Runtime1710";
/// The platform's coremod, loaded by name.
pub const PLUGIN: &str = "dev.horizonlab.platform1710.Horizon1710Plugin";

/// A Java the game runs on under lwjgl3ify (17 to 25): `HORIZON_1710_JAVA_HOME`, else an
/// installed 25, 21 or 17, else the one the Fabric runtime uses.
pub fn find_java() -> PathBuf {
    if let Some(home) = std::env::var_os("HORIZON_1710_JAVA_HOME") {
        return PathBuf::from(home).join("bin").join("java");
    }
    for version in ["25", "21", "17"] {
        for dir in [
            format!("/usr/lib/jvm/java-{version}-openjdk"),
            format!("/usr/lib/jvm/java-{version}-openjdk-amd64"),
            format!("/usr/lib/jvm/jdk-{version}"),
        ] {
            let java = Path::new(&dir).join("bin").join("java");
            if java.exists() {
                return java;
            }
        }
    }
    crate::boot120::find_java()
}

/// `fetch1710.py`'s folder (`~/.cache/horizon-1710/10.13.4.1614`).
pub fn default_install() -> PathBuf {
    let home = std::env::var_os("HOME").map(PathBuf::from).unwrap_or_default();
    std::env::var_os("HORIZON_1710_CACHE")
        .map(PathBuf::from)
        .unwrap_or_else(|| home.join(".cache/horizon-1710"))
        .join("10.13.4.1614")
}

/// What [`start`] runs.
pub struct Forge1710 {
    pub java: PathBuf,
    /// `fetch1710.py`'s folder: `launch.json`, `libraries/`, `mods/` (lwjgl3ify, UniMixins).
    pub install: PathBuf,
    /// The game folder: `mods/`, `config/`, the socket's folder.
    pub game_dir: PathBuf,
    /// `build1710.sh`'s `platform1710.jar`.
    pub platform: PathBuf,
    /// The mods' jars; copied into `<game_dir>/mods`, in place of the jars there before.
    pub mods: Vec<PathBuf>,
    pub max_heap: String,
    pub jvm_args: Vec<String>,
    /// How long the boot (every mod's loading) and any later call may take.
    pub timeout: Duration,
    pub log: Log,
}

/// `launch.json`.
#[derive(Debug)]
pub struct Launch {
    pub main_class: String,
    pub jvm_args: Vec<String>,
    pub tweakers: Vec<String>,
    pub class_path: Vec<PathBuf>,
    pub mods: PathBuf,
    pub assets: PathBuf,
    pub asset_index: String,
    pub minecraft: String,
}

pub fn launch(install: &Path) -> Result<Launch, String> {
    let path = install.join("launch.json");
    let text = std::fs::read_to_string(&path)
        .map_err(|e| format!("{}: {e} (run tools/java_bridge/fetch1710.py)", path.display()))?;
    parse_launch(&text)
}

pub(crate) fn parse_launch(text: &str) -> Result<Launch, String> {
    let json: serde_json::Value = serde_json::from_str(text).map_err(|e| format!("launch.json: {e}"))?;
    let text_of = |k: &str| {
        json[k]
            .as_str()
            .map(str::to_string)
            .ok_or_else(|| format!("launch.json: no {k}"))
    };
    let list = |k: &str| -> Vec<String> {
        json[k]
            .as_array()
            .map(|a| a.iter().filter_map(|v| v.as_str().map(str::to_string)).collect())
            .unwrap_or_default()
    };
    let mut class_path: Vec<PathBuf> = Vec::new();
    for p in list("class_path") {
        let p = PathBuf::from(p);
        if !class_path.contains(&p) {
            class_path.push(p);
        }
    }
    Ok(Launch {
        main_class: text_of("main_class")?,
        jvm_args: list("jvm_args"),
        tweakers: list("tweakers"),
        class_path,
        mods: PathBuf::from(text_of("mods")?),
        assets: PathBuf::from(text_of("assets")?),
        asset_index: text_of("asset_index")?,
        minecraft: text_of("minecraft")?,
    })
}

/// FML's tweaker and the game's own arguments (an offline player; nothing signs in).
pub fn game_args(launch: &Launch, game_dir: &Path) -> Vec<String> {
    let mut args = Vec::new();
    for t in &launch.tweakers {
        args.push("--tweakClass".into());
        args.push(t.clone());
    }
    for (k, v) in [
        ("--username", "Horizon".to_string()),
        ("--version", launch.minecraft.clone()),
        ("--gameDir", game_dir.display().to_string()),
        ("--assetsDir", launch.assets.display().to_string()),
        ("--assetIndex", launch.asset_index.clone()),
        ("--uuid", "00000000000000000000000000000000".into()),
        ("--accessToken", "0".into()),
        ("--userProperties", "{}".into()),
        ("--userType", "legacy".into()),
    ] {
        args.push(k.into());
        args.push(v);
    }
    args
}

/// The game folder's `mods/`: lwjgl3ify's and UniMixins' jars (from the install) and the mods',
/// in place of the jars there before.
pub fn prepare(game_dir: &Path, install_mods: &Path, jars: &[PathBuf]) -> Result<(), String> {
    let io = |p: &Path, e: std::io::Error| format!("{}: {e}", p.display());
    let mods = game_dir.join("mods");
    std::fs::create_dir_all(&mods).map_err(|e| io(&mods, e))?;
    for old in std::fs::read_dir(&mods).map_err(|e| io(&mods, e))?.flatten() {
        if old.path().extension().is_some_and(|e| e == "jar") {
            let _ = std::fs::remove_file(old.path());
        }
    }
    let mut all: Vec<PathBuf> = std::fs::read_dir(install_mods)
        .map_err(|e| io(install_mods, e))?
        .flatten()
        .map(|e| e.path())
        .filter(|p| p.extension().is_some_and(|e| e == "jar"))
        .collect();
    all.extend(jars.iter().cloned());
    for jar in all {
        let to = mods.join(jar.file_name().ok_or("a jar without a name")?);
        std::fs::copy(&jar, &to).map_err(|e| io(&to, e))?;
    }
    use_packs(game_dir, jars);
    Ok(())
}

/// The 1.7.10 resource packs beside the mods' folder (`resourcepacks-java-1.7.10/`, as the exporter takes them): the
/// game's own too (linked into its `resourcepacks/`, on in its options), so its screens draw their textures.
/// The pack of the game's own vanilla textures under their 1.7.10 names, in the game's `resourcepacks/`.
pub const VANILLA_PACK: &str = "horizon-vanilla";

fn use_packs(game_dir: &Path, jars: &[PathBuf]) {
    let Some(from) = jars.first().and_then(|j| j.parent()).and_then(Path::parent).map(|g| g.join("resourcepacks-java-1.7.10")) else {
        return;
    };
    let packs_dir = game_dir.join("resourcepacks");
    let _ = std::fs::create_dir_all(&packs_dir);
    let mut names: Vec<String> = std::fs::read_dir(&from)
        .into_iter()
        .flatten()
        .flatten()
        .filter(|e| e.path().is_dir() || e.path().extension().is_some_and(|x| x == "zip"))
        .filter_map(|e| e.file_name().into_string().ok())
        .collect();
    names.sort();
    for name in &names {
        let to = packs_dir.join(name);
        if std::fs::symlink_metadata(&to).is_err() {
            #[cfg(unix)]
            let _ = std::os::unix::fs::symlink(from.join(name), &to);
            #[cfg(not(unix))]
            let _ = std::fs::copy(from.join(name), &to);
        }
    }
    // The game's own textures (Horizon's: `VANILLA_PACK`, made by the client) lowest, the player's packs over them; the
    // game's list is lowest first, and the first of the folder's on top.
    let mut order: Vec<String> = Vec::new();
    if packs_dir.join(VANILLA_PACK).is_dir() {
        order.push(VANILLA_PACK.to_string());
    }
    order.extend(names.iter().rev().cloned());
    let list = order.iter().map(|n| format!("\"{}\"", n.replace('"', "\\\""))).collect::<Vec<_>>().join(",");
    let options = game_dir.join("options.txt");
    let old = std::fs::read_to_string(&options).unwrap_or_default();
    // The hidden game draws only screens and models (docs/bridge-performance.md R8): its block and item atlas without
    // mipmaps (a third of its memory, in the heap and the driver), and silent. Its render distance is its integrated
    // server's view distance: the chunks kept loaded, and made, around their player (12, 1.7.10's default, is 625 chunks
    // and a row of 25 made at once each time the player crosses a chunk: seconds a row in Middle-earth). 8 is vanilla's
    // mob-spawning reach; Horizon asks for the chunks it shows on its own (chunkAsk).
    // Its window is never in front: it would stop with its pause menu, which Horizon then showed as a mod's screen.
    const HIDDEN: [&str; 5] = [
        "mipmapLevels:0",
        "anisotropicFiltering:1",
        "soundCategory_master:0.0",
        "renderDistance:8",
        "pauseOnLostFocus:false",
    ];
    let keys: Vec<&str> = HIDDEN.iter().filter_map(|o| o.split_once(':').map(|(k, _)| k)).collect();
    let mut lines: Vec<String> = old
        .lines()
        .filter(|l| !l.starts_with("resourcePacks:") && !keys.iter().any(|k| l.split_once(':').is_some_and(|(key, _)| key == *k)))
        .map(str::to_string)
        .collect();
    lines.push(format!("resourcePacks:[{list}]"));
    lines.extend(HIDDEN.iter().map(|o| o.to_string()));
    let _ = std::fs::write(&options, lines.join("\n") + "\n");
}

/// The 1.7.10 runtime: the child and its calls.
pub struct Runtime1710 {
    pub child: child::Child,
    pub log: Log,
}

struct Logged {
    log: Log,
}

impl Handler for Logged {
    fn call(&mut self, _: &mut Peer, method: &str, _: Vec<Value>) -> Result<Vec<Value>, String> {
        Err(format!("Horizon has no {method} for 1.7.10 yet"))
    }

    fn event(&mut self, _: &mut Peer, method: &str, args: Vec<Value>) {
        if method == "log"
            && let Some(line) = args.first().and_then(Value::as_str)
        {
            (self.log)(&format!("[forge-1.7.10] {line}"));
        }
    }
}

impl Runtime1710 {
    /// A call whose first answer is text.
    pub fn call(&mut self, command: &str) -> Result<String, String> {
        self.call_with(command, &[])
    }

    /// A call with arguments whose first answer is text.
    pub fn call_with(&mut self, command: &str, args: &[Value]) -> Result<String, String> {
        let mut handler = Logged {
            log: self.log.clone(),
        };
        let answer = self
            .child
            .call(command, args, &mut handler)
            .map_err(|e| format!("{command}: {e}; its last lines:\n{}", self.child.last_lines().join("\n")))?;
        answer
            .first()
            .and_then(Value::as_str)
            .map(str::to_string)
            .ok_or_else(|| format!("{command}: no text in the answer"))
    }

    /// Several calls in one round trip (`batch`): each one's text, or its failure, in order.
    pub fn call_many(&mut self, calls: &[(&str, Vec<Value>)]) -> Result<Vec<Result<String, String>>, String> {
        let mut args = Vec::new();
        for (name, own) in calls {
            args.push(Value::Str((*name).to_string()));
            args.push(Value::I32(own.len() as i32));
            args.extend(own.iter().cloned());
        }
        let mut handler = Logged {
            log: self.log.clone(),
        };
        let answer = self
            .child
            .call("batch", &args, &mut handler)
            .map_err(|e| format!("batch: {e}; its last lines:\n{}", self.child.last_lines().join("\n")))?;
        Ok(answer
            .iter()
            .map(|v| match v.as_str() {
                Some(t) if t.starts_with('!') => Err(t[1..].to_string()),
                Some(t) => Ok(t.to_string()),
                None => Err("no text in the answer".into()),
            })
            .collect())
    }

    pub fn stop(&mut self) {
        self.child.stop(Duration::from_secs(5));
    }
}

/// Where the game draws: on Linux, SDL's `offscreen` driver (an OpenGL context of its own, from EGL, and no window at
/// all, hidden or not, on X11 or Wayland). `HORIZON_1710_VIDEODRIVER` names another driver, or `window` for the game's
/// own (hidden) window.
fn video_env() -> Vec<(String, String)> {
    let wanted = std::env::var("HORIZON_1710_VIDEODRIVER").unwrap_or_else(|_| if cfg!(target_os = "linux") { "offscreen".into() } else { "window".into() });
    if wanted == "window" || wanted.is_empty() {
        return Vec::new();
    }
    let mut env = vec![("SDL_VIDEODRIVER".into(), wanted)];
    if let Some(mesa) = other_gpu() {
        env.push(("__EGL_VENDOR_LIBRARY_FILENAMES".into(), mesa));
    }
    env
}

/// On a computer with an NVIDIA GPU beside another one (a laptop), the EGL to load for the other: NVIDIA's comes first
/// otherwise, whatever the offload variables say, and the hidden client drew on the GPU the game draws on, a second
/// context there taking turns with the game's frames. `HORIZON_JAVA_SAME_GPU=1` leaves it, as for the other runtimes.
fn other_gpu() -> Option<String> {
    if !cfg!(target_os = "linux")
        || std::env::var("HORIZON_JAVA_SAME_GPU").as_deref() == Ok("1")
        || std::env::var_os("__EGL_VENDOR_LIBRARY_FILENAMES").is_some()
    {
        return None;
    }
    let vendors: Vec<String> = std::fs::read_dir("/sys/class/drm")
        .ok()?
        .flatten()
        .filter(|e| e.file_name().to_string_lossy().starts_with("renderD"))
        .filter_map(|e| std::fs::read_to_string(e.path().join("device/vendor")).ok())
        .map(|v| v.trim().to_owned())
        .collect();
    let nvidia = vendors.iter().any(|v| v == "0x10de");
    let other = vendors.iter().any(|v| v == "0x8086" || v == "0x1002");
    if !(nvidia && other) {
        return None;
    }
    ["/usr/share/glvnd/egl_vendor.d/50_mesa.json", "/etc/glvnd/egl_vendor.d/50_mesa.json"]
        .into_iter()
        .find(|p| Path::new(p).is_file())
        .map(str::to_owned)
}

/// Starts the game with the mods and waits for the platform to connect and every mod to load.
/// Returns the runtime and its report (JSON: mods, blocks, items, biomes, entities).
pub fn start(config: &Forge1710) -> Result<(Runtime1710, String), String> {
    let mut env = video_env();
    // Once it gave no more than a software renderer, it is not tried again (delete the file to).
    let refused = config.game_dir.join("other-gpu-refused.txt");
    if refused.is_file() {
        env.truncate(1);
    }
    let first = start_with(config, env.clone()).and_then(|mut started| {
        if env.len() > 1 {
            let gpu = started.0.call("gpu").unwrap_or_default();
            (config.log)(&format!("1.7.10: the hidden game draws on {gpu}"));
            if ["llvmpipe", "softpipe", "SWR"].iter().any(|s| gpu.contains(s)) {
                let _ = std::fs::write(&refused, &gpu);
                return Err(format!("it gives {gpu}"));
            }
        }
        Ok(started)
    });
    // The other GPU's OpenGL does not do: the driver's own choice, before a window.
    let first = match first {
        Err(e) if env.len() > 1 => {
            (config.log)(&format!("1.7.10: not on the other GPU ({e}); starting on the driver's own choice"));
            start_with(config, env[..1].to_vec())
        }
        other => other,
    };
    match first {
        // No offscreen OpenGL here (no EGL): the game's own window, hidden.
        Err(e) if !env.is_empty() => {
            (config.log)(&format!("1.7.10: no offscreen window ({e}); starting with the game's own, hidden"));
            start_with(config, Vec::new())
        }
        other => other,
    }
}

fn start_with(config: &Forge1710, env: Vec<(String, String)>) -> Result<(Runtime1710, String), String> {
    let launch = launch(&config.install)?;
    prepare(&config.game_dir, &launch.mods, &config.mods)?;
    let mut jvm_args = vec![
        format!("-Xmx{}", config.max_heap),
        format!("-Dfml.coreMods.load={PLUGIN}"),
    ];
    jvm_args.extend(launch.jvm_args.iter().cloned());
    jvm_args.extend(config.jvm_args.iter().cloned());
    let mut class_path = launch.class_path.clone();
    class_path.push(config.platform.clone());
    let child_config = child::Config {
        name: "forge-1.7.10".into(),
        java: config.java.clone(),
        jvm_args,
        class_path,
        runtime: RUNTIME.into(),
        main: Some((launch.main_class.clone(), game_args(&launch, &config.game_dir))),
        runtime_args: Vec::new(),
        dir: config.game_dir.clone(),
        tcp: false,
        connect_timeout: config.timeout,
        read_timeout: Some(config.timeout),
        log: config.log.clone(),
        gives_up: Some(child::crash_report),
        env,
    };
    let child = child::spawn(&child_config)?;
    let mut runtime = Runtime1710 {
        child,
        log: config.log.clone(),
    };
    let report = runtime.call("start")?;
    Ok((runtime, report))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_launch_is_read_and_the_game_gets_fmls_tweaker() {
        let launch = parse_launch(
            r#"{"main_class":"com.gtnewhorizons.retrofuturabootstrap.MainStartOnFirstThread",
                "jvm_args":["-Dfile.encoding=UTF-8"],"tweakers":["cpw.mods.fml.common.launcher.FMLTweaker"],
                "class_path":["/a.jar","/b.jar","/a.jar"],"mods":"/m","assets":"/as","asset_index":"1.7.10",
                "minecraft":"1.7.10"}"#,
        )
        .unwrap();
        assert_eq!(launch.class_path.len(), 2, "a jar named twice is on the path once");
        let args = game_args(&launch, Path::new("/g"));
        assert_eq!(&args[..2], ["--tweakClass", "cpw.mods.fml.common.launcher.FMLTweaker"]);
        assert!(args.windows(2).any(|w| w == ["--gameDir", "/g"]));
    }
}
