//! Java mods' own screens (Farmer's Delight's cooking pot's): the mod's client code draws them in
//! horizon-jvm's headless client, whose frames (operations: images, GUI sprites, rectangles,
//! text, items) reach the player's game on [`CHANNEL`]; the game draws them in place of its own
//! container screen and sends the mouse
//! and keys back on [`INPUT`], which the screen runs.
//!
//! Plain in every build: a plain Horizon client joined to a server running Java mods draws
//! their screens, HUD and overlay from the frames the server sends, and sends their input and
//! key bindings back (no JVM here: `remote/java.rs` hands it the payloads). The server's side
//! is feature-only (`java_screen/host.rs`); this game's own mods' client's part answers
//! "none" without the feature (`java_hooks/screens.rs`).
use super::{Game, Screen};
use horizon_client::hud::{HudBatch, rgba};
use horizon_client::items::ItemStack;
use horizon_protocol::packets::{configuration::CustomPayload, play::Serverbound as S};
use serde_json::{Value, json};
use winit::keyboard::KeyCode;

#[cfg(feature = "java-mods")]
#[path = "java_screen/host.rs"]
mod host;
#[cfg(any(feature = "java-mods", feature = "java-mods-120"))]
#[path = "java_screen/hud_parts.rs"]
mod hud_parts;
#[cfg(feature = "java-mods-120")]
pub(super) use hud_parts::forget_hud;
#[cfg(any(feature = "java-mods", feature = "java-mods-120"))]
pub(super) use hud_parts::{HudPart, send_hud_part, send_hud_part_with};

/// A frame, server to client: `{"window": id, "ops": [...]}`.
pub(super) const CHANNEL: &str = "horizon:java_screen";
/// Input, client to server: `{"window": id, "kind": ..., ...}` (HorizonClient.input's).
pub(in crate::game) const INPUT: &str = "horizon:java_screen_input";
/// Server to game: the keys Java mods' key bindings are set to (a JSON array of 26.3's
/// scancodes), sent once as a player joins. The game then sends those keys while playing on
/// [`INPUT`] (`{"kind": "bind", "key": scancode, "down": bool}`), as vanilla's keyboard handler
/// clicks a `KeyMapping` with no screen open.
pub(super) const KEYS: &str = "horizon:java_keys";
/// Server to game: the keys the 1.20.1 mods' key bindings are set to, as [`KEYS`] (sent apart,
/// so the two bridges' lists don't replace each other); pressed, they go on [`INPUT`] the same.
pub(super) const KEYS_120: &str = "horizon:java120_keys";

/// Game to server, once as it meets a server's Java mods: the player's own skin where no
/// server knows it (an offline name's, from the launcher): a byte 1 for slim arms (else 0),
/// then the 64x64 RGBA rows. Mods that build from a player's skin (3D skin layers) use it.
pub(in crate::game) const OWN_SKIN: &str = "horizon:java_own_skin";

/// Server to game: the Java mods with a settings screen (`[[id, name], ...]`), sent once as a
/// player joins; the game lists them on its Mods page, and asks for one on [`INPUT`]
/// (`{"kind": "modconfig", "mod": id}`): the server opens it as a client-only screen.
pub(super) const CONFIG_MODS: &str = "horizon:java_config_mods";

/// Server to game: the Java mods' key bindings (`[{name, category, key, default, label,
/// categoryLabel}]`, labels in the server's language), sent as a player joins and when they
/// change: the game lists them on its Controls page, keeps the player's own keys for them in
/// options.txt (`key_<name>`), and names the mappings a key is bound to in its `bind` input
/// (`"mappings": [name, ...]`), which Java sets in that player's keys only.
pub(super) const KEY_MAPPINGS: &str = "horizon:java_key_mappings";
/// The 1.7.10 mods' key bindings, as [`KEY_MAPPINGS`]' JSON: rows of their own on the Controls page, beside the 26.3 mods'.
pub(super) const KEY_MAPPINGS_1710: &str = "horizon:java1710_key_mappings";

/// The 1.20.1 and 1.21.1 mods', the same; the game tells the keys it has them on
/// (`{"kind": "bind", "chosen": {name: key}}` on [`INPUT`]) before the first press after a change.
pub(super) const KEY_MAPPINGS_OLD: &str = "horizon:java120_key_mappings";

/// Server to game: the player's field of view as the Java mods make it (`Camera.calculateFov`'s
/// hooks: a zoom mod's), over vanilla's: a number, the scale the camera takes (1: none), sent
/// when it changes. The older versions' mods: `[scale, movement keys they took]`.
pub(super) const VIEW: &str = "horizon:java_view";

/// The keys a server's Java mods bind, and which of them this game told it are down.
#[derive(Default)]
pub(super) struct JavaBinds {
    pub(super) keys: std::collections::HashSet<i32>,
    /// The Controls' rows each bridge told ([`KEY_MAPPINGS`], [`KEY_MAPPINGS_1710`]), shown together.
    mods263: Vec<horizon_client::keybinds::ModKey>,
    mods1710: Vec<horizon_client::keybinds::ModKey>,
    mods_old: Vec<horizon_client::keybinds::ModKey>,
    /// The keys last told the server for `mods_old`.
    chosen: Option<Value>,
    /// The 1.20.1 mods' ([`KEYS_120`]).
    pub(super) keys120: std::collections::HashSet<i32>,
    /// Those down, each with its SDL key code (0 for a button).
    down: std::collections::HashMap<i32, i32>,
}

/// The Java mods' field-of-view scale ([`VIEW`]): the last told, and the two ticks it eases
/// between in frames.
pub(super) struct JavaView {
    target: f32,
    old: f32,
    now: f32,
    /// The movement keys the mods took (a remote control's: `PlayerInput`'s bits): the player's
    /// own body doesn't hear them, the server does.
    let_go: u8,
}
impl Default for JavaView {
    fn default() -> Self {
        Self {
            target: 1.0,
            old: 1.0,
            now: 1.0,
            let_go: 0,
        }
    }
}
impl JavaView {
    /// `keys` without those the mods took.
    pub(super) fn without_taken(&self, mut keys: horizon_client::sprint::Keys) -> horizon_client::sprint::Keys {
        if self.let_go == 0 {
            return keys;
        }
        for (bit, key) in [
            &mut keys.forward,
            &mut keys.backward,
            &mut keys.left,
            &mut keys.right,
            &mut keys.jump,
            &mut keys.shift,
            &mut keys.sprint,
        ]
        .into_iter()
        .enumerate()
        {
            *key &= self.let_go >> bit & 1 == 0;
        }
        if self.let_go & 0b1111 != 0 {
            keys.analog = None;
            keys.stick = None;
        }
        keys
    }
    /// A client tick: the scale told since is this tick's.
    pub(super) fn tick(&mut self) {
        self.old = self.now;
        self.now = self.target;
    }
    /// The scale in a frame, `partial` into the tick.
    pub(super) fn scale(&self, partial: f32) -> f32 {
        let s = self.old + (self.now - self.old) * partial.clamp(0.0, 1.0);
        if s.is_finite() && s > 0.0 { s } else { 1.0 }
    }
}

/// The mods' key bindings in [`KEY_MAPPINGS`]'s JSON.
fn mod_keys(data: &[u8]) -> Option<Vec<horizon_client::keybinds::ModKey>> {
    let list = serde_json::from_slice::<Vec<Value>>(data).ok()?;
    let text = |o: &Value, k: &str| o.get(k).and_then(Value::as_str).unwrap_or("").to_owned();
    Some(
        list.iter()
            .filter_map(|o| {
                let name = o.get("name")?.as_str()?;
                Some(horizon_client::keybinds::ModKey {
                    name: horizon_client::keybinds::intern(name),
                    category: text(o, "category"),
                    default: o
                        .get("default")
                        .and_then(Value::as_str)
                        .unwrap_or("key.keyboard.unknown")
                        .to_owned(),
                    label: o
                        .get("label")
                        .and_then(Value::as_str)
                        .unwrap_or(name)
                        .to_owned(),
                    category_label: text(o, "categoryLabel"),
                })
            })
            .collect(),
    )
}
/// The window of a client-only screen (a mod's `Gui.setScreen` with no menu: its settings, a
/// guide book): no menu's window is open under it. Its frames say this window, and
/// `{"window": -1, "close": true}` closes it.
pub(super) const CLIENT_WINDOW: i32 = -1;
/// What Java mods draw on the HUD (Jade's tooltip, AppleSkin's food overlay), server to
/// client: a frame's operations (`[...]`), sent when they change.
pub(super) const HUD_CHANNEL: &str = "horizon:java_hud";
/// The HUD's "window" for [`INPUT`]: its GUI size, which the mods' HUD lays out in.
pub(super) const HUD_WINDOW: i32 = -2;

/// What Java mods draw over Horizon's inventory (a recipe viewer's item list and search box), server to
/// client: a frame's operations (`[...]`), sent when they change. The first, empty, frame as the
/// player joins says the server has the overlay.
pub(super) const OVERLAY_CHANNEL: &str = "horizon:java_overlay";
/// The inventory overlay's "window" for [`INPUT`]: `open` (with the GUI size) and `close` as
/// Horizon's inventory opens and closes, mouse and keys (a key over a slot names the slot).
pub(super) const OVERLAY_WINDOW: i32 = -3;

/// Mouse moves over a Java screen go to the server at most this often (the last one always
/// goes): each draws the screen there, and a fast mouse at a high frame rate sent hundreds a
/// second (Cloth Config's screens lagged the server).
const MOVE_EVERY: std::time::Duration = std::time::Duration::from_millis(20);

/// Whether a move to `mouse` goes now: the mouse moved since it was last sent, and the last
/// move went at least [`MOVE_EVERY`] ago.
fn move_due(
    sent: Option<(i32, i32)>,
    at: Option<std::time::Instant>,
    mouse: (i32, i32),
    now: std::time::Instant,
) -> bool {
    sent != Some(mouse) && at.is_none_or(|at| now.duration_since(at) >= MOVE_EVERY)
}

