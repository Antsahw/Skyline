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
        // Nothing stands anywhere yet (an item's picture that draws a machine asks what is around it).
        if method == "blockState" {
            return Ok(vec![Value::Null]);
        }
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
        connect_timeout: Duration::from_secs(300),
        read_timeout: Some(config.timeout),
        log: config.log.clone(),
        gives_up: None,
        env: Vec::new(),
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
        extra: None,
        extra_ns: Default::default(),
        extra_commands: Default::default(),
        hint: None,
        split: None,
        menu_extra: false,
        overlay_extra: false,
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
    /// The second runtime, when Fabric's and NeoForge's mods run together ([`Runtime121::join`]):
    /// the commands go to the one that owns what they name (`route`).
    extra: Option<Box<Runtime121>>,
    /// The namespaces of the second runtime's mods.
    extra_ns: std::collections::HashSet<String>,
    /// The commands only the second runtime has.
    extra_commands: std::collections::HashSet<String>,
    /// A namespace the next call is for (`for_namespace`), when its arguments don't name it.
    hint: Option<bool>,
    /// For the next call about positions: which of them are the second runtime's blocks ([`Self::split_by`]).
    split: Option<Vec<bool>>,
    /// Which runtime opened the menu a player has open (its clicks and frames go there).
    menu_extra: bool,
    /// What lies beside Horizon's inventory (a recipe viewer's list) is the second runtime's.
    overlay_extra: bool,
}

/// Where a runtime counts its entities' ids from (`Entities121.FIRST_ID`).
pub const FIRST_ENTITY: i32 = 0x7d00_0000;
/// An entity's id in the second runtime is its own plus this, so two runtimes' ids never meet: 16 million each, below the
/// 26.3 bridge's (`java_entities`). (A busy pack makes tens of thousands within minutes: each item dropped is one.)
pub const ENTITY_OFFSET: i32 = 1 << 24;
/// A structure start's handle in the second runtime has this bit set.
const HANDLE_EXTRA: i64 = 1 << 62;

