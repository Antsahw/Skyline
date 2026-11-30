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

/// The Java major the pins ask for (`research-lock.json`, `fabric121`.`java_major`): the child
/// runs on it when it can, as the 26.3 side does.
pub const PREFERRED_JAVA: i64 = 25;

/// The oldest Java 1.21.1 runs on.
pub const MINIMUM_JAVA: i64 = 21;

/// Which of `majors` to run: [`PREFERRED_JAVA`] if there is one; else the newest below it (but
/// not below [`MINIMUM_JAVA`]); else the oldest above it (a newer Java may still run the game).
pub fn choose_java(majors: &[i64]) -> Option<i64> {
    if majors.contains(&PREFERRED_JAVA) {
        return Some(PREFERRED_JAVA);
    }
    let below = majors
        .iter()
        .copied()
        .filter(|m| (MINIMUM_JAVA..PREFERRED_JAVA).contains(m))
        .max();
    below.or_else(|| majors.iter().copied().filter(|m| *m > PREFERRED_JAVA).min())
}

/// The Java for the 1.21.1 child: an explicit choice first (`HORIZON_121_JAVA`, a `java`
/// executable; `HORIZON_JAVA_HOME`, `JAVA_HOME`: a home), else the best JDK found under the usual
/// places ([`choose_java`]: 25 if there is one, then the newest of 21-24), else
/// [`find_java`]'s answer, which [`start`] refuses when it is older than 21.
pub fn java() -> std::path::PathBuf {
    let exe = if cfg!(windows) { "java.exe" } else { "java" };
    if let Some(java) = std::env::var_os("HORIZON_121_JAVA").map(std::path::PathBuf::from)
        && java.exists()
    {
        return java;
    }
    for var in ["HORIZON_JAVA_HOME", "JAVA_HOME"] {
        if let Some(home) = std::env::var_os(var) {
            let java = std::path::PathBuf::from(home).join("bin").join(exe);
            if java.exists() {
                return java;
            }
        }
    }
    let mut roots = vec![std::path::PathBuf::from("/usr/lib/jvm")];
    if let Some(home) = std::env::var_os("HOME").map(std::path::PathBuf::from) {
        roots.push(home.join(".sdkman/candidates/java"));
        roots.push(home.join(".jdks"));
    }
    let mut found: Vec<(i64, std::path::PathBuf)> = Vec::new();
    for root in roots {
        for entry in std::fs::read_dir(&root).into_iter().flatten().flatten() {
            let java = entry.path().join("bin").join(exe);
            if let Some(major) = java.exists().then(|| java_major(&java)).flatten() {
                found.push((major, java));
            }
        }
    }
    let majors: Vec<i64> = found.iter().map(|(m, _)| *m).collect();
    if let Some(best) = choose_java(&majors)
        && let Some((_, java)) = found.into_iter().find(|(m, _)| *m == best)
    {
        return java;
    }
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
        gives_up: None,
    };
    let child = child::spawn(&child_config)?;
    let mut runtime = Runtime121 {
        inner: Runtime120 {
            child,
            log: config.log.clone(),
            loader: Loader::Fabric,
        },
        states: None,
        neoforge: false,
    };
    let report = runtime.call("start")?;
    Ok((runtime, report))
}

/// A running 1.21.1 runtime.
pub struct Runtime121 {
    inner: Runtime120,
    pub(crate) states: Option<crate::states121::States121>,
    /// Whether the game is NeoForge's (`neoforge121`), not Fabric's.
    pub(crate) neoforge: bool,
}

impl Runtime121 {
    /// A runtime over the child NeoForge's game started (`neoforge121`).
    pub(crate) fn over_neoforge(inner: Runtime120) -> Runtime121 {
        Runtime121 {
            inner,
            states: None,
            neoforge: true,
        }
    }

    /// Whether the game is NeoForge's, not Fabric's.
    pub fn is_neoforge(&self) -> bool {
        self.neoforge
    }

    /// The block states Horizon has: what the mods write is converted to them from now on.
    pub fn set_states(&mut self, states: crate::states121::States121) {
        self.states = Some(states);
    }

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

    /// The 1.21.1 world as Horizon's, with no Horizon behind it (tests): its level keeps its own
    /// blocks.
    pub fn mirror_standalone(&mut self) -> Result<(), String> {
        self.call("standalone").map(|_| ())
    }

