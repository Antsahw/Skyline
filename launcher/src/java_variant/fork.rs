//! The Fabric mods builds of the java-bridge fork ([`java_release`]), signed with the fork's key:
//! Horizon's own releases have none.
use super::{asset, download_into, no_build_here, CLIENT};
use crate::{backend, java_release};

/// Installs the java-bridge fork's own Fabric mods build ([`java_release`]) as installed
/// version `tag`'s: signed with the fork's key, and only when `tag` prepares the files it reads.
pub fn install_from_fork(tag: &str, progress: impl Fn(f32)) -> Result<(), String> {
    let asset = asset().ok_or_else(no_build_here)?;
    let version = backend::version_dir(tag);
    if !version.join(CLIENT).is_file() {
        return Err(format!("{tag} is not installed."));
    }
    let keys = java_release::keys();
    let fetch = small;
    let manifest = java_release::manifest(&keys, &fetch)?;
    java_release::fits(&manifest, java_release::prepared_format(&version), tag)?;
    let sha256 = java_release::digest(asset, &keys, &fetch)?;
    let url = java_release::asset_url(asset);
    download_into(
        tag,
        &url,
        &sha256,
        &java_release::marker(&manifest),
        &progress,
    )
}

/// `url`'s small file whole; None on a 404.
fn small(url: &str) -> Result<Option<Vec<u8>>, String> {
    use std::io::Read;
    let Some(response) = crate::dist::open(url)? else {
        return Ok(None);
    };
    let mut body = Vec::new();
    crate::dist::AtMost::new(response.into_reader(), 1 << 20, url)
        .read_to_end(&mut body)
        .map_err(|e| format!("Download interrupted: {e}"))?;
    Ok(Some(body))
}
