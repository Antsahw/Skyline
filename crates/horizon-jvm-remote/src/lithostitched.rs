//! What mods lay out with Lithostitched (Nature's Spirit, Regions Unexplored) as weighted regions of a whole layout each,
//! which is what Horizon's generator has ([`crate::regions`]).
//!
//! Its regions share a biome's land with the others that have that biome (half as much of the jungles as vanilla's is a
//! rainforest), so one region is no layout of its own. Vanilla's layout is taken [`SHARES`] times over instead, each time
//! with every biome's land given to one of the regions it is shared by, as often as its weight says; vanilla's own region
//! is the first of the shares. A region with a whole layout of its own stays one.

use std::collections::BTreeMap;

use serde_json::{Value, json};

/// How many shares a biome's land is given out in, vanilla's own among them.
const SHARES: usize = 8;
/// Vanilla's weight, and each share's.
const WEIGHT: u64 = 10;
/// Lithostitched's weight of vanilla's.
const ITS_VANILLA: u64 = 100;
/// The bounds a condition may be of, in a region's point's order.
const AXES: [&str; 6] = [
    "temperature",
    "humidity",
    "continentalness",
    "erosion",
    "depth",
    "weirdness",
];

struct Region {
    weight: u64,
    biomes: Vec<String>,
}

/// A biome put for others, where the climate is within its bounds.
struct Replacement {
    region: Option<String>,
    targets: Vec<String>,
    biome: String,
    bounds: [Option<(f64, f64)>; 6],
}

/// One or several names.
fn names(json: &Value) -> Vec<String> {
    match json {
        Value::String(one) => vec![one.clone()],
        Value::Array(all) => all
            .iter()
            .filter_map(|n| n.as_str().map(str::to_owned))
            .collect(),
        _ => Vec::new(),
    }
}

/// The dimension a region here is of.
fn dimension(json: &Value) -> Option<&'static str> {
    match json["dimension"].as_str()? {
        "minecraft:overworld" => Some("minecraft:overworld"),
        "minecraft:the_nether" => Some("minecraft:nether"),
        _ => None,
    }
}

/// `None` for one that asks for more than the climate (a density function of the mod's own).
fn bounds(parameters: &Value) -> Option<[Option<(f64, f64)>; 6]> {
    let mut out = [None; 6];
    for (key, value) in parameters.as_object().into_iter().flatten() {
        let axis = AXES.iter().position(|a| a == key)?;
        out[axis] = Some(match value {
            Value::Array(both) => (both.first()?.as_f64()?, both.get(1)?.as_f64()?),
            one => (one.as_f64()?, one.as_f64()?),
        });
    }
    Some(out)
}

/// Which of `options` (weights) has each of the shares after vanilla's, `None` vanilla itself: as near to the weights as
/// they go, and none left out while there is room.
fn given_out(vanilla: u64, options: &[u64]) -> Vec<Option<usize>> {
    let total = vanilla + options.iter().sum::<u64>();
    let mut out = Vec::with_capacity(SHARES - 1);
    let mut had = vec![0usize; options.len()];
    // Vanilla's region has one already.
    let mut had_vanilla = 1usize;
    for _ in 1..SHARES {
        // Whoever has the least of what it should.
        let lack =
            |weight: u64, had: usize| weight as f64 * SHARES as f64 / total as f64 - had as f64;
        let most = (0..options.len()).max_by(|&a, &b| {
            lack(options[a], had[a])
                .total_cmp(&lack(options[b], had[b]))
                .then(b.cmp(&a))
        });
        match most {
            Some(i) if lack(options[i], had[i]) > lack(vanilla, had_vanilla) => {
                had[i] += 1;
                out.push(Some(i));
            }
            _ => {
                had_vanilla += 1;
                out.push(None);
            }
        }
    }
    out
}

