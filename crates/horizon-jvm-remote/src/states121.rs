//! The block states Horizon has (26.3's, from the prepared `facts.json`) against the ones 1.21.1
//! mods write: a state Horizon lacks becomes its block's own state, and a block it lacks is dropped,
//! so Horizon is never told a state it cannot hold.

use std::collections::{BTreeMap, BTreeSet};
use std::path::Path;

use crate::mirror121::Outcome;

/// 26.3's states: block id -> its states as sorted "k=v,..." keys ("" for none).
#[derive(Debug, Default, Clone)]
pub struct States121 {
    blocks: BTreeMap<String, BTreeSet<String>>,
}

/// A state name ("minecraft:furnace[facing=north,lit=true]") as its block id and sorted key.
fn split(name: &str) -> (&str, String) {
    match name.split_once('[') {
        None => (name, String::new()),
        Some((id, rest)) => {
            let mut parts: Vec<&str> = rest
                .trim_end_matches(']')
                .split(',')
                .filter(|p| !p.is_empty())
                .collect();
            parts.sort_unstable();
            (id, parts.join(","))
        }
    }
}

impl States121 {
    /// From the prepared `facts.json` of a resources folder.
    pub fn from_facts(resources: &Path) -> Result<Self, String> {
        let path = resources.join("facts.json");
        let text =
            std::fs::read_to_string(&path).map_err(|e| format!("{}: {e}", path.display()))?;
        let facts: serde_json::Value =
            serde_json::from_str(&text).map_err(|e| format!("{}: {e}", path.display()))?;
        let mut blocks: BTreeMap<String, BTreeSet<String>> = BTreeMap::new();
        for s in facts["states"].as_array().into_iter().flatten() {
            let Some(id) = s.get(0).and_then(serde_json::Value::as_str) else {
                continue;
            };
            let mut parts: Vec<String> = s
                .get(4)
                .and_then(|x| x.get("properties"))
                .and_then(serde_json::Value::as_object)
                .map(|o| {
                    o.iter()
                        .map(|(k, v)| format!("{k}={}", v.as_str().unwrap_or_default()))
                        .collect()
                })
                .unwrap_or_default();
            parts.sort();
            blocks
                .entry(id.to_owned())
                .or_default()
                .insert(parts.join(","));
        }
        Ok(Self { blocks })
    }

    /// The mods' blocks as the content build's oracle facts (`work/oracle/facts.json`) hold them:
    /// the content mods carried over make these blocks in Horizon too, with the same states.
    /// Vanilla's (`minecraft:`) are left to `from_facts`.
    pub fn add_mods(&mut self, oracle_facts: &Path) -> Result<usize, String> {
        let text = std::fs::read_to_string(oracle_facts)
            .map_err(|e| format!("{}: {e}", oracle_facts.display()))?;
        let facts: serde_json::Value = serde_json::from_str(&text)
            .map_err(|e| format!("{}: {e}", oracle_facts.display()))?;
        let mut added = 0;
        for (id, block) in facts["blocks"].as_object().into_iter().flatten() {
            if id.starts_with("minecraft:") {
                continue;
            }
            let entry = self.blocks.entry(id.clone()).or_default();
            match block.get("states").and_then(serde_json::Value::as_object) {
                Some(states) if !states.is_empty() => {
                    for key in states.keys() {
                        let mut parts: Vec<&str> =
                            key.split(',').filter(|p| !p.is_empty()).collect();
                        parts.sort_unstable();
                        entry.insert(parts.join(","));
                    }
                }
                _ => {
                    entry.insert(String::new());
                }
            }
            added += 1;
        }
        Ok(added)
    }

    #[cfg(test)]
    fn of(list: &[(&str, &[&str])]) -> Self {
        Self {
            blocks: list
                .iter()
                .map(|(id, keys)| {
                    (
                        (*id).to_owned(),
                        keys.iter().map(|k| (*k).to_owned()).collect(),
                    )
                })
                .collect(),
        }
    }

    /// The state Horizon can hold for a name: itself, its block alone when only the state is
    /// unknown, `None` when the block is.
    pub fn convert(&self, name: &str) -> Option<String> {
        let (id, key) = split(name);
        let known = self.blocks.get(id)?;
        Some(if known.contains(&key) {
            name.to_owned()
        } else {
            id.to_owned()
        })
    }

    /// An outcome as Horizon can take it: states converted, a block it lacks dropped (said once
    /// each through `log`).
    pub fn filter(&self, out: &mut Outcome, log: &mut dyn FnMut(String)) {
        let mut said = BTreeSet::new();
        out.set.retain_mut(|s| match self.convert(&s.state) {
            Some(state) => {
                s.state = state;
                true
            }
            None => {
                if said.insert(split(&s.state).0.to_owned()) {
                    log(format!(
                        "1.21.1 mods: Horizon has no block {}",
                        split(&s.state).0
                    ));
                }
                false
            }
        });
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn states_become_the_ones_horizon_has() {
        let s = States121::of(&[
            (
                "minecraft:furnace",
                &["facing=north,lit=false", "facing=north,lit=true"],
            ),
            ("minecraft:stone", &[""]),
        ]);
        assert_eq!(
            s.convert("minecraft:furnace[lit=true,facing=north]")
                .as_deref(),
            Some("minecraft:furnace[lit=true,facing=north]")
        );
        assert_eq!(
            s.convert("minecraft:furnace[burning=1]").as_deref(),
            Some("minecraft:furnace")
        );
        assert_eq!(
            s.convert("minecraft:stone").as_deref(),
            Some("minecraft:stone")
        );
        assert_eq!(s.convert("mod:thing"), None);
    }
}
