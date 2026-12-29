//! Block states only their block entity's renderer draws (any `RenderShape` but `MODEL`).
use super::*;

/// The states whose model Java never shows (Create's wheels; its doors while they slide): their
/// variants carried with empty models (the particle kept), or Horizon drew them still under the
/// moving ones. The blockstate `v` of `ns:b` as it is carried then (its empty models written);
/// `None` when every model shows, the file kept as it is. A multipart file is emptied only when
/// no state of the block shows it.
pub(super) fn blockstate(
    facts: Option<&Facts>,
    ns: &str,
    b: &str,
    v: &Value,
    inside: &Path,
) -> Result<Option<Vec<u8>>, String> {
    let Some(block) = facts.and_then(|f| f.blocks.get(&format!("{ns}:{b}"))) else {
        return Ok(None);
    };
    if !block.states.values().any(|s| s.invisible) {
        return Ok(None);
    }
    let mut hidden = v.clone();
    let mut made = BTreeMap::new();
    if block.states.values().all(|s| s.invisible) {
        empty_models(&mut hidden, ns, &mut made);
    } else if let Some(variants) = hidden.get_mut("variants").and_then(Value::as_object_mut) {
        for (key, models) in variants {
            let mut matching = block
                .states
                .iter()
                .filter(|(state, _)| matches(state, key))
                .map(|(_, s)| s.invisible)
                .peekable();
            if matching.peek().is_some() && matching.all(|invisible| invisible) {
                empty_models(models, ns, &mut made);
            }
        }
    }
    if made.is_empty() {
        return Ok(None);
    }
    for (model, parent) in &made {
        let path = model.split_once(':').map_or(model.as_str(), |(_, p)| p);
        let out = inside.join(format!("assets/{ns}/models/{path}.json"));
        // (`empty`: a model file the parent names itself, an `.obj`, is taken over by its child otherwise.)
        let json = json!({"parent": parent, "loader": "neoforge:empty", "elements": []});
        write(&out, &serde_json::to_vec_pretty(&json).unwrap_or_default())?;
    }
    Ok(serde_json::to_vec_pretty(&hidden).ok())
}

/// Whether the state `a=1,b=2` is one the variant key (`b=2`, or empty for all) stands for.
fn matches(state: &str, key: &str) -> bool {
    key.split(',')
        .filter(|p| !p.is_empty())
        .all(|p| state.split(',').any(|s| s == p))
}

/// A blockstate's models replaced with empty children of them (`<ns>:block/horizon_invisible/...`,
/// recorded in `made` with their parent): the block's model draws nothing.
fn empty_models(v: &mut Value, ns: &str, made: &mut BTreeMap<String, String>) {
    match v {
        Value::Object(o) => {
            if let Some(Value::String(model)) = o.get("model").cloned() {
                let name = format!(
                    "{ns}:block/horizon_invisible/{}",
                    model.replace([':', '/'], "_")
                );
                made.insert(name.clone(), model);
                o.insert("model".into(), Value::String(name));
            }
            for (_, child) in o.iter_mut() {
                empty_models(child, ns, made);
            }
        }
        Value::Array(a) => a.iter_mut().for_each(|c| empty_models(c, ns, made)),
        _ => {}
    }
}
