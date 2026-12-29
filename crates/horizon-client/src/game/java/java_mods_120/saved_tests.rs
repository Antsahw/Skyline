//! What a mod's block entity holds is saved with its chunk, though its block stays the same.

use crate::game::{Audio, Game, Options, Progress, Settings, load_resources};
use horizon_client::chunk::Chunk;
use std::sync::Arc;

fn with_game(test: impl FnOnce(&mut Game<'_>)) {
    let root = std::path::PathBuf::from(std::env::var_os("HORIZON_TEST_RESOURCES").unwrap());
    let settings = Settings::default();
    let loaded = load_resources(
        horizon_assets::resource_source::ResourceRoot::directory(root.clone()),
        Vec::new(),
        None,
        &root,
        &settings,
        std::time::Instant::now(),
        false,
        crate::game::execution_role::ExecutionRole::IntegratedServer,
        &Progress::new(),
        &mut |_, _| unreachable!(),
    )
    .unwrap();
    let mut options = Options::parse(std::iter::empty()).unwrap().unwrap();
    options.resources = root.clone();
    options.execution_role = crate::game::execution_role::ExecutionRole::IntegratedServer;
    let mut game = Game::new(
        &loaded.resources,
        loaded.pack,
        loaded.gui.unwrap(),
        options,
        settings,
        Audio::silent(&horizon_assets::resource_source::ResourceSource::directory(
            root.to_path_buf(),
        )),
        None,
    )
    .unwrap();
    game.build_registries();
    game.set_allow_commands(true);
    game.world
        .chunks
        .insert((0, 0), Arc::new(Chunk::empty(0, 0)));
    test(&mut game);
}

/// A machine that only its contents changed in (AE2's drive taking items): its chunk is saved again.
#[test]
#[ignore = "daily"]
fn a_mods_block_entity_marks_its_chunk_to_be_saved() {
    with_game(|game| {
        game.world.modified.clear();
        let _ = game.world.set(1, 70, 1, game.world.block(1, 70, 1));
        assert!(
            !game.world.modified.contains(&(0, 0)),
            "the same block written again saves nothing"
        );
        game.set_block_entity_120([1, 70, 1], r#"{id:"ae2:drive",x:1,y:70,z:1,inv:{}}"#);
        assert!(game.world.modified.contains(&(0, 0)));
    });
}
