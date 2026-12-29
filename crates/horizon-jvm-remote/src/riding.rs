//! Players on the mods' entities, and what of those they bump into: as the 1.20.1 and 1.21.1
//! runtimes both tell it after their entities' tick.

/// A box of an entity: the entity's id and which of its boxes, and the box now.
pub type Solid = ([i32; 2], [f64; 6]);

/// `Solids121.near`'s numbers, eight a box.
pub(crate) fn solids(boxes: &[f64]) -> Vec<Solid> {
    boxes
        .as_chunks::<8>()
        .0
        .iter()
        .map(|b| {
            (
                [b[0] as i32, b[1] as i32],
                [b[2], b[3], b[4], b[5], b[6], b[7]],
            )
        })
        .collect()
}

/// A player on one of the mods' entities (`Riders121`, `Riders120`), or just off it.
#[derive(Clone, Debug, PartialEq)]
pub enum Riding {
    On {
        id: i32,
        /// The seat.
        p: [f64; 3],
        /// It jumps as a horse does.
        jump: bool,
        /// Its health and most, for one that lives.
        hp: Option<[f32; 2]>,
    },
    /// Where they stand now.
    Off { off: [f64; 3] },
}

/// `Riders121.tick`'s JSON.
pub(crate) fn riding(json: &str) -> Result<Vec<(String, Riding)>, String> {
    let all: serde_json::Map<String, serde_json::Value> =
        serde_json::from_str(json).map_err(|e| format!("who rides what doesn't read: {e}"))?;
    let place = |v: &serde_json::Value| -> Option<[f64; 3]> {
        Some([
            v.get(0)?.as_f64()?,
            v.get(1)?.as_f64()?,
            v.get(2)?.as_f64()?,
        ])
    };
    all.into_iter()
        .map(|(player, r)| {
            let read = match r.get("off") {
                Some(off) => place(off).map(|off| Riding::Off { off }),
                None => r["id"]
                    .as_i64()
                    .zip(place(&r["p"]))
                    .map(|(id, p)| Riding::On {
                        id: id as i32,
                        p,
                        jump: r["jump"].as_bool().unwrap_or(false),
                        hp: r["hp"][0]
                            .as_f64()
                            .zip(r["hp"][1].as_f64())
                            .map(|(now, most)| [now as f32, most as f32]),
                    }),
            };
            read.map(|read| (player, read))
                .ok_or_else(|| format!("who rides what doesn't read: {r}"))
        })
        .collect()
}
