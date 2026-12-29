//! Skyline in the launcher: the game built in its own checkout on this computer (this launcher's,
//! or `HORIZON_SKYLINE`'s), as an installed version, [`TAG`]. Its version folder only points at
//! the checkout: Play starts the newest build there with the checkout's own prepared files, so a
//! rebuild plays without another import. Its Java mods are always on, for every Minecraft version
//! it has a bridge for: with no jars for one, the game doesn't start that one's Java. It counts as an imported build (`build_import`):
//! unsigned, never updated, pruned or selected by an update.
//!
//! The first start that finds a checkout adds the version, and an instance for each folder of it
//! holding Java mods ([`packs`]), linked rather than copied. Removing them is respected: they
//! come back only with `horizon-launcher skyline add`.
use crate::backend::{self, CLIENT, COMPLETE};
use crate::i18n::{tr, trf};
use crate::instances::{self, Instance};
use serde::{Deserialize, Serialize};
use std::fs;
use std::path::{Path, PathBuf};
use std::process::Command;

/// Its version's tag: an imported build's, without a date.
pub const TAG: &str = "imported-skyline";
/// Where to find the checkout, over the one this launcher was built in.
const CHECKOUT_VAR: &str = "HORIZON_SKYLINE";
/// The checkout's path, in the launcher's data folder: kept when the version is removed.
const RECORD: &str = "skyline.json";
/// What a folder of the checkout may say about its instance ([`Pack`]).
const PACK: &str = "skyline-pack.json";
/// The build profiles whose game is played, the newest build of them first.
const PROFILES: [&str; 2] = ["fast", "release"];
/// What Skyline's game is started with unless the player set it: room for many mods' textures,
/// and no wait on the acquire fence.
const ENV: [(&str, &str); 2] = [
    ("HORIZON_MORE_SPRITE_ARRAYS", "1"),
    ("HORIZON_ACQUIRE_FENCE", "0"),
];

#[derive(Serialize, Deserialize)]
struct Record {
    checkout: PathBuf,
}

/// A folder's own words for its instance: its name and how its game starts.
#[derive(Default, Deserialize)]
#[serde(default)]
struct Pack {
    name: Option<String>,
    launch: crate::launch::Launch,
}

pub fn is(tag: &str) -> bool {
    tag == TAG
}

/// The checkout Skyline plays from, when `tag` is Skyline's version.
pub(crate) fn checkout_of(tag: &str) -> Option<PathBuf> {
    is(tag).then(recorded).flatten()
}

fn recorded() -> Option<PathBuf> {
    let text = fs::read(backend::data_dir().join(RECORD)).ok()?;
    let record: Record = serde_json::from_slice(&text).ok()?;
    Some(record.checkout)
}

fn builds(checkout: &Path) -> impl Iterator<Item = PathBuf> + '_ {
    PROFILES
        .iter()
        .map(|profile| checkout.join("target").join(profile).join(CLIENT))
}

/// The checkout's newest build.
fn newest_build(checkout: &Path) -> Option<PathBuf> {
    builds(checkout)
        .filter_map(|p| Some((fs::metadata(&p).ok()?.modified().ok()?, p)))
        .max()
        .map(|(_, p)| p)
}

/// The game Play starts when `tag` is Skyline's version (where it would be, before a build).
pub(crate) fn program_of(tag: &str) -> Option<PathBuf> {
    let checkout = checkout_of(tag)?;
    newest_build(&checkout).or_else(|| builds(&checkout).next())
}

/// Whether `program` is Skyline's game.
pub(crate) fn is_program(program: &Path) -> bool {
    recorded().is_some_and(|checkout| builds(&checkout).any(|p| p == program))
}

/// Whether `instance` plays Skyline.
pub fn plays(instance: &Instance) -> bool {
    instance.java.is_none() && instance.version.as_deref().is_some_and(is)
}

/// Err for Skyline's version: its checkout holds its game files, which the launcher only reads.
pub(crate) fn refuse_prepare(tag: &str) -> Result<(), String> {
    match checkout_of(tag) {
        None if !is(tag) => Ok(()),
        folder => Err(trf(
            "Skyline plays with the game files in its own folder ({folder}): prepare them there (docs/skyline-dev.md).",
            &[(
                "folder",
                &folder.unwrap_or_default().display().to_string(),
            )],
        )),
    }
}

/// `instances::apply`'s hook: [`ENV`] for Skyline's game, under what the player set.
pub(crate) fn apply(cmd: &mut Command) {
    if !is_program(Path::new(cmd.get_program())) {
        return;
    }
    for (key, value) in ENV {
        if std::env::var_os(key).is_none() {
            cmd.env(key, value);
        }
    }
}

/// Ok when `folder` is a Skyline checkout with a game built in it.
fn check(folder: &Path) -> Result<(), String> {
    if !folder.join("docs/skyline.md").is_file() || !folder.join("research-lock.json").is_file() {
        return Err(trf(
            "{folder} is not a Skyline checkout.",
            &[("folder", &folder.display().to_string())],
        ));
    }
    if newest_build(folder).is_none() {
        return Err(trf(
            "Skyline has no game built in {folder} yet: build it first (docs/skyline-dev.md).",
            &[("folder", &folder.display().to_string())],
        ));
    }
    Ok(())
}