/// The mods' overlay on Horizon's inventory (HorizonClient's vanilla inventory screen under it).
#[derive(Default)]
pub(super) struct JavaOverlay {
    /// The server draws one (its first frame came).
    enabled: bool,
    /// The server heard the inventory opened.
    open: bool,
    ops: Vec<Value>,
    sent_mouse: Option<(i32, i32)>,
    /// When the last mouse move went (moves go at most every [`MOVE_EVERY`]).
    sent_mouse_at: Option<std::time::Instant>,
    /// The GUI size and scale last sent.
    sent_size: Option<(i32, i32, i32)>,
    /// Where the inventory's window was last said to be: left, top, width, height.
    sent_panel: Option<[i32; 4]>,
    /// The mods' side lays out beside that window, whichever it is (the creative inventory's too).
    any_panel: bool,
    typing: bool,
    /// A press went to the overlay: its drags and release go there too.
    pressed: bool,
    /// A client-only screen opened over the inventory (a recipe view): closing it goes back.
    back: Option<Screen>,
    /// A mod's settings screen opened from the Mods page: closing it (Done) goes back there,
    /// as Mod Menu's list is the screen's parent.
    mods_page: bool,
}

/// Java mods' dynamic textures this game holds (`{"op":"image"}`): by name, their atlas slot
/// and size, least recently stored first.
#[derive(Default)]
pub(super) struct JavaImages {
    slots: Vec<(String, usize, u32, u32)>,
    /// Images bigger than a big slot (a full-screen map, a minimap at a high GUI scale), each
    /// with a texture of its own (`HudBatch::images`), as sent: least recently stored first.
    own: Vec<(String, horizon_client::hud::HudImage)>,
    next_own: u32,
    /// What each taken atlas slot shows, the whole square: a renderer made again (a shader pack picked, resource packs
    /// reloaded) starts with blank ones, and the mods send an image once (`Game::redraw_java_images`).
    drawn: std::collections::HashMap<usize, std::sync::Arc<Vec<u8>>>,
}

/// At most this many images with their own texture (a full-screen map and a few minimaps).
const OWN_IMAGES: usize = 8;

impl JavaImages {
    /// The images with their own texture, for this frame's HUD batch.
    pub(super) fn own_images(&self) -> Vec<horizon_client::hud::HudImage> {
        self.own.iter().map(|(_, image)| image.clone()).collect()
    }

    /// Image `name` (`w` x `h`) into a texture of its own: its own again (a new version),
    /// else a new one, the least recently stored going past [`OWN_IMAGES`].
    fn store_own(&mut self, name: &str, w: u32, h: u32, rgba: Vec<u8>) {
        let (id, version) = match self.own.iter().position(|(n, _)| n == name) {
            Some(i) => {
                let (_, old) = self.own.remove(i);
                (old.id, old.version + 1)
            }
            None => {
                if self.own.len() >= OWN_IMAGES {
                    self.own.remove(0);
                }
                self.next_own += 1;
                (self.next_own, 0)
            }
        };
        self.own.push((
            name.to_owned(),
            horizon_client::hud::HudImage {
                id,
                version,
                width: w,
                height: h,
                rgba: std::sync::Arc::new(rgba),
            },
        ));
    }

    /// An image op (`{"op":"image","name","width","height","rgba"}`) into a texture of its own, whatever its size (the
    /// HUD's: the slots are shared with the models' textures, which take them as they are drawn).
    fn store_own_op(&mut self, o: &Value) {
        let (Some(name), Some(rgba)) = (
            o.get("name").and_then(Value::as_str),
            image_pixels(o),
        ) else {
            return;
        };
        let (w, h) = (int(o, "width") as u32, int(o, "height") as u32);
        if w == 0 || h == 0 || rgba.len() < (w * h * 4) as usize {
            return;
        }
        self.store_own(name, w, h, rgba[..(w * h * 4) as usize].to_vec());
    }

    /// Image `name`'s own texture: its id and size.
    fn own_image(&self, name: &str) -> Option<(u32, u32, u32)> {
        self.own
            .iter()
            .find(|(n, _)| n == name)
            .map(|(_, i)| (i.id, i.width, i.height))
    }
}

/// What Java mods last drew on the window's HUD.
#[derive(Default)]
pub(super) struct JavaHud {
    ops: Vec<Value>,
    /// The images its frames brought (by name, the newest of each): stored again when another's took the slot (a model's
    /// texture stored as it is drawn), as a frame brings each only once.
    images: Vec<Value>,
    /// The GUI size and scale last sent.
    sent_size: Option<(i32, i32, i32)>,
}

/// The mod screen a window shows, as its last frame drew it.
#[derive(Default)]
pub(super) struct JavaScreen {
    window: i32,
    ops: Vec<Value>,
    /// What the server last heard: the mouse (and when), and the GUI's size.
    sent_mouse: Option<(i32, i32)>,
    sent_mouse_at: Option<std::time::Instant>,
    /// The GUI size and scale last sent.
    sent_size: Option<(i32, i32, i32)>,
    /// A text box of the screen has the keyboard (the frame's `typing`): it takes the
    /// inventory key's letter too.
    typing: bool,
    /// Frames in a row not shown, laid out in another GUI size than this window's.
    hidden: u8,
}

/// The textures a mod screen drew that the HUD atlas lacks, said once each; with
/// HORIZON_SCREEN_DUMP=1 each new screen's operations are written to `screen-ops.json`.
static SCREEN_REPORTED: std::sync::Mutex<Option<std::collections::HashSet<String>>> =
    std::sync::Mutex::new(None);

impl Game<'_> {
    /// The open Java mod screen stops a single-player world (its frame's `pausing`).
    pub(in crate::game) fn java_screen_pauses(&self) -> bool {
        self.java.screen.as_ref().is_some_and(|s| {
            s.ops
                .iter()
                .any(|op| op.get("op").and_then(Value::as_str) == Some("pausing"))
        })
    }

    /// HORIZON_SCREEN_DUMP=1: what the mods draw on the HUD and where its textures are in the atlas, in `hud-ops.json`,
    /// with the atlas as it was uploaded beside it (`hud-atlas.png`), once.
    fn dump_java_hud(&self, ops: &[Value]) {
        static DONE: std::sync::Once = std::sync::Once::new();
        if ops.is_empty() || std::env::var("HORIZON_SCREEN_DUMP").as_deref() != Ok("1") {
            return;
        }
        DONE.call_once(|| {
            let atlas = &self.gui.atlas;
            let at: serde_json::Map<String, Value> = ops
                .iter()
                .filter_map(|o| o.get("texture").and_then(Value::as_str))
                .filter_map(|t| {
                    let r = atlas.sprites.get(&texture_key(t))?;
                    Some((t.to_owned(), json!([r.u0 * atlas.width as f32, r.v0 * atlas.height as f32, r.w, r.h])))
                })
                .collect();
            let _ = std::fs::write("hud-ops.json", json!({"ops": ops, "at": at}).to_string());
            let pixels = atlas.pixels();
            if let Ok(file) = std::fs::File::create("hud-atlas.png") {
                let mut png = png::Encoder::new(std::io::BufWriter::new(file), atlas.width, atlas.height);
                png.set_color(png::ColorType::Rgba);
                png.set_compression(png::Compression::Fast);
                if let Ok(mut writer) = png.write_header() {
                    let _ = writer.write_image_data(&pixels);
                }
            }
        });
    }

    fn java_screen_report(&self, ops: &[Value]) {
        let mut seen = SCREEN_REPORTED.lock().unwrap_or_else(|e| e.into_inner());
        let seen = seen.get_or_insert_with(Default::default);
        for o in ops {
            let kind = o.get("op").and_then(Value::as_str).unwrap_or_default();
            if kind != "blit" && kind != "sprite" {
                continue;
            }
            let key = match o.get("texture").and_then(Value::as_str) {
                Some(t) if t.starts_with("horizon:dynamic/") => continue,
                Some(t) => texture_key(t),
                None => sprite_key(o.get("sprite").and_then(Value::as_str).unwrap_or_default()),
            };
            if !self.gui.atlas.sprites.contains_key(&key) && seen.insert(key.clone()) {
                log::warn!("mod screen: {key} is not in the HUD atlas (drawn as nothing)");
            }
        }
        if std::env::var("HORIZON_SCREEN_DUMP").is_ok_and(|v| v == "1") {
            let first = ops.first().map(|o| o.to_string()).unwrap_or_default();
            if seen.insert(format!("dump:{}:{first}", ops.len())) {
                let _ = std::fs::write("screen-ops.json", serde_json::to_string_pretty(ops).unwrap_or_default());
                log::info!("mod screen: {} operation(s) written to screen-ops.json", ops.len());
            }
        }
    }
}

/// A mod's texts name vanilla's by the keys of its own version ("attribute.name.generic.armor"):
/// one this version has retired falls back to what it said.
fn older_words(component: &mut Value) {
    match component {
        Value::Array(parts) => parts.iter_mut().for_each(older_words),
        Value::Object(fields) => {
            if !fields.contains_key("fallback")
                && let Some(words) = fields
                    .get("translate")
                    .and_then(Value::as_str)
                    .and_then(horizon_client::lang::retired)
            {
                fields.insert("fallback".into(), words.into());
            }
            for inner in ["with", "extra"] {
                if let Some(parts) = fields.get_mut(inner) {
                    older_words(parts);
                }
            }
        }
        _ => {}
    }
}

/// Where the stack on the cursor is drawn: at this window's cursor (vanilla's 8 to the left
/// and up), every frame, not where the mouse was when the server drew the frame.
fn carried_at(o: &Value, cursor: (f32, f32)) -> Option<(f32, f32)> {
    if o.get("carried").and_then(Value::as_bool) != Some(true) {
        return None;
    }
    Some((cursor.0 - 8.0, cursor.1 - 8.0))
}

/// Java's ARGB as the batch's colour.
fn argb(c: i64) -> u32 {
    let c = c as u32;
    rgba((c >> 16) as u8, (c >> 8) as u8, c as u8, (c >> 24) as u8)
}

fn int(o: &Value, key: &str) -> f32 {
    o.get(key).and_then(Value::as_f64).unwrap_or(0.0) as f32
}

/// The atlas key of a texture id: `minecraft:textures/gui/x.png` is `gui/x`, another
/// namespace's `ns:gui/x` (HudAtlas packs mods' `textures/gui/` under their namespace).
fn texture_key(id: &str) -> String {
    let (ns, path) = id.split_once(':').unwrap_or(("minecraft", id));
    let path = path
        .trim_start_matches("textures/")
        .trim_end_matches(".png");
    if ns == "minecraft" {
        path.to_owned()
    } else {
        format!("{ns}:{path}")
    }
}

/// A GUI sprite's key: `textures/gui/sprites/<path>` of its namespace.
fn sprite_key(id: &str) -> String {
    let (ns, path) = id.split_once(':').unwrap_or(("minecraft", id));
    texture_key(&format!("{ns}:gui/sprites/{path}"))
}

