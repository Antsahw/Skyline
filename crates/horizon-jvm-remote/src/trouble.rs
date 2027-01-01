//! A runtime that didn't start or died, and why, for the game to tell the player: where it is found out
//! ([`crate::child`]'s watch, the starts of each version) calls [`report`], and the game takes them ([`take`]) and
//! words them. Here they are only sorted: the words are the game's, in the player's language.

use crate::heap::{More, more};
use std::sync::Mutex;
use std::time::{Duration, Instant};

/// What happened to a runtime.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum What {
    /// It didn't come up, or its mods' content wasn't made.
    NotStarted,
    /// Its process ended while the game goes on.
    Ended,
    /// It runs on, but something in it failed for want of memory.
    Struggles,
}

/// Why, as far as its words tell.
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Why {
    /// Java's heap was too small, or the machine had no memory for it.
    Memory,
    /// The system ended it (SIGKILL: most often the whole machine out of memory).
    Killed,
    /// A mod wants one that is missing or another version: the loader's own lines.
    Mods(Vec<String>),
    /// No Java to run it with.
    NoJava,
    /// A Java that is too old for it, or doesn't know its options.
    WrongJava,
    /// That Minecraft version's files aren't there.
    NotInstalled,
    /// Something else: the first exception it named, if any.
    Other(Option<String>),
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Trouble {
    /// The runtime's name ("neoforge-1.21.1").
    pub runtime: String,
    pub what: What,
    pub why: Why,
    /// What comes of it when it ran out of memory.
    pub more: Option<More>,
}

/// What [`crate::child::spawn`]'s error starts with when there is no Java to run.
pub const NO_JAVA: &str = "Java could not be started: ";

/// How many of a loader's lines about missing mods are kept.
const MOD_LINES: usize = 3;

/// Why, from an error or a runtime's last lines, and how its process ended when it did.
pub fn why(text: &str, status: Option<std::process::ExitStatus>) -> Why {
    let has = |any: &[&str]| any.iter().any(|one| text.contains(one));
    if has(&["java.lang.OutOfMemoryError", "insufficient memory for the Java Runtime", "Could not reserve enough space"]) {
        return Why::Memory;
    }
    if text.contains(NO_JAVA) {
        return Why::NoJava;
    }
    if has(&["UnsupportedClassVersionError", "Unrecognized option", "Unrecognized VM option"]) {
        return Why::WrongJava;
    }
    if text.starts_with("no ") && text.contains("(run tools/") {
        return Why::NotInstalled;
    }
    let mods: Vec<String> = text.lines().filter_map(mod_line).fold(Vec::new(), |mut all, line| {
        if all.len() < MOD_LINES && !all.contains(&line) {
            all.push(line);
        }
        all
    });
    if !mods.is_empty() {
        return Why::Mods(mods);
    }
    #[cfg(unix)]
    if std::os::unix::process::ExitStatusExt::signal(&status.unwrap_or_default()) == Some(9) {
        return Why::Killed;
    }
    let _ = status;
    // An error's own first line, else the last one it printed.
    let first = text.lines().next().and_then(exception);
    Why::Other(first.or_else(|| text.lines().rev().find_map(exception)))
}

/// Whether a runtime's line says why it fails, and is kept for that when many others follow.
pub fn telling(line: &str) -> bool {
    line.contains("java.lang.OutOfMemoryError") || mod_line(line).is_some()
}

/// The part of an error's line before "; the runtime's last lines:", which a version's calls end theirs with.
fn own(line: &str) -> &str {
    ["; the runtime's last lines:", "; its last lines:"].iter().find_map(|end| line.strip_suffix(end)).unwrap_or(line)
}

/// A loader's line about a mod it can't load, without its colours and bullets.
fn mod_line(line: &str) -> Option<String> {
    // Fabric: "- Mod 'A' (a) 1.0 requires version 2 of b, which is missing!"; (Neo)Forge: "Mod a requires b 2 or
    // above", "Mod ID: 'b', Requested by: 'a', Expected range: '[2,)', Actual version: '[MISSING]'".
    let plain = without_colours(own(line));
    let at = plain.find("Mod ")?;
    let said = plain[at..].trim();
    let before = plain[..at].trim_end();
    if !(before.is_empty() || before.ends_with(['-', ':', '\t'])) {
        return None;
    }
    let wants = [" requires ", " is incompatible with ", " breaks ", ", Requested by: "];
    wants.iter().any(|w| said.contains(w)).then(|| said.trim_end_matches(['!', '.']).to_owned())
}

/// `§` and the letter after it, which the loaders colour their messages with, left out.
fn without_colours(line: &str) -> String {
    let mut out = String::with_capacity(line.len());
    let mut chars = line.chars();
    while let Some(c) = chars.next() {
        if c == '§' {
            chars.next();
        } else {
            out.push(c);
        }
    }
    out
}

/// An exception's headline: `java.lang.IllegalStateException: no such block`.
fn exception(line: &str) -> Option<String> {
    // After what was being done ("start: ", "Caused by: ").
    let line = own(line).trim();
    let mut at = 0;
    for part in line.split(": ") {
        if part.contains('.') && !part.contains(char::is_whitespace) && (part.ends_with("Exception") || part.ends_with("Error")) {
            return Some(line[at..].to_owned());
        }
        at += part.len() + 2;
    }
    None
}

/// What was reported and not taken yet, and when each runtime last was.
static REPORTED: Mutex<(Vec<Trouble>, Vec<(Trouble, Instant)>)> = Mutex::new((Vec::new(), Vec::new()));

/// One crash is found out in several places (its start fails, its process ends, its output says so): the first is
/// told. The same trouble again is told when it comes back later.
const ONE_CRASH: Duration = Duration::from_secs(10);
const SAME_AGAIN: Duration = Duration::from_secs(120);

/// The runtime `name` is in trouble.
pub fn report(name: &str, what: What, why: Why) {
    let mut reported = REPORTED.lock().unwrap_or_else(|e| e.into_inner());
    let (waiting, told) = &mut *reported;
    let known = told.iter().any(|(t, at)| {
        t.runtime == name && at.elapsed() < if t.why == why { SAME_AGAIN } else { ONE_CRASH }
            // Out of memory first and dead after is worse than it was told.
            && !(t.what == What::Struggles && what != What::Struggles)
    });
    if known {
        return;
    }
    let more = (why == Why::Memory).then(|| more(name));
    let trouble = Trouble { runtime: name.to_owned(), what, why, more };
    told.retain(|(t, _)| t.runtime != trouble.runtime);
    told.push((trouble.clone(), Instant::now()));
    waiting.retain(|t| t.runtime != trouble.runtime);
    waiting.push(trouble);
}

/// A runtime's start that failed with `error`.
pub fn not_started(runtime: &str, error: &str) {
    report(runtime, What::NotStarted, why(error, None));
}

/// What is there to tell, once.
pub fn take() -> Vec<Trouble> {
    std::mem::take(&mut REPORTED.lock().unwrap_or_else(|e| e.into_inner()).0)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_failure_is_sorted_by_what_the_runtime_said() {
        assert_eq!(why("facts: java.lang.OutOfMemoryError: Java heap space", None), Why::Memory);
        assert_eq!(why("no /home/a/1.21.1 (run tools/java_bridge/fetch120.py)", None), Why::NotInstalled);
        assert_eq!(why("Java could not be started: /usr/bin/java: No such file or directory", None), Why::NoJava);
        let fabric = "net.fabricmc.loader.impl.FormattedException: Some of your mods are incompatible!\n\
                      \t - Mod 'Zoom' (zoom) 1.2 requires any version of architectury, which is missing!\n\
                      \t - Mod 'Zoom' (zoom) 1.2 requires any version of moonlight, which is missing!; the runtime's last lines:\n\
                      [main/INFO]: bye";
        let missing = "Mod 'Zoom' (zoom) 1.2 requires any version of architectury, which is missing";
        assert_eq!(why(fabric, None), Why::Mods(vec![missing.into(), missing.replace("architectury", "moonlight")]));
        let neo = "[21:25:09] [Render thread/FATAL] [ne.ne.fm.ModLoader/CORE]: Mod §ejei§r requires §6mezz_config§r";
        assert_eq!(why(neo, None), Why::Mods(vec!["Mod jei requires mezz_config".into()]));
        let other = "[main/INFO]: Loading\nCaused by: java.lang.IllegalStateException: no window\n\tat a.b(C.java:1)";
        assert_eq!(why(other, None), Why::Other(Some("java.lang.IllegalStateException: no window".into())));
        let start = "start: java.lang.IllegalStateException: no window; the runtime's last lines:\n[main/INFO]: x.y.ZError: z";
        assert_eq!(why(start, None), Why::Other(Some("java.lang.IllegalStateException: no window".into())));
        assert_eq!(why("bye", None), Why::Other(None));
    }

    #[cfg(unix)]
    #[test]
    fn a_runtime_the_system_ended_says_so() {
        use std::os::unix::process::ExitStatusExt;
        assert_eq!(why("[main/INFO]: fine", Some(std::process::ExitStatus::from_raw(9))), Why::Killed);
    }

    #[test]
    fn one_crash_is_told_once_and_a_death_after_low_memory_again() {
        report("test-runtime", What::Struggles, Why::Memory);
        report("test-runtime", What::Struggles, Why::Memory);
        report("test-runtime", What::Ended, Why::Memory);
        report("test-runtime", What::Ended, Why::Other(None));
        let told: Vec<_> = take().into_iter().filter(|t| t.runtime == "test-runtime").map(|t| (t.what, t.why)).collect();
        assert_eq!(told, [(What::Ended, Why::Memory)]);
    }
}
