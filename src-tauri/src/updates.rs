//! Self-update from GitHub Releases, on one of two channels. Both channels
//! are the same app (same identifier, same data), so switching only changes
//! which feed loft reads: the choice is kept in `~/.local/state/loft/channel`.
//!
//! Builds made by CI carry the updater's public key (`LOFT_UPDATER_PUBKEY`
//! at compile time). A build without it, such as `mise run dev`, has no
//! updater and no update menu items.

use std::path::{Path, PathBuf};

use tauri::AppHandle;
use tauri_plugin_dialog::{DialogExt, MessageDialogButtons, MessageDialogKind};
use tauri_plugin_updater::UpdaterExt;

use crate::prefs;

pub const PUBKEY: Option<&str> = option_env!("LOFT_UPDATER_PUBKEY");

#[derive(Debug, Clone, Copy, PartialEq)]
pub enum Channel {
    Stable,
    Beta,
}

impl Channel {
    pub fn name(self) -> &'static str {
        match self {
            Channel::Stable => "stable",
            Channel::Beta => "beta",
        }
    }

    /// A release per channel that only holds `latest.json`, replaced by
    /// every build, so the address never changes.
    pub fn feed(self) -> String {
        format!(
            "https://github.com/pean/loft/releases/download/desktop-feed-{}/latest.json",
            self.name()
        )
    }

    pub fn other(self) -> Channel {
        match self {
            Channel::Stable => Channel::Beta,
            Channel::Beta => Channel::Stable,
        }
    }

    /// A missing or unreadable file means stable.
    pub fn load(path: &Path) -> Channel {
        match std::fs::read_to_string(path) {
            Ok(t) if t.trim() == "beta" => Channel::Beta,
            _ => Channel::Stable,
        }
    }

    pub fn save(self, path: &Path) -> Result<(), String> {
        if let Some(dir) = path.parent() {
            std::fs::create_dir_all(dir).map_err(|e| e.to_string())?;
        }
        std::fs::write(path, self.name()).map_err(|e| format!("can't save {}: {e}", path.display()))
    }
}

pub fn channel_path() -> PathBuf {
    prefs::default_path().with_file_name("channel")
}

async fn say(app: &AppHandle, title: &str, text: String, kind: MessageDialogKind) {
    let app = app.clone();
    let title = title.to_string();
    let _ = tauri::async_runtime::spawn_blocking(move || {
        app.dialog()
            .message(text)
            .title(title)
            .kind(kind)
            .blocking_show()
    })
    .await;
}

/// Looks for an update on `channel` and, if there is one, asks before it
/// installs and restarts. `asked` is when you chose the menu item: then
/// "up to date" and failures are shown too, where a check at launch stays
/// silent. A different version on the feed counts as an update, newer or
/// not, so switching from beta back to stable installs the stable build.
pub async fn check(app: AppHandle, channel: Channel, asked: bool) {
    if let Err(e) = try_check(&app, channel, asked).await
        && asked
    {
        say(&app, "Couldn't update loft", e, MessageDialogKind::Error).await;
    }
}

async fn try_check(app: &AppHandle, channel: Channel, asked: bool) -> Result<(), String> {
    let url = channel.feed().parse().map_err(|e| format!("{e}"))?;
    let updater = app
        .updater_builder()
        .endpoints(vec![url])
        .map_err(|e| e.to_string())?
        .version_comparator(|current, update| update.version != current)
        .build()
        .map_err(|e| e.to_string())?;
    let Some(update) = updater.check().await.map_err(|e| e.to_string())? else {
        if asked {
            let text = format!(
                "You have loft {}, the latest on the {} channel.",
                app.package_info().version,
                channel.name()
            );
            say(app, "loft is up to date", text, MessageDialogKind::Info).await;
        }
        return Ok(());
    };
    let text = format!(
        "loft {} is out on the {} channel, and you have {}. Update and restart now?",
        update.version,
        channel.name(),
        update.current_version
    );
    let handle = app.clone();
    let yes = tauri::async_runtime::spawn_blocking(move || {
        handle
            .dialog()
            .message(text)
            .title("Update loft")
            .buttons(MessageDialogButtons::OkCancelCustom(
                "Update and restart".into(),
                "Later".into(),
            ))
            .blocking_show()
    })
    .await
    .map_err(|e| e.to_string())?;
    if !yes {
        return Ok(());
    }
    update
        .download_and_install(|_, _| {}, || {})
        .await
        .map_err(|e| e.to_string())?;
    app.restart()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn channel_is_stable_unless_the_file_says_beta() {
        let dir = std::env::temp_dir().join(format!("loft-channel-{}", std::process::id()));
        let path = dir.join("channel");
        assert_eq!(Channel::load(&path), Channel::Stable);
        Channel::Beta.save(&path).unwrap();
        assert_eq!(Channel::load(&path), Channel::Beta);
        Channel::Stable.save(&path).unwrap();
        assert_eq!(Channel::load(&path), Channel::Stable);
        std::fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn each_channel_has_its_own_feed() {
        assert_ne!(Channel::Stable.feed(), Channel::Beta.feed());
        assert_eq!(Channel::Stable.other(), Channel::Beta);
    }
}