/// `point` with `replacement` put where its bounds hold; what is left of the point goes to `rest`.
fn replace(point: &Value, replacement: &Replacement, rest: &mut Vec<Value>) -> Option<Value> {
    let mut inside = point.as_array()?.clone();
    for (axis, bound) in replacement.bounds.iter().enumerate() {
        let Some((low, high)) = *bound else { continue };
        let (at, to) = (1 + axis * 2, 2 + axis * 2);
        let (from, until) = (inside[at].as_f64()?, inside[to].as_f64()?);
        if until < low || from > high {
            rest.push(Value::Array(inside));
            return None;
        }
        // (A single value, or a border alone, is no land to cut off.)
        if from < low {
            let mut below = inside.clone();
            below[to] = low.into();
            rest.push(Value::Array(below));
            inside[at] = low.into();
        }
        if until > high {
            let mut above = inside.clone();
            above[at] = high.into();
            rest.push(Value::Array(above));
            inside[to] = high.into();
        }
    }
    inside[0] = replacement.biome.clone().into();
    Some(Value::Array(inside))
}

/// `points` with every replacement of `region`, and those of no region, in their order.
fn laid_out(
    points: &[Value],
    replacements: &[Replacement],
    region: &dyn Fn(&str) -> Option<String>,
) -> Vec<Value> {
    let mut out = Vec::new();
    for point in points {
        let Some(biome) = point[0].as_str().map(str::to_owned) else {
            continue;
        };
        let its = region(&biome);
        let mut left = vec![point.clone()];
        for one in replacements
            .iter()
            .filter(|r| r.targets.contains(&biome) && (r.region.is_none() || r.region == its))
        {
            let mut rest = Vec::new();
            for point in left {
                out.extend(replace(&point, one, &mut rest));
            }
            left = rest;
        }
        out.extend(left);
    }
    out
}

/// Turns `all["lithostitched"]` into regions and rules beside the others in `all`; `vanilla` is a dimension's own layout.
pub(crate) fn merge(all: &mut Value, vanilla: &dyn Fn(&str) -> Vec<Value>) {
    let Some(its) = all.as_object_mut().and_then(|o| o.remove("lithostitched")) else {
        return;
    };
    let mut made = Vec::new();
    for of in ["minecraft:overworld", "minecraft:nether"] {
        let there = |json: &Value| dimension(json) == Some(of);
        // The whole layouts, by their regions; the rest in the order they are applied in.
        let (mut whole, mut replacements, mut added) = (BTreeMap::new(), Vec::new(), Vec::new());
        let mut injectors: Vec<(&String, &Value)> = its["injectors"]
            .as_object()
            .into_iter()
            .flatten()
            .filter(|(_, i)| there(i))
            .collect();
        injectors.sort_by_key(|(_, i)| i["priority"].as_i64().unwrap_or(1000));
        for (_, injector) in injectors {
            let points = || {
                injector["points"]
                    .as_array()
                    .into_iter()
                    .flatten()
                    .filter_map(crate::regions::point)
            };
            let region = injector["region"].as_str().map(str::to_owned);
            let kind = injector["type"]
                .as_str()
                .unwrap_or_default()
                .trim_start_matches("lithostitched:");
            match (kind, region, bounds(&injector["parameters"])) {
                ("dispatch_alternate_layout", Some(region), Some(b))
                    if b.iter().all(Option::is_none) =>
                {
                    whole.insert(region, points().collect::<Vec<_>>());
                }
                ("add_points", _, _) => added.extend(points()),
                ("replace_partially" | "replace_fully", region, Some(bounds)) => {
                    if let Some(biome) = injector["replacement"].as_str() {
                        let targets = names(&injector["targets"]);
                        replacements.push(Replacement {
                            region,
                            targets,
                            biome: biome.to_owned(),
                            bounds,
                        });
                    }
                }
                _ => {}
            }
        }
        if whole.is_empty() && replacements.is_empty() && added.is_empty() {
            continue;
        }
        let regions: BTreeMap<&String, Region> = its["regions"]
            .as_object()
            .into_iter()
            .flatten()
            .filter(|(id, r)| there(r) && !id.starts_with("lithostitched:"))
            .map(|(id, r)| {
                (
                    id,
                    Region {
                        weight: r["weight"].as_u64().unwrap_or(0),
                        biomes: names(&r["biomes"]),
                    },
                )
            })
            .collect();
        let points = vanilla(of);
        // What each biome's land is given to, share by share.
        let mut shares: BTreeMap<&str, Vec<Option<String>>> = BTreeMap::new();
        for point in &points {
            let Some(biome) = point[0].as_str() else {
                continue;
            };
            shares.entry(biome).or_insert_with(|| {
                let (ids, weights): (Vec<&String>, Vec<u64>) = regions
                    .iter()
                    .filter(|(id, r)| {
                        !whole.contains_key(**id) && r.biomes.iter().any(|b| b == biome)
                    })
                    .map(|(id, r)| (*id, r.weight))
                    .unzip();
                given_out(ITS_VANILLA, &weights)
                    .into_iter()
                    .map(|g| g.map(|i| ids[i].clone()))
                    .collect()
            });
        }
        let owner = regions
            .keys()
            .map(|id| id.split(':').next().unwrap_or_default())
            .next()
            .unwrap_or("lithostitched")
            .to_owned();
        for share in 0..SHARES - 1 {
            let mut points = laid_out(&points, &replacements, &|biome| {
                shares.get(biome).and_then(|s| s[share].clone())
            });
            points.extend(added.iter().cloned());
            made.push(json!({"dimension": of, "id": format!("{owner}:lithostitched_{share}"), "weight": WEIGHT, "points": points}));
        }
        // The others' weights were beside one vanilla.
        for region in all["regions"]
            .as_array_mut()
            .into_iter()
            .flatten()
            .filter(|r| r["dimension"] == of)
        {
            let weight = region["weight"].as_u64().unwrap_or(1) * SHARES as u64;
            region["weight"] = weight.min(1000).into();
        }
        for (id, mut points) in whole {
            points.extend(added.iter().cloned());
            let weight = regions
                .get(&id)
                .map_or(0, |r| r.weight * WEIGHT * SHARES as u64 / ITS_VANILLA);
            if weight > 0 {
                made.push(json!({"dimension": of, "id": id, "weight": weight.min(1000), "points": points}));
            }
        }
    }
    if let Some(regions) = all["regions"].as_array_mut() {
        regions.extend(made);
    }
    surfaces(all, &its);
}

