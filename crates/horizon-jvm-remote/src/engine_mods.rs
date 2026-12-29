//! Mods the older versions' runtimes leave out: those that only replace or tune Minecraft's own engine (Sodium, Iris,
//! C2ME), which Horizon has instead of theirs, so all they can do there is fail; and those that need a mod that isn't
//! there, for which a loader would refuse every other one too. For every jar in the folders, whoever put it there.

use std::collections::BTreeSet;
use std::io::{Read, Seek};
use std::path::{Path, PathBuf};
use std::sync::Mutex;

/// Those that draw the world, or make vanilla's drawing of it faster.
const RENDERERS: [&str; 21] = [
    "sodium",
    "iris",
    "canvas",
    "nvidium",
    "acedium",
    "vulkanmod",
    "embeddium",
    "rubidium",
    "oculus",
    "voxy",
    "voxyworldgenv2",
    "distanthorizons",
    "gpu_booster",
    "immediatelyfast",
    "entityculling",
    "moreculling",
    "scalablelux",
    "starlight",
    "simply_no_shading",
    "flat-lighting",
    "cirrus",
];

/// Those that make vanilla's world, ticks or network faster, or run another loader's mods.
const ENGINES: [&str; 10] = [
    "c2me",
    "lithium",
    "krypton",
    "noisium",
    "alternate_current",
    "alternate-current",
    "bandwidthoptimizer",
    "connector",
    "connectorextras",
    "sinytra_connector_crash_fix",
];

/// What a loader and its game are to a mod that needs them.
const THERE: [&str; 5] = ["minecraft", "java", "neoforge", "forge", "fml"];

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Why {
    /// Horizon draws the world itself.
    Renderer,
    /// Horizon has its own of what it does.
    Engine,
    /// It adds to this one, which is left out.
    AddsTo(String),
    /// It needs this one, which isn't there.
    Needs(String),
}

/// A jar left out, and why.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct LeftOut {
    pub jar: PathBuf,
    pub name: String,
    pub why: Why,
}

impl LeftOut {
    /// For the log.
    pub fn line(&self) -> String {
        let name = &self.name;
        match &self.why {
            Why::Renderer => {
                format!("{name} isn't needed: Horizon has its own renderer (left out)")
            }
            Why::Engine => format!("{name} isn't needed: Horizon has its own engine (left out)"),
            Why::AddsTo(id) => {
                format!("{name} isn't needed: it adds to {id}, which is left out (left out)")
            }
            Why::Needs(id) => {
                format!("{name} needs {id}, which isn't in the mods folder (left out)")
            }
        }
    }
}

#[derive(Clone, Debug, Default)]
struct Info {
    /// Its own mods' ids: the first is what it is called by.
    ids: Vec<String>,
    name: String,
    needs: Vec<String>,
    /// The ids it brings along (jars in the jar, `provides`).
    brings: Vec<String>,
    /// Whether what it needs is known to be all there is to know: a (Neo)Forge mod. Fabric's modules go by many names.
    strict: bool,
}

fn text(zip: &mut zip::ZipArchive<impl Read + Seek>, name: &str) -> Option<String> {
    let mut bytes = Vec::new();
    zip.by_name(name).ok()?.read_to_end(&mut bytes).ok()?;
    Some(String::from_utf8_lossy(&bytes).into_owned())
}

