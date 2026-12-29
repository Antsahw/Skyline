//! One folder to put every Java mod into: at start each jar goes to the folder its loader and game version have
//! ([`sort`]). It is `mods/`, or [`OTHER`] where a `mods` folder already holds something else. Only jars are moved, never
//! over another file; one that doesn't say what it is for stays, and the log says so.

use std::io::Read;
use std::path::{Path, PathBuf};

/// The folder's name where there is a `mods` of something else.
pub const OTHER: &str = "mods-unsorted";

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum Kind {
    Fabric26,
    Fabric121,
    NeoForge121,
    Fabric120,
    Forge120,
    Forge1710,
}

impl Kind {
    pub fn folder(self) -> &'static str {
        match self {
            Self::Fabric26 => "mods-java",
            Self::Fabric121 => "mods-java-fabric-1.21.1",
            Self::NeoForge121 => "mods-java-neoforge-1.21.1",
            Self::Fabric120 => "mods-java-1.20.1",
            Self::Forge120 => "mods-java-forge-1.20.1",
            Self::Forge1710 => "mods-java-1.7.10",
        }
    }
}

type Version = [u32; 3];

const FABRIC: [(Version, Kind); 3] = [
    ([1, 21, 1], Kind::Fabric121),
    ([1, 20, 1], Kind::Fabric120),
    ([26, 3, 0], Kind::Fabric26),
];

fn version(text: &str) -> Option<Version> {
    let mut out = [0; 3];
    // (`1.21.2-` is the first of 1.21.2's snapshots.)
    let text = text.trim().split(['-', '+']).next()?;
    for (i, part) in text.split('.').take(3).enumerate() {
        out[i] = part.parse().ok()?;
    }
    Some(out)
}

/// One of Fabric's version predicates: terms all of which hold.
fn fabric_takes(predicate: &str, v: Version) -> bool {
    predicate.split_whitespace().all(|term| {
        let at = term
            .find(|c: char| c.is_ascii_digit() || matches!(c, '*' | 'x' | 'X'))
            .unwrap_or(term.len());
        let (op, rest) = term.split_at(at);
        let parts: Vec<&str> = rest.split('.').collect();
        if let Some(any) = parts.iter().position(|p| matches!(*p, "*" | "x" | "X")) {
            return parts[..any].iter().zip(v).all(|(p, n)| p.parse() == Ok(n));
        }
        let Some(of) = version(rest) else {
            return false;
        };
        match op {
            ">=" => v >= of,
            ">" => v > of,
            "<=" => v <= of,
            "<" => v < of,
            "~" => v >= of && v[..2] == of[..2],
            "^" => v >= of && v[0] == of[0],
            _ => v == of,
        }
    })
}

/// Whether Maven's `range` (`[1.21,1.21.2)`, several one after another) holds `v`.
fn maven_takes(range: &str, v: Version) -> bool {
    let range = range.trim();
    if !range.starts_with(['[', '(']) {
        // A version alone is only a recommendation: that one or later.
        return version(range).is_none_or(|of| v >= of);
    }
    let mut rest = range;
    while let Some(start) = rest.find(['[', '(']) {
        let Some(end) = rest[start..].find([']', ')']).map(|e| e + start) else {
            return false;
        };
        let (open, close) = (&rest[start..=start], &rest[end..=end]);
        let within = &rest[start + 1..end];
        let holds = match within.split_once(',') {
            None => version(within) == Some(v),
            Some((low, high)) => {
                version(low).is_none_or(|l| if open == "[" { v >= l } else { v > l })
                    && version(high).is_none_or(|h| if close == "]" { v <= h } else { v < h })
            }
        };
        if holds {
            return true;
        }
        rest = &rest[end + 1..];
    }
    false
}

/// Whether `text` (a file's name) names version `v`, as `1.21.1` or, for a first release, `1.21`; no longer number.
fn names(text: &str, v: Version) -> bool {
    let whole = if v[2] == 0 {
        format!("{}.{}", v[0], v[1])
    } else {
        format!("{}.{}.{}", v[0], v[1], v[2])
    };
    text.match_indices(&whole).any(|(at, _)| {
        let before = text[..at].chars().next_back();
        let mut after = text[at + whole.len()..].chars();
        let next = after.next();
        !before.is_some_and(|c| c.is_ascii_digit() || c == '.')
            && !next.is_some_and(|c| c.is_ascii_digit())
            && !(next == Some('.') && after.next().is_some_and(|c| c.is_ascii_digit()))
    })
}

fn text(
    zip: &mut zip::ZipArchive<std::io::BufReader<std::fs::File>>,
    name: &str,
) -> Option<String> {
    let mut bytes = Vec::new();
    zip.by_name(name).ok()?.read_to_end(&mut bytes).ok()?;
    Some(String::from_utf8_lossy(&bytes).into_owned())
}