/// Quads as they lie on the screen, `[z, argb, (x, y, u, v) x 4]` each under their texture
/// (`ScreenMesh121`): the far ones first, whatever their texture, as a GUI has no depth buffer.
fn draw_mesh(batch: &mut HudBatch, atlas: &horizon_client::hud::HudAtlas, o: &Value) {
    let mut quads: Vec<([f32; 18], Option<horizon_client::hud::Rect>, u32)> = Vec::new();
    for m in o.get("m").and_then(Value::as_array).into_iter().flatten() {
        let key = m.get("tex").and_then(Value::as_str).map(texture_key).unwrap_or_default();
        // None: plain colour.
        let sprite = atlas.sprites.get(&key).copied();
        if sprite.is_none() && !key.ends_with("misc/white") {
            continue;
        }
        let Some(raw) = m.get("q").and_then(Value::as_array) else {
            continue;
        };
        quads.extend(raw.chunks_exact(18).map(|c| {
            let color = argb(c[1].as_i64().unwrap_or(-1));
            (std::array::from_fn(|i| c[i].as_f64().unwrap_or(0.0) as f32), sprite, color)
        }));
    }
    quads.sort_by(|a, b| a.0[0].total_cmp(&b.0[0]));
    for (q, r, color) in quads {
        let corner = |c: usize| &q[2 + c * 4..6 + c * 4];
        let corners = std::array::from_fn(|c| [corner(c)[0], corner(c)[1]]);
        let Some(r) = r else {
            batch.fill_quad(atlas, corners, color);
            continue;
        };
        batch.quad(
            corners,
            std::array::from_fn(|c| {
                let (u, v) = (corner(c)[2].clamp(0.0, 1.0), corner(c)[3].clamp(0.0, 1.0));
                [r.u0 + (r.u1 - r.u0) * u, r.v0 + (r.v1 - r.v0) * v]
            }),
            color,
        );
    }
}

fn stack(o: &Value) -> Option<ItemStack> {
    let snbt = o.get("item")?.as_str()?;
    let (tag, _) = horizon_core::nbt::parse_snbt(snbt).ok()?;
    horizon_items::item_nbt::item_from_nbt(&tag)
}

/// Whether this game's own JVM runs every mod's client half (java_device): the server's HUD,
/// overlay, keys and settings list are then not this game's.
pub(super) fn own_java_client() -> bool {
    Game::java_own_all()
}