impl Runtime121 {
    /// A runtime over the child NeoForge's game started (`neoforge121`).
    pub(crate) fn over_neoforge(inner: Runtime120) -> Runtime121 {
        Runtime121 {
            inner,
            states: None,
            neoforge: true,
            extra: None,
            extra_ns: Default::default(),
            extra_commands: Default::default(),
            hint: None,
            split: None,
            menu_extra: false,
            overlay_extra: false,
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
        let values = self.dispatch(command, args, &mut handler)?;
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

    /// The game tests the mods bring whose name has `only` in it, run in the standalone mirror
    /// (`GameTests121`): a line each, `PASS name` or `FAIL name: why`.
    pub fn game_tests(&mut self, only: &str) -> Result<Vec<String>, String> {
        let answers = self.call_answers("gameTests", &[Value::Str(only.to_owned())])?;
        match answers.first() {
            Some(Value::Str(lines)) => Ok(lines.lines().map(str::to_owned).collect()),
            other => Err(format!("gameTests: answer 0 is {other:?}")),
        }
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
            Value::Bool(false),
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
        self.dispatch(command, args, &mut handler)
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
        self.dispatch(command, args, handler)
    }

    /// Says goodbye and waits for the process to end.
    pub fn stop(self) {
        if let Some(extra) = self.extra {
            extra.stop();
        }
        self.inner.stop();
    }

    /// Fabric's runtime and NeoForge's side by side: `other` runs the mods whose namespaces are
    /// `namespaces`, this one the rest. Calls go to the runtime that owns what they name, answers
    /// that list things are merged, and a tick runs in both.
    pub fn join(mut self, other: Runtime121, namespaces: std::collections::HashSet<String>) -> Runtime121 {
        let mut other = other;
        let names = |runtime: &mut Runtime121| -> std::collections::HashSet<String> {
            match runtime.call_answers("commandNames", &[]).ok().as_deref() {
                Some([Value::Str(names)]) => names.split_whitespace().map(str::to_owned).collect(),
                _ => Default::default(),
            }
        };
        let mine = names(&mut self);
        self.extra_commands = names(&mut other).difference(&mine).cloned().collect();
        self.extra = Some(Box::new(other));
        self.extra_ns = namespaces;
        self
    }

    /// Whether a second runtime runs beside this one.
    pub fn is_joined(&self) -> bool {
        self.extra.is_some()
    }

    /// The next call is for `id` ("namespace:name") when its arguments don't name it (a click's
    /// clicked block, a tick of block entities): the runtime of that namespace gets it.
    pub fn for_id(&mut self, id: &str) {
        if self.extra.is_some() {
            self.hint = id.split_once(':').map(|(ns, _)| self.extra_ns.contains(ns));
        }
    }

    /// The blocks at the positions of the next call, by name: each of two runtimes is asked of its own alone. (Both were
    /// asked of all: the second read every machine of the first's, each tick, to find it knows none of them.)
    pub fn split_by<'a>(&mut self, blocks: impl Iterator<Item = &'a str>) {
        if self.extra.is_some() {
            self.split = Some(blocks.map(|id| id.split_once(':').is_some_and(|(ns, _)| self.extra_ns.contains(ns))).collect());
        }
    }

    /// `args` of a call about positions (the second of them), those of the second runtime's blocks alone or those of
    /// the first's; `None` when there are none.
    fn part(args: &[Value], split: &[bool], extra: bool) -> Option<Vec<Value>> {
        split.contains(&extra).then(|| {
            (args.iter().enumerate())
                .map(|(i, a)| match a {
                    Value::I32s(at) if i == 1 && at.len() == split.len() * 3 => Value::I32s(
                        (at.as_chunks::<3>().0.iter().zip(split)).filter(|(_, e)| **e == extra).flat_map(|(at, _)| *at).collect(),
                    ),
                    other => other.clone(),
                })
                .collect()
        })
    }

    /// Whether the call goes to the second runtime: the hint, else the first string argument that
    /// names a namespace of its mods.
    fn owner_is_extra(&mut self, args: &[Value]) -> bool {
        if let Some(hint) = self.hint.take() {
            return hint;
        }
        args.iter().any(|a| match a {
            Value::Str(s) => self.names_extra(s),
            Value::Strs(all) => all.iter().any(|s| self.names_extra(s)),
            _ => false,
        })
    }

    fn names_extra(&self, text: &str) -> bool {
        // "ns:name", "ns:name[property=..]" or SNBT carrying `"ns:name"`.
        let text = text.trim_start_matches(|c: char| c == '"' || c == '#');
        text.split_once(':')
            .is_some_and(|(ns, _)| self.extra_ns.contains(ns))
            || (text.contains('{') && self.extra_ns.iter().any(|ns| text.contains(&format!("\"{ns}:"))))
    }

    /// Runs a command: in the one runtime, or, with two, where `OWNED` and `MENU` say and, for
    /// the rest, in both with the answers merged.
    fn dispatch(
        &mut self,
        command: &str,
        args: &[Value],
        handler: &mut dyn Handler,
    ) -> Result<Vec<Value>, String> {
        if self.extra.is_none() {
            return self.inner.call_values(command, args, handler);
        }
        if let Some(split) = self.split.take() {
            let mut answer: Option<Vec<Value>> = None;
            for extra in [false, true] {
                let Some(args) = Self::part(args, &split, extra) else {
                    continue;
                };
                let theirs = self.run_in(extra, command, &args, handler)?;
                answer = Some(match answer {
                    Some(first) => merge_answers(command, first, theirs),
                    None => theirs,
                });
            }
            return match answer {
                Some(answer) => Ok(answer),
                None => self.inner.call_values(command, args, handler),
            };
        }
        // An entity's id in the second runtime carries `ENTITY_OFFSET`; a structure handle `HANDLE_EXTRA`.
        let mut args = args.to_vec();
        let mut hint = None;
        if command == "entityAction" {
            if let Some(Value::I32(id)) = args.get_mut(3) {
                if *id >= FIRST_ENTITY + ENTITY_OFFSET {
                    *id -= ENTITY_OFFSET;
                    hint = Some(true);
                } else {
                    hint = Some(false);
                }
            }
        }
        if command == "structurePlace" {
            if let Some(Value::I64(handle)) = args.get_mut(1) {
                hint = Some(*handle & HANDLE_EXTRA != 0);
                *handle &= !HANDLE_EXTRA;
            }
        }
        if hint.is_some() {
            self.hint = hint;
        }
        if command == "command" {
            if let Some(Value::Str(line)) = args.last() {
                let word = line.trim_start_matches('/').split_whitespace().next().unwrap_or("");
                // Vanilla's, for entities of a type the second's mods have (`/kill @e[type=naturalist:bear]`).
                let theirs = line.split("type=").skip(1).any(|kind| self.names_extra(kind));
                self.hint = Some(self.extra_commands.contains(word) || theirs);
            }
        }
        if command == "commandTree" {
            let names = match args.first() {
                Some(Value::Str(names)) => names.clone(),
                _ => String::new(),
            };
            let (theirs, mine): (Vec<&str>, Vec<&str>) =
                names.split_whitespace().partition(|n| self.extra_commands.contains(*n));
            let first = self.inner.call_values(command, &[Value::Str(mine.join(" "))], handler)?;
            let second = match self.extra.as_mut() {
                Some(extra) => extra.dispatch_alone(command, &[Value::Str(theirs.join(" "))], handler)?,
                None => Vec::new(),
            };
            return Ok(merge_answers(command, first, second));
        }
        if command == "loadEntities" {
            return self.load_entities_split(&args, handler);
        }
        // A roll's items (a mob's drops) pass through both runtimes' mods in turn, the first's
        // answer the second's items.
        if command == "modifyLoot" || command == "mobDied" {
            self.hint = None;
            let first = self.inner.call_values(command, &args, handler)?;
            let Some(extra) = self.extra.as_mut() else {
                return Ok(first);
            };
            let mut args = args.clone();
            if let (Some(last), Some(Value::Strs(items))) = (args.last_mut(), first.first()) {
                *last = Value::Strs(items.clone());
            }
            return extra.dispatch_alone(command, &args, handler);
        }
        // An event: the first runtime's changes are what the second hears (a damage amount
        // lowered by one mod and halved by another), and the answers merge.
        if command == "event" {
            self.hint = None;
            let first = self.inner.call_values(command, &args, handler)?;
            let Some(extra) = self.extra.as_mut() else {
                return Ok(first);
            };
            let mut args = args.clone();
            let changed = first.first().and_then(Value::as_str).unwrap_or("{}").to_owned();
            if let (Some(Value::Str(json)), Ok(serde_json::Value::Object(changes))) =
                (args.last_mut(), serde_json::from_str::<serde_json::Value>(&changed))
            {
                if let Ok(serde_json::Value::Object(mut input)) = serde_json::from_str::<serde_json::Value>(json) {
                    for (k, v) in changes {
                        if k != "cancel" {
                            input.insert(k, v);
                        }
                    }
                    *json = serde_json::Value::Object(input).to_string();
                }
            }
            let second = extra.dispatch_alone(command, &args, handler)?;
            let second = second.first().and_then(Value::as_str).unwrap_or("{}").to_owned();
            return Ok(vec![Value::Str(chain_event_answers(&changed, &second))]);
        }
        // A click, the wheel: the first runtime whose mods take it ends it.
        if command == "clientInput" {
            self.hint = None;
            let first = self.inner.call_values(command, &args, handler)?;
            return match self.extra.as_mut() {
                Some(extra) if first.first() != Some(&Value::Bool(true)) => extra.dispatch_alone(command, &args, handler),
                _ => Ok(first),
            };
        }
        // A vanilla block broken: both runtimes' mods hear it (a vein miner in either).
        if command == "afterBreak"
            && self.hint.is_none()
            && args.iter().any(|a| matches!(a, Value::Str(s) if s.starts_with("minecraft:")))
        {
            let first = self.inner.call_values(command, &args, handler)?;
            let second = match self.extra.as_mut() {
                Some(extra) => extra.dispatch_alone(command, &args, handler)?,
                None => Vec::new(),
            };
            return Ok(merge_answers(command, first, second));
        }
        // Beside Horizon's inventory: the first runtime whose mods draw anything there has its input too.
        if command == "overlayFrame" {
            let first = self.inner.call_values(command, &args, handler)?;
            self.overlay_extra = false;
            let empty = |a: &[Value]| a.first().and_then(Value::as_str).is_none_or(|f| f.is_empty() || f == "[]");
            if let (true, Some(extra)) = (empty(&first), self.extra.as_mut()) {
                let second = extra.dispatch_alone(command, &args, handler)?;
                self.overlay_extra = !empty(&second);
                return Ok(second);
            }
            return Ok(first);
        }
        if command == "overlayInput" {
            return self.run_in(self.overlay_extra, command, &args, handler);
        }
        if MENU.contains(&command) {
            let extra = self.hint.take().unwrap_or(self.menu_extra);
            return self.run_in(extra, command, &args, handler);
        }
        if OWNED.contains(&command) {
            let extra = self.owner_is_extra(&args);
            let mut answer = self.run_in(extra, command, &args, handler)?;
            if command == "useBlock" {
                // The menu it opened is this runtime's.
                if matches!(answer.get(3), Some(Value::Str(menu)) if !menu.is_empty()) {
                    self.menu_extra = extra;
                }
            }
            if extra {
                match (command, answer.first_mut()) {
                    ("spawnEntity", Some(Value::I32(id))) if *id >= 0 => *id += ENTITY_OFFSET,
                    ("structureStart", Some(Value::I64(handle))) if *handle != 0 => *handle |= HANDLE_EXTRA,
                    _ => {}
                }
            }
            return Ok(answer);
        }
        self.hint = None;
        // Both runtimes' entities, the second's by the ids Horizon knows them by.
        if command == "renderEntities" || command == "renderEntitiesBin" {
            let first = self.inner.call_values(command, &args, handler)?;
            let second = match self.extra.as_mut() {
                Some(extra) => extra.dispatch_alone(command, &args, handler)?,
                None => Vec::new(),
            };
            return Ok(match (first.into_iter().next(), second.into_iter().next()) {
                (Some(Value::Bytes(mut looks)), Some(Value::Bytes(theirs))) => {
                    looks.extend(looks_offset(theirs));
                    vec![Value::Bytes(looks)]
                }
                (Some(Value::Str(looks)), Some(Value::Str(theirs))) => vec![Value::Str(json_looks_joined(&looks, &theirs))],
                (Some(first), _) => vec![first],
                (None, second) => second.into_iter().collect(),
            });
        }
        let first = self.inner.call_values(command, &args, handler)?;
        let mut second = match self.extra.as_mut() {
            Some(extra) => extra.dispatch_alone(command, &args, handler)?,
            None => Vec::new(),
        };
        if command == "tickEntities" {
            if let Some(Value::F64s(numbers)) = second.first_mut() {
                for entity in numbers.chunks_exact_mut(11) {
                    entity[0] += f64::from(ENTITY_OFFSET);
                }
            }
            let riding = |answer: &[Value]| -> serde_json::Map<String, serde_json::Value> {
                answer
                    .get(3)
                    .and_then(Value::as_str)
                    .and_then(|json| serde_json::from_str(json).ok())
                    .unwrap_or_default()
            };
            let solids = [&first, &second].map(|answer| match answer.get(4) {
                Some(Value::F64s(boxes)) => boxes.clone(),
                _ => Vec::new(),
            });
            let mut all = riding(&first);
            for (player, mut ride) in riding(&second) {
                if let Some(id) = ride.get("id").and_then(serde_json::Value::as_i64) {
                    ride["id"] = (id + i64::from(ENTITY_OFFSET)).into();
                }
                all.insert(player, ride);
            }
            let mut answer = merge_answers(command, first.into_iter().take(3).collect(), second.into_iter().take(3).collect());
            answer.push(Value::Str(serde_json::Value::Object(all).to_string()));
            answer.push(Value::F64s(
                solids
                    .into_iter()
                    .flatten()
                    .collect(),
            ));
            return Ok(answer);
        }
        if command == "openedScreens" {
            if second.first().and_then(Value::as_str).is_some_and(|s| !s.is_empty()) {
                self.menu_extra = true;
            } else if first.first().and_then(Value::as_str).is_some_and(|s| !s.is_empty()) {
                self.menu_extra = false;
            }
        }
        Ok(merge_answers(command, first, second))
    }

    /// The call in the second runtime alone (it has no second of its own).
    fn dispatch_alone(
        &mut self,
        command: &str,
        args: &[Value],
        handler: &mut dyn Handler,
    ) -> Result<Vec<Value>, String> {
        self.inner.call_values(command, args, handler)
    }

    fn run_in(
        &mut self,
        extra: bool,
        command: &str,
        args: &[Value],
        handler: &mut dyn Handler,
    ) -> Result<Vec<Value>, String> {
        match self.extra.as_mut() {
            Some(other) if extra => other.dispatch_alone(command, args, handler),
            _ => self.inner.call_values(command, args, handler),
        }
    }

    /// Saved entities back, each to the runtime of its type's namespace.
    fn load_entities_split(&mut self, args: &[Value], handler: &mut dyn Handler) -> Result<Vec<Value>, String> {
        let (Some(dimension), Some(Value::Strs(saved))) = (args.first().cloned(), args.get(1)) else {
            return self.inner.call_values("loadEntities", args, handler);
        };
        let (mine, theirs): (Vec<String>, Vec<String>) = saved.iter().cloned().partition(|s| !self.names_extra(s));
        let mut total = 0;
        for (extra, part) in [(false, mine), (true, theirs)] {
            if part.is_empty() {
                continue;
            }
            let answer = self.run_in(extra, "loadEntities", &[dimension.clone(), Value::Strs(part)], handler)?;
            if let Some(Value::I32(n)) = answer.first() {
                total += n;
            }
        }
        Ok(vec![Value::I32(total)])
    }
}

/// The commands that act on one thing, in the runtime that owns it.
const OWNED: &[&str] = &[
    "useBlock", "breakBlock", "beforeBreak", "afterBreak", "explodeBlock", "spawnEntity", "summon",
    "entityAction", "renderBlock", "receivePacket", "clientPacket", "entityAt",
    "setSlot", "hopperInsert", "hopperExtract", "placeFeature", "placementChunk", "structureStart",
    "structurePlace", "spawnNatural", "spawnGenerated", "dropItem", "blockAt", "place", "command",
    "removed", "useItem", "useHeld", "tooltipHeld", "lastsOn",
];

/// The commands about the menu a player has open: the runtime that opened it.
const MENU: &[&str] = &["menuClick", "screenFrame", "screenInput", "screenProbe"];

/// `renderEntitiesBin`'s answer (per entity: id i32, length i32, its meshes) of the second runtime, its ids as Horizon has them.
fn looks_offset(mut looks: Vec<u8>) -> Vec<u8> {
    let mut at = 0;
    while let Some(head) = looks.get(at..at + 8) {
        let id = i32::from_le_bytes([head[0], head[1], head[2], head[3]]) + ENTITY_OFFSET;
        let len = u32::from_le_bytes([head[4], head[5], head[6], head[7]]) as usize;
        looks[at..at + 4].copy_from_slice(&id.to_le_bytes());
        // (A length of -1 is "as it was told last", with nothing after it.)
        at += 8 + if len == u32::MAX as usize { 0 } else { len };
    }
    looks
}

/// `renderEntities`' answers (`{id: [...]}`) of both, the second's ids as Horizon has them.
fn json_looks_joined(first: &str, second: &str) -> String {
    type Looks = serde_json::Map<String, serde_json::Value>;
    let mut all: Looks = serde_json::from_str(first).unwrap_or_default();
    let theirs: Looks = serde_json::from_str(second).unwrap_or_default();
    for (id, look) in theirs {
        if let Ok(id) = id.parse::<i32>() {
            all.insert((id + ENTITY_OFFSET).to_string(), look);
        }
    }
    serde_json::Value::Object(all).to_string()
}

#[cfg(test)]
mod looks_tests {
    use super::*;