/// The kinds `jar` is for (a jar for two loaders has two), and whether it is a Java mod at all.
fn kinds(jar: &Path) -> (Vec<Kind>, bool) {
    let Some(mut zip) = std::fs::File::open(jar)
        .ok()
        .and_then(|f| zip::ZipArchive::new(std::io::BufReader::new(f)).ok())
    else {
        return (Vec::new(), false);
    };
    let file = jar
        .file_name()
        .map(|n| n.to_string_lossy().into_owned())
        .unwrap_or_default();
    let (mut out, mut is_mod) = (Vec::new(), false);
    if let Some(json) = text(&mut zip, "fabric.mod.json").and_then(|t| {
        serde_json::from_str::<serde_json::Value>(&t.replace(['\n', '\r', '\t'], " ")).ok()
    }) {
        is_mod = true;
        out.extend(fabric_kinds(&json["depends"]["minecraft"], &file));
    }
    let ranges = |toml: &str| -> Vec<String> {
        let Ok(table) = toml::from_str::<toml::Table>(toml) else {
            return Vec::new();
        };
        let needs = table.get("dependencies").and_then(|d| d.as_table());
        needs
            .into_iter()
            .flat_map(|d| d.values())
            .filter_map(|v| v.as_array())
            .flatten()
            .filter(|n| n.get("modId").and_then(|i| i.as_str()) == Some("minecraft"))
            .filter_map(|n| {
                n.get("versionRange")
                    .and_then(|r| r.as_str())
                    .map(str::to_owned)
            })
            .collect()
    };
    if let Some(toml) = text(&mut zip, "META-INF/neoforge.mods.toml") {
        is_mod = true;
        // (Many of 1.21.1's say `[1.21,1.21.1)`, JEI too.)
        let ranges = ranges(&toml);
        // A Fabric mod's sign for Connector's users: it is the Fabric one.
        let placeholder = toml.contains("connector:placeholder") && !out.is_empty();
        if !placeholder
            && [[1, 21, 1], [1, 21, 0]]
                .into_iter()
                .any(|v| ranges.iter().all(|r| maven_takes(r, v)))
        {
            out.push(Kind::NeoForge121);
        }
    }
    if let Some(toml) = text(&mut zip, "META-INF/mods.toml") {
        is_mod = true;
        if ranges(&toml).iter().all(|r| maven_takes(r, [1, 20, 1])) {
            out.push(Kind::Forge120);
        }
    } else if let Some(info) = text(&mut zip, "mcmod.info") {
        // (1.12's mods have one too.)
        is_mod = true;
        if names(&file, [1, 7, 10]) || info.contains("1.7.10") {
            out.push(Kind::Forge1710);
        }
    }
    // Mods wrapped in a jar that says nothing itself (Kotlin for Forge): what they are for.
    if !is_mod {
        let inner: Vec<String> = zip
            .file_names()
            .filter(|n| n.starts_with("META-INF/jarjar/") && n.ends_with(".jar"))
            .map(str::to_owned)
            .collect();
        for name in inner {
            let mut bytes = Vec::new();
            if zip
                .by_name(&name)
                .ok()
                .and_then(|mut f| f.read_to_end(&mut bytes).ok())
                .is_none()
            {
                continue;
            }
            let Ok(inner) = zip::ZipArchive::new(std::io::Cursor::new(bytes)) else {
                continue;
            };
            let has = |file: &str| inner.file_names().any(|n| n == file);
            for (file, kind) in [
                ("META-INF/neoforge.mods.toml", Kind::NeoForge121),
                ("META-INF/mods.toml", Kind::Forge120),
            ] {
                if has(file) {
                    is_mod = true;
                    if !out.contains(&kind) {
                        out.push(kind);
                    }
                }
            }
        }
    }
    (out, is_mod)
}

/// The versions of ours a Fabric mod may be for: the one its file's name has, where it takes that, else all it takes. One
/// that takes any later version (`>=1.20`, `*`) was made for no 26 unless it says so.
fn fabric_kinds(takes: &serde_json::Value, file: &str) -> Vec<Kind> {
    let any: Vec<&str> = match takes {
        serde_json::Value::String(one) => vec![one],
        serde_json::Value::Array(all) => all.iter().filter_map(|p| p.as_str()).collect(),
        _ => vec!["*"],
    };
    let mut fits: Vec<(Version, Kind)> = FABRIC
        .into_iter()
        .filter(|(v, _)| any.iter().any(|p| fabric_takes(p, *v)))
        .collect();
    if let Some((_, kind)) = fits.iter().find(|(v, _)| names(file, *v)) {
        return vec![*kind];
    }
    if fits.len() > 1 {
        fits.retain(|(v, _)| v[0] == 1);
    }
    fits.into_iter().map(|(_, k)| k).collect()
}

