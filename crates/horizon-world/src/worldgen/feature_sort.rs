//! Deterministic feature ordering across biome generation steps.
use std::collections::{BTreeMap, BTreeSet};

/// A placed-feature object identity, assigned by the owning registry snapshot.
/// Structurally equal but separately allocated features need distinct IDs.
#[derive(Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord, Hash)]
pub struct FeatureIdentity(pub u32);

#[derive(Clone, Debug)]
pub struct StepFeatureData {
    features: Vec<FeatureIdentity>,
    indices: BTreeMap<FeatureIdentity, usize>,
}
impl StepFeatureData {
    pub fn features(&self) -> &[FeatureIdentity] {
        &self.features
    }
    pub fn index(&self, feature: FeatureIdentity) -> Option<usize> {
        self.indices.get(&feature).copied()
    }
}
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum FeatureSortError {
    Cycle,
    WorkLimit,
    DuplicateBiome,
}
impl std::fmt::Display for FeatureSortError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str(match self {
            Self::Cycle => "feature order cycle found",
            Self::WorkLimit => "feature ordering input limit exceeded",
            Self::DuplicateBiome => "duplicate biome identity in decoration plan",
        })
    }
}
impl std::error::Error for FeatureSortError {}

/// How many steps and features, summed over every biome, one ordering takes. `FeatureSorter` has no
/// limit: this one only keeps a broken pack from sorting for minutes. A world pack with some 900
/// biomes has over 80 000, past the 65 536 this was before.
const WORK_LIMIT: usize = 1 << 20;

static CYCLES_BROKEN: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);

/// Whether an order that contradicts itself (one biome has two features the other way round than another) is broken where it
/// does, instead of [`FeatureSortError::Cycle`], which vanilla stops at. For Java mods made for another version beside
/// each other: their biomes keep the order that version's vanilla had, and no world would open.
pub fn break_cycles(on: bool) {
    CYCLES_BROKEN.store(on, std::sync::atomic::Ordering::Relaxed);
}

/// Inputs preserve biome order, step order and each holder set's encounter order.
pub fn build_features_per_step(
    biomes: &[Vec<Vec<FeatureIdentity>>],
) -> Result<Vec<StepFeatureData>, FeatureSortError> {
    features_per_step(
        biomes,
        CYCLES_BROKEN.load(std::sync::atomic::Ordering::Relaxed),
    )
}

fn features_per_step(
    biomes: &[Vec<Vec<FeatureIdentity>>],
    broken: bool,
) -> Result<Vec<StepFeatureData>, FeatureSortError> {
    if biomes.len() > 8192 {
        return Err(FeatureSortError::WorkLimit);
    }
    type Node = (usize, usize); // Native comparator: step, then first identity index.
    let mut identities = BTreeMap::new();
    let mut encountered = Vec::new();
    let mut graph = BTreeMap::<Node, BTreeSet<Node>>::new();
    let mut steps = 0;
    let mut remaining = WORK_LIMIT;
    for biome in biomes {
        if biome.len() > 8192 {
            return Err(FeatureSortError::WorkLimit);
        }
        steps = steps.max(biome.len());
        let mut previous = None;
        for (step, features) in biome.iter().enumerate() {
            remaining = remaining
                .checked_sub(1)
                .ok_or(FeatureSortError::WorkLimit)?;
            for feature in features {
                remaining = remaining
                    .checked_sub(1)
                    .ok_or(FeatureSortError::WorkLimit)?;
                let index = *identities.entry(*feature).or_insert_with(|| {
                    encountered.push(*feature);
                    encountered.len() - 1
                });
                let node = (step, index);
                graph.entry(node).or_default();
                if let Some(previous) = previous {
                    graph.entry(previous).or_default().insert(node);
                }
                previous = Some(node);
            }
        }
    }
    let mut colors = BTreeMap::<Node, u8>::new();
    let mut ordered = Vec::with_capacity(graph.len());
    let mut stack = Vec::new();
    for &root in graph.keys() {
        if colors.get(&root) == Some(&2) {
            continue;
        }
        stack.push((root, false));
        while let Some((node, finish)) = stack.pop() {
            if finish {
                colors.insert(node, 2);
                ordered.push(node);
                continue;
            }
            match colors.get(&node) {
                Some(2) => continue,
                // The step back to what it came from is left out: the rest keeps its order.
                Some(1) if broken => continue,
                Some(1) => return Err(FeatureSortError::Cycle),
                _ => {}
            }
            colors.insert(node, 1);
            stack.push((node, true));
            stack.extend(graph[&node].iter().rev().map(|&next| (next, false)));
        }
    }
    let mut result = (0..steps)
        .map(|_| StepFeatureData {
            features: Vec::new(),
            indices: BTreeMap::new(),
        })
        .collect::<Vec<_>>();
    for (step, index) in ordered.into_iter().rev() {
        let feature = encountered[index];
        let data = &mut result[step];
        data.indices.insert(feature, data.features.len());
        data.features.push(feature);
    }
    Ok(result)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_contradicting_order_is_broken_only_where_it_does() {
        let f = FeatureIdentity;
        let biomes = [
            vec![vec![f(1), f(2), f(3)]],
            vec![vec![f(3), f(2)], vec![f(4)]],
        ];
        assert_eq!(
            features_per_step(&biomes, false).unwrap_err(),
            FeatureSortError::Cycle
        );
        let order = features_per_step(&biomes, true).unwrap();
        // Every feature once, in its step; the first biome's order stands.
        assert_eq!(order[0].features(), [f(1), f(2), f(3)]);
        assert_eq!(order[1].features(), [f(4)]);
    }
}
