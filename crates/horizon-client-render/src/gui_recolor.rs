//! Dark GUIs: the windows of the game and of every mod in other colours, whoever drew them. Nearly all of them are drawn
//! from vanilla's few greys (the panel `C6C6C6`, a slot `8B8B8B`, their light and dark edges), so a table from those to
//! others recolours each as it is loaded, with no picture of the mod's to be made. The table is a file of a resource
//! pack ([`FILE`]): Skyline's own "Dark GUIs" ([`pack`]) has nothing else in it, and any pack may bring its own.
//! A light window in other colours (Applied Energistics' blue-grey, a parchment, a toast) is darkened the same way, by how
//! light each of its pixels is, its tint kept. What is dark already, a flame, a tank's colours stay as drawn.
use crate::hud::Rect as Area;
use horizon_assets::resource_source::{Resource, ResourceSource};
use std::collections::BTreeMap;

/// `{"colors": {"c6c6c6": "4d4d4d", ...}, "text": "cfcfcf"}`: greys and what they become (those between are blended),
/// and the colour of labels written in dark grey or black on a recoloured window.
pub const FILE: &str = "assets/horizon/gui_colors.json";
/// The built-in pack's id in the list of resource packs.
pub const PACK: &str = "dark_guis";

const PANEL: u8 = 0xC6;
const SLOT: u8 = 0x8B;

#[derive(Clone, Debug)]
pub struct Recolor {
    greys: [[u8; 3]; 256],
    text: [u8; 3],
}

fn hex(text: &str) -> Option<[u8; 3]> {
    let n = u32::from_str_radix(text.trim_start_matches('#'), 16).ok()?;
    (text.trim_start_matches('#').len() == 6).then(|| [(n >> 16) as u8, (n >> 8) as u8, n as u8])
}

impl Recolor {
    pub fn read(root: &ResourceSource) -> Option<Self> {
        Self::parse(&root.read(FILE).ok()?)
    }

    pub fn parse(json: &[u8]) -> Option<Self> {
        let json: serde_json::Value = serde_json::from_slice(json).ok()?;
        let mut stops: BTreeMap<u8, [u8; 3]> = BTreeMap::new();
        for (from, to) in json.get("colors")?.as_object()? {
            let (from, to) = (hex(from)?, hex(to.as_str()?)?);
            stops.insert(from[0], to);
        }
        let (first, last) = (*stops.first_key_value()?.1, *stops.last_key_value()?.1);
        let greys = std::array::from_fn(|g| {
            let g = g as u8;
            let under = stops.range(..=g).next_back();
            let over = stops.range(g..).next();
            match (under, over) {
                (Some((a, from)), Some((b, to))) if a != b => {
                    let t = f32::from(g - a) / f32::from(b - a);
                    std::array::from_fn(|i| {
                        (f32::from(from[i]) + (f32::from(to[i]) - f32::from(from[i])) * t).round()
                            as u8
                    })
                }
                (Some((_, c)), _) => {
                    if over.is_some() {
                        *c
                    } else {
                        last
                    }
                }
                _ => first,
            }
        });
        let text = json
            .get("text")
            .and_then(|t| hex(t.as_str()?))
            .unwrap_or([0xC9; 3]);
        Some(Self { greys, text })
    }

    /// Whether a texture of this atlas name is one of a window's. The HUD and the title are over the world.
    pub fn is_window(name: &str) -> bool {
        let path = name.split_once(':').map_or(name, |(_, path)| path);
        // An open book is paper, not a window.
        let file = path.rsplit('/').next().unwrap_or(path);
        if file.split(['_', '.']).any(|word| word == "book") && !path.contains("recipe_book") {
            return false;
        }
        // (Of the HUD, the hotbar and the frame on the slot in hand.)
        path.contains("hud/hotbar") || path.contains("gui") && !["hud/", "gui/title", "realms", "slot_highlight"].iter().any(|n| path.contains(n))
    }

