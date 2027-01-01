//! How much memory each older version's runtime may use: by the number of mods before a first run, by what it needed
//! after, and more once it ran out.

use crate::child::{Log, machine_megabytes, megabytes};
use crate::trouble::{Why, why};
use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::Mutex;

/// What each runtime last started with (MB) and where more is noted; none when the player set it.
static SIZES: Mutex<Option<HashMap<String, (u64, PathBuf)>>> = Mutex::new(None);

/// What comes of a runtime that ran out of memory.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum More {
    /// Its next start gets more.
    Next,
    /// The player set how much it has.
    Players,
    /// The machine has no more for it.
    Most,
}

/// The heap for a first run of `jars` mods, as `-Xmx` writes it: 3 GB, and more from a hundred mods on (233 of
/// NeoForge 1.21.1 ran out of 3 GB and were fine with 6).
pub fn first(jars: usize) -> String {
    format!("{}M", 3072 + jars.saturating_sub(100) as u64 * 24)
}

/// The most a runtime gets: half of what the machine has beside the game (4 GB kept for it).
fn most() -> u64 {
    machine_megabytes().map_or(u64::MAX, |machine| (machine.saturating_sub(4096) / 2).max(1024))
}

/// The runtime's options with its `-Xmx` sized by need (docs/bridge-performance.md R2): three times the most live heap
/// it had in an earlier run (its memory watch, `Memory.java`, writes it to `<name>-heap-peak` in `dir`), at least
/// 1.5 GB; before a first run, as given. At least what it was raised to after running out ([`more`]). Never over
/// [`most`], nor under 1 GB. `HORIZON_RUNTIME_HEAP=4G` sets every runtime's instead; `HORIZON_RUNTIME_HEAP=given`
/// keeps the given. `HORIZON_RUNTIME_HEAP_FIRST=90M` (tests) is what one starts with until it ran out.
pub(crate) fn sized(given: &[String], dir: &Path, log: &Log, name: &str) -> Vec<String> {
    let mut sizes = SIZES.lock().unwrap_or_else(|e| e.into_inner());
    let sizes = sizes.get_or_insert_with(HashMap::new);
    sizes.remove(name);
    let mut args = given.to_vec();
    let Some(at) = args.iter().rposition(|a| a.starts_with("-Xmx")) else {
        return args;
    };
    let wanted = std::env::var("HORIZON_RUNTIME_HEAP").unwrap_or_default();
    if wanted.eq_ignore_ascii_case("given") {
        return args;
    }
    if megabytes(&wanted).is_some() {
        args[at] = format!("-Xmx{wanted}");
        return args;
    }
    let Some(given_mb) = megabytes(&args[at][4..]) else {
        return args;
    };
    let read = |file: &Path| std::fs::read_to_string(file).ok().and_then(|t| t.trim().parse::<u64>().ok()).filter(|&mb| mb > 0);
    let live = read(&peak_file(dir, name));
    let raised_file = dir.join(format!("{name}-heap-raised"));
    let raised = read(&raised_file);
    let mb = live.map_or(given_mb, |live| (live * 3).max(1536).div_ceil(256) * 256);
    let mut mb = mb.max(raised.unwrap_or(0)).min(most()).max(1024);
    let test = std::env::var("HORIZON_RUNTIME_HEAP_FIRST").ok().and_then(|v| megabytes(&v));
    if let (Some(test), None) = (test, raised) {
        mb = test;
    }
    sizes.insert(name.to_owned(), (mb, raised_file));
    if mb != given_mb {
        log(&format!(
            "{name}: heap {mb} MB (live heap last time: {}; HORIZON_RUNTIME_HEAP sets it)",
            live.map_or("unknown".to_owned(), |l| format!("{l} MB"))
        ));
        args[at] = format!("-Xmx{mb}M");
    }
    args
}

/// The file a runtime's memory watch writes its most live heap to.
pub(crate) fn peak_file(dir: &Path, name: &str) -> PathBuf {
    dir.join(format!("{name}-heap-peak"))
}

/// `name` ran out of memory: its next start gets twice as much, when there is that much.
pub fn more(name: &str) -> More {
    let mut sizes = SIZES.lock().unwrap_or_else(|e| e.into_inner());
    let Some((mb, file)) = sizes.as_mut().and_then(|s| s.get_mut(name)) else {
        return More::Players;
    };
    let next = (*mb * 2).max(1024).min(most());
    // A little more is no cure.
    if next <= *mb + *mb / 4 || std::fs::write(&*file, next.to_string()).is_err() {
        return More::Most;
    }
    More::Next
}

/// Whether what failed with `error` is worth another try now: it ran out of memory and the next start gets more.
pub fn again(name: &str, error: &str) -> bool {
    why(error, None) == Why::Memory && more(name) == More::Next
}

/// `start`, and again with more memory for as long as it runs out of it.
pub fn start<T>(name: &str, log: &Log, mut start: impl FnMut() -> Result<T, String>) -> Result<T, String> {
    loop {
        match start() {
            Err(e) if again(name, &e) => log(&format!("{name}: it ran out of memory; starting it again with more")),
            done => return done,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::Arc;

    #[test]
    fn a_runtime_that_ran_out_starts_again_with_more() {
        let dir = std::env::temp_dir().join(format!("horizon-heap-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let log: Log = Arc::new(|_: &str| {});
        let mut given = Vec::new();
        let result = start("heap-test", &log, || {
            given.push(megabytes(&sized(&["-Xmx1G".into()], &dir, &log, "heap-test")[0][4..]).unwrap());
            if given.len() == 1 { Err("content: java.lang.OutOfMemoryError: Java heap space".to_owned()) } else { Ok(()) }
        });
        // And the next run of the game starts with that.
        let after = sized(&["-Xmx1G".into()], &dir, &log, "heap-test");
        std::fs::remove_dir_all(&dir).unwrap();
        assert_eq!(result, Ok(()));
        assert_eq!(given, [1024, 2048]);
        assert_eq!(after, ["-Xmx2048M"]);
    }

    #[test]
    fn big_packs_start_with_more() {
        assert_eq!(first(20), "3072M");
        assert!(megabytes(&first(233)).unwrap() >= 6 * 1024);
    }
}
