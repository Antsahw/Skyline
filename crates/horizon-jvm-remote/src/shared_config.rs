//! The `config` folder of the game folder, where players and packs keep the mods' settings, and the one a hidden
//! runtime reads: kept the same. At a start the player's files go to the runtime, and what the mods' own screens
//! changed there since the last start comes back; of a file changed on both sides, the player's stands.

use std::collections::BTreeMap;
use std::io;
use std::path::{Path, PathBuf};

/// Settings the bridge itself decides (no early window, no Flywheel drawing in a hidden window): each side keeps its own.
const OURS: [&str; 2] = ["fml.toml", "flywheel-client.toml"];
/// A file bigger than this is a mod's data, not settings.
const BIGGEST: u64 = 4 << 20;

fn files(root: &Path) -> io::Result<BTreeMap<String, Vec<u8>>> {
    let mut found = BTreeMap::new();
    let mut folders = vec![PathBuf::new()];
    while let Some(folder) = folders.pop() {
        for entry in std::fs::read_dir(root.join(&folder))? {
            let entry = entry?;
            let (path, kind) = (folder.join(entry.file_name()), entry.file_type()?);
            if kind.is_dir() {
                folders.push(path);
            } else if kind.is_file() && entry.metadata()?.len() <= BIGGEST {
                let Some(name) = path.to_str().map(|p| p.replace('\\', "/")) else {
                    continue;
                };
                if !OURS.contains(&name.as_str()) {
                    found.insert(name, std::fs::read(root.join(&path))?);
                }
            }
        }
    }
    Ok(found)
}

fn put(root: &Path, name: &str, bytes: &[u8]) -> io::Result<()> {
    let path = root.join(name);
    if let Some(folder) = path.parent() {
        std::fs::create_dir_all(folder)?;
    }
    std::fs::write(path, bytes)
}

fn sum(bytes: &[u8]) -> String {
    // FNV-1a: only tells whether a file is still what it was.
    let hash = bytes.iter().fold(0xcbf2_9ce4_8422_2325_u64, |h, b| (h ^ u64::from(*b)).wrapping_mul(0x100_0000_01b3));
    format!("{hash:016x}")
}

/// Makes `theirs` (the runtime's `config`) and `players` (the game folder's) the same; `kept` remembers how they were.
/// How many files went to the runtime and how many came back.
pub fn share(players: &Path, theirs: &Path, kept: &Path) -> io::Result<(usize, usize)> {
    if !players.is_dir() {
        return Ok((0, 0));
    }
    std::fs::create_dir_all(theirs)?;
    let before: BTreeMap<String, String> = std::fs::read_to_string(kept)
        .unwrap_or_default()
        .lines()
        .filter_map(|l| l.split_once(' ').map(|(sum, name)| (name.to_owned(), sum.to_owned())))
        .collect();
    let (mine, runtime) = (files(players)?, files(theirs)?);
    let (mut sent, mut back) = (0, 0);
    let mut now = String::new();
    for (name, bytes) in &mine {
        let mut stands = bytes;
        if let Some(changed) = runtime.get(name).filter(|theirs| *theirs != bytes) {
            // Only what the mods changed since both were the same, the player's file untouched.
            if before.get(name).is_some_and(|was| *was == sum(bytes)) {
                put(players, name, changed)?;
                stands = changed;
                back += 1;
            }
        }
        if runtime.get(name) != Some(stands) {
            put(theirs, name, stands)?;
            sent += 1;
        }
        now += &format!("{} {name}\n", sum(stands));
    }
    // A mod's new settings file: the player finds it where they look.
    for (name, bytes) in runtime.iter().filter(|(name, _)| !mine.contains_key(*name) && !before.contains_key(*name)) {
        put(players, name, bytes)?;
        back += 1;
        now += &format!("{} {name}\n", sum(bytes));
    }
    // One the player deleted goes back to the mod's defaults.
    for name in before.keys().filter(|name| !mine.contains_key(*name) && runtime.contains_key(*name)) {
        std::fs::remove_file(theirs.join(name))?;
        sent += 1;
    }
    std::fs::write(kept, now)?;
    Ok((sent, back))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_players_settings_reach_the_mods_and_the_mods_changes_come_back() {
        let dir = std::env::temp_dir().join(format!("shared-config-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let (players, theirs, kept) = (dir.join("config"), dir.join("game/config"), dir.join("kept.txt"));
        let read = |root: &Path, name: &str| std::fs::read_to_string(root.join(name)).ok();
        put(&players, "hud.toml", b"on = false").unwrap();
        put(&players, "fml.toml", b"window = true").unwrap();
        put(&theirs, "hud.toml", b"on = true").unwrap();
        put(&theirs, "fml.toml", b"window = false").unwrap();
        put(&theirs, "new/mod.json", b"{}").unwrap();
        // The first time the player's file stands, whatever the runtime made by itself.
        share(&players, &theirs, &kept).unwrap();
        assert_eq!(read(&theirs, "hud.toml").as_deref(), Some("on = false"));
        assert_eq!(read(&theirs, "fml.toml").as_deref(), Some("window = false"));
        assert_eq!(read(&players, "fml.toml").as_deref(), Some("window = true"));
        assert_eq!(read(&players, "new/mod.json").as_deref(), Some("{}"));
        // Changed in the mod's own screen: comes back.
        put(&theirs, "hud.toml", b"on = maybe").unwrap();
        share(&players, &theirs, &kept).unwrap();
        assert_eq!(read(&players, "hud.toml").as_deref(), Some("on = maybe"));
        // Changed on both sides: the player's stands. Deleted by the player: gone.
        put(&theirs, "hud.toml", b"on = 1").unwrap();
        put(&players, "hud.toml", b"on = 2").unwrap();
        std::fs::remove_file(players.join("new/mod.json")).unwrap();
        share(&players, &theirs, &kept).unwrap();
        assert_eq!(read(&theirs, "hud.toml").as_deref(), Some("on = 2"));
        assert_eq!(read(&theirs, "new/mod.json"), None);
        std::fs::remove_dir_all(&dir).unwrap();
    }
}