    /// Recolours a window's picture (RGBA8), a button's among them (`name`); whether it did.
    pub fn apply(&self, name: &str, w: u32, h: u32, rgba: &mut [u8]) -> bool {
        let (mut opaque, mut panel, mut slot, mut known, mut light) = (0u32, 0u32, 0u32, 0u32, 0u32);
        // How many pixels are how light (sixteen steps), and the sum of their colours' strengths.
        let mut levels = [(0u32, 0u32); 16];
        for p in rgba.chunks_exact(4).filter(|p| p[3] == 255) {
            opaque += 1;
            if p[0] == p[1] && p[1] == p[2] {
                panel += u32::from(p[0] == PANEL);
                slot += u32::from(p[0] == SLOT);
                known += u32::from(matches!(p[0], PANEL | SLOT | 0xFF | 0x37 | 0x55 | 0));
            }
            let bright = lightness(p);
            light += u32::from(bright >= LIGHT);
            let level = &mut levels[usize::from(bright >> 4)];
            *level = (level.0 + 1, level.1 + u32::from(strength(p)));
        }
        if opaque == 0 {
            return false;
        }
        if name.contains("/widget/") || name.contains("hud/hotbar") {
            // A button's white edge is the one pointed at; the hotbar's frame is white all round.
            dim(rgba, if name.contains("hud/") { 0xFF } else { 0xEF });
            return false;
        }
        // Vanilla's greys: a whole window or a piece of one, a slot or tab by itself, or a tile a window is made of.
        let vanilla = panel >= 64
            || (panel + slot) * 4 >= opaque && known * 5 >= opaque * 3
            || panel > 0 && w * h <= 1024 && known * 5 >= opaque * 4;
        // Or light all over, whatever its colour.
        if !vanilla && light * 20 < opaque * 9 {
            return false;
        }
        // Its own panel's lightness: the lightest there is a good part of, white edges aside when there is another.
        let much = |level: &usize| levels[*level].0 * 7 >= opaque;
        let own = (usize::from(LIGHT >> 4)..15).rev().find(much).unwrap_or(15);
        let reach = if vanilla { f32::from(PANEL) } else { (own * 16 + 15) as f32 };
        let tinted = !vanilla && levels[own].1 > levels[own].0 * 40;
        for (i, p) in rgba.chunks_exact_mut(4).enumerate().take((w * h) as usize) {
            let (bright, strong) = (lightness(p), strength(p));
            if p[3] == 0 || strong > if vanilla { 6 } else { 40 } && !(tinted && bright >= LIGHT) {
                continue;
            }
            let level = (f32::from(bright) * f32::from(PANEL) / reach).round().min(255.0) as u8;
            let mut to = self.greys[usize::from(level)];
            if tinted {
                // As dark as a grey one would be, in its own colour.
                let k = f32::from(to[1]) / f32::from(bright.max(1));
                to = [p[0], p[1], p[2]].map(|c| (f32::from(c) * k).round().min(255.0) as u8);
            } else if level == PANEL {
                // A little grain, the same wherever a window's pieces are cut: flat, so large an area looks empty.
                let (x, y) = (i as u32 % w, i as u32 / w);
                let grain = match (x.wrapping_mul(7) ^ y.wrapping_mul(13)) % 16 {
                    0 | 5 => 2i16,
                    9 => -2,
                    _ => 0,
                };
                to = to.map(|c| (i16::from(c) + grain).clamp(0, 255) as u8);
            }
            p[..3].copy_from_slice(&to);
        }
        true
    }

    /// A label's colour (ABGR, as [`crate::hud::rgba`] packs it) as it is to be on a recoloured window: dark greys and
    /// black the table's light one, other dark colours lighter, the rest its own.
    pub fn label(&self, color: u32) -> u32 {
        if !Self::is_dark(color) {
            return color;
        }
        let [r, g, b, a] = color.to_le_bytes();
        let most = r.max(g).max(b);
        let to = if most - r.min(g).min(b) < 0x20 {
            self.text
        } else {
            // (Half way to white, for a deep blue to be read too.)
            [r, g, b].map(|c| ((f32::from(c) / f32::from(most) * 0.5 + 0.5) * 225.0) as u8)
        };
        u32::from_le_bytes([to[0], to[1], to[2], a])
    }

    /// Too dark to be read on a dark window.
    pub fn is_dark(color: u32) -> bool {
        let [r, g, b, _] = color.to_le_bytes();
        r.max(g).max(b) < 0x80
    }

    /// A plain rectangle's colour (ABGR): the panel's and the slot's become theirs, the light over a slot is
    /// softer, the rest stays.
    pub fn fill(&self, color: u32) -> u32 {
        let [r, g, b, a] = color.to_le_bytes();
        // The light over the slot under the mouse, as every mod up to 1.21.1 draws it: too bright on a dark one.
        if color == 0x80FF_FFFF {
            return 0x33FF_FFFF;
        }
        if r == g && g == b && matches!(r, PANEL | SLOT) {
            let [r, g, b] = self.greys[usize::from(r)];
            return u32::from_le_bytes([r, g, b, a]);
        }
        color
    }
}

/// From here a pixel is light.
const LIGHT: u8 = 0x98;

fn lightness(p: &[u8]) -> u8 {
    ((u32::from(p[0]) * 3 + u32::from(p[1]) * 5 + u32::from(p[2]) * 2) / 10) as u8
}

/// How far from grey.
fn strength(p: &[u8]) -> u8 {
    p[0].max(p[1]).max(p[2]) - p[0].min(p[1]).min(p[2])
}

/// A button, a slider, the hotbar: its greys up to `lightest` a good deal darker.
fn dim(rgba: &mut [u8], lightest: u8) {
    for p in rgba.chunks_exact_mut(4).filter(|p| p[3] > 0) {
        if strength(p) <= 24 && lightness(p) <= lightest {
            p[..3].iter_mut().for_each(|c| *c = (u16::from(*c) * 11 / 20) as u8);
        }
    }
}