    /// The block at a position of a mirror level, as its state's name.
    pub fn block_at(&mut self, dimension: &str, at: [i32; 3]) -> Result<String, String> {
        self.call_with(
            "blockAt",
            &[
                Value::Str(dimension.into()),
                Value::I32(at[0]),
                Value::I32(at[1]),
                Value::I32(at[2]),
            ],
        )
    }

    /// Places a block state by name through the level's own `setBlock`, as a mod's code does;
    /// whether it changed.
    pub fn place(&mut self, dimension: &str, at: [i32; 3], state: &str) -> Result<bool, String> {
        self.call_with(
            "place",
            &[
                Value::Str(dimension.into()),
                Value::I32(at[0]),
                Value::I32(at[1]),
                Value::I32(at[2]),
                Value::Str(state.into()),
            ],
        )
        .map(|answer| answer == "true")
    }

    /// The block entity at a position as NBT text (empty for none).
    pub fn entity_at(&mut self, dimension: &str, at: [i32; 3]) -> Result<String, String> {
        self.call_with(
            "entityAt",
            &[
                Value::Str(dimension.into()),
                Value::I32(at[0]),
                Value::I32(at[1]),
                Value::I32(at[2]),
            ],
        )
    }

    /// Puts a stack into a container block entity's slot with the game's own `setItem`.
    pub fn set_slot(
        &mut self,
        dimension: &str,
        at: [i32; 3],
        slot: i32,
        item: &str,
        count: i32,
    ) -> Result<bool, String> {
        self.call_with(
            "setSlot",
            &[
                Value::Str(dimension.into()),
                Value::I32(at[0]),
                Value::I32(at[1]),
                Value::I32(at[2]),
                Value::I32(slot),
                Value::Str(item.into()),
                Value::I32(count),
            ],
        )
        .map(|answer| answer == "true")
    }

    /// What a mirror level's server answers (registries and data from the data packs), as text.
    pub fn server_data(&mut self, dimension: &str) -> Result<String, String> {
        self.call_with("serverData", &[Value::Str(dimension.into())])
    }

    /// A player uses an item on a block of a mirror level, through the game's own game mode: the
    /// result (0 pass, 1 consumed, 2 consumed with a swing), the stack held afterwards, and the
    /// menu the click opened (its type and its title as JSON; empty when none).
    pub fn use_block(
        &mut self,
        dimension: &str,
        at: [i32; 3],
        item: &str,
        count: i32,
        creative: bool,
    ) -> Result<(i32, String, i32, String, String), String> {
        let mut handler = Phase1 {
            log: self.inner.log.clone(),
        };
        let args = [
            Value::Str("11111111-2222-3333-4444-555555555555".into()),
            Value::Str("Tester".into()),
            Value::Str(dimension.into()),
            Value::I32(at[0]),
            Value::I32(at[1]),
            Value::I32(at[2]),
            Value::I32(1),
            Value::F64(at[0] as f64 + 0.5),
            Value::F64(at[1] as f64 + 1.0),
            Value::F64(at[2] as f64 + 0.5),
            Value::I32(0),
            Value::Str(item.into()),
            Value::I32(count),
            Value::Bool(creative),
            Value::F64(at[0] as f64 + 0.5),
            Value::F64(at[1] as f64 + 1.0),
            Value::F64(at[2] as f64 + 2.5),
            Value::F64(0.0),
            Value::F64(0.0),
        ];
        let values = self.inner.call_values("useBlock", &args, &mut handler)?;
        match values.as_slice() {
            [
                Value::I32(code),
                Value::Str(item),
                Value::I32(count),
                Value::Str(menu),
                Value::Str(title),
            ] => Ok((*code, item.clone(), *count, menu.clone(), title.clone())),
            other => Err(format!("useBlock: unexpected answer {other:?}")),
        }
    }

