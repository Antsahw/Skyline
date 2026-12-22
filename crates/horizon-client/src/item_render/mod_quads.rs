//! Mods' items drawn with the quads their Java models make (the Java bridge).
use super::*;

impl ItemRenderer {
    /// Forgets the GUI items already drawn (their models changed: [`set_java_item_models`]).
    pub fn forget_drawn(&self) {
        if let Ok(mut drawn) = self.gui_drawn.lock() {
            drawn.clear();
        }
    }

    /// `layers` of `item`, or, for an item Horizon's definition draws nothing for, its
    /// Java model's.
    pub(super) fn java_layers(
        &self,
        item: &str,
        display: DisplayContext,
        mut layers: Vec<LayerRender>,
    ) -> Vec<LayerRender> {
        // An item Horizon's definition draws nothing for (a mod's own model type, a model
        // whose quads all failed) whose Java model made quads: those (`set_java_item_models`).
        let java = java_item_model(item).filter(|_| {
            layers.iter().all(|l| match &l.geometry {
                LayerGeometry::Quads(baked) => {
                    baked.quads.is_empty() || Arc::ptr_eq(baked, &self.bake(MISSING_MODEL))
                }
                LayerGeometry::Special { .. } => false,
            })
        });
        if let Some(baked) = java {
            layers.clear();
            layers.push(LayerRender {
                geometry: LayerGeometry::Quads(baked.clone()),
                tints: Vec::new(),
                foil: FoilType::None,
                matrix: glam_matrix(
                    &baked.layer_matrix(display, &horizon_assets::math::Mat4::IDENTITY),
                ),
                uses_block_light: baked.uses_block_light,
                particle: sprite_name(&baked.particle.sprite).to_owned(),
                extents: Arc::new(corners(&baked)),
                nested: false,
            });
        }
        layers
    }
}

/// Mods' items whose definitions Horizon can't read (their mods' own item model types),
/// drawn with the quads their Java models make (the Java bridge, once its models load).
static JAVA_ITEM_MODELS: std::sync::RwLock<Option<HashMap<String, Arc<BakedItemModel>>>> =
    std::sync::RwLock::new(None);

/// Replaces the Java-made item models ([`java_item_models_from_json`]).
pub fn set_java_item_models(models: HashMap<String, BakedItemModel>) {
    if let Ok(mut slot) = JAVA_ITEM_MODELS.write() {
        *slot = Some(models.into_iter().map(|(k, v)| (k, Arc::new(v))).collect());
    }
}

fn java_item_model(item: &str) -> Option<Arc<BakedItemModel>> {
    let made = JAVA_ITEM_MODELS
        .read()
        .ok()
        .and_then(|models| models.as_ref()?.get(item).cloned());
    made.or_else(|| drawn_item_model(item))
}

/// The items a 1.7.10 mod's own code draws ([`add_drawn_item_models`]): each one's polygons as
/// they were written, and its model once it was shown.
#[derive(Default)]
struct DrawnItems {
    /// The sprite of a sheet, up to its number.
    sprite: String,
    written: HashMap<String, String>,
    baked: HashMap<String, Arc<BakedItemModel>>,
}

static DRAWN_ITEMS: std::sync::LazyLock<std::sync::Mutex<DrawnItems>> =
    std::sync::LazyLock::new(Default::default);

/// Items drawn with polygons read from the 1.7.10 mods' own drawing: `text` is the namespace of
/// their sheets' textures on its first line, then a line an item: its id, a tab, and its polygons
/// `sheet,facing,x,y,z ×4,u,v ×4;...` (a block is 0..1; the facing by [`Direction`]'s order). `sheet`
/// is the sheets' texture up to its number. How many there are; each is made when first shown.
pub fn add_drawn_item_models(text: &str, sheet: &str) -> usize {
    let mut lines = text.lines();
    let Some(namespace) = lines.next() else {
        return 0;
    };
    let written: HashMap<String, String> = lines
        .filter_map(|line| line.split_once('\t'))
        .map(|(item, polygons)| (item.to_owned(), polygons.to_owned()))
        .collect();
    let count = written.len();
    if let Ok(mut drawn) = DRAWN_ITEMS.lock() {
        *drawn = DrawnItems {
            sprite: format!("{namespace}:{sheet}"),
            written,
            baked: HashMap::new(),
        };
    }
    count
}

fn drawn_item_model(item: &str) -> Option<Arc<BakedItemModel>> {
    let mut drawn = DRAWN_ITEMS.lock().ok()?;
    if let Some(baked) = drawn.baked.get(item) {
        return Some(baked.clone());
    }
    let baked = Arc::new(drawn_model(drawn.written.get(item)?, &drawn.sprite)?);
    drawn.baked.insert(item.to_owned(), baked.clone());
    Some(baked)
}

