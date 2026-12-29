//! Admit a complete candidate before changing the live functions, tables or pack selection.
use super::{registry_graph, DataStore, Game, PackStack};
use horizon_client::crafting::{mod_kinds, Ingredient};
use horizon_world::{conditions::LoadConditions, loot::PackOverlay};
use mod_api::__private::reload::ReloadStageError;

/// The lines vanilla logs for a refused registry: an error when a reference does not bind, a
/// warning for the validation problems after it.
fn report_failure(error: &registry_graph::Error) {
    for line in &error.lines {
        if error.binding {
            log::error!("{line}");
        } else {
            log::warn!("{line}");
        }
    }
}

impl PackStack {
    /// `ReloadableServerRegistries.reload`: bind the selected resources before
    /// publishing the library or running any listener's apply step.
    pub(in crate::game) fn validate(
        &self,
        game: &Game<'_>,
        store: &DataStore,
        conditions: &LoadConditions,
        root: &std::path::Path,
    ) -> Result<(), ReloadStageError> {
        let packs = self.selected_packs();
        let (registries, mut errors) = game.check_slot_sources(store);
        match registry_graph::check(&packs, registries, conditions) {
            Ok(tags) => {
                self.tags.get_or_init(|| tags);
            }
            Err(error) => {
                report_failure(&error);
                errors.extend(error.lines);
            }
        }

        // Validate selected recipe files alongside registry binding, without
        // firing mod recipe hooks, so a recipe-only failure is refused before
        // native server-reload listener apply callbacks run on the candidate.
        let files = super::content_overlay(self);
        let overlay = PackOverlay {
            files: &files,
            hidden: &store.filters,
            conditions,
        };
        let mut unread = Vec::new();
        match horizon_items::recipe_sources::collect_sources(root, &overlay, &mut unread) {
            Ok(files) => {
                for (name, value) in files {
                    let Some(kind) = value["type"].as_str() else {
                        unread.push(format!(
                            "recipe {}: missing serializer type",
                            horizon_items::recipe_sources::source_path(&name)
                        ));
                        continue;
                    };
                    match mod_kinds::recipe_type(&name, kind) {
                        Err(error) => unread.push(error),
                        Ok(_) if kind.starts_with("minecraft:") => {
                            if let Err(error) =
                                Ingredient::validate_recipe(&value, game.res.items(), &name)
                            {
                                unread.push(error);
                            }
                        }
                        _ => {}
                    }
                }
            }
            Err(error) => errors.push(error.to_string()),
        }
        for error in unread {
            // One recipe of a pack written for an older version is left out, not the world.
            let file = error.strip_prefix("recipe ").and_then(|e| e.find(".json").map(|end| &e[..end + 5]));
            let from = file.and_then(|file| packs.iter().rev().find(|pack| pack.source().contains(file)));
            match from.filter(|pack| pack.is_older()) {
                Some(pack) => log::warn!("Data for an older version: of {}: {error}", pack.id),
                None => errors.push(error),
            }
        }
        if errors.is_empty() {
            Ok(())
        } else {
            Err(ReloadStageError::DataSource(errors.join("\n")))
        }
    }
}