impl Game<'_> {
    // ---- The player's game ----------------------------------------------------------------

    /// The keys the server's Java mods bind ([`KEYS`]).
    pub(super) fn remote_java_keys(&mut self, data: &[u8]) {
        if let Ok(keys) = serde_json::from_slice::<Vec<i32>>(data) {
            self.java.binds.keys = keys.into_iter().collect();
            // This game's own client's, for the mods the server doesn't run (java_device).
            self.java.binds.keys.extend(Game::java_own_keys());
        }
    }

    /// The keys the server's 1.20.1 mods bind ([`KEYS_120`]).
    pub(super) fn remote_java120_keys(&mut self, data: &[u8]) {
        if let Ok(keys) = serde_json::from_slice::<Vec<i32>>(data) {
            self.java.binds.keys120 = keys.into_iter().collect();
        }
    }

    /// The server's Java mods' key bindings ([`KEY_MAPPINGS`]): the Controls page's rows.
    pub(super) fn remote_java_key_mappings(&mut self, data: &[u8]) {
        if let Some(mods) = mod_keys(data) {
            self.java.binds.mods263 = mods;
            self.set_java_mod_keys();
        }
    }

    /// The 1.7.10 mods' key bindings ([`KEY_MAPPINGS_1710`]): their rows on the Controls page.
    pub(super) fn remote_java1710_key_mappings(&mut self, data: &[u8]) {
        if let Some(mods) = mod_keys(data) {
            self.java.binds.mods1710 = mods;
            self.set_java_mod_keys();
        }
    }

    /// The 1.20.1 and 1.21.1 mods' key bindings ([`KEY_MAPPINGS_OLD`]), the same.
    pub(super) fn remote_java_old_key_mappings(&mut self, data: &[u8]) {
        if let Some(mods) = mod_keys(data) {
            self.java.binds.mods_old = mods;
            self.java.binds.chosen = None;
            self.set_java_mod_keys();
        }
    }

    /// Tells the server the keys the Controls have the older mods' bindings on, when they changed.
    fn tell_chosen_keys(&mut self) {
        let binds = &self.java.binds;
        if binds.mods_old.is_empty() {
            return;
        }
        let chosen: serde_json::Map<String, Value> = binds
            .mods_old
            .iter()
            .map(|m| (m.name.to_owned(), self.settings.keys.get(m.name).into()))
            .collect();
        let chosen = Value::Object(chosen);
        if binds.chosen.as_ref() == Some(&chosen) {
            return;
        }
        let data = json!({"kind": "bind", "chosen": &chosen}).to_string().into_bytes();
        self.java.binds.chosen = Some(chosen);
        self.send(S::CustomPayload(CustomPayload {
            channel: INPUT.into(),
            data,
        }));
    }

    fn set_java_mod_keys(&mut self) {
        let mut all = self.java.binds.mods263.clone();
        for more in [&self.java.binds.mods1710, &self.java.binds.mods_old] {
            for m in more {
                if !all.iter().any(|a| a.name == m.name) {
                    all.push(m.clone());
                }
            }
        }
        self.settings.keys.set_mods(all);
    }

    /// The field-of-view scale the server's Java mods make ([`VIEW`]).
    pub(super) fn remote_java_view(&mut self, data: &[u8]) {
        let told = serde_json::from_slice::<(f32, u8)>(data).map(|(scale, keys)| (scale, Some(keys)));
        let told = told.or_else(|_| serde_json::from_slice::<f32>(data).map(|scale| (scale, None)));
        if let Ok((scale, let_go)) = told {
            self.java.view.let_go = let_go.unwrap_or(self.java.view.let_go);
            self.java.view.target = if scale.is_finite() && scale > 0.0 {
                scale
            } else {
                1.0
            };
        }
    }

    /// The mods' mappings the player's Controls bind to an input (`key.keyboard.g`), for the
    /// `bind` input's `mappings`; `None` when the server told none (it matches by its keys).
    fn java_mappings_for(&self, key: &str) -> Option<Vec<&'static str>> {
        (!self.settings.keys.mod_keys().is_empty()).then(|| self.settings.keys.mods_for(key))
    }

    /// The server's Java mods with a settings screen ([`CONFIG_MODS`]): the Mods page's list.
    pub(super) fn remote_java_config_mods(&mut self, data: &[u8]) {
        if let Ok(mods) = serde_json::from_slice::<Vec<(String, String)>>(data) {
            self.settings.mods.java = mods;
        }
    }

    /// A Java mod's settings screen, from the Mods page: the server opens it.
    pub(super) fn open_java_mod_settings(&mut self, i: usize) {
        let Some((id, _)) = self.settings.mods.java.get(i).cloned() else {
            return;
        };
        // The options close first (saved, as Done does): a single-player world is paused while
        // they're open, and the server would make the screen's frames only after.
        self.settings.save(&Self::options_path());
        self.screen = Screen::Playing;
        self.java.overlay.mods_page = true;
        let input = json!({"kind": "modconfig", "mod": id});
        if Self::own_client_takes(&input) {
            self.own_client_input(&input);
            return;
        }
        let data = input.to_string().into_bytes();
        self.send(S::CustomPayload(CustomPayload {
            channel: INPUT.into(),
            data,
        }));
    }

    /// A key of the window, for Java mods' key bindings: pressed while playing (no screen), or
    /// released after it was sent down (KeyboardHandler.keyPress: KeyMapping.set and click).
    pub(super) fn java_bind_key(&mut self, key: KeyCode, pressed: bool) {
        if (self.java.binds.keys.is_empty()
            && self.java.binds.keys120.is_empty()
            && self.settings.keys.mod_keys().is_empty())
            || self.remote.is_none()
        {
            return;
        }
        let Some(code) = sdl_key(key) else {
            return;
        };
        // The mods' mappings this key is bound to in the player's Controls.
        let mappings =
            horizon_client::keybinds::key_name(key).and_then(|name| self.java_mappings_for(name));
        // -1: a mod takes every key (MaLiLib's hotkeys, in KeyboardHandler.keyPress).
        if !self.java.binds.keys.contains(&code)
            && !self.java.binds.keys120.contains(&code)
            && !self.java.binds.keys.contains(&-1)
            && mappings.as_ref().is_none_or(Vec::is_empty)
        {
            return;
        }
        #[cfg(feature = "java-mods-120")]
        if self.java.binds.keys120.contains(&code) && (self.screen != Screen::Playing || !pressed) {
            self.java120_tooltip_key(code, pressed);
        }
        let send = if pressed {
            self.screen == Screen::Playing && self.java.binds.down.insert(code, sdl_keycode(key, code)).is_none()
        } else {
            self.java.binds.down.remove(&code).is_some()
        };
        if send {
            self.tell_chosen_keys();
            let mut mods = 0;
            if self.has_shift_down() {
                mods |= SHIFT;
            }
            if self.has_control_down() {
                mods |= CONTROL;
            }
            Game::java_own_key(code, sdl_keycode(key, code), mods, pressed);
            let mut input = json!({"kind": "bind", "key": code, "keycode": sdl_keycode(key, code),
                "mods": mods, "down": pressed});
            if let Some(mappings) = mappings {
                input["mappings"] = json!(mappings);
            }
            // This game's own client has the mods' key bindings (beside the server's: both).
            if Self::own_client_takes(&input) {
                self.own_client_input(&input);
                return;
            }
            if Self::own_client_also(&input) {
                self.own_client_input(&input);
            }
            let data = input.to_string().into_bytes();
            self.send(S::CustomPayload(CustomPayload {
                channel: INPUT.into(),
                data,
            }));
        }
    }

    /// A screen is open: the mods' keys and buttons still down go up, as vanilla lets go of every key
    /// when one opens (`Minecraft.setScreen`'s `KeyMapping.releaseAll`). The release itself goes to the
    /// screen, and a mod that never heard of it kept the button down for good.
    pub(super) fn java_binds_let_go(&mut self) {
        if self.screen == Screen::Playing || self.java.binds.down.is_empty() {
            return;
        }
        for (code, keycode) in std::mem::take(&mut self.java.binds.down) {
            let input = if code <= -100 {
                json!({"kind": "bind", "mouse": -100 - code, "down": false})
            } else {
                Game::java_own_key(code, keycode, 0, false);
                json!({"kind": "bind", "key": code, "keycode": keycode, "mods": 0, "down": false})
            };
            if Self::own_client_takes(&input) {
                self.own_client_input(&input);
                continue;
            }
            if Self::own_client_also(&input) {
                self.own_client_input(&input);
            }
            self.send(S::CustomPayload(CustomPayload {
                channel: INPUT.into(),
                data: input.to_string().into_bytes(),
            }));
        }
    }

    /// The mouse wheel while playing, for Java mods that take it (`MouseHandler.onScroll`'s
    /// injections: Create's schematic tools, a train's throttle), sent when they bound `-200`.
    /// The hotbar moves at once as vanilla's would; `slot` is where it was, which Java puts
    /// back when a mod takes the turn.
    pub(super) fn java_bind_scroll(&mut self, x: f64, y: f64, slot: usize) {
        if !(self.java.binds.keys.contains(&-200) || self.java.binds.keys120.contains(&-200)) || self.remote.is_none() {
            return;
        }
        let data = json!({"kind": "bind", "scroll": y, "x": x, "slot": slot})
            .to_string()
            .into_bytes();
        self.send(S::CustomPayload(CustomPayload {
            channel: INPUT.into(),
            data,
        }));
    }

    /// A mouse button of the window while playing, for Java mods' key bindings set to it (TACZ's
    /// shoot and aim) and mods' own button handlers (MouseHandler.onButton): sent as
    /// `-100 - button` is bound ([`KEYS`]), released after it was sent down.
    pub(super) fn java_bind_mouse(&mut self, button: winit::event::MouseButton, pressed: bool) {
        use winit::event::MouseButton as B;
        if (self.java.binds.keys.is_empty()
            && self.java.binds.keys120.is_empty()
            && self.settings.keys.mod_keys().is_empty())
            || self.remote.is_none()
        {
            return;
        }
        let mappings = self.java_mappings_for(&horizon_client::keybinds::mouse_name(button));
        // SDL's numbers, as 26.3's InputConstants.Type.MOUSE keys are (left 1, middle 2, right 3).
        let number = match button {
            B::Left => 1,
            B::Middle => 2,
            B::Right => 3,
            B::Back => 4,
            B::Forward => 5,
            B::Other(n) => i32::from(n),
        };
        let code = -100 - number;
        if !self.java.binds.keys.contains(&code)
            && !self.java.binds.keys120.contains(&code)
            && mappings.as_ref().is_none_or(Vec::is_empty)
        {
            return;
        }
        let send = if pressed {
            self.screen == Screen::Playing && self.java.binds.down.insert(code, 0).is_none()
        } else {
            self.java.binds.down.remove(&code).is_some()
        };
        if send {
            self.tell_chosen_keys();
            let mut input = json!({"kind": "bind", "mouse": number, "down": pressed});
            if let Some(mappings) = mappings {
                input["mappings"] = json!(mappings);
            }
            let data = input.to_string().into_bytes();
            self.send(S::CustomPayload(CustomPayload {
                channel: INPUT.into(),
                data,
            }));
        }
    }

    /// A frame of the open window's mod screen ([`CHANNEL`]).
    pub(super) fn remote_java_screen(&mut self, data: &[u8]) {
        #[cfg(feature = "java-mods-1710")]
        self.java1710_note_window();
        let Ok(frame) = serde_json::from_slice::<Value>(data) else {
            return;
        };
        let window = frame.get("window").and_then(Value::as_i64).unwrap_or(-1) as i32;
        if frame.get("close").and_then(Value::as_bool) == Some(true) {
            // The mod closed its client-only screen (Gui.setScreen(null)).
            if self
                .java
                .screen
                .as_ref()
                .is_some_and(|s| s.window == window)
            {
                self.java.screen = None;
            }
            if self.screen == Screen::JavaMod {
                self.leave_java_screen();
            }
            return;
        }
        let ops = match frame.get("ops") {
            Some(Value::Array(ops)) => self.take_java_images(ops),
            _ => return,
        };
        // A frame laid out in another GUI size than this window's (the screen's first, made
        // before the server heard the size): not shown, so the screen never appears small in a
        // corner and then jumps; the size goes to the server now and the next frame fits.
        let laid_out = frame.get("size").and_then(Value::as_array).and_then(|s| {
            Some((s.first()?.as_i64()? as i32, s.get(1)?.as_i64()? as i32))
        });
        // The size this window last sent for the screen, else the one it draws in now.
        let gui = self
            .java
            .screen
            .as_ref()
            .filter(|s| s.window == window)
            .and_then(|s| s.sent_size)
            .map(|(w, h, _)| (w, h))
            .unwrap_or_else(|| {
                let (w, h) = self.gui_size();
                (w as i32, h as i32)
            });
        let hidden = self
            .java
            .screen
            .as_ref()
            .filter(|s| s.window == window)
            .map_or(0, |s| s.hidden);
        // Past a few in a row, shown all the same (a size that never matches must not hide it).
        if laid_out.is_some_and(|size| size != gui) && hidden < 4 {
            match &mut self.java.screen {
                Some(screen) if screen.window == window => {
                    screen.sent_size = None;
                    screen.hidden += 1;
                }
                _ => {
                    self.java.screen = Some(JavaScreen {
                        window,
                        hidden: 1,
                        ..Default::default()
                    })
                }
            }
            // Open already (empty), so it is drawn and its size sent this frame.
            if window == CLIENT_WINDOW && self.screen != Screen::JavaMod {
                self.java.overlay.back = matches!(self.screen, Screen::Inventory | Screen::Creative).then_some(self.screen);
                self.screen = Screen::JavaMod;
                self.capture(false);
            }
            return;
        }
        let typing = ops
            .iter()
            .any(|op| op.get("op").and_then(Value::as_str) == Some("typing"));
        self.java_screen_report(&ops);
        match &mut self.java.screen {
            Some(screen) if screen.window == window => {
                screen.ops = ops;
                screen.typing = typing;
                screen.hidden = 0;
            }
            _ => {
                self.java.screen = Some(JavaScreen {
                    window,
                    ops,
                    typing,
                    ..Default::default()
                })
            }
        }
        // A client-only screen is a screen of its own, over the world (or what was open).
        if window == CLIENT_WINDOW && self.screen != Screen::JavaMod {
            self.java.overlay.back = matches!(self.screen, Screen::Inventory | Screen::Creative).then_some(self.screen);
            self.screen = Screen::JavaMod;
            self.capture(false);
        }
    }

    /// A frame of the mods' HUD ([`HUD_CHANNEL`]).
    pub(super) fn remote_java_hud(&mut self, data: &[u8]) {
        let Ok(Value::Array(ops)) = serde_json::from_slice::<Value>(data) else {
            return;
        };
        let hud = self.java.hud.get_or_insert_with(Default::default);
        for o in &ops {
            if o.get("op").and_then(Value::as_str) == Some("image") {
                let name = o.get("name").cloned();
                hud.images.retain(|i| i.get("name").cloned() != name);
                hud.images.push(o.clone());
            }
        }
        // Kept to a few (a HUD draws from a handful; a mod sending new names would grow it).
        let extra = hud.images.len().saturating_sub(4);
        hud.images.drain(..extra);
        // Each into a texture of its own (drawn from there before any slot).
        let mut kept = Vec::with_capacity(ops.len());
        for o in ops {
            if o.get("op").and_then(Value::as_str) == Some("image") {
                self.java.images.store_own_op(&o);
            } else {
                kept.push(o);
            }
        }
        let ops = kept;
        self.java.hud.get_or_insert_with(Default::default).ops = ops;
    }

    /// A frame of the mods' overlay on the inventory ([`OVERLAY_CHANNEL`]).
    pub(super) fn remote_java_overlay(&mut self, data: &[u8]) {
        let Ok(Value::Array(ops)) = serde_json::from_slice::<Value>(data) else {
            return;
        };
        let ops = self.take_java_images(&ops);
        let overlay = &mut self.java.overlay;
        overlay.enabled = true;
        overlay.any_panel |= ops
            .iter()
            .any(|op| op.get("op").and_then(Value::as_str) == Some("panel"));
        overlay.typing = ops
            .iter()
            .any(|op| op.get("op").and_then(Value::as_str) == Some("typing"));
        overlay.ops = ops;
    }

    /// Horizon's own inventory (or container) screen is open, with no mod screen in its place:
    /// the mods' overlay shows on it.
    fn java_overlay_on(&self) -> bool {
        self.java.overlay.enabled
            && self.remote.is_some()
            && (self.screen == Screen::Inventory
                || self.screen == Screen::Creative && self.java.overlay.any_panel)
            && self.java_screen_window().is_none()
    }

    /// A text box the mods drew beside the inventory has the keyboard.
    pub(super) fn java_overlay_typing(&self) -> bool {
        self.java.overlay.typing && self.java_overlay_on()
    }

    /// Draws the mods' overlay over the inventory, each frame: the server hears the inventory
    /// open and close, the GUI's size and the mouse.
    pub(super) fn draw_java_overlay(&mut self, batch: &mut HudBatch) {
        if !self.java.overlay.enabled {
            return;
        }
        if !self.java_overlay_on() {
            if self.java.overlay.open {
                self.java.overlay.open = false;
                self.java.overlay.ops.clear();
                self.java.overlay.typing = false;
                self.java.overlay.pressed = false;
                self.send_java_screen_input(OVERLAY_WINDOW, json!({"kind": "close"}));
            }
            return;
        }
        let size = (batch.width as i32, batch.height as i32);
        let scale = batch.scale;
        let mouse = (self.cursor.input().0 as i32, self.cursor.input().1 as i32);
        let image = self.container_image(batch);
        let panel = [image.left, image.top, image.width, image.height];
        let overlay = &mut self.java.overlay;
        let open = !overlay.open;
        let send_size = !open && overlay.sent_size != Some((size.0, size.1, scale as i32));
        let now = std::time::Instant::now();
        let send_mouse = move_due(overlay.sent_mouse, overlay.sent_mouse_at, mouse, now);
        let send_panel = open || overlay.sent_panel != Some(panel);
        overlay.sent_panel = Some(panel);
        overlay.open = true;
        overlay.sent_size = Some((size.0, size.1, scale as i32));
        if send_mouse {
            overlay.sent_mouse = Some(mouse);
            overlay.sent_mouse_at = Some(now);
        }
        if open {
            self.send_java_screen_input(OVERLAY_WINDOW, {
                let mut open = self.java_size_input(size, scale);
                open["kind"] = json!("open");
                open
            });
        }
        if send_size {
            self.send_java_screen_input(OVERLAY_WINDOW, self.java_size_input(size, scale));
        }
        if send_panel && self.java.overlay.any_panel {
            self.send_java_screen_input(OVERLAY_WINDOW, json!({"kind": "panel", "panel": panel}));
        }
        if send_mouse {
            self.send_java_screen_input(
                OVERLAY_WINDOW,
                json!({"kind": "move", "x": mouse.0, "y": mouse.1}),
            );
        }
        let ops = std::mem::take(&mut self.java.overlay.ops);
        if ops.is_empty() {
            return;
        }
        let (tooltip, lines_tooltip) = self.draw_java_ops(batch, &ops);
        self.java.overlay.ops = ops;
        if let Some(stack) = tooltip {
            let (x, y) = self.cursor.input();
            self.draw_stack_tooltip(batch, &stack, x, y);
        }
        if let Some(lines) = lines_tooltip {
            horizon_client::ui::tooltip(batch, &self.gui.atlas, &lines, self.cursor.input());
        }
    }

    /// Whether the mouse is on what Horizon's own inventory draws outside its window: the creative
    /// inventory's tabs and page buttons, the recipe book's tabs. Those clicks stay Horizon's.
    fn beside_window_hovered(&self) -> bool {
        let Some(r) = self.renderer.as_ref() else {
            return false;
        };
        let batch = HudBatch::new([r.config.width, r.config.height], self.settings.gui_scale_inputs());
        match self.screen {
            Screen::Creative => self.creative_beside_hovered(&batch),
            _ => self.recipe_book_tab_hovered(&batch),
        }
    }

    /// The window mouse input goes to: the open mod screen's, else the inventory overlay's for
    /// a press outside the inventory's window with nothing carried (and that press's drags and
    /// release).
    fn java_mouse_window(&mut self, kind: &str) -> Option<i32> {
        if let Some(window) = self.java_screen_window() {
            return Some(window);
        }
        if !self.java_overlay_on() {
            return None;
        }
        let take = match kind {
            "press" => {
                let outside = self.carried.is_none() && self.inventory_target().1 && !self.beside_window_hovered();
                self.java.overlay.pressed = outside;
                outside
            }
            "release" => std::mem::take(&mut self.java.overlay.pressed),
            "drag" => self.java.overlay.pressed,
            _ => self.inventory_target().1,
        };
        take.then_some(OVERLAY_WINDOW)
    }

    /// A key Horizon's inventory screen uses itself (vanilla's AbstractContainerScreen keys:
    /// Escape, the inventory key, drop, the hotbar's and the off hand's swaps). The others go
    /// to the mods' overlay, as a vanilla screen gets every key (a recipe viewer's R and U).
    fn inventory_screen_key(&self, key: KeyCode) -> bool {
        use KeyCode as K;
        key == K::Escape
            || matches!(
                self.settings.keys.translate(key),
                Some(Ok(K::KeyE
                    | K::KeyQ
                    | K::KeyF
                    | K::Digit1
                    | K::Digit2
                    | K::Digit3
                    | K::Digit4
                    | K::Digit5
                    | K::Digit6
                    | K::Digit7
                    | K::Digit8
                    | K::Digit9))
            )
    }

    /// Draws what Java mods draw on the HUD, over Horizon's own HUD; tells the server the HUD's
    /// size when it changes. Fabric's HUD elements come after vanilla's bars and before the
    /// titles' layer ends: under chat and titles is close enough.
    pub(super) fn draw_java_hud(&mut self, batch: &mut HudBatch) {
        // The device client's HUD (this game's own JVM: java_device), over the server's.
        self.draw_own_client_hud(batch);
        let Some(hud) = self.java.hud.as_mut() else {
            return;
        };
        let size = (batch.width as i32, batch.height as i32);
        let scale = batch.scale;
        // The mods' 1.7.10 client lays its HUD out at this window's size and scale too.
        #[cfg(feature = "java-mods-1710")]
        Game::java1710_window_seen(size, scale);
        if hud.sent_size != Some((size.0, size.1, scale as i32)) {
            hud.sent_size = Some((size.0, size.1, scale as i32));
            self.send_java_screen_input(HUD_WINDOW, self.java_size_input(size, scale));
        }
        // Its images another's took the slot of, stored again.
        let lost: Vec<Value> = self
            .java
            .hud
            .as_ref()
            .map(|h| {
                h.images
                    .iter()
                    .filter(|i| {
                        let name = i.get("name").and_then(Value::as_str).unwrap_or_default();
                        self.java.images.own_image(name).is_none()
                    })
                    .cloned()
                    .collect()
            })
            .unwrap_or_default();
        for image in &lost {
            self.java.images.store_own_op(image);
        }
        let ops = std::mem::take(&mut self.java.hud.as_mut().expect("checked").ops);
        if !ops.is_empty() {
            self.draw_java_ops(batch, &ops);
        }
        self.dump_java_hud(&ops);
        if let Some(hud) = self.java.hud.as_mut() {
            hud.ops = ops;
        }
    }

    /// Back to the world from a client-only screen.
    fn leave_java_screen(&mut self) {
        if let Some(screen) = self.java.overlay.back.take() {
            self.screen = screen;
            return;
        }
        if std::mem::take(&mut self.java.overlay.mods_page) {
            // To the list it was opened from: Mod Menu's, or the Options' own.
            if horizon_client::title::mod_menu::came_from_menu() {
                horizon_client::title::mod_menu::reopen();
                self.open_options(false);
            } else {
                self.open_options_at(false, horizon_client::options_ui::Page::Mods);
            }
            return;
        }
        self.screen = Screen::Playing;
        if self.player.is_some() || self.remote.is_some() {
            self.capture(true);
        }
    }

    /// The window left a client-only screen on its own (Escape with no screen to take it): the
    /// mod hears it closed.
    pub(super) fn close_java_screen(&mut self) {
        if let Some(screen) = self.java.screen.take()
            && screen.window == CLIENT_WINDOW
        {
            self.send_java_screen_input(CLIENT_WINDOW, json!({"kind": "close"}));
        }
        self.leave_java_screen();
    }

    /// The open window's mod screen, when it has one: the window the server opened is still
    /// the one open, and the inventory screen shows it.
    pub(super) fn java_screen_window(&self) -> Option<i32> {
        let screen = self.java.screen.as_ref()?;
        if self.screen == Screen::JavaMod {
            return (screen.window == CLIENT_WINDOW).then_some(CLIENT_WINDOW);
        }
        let open = self.remote.as_ref()?.menu.as_ref()?.0;
        (self.screen == Screen::Inventory && open == screen.window).then_some(screen.window)
    }

    /// Draws the open mod screen in place of the container screen: false when there is none.
    pub(super) fn draw_java_screen(&mut self, batch: &mut HudBatch) -> bool {
        let Some(window) = self.java_screen_window() else {
            return false;
        };
        // The screen lays out in this GUI size, and hovers where the mouse is.
        let size = (batch.width as i32, batch.height as i32);
        let scale = batch.scale;
        let mouse = (self.cursor.input().0 as i32, self.cursor.input().1 as i32);
        // The mods' 1.7.10 client draws its screens at this window's size and scale.
        #[cfg(feature = "java-mods-1710")]
        Game::java1710_window_seen(size, scale);
        let screen = self.java.screen.as_mut().expect("checked");
        let now = std::time::Instant::now();
        let (send_size, send_mouse) = (
            screen.sent_size != Some((size.0, size.1, scale as i32)),
            move_due(screen.sent_mouse, screen.sent_mouse_at, mouse, now),
        );
        screen.sent_size = Some((size.0, size.1, scale as i32));
        if send_mouse {
            screen.sent_mouse = Some(mouse);
            screen.sent_mouse_at = Some(now);
        }
        if send_size {
            self.send_java_screen_input(window, self.java_size_input(size, scale));
        }
        if send_mouse {
            self.send_java_screen_input(
                window,
                json!({"kind": "move", "x": mouse.0, "y": mouse.1}),
            );
        }
        let ops = self
            .java
            .screen
            .as_ref()
            .map(|s| s.ops.clone())
            .unwrap_or_default();
        let (tooltip, lines_tooltip) = self.draw_java_ops(batch, &ops);
        if let Some(stack) = tooltip {
            let (x, y) = self.cursor.input();
            self.draw_stack_tooltip(batch, &stack, x, y);
        }
        if let Some(lines) = lines_tooltip {
            horizon_client::ui::tooltip(batch, &self.gui.atlas, &lines, self.cursor.input());
        }
        true
    }

    /// Draws a frame's operations (a mod screen's, or the HUD's): the item and text tooltips
    /// they ask for, for the caller to draw over them.
    #[allow(clippy::type_complexity)]
    pub(super) fn draw_java_ops(
        &mut self,
        batch: &mut HudBatch,
        ops: &[Value],
    ) -> (Option<ItemStack>, Option<Vec<horizon_client::text::Text>>) {
        let mut tooltip = None;
        let mut lines_tooltip = None;
        // GuiGraphics' scissor stack (enableScissor intersects with the one under it): what is
        // drawn while one is on is cut to it (Tech Reborn's energy and progress bars).
        let mut scissors: Vec<[f32; 4]> = Vec::new();
        for o in ops {
            // The GUI pose (Matrix3x2f: m00 m01 m10 m11 m20 m21). A translation moves the op;
            // anything more (a scale: Tom's Storage's small counts) transforms what it drew.
            let pose: [f32; 6] = match o.get("pose").and_then(Value::as_array) {
                Some(p) if p.len() == 6 => {
                    std::array::from_fn(|i| p[i].as_f64().unwrap_or(0.0) as f32)
                }
                _ => [1.0, 0.0, 0.0, 1.0, 0.0, 0.0],
            };
            let affine = pose[..4] != [1.0, 0.0, 0.0, 1.0];
            let (dx, dy) = if affine {
                (0.0, 0.0)
            } else {
                (pose[4], pose[5])
            };
            let start = batch.vertices.len();
            let rect = || {
                let (x0, y0) = (int(o, "x0") + dx, int(o, "y0") + dy);
                (x0, y0, int(o, "x1") + dx - x0, int(o, "y1") + dy - y0)
            };
            let atlas = &self.gui.atlas;
            match o.get("op").and_then(Value::as_str).unwrap_or_default() {
                "fill" => {
                    let (x, y, w, h) = rect();
                    let color = argb(o.get("color").and_then(Value::as_i64).unwrap_or(0));
                    let color = atlas.recolored.colors.as_ref().map_or(color, |c| c.fill(color));
                    batch.fill(atlas, x, y, w, h, color);
                }
                "mesh" => draw_mesh(batch, atlas, o),
                "gradient" => {
                    let top = argb(o.get("top").and_then(Value::as_i64).unwrap_or(0));
                    let bottom = argb(o.get("bottom").and_then(Value::as_i64).unwrap_or(0));
                    let [top, bottom] = [top, bottom].map(|color| atlas.recolored.colors.as_ref().map_or(color, |c| c.fill(color)));
                    batch.fill_gradient(atlas, rect(), top, bottom);
                }
                "blit"
                    if o.get("texture")
                        .and_then(Value::as_str)
                        .is_some_and(|t| t.starts_with("horizon:dynamic/")) =>
                {
                    // A mod's dynamic texture: its slot, the part of it the image fills.
                    let name = o.get("texture").and_then(Value::as_str).unwrap_or_default();
                    // One too big for a slot: its own texture, nearest when each of its pixels
                    // covers whole window pixels (pixel art stays sharp), else linear.
                    if let Some((id, w, h)) = self.java.images.own_image(name) {
                        let full = |key: &str| o.get(key).map_or(1.0, |_| int(o, key));
                        let r = horizon_client::hud::Rect {
                            u0: int(o, "u0").clamp(0.0, 1.0),
                            u1: full("u1").clamp(0.0, 1.0),
                            v0: int(o, "v0").clamp(0.0, 1.0),
                            v1: full("v1").clamp(0.0, 1.0),
                            w,
                            h,
                        };
                        let color = o
                            .get("color")
                            .and_then(Value::as_i64)
                            .map_or(u32::MAX, argb);
                        let (x, y, dw, dh) = rect();
                        let ratio = |drawn: f32, texels: f32| drawn * batch.scale / texels.max(1.0);
                        let (rx, ry) = (
                            ratio(dw.abs(), (r.u1 - r.u0).abs() * w as f32),
                            ratio(dh.abs(), (r.v1 - r.v0).abs() * h as f32),
                        );
                        let whole = |k: f32| k >= 0.99 && (k - k.round()).abs() < 0.02;
                        let linear = affine || !(whole(rx) && whole(ry));
                        batch.rect_uv(x, y, dw, dh, r, color);
                        batch.blend_since(start, horizon_client::hud::Blend::Image(id, linear));
                    } else {
                        let Some(&(_, slot, w, h)) =
                            self.java.images.slots.iter().find(|s| s.0 == name)
                        else {
                            continue;
                        };
                        let atlas = &self.gui.atlas;
                        let (sprite_name, slot_side) = horizon_client::hud::java_image_slot(slot);
                        let Some(sprite) = atlas.sprites.get(&sprite_name).copied() else {
                            continue;
                        };
                        let side = slot_side as f32;
                        let (fw, fh) = (
                            w.min(slot_side) as f32 / side,
                            h.min(slot_side) as f32 / side,
                        );
                        let (u, v) = ((sprite.u1 - sprite.u0) * fw, (sprite.v1 - sprite.v0) * fh);
                        let mut r = sprite;
                        r.u0 = sprite.u0 + int(o, "u0").clamp(0.0, 1.0) * u;
                        r.u1 = sprite.u0
                            + o.get("u1").map_or(1.0, |_| int(o, "u1")).clamp(0.0, 1.0) * u;
                        r.v0 = sprite.v0 + int(o, "v0").clamp(0.0, 1.0) * v;
                        r.v1 = sprite.v0
                            + o.get("v1").map_or(1.0, |_| int(o, "v1")).clamp(0.0, 1.0) * v;
                        let color = o
                            .get("color")
                            .and_then(Value::as_i64)
                            .map_or(u32::MAX, argb);
                        let (x, y, w, h) = rect();
                        batch.rect_uv(x, y, w, h, r, color);
                    }
                }
                kind @ ("blit" | "sprite") => {
                    // A sprite's texture as its atlas's sources lay it out, when the frame says
                    // (a mod's "single" source: textures/gui/x.png); else gui/sprites/.
                    let key = match o.get("texture").and_then(Value::as_str) {
                        Some(texture) => texture_key(texture),
                        None if kind == "blit" => String::new(),
                        None => {
                            sprite_key(o.get("sprite").and_then(Value::as_str).unwrap_or_default())
                        }
                    };
                    let Some(sprite) = atlas.sprites.get(&key).copied() else {
                        continue;
                    };
                    let (u, v) = (sprite.u1 - sprite.u0, sprite.v1 - sprite.v0);
                    // From the repeat of the texture it lies in (1.0 to 2.0 is all of it, once more).
                    let within = |a: f32, b: f32| {
                        let whole = (a.min(b) + 1e-4).floor();
                        (a - whole, b - whole)
                    };
                    let (u0, u1) = within(int(o, "u0"), o.get("u1").map_or(1.0, |_| int(o, "u1")));
                    let (v0, v1) = within(int(o, "v0"), o.get("v1").map_or(1.0, |_| int(o, "v1")));
                    let color = o
                        .get("color")
                        .and_then(Value::as_i64)
                        .map_or(u32::MAX, argb);
                    let (x, y, w, h) = rect();
                    // UVs past the texture repeat it (a menu background's 32x32 tile across
                    // the screen): one quad per repeat, as the atlas can't wrap.
                    let (du, dv) = (u1 - u0, v1 - v0);
                    let past = |a: f32, b: f32| a.max(b) > 1.0 + 1e-4;
                    let wraps = past(u0, u1) || past(v0, v1);
                    if !wraps {
                        let mut r = sprite;
                        r.u0 = sprite.u0 + u0 * u;
                        r.u1 = sprite.u0 + u1 * u;
                        r.v0 = sprite.v0 + v0 * v;
                        r.v1 = sprite.v0 + v1 * v;
                        batch.rect_uv(x, y, w, h, r, color);
                    } else if du > 0.0 && dv > 0.0 {
                        // Texture units per pixel, and each tile's piece of [u0, u1].
                        let (sx, sy) = (w / du, h / dv);
                        let mut tu = u0;
                        while tu < u1 - 1e-4 {
                            let next_u = (tu.floor() + 1.0).min(u1);
                            let mut tv = v0;
                            while tv < v1 - 1e-4 {
                                let next_v = (tv.floor() + 1.0).min(v1);
                                let (fu, fv) = (tu - tu.floor(), tv - tv.floor());
                                let mut r = sprite;
                                r.u0 = sprite.u0 + fu * u;
                                r.u1 = sprite.u0 + (fu + next_u - tu) * u;
                                r.v0 = sprite.v0 + fv * v;
                                r.v1 = sprite.v0 + (fv + next_v - tv) * v;
                                batch.rect_uv(
                                    x + (tu - u0) * sx,
                                    y + (tv - v0) * sy,
                                    (next_u - tu) * sx,
                                    (next_v - tv) * sy,
                                    r,
                                    color,
                                );
                                tv = next_v;
                            }
                            tu = next_u;
                        }
                    }
                }
                "text" => {
                    let (x, y) = (int(o, "x") + dx, int(o, "y") + dy);
                    // Font.adjustColor: text drawn with no alpha bits is opaque.
                    let raw = o.get("color").and_then(Value::as_i64).unwrap_or(-1);
                    let raw = if raw & 0xFC00_0000 == 0 {
                        raw | 0xFF00_0000
                    } else {
                        raw
                    };
                    let color = argb(raw);
                    let shadow = o.get("shadow").and_then(Value::as_bool).unwrap_or(false);
                    // (Where it is once posed: what it is written on is there already.)
                    let posed = [pose[0] * x + pose[2] * y + pose[4], pose[1] * x + pose[3] * y + pose[5]];
                    let color = batch.label_color(atlas, posed, color, shadow);
                    if let Some(text) = o.get("text").and_then(Value::as_str) {
                        batch.text(atlas, text, x, y, color, shadow);
                    } else if let Some(json) = o.get("json").and_then(Value::as_str)
                        && let Ok(value) = serde_json::from_str::<Value>(json)
                    {
                        let text = self.translated(value);
                        batch.text_styled(atlas, &text, x, y, color, shadow);
                    }
                }
                "item" => {
                    if let Some(stack) = stack(o) {
                        let (x, y) = carried_at(o, (self.cursor.input().0 as f32, self.cursor.input().1 as f32)).unwrap_or((int(o, "x") + dx, int(o, "y") + dy));
                        self.draw_item_model(batch, &stack, x, y);
                    }
                }
                "decorations" => {
                    if let Some(stack) = stack(o) {
                        let count = o.get("count").and_then(Value::as_str).map(str::to_owned);
                        let (x, y) = carried_at(o, (self.cursor.input().0 as f32, self.cursor.input().1 as f32)).unwrap_or((int(o, "x") + dx, int(o, "y") + dy));
                        self.draw_item_decorations(batch, &stack, x, y, count);
                    }
                }
                "scissor" => {
                    // Its corners through the pose, as ScreenRectangle.transformMaxBounds.
                    let (x0, y0, x1, y1) = (int(o, "x0"), int(o, "y0"), int(o, "x1"), int(o, "y1"));
                    let at = |x: f32, y: f32| {
                        [
                            pose[0] * x + pose[2] * y + pose[4],
                            pose[1] * x + pose[3] * y + pose[5],
                        ]
                    };
                    let corners = [at(x0, y0), at(x1, y0), at(x0, y1), at(x1, y1)];
                    let mut r = [
                        f32::INFINITY,
                        f32::INFINITY,
                        f32::NEG_INFINITY,
                        f32::NEG_INFINITY,
                    ];
                    for [x, y] in corners {
                        r = [r[0].min(x), r[1].min(y), r[2].max(x), r[3].max(y)];
                    }
                    if let Some(under) = scissors.last() {
                        r = [
                            r[0].max(under[0]),
                            r[1].max(under[1]),
                            r[2].min(under[2]),
                            r[3].min(under[3]),
                        ];
                    }
                    scissors.push(r);
                    continue;
                }
                "unscissor" => {
                    scissors.pop();
                    continue;
                }
                "item_tooltip" => tooltip = stack(o),
                "tooltip" => {
                    let lines: Vec<horizon_client::text::Text> = o
                        .get("lines")
                        .and_then(Value::as_array)
                        .into_iter()
                        .flatten()
                        .filter_map(|l| serde_json::from_str::<Value>(l.as_str()?).ok())
                        .map(|v| self.translated(v))
                        .collect();
                    lines_tooltip = Some(lines);
                }
                _ => {}
            }
            if affine {
                for v in &mut batch.vertices[start..] {
                    let [x, y] = [v.pos[0], v.pos[1]];
                    v.pos[0] = pose[0] * x + pose[2] * y + pose[4];
                    v.pos[1] = pose[1] * x + pose[3] * y + pose[5];
                }
            }
            if let Some(&[x0, y0, x1, y1]) = scissors.last()
                && batch.vertices.len() > start
            {
                batch.clip_since(start, x0, y0, x1, y1);
            }
        }
        (tooltip, lines_tooltip)
    }

    /// A frame's operations with its images stored as they arrive (a frame may be replaced
    /// by the next before it is drawn; its images are sent once).
    pub(super) fn take_java_images(&mut self, ops: &[Value]) -> Vec<Value> {
        let mut kept = Vec::with_capacity(ops.len());
        for o in ops {
            if o.get("op").and_then(Value::as_str) == Some("image") {
                self.store_java_image(o);
            } else {
                kept.push(o.clone());
            }
        }
        kept
    }

    /// Gives up the places of the images whose names start with `prefix` (they are stored again when sent).
    pub(super) fn drop_java_images(&mut self, prefix: &str) {
        self.java.images.slots.retain(|s| !s.0.starts_with(prefix));
    }

    /// Whether an image of this size can be stored without taking the place of one of `used` (each of those is made the last
    /// to give its place up).
    pub(super) fn java_image_room(&mut self, used: &std::collections::HashSet<String>, w: u32, h: u32) -> bool {
        use horizon_client::hud::{JAVA_BIG_IMAGE_SLOTS, JAVA_IMAGE_SIZE, JAVA_IMAGE_SLOTS};
        let slots = &mut self.java.images.slots;
        slots.sort_by_key(|s| used.contains(&s.0));
        let big = w > JAVA_IMAGE_SIZE || h > JAVA_IMAGE_SIZE;
        let taken = slots.iter().filter(|s| (s.1 >= JAVA_IMAGE_SLOTS) == big && used.contains(&s.0)).count();
        taken < if big { JAVA_BIG_IMAGE_SLOTS } else { JAVA_IMAGE_SLOTS }
    }

    /// A mod's dynamic texture's pixels (`{"op":"image","name","width","height","rgba"}`):
    /// into an atlas slot (its own again, else a free one, else the least recently stored),
    /// shrunk to fit.
    pub(super) fn store_java_image(&mut self, o: &Value) {
        let (Some(name), Some(rgba)) = (
            o.get("name").and_then(Value::as_str),
            image_pixels(o),
        ) else {
            return;
        };
        let mut rgba = rgba;
        let (w, h) = (int(o, "width") as u32, int(o, "height") as u32);
        if w == 0 || h == 0 || rgba.len() < (w * h * 4) as usize {
            return;
        }
        // A window's picture sent by the 1.7.10 mods' client (`Recorder1710`): dark when the game's own are.
        let window = name.starts_with("horizon:dynamic/t1710_");
        let recolored = window && self.gui.atlas.recolored.colors.as_ref().is_some_and(|c| w <= 512 && h <= 512 && c.apply(name, w, h, &mut rgba));
        use horizon_client::hud::{
            JAVA_BIG_IMAGE_SIZE, JAVA_BIG_IMAGE_SLOTS, JAVA_IMAGE_SIZE, JAVA_IMAGE_SLOTS,
            java_image_slot,
        };
        // Bigger than a big slot: a texture of its own, as sent. A GPU target or dynamic
        // texture is only blitted (drawn from there); anything else (a model's texture) keeps
        // a slot as well, shrunk, for what draws from the atlas.
        // The 1.7.10 client's screen, at its gui pixels now (a quarter of the window or less), is blitted whole as well.
        if w > JAVA_BIG_IMAGE_SIZE || h > JAVA_BIG_IMAGE_SIZE || name == "horizon:dynamic/forge1710_screen" {
            let only_blitted = name.starts_with("horizon:dynamic/");
            let pixels = rgba[..(w * h * 4) as usize].to_vec();
            self.java.images.store_own(name, w, h, pixels);
            if only_blitted {
                self.java.images.slots.retain(|s| s.0 != name);
                return;
            }
        }
        // Images bigger than a small slot take a big one (small and big slots are evicted
        // apart, least recently stored first).
        let big = w > JAVA_IMAGE_SIZE || h > JAVA_IMAGE_SIZE;
        let range = if big {
            JAVA_IMAGE_SLOTS..JAVA_IMAGE_SLOTS + JAVA_BIG_IMAGE_SLOTS
        } else {
            0..JAVA_IMAGE_SLOTS
        };
        let images = &mut self.java.images.slots;
        let own = images
            .iter()
            .position(|s| s.0 == name && range.contains(&s.1));
        let slot = match own {
            Some(i) => images.remove(i).1,
            None => {
                images.retain(|s| s.0 != name);
                match range.clone().find(|r| !images.iter().any(|s| s.1 == *r)) {
                    Some(free) => free,
                    None => {
                        let oldest = images
                            .iter()
                            .position(|s| range.contains(&s.1))
                            .unwrap_or(0);
                        images.remove(oldest).1
                    }
                }
            }
        };
        images.push((name.to_owned(), slot, w, h));
        let (sprite_name, side) = java_image_slot(slot);
        let Some(place) = self.gui.atlas.sprites.get(&sprite_name).copied() else {
            return;
        };
        self.gui.atlas.recolored.set(place, recolored);
        // Nearest-neighbour into the slot's square (the part the image fills).
        let (sw, sh) = (w.min(side), h.min(side));
        let mut out = vec![0u8; (side * side * 4) as usize];
        for y in 0..sh {
            for x in 0..sw {
                let (sx, sy) = (x * w / sw, y * h / sh);
                let from = ((sy * w + sx) * 4) as usize;
                let to = ((y * side + x) * 4) as usize;
                out[to..to + 4].copy_from_slice(&rgba[from..from + 4]);
            }
        }
        let out = std::sync::Arc::new(out);
        self.java.images.drawn.insert(slot, out.clone());
        self.draw_java_image(slot, &out);
    }

    /// Uploads `pixels`, a whole square, into atlas slot `slot`.
    fn draw_java_image(&mut self, slot: usize, pixels: &[u8]) {
        let (sprite_name, side) = horizon_client::hud::java_image_slot(slot);
        let Some(rect) = self.gui.atlas.sprites.get(&sprite_name).copied() else {
            return;
        };
        let (aw, ah) = (self.gui.atlas.width as f32, self.gui.atlas.height as f32);
        self.map_patches.push(horizon_client::font::Patch {
            x: (rect.u0 * aw).round() as u32,
            y: (rect.v0 * ah).round() as u32,
            width: side,
            height: side,
            rgba: pixels.to_vec(),
        });
    }

    /// Draws the mods' images into the atlas again, after it was made anew: its slots are blank, and models with nothing in
    /// their texture are not seen (every mob of a mod's, after a shader pack was picked).
    pub(in crate::game) fn redraw_java_images(&mut self) {
        let slots = &self.java.images.slots;
        let taken: Vec<_> = (self.java.images.drawn.iter())
            .filter(|(slot, _)| slots.iter().any(|s| s.1 == **slot))
            .map(|(slot, pixels)| (*slot, pixels.clone()))
            .collect();
        for (slot, pixels) in taken {
            self.draw_java_image(slot, &pixels);
        }
    }

    /// A component as the screen shows it: its translations resolved in the game's language.
    fn translated(&self, mut component: Value) -> horizon_client::text::Text {
        older_words(&mut component);
        horizon_client::scoreboard::comp_text(&component).resolve_legacy()
    }

    /// A size input: the GUI's size and scale, and the framebuffer's (mods' full-screen
    /// targets and pictures in picture are made at those).
    fn java_size_input(&self, size: (i32, i32), scale: f32) -> Value {
        let (px_w, px_h) = self.renderer.as_ref().map_or(
            (
                (size.0 as f32 * scale) as u32,
                (size.1 as f32 * scale) as u32,
            ),
            |r| (r.config.width, r.config.height),
        );
        json!({"kind": "size", "width": size.0, "height": size.1, "scale": scale.round() as i32,
               "px_w": px_w, "px_h": px_h})
    }

    fn send_java_screen_input(&mut self, window: i32, mut input: Value) {
        input["window"] = json!(window);
        // A 1.7.10 mod's container screen (java_mods_1710) takes its own input.
        #[cfg(feature = "java-mods-1710")]
        {
            // (Here only for a game that is its own server: a player of one, single player's too, sends it, and the server
            // acts as them, or what a click did to their items was done to this game's copy of them.)
            if window == CLIENT_WINDOW && self.remote.is_none() && Game::java1710_screen_open() {
                self.java1710_screen_input(&input);
                return;
            }
        }
        // The device client's screen (this game's own JVM: java_device) takes its own input.
        if window == CLIENT_WINDOW && Game::java_device_screen_open() {
            self.device_screen_input(&input);
            return;
        }
        // This game's own client (mods' client half here): its windows' input.
        if Self::own_client_takes(&input) {
            self.own_client_input(&input);
            return;
        }
        if Self::own_client_also(&input) {
            self.own_client_input(&input);
        }
        let data = input.to_string().into_bytes();
        self.send(S::CustomPayload(CustomPayload {
            channel: INPUT.into(),
            data,
        }));
    }

    /// Mouse and keys over the open mod screen go to it: false when none is open.
    pub(super) fn java_screen_mouse(&mut self, kind: &str, right: bool) -> bool {
        let (x, y) = self.cursor.input();
        let mods = if self.has_shift_down() { SHIFT } else { 0 };
        let Some(window) = self.java_mouse_window(kind) else {
            // A press the inventory takes itself (its slots): the mods' overlay hears it too, as
            // mods hear every click on a vanilla screen (a search box lets go of the keyboard).
            if kind == "press" && self.java_screen_window().is_none() && self.java_overlay_on() {
                self.send_java_screen_input(
                    OVERLAY_WINDOW,
                    json!({"kind": kind, "x": x, "y": y, "button": if right { 3 } else { 1 },
                           "mods": mods, "horizon": true}),
                );
            }
            return false;
        };
        self.send_java_screen_input(
            window,
            // 26.3's buttons count from one (InputConstants.MOUSE_BUTTON_LEFT, _RIGHT).
            json!({"kind": kind, "x": x, "y": y, "button": if right { 3 } else { 1 }, "mods": mods}),
        );
        true
    }

    /// A mouse button pressed or released on a client-only mod screen (`Screen::JavaMod`).
    pub(super) fn java_screen_click(&mut self, pressed: bool, button: winit::event::MouseButton) {
        let kind = if pressed { "press" } else { "release" };
        self.java_screen_mouse(kind, button == winit::event::MouseButton::Right);
    }

    pub(super) fn java_screen_scroll(&mut self, h: f64, v: f64) -> bool {
        let Some(window) = self.java_mouse_window("scroll") else {
            return false;
        };
        let (x, y) = self.cursor.input();
        self.send_java_screen_input(
            window,
            json!({"kind": "scroll", "x": x, "y": y, "h": h, "v": v}),
        );
        true
    }

    /// A scripted key press (horizon-ctl) on a mod screen that takes it: it types its letter
    /// or digit, as the window's would. False when no mod screen takes it.
    pub(super) fn java_screen_scripted_key(&mut self, key: KeyCode) -> bool {
        if !self.java_screen_takes(key) {
            return false;
        }
        let text = key_text(key);
        self.java_screen_key(key, text.as_deref());
        true
    }

    /// A key for the open mod screen (GLFW's key code); Escape and the inventory key stay the
    /// game's, closing the window.
    /// Whether a mod screen takes this key: every key but Escape and the inventory key, which
    /// stay Horizon's (they close the menu) unless one of its text boxes is typed in, and none
    /// while Horizon's own recipe book search is.
    pub(super) fn java_screen_takes(&self, key: KeyCode) -> bool {
        // The inventory overlay: every key but Escape while a text box of the mods is typed
        // in; when not, the keys the inventory screen doesn't use itself (a recipe viewer's,
        // over a slot or its entries).
        if self.java_screen_window().is_none() && self.java_overlay_on() {
            return if self.java.overlay.typing {
                key != KeyCode::Escape
            } else {
                !self.inventory_screen_key(key) && !self.recipe_search_focused()
            };
        }
        let Some(screen) = &self.java.screen else {
            return false;
        };
        // A client-only screen takes every key, Escape too: the screen closes itself (to its
        // parent, for a settings page), as vanilla's Screen.keyPressed does.
        if self.screen == Screen::JavaMod {
            return screen.window == CLIENT_WINDOW;
        }
        key != KeyCode::Escape
            && (screen.typing || self.settings.keys.translate(key) != Some(Ok(KeyCode::KeyE)))
            && !self.recipe_search_focused()
            && self.java_screen_window().is_some()
    }

    /// A key press on a mod screen: `Screen.keyPressed` with 26.3's key code, then the
    /// typed characters (`charTyped`), as vanilla's keyboard handler sends both.
    pub(super) fn java_screen_key(&mut self, key: KeyCode, text: Option<&str>) -> bool {
        let mut slot = None;
        let window = match self.java_screen_window() {
            Some(window) => window,
            None if self.java_overlay_on() => {
                // Over one of Horizon's slots: the slot (the inventory menu's index), which the
                // screen under the overlay has hovered, as vanilla's mouse over it would.
                slot = self
                    .inventory_target()
                    .0
                    .and_then(|i| Self::menu_slot_index("inventory", i));
                OVERLAY_WINDOW
            }
            None => return false,
        };
        let mut mods = 0;
        if self.has_shift_down() {
            mods |= SHIFT;
        }
        if self.has_control_down() {
            mods |= CONTROL;
        }
        if let Some(code) = sdl_key(key) {
            let mut input = json!({"kind": "key", "key": code, "keycode": sdl_keycode(key, code), "mods": mods});
            if let Some(slot) = slot {
                input["slot"] = json!(slot);
            }
            self.send_java_screen_input(window, input);
        }
        for ch in text.unwrap_or("").chars().filter(|c| !c.is_control()) {
            self.send_java_screen_input(window, json!({"kind": "char", "char": ch as u32}));
        }
        true
    }

    /// Characters typed into a mod screen (`charTyped`): the control socket's `type`. False
    /// when no mod screen is open.
    pub(super) fn java_screen_chars(&mut self, text: &str) -> bool {
        let Some(window) = self.java_screen_window() else {
            return false;
        };
        for ch in text.chars().filter(|c| !c.is_control()) {
            self.send_java_screen_input(window, json!({"kind": "char", "char": ch as u32}));
        }
        true
    }
}