/// The built-in pack: the table, and what a pack says of itself.
pub fn pack(format: (i64, i64)) -> ResourceSource {
    let meta = serde_json::json!({"pack": {
        "description": {"translate": "horizon.resourcepack.dark_guis.description"},
        "min_format": [format.0, format.1], "max_format": [format.0, format.1],
    }});
    let colors = serde_json::json!({
        "colors": {
            "000000": "0d0d0d", "212121": "1f1f1f", "373737": "1a1a1a", "555555": "262626", "6f6f6f": "4a4a4a",
            "8b8b8b": "3a3a3a", "a0a0a0": "424242", "c6c6c6": "4d4d4d", "dedede": "5c5c5c", "ffffff": "696969",
        },
        "text": "cfcfcf",
    });
    ResourceSource::indexed(BTreeMap::from([
        (
            "pack.mcmeta".to_owned(),
            Resource::bytes(meta.to_string().into_bytes()),
        ),
        (
            FILE.to_owned(),
            Resource::bytes(colors.to_string().into_bytes()),
        ),
    ]))
}

/// The atlas places of the recoloured pictures: what tells a label on one from a label elsewhere.
#[derive(Clone, Debug, Default)]
pub struct Recolored {
    pub colors: Option<Recolor>,
    pub places: Vec<Area>,
}

impl Recolored {
    pub fn has(&self, [u, v]: [f32; 2]) -> bool {
        self.places
            .iter()
            .any(|r| (r.u0..=r.u1).contains(&u) && (r.v0..=r.v1).contains(&v))
    }

    pub fn set(&mut self, place: Area, on: bool) {
        self.places.retain(|r| r.u0 != place.u0 || r.v0 != place.v0);
        if on {
            self.places.push(place);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn dark() -> Recolor {
        Recolor::read(&pack((1, 0))).expect("the built-in table reads")
    }

    fn picture(colors: &[([u8; 4], usize)]) -> Vec<u8> {
        colors.iter().flat_map(|(c, n)| c.repeat(*n)).collect()
    }

    /// A book is paper to read, the game's and the mods': it stays white, its text black. The recipe book is a window.
    #[test]
    fn a_book_stays_as_it_is() {
        for book in ["gui/book", "patchouli:gui/book_brown", "textures/gui/book.png"] {
            assert!(!Recolor::is_window(book), "{book}");
        }
        for window in ["gui/recipe_book", "gui/sprites/recipe_book/tab", "gui/uncrafting_table_nobook"] {
            assert!(Recolor::is_window(window), "{window}");
        }
    }

    #[test]
    fn a_window_turns_dark_but_its_colours_stay() {
        let grey = |g: u8| [g, g, g, 255];
        let flame = [250, 120, 10, 255];
        let mut rgba = picture(&[
            (grey(0xC6), 200),
            (grey(0x8B), 40),
            (flame, 15),
            ([0, 0, 0, 0], 1),
        ]);
        assert!(dark().apply("gui/container/test", 16, 16, &mut rgba));
        assert!(
            rgba[..200 * 4]
                .chunks_exact(4)
                .all(|p| p[..3].iter().all(|c| *c < 0x60)),
            "the panel is dark"
        );
        assert!(rgba[200 * 4] < rgba[0], "a slot is darker than its panel");
        assert_eq!(rgba[240 * 4..241 * 4], flame);
        assert_eq!(rgba[255 * 4..], [0, 0, 0, 0]);
    }

    #[test]
    fn a_parchment_turns_dark_brown_and_dark_art_is_let_be() {
        let mut parchment = picture(&[([214, 190, 140, 255], 240), ([64, 64, 64, 255], 16)]);
        assert!(dark().apply("lotr:gui/quest", 16, 16, &mut parchment));
        let [r, g, b] = [parchment[0], parchment[1], parchment[2]];
        assert!(r < 0x70 && r > g && g > b, "dark, and brown still: {r} {g} {b}");
        let mut wood = picture(&[([90, 50, 30, 255], 256)]);
        let before = wood.clone();
        assert!(!dark().apply("immersiveengineering:gui/craftingtable", 16, 16, &mut wood));
        assert_eq!(wood, before);
    }

    #[test]
    fn the_hotbars_frame_is_dimmed_and_a_pointed_at_buttons_edge_is_not() {
        let white = picture(&[([255, 255, 255, 255], 16)]);
        let (mut frame, mut button) = (white.clone(), white.clone());
        dark().apply("gui/sprites/hud/hotbar_selection", 4, 4, &mut frame);
        dark().apply("gui/sprites/widget/button_highlighted", 4, 4, &mut button);
        assert!(frame[0] < 0xA0 && frame[0] > 0x60, "darker, and seen");
        assert_eq!(button, white);
    }

    #[test]
    fn dark_labels_turn_light_and_coloured_ones_stay() {
        let label = dark().label(u32::from_le_bytes([64, 64, 64, 255]));
        assert!(label.to_le_bytes()[..3].iter().all(|c| *c > 0xB0));
        let green = u32::from_le_bytes([0x20, 0x90, 0x20, 255]);
        assert_eq!(dark().label(green), green);
        let [r, g, b, _] = dark().label(u32::from_le_bytes([0x50, 0, 0x50, 255])).to_le_bytes();
        assert!(r > 0xB0 && r == b && g < r, "a toast's purple is a light purple");
    }
}
