//! The older versions' Java mods' own logs: each runtime's output in a file of its name beside `latest.log`
//! (`logs/forge-1.7.10.log`, `logs/neoforge-1.21.1.log`), not all of them mixed with the game's. The last run's is kept as
//! `<name>-previous.log`. `HORIZON_JAVA_LOG=all` writes the lines to the game's log as well.

use std::collections::HashMap;
use std::fs::{self, File};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::{LazyLock, Mutex, PoisonError};

/// The files open in this run (None: it could not be opened), by the runtime's name.
static OPEN: LazyLock<Mutex<HashMap<String, Option<File>>>> = LazyLock::new(Default::default);
static ALL: LazyLock<bool> = LazyLock::new(|| std::env::var_os("HORIZON_JAVA_LOG").is_some_and(|v| v == "all"));

/// Where `runtime`'s lines go; None when this run keeps no log.
pub fn path(runtime: &str) -> Option<PathBuf> {
    Some(crate::logging::latest_path()?.with_file_name(format!("{runtime}.log")))
}

fn open(path: &Path) -> std::io::Result<File> {
    if fs::metadata(path).is_ok_and(|m| m.len() > 0) {
        let name = path.file_stem().unwrap_or_default().to_string_lossy();
        fs::rename(path, path.with_file_name(format!("{name}-previous.log")))?;
    }
    File::create(path)
}

/// A line of `runtime`'s (`forge-1.7.10`).
pub fn write(runtime: &str, line: &str) {
    if *ALL {
        log::info!("{line}");
    }
    let mut all = OPEN.lock().unwrap_or_else(PoisonError::into_inner);
    let file = all.entry(runtime.to_owned()).or_insert_with(|| {
        let path = path(runtime)?;
        match open(&path) {
            Ok(file) => {
                log::info!("The {runtime} mods write their own log: {}", path.display());
                Some(file)
            }
            Err(e) => {
                log::warn!("{}: {e}; the {runtime} mods' lines go here", path.display());
                None
            }
        }
    });
    match file {
        Some(file) => {
            let _ = writeln!(file, "{}", plain(line));
        }
        None if !*ALL => log::info!("{line}"),
        None => {}
    }
}

/// A line as its own file has it: without the runtime's name before it and the terminal's colours, with a time.
fn plain(line: &str) -> String {
    let mut line = line;
    if let Some((name, rest)) = line.strip_prefix('[').and_then(|l| l.split_once("] "))
        && ["fabric-1.", "forge-1.", "neoforge-1."].iter().any(|p| name.starts_with(p))
    {
        line = rest;
    }
    let mut out = String::with_capacity(line.len());
    let mut chars = line.chars();
    while let Some(c) = chars.next() {
        if c != '\u{1b}' {
            out.push(c);
        } else if chars.next() == Some('[') {
            // (A colour: up to the letter that ends it.)
            for c in chars.by_ref() {
                if c.is_ascii_alphabetic() {
                    break;
                }
            }
        }
    }
    if out.starts_with('[') {
        return out;
    }
    format!("[{}] {out}", chrono::Local::now().format("%H:%M:%S"))
}

#[cfg(test)]
mod tests {
    use super::plain;

    #[test]
    fn a_line_keeps_its_words_without_name_and_colours() {
        assert_eq!(plain("[neoforge-1.21.1] \u{1b}[m\u{1b}[33m[14:02:25] [main/WARN]: a\u{1b}[m"), "[14:02:25] [main/WARN]: a");
        let stamped = plain("[forge-1.7.10] TOLD it");
        assert!(stamped.ends_with("] TOLD it") && !stamped.contains("forge"), "{stamped}");
    }
}
