// The pointer dragged with a button held: the config screen's.
fn justenoughitems_drag(
    game: &crate::game::Game<'_>,
    screen: &mod_api::ScreenView<'_>,
    canceled: &mut bool,
) {
    if crate::game::justenoughitems_options::dragged(game, screen) {
        *canceled = true;
    }
}