/// Where each of `jars` goes: `None` for one that is for none of ours. One that may go to several goes where the most of
/// the others go (`there`: how many each folder has): of the versions first, then of that version's loaders; the newer
/// version, and NeoForge or Forge, where they are as many.
fn places(jars: &[(PathBuf, Vec<Kind>)], there: impl Fn(Kind) -> usize) -> Vec<Option<Kind>> {
    let count = |k: Kind| {
        there(k)
            + jars
                .iter()
                .filter(|(_, kinds)| kinds.as_slice() == [k])
                .count()
    };
    let of_version = |k: Kind| match k {
        Kind::Fabric121 | Kind::NeoForge121 => {
            (count(Kind::Fabric121) + count(Kind::NeoForge121), 1)
        }
        Kind::Fabric120 | Kind::Forge120 => (count(Kind::Fabric120) + count(Kind::Forge120), 0),
        other => (count(other), 0),
    };
    jars.iter()
        .map(|(_, kinds)| {
            kinds.iter().copied().max_by_key(|k| {
                (
                    of_version(*k),
                    count(*k),
                    matches!(k, Kind::NeoForge121 | Kind::Forge120),
                )
            })
        })
        .collect()
}

/// Sorts the jars of `root`'s folder for them into its mod folders; makes that folder when there is none. What it did, a
/// line each.
pub fn sort(root: &Path) -> Vec<String> {
    let jars_in = |dir: &Path| -> Vec<PathBuf> {
        let mut all: Vec<PathBuf> = std::fs::read_dir(dir)
            .into_iter()
            .flatten()
            .flatten()
            .map(|e| e.path())
            .filter(|p| p.is_file() && p.extension().is_some_and(|e| e.eq_ignore_ascii_case("jar")))
            .collect();
        all.sort();
        all
    };
    let mods = root.join("mods");
    // Another's: it holds something, and no jar.
    let taken =
        std::fs::read_dir(&mods).is_ok_and(|mut d| d.next().is_some()) && jars_in(&mods).is_empty();
    let from = if taken { root.join(OTHER) } else { mods };
    if !from.exists() {
        // (No room or no right to: then there is nothing to sort either.)
        let _ = std::fs::create_dir_all(&from);
        return Vec::new();
    }
    let read: Vec<(PathBuf, Vec<Kind>, bool)> = jars_in(&from)
        .into_iter()
        .map(|jar| {
            let (kinds, is_mod) = kinds(&jar);
            (jar, kinds, is_mod)
        })
        .collect();
    let jars: Vec<(PathBuf, Vec<Kind>)> = read
        .iter()
        .map(|(j, k, _)| (j.clone(), k.clone()))
        .collect();
    let mut said = Vec::new();
    for ((jar, _, is_mod), place) in read
        .iter()
        .zip(places(&jars, |k| jars_in(&root.join(k.folder())).len()))
    {
        let Some(name) = jar.file_name() else {
            continue;
        };
        let shown = name.to_string_lossy();
        let Some(place) = place else {
            let why = if *is_mod {
                "is for no version or loader Skyline runs, or doesn't say"
            } else {
                "is no Java mod"
            };
            said.push(format!("{shown} {why}: left where it is"));
            continue;
        };
        let to = root.join(place.folder()).join(name);
        if to.exists() {
            said.push(format!(
                "{shown} is in {} already: left where it is",
                place.folder()
            ));
            continue;
        }
        let moved = std::fs::create_dir_all(root.join(place.folder())).and_then(|()| {
            std::fs::rename(jar, &to).or_else(|_| {
                // Another disk's.
                std::fs::copy(jar, &to)?;
                std::fs::remove_file(jar)
            })
        });
        match moved {
            Ok(()) => said.push(format!("{shown} goes to {}", place.folder())),
            Err(e) => said.push(format!(
                "{shown} couldn't be moved to {}: {e}",
                place.folder()
            )),
        }
    }
    said
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Write;

    #[test]
    fn version_ranges_hold_what_the_loaders_say() {
        let v = [1, 21, 1];
        for (predicate, holds) in [
            ("1.21.1", true),
            ("~1.21", true),
            (">=1.21 <1.21.2-", true),
            ("1.21.x", true),
            ("*", true),
            ("^1.20", true),
            ("1.21", false),
            ("~1.20.1", false),
            (">1.21.1", false),
            (">=26.3", false),
        ] {
            assert_eq!(fabric_takes(predicate, v), holds, "{predicate}");
        }
        for (range, holds) in [
            ("[1.21,1.21.2)", true),
            ("[1.21.1]", true),
            ("[1.21,)", true),
            ("(,1.21.1]", true),
            ("[1.20,1.20.2),[1.21.1,1.22)", true),
            ("[1.21]", false),
            ("[1.20.1,1.21)", false),
            ("(1.21.1,)", false),
        ] {
            assert_eq!(maven_takes(range, v), holds, "{range}");
        }
        assert!(
            names("a-1.21.1+x.jar", v)
                && names("mc1.21.1.jar", v)
                && !names("a-1.21.11.jar", v)
                && !names("a-1.21.1.2.jar", v)
        );
    }

    fn jar(dir: &Path, name: &str, files: &[(&str, &str)]) {
        std::fs::create_dir_all(dir).unwrap();
        let mut zip = zip::ZipWriter::new(std::fs::File::create(dir.join(name)).unwrap());
        for (file, text) in files {
            zip.start_file(*file, zip::write::SimpleFileOptions::default())
                .unwrap();
            zip.write_all(text.as_bytes()).unwrap();
        }
        zip.finish().unwrap();
    }

    #[test]
    fn mods_go_to_their_folders_and_nothing_else_is_touched() {
        let root = std::env::temp_dir().join(format!("horizon-sort-mods-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&root);
        // A `mods` of something else (this repository's own).
        std::fs::create_dir_all(root.join("mods/horizon/src")).unwrap();
        assert!(sort(&root).is_empty());
        let from = root.join(OTHER);
        assert!(from.is_dir());
        let neo = |r: &str| {
            format!(
                "[[mods]]\nmodId='m'\n[[dependencies.m]]\nmodId='minecraft'\nversionRange='{r}'\n"
            )
        };
        let fabric = |r: &str| format!(r#"{{"id":"m","depends":{{"minecraft":"{r}"}}}}"#);
        jar(
            &from,
            "create.jar",
            &[("META-INF/neoforge.mods.toml", &neo("[1.21.1,1.22)"))],
        );
        jar(
            &from,
            "jei.jar",
            &[("META-INF/neoforge.mods.toml", &neo("[1.21,)"))],
        );
        jar(
            &from,
            "old.jar",
            &[("META-INF/mods.toml", &neo("[1.20.1,1.21)"))],
        );
        jar(
            &from,
            "both.jar",
            &[
                ("META-INF/neoforge.mods.toml", &neo("[1.21.1]")),
                ("fabric.mod.json", &fabric("1.21.1")),
            ],
        );
        jar(
            &from,
            "leaves-1.20.1.jar",
            &[("fabric.mod.json", &fabric(">=1.20"))],
        );
        jar(&from, "new.jar", &[("fabric.mod.json", &fabric(">=26.3"))]);
        jar(&from, "lib.jar", &[("fabric.mod.json", r#"{"id":"m"}"#)]);
        jar(
            &from,
            "viewer-1.21.1.jar",
            &[("META-INF/neoforge.mods.toml", &neo("[1.21, 1.21.1)"))],
        );
        jar(&from, "eln-1.7.10.jar", &[("mcmod.info", "[]")]);
        jar(
            &from,
            "ancient.jar",
            &[("mcmod.info", r#"[{"mcversion":"1.12.2"}]"#)],
        );
        jar(
            &from,
            "again.jar",
            &[("fabric.mod.json", &fabric("1.21.1"))],
        );
        jar(
            &root.join("mods-java-fabric-1.21.1"),
            "again.jar",
            &[("mine", "kept")],
        );
        std::fs::write(from.join("notes.txt"), "mine").unwrap();
        let kept = std::fs::read(root.join("mods-java-fabric-1.21.1/again.jar")).unwrap();
        let said = sort(&root);
        for at in [
            "mods-java-neoforge-1.21.1/create.jar",
            "mods-java-neoforge-1.21.1/jei.jar",
            "mods-java-forge-1.20.1/old.jar",
            "mods-java-neoforge-1.21.1/both.jar",
            "mods-java-1.20.1/leaves-1.20.1.jar",
            "mods-java-fabric-1.21.1/lib.jar",
            "mods-java-neoforge-1.21.1/viewer-1.21.1.jar",
            "mods-java/new.jar",
            "mods-java-1.7.10/eln-1.7.10.jar",
            "mods-unsorted/ancient.jar",
            "mods-unsorted/again.jar",
            "mods-unsorted/notes.txt",
            "mods/horizon/src",
        ] {
            assert!(root.join(at).exists(), "{at}: {said:#?}");
        }
        assert_eq!(
            std::fs::read(root.join("mods-java-fabric-1.21.1/again.jar")).unwrap(),
            kept
        );
        assert_eq!(said.len(), 11, "{said:#?}");
        std::fs::remove_dir_all(&root).unwrap();
    }
}
