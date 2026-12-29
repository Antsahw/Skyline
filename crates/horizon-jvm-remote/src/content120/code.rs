//! What the 1.20.1 mods make in code rather than ship as files, made into the files Horizon
//! reads: the resources of runtime resource packs ([`add_runtime_packs`]: ARRP's, which Medieval
//! Weapons makes its weapons' models in), and the items whose model is their renderer
//! ([`code_items`]: `builtin/entity`, Epic Knights' shields), drawn once by that renderer and
//! written as a model of flat elements on the textures it drew with.

use serde_json::{Map, Value, json};
use std::collections::BTreeMap;
use std::path::{Path, PathBuf};

/// Within this much (model units, sixteenths of a block) two coordinates are the same.
const EPS: f32 = 1e-3;

/// What the mods make in code (the runtime's `runtimePacks`, written into `dir` as
/// `<owner>/assets/<ns>/...` and `<owner>/data/<ns>/...`), added to the jar in `mods` of the mod
/// the owner names, so the carry-over takes them as the mod's own. A file the jar has stays the
/// jar's. How many files were added.
pub(crate) fn add_runtime_packs(
    written: &str,
    dir: &Path,
    mods: &Path,
    log: &dyn Fn(String),
) -> usize {
    let Ok(Value::Object(owners)) = serde_json::from_str(written) else {
        return 0;
    };
    if owners.is_empty() {
        return 0;
    }
    let jars = owned(mods);
    let mut added = 0;
    for owner in owners.keys() {
        let Some(jar) = jar_of(&jars, owner) else {
            log(format!(
                "made in code for {owner}, which is no mod's: left out"
            ));
            continue;
        };
        let root = dir.join(owner);
        let mut files = Vec::new();
        collect(&root, &mut files);
        let extra: Vec<(String, PathBuf)> = files
            .into_iter()
            .filter_map(|f| {
                let rel = f
                    .strip_prefix(&root)
                    .ok()?
                    .to_string_lossy()
                    .replace('\\', "/");
                Some((rel, f))
            })
            .collect();
        match add_to_jar(jar, &extra) {
            Ok(n) => added += n,
            Err(e) => log(format!("{}: {e}", jar.display())),
        }
    }
    added
}

/// A jar, the ids of the mods it names and the namespaces it has block states in.
struct Owned {
    jar: PathBuf,
    ids: Vec<String>,
    namespaces: std::collections::HashSet<String>,
}

/// The jars in `mods` and whose they are.
fn owned(mods: &Path) -> Vec<Owned> {
    use std::io::Read;
    let mut out = Vec::new();
    for jar in std::fs::read_dir(mods)
        .into_iter()
        .flatten()
        .flatten()
        .map(|e| e.path())
    {
        let Ok(bytes) = std::fs::read(&jar) else {
            continue;
        };
        let Ok(mut zip) = zip::ZipArchive::new(std::io::Cursor::new(&bytes[..])) else {
            continue;
        };
        let mut ids: Vec<String> = super::mod_json(&mut zip)
            .and_then(|j| Some(j["id"].as_str()?.to_owned()))
            .into_iter()
            .collect();
        for toml in ["META-INF/neoforge.mods.toml", "META-INF/mods.toml"] {
            let mut text = String::new();
            if zip
                .by_name(toml)
                .is_ok_and(|mut e| e.read_to_string(&mut text).is_ok())
            {
                ids.extend(toml_ids(&text));
            }
        }
        let namespaces = zip
            .file_names()
            .filter_map(|n| n.strip_prefix("assets/")?.split_once("/blockstates/"))
            .map(|(ns, _)| ns.to_owned())
            .collect();
        out.push(Owned {
            jar,
            ids,
            namespaces,
        });
    }
    out
}

/// The `modId` of each `[[mods]]` table of a Forge or NeoForge manifest.
fn toml_ids(text: &str) -> Vec<String> {
    let mut mods = false;
    let mut out = Vec::new();
    for line in text.lines().map(str::trim) {
        if line.starts_with('[') {
            mods = line.replace(' ', "").starts_with("[[mods]]");
        } else if mods && let Some((key, value)) = line.split_once('=') {
            let value = value.split('#').next().unwrap_or(value).trim();
            if key.trim() == "modId" {
                out.push(value.trim_matches(|c| c == '"' || c == '\'').to_owned());
            }
        }
    }
    out
}