fn read(zip: &mut zip::ZipArchive<impl Read + Seek>, depth: u8) -> Info {
    let mut info = Info::default();
    let neoforge = text(zip, "META-INF/neoforge.mods.toml");
    // (NeoForge needs what doesn't say otherwise; Forge's always say.)
    let unsaid = neoforge.is_some();
    let toml = neoforge.or_else(|| text(zip, "META-INF/mods.toml"));
    if let Some(toml) = toml.and_then(|t| toml::from_str::<toml::Table>(&t).ok()) {
        info.strict = true;
        let mods = toml.get("mods").and_then(|m| m.as_array());
        for one in mods.into_iter().flatten() {
            if let Some(id) = one.get("modId").and_then(|i| i.as_str()) {
                info.ids.push(id.to_owned());
                if info.name.is_empty() {
                    info.name = one
                        .get("displayName")
                        .and_then(|n| n.as_str())
                        .unwrap_or(id)
                        .to_owned();
                }
            }
            let provides = one.get("provides").and_then(|p| p.as_array());
            info.brings.extend(
                provides
                    .into_iter()
                    .flatten()
                    .filter_map(|p| p.as_str().map(str::to_owned)),
            );
        }
        let needs = toml.get("dependencies").and_then(|d| d.as_table());
        for need in needs
            .into_iter()
            .flat_map(|d| d.values())
            .filter_map(|v| v.as_array())
            .flatten()
        {
            let required = need.get("type").and_then(|t| t.as_str()).map_or_else(
                || {
                    need.get("mandatory")
                        .and_then(|m| m.as_bool())
                        .unwrap_or(unsaid)
                },
                |t| t.eq_ignore_ascii_case("required"),
            );
            // (The hidden game is a client.)
            let server = need
                .get("side")
                .and_then(|s| s.as_str())
                .is_some_and(|s| s.eq_ignore_ascii_case("server"));
            if required
                && !server
                && let Some(id) = need.get("modId").and_then(|i| i.as_str())
            {
                info.needs.push(id.to_owned());
            }
        }
    } else if let Some(json) = text(zip, "fabric.mod.json")
        // Fabric's reader takes raw line breaks inside strings, and mods use them.
        .and_then(|t| {
            serde_json::from_str::<serde_json::Value>(&t.replace(['\n', '\r', '\t'], " ")).ok()
        })
    {
        info.ids.extend(json["id"].as_str().map(str::to_owned));
        info.name = json["name"]
            .as_str()
            .or(json["id"].as_str())
            .unwrap_or_default()
            .to_owned();
        info.needs.extend(
            json["depends"]
                .as_object()
                .into_iter()
                .flat_map(|d| d.keys().cloned()),
        );
        info.brings.extend(
            json["provides"]
                .as_array()
                .into_iter()
                .flatten()
                .filter_map(|p| p.as_str().map(str::to_owned)),
        );
    }
    let wrapping = info.ids.is_empty();
    let mut wrapped = Vec::new();
    if depth > 0 {
        let within: Vec<String> = zip
            .file_names()
            .filter(|n| n.starts_with("META-INF/") && n.ends_with(".jar"))
            .map(str::to_owned)
            .collect();
        for name in within {
            let mut bytes = Vec::new();
            if zip
                .by_name(&name)
                .is_ok_and(|mut f| f.read_to_end(&mut bytes).is_ok())
                && let Ok(mut inner) = zip::ZipArchive::new(std::io::Cursor::new(bytes))
            {
                let inner = read(&mut inner, depth - 1);
                // A jar that is only a wrapping (C2ME's OpenCL part): it is what is in it.
                if wrapping {
                    if info.name.is_empty() {
                        info.name.clone_from(&inner.name);
                    }
                    info.strict |= inner.strict;
                    info.needs.extend(inner.needs);
                    wrapped.extend(inner.ids.iter().cloned());
                }
                info.brings.extend(inner.ids);
                info.brings.extend(inner.brings);
            }
        }
    }
    // (Around one mod, as Connector's: that one. A bundle of several is none of them.)
    if wrapped.len() == 1 {
        info.ids = wrapped;
    }
    let Info { needs, brings, .. } = &mut info;
    needs.retain(|n| !brings.contains(n));
    info
}

fn read_jar(jar: &Path) -> Info {
    std::fs::File::open(jar)
        .ok()
        .and_then(|f| zip::ZipArchive::new(std::io::BufReader::new(f)).ok())
        .map(|mut z| read(&mut z, 3))
        .unwrap_or_default()
}

/// `jars` split into those a runtime starts with and those left out, in their order. Kept for the same jars.
pub fn split(jars: &[PathBuf]) -> (Vec<PathBuf>, Vec<LeftOut>) {
    type Split = (Vec<(PathBuf, u64)>, Vec<PathBuf>, Vec<LeftOut>);
    static KNOWN: Mutex<Vec<Split>> = Mutex::new(Vec::new());
    let stamp: Vec<(PathBuf, u64)> = jars
        .iter()
        .map(|j| (j.clone(), std::fs::metadata(j).map_or(0, |m| m.len())))
        .collect();
    let mut known = KNOWN.lock().unwrap_or_else(|e| e.into_inner());
    if let Some((_, kept, left)) = known.iter().find(|k| k.0 == stamp) {
        return (kept.clone(), left.clone());
    }
    let infos: Vec<Info> = jars.iter().map(|j| read_jar(j)).collect();
    let (kept, left) = split_infos(jars, &infos);
    known.push((stamp, kept.clone(), left.clone()));
    (kept, left)
}