/// Installs the version that plays `checkout` (default: `HORIZON_SKYLINE`'s, else the one
/// recorded, else this launcher's own), and links its packs' folders as instances. Returns the
/// instances made.
pub fn add(checkout: Option<&Path>) -> Result<Vec<Instance>, String> {
    let checkout = checkout
        .map(Path::to_path_buf)
        .or_else(from_env)
        .or_else(recorded)
        .unwrap_or_else(own);
    let checkout = backend::plain(
        checkout
            .canonicalize()
            .map_err(|e| format!("{}: {e}", checkout.display()))?,
    );
    check(&checkout)?;
    let dir = backend::version_dir(TAG);
    fs::create_dir_all(&dir).map_err(|e| format!("{}: {e}", dir.display()))?;
    fs::copy(
        checkout.join("research-lock.json"),
        dir.join("research-lock.json"),
    )
    .map_err(|e| e.to_string())?;
    let record = serde_json::to_vec_pretty(&Record {
        checkout: checkout.clone(),
    })
    .map_err(|e| e.to_string())?;
    let file = backend::data_dir().join(RECORD);
    fs::write(&file, record).map_err(|e| format!("{}: {e}", file.display()))?;
    fs::write(dir.join(COMPLETE), "").map_err(|e| e.to_string())?;
    backend::forget_prepared();
    let homes: Vec<_> = instances::list()
        .iter()
        .filter_map(|i| i.home.canonicalize().ok())
        .collect();
    packs(&checkout)
        .into_iter()
        .filter(|pack| !pack.canonicalize().is_ok_and(|p| homes.contains(&p)))
        .map(|pack| link(&pack, None))
        .collect()
}

fn from_env() -> Option<PathBuf> {
    std::env::var_os(CHECKOUT_VAR)
        .filter(|v| !v.is_empty())
        .map(PathBuf::from)
}

/// The checkout this launcher was built in.
fn own() -> PathBuf {
    Path::new(env!("CARGO_MANIFEST_DIR"))
        .parent()
        .map(Path::to_path_buf)
        .unwrap_or_default()
}

/// The window's start: Skyline added the first time a checkout with a built game is found.
pub fn at_startup() {
    if cfg!(test) || recorded().is_some() || check(&from_env().unwrap_or_else(own)).is_err() {
        return;
    }
    if let Err(e) = add(None) {
        eprintln!("Skyline is not added: {e}");
    }
}

/// The folders of `checkout` that are game folders with Java mods in them, by name.
fn packs(checkout: &Path) -> Vec<PathBuf> {
    let mut found: Vec<_> = fs::read_dir(checkout)
        .into_iter()
        .flatten()
        .flatten()
        .map(|e| e.path())
        .filter(|p| p.is_dir() && p.join("saves").is_dir() && has_java_mods(p))
        .collect();
    found.sort();
    found
}

/// Whether one of `home`'s Java mods folders (`mods-java/`, `mods-java-neoforge-1.21.1/`…) has a jar.
fn has_java_mods(home: &Path) -> bool {
    let entries = |dir: &Path| fs::read_dir(dir).into_iter().flatten().flatten();
    entries(home)
        .filter(|e| {
            e.file_name()
                .to_string_lossy()
                .starts_with(crate::java_mods::DIR)
        })
        .any(|dir| entries(&dir.path()).any(|e| e.path().extension().is_some_and(|x| x == "jar")))
}

/// Makes `folder`, a game folder where it is, an instance that plays Skyline: its worlds, mods
/// and settings stay there. Named `name`, else as its [`PACK`] or its folder.
pub fn link(folder: &Path, name: Option<&str>) -> Result<Instance, String> {
    if !backend::is_installed(TAG) {
        return Err(tr("Add Skyline first: horizon-launcher skyline add").into());
    }
    let pack: Pack = match fs::read(folder.join(PACK)) {
        Ok(text) => serde_json::from_slice(&text)
            .map_err(|e| format!("{}: {e}", folder.join(PACK).display()))?,
        Err(_) => Pack::default(),
    };
    let own = folder
        .file_name()
        .map(|n| n.to_string_lossy().into_owned())
        .unwrap_or_default();
    let name = name.map(str::to_owned).or(pack.name).unwrap_or(own);
    instances::link(&name, folder, |meta| {
        meta.version = Some(TAG.into());
        meta.launch = pack.launch;
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn put(path: &Path) {
        fs::create_dir_all(path.parent().unwrap()).unwrap();
        fs::write(path, "{}").unwrap();
    }

    /// Adding a checkout makes the version play the build and files in it, and its pack an
    /// instance on the pack's own folder, which deleting the instance leaves alone.
    #[cfg(unix)]
    #[test]
    fn a_checkout_plays_from_where_it_is_and_keeps_its_packs() {
        let scratch = tempfile::tempdir().unwrap();
        let root = scratch.path().canonicalize().unwrap();
        assert!(add(Some(&root)).is_err());
        put(&root.join("docs/skyline.md"));
        put(&root.join("research-lock.json"));
        assert!(add(Some(&root)).is_err(), "nothing built yet");
        let game = root.join("target/fast").join(CLIENT);
        put(&game);
        let world = root.join("pack/saves/World/level.dat");
        put(&world);
        put(&root.join("pack/mods-java-neoforge-1.21.1/a.jar"));
        fs::write(
            root.join("pack").join(PACK),
            r#"{"name": "My Pack", "launch": {"args": "--dark-guis"}}"#,
        )
        .unwrap();

        let made = add(Some(&root)).unwrap();
        assert_eq!(made.len(), 1);
        assert_eq!(made[0].name, "My Pack");
        assert_eq!(made[0].launch.args, "--dark-guis");
        assert!(plays(&made[0]));
        assert!(add(None).unwrap().is_empty(), "added once");
        assert_eq!(backend::client_program(TAG), game);
        assert!(backend::resources(TAG).starts_with(root.join(".local")));

        assert!(made[0].java_mods, "its Java mods are on without a switch");

        instances::delete(&made[0].id).unwrap();
        assert!(world.is_file());
        assert!(!instances::list().iter().any(|i| i.name == "My Pack"));
        backend::remove_version(TAG).unwrap();
        assert!(game.is_file());
    }
}