/// The text a letter, digit or space key types (scripted presses carry none of their own).
pub(super) fn key_text(key: KeyCode) -> Option<String> {
    let name = format!("{key:?}");
    if key == KeyCode::Space {
        return Some(" ".into());
    }
    let ch = name
        .strip_prefix("Key")
        .or_else(|| name.strip_prefix("Digit"))
        .filter(|rest| rest.len() == 1)?;
    Some(ch.to_lowercase())
}

/// SDL3's key code for a key (`KeyEvent.shortcutKey`, what text boxes' editing keys and
/// shortcuts match): a character key's character, others their scancode with bit 30 set.
fn sdl_keycode(key: KeyCode, scancode: i32) -> i32 {
    use KeyCode as K;
    if let Some(text) = key_text(key) {
        return text.chars().next().map_or(scancode, |c| c as i32);
    }
    match key {
        K::Enter => 13,
        K::Escape => 27,
        K::Backspace => 8,
        K::Tab => 9,
        K::Delete => 127,
        K::Minus => '-' as i32,
        K::Equal => '=' as i32,
        K::BracketLeft => '[' as i32,
        K::BracketRight => ']' as i32,
        K::Backslash => '\\' as i32,
        K::Semicolon => ';' as i32,
        K::Quote => '\'' as i32,
        K::Backquote => '`' as i32,
        K::Comma => ',' as i32,
        K::Period => '.' as i32,
        K::Slash => '/' as i32,
        _ => scancode | 1 << 30,
    }
}

