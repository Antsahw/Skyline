//! Tells the player that an older version's Java mods don't run, and why: on the title as a screen of its own, in a
//! world as a line in the chat (nothing that stops the play). What happened is found out in
//! `horizon_jvm_remote::trouble`.

impl super::Game<'_> {
    #[cfg(not(feature = "java-mods-120"))]
    pub(super) fn settle_java_trouble(&mut self) {}

    /// Called as a frame is drawn: on the client, with the title or in a world.
    #[cfg(feature = "java-mods-120")]
    pub(super) fn settle_java_trouble(&mut self) {
        use horizon_client::text::{ClickEvent, GOLD, GRAY, RED, Style, Text};
        if let Some(title) = &self.title
            && !title.takes_notice()
        {
            return;
        }
        let troubles = horizon_jvm_remote::trouble::take();
        if troubles.is_empty() {
            return;
        }
        if let Some(title) = &mut self.title {
            let said: Vec<String> = troubles.iter().map(|t| format!("{}\n{}", words::head(t).plain(), words::body(t).plain())).collect();
            title.java_mods_failed(said.join("\n\n"), troubles.first().and_then(|t| log_of(&t.runtime)));
            return;
        }
        for trouble in &troubles {
            let mut line = words::head(trouble).with_style(&Style::color(RED));
            line.push(" ");
            line.push(words::body(trouble).with_style(&Style::color(GRAY)));
            if let Some(log) = log_of(&trouble.runtime) {
                line.push(" ");
                line.push(Text::translate("horizon.java_trouble.open_log_button", &[]).with_style(&Style {
                    color: Some(GOLD),
                    click: Some(ClickEvent::OpenFile(log.to_string_lossy().into_owned())),
                    ..Style::default()
                }));
            }
            self.chat_line(line);
        }
    }
}

/// The log that says what happened to `runtime`: its own, else the game's.
#[cfg(feature = "java-mods-120")]
fn log_of(runtime: &str) -> Option<std::path::PathBuf> {
    horizon_client::mods_log::path(runtime).filter(|p| p.is_file()).or_else(horizon_client::logging::latest_path)
}

#[cfg(feature = "java-mods-120")]
mod words {
    use horizon_client::text::Text;
    use horizon_jvm_remote::heap::More;
    use horizon_jvm_remote::trouble::{Trouble, What, Why};

    fn tr(key: &str, args: &[Text]) -> Text {
        Text::translate(&format!("horizon.java_trouble.{key}"), args)
    }

    /// "The NeoForge 1.21.1 mods didn't start."
    pub(super) fn head(trouble: &Trouble) -> Text {
        let (loader, version) = trouble.runtime.split_once('-').unwrap_or((&trouble.runtime, ""));
        let loader = match loader {
            "neoforge" => "NeoForge",
            "forge" => "Forge",
            "fabric" => "Fabric",
            other => other,
        };
        let key = match trouble.what {
            What::NotStarted => "not_started",
            What::Ended => "ended",
            What::Struggles => "struggles",
        };
        tr(key, &[Text::literal(format!("{loader} {version}"))])
    }

    /// Why, and what to do about it.
    pub(super) fn body(trouble: &Trouble) -> Text {
        let mut text = match &trouble.why {
            Why::Memory => match trouble.more {
                Some(More::Next) => tr("memory_next", &[]),
                Some(More::Most) => tr("memory_most", &[]),
                _ => tr("memory", &[]),
            },
            Why::Killed => tr("killed", &[]),
            Why::Mods(lines) => tr("mods", &[Text::literal(lines.join("; "))]),
            Why::NoJava => tr("no_java", &[]),
            Why::WrongJava => tr("wrong_java", &[]),
            Why::NotInstalled => tr("not_installed", &[]),
            Why::Other(Some(said)) => tr("said", &[Text::literal(said.as_str())]),
            Why::Other(None) => tr("unknown", &[]),
        };
        text.push(" ");
        text.push(match (trouble.what, trouble.runtime.as_str()) {
            // Started again by itself (java_mods_1710.rs).
            (What::Ended, "forge-1.7.10") => tr("again", &[]),
            (What::NotStarted, _) => tr("not_there", &[]),
            (What::Ended, _) => tr("missing", &[]),
            (What::Struggles, _) => tr("restart", &[]),
        });
        text
    }
}