fn split_infos(jars: &[PathBuf], infos: &[Info]) -> (Vec<PathBuf>, Vec<LeftOut>) {
    let mut why: Vec<Option<Why>> = infos
        .iter()
        .map(|info| {
            let is = |of: &[&str]| info.ids.iter().any(|id| of.contains(&id.as_str()));
            if is(&RENDERERS) {
                Some(Why::Renderer)
            } else if is(&ENGINES) {
                Some(Why::Engine)
            } else {
                None
            }
        })
        .collect();
    // What needs one left out goes too, and what needs that.
    loop {
        let ids = |of: bool| -> BTreeSet<&str> {
            let some = infos.iter().zip(&why).filter(|(_, w)| w.is_some() == of);
            some.flat_map(|(i, _)| i.ids.iter().chain(&i.brings))
                .map(String::as_str)
                .collect()
        };
        let (there, gone) = (ids(false), ids(true));
        let next = infos
            .iter()
            .zip(&why)
            .enumerate()
            .find_map(|(i, (info, w))| {
                let need = info.needs.iter().find(|n| {
                    !there.contains(n.as_str())
                        && !THERE.contains(&n.as_str())
                        && (gone.contains(n.as_str()) || info.strict)
                });
                let need = need.filter(|_| w.is_none())?;
                Some((
                    i,
                    if gone.contains(need.as_str()) {
                        Why::AddsTo(need.clone())
                    } else {
                        Why::Needs(need.clone())
                    },
                ))
            });
        let Some((i, reason)) = next else {
            break;
        };
        why[i] = Some(reason);
    }
    let (mut kept, mut left) = (Vec::new(), Vec::new());
    for ((jar, info), why) in jars.iter().zip(infos).zip(why) {
        match why {
            None => kept.push(jar.clone()),
            Some(why) => left.push(LeftOut {
                jar: jar.clone(),
                name: info.name.clone(),
                why,
            }),
        }
    }
    (kept, left)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn engine_mods_and_what_misses_its_own_are_left_out() {
        let mod_of = |id: &str, needs: &[&str], brings: &[&str], strict| Info {
            ids: vec![id.into()],
            name: id.to_uppercase(),
            needs: needs.iter().map(|n| (*n).into()).collect(),
            brings: brings.iter().map(|n| (*n).into()).collect(),
            strict,
        };
        let infos = [
            mod_of("create", &["neoforge", "flywheel"], &["flywheel"], true),
            mod_of("sodium", &[], &[], true),
            mod_of("sodium_extra", &["sodium"], &[], true),
            mod_of("options", &["sodium_extra"], &[], true),
            mod_of("continuity", &["minecraft", "fabric_api"], &[], true),
            mod_of("c2me", &[], &[], true),
            // A Fabric mod's modules aren't known by name: Fabric itself says what is missing.
            mod_of("visuality", &["fabric-api"], &[], false),
        ];
        let jars: Vec<PathBuf> = (0..infos.len())
            .map(|i| format!("{i}.jar").into())
            .collect();
        let (kept, left) = split_infos(&jars, &infos);
        assert_eq!(kept, [PathBuf::from("0.jar"), "6.jar".into()]);
        let why: Vec<(&str, Why)> = left
            .iter()
            .map(|l| (l.name.as_str(), l.why.clone()))
            .collect();
        assert_eq!(
            why,
            [
                ("SODIUM", Why::Renderer),
                ("SODIUM_EXTRA", Why::AddsTo("sodium".into())),
                ("OPTIONS", Why::AddsTo("sodium_extra".into())),
                ("CONTINUITY", Why::Needs("fabric_api".into())),
                ("C2ME", Why::Engine),
            ]
        );
    }
}