    #[test]
    fn those_after_one_that_looks_as_before_get_their_ids_too() {
        let entry = |id: i32, len: i32, look: &[u8]| [&id.to_le_bytes()[..], &len.to_le_bytes(), look].concat();
        let answer = [entry(5, 2, &[1, 2]), entry(6, -1, &[]), entry(7, 1, &[3])].concat();
        let wanted = [
            entry(5 + ENTITY_OFFSET, 2, &[1, 2]),
            entry(6 + ENTITY_OFFSET, -1, &[]),
            entry(7 + ENTITY_OFFSET, 1, &[3]),
        ];
        assert_eq!(looks_offset(answer), wanted.concat());
    }

    #[test]
    fn each_entity_keeps_its_kind_beside_its_numbers() {
        let kinds = |all: &[&str]| Value::Strs(all.iter().map(|k| (*k).to_owned()).collect());
        let joined = merge_answers(
            "tickEntities",
            vec![Value::F64s(vec![1.0]), kinds(&["a:crab"]), kinds(&["creature"])],
            vec![Value::F64s(vec![2.0, 3.0]), kinds(&["b:bear", "b:bear"]), kinds(&["creature", "creature"])],
        );
        assert_eq!(joined, vec![Value::F64s(vec![1.0, 2.0, 3.0]), kinds(&["a:crab", "b:bear", "b:bear"]), kinds(&["creature"; 3])]);
    }