/// The rules the mods put before vanilla's, those named elsewhere in place of their names.
fn surfaces(all: &mut Value, its: &Value) {
    fn whole(rule: &Value, named: &Value, depth: u8) -> Value {
        if rule["type"] == "lithostitched:reference" && depth < 8 {
            let rules: Vec<Value> = names(&rule["rules"])
                .iter()
                .map(|n| whole(&named[n], named, depth + 1))
                .collect();
            return json!({"type": "minecraft:sequence", "sequence": rules});
        }
        match rule {
            Value::Object(o) => Value::Object(
                o.iter()
                    .map(|(k, v)| (k.clone(), whole(v, named, depth)))
                    .collect(),
            ),
            Value::Array(a) => Value::Array(a.iter().map(|v| whole(v, named, depth)).collect()),
            other => other.clone(),
        }
    }
    for (_, modifier) in its["modifiers"].as_object().into_iter().flatten() {
        if modifier["type"] != "lithostitched:add_surface_rule"
            || modifier["injection_type"] == "append"
        {
            continue;
        }
        let rule = whole(&modifier["surface_rule"], &its["surfaces"], 0);
        for level in names(&modifier["levels"]) {
            let Some(of) = dimension(&json!({"dimension": level})) else {
                continue;
            };
            if let Some(rules) = all["rules"].as_object_mut() {
                let rules = rules.entry(of).or_insert_with(|| json!([]));
                if let Some(rules) = rules.as_array_mut() {
                    rules.push(json!({"rule": rule}));
                }
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn land_is_given_out_by_weight() {
        // Half of vanilla's weight: a third of the land, of eight shares three (vanilla has five with its own region).
        let given = given_out(100, &[50]);
        assert_eq!(given.iter().filter(|g| g.is_some()).count(), 3);
        // Two as heavy as vanilla: a third each, of eight shares three, two and vanilla's three.
        let given = given_out(100, &[100, 100]);
        assert_eq!(
            [0, 1].map(|i| given.iter().filter(|g| **g == Some(i)).count()),
            [3, 2]
        );
        assert!(given_out(100, &[]).iter().all(Option::is_none));
    }

    #[test]
    fn replaced_land_keeps_what_the_climate_leaves_out() {
        let point = |biome: &str, temperature: [f64; 2]| {
            crate::regions::point(&json!({"biome": biome, "parameters": {"temperature": temperature, "humidity": 0.0,
                "continentalness": [-1.0, 1.0], "erosion": 0.0, "depth": 0.0, "weirdness": 0.0, "offset": 0.0}}))
            .unwrap()
        };
        let mut all = json!({
            "regions": [{"dimension": "minecraft:overworld", "id": "bop:main", "weight": 9, "points": []}],
            "rules": {},
            "lithostitched": {
                "regions": {
                    "ru:rivers": {"dimension": "minecraft:overworld", "weight": 300, "biomes": ["minecraft:river"]},
                    "ns:terra": {"dimension": "minecraft:overworld", "weight": 35, "biomes": ["minecraft:river", "minecraft:plains"]},
                    "lithostitched:overworld": {"dimension": "minecraft:overworld", "weight": 100, "biomes": ["minecraft:river"]},
                },
                "injectors": {
                    "ru:cold": {"type": "lithostitched:replace_partially", "dimension": "minecraft:overworld", "region": "ru:rivers",
                        "targets": "minecraft:river", "replacement": "ru:cold_river", "parameters": {"temperature": [-1e308, -0.1]}},
                    "ns:terra": {"type": "lithostitched:dispatch_alternate_layout", "dimension": "minecraft:overworld", "region": "ns:terra",
                        "parameters": {}, "points": [{"biome": "ns:sugi", "parameters": {"temperature": 0.0, "humidity": 0.0,
                            "continentalness": 0.0, "erosion": 0.0, "depth": 0.0, "weirdness": 0.0, "offset": 0.0}}]},
                },
                "modifiers": {"ru:s": {"type": "lithostitched:add_surface_rule", "injection_type": "prepend",
                    "levels": ["minecraft:overworld"], "surface_rule": {"type": "lithostitched:reference", "rules": "ru:o"}}},
                "surfaces": {"ru:o": {"type": "minecraft:bandlands"}},
            },
        });
        merge(&mut all, &|of| {
            if of == "minecraft:overworld" {
                vec![
                    point("minecraft:river", [-1.0, 1.0]),
                    point("minecraft:plains", [-1.0, 1.0]),
                ]
            } else {
                Vec::new()
            }
        });
        let regions = all["regions"].as_array().unwrap();
        let of = |id: &str| regions.iter().find(|r| r["id"] == id).unwrap();
        assert_eq!(
            (
                of("bop:main")["weight"].as_u64(),
                of("ns:terra")["weight"].as_u64()
            ),
            (Some(72), Some(28))
        );
        let shares: Vec<&Value> = regions
            .iter()
            .filter(|r| r["id"].as_str().unwrap().contains("lithostitched_"))
            .collect();
        assert_eq!(shares.len(), 7);
        // Three quarters of the rivers are the region's, of which the cold ones change.
        let changed: Vec<&&Value> = shares
            .iter()
            .filter(|r| {
                r["points"]
                    .as_array()
                    .unwrap()
                    .iter()
                    .any(|p| p[0] == "ru:cold_river")
            })
            .collect();
        assert_eq!(changed.len(), 6);
        let land = |biome: &str| {
            changed[0]["points"]
                .as_array()
                .unwrap()
                .iter()
                .find(|p| p[0] == biome)
                .map(|p| [p[1].as_f64().unwrap(), p[2].as_f64().unwrap()])
        };
        assert_eq!(land("ru:cold_river"), Some([-1.0, -0.1]));
        assert_eq!(land("minecraft:river"), Some([-0.1, 1.0]));
        assert_eq!(land("minecraft:plains"), Some([-1.0, 1.0]));
        assert_eq!(
            all["rules"]["minecraft:overworld"][0]["rule"],
            json!({"type": "minecraft:sequence", "sequence": [{"type": "minecraft:bandlands"}]})
        );
    }
}