/// `InputConstants.MOD_SHIFT` and `MOD_CONTROL` (SDL3's `KMOD_SHIFT`, `KMOD_CTRL`).
const SHIFT: i32 = 3;
const CONTROL: i32 = 192;

/// winit's key → 26.3's key code (`InputConstants.KEY_*`: SDL3 scancodes, the USB HID usage
/// numbers), what Java screens compare against.
fn sdl_key(key: KeyCode) -> Option<i32> {
    use KeyCode as K;
    let letters = [
        K::KeyA,
        K::KeyB,
        K::KeyC,
        K::KeyD,
        K::KeyE,
        K::KeyF,
        K::KeyG,
        K::KeyH,
        K::KeyI,
        K::KeyJ,
        K::KeyK,
        K::KeyL,
        K::KeyM,
        K::KeyN,
        K::KeyO,
        K::KeyP,
        K::KeyQ,
        K::KeyR,
        K::KeyS,
        K::KeyT,
        K::KeyU,
        K::KeyV,
        K::KeyW,
        K::KeyX,
        K::KeyY,
        K::KeyZ,
    ];
    let digits = [
        K::Digit1,
        K::Digit2,
        K::Digit3,
        K::Digit4,
        K::Digit5,
        K::Digit6,
        K::Digit7,
        K::Digit8,
        K::Digit9,
        K::Digit0,
    ];
    let numpad = [
        K::Numpad1,
        K::Numpad2,
        K::Numpad3,
        K::Numpad4,
        K::Numpad5,
        K::Numpad6,
        K::Numpad7,
        K::Numpad8,
        K::Numpad9,
        K::Numpad0,
    ];
    let functions = [
        K::F1,
        K::F2,
        K::F3,
        K::F4,
        K::F5,
        K::F6,
        K::F7,
        K::F8,
        K::F9,
        K::F10,
        K::F11,
        K::F12,
    ];
    let at =
        |keys: &[KeyCode], base: i32| keys.iter().position(|k| *k == key).map(|i| base + i as i32);
    if let Some(code) = at(&letters, 4)
        .or_else(|| at(&digits, 30))
        .or_else(|| at(&numpad, 89))
        .or_else(|| at(&functions, 58))
    {
        return Some(code);
    }
    Some(match key {
        K::Enter => 40,
        K::Escape => 41,
        K::Backspace => 42,
        K::Tab => 43,
        K::Space => 44,
        K::Minus => 45,
        K::Equal => 46,
        K::BracketLeft => 47,
        K::BracketRight => 48,
        K::Backslash => 49,
        K::Semicolon => 51,
        K::Quote => 52,
        K::Backquote => 53,
        K::Comma => 54,
        K::Period => 55,
        K::Slash => 56,
        K::CapsLock => 57,
        K::Insert => 73,
        K::Home => 74,
        K::PageUp => 75,
        K::Delete => 76,
        K::End => 77,
        K::PageDown => 78,
        K::ArrowRight => 79,
        K::ArrowLeft => 80,
        K::ArrowDown => 81,
        K::ArrowUp => 82,
        K::NumLock => 83,
        K::NumpadDivide => 84,
        K::NumpadMultiply => 85,
        K::NumpadSubtract => 86,
        K::NumpadAdd => 87,
        K::NumpadEnter => 88,
        K::NumpadDecimal => 99,
        K::ControlLeft => 224,
        K::ShiftLeft => 225,
        K::AltLeft => 226,
        K::SuperLeft => 227,
        K::ControlRight => 228,
        K::ShiftRight => 229,
        K::AltRight => 230,
        K::SuperRight => 231,
        _ => return None,
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::{Duration, Instant};

    /// A fast mouse sends a move at most every MOVE_EVERY; where it stops always goes.
    #[test]
    fn moves_are_spaced_and_the_last_goes() {
        let t0 = Instant::now();
        assert!(move_due(None, None, (1, 1), t0));
        // Moved again 5 ms later: held back.
        assert!(!move_due(
            Some((1, 1)),
            Some(t0),
            (2, 2),
            t0 + Duration::from_millis(5)
        ));
        // The mouse stopped at (2, 2): it goes once the interval passed.
        assert!(move_due(Some((1, 1)), Some(t0), (2, 2), t0 + MOVE_EVERY));
        // Unmoved: nothing to send however long ago.
        assert!(!move_due(
            Some((2, 2)),
            Some(t0),
            (2, 2),
            t0 + Duration::from_secs(5)
        ));
    }
}

/// An image op's pixels: `"rgba"` (base64), or `"rgbaz"` (base64 of their zlib: the 1.7.10 client's screens).
fn image_pixels(o: &Value) -> Option<Vec<u8>> {
    if let Some(packed) = o.get("rgbaz").and_then(Value::as_str) {
        use std::io::Read as _;
        let bytes = horizon_client::skins::base64_decode(packed)?;
        let mut out = Vec::new();
        flate2::read::ZlibDecoder::new(&bytes[..]).read_to_end(&mut out).ok()?;
        return Some(out);
    }
    o.get("rgba")
        .and_then(Value::as_str)
        .and_then(horizon_client::skins::base64_decode)
}