    #[test]
    fn the_second_runtimes_looks_keep_their_meshes_under_ids_of_their_own() {
        let look = |id: i32, meshes: &[u8]| {
            let mut out = id.to_le_bytes().to_vec();
            out.extend((meshes.len() as u32).to_le_bytes());
            out.extend(meshes);
            out
        };
        let mut theirs = look(FIRST_ENTITY + 3, b"pig");
        theirs.extend(look(FIRST_ENTITY + 4, b""));
        let mut wanted = look(0x7e00_0003, b"pig");
        wanted.extend(look(0x7e00_0004, b""));
        assert_eq!(looks_offset(theirs), wanted);
        let json = json_looks_joined(r#"{"2097152000":[1]}"#, r#"{"2097152000":[2]}"#);
        assert_eq!(
            serde_json::from_str::<serde_json::Value>(&json).unwrap(),
            serde_json::json!({"2097152000": [1], "2113929216": [2]})
        );
    }
}

/// Two runtimes' answers to one command as one: lists joined (a name once), counts added,
/// JSON merged.
fn merge_answers(command: &str, first: Vec<Value>, second: Vec<Value>) -> Vec<Value> {
    let mut second = second.into_iter();
    let mut out: Vec<Value> = first
        .into_iter()
        .map(|a| match second.next() {
            Some(b) => merge_value(command, a, b),
            None => a,
        })
        .collect();
    out.extend(second);
    out
}

fn merge_value(command: &str, a: Value, b: Value) -> Value {
    match (a, b) {
        (Value::I32(a), Value::I32(b)) => Value::I32(a + b),
        (Value::I64(a), Value::I64(b)) => Value::I64(a + b),
        (Value::Bool(a), Value::Bool(b)) => Value::Bool(a || b),
        // One for each entity, beside their numbers: every one of them stays.
        (Value::Strs(mut a), Value::Strs(b)) if command == "tickEntities" => {
            a.extend(b);
            Value::Strs(a)
        }
        (Value::Strs(mut a), Value::Strs(b)) => {
            // Lists of every block state (138,000 of a big pack's): looked up, not gone through for each.
            let known: std::collections::HashSet<String> = a.iter().cloned().collect();
            let mut new = std::collections::HashSet::new();
            a.extend(b.into_iter().filter(|s| !known.contains(s) && new.insert(s.clone())));
            Value::Strs(a)
        }
        // The redstone of the same positions, asked of both runtimes: each gives its own
        // blocks' and nothing for the other's.
        (Value::I32s(a), Value::I32s(b)) if command == "blockSignals" && a.len() == b.len() => {
            Value::I32s(a.into_iter().zip(b).map(|(a, b)| a.max(b)).collect())
        }
        (Value::I32s(mut a), Value::I32s(b)) => {
            a.extend(b);
            Value::I32s(a)
        }
        (Value::F64s(mut a), Value::F64s(b)) => {
            a.extend(b);
            Value::F64s(a)
        }
        (Value::Str(a), Value::Str(b)) => Value::Str(merge_text(command, a, b)),
        (Value::Null, b) => b,
        (a, _) => a,
    }
}

fn merge_text(command: &str, a: String, b: String) -> String {
    if b.trim().is_empty() {
        return a;
    }
    if a.trim().is_empty() {
        return b;
    }
    let (ja, jb) = (serde_json::from_str::<serde_json::Value>(&a), serde_json::from_str::<serde_json::Value>(&b));
    if let (Ok(mut ja), Ok(jb)) = (ja, jb) {
        merge_json(&mut ja, jb);
        return ja.to_string();
    }
    match command {
        // Words: each once.
        "commandNames" => {
            let mut words: Vec<&str> = a.split_whitespace().collect();
            for w in b.split_whitespace() {
                if !words.contains(&w) {
                    words.push(w);
                }
            }
            words.join(" ")
        }
        "openedScreens" => format!("{a},{b}"),
        // A line each.
        "renderBlockEntities" => format!("{}\n{b}", a.trim_end_matches('\n')),
        "takeEvents" => format!("{a}\n{b}"),
        // `facts` and the like: the namespaces, each once.
        "facts" => {
            let mut parts: Vec<&str> = a.split(',').filter(|s| !s.is_empty()).collect();
            for p in b.split(',').filter(|s| !s.is_empty()) {
                if !parts.contains(&p) {
                    parts.push(p);
                }
            }
            parts.join(",")
        }
        // A count or a flag: the first runtime's unless it said nothing.
        _ => a,
    }
}

/// An event's two answers, the second told after the first's changes: the second's values
/// stand, and either's cancel cancels.
fn chain_event_answers(first: &str, second: &str) -> String {
    let parse = |s: &str| match serde_json::from_str::<serde_json::Value>(s) {
        Ok(serde_json::Value::Object(map)) => map,
        _ => serde_json::Map::new(),
    };
    let (mut out, second) = (parse(first), parse(second));
    let canceled = out.get("cancel").and_then(serde_json::Value::as_bool).unwrap_or(false)
        || second.get("cancel").and_then(serde_json::Value::as_bool).unwrap_or(false);
    out.extend(second);
    if canceled {
        out.insert("cancel".to_owned(), serde_json::Value::Bool(true));
    }
    serde_json::Value::Object(out).to_string()
}

fn merge_json(a: &mut serde_json::Value, b: serde_json::Value) {
    use serde_json::Value as J;
    match (a, b) {
        (J::Object(a), J::Object(b)) => {
            for (key, value) in b {
                match a.get_mut(&key) {
                    Some(existing) => merge_json(existing, value),
                    None => {
                        a.insert(key, value);
                    }
                }
            }
        }
        (J::Array(a), J::Array(b)) => a.extend(b),
        _ => {}
    }
}

#[cfg(test)]
mod tests {
    use super::choose_java;

