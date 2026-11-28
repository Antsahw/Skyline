//! Fabric 1.21.1 with unmodified mods, in a JVM of its own (milestone M1 of
//! `docs/java-bridge-121.md`): the same shape as [`crate::boot120`], one child per Minecraft
//! version. The child gets a Fabric launcher profile's class path for 1.21.1
//! (`tools/java_bridge/fetch120.py --runtime fabric121` wrote it to `launch.json`) and the
//! bridge's classes, `remote.Child` connects back, and `Boot121`
//! (`java/dev/horizonlab/bridge/r121/`) boots Fabric Loader's own Minecraft provider, the
//! registries, a headless client and every mod's entrypoints. [`start`] returns the running
//! runtime and its report.
//!
//! What the two versions share (the launch description, the arguments, finding Java) is
//! [`crate::boot120`]'s; only the runtime class, the child's name and the log prefix differ.
//! Mojang's files are fetched by the player's own machine and never committed or shipped.

use crate::boot120::{
    Fabric120, Loader, Runtime120, find_java, java_major, launch, new_java_options, runtime_args,
};
use crate::child::{self, Log};
use crate::peer::{Handler, Peer};
use crate::wire::Value;
use std::time::Duration;

/// The class `remote.Child` runs.
pub const RUNTIME: &str = "dev.horizonlab.bridge.r121.Boot121";

/// `fetch120.py --runtime fabric121`'s folder name under the cache, and the Minecraft version.
pub const MINECRAFT: &str = "1.21.1";

/// Horizon's side of the conversation in M1: the runtime's log lines; no world yet, so a call
/// into Horizon is refused (and fails only the mod code that made it).
struct Phase1 {
    log: Log,
}

impl Handler for Phase1 {
    fn call(&mut self, _: &mut Peer, method: &str, _: Vec<Value>) -> Result<Vec<Value>, String> {
        Err(format!(
            "Horizon has no {method} for 1.21.1 yet (M1: no world)"
        ))
    }

    fn event(&mut self, _: &mut Peer, method: &str, args: Vec<Value>) {
        if method == "log"
            && let Some(line) = args.first().and_then(Value::as_str)
        {
            (self.log)(&format!("[fabric-1.21.1] {line}"));
        }
    }
}

/// The Java for the 1.21.1 child: the same search as 1.20.1's, which must find Java 21 or newer
/// (1.21.1 asks for 21).
pub fn java() -> std::path::PathBuf {
    find_java()
}

/// Starts the 1.21.1 runtime and boots it. `config.install` is the 1.21.1 folder of the cache.
/// Returns the runtime and its report (JSON).
pub fn start(config: &Fabric120) -> Result<(Runtime121, String), String> {
    let launch = launch(&config.install)?;
    if let Some(major) = java_major(&config.java)
        && major < 21
    {
        return Err(format!(
            "{} is Java {major}: Minecraft 1.21.1 needs Java 21 or newer",
            config.java.display()
        ));
    }
    let mut class_path = vec![config.bridge.clone()];
    class_path.extend(launch.class_path.iter().cloned());
    let mut jvm_args = vec![format!("-Xmx{}", config.max_heap)];
    jvm_args.extend(new_java_options(java_major(&config.java)));
    jvm_args.extend(config.jvm_args.iter().cloned());
    let child_config = child::Config {
        name: "fabric-1.21.1".into(),
        java: config.java.clone(),
        jvm_args,
        class_path,
        runtime: RUNTIME.into(),
        main: None,
        runtime_args: runtime_args(config, &launch),
        dir: config.game_dir.clone(),
        tcp: false,
        connect_timeout: Duration::from_secs(60),
        read_timeout: Some(config.timeout),
        log: config.log.clone(),
    };
    let child = child::spawn(&child_config)?;
    let mut runtime = Runtime121 {
        inner: Runtime120 {
            child,
            log: config.log.clone(),
            loader: Loader::Fabric,
        },
    };
    let report = runtime.call("start")?;
    Ok((runtime, report))
}

/// A running 1.21.1 runtime.
pub struct Runtime121 {
    inner: Runtime120,
}

impl Runtime121 {
    /// Runs a command in the runtime (`start`, `report`, `ping`) and returns its answer.
    pub fn call(&mut self, command: &str) -> Result<String, String> {
        self.call_with(command, &[])
    }

    /// Writes the mods' content facts (the schema `horizon-port-pack`'s oracle reads) to `out`,
    /// with the platform jar's `Content121` (`tools/java_bridge/build121.sh`, in
    /// [`Fabric120::platform`]); returns the mods' namespaces, comma separated.
    pub fn facts(&mut self, out: &std::path::Path) -> Result<String, String> {
        self.call_with("facts", &[Value::Str(out.to_string_lossy().into_owned())])
    }

    /// A command with arguments.
    pub fn call_with(&mut self, command: &str, args: &[Value]) -> Result<String, String> {
        let mut handler = Phase1 {
            log: self.inner.log.clone(),
        };
        let values = self.inner.call_values(command, args, &mut handler)?;
        values
            .first()
            .and_then(Value::as_str)
            .map(str::to_string)
            .ok_or_else(|| format!("{command}: no text in the answer"))
    }

    /// Says goodbye and waits for the process to end.
    pub fn stop(self) {
        self.inner.stop();
    }
}