/// One item's polygons as a model standing in the hand and the slot as a block's item does
/// (`block/block`'s transforms). None when there is no whole polygon.
fn drawn_model(polygons: &str, sprite: &str) -> Option<BakedItemModel> {
    use horizon_assets::{
        bake::ModelQuad,
        model::{DISPLAY_CONTEXTS, ItemTransform, Material},
    };
    const FACINGS: [&str; 6] = ["down", "up", "north", "south", "west", "east"];
    let quads: Vec<ModelQuad> = polygons
        .split(';')
        .filter_map(|polygon| {
            let n: Vec<f32> = polygon.split(',').filter_map(|n| n.parse().ok()).collect();
            if n.len() != 22 {
                return None;
            }
            Some(ModelQuad {
                positions: std::array::from_fn(|i| [n[2 + i * 3], n[3 + i * 3], n[4 + i * 3]]),
                uv: std::array::from_fn(|i| [n[14 + i * 2], n[15 + i * 2]]),
                facing: Direction::by_name(FACINGS.get(n[1] as usize)?)?,
                cull: None,
                material: Material {
                    sprite: format!("{sprite}{}", n[0] as u32),
                    force_translucent: false,
                },
                tint_index: -1,
                shade_direction_override: None,
                light_emission: 0,
                light: [0, 0],
                color: None,
                ambient_occlusion: None,
                render_type: None,
                shade: true,
            })
        })
        .collect();
    let particle = quads.first()?.material.clone();
    let transform = |context: &str| -> Option<ItemTransform> {
        let (rotation, translation, scale) = match context {
            "gui" => ([30.0, 225.0, 0.0], [0.0; 3], 0.625),
            "ground" => ([0.0; 3], [0.0, 0.1875, 0.0], 0.25),
            "fixed" => ([0.0; 3], [0.0; 3], 0.5),
            "thirdperson_righthand" | "thirdperson_lefthand" => {
                ([75.0, 45.0, 0.0], [0.0, 0.15625, 0.0], 0.375)
            }
            "firstperson_righthand" => ([0.0, 45.0, 0.0], [0.0; 3], 0.4),
            "firstperson_lefthand" => ([0.0, 225.0, 0.0], [0.0; 3], 0.4),
            _ => return None,
        };
        Some(ItemTransform {
            rotation,
            translation,
            scale: [scale; 3],
        })
    };
    Some(BakedItemModel {
        quads,
        uses_block_light: true,
        particle,
        transforms: DISPLAY_CONTEXTS.map(transform),
    })
}