    #[test]
    fn an_events_second_answer_stands_and_either_cancel_cancels() {
        let out: serde_json::Value =
            serde_json::from_str(&super::chain_event_answers(r#"{"cancel":true,"amount":3.0}"#, r#"{"amount":1.5}"#)).unwrap();
        assert_eq!(out["amount"], 1.5);
        assert_eq!(out["cancel"], true);
    }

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

#[cfg(test)]
mod routing_tests {
    use super::{merge_answers, merge_text};
    use crate::wire::Value;

    #[test]
    fn counts_add_and_lists_join_once() {
        let a = vec![Value::I32(2), Value::Strs(vec!["a:x".into(), "b:y".into()])];
        let b = vec![Value::I32(3), Value::Strs(vec!["b:y".into(), "c:z".into()])];
        assert_eq!(
            merge_answers("tickBlocks", a, b),
            vec![Value::I32(5), Value::Strs(vec!["a:x".into(), "b:y".into(), "c:z".into()])]
        );
    }

    #[test]
    fn json_objects_merge_and_arrays_join() {
        assert_eq!(merge_text("fluidLooks", r#"{"a":1}"#.into(), r#"{"b":2}"#.into()), r#"{"a":1,"b":2}"#);
        assert_eq!(merge_text("hud", r#"[{"op":1}]"#.into(), r#"[{"op":1}]"#.into()), r#"[{"op":1},{"op":1}]"#);
        assert_eq!(merge_text("hud", "[]".into(), "[3]".into()), "[3]");
    }

    #[test]
    fn command_names_come_once() {
        assert_eq!(merge_text("commandNames", "give tp".into(), "tp create".into()), "give tp create");
    }
}