    /// One tick of the block entities at `positions` of a mirror level, with their blocks' own
    /// tickers; how many were ticked.
    pub fn tick_block_entities(
        &mut self,
        dimension: &str,
        positions: &[[i32; 3]],
    ) -> Result<i32, String> {
        let mut handler = Phase1 {
            log: self.inner.log.clone(),
        };
        let flat: Vec<i32> = positions.iter().flatten().copied().collect();
        let args = [Value::Str(dimension.into()), Value::I32s(flat)];
        let values = self
            .inner
            .call_values("tickBlockEntities", &args, &mut handler)?;
        match values.as_slice() {
            [Value::I32(n)] => Ok(*n),
            other => Err(format!("tickBlockEntities: unexpected answer {other:?}")),
        }
    }

    /// Block ticks at `positions` of a mirror level: `random` false runs the scheduled tick a
    /// block asked for, true the random tick; how many ran.
    pub fn tick_blocks(
        &mut self,
        dimension: &str,
        positions: &[[i32; 3]],
        random: bool,
    ) -> Result<i32, String> {
        let mut handler = Phase1 {
            log: self.inner.log.clone(),
        };
        let flat: Vec<i32> = positions.iter().flatten().copied().collect();
        let args = [
            Value::Str(dimension.into()),
            Value::I32s(flat),
            Value::I32(random as i32),
        ];
        let values = self.inner.call_values("tickBlocks", &args, &mut handler)?;
        match values.as_slice() {
            [Value::I32(n)] => Ok(*n),
            other => Err(format!("tickBlocks: unexpected answer {other:?}")),
        }
    }

    /// A click in the menu the test player has open (the game's own `clicked`): `kind` is the
    /// ClickType's number (0 pick up, 1 quick move, ...). The menu's slots after it, as
    /// `id x count` joined by commas (empty slots empty); empty when no menu is open.
    pub fn menu_click(&mut self, slot: i32, button: i32, kind: i32) -> Result<String, String> {
        self.call_with(
            "menuClick",
            &[
                Value::Str("11111111-2222-3333-4444-555555555555".into()),
                Value::I32(slot),
                Value::I32(button),
                Value::I32(kind),
            ],
        )
    }

    /// A standalone mirror's events since the last call (what Horizon would be told to do),
    /// one per line.
    pub fn take_events(&mut self) -> Result<String, String> {
        self.call("takeEvents")
    }

    /// A stack dropped into a mirror level through its `addFreshEntity`, as a mod's code does.
    pub fn drop_item(
        &mut self,
        dimension: &str,
        at: [f64; 3],
        item: &str,
        count: i32,
    ) -> Result<bool, String> {
        self.call_with(
            "dropItem",
            &[
                Value::Str(dimension.into()),
                Value::F64(at[0]),
                Value::F64(at[1]),
                Value::F64(at[2]),
                Value::Str(item.into()),
                Value::I32(count),
            ],
        )
        .map(|answer| answer == "true")
    }

    /// A command whose answers are all its values (no world behind it).
    pub fn call_answers(&mut self, command: &str, args: &[Value]) -> Result<Vec<Value>, String> {
        let mut handler = Phase1 {
            log: self.inner.log.clone(),
        };
        self.inner.call_values(command, args, &mut handler)
    }

    pub(crate) fn log(&self) -> Log {
        self.inner.log.clone()
    }

    /// A command with Horizon's own handler answering the runtime's calls and taking its events
    /// (the mirror's: [`crate::mirror121`]); the answer's values.
    pub(crate) fn call_values_with(
        &mut self,
        command: &str,
        args: &[Value],
        handler: &mut dyn Handler,
    ) -> Result<Vec<Value>, String> {
        self.inner.call_values(command, args, handler)
    }

    /// Says goodbye and waits for the process to end.
    pub fn stop(self) {
        self.inner.stop();
    }
}

#[cfg(test)]
mod tests {
    use super::choose_java;

    #[test]
    fn java_25_is_preferred_and_the_newest_of_21_to_24_is_next() {
        assert_eq!(choose_java(&[17, 21, 25]), Some(25));
        assert_eq!(choose_java(&[21, 25, 26]), Some(25));
        assert_eq!(choose_java(&[17, 21, 22]), Some(22));
        assert_eq!(choose_java(&[21]), Some(21));
        // Only newer than 25: the oldest of them; only older than 21: none.
        assert_eq!(choose_java(&[26, 27]), Some(26));
        assert_eq!(choose_java(&[8, 17]), None);
        assert_eq!(choose_java(&[]), None);
    }
}