/// The jar that names the mod `id`, or else one with block states in that namespace.
fn jar_of<'a>(jars: &'a [Owned], id: &str) -> Option<&'a Path> {
    jars.iter()
        .find(|o| o.ids.iter().any(|i| i == id))
        .or_else(|| jars.iter().find(|o| o.namespaces.contains(id)))
        .map(|o| o.jar.as_path())
}

/// Every file under `dir`, at any depth.
pub(super) fn collect(dir: &Path, out: &mut Vec<PathBuf>) {
    let Ok(entries) = std::fs::read_dir(dir) else {
        return;
    };
    for entry in entries.flatten() {
        let path = entry.path();
        if path.is_dir() {
            collect(&path, out);
        } else {
            out.push(path);
        }
    }
}

/// `jar` rewritten with `extra` (name in the jar, file) added where it has no such entry.
fn add_to_jar(jar: &Path, extra: &[(String, PathBuf)]) -> Result<usize, String> {
    use std::io::Write;
    let bytes = std::fs::read(jar).map_err(|e| e.to_string())?;
    let mut zip =
        zip::ZipArchive::new(std::io::Cursor::new(&bytes[..])).map_err(|e| e.to_string())?;
    let mut out = zip::ZipWriter::new(std::io::Cursor::new(Vec::new()));
    let mut names = std::collections::HashSet::new();
    for i in 0..zip.len() {
        let entry = zip.by_index_raw(i).map_err(|e| e.to_string())?;
        names.insert(entry.name().to_owned());
        out.raw_copy_file(entry).map_err(|e| e.to_string())?;
    }
    let options: zip::write::FileOptions<'_, ()> =
        zip::write::FileOptions::default().compression_method(zip::CompressionMethod::Deflated);
    let mut added = 0;
    for (name, file) in extra {
        if names.contains(name) {
            continue;
        }
        let body = std::fs::read(file).map_err(|e| e.to_string())?;
        out.start_file(name.as_str(), options)
            .map_err(|e| e.to_string())?;
        out.write_all(&body).map_err(|e| e.to_string())?;
        added += 1;
    }
    let bytes = out.finish().map_err(|e| e.to_string())?.into_inner();
    std::fs::write(jar, bytes).map_err(|e| e.to_string())?;
    Ok(added)
}