/// The Java bridge's item models: `{"<item>": {"quads": [{"p": [x,y,z ×4], "uv": [u,v ×4]
/// (the sprite's own, 0..1), "s": sprite, "d": direction, "c": argb, "t": translucent, "e":
/// emission, "sd": shade direction}], "block_light": bool, "particle": sprite, "display":
/// {"<context>": [rotation ×3, translation ×3 (blocks), scale ×3]}}}`.
pub fn java_item_models_from_json(json: &str) -> HashMap<String, BakedItemModel> {
    use horizon_assets::{
        bake::ModelQuad,
        model::{DISPLAY_CONTEXTS, ItemTransform, Material},
    };
    let Ok(Value::Object(items)) = serde_json::from_str::<Value>(json) else {
        return HashMap::new();
    };
    let floats = |v: Option<&Value>| -> Vec<f32> {
        v.and_then(Value::as_array)
            .map(|a| {
                a.iter()
                    .filter_map(Value::as_f64)
                    .map(|f| f as f32)
                    .collect()
            })
            .unwrap_or_default()
    };
    let mut out = HashMap::new();
    for (item, o) in items {
        let mut quads = Vec::new();
        for q in o
            .get("quads")
            .and_then(Value::as_array)
            .into_iter()
            .flatten()
        {
            let (p, uv) = (floats(q.get("p")), floats(q.get("uv")));
            let Some(sprite) = q.get("s").and_then(Value::as_str) else {
                continue;
            };
            if p.len() != 12 || uv.len() != 8 {
                continue;
            }
            let dir = |k: &str| {
                q.get(k)
                    .and_then(Value::as_str)
                    .and_then(Direction::by_name)
            };
            let emission = q.get("e").and_then(Value::as_u64).unwrap_or(0).min(15) as u8;
            quads.push(ModelQuad {
                positions: std::array::from_fn(|i| [p[i * 3], p[i * 3 + 1], p[i * 3 + 2]]),
                uv: std::array::from_fn(|i| [uv[i * 2], uv[i * 2 + 1]]),
                facing: dir("d").unwrap_or(Direction::Up),
                cull: None,
                material: Material {
                    sprite: sprite.to_owned(),
                    force_translucent: q.get("t").and_then(Value::as_bool).unwrap_or(false),
                },
                tint_index: -1,
                shade_direction_override: dir("sd"),
                light_emission: emission,
                light: [emission, 0],
                color: q.get("c").and_then(Value::as_i64).map(|c| c as i32),
                ambient_occlusion: None,
                render_type: None,
                shade: true,
            });
        }
        if quads.is_empty() {
            continue;
        }
        let mut transforms: [Option<ItemTransform>; 9] = Default::default();
        if let Some(display) = o.get("display").and_then(Value::as_object) {
            for (i, name) in DISPLAY_CONTEXTS.iter().enumerate() {
                let t = floats(display.get(*name));
                if t.len() == 9 {
                    transforms[i] = Some(ItemTransform {
                        rotation: [t[0], t[1], t[2]],
                        translation: [t[3], t[4], t[5]],
                        scale: [t[6], t[7], t[8]],
                    });
                }
            }
        }
        let particle = o
            .get("particle")
            .and_then(Value::as_str)
            .map_or_else(|| quads[0].material.sprite.clone(), str::to_owned);
        out.insert(
            item,
            BakedItemModel {
                quads,
                uses_block_light: o
                    .get("block_light")
                    .and_then(Value::as_bool)
                    .unwrap_or(false),
                particle: Material {
                    sprite: particle,
                    force_translucent: false,
                },
                transforms,
            },
        );
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    /// An item of a 1.7.10 mod's own drawing: its polygon's corners, texture and sheet as written;
    /// a polygon cut short is left out, an item with none has no model.
    #[test]
    fn drawn_items_are_read_as_written() {
        let polygon = "3,1,0,1,0,0,1,1,1,1,1,1,1,0,0.5,0,0.5,1,1,1,1,0";
        let model = drawn_model(&format!("{polygon};3,1,0;"), "lotr:item/sheet_").unwrap();
        assert_eq!(model.quads.len(), 1);
        assert_eq!(model.quads[0].material.sprite, "lotr:item/sheet_3");
        assert_eq!(model.quads[0].positions[2], [1.0, 1.0, 1.0]);
        assert_eq!(model.quads[0].uv[1], [0.5, 1.0]);
        assert_eq!(model.quads[0].facing, Direction::Up);
        assert!(drawn_model("3,1,0;", "x").is_none());
    }

    /// The bridge's item models: a quad's corners, its sprite's own UVs, colour, translucency
    /// and emission as Java sent them; each context's display transform by its name; a quad
    /// that isn't four corners is left out, an item with none is left out.
    #[test]
    fn java_item_models_keep_their_quads_and_transforms() {
        let json = r#"{"mod:tool": {"block_light": true, "particle": "mod:item/tool",
            "quads": [
              {"p": [0,0,0, 1,0,0, 1,1,0, 0,1,0], "uv": [0,1, 1,1, 1,0, 0,0], "s": "mod:item/tool",
               "d": "north", "c": -16711936, "t": true, "e": 7},
              {"p": [0,0,0], "uv": [0,0], "s": "mod:item/tool", "d": "up"}],
            "display": {"gui": [30,225,0, 0,0.0625,0, 0.625,0.625,0.625]}},
            "mod:empty": {"quads": []}}"#;
        let models = java_item_models_from_json(json);
        assert_eq!(models.len(), 1);
        let tool = &models["mod:tool"];
        assert_eq!(tool.quads.len(), 1);
        let q = &tool.quads[0];
        assert_eq!(q.positions[2], [1.0, 1.0, 0.0]);
        assert_eq!(q.uv[3], [0.0, 0.0]);
        assert_eq!(q.facing, Direction::North);
        assert_eq!(q.material.sprite, "mod:item/tool");
        assert!(q.material.force_translucent);
        assert_eq!(
            (q.color, q.tint_index, q.light_emission),
            (Some(-16711936), -1, 7)
        );
        assert!(tool.uses_block_light);
        let gui = tool
            .transform(DisplayContext::Gui)
            .expect("its GUI transform");
        assert_eq!(
            (gui.rotation, gui.translation[1], gui.scale[0]),
            ([30.0, 225.0, 0.0], 0.0625, 0.625)
        );
        assert!(tool.transform(DisplayContext::Ground).is_none());
    }
}
