//! Runs Horizon's own content check (`Content::read`) over the content made from the 1.7.10 mods:
//! `HORIZON_1710_CONTENT_FILE` is the facts `forge1710` wrote (its `HORIZON_1710_CONTENT`), `HORIZON_1710_MODS`
//! the folder of jars; the content is built in `HORIZON_1710_VALIDATE` (a folder of its own, emptied first).
//! Skipped when they are not set.
use horizon_mod_package::{Content, Manifest};
use std::path::PathBuf;

#[test]
fn content_made_from_1710_mods_passes_the_content_check() {
    let Some(root) = std::env::var_os("HORIZON_1710_VALIDATE").map(PathBuf::from) else {
        eprintln!("HORIZON_1710_VALIDATE is not set: skipped");
        return;
    };
    if let Some(file) = std::env::var_os("HORIZON_1710_CONTENT_FILE") {
        let content = std::fs::read_to_string(file).expect("the content facts");
        let jars: Vec<PathBuf> = std::fs::read_dir(std::env::var_os("HORIZON_1710_MODS").expect("HORIZON_1710_MODS"))
            .unwrap()
            .filter_map(|e| e.ok().map(|e| e.path()))
            .filter(|p| p.extension().is_some_and(|e| e == "jar"))
            .collect();
        let _ = std::fs::remove_dir_all(&root);
        let built = horizon_jvm_remote::content1710::build(&content, &jars, &root).expect("the content mods");
        println!("built: {built:?}");
    }
    let mut failed = 0;
    for entry in std::fs::read_dir(&root).expect("the content folder") {
        let dir = entry.unwrap().path();
        if !dir.join("horizon-mod.toml").is_file() {
            continue;
        }
        let manifest = match Manifest::parse(&std::fs::read_to_string(dir.join("horizon-mod.toml")).unwrap()) {
            Ok(m) => m,
            Err(e) => {
                println!("{}: manifest: {e:.800}", dir.display());
                failed += 1;
                continue;
            }
        };
        match Content::read(&dir, &manifest) {
            Ok(_) => println!("{}: content ok", dir.display()),
            Err(e) => {
                println!("{}: content: {e:.1500}", dir.display());
                failed += 1;
            }
        }
    }
    assert_eq!(failed, 0, "{failed} mod(s) failed the content check");
}