/// The items whose model is their code (the runtime's `codeItems`: `{item: [mesh]}`, each mesh
/// `{"tex", "v"}` with nine numbers a vertex, four vertices a quad, in block units around the
/// item cube's centre; the textures written into `textures` by their resource path) as models
/// Horizon draws: the item's model, and each model its overrides switch to that is drawn by code
/// too, rewritten as flat elements, one a quad, keeping the display transforms the model had
/// through its parents. The textures are copied beside the mod's item textures
/// (`item/horizon_code/<ns>/<path>`). A quad that is not a rectangle can't be an element and is
/// left out. How many items.
pub(crate) fn code_items(
    drawn: &str,
    textures: &Path,
    carried: &[PathBuf],
    log: &dyn Fn(String),
) -> usize {
    let Ok(Value::Object(mut items)) = serde_json::from_str(drawn) else {
        return 0;
    };
    // The display transforms the items' own code applies (a model's `applyTransform`), for an
    // item whose model files give none.
    let code_display = match items.remove("__display__") {
        Some(Value::Object(d)) => d,
        _ => Map::new(),
    };
    let mut written = 0;
    let mut left_out = 0;
    for (id, meshes) in items {
        let Some((ns, path)) = id.split_once(':') else {
            continue;
        };
        let Some(carry) = super::carrying(carried, ns) else {
            continue;
        };
        let assets = carry.join("assets").join(ns);
        let model_file = assets.join("models/item").join(format!("{path}.json"));
        // One with no file of its own at all is held and shown as its code says, or as any flat item.
        let model = read_json(&model_file).unwrap_or_else(|| {
            if code_display.contains_key(&id) {
                json!({})
            } else {
                flat_item()
            }
        });
        let mut texture_names = Map::new();
        let mut elements = Vec::new();
        for (k, mesh) in meshes.as_array().into_iter().flatten().enumerate() {
            let Some(tex) = mesh["tex"].as_str() else {
                continue;
            };
            let Some(sprite) = copy_texture(tex, textures, &assets) else {
                continue;
            };
            let key = format!("c{k}");
            texture_names.insert(key.clone(), json!(format!("{ns}:{sprite}")));
            let v: Vec<f32> = mesh["v"]
                .as_array()
                .into_iter()
                .flatten()
                .filter_map(|n| n.as_f64().map(|n| n as f32))
                .collect();
            for quad in v.chunks_exact(36) {
                let corners: [([f32; 3], [f32; 2]); 4] = std::array::from_fn(|i| {
                    let at = &quad[i * 9..];
                    (
                        [
                            (at[0] + 0.5) * 16.0,
                            (at[1] + 0.5) * 16.0,
                            (at[2] + 0.5) * 16.0,
                        ],
                        [at[3] * 16.0, at[4] * 16.0],
                    )
                });
                match element(&corners, &key) {
                    Some(e) => elements.push(e),
                    None => left_out += 1,
                }
            }
        }
        if elements.is_empty() {
            continue;
        }
        if let Some(first) = texture_names.values().next().cloned() {
            texture_names.entry("particle".to_owned()).or_insert(first);
        }
        let rewrite = |file: &Path, model: &Value| {
            let mut out = Map::new();
            out.insert("textures".into(), Value::Object(texture_names.clone()));
            out.insert("elements".into(), Value::Array(elements.clone()));
            let (mut display, mut gui_light) = inherited(model, &carry.join("assets"));
            if display.is_empty()
                && let Some(Value::Object(d)) = code_display.get(&id)
            {
                display = d.clone();
                gui_light = display.remove("gui_light").or(gui_light);
            }
            if !display.is_empty() {
                out.insert("display".into(), Value::Object(display));
            }
            if let Some(light) = gui_light {
                out.insert("gui_light".into(), light);
            }
            if let Some(overrides) = model.get("overrides") {
                out.insert("overrides".into(), overrides.clone());
            }
            std::fs::write(file, Value::Object(out).to_string()).is_ok()
        };
        let _ = std::fs::create_dir_all(assets.join("models/item"));
        if !rewrite(&model_file, &model) {
            continue;
        }
        let definition = assets.join("items").join(format!("{path}.json"));
        if !definition.exists() {
            let _ = std::fs::create_dir_all(assets.join("items"));
            let model =
                json!({"model": {"type": "minecraft:model", "model": format!("{ns}:item/{path}")}});
            let _ = std::fs::write(definition, model.to_string());
        }
        written += 1;
        // The models its overrides switch to (a shield raised), drawn by code as it is.
        for o in model["overrides"].as_array().into_iter().flatten() {
            let Some((tns, tpath)) = o["model"].as_str().and_then(|m| m.split_once(':')) else {
                continue;
            };
            let file = carry
                .join("assets")
                .join(tns)
                .join("models")
                .join(format!("{tpath}.json"));
            if let Some(target) = read_json(&file)
                && reaches_builtin(&target, &carry.join("assets"))
            {
                rewrite(&file, &target);
            }
        }
    }
    if left_out > 0 {
        log(format!(
            "{left_out} quad(s) of items drawn by code are no rectangles, left out"
        ));
    }
    written
}

/// How a flat item is held and shown (`item/generated`).
fn flat_item() -> Value {
    json!({"gui_light": "front", "display": {
        "ground": {"translation": [0, 2, 0], "scale": [0.5, 0.5, 0.5]},
        "head": {"rotation": [0, 180, 0], "translation": [0, 13, 7]},
        "thirdperson_righthand": {"translation": [0, 3, 1], "scale": [0.55, 0.55, 0.55]},
        "firstperson_righthand": {"rotation": [0, -90, 25], "translation": [1.13, 3.2, 1.13], "scale": [0.68, 0.68, 0.68]},
        "fixed": {"rotation": [0, 180, 0]},
    }})
}

fn read_json(file: &Path) -> Option<Value> {
    serde_json::from_slice(&std::fs::read(file).ok()?).ok()
}

/// A model's parent as a file under `assets`, or None for `builtin/...` and models the carry
/// doesn't hold.
fn parent_of(model: &Value, assets: &Path) -> Option<(String, Value)> {
    let parent = model["parent"].as_str()?;
    let (ns, path) = parent.split_once(':').unwrap_or(("minecraft", parent));
    let file = assets.join(ns).join("models").join(format!("{path}.json"));
    Some((parent.to_owned(), read_json(&file)?))
}

/// Whether a model's parents end in `builtin/entity`.
fn reaches_builtin(model: &Value, assets: &Path) -> bool {
    let mut at = model.clone();
    for _ in 0..16 {
        if at["parent"]
            .as_str()
            .is_some_and(|p| p.trim_start_matches("minecraft:") == "builtin/entity")
        {
            return true;
        }
        match parent_of(&at, assets) {
            Some((_, p)) => at = p,
            None => return false,
        }
    }
    false
}

