//! The window's own player's connection (a memory one): what it is sent is also kept for
//! the Java mods' client (`packet_tap`), and its frames have no 21-bit limit.
use super::*;

impl PlayerSender {
    /// Keeps `body` for the Java mods' client, if this is the window's own player.
    pub(super) fn tap(&self, body: &Body) {
        if self.tapped {
            // A run holds several packets: each is kept as its own.
            for packet in body.packets() {
                super::super::packet_tap::keep(packet);
            }
        }
    }
}

/// Sends the login's end, `finished`: the window's own player's is where what it is sent
/// starts being kept for the Java mods' client (`packet_tap`).
pub(super) fn send_login_finished(
    c: &mut Connection,
    uuid: u128,
    finished: &[u8],
) -> horizon_protocol::Result<()> {
    if c.is_memory() {
        super::super::packet_tap::begin(uuid);
        super::super::packet_tap::keep(finished);
    }
    c.send(finished)
}