/// The display transforms a model has, its own over its parents', and its `gui_light`.
fn inherited(model: &Value, assets: &Path) -> (Map<String, Value>, Option<Value>) {
    let mut chain = vec![model.clone()];
    for _ in 0..16 {
        match parent_of(chain.last().expect("one"), assets) {
            Some((_, p)) => chain.push(p),
            None => break,
        }
    }
    let mut display = Map::new();
    let mut gui_light = None;
    for m in chain.iter().rev() {
        if let Some(d) = m["display"].as_object() {
            for (k, v) in d {
                display.insert(k.clone(), v.clone());
            }
        }
        if let Some(l) = m.get("gui_light") {
            gui_light = Some(l.clone());
        }
    }
    (display, gui_light)
}

/// `tex` (`ns:textures/path.png`, as the runtime wrote it under `textures`) copied into
/// `assets/textures/item/horizon_code/<ns>/<path>.png`: its sprite name, `item/horizon_code/...`.
fn copy_texture(tex: &str, textures: &Path, assets: &Path) -> Option<String> {
    let (ns, path) = tex.split_once(':')?;
    let from = textures.join(ns).join(path);
    let inner = path.strip_prefix("textures/")?.strip_suffix(".png")?;
    let sprite = format!("item/horizon_code/{ns}/{inner}");
    let to = assets.join("textures").join(format!("{sprite}.png"));
    if !to.is_file() {
        std::fs::create_dir_all(to.parent()?).ok()?;
        std::fs::copy(&from, &to).ok()?;
        let meta = from.with_extension("png.mcmeta");
        if meta.is_file() {
            let _ = std::fs::copy(&meta, to.with_extension("png.mcmeta"));
        }
    }
    Some(sprite)
}

/// The corners of a face as vanilla bakes an element's face (`FaceInfo`): which of `from` (0)
/// or `to` (1) each axis takes, corner by corner. Directions in the order down, up, north,
/// south, west, east.
const CORNERS: [[[usize; 3]; 4]; 6] = [
    [[0, 0, 1], [0, 0, 0], [1, 0, 0], [1, 0, 1]],
    [[0, 1, 0], [0, 1, 1], [1, 1, 1], [1, 1, 0]],
    [[1, 1, 0], [1, 0, 0], [0, 0, 0], [0, 1, 0]],
    [[0, 1, 1], [0, 0, 1], [1, 0, 1], [1, 1, 1]],
    [[0, 1, 0], [0, 0, 0], [0, 0, 1], [0, 1, 1]],
    [[1, 1, 1], [1, 0, 1], [1, 0, 0], [1, 1, 0]],
];
const NAMES: [&str; 6] = ["down", "up", "north", "south", "west", "east"];

/// A quad (positions and UVs in model units) as a flat element with the one face, on texture
/// `#key`, turned about its middle when it lies on none of the block's axes: None when it is no
/// rectangle, lies outside what a model may hold, or its UVs are no rotation or flip of a face's.
fn element(quad: &[([f32; 3], [f32; 2]); 4], key: &str) -> Option<Value> {
    flat(quad, key).or_else(|| tilted(quad, key))
}

/// [`element`] of a rectangle off the axes: as it is seen along itself, a north face, and the
/// turn from there (x, then y, then z, as vanilla reads an element's `x`, `y` and `z`).
fn tilted(quad: &[([f32; 3], [f32; 2]); 4], key: &str) -> Option<Value> {
    const OFF: f32 = 0.02;
    let p = quad.map(|(p, _)| glam::Vec3::from_array(p));
    if ((p[0] + p[2]) - (p[1] + p[3])).abs().max_element() > OFF {
        return None;
    }
    // A north face's corners go down its east side, then along to the west.
    let (along, up) = (p[1] - p[2], p[0] - p[1]);
    let (x, y) = (along.try_normalize()?, up.try_normalize()?);
    if along.length() < OFF || up.length() < OFF || x.dot(y).abs() > 0.01 {
        return None;
    }
    let z = x.cross(y);
    let middle = (p[0] + p[2]) / 2.0;
    let half = glam::Vec3::new(along.length(), up.length(), 0.0) / 2.0;
    let corner = |sx: f32, sy: f32| (middle + half * glam::Vec3::new(sx, sy, 0.0)).to_array();
    let seen = [
        (corner(1.0, 1.0), quad[0].1),
        (corner(1.0, -1.0), quad[1].1),
        (corner(-1.0, -1.0), quad[2].1),
        (corner(-1.0, 1.0), quad[3].1),
    ];
    let mut out = flat(&seen, key)?;
    let (ax, ay, az) = if x.z.abs() > 0.9999 {
        // Straight up or down: one turn of the other two is enough.
        ((-z.y).atan2(y.y), (-x.z).clamp(-1.0, 1.0).asin(), 0.0)
    } else {
        (y.z.atan2(z.z), (-x.z).asin(), x.y.atan2(x.x))
    };
    out["rotation"] = json!({"origin": middle.to_array(), "x": ax.to_degrees(), "y": ay.to_degrees(), "z": az.to_degrees()});
    Some(out)
}

/// [`element`] of a rectangle on one of the block's axes.
fn flat(quad: &[([f32; 3], [f32; 2]); 4], key: &str) -> Option<Value> {
    let p = quad.map(|(p, _)| p);
    let lo: [f32; 3] = std::array::from_fn(|a| p.iter().map(|v| v[a]).fold(f32::MAX, f32::min));
    let hi: [f32; 3] = std::array::from_fn(|a| p.iter().map(|v| v[a]).fold(f32::MIN, f32::max));
    let axis = (0..3).find(|&a| hi[a] - lo[a] < EPS)?;
    if (0..3).any(|a| a != axis && hi[a] - lo[a] < EPS) {
        return None;
    }
    if lo
        .iter()
        .chain(hi.iter())
        .any(|&c| !(-16.0..=32.0).contains(&c))
    {
        return None;
    }
    // A rectangle: every corner on a corner of the bounds.
    let on_corner =
        |v: &[f32; 3]| (0..3).all(|a| (v[a] - lo[a]).abs() < EPS || (v[a] - hi[a]).abs() < EPS);
    if !p.iter().all(on_corner) {
        return None;
    }
    let n = {
        let a: [f32; 3] = std::array::from_fn(|i| p[1][i] - p[0][i]);
        let b: [f32; 3] = std::array::from_fn(|i| p[2][i] - p[0][i]);
        [
            a[1] * b[2] - a[2] * b[1],
            a[2] * b[0] - a[0] * b[2],
            a[0] * b[1] - a[1] * b[0],
        ][axis]
    };
    if n.abs() < EPS * EPS {
        return None;
    }
    let direction = match (axis, n > 0.0) {
        (1, false) => 0,
        (1, true) => 1,
        (2, false) => 2,
        (2, true) => 3,
        (0, false) => 4,
        _ => 5,
    };
    let (from, to) = (lo, hi);
    // The UV each of the face's corners has, from the quad's vertex there.
    let uv_at: Vec<[f32; 2]> = CORNERS[direction]
        .iter()
        .map(|sel| {
            let at: [f32; 3] = std::array::from_fn(|a| if sel[a] == 0 { from[a] } else { to[a] });
            quad.iter()
                .find(|(v, _)| (0..3).all(|a| (v[a] - at[a]).abs() < EPS))
                .map(|(_, uv)| *uv)
        })
        .collect::<Option<_>>()?;
    let close = |a: [f32; 2], b: [f32; 2]| (a[0] - b[0]).abs() < EPS && (a[1] - b[1]).abs() < EPS;
    for rotation in 0..4 {
        // Corner i takes bounds' corner (i + rotation) % 4: 0 (u1 v1), 1 (u1 v2), 2 (u2 v2), 3 (u2 v1).
        let of = |c: usize| uv_at[(c + 4 - rotation) % 4];
        let (a, b) = (of(0), of(2));
        if close(of(1), [a[0], b[1]]) && close(of(3), [b[0], a[1]]) {
            let r = |x: f32| (x * 1000.0).round() / 1000.0;
            let mut faces = BTreeMap::new();
            faces.insert(
                NAMES[direction],
                json!({"uv": [r(a[0]), r(a[1]), r(b[0]), r(b[1])], "rotation": rotation * 90,
                       "texture": format!("#{key}")}),
            );
            let r3 = |v: [f32; 3]| v.map(r);
            return Some(json!({"from": r3(from), "to": r3(to), "shade": true, "faces": faces}));
        }
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    /// A north face drawn the way vanilla bakes one, its UVs [2, 4, 6, 12] turned each of the
    /// four ways: comes back as a face that bakes the same UV at every corner.
    #[test]
    fn a_quad_on_an_axis_is_the_face_it_was_baked_from() {
        let (from, to) = ([1.0, 2.0, 5.0], [9.0, 14.0, 5.0]);
        let at = |sel: [usize; 3]| -> [f32; 3] {
            std::array::from_fn(|a| if sel[a] == 0 { from[a] } else { to[a] })
        };
        let corner_uv = |bounds: [f32; 4], c: usize| {
            [
                bounds[if c < 2 { 0 } else { 2 }],
                bounds[if c == 0 || c == 3 { 1 } else { 3 }],
            ]
        };
        for rotation in 0..4 {
            let quad: [([f32; 3], [f32; 2]); 4] = std::array::from_fn(|i| {
                (
                    at(CORNERS[2][i]),
                    corner_uv([2.0, 4.0, 6.0, 12.0], (i + rotation) % 4),
                )
            });
            let e = element(&quad, "c0").expect("an element");
            assert_eq!(e["from"], json!([1.0, 2.0, 5.0]));
            assert_eq!(e["to"], json!([9.0, 14.0, 5.0]));
            let face = &e["faces"]["north"];
            let bounds: Vec<f32> = face["uv"]
                .as_array()
                .unwrap()
                .iter()
                .map(|v| v.as_f64().unwrap() as f32)
                .collect();
            let turn = face["rotation"].as_u64().unwrap() as usize / 90;
            for (i, (_, uv)) in quad.iter().enumerate() {
                let baked = corner_uv([bounds[0], bounds[1], bounds[2], bounds[3]], (i + turn) % 4);
                assert_eq!(baked, *uv, "corner {i} of {e}");
            }
        }
    }

    /// A quad tilted off the axes is an element turned to where it was: its corners, turned as
    /// vanilla turns an element (about its origin, x then y then z), are the quad's.
    #[test]
    fn a_tilted_quad_is_a_turned_element() {
        let turn = glam::Mat3::from_rotation_z(0.4)
            * glam::Mat3::from_rotation_y(-1.1)
            * glam::Mat3::from_rotation_x(2.3);
        let straight_down = glam::Mat3::from_rotation_z(0.7)
            * glam::Mat3::from_rotation_y(std::f32::consts::FRAC_PI_2);
        for turn in [turn, straight_down] {
            let at = |x: f32, y: f32| {
                (glam::Vec3::new(5.0, 7.0, 9.0) + turn * glam::Vec3::new(x, y, 1.0)).to_array()
            };
            let quad = [
                (at(3.0, 2.0), [2.0, 4.0]),
                (at(3.0, -2.0), [2.0, 12.0]),
                (at(-3.0, -2.0), [6.0, 12.0]),
                (at(-3.0, 2.0), [6.0, 4.0]),
            ];
            let e = element(&quad, "c0").expect("an element");
            let read = |v: &Value| -> glam::Vec3 {
                glam::Vec3::from_array(std::array::from_fn(|i| v[i].as_f64().unwrap() as f32))
            };
            let (from, to, origin) = (
                read(&e["from"]),
                read(&e["to"]),
                read(&e["rotation"]["origin"]),
            );
            let angle = |k: &str| (e["rotation"][k].as_f64().unwrap() as f32).to_radians();
            let turned = glam::Mat3::from_rotation_z(angle("z"))
                * glam::Mat3::from_rotation_y(angle("y"))
                * glam::Mat3::from_rotation_x(angle("x"));
            for (sel, (corner, _)) in CORNERS[2].iter().zip(&quad) {
                let v = glam::Vec3::from_array(std::array::from_fn(|a| {
                    if sel[a] == 0 { from[a] } else { to[a] }
                }));
                let is = origin + turned * (v - origin);
                assert!(
                    (is - glam::Vec3::from_array(*corner)).length() < 0.01,
                    "{is} for {corner:?} of {e}"
                );
            }
            assert_eq!(e["faces"]["north"]["uv"], json!([2.0, 4.0, 6.0, 12.0]));
        }
    }

    /// Four corners of no rectangle can't be an element.
    #[test]
    fn a_quad_that_is_no_rectangle_is_left_out() {
        let quad = [
            ([0.0, 0.0, 0.0], [0.0, 0.0]),
            ([0.0, 4.0, 1.0], [0.0, 1.0]),
            ([4.0, 6.0, 1.0], [1.0, 1.0]),
            ([4.0, 0.0, 0.0], [1.0, 0.0]),
        ];
        assert!(element(&quad, "c0").is_none());
    }
}
