//! The macOS menu.

use crate::updates;

/// The macOS menu: loft, and Edit (copy and paste need it in a webview).
/// No Window menu, so Cmd-w reaches the composer instead of closing loft.
pub fn menu(app: &tauri::AppHandle) -> tauri::Result<tauri::menu::Menu<tauri::Wry>> {
    use tauri::menu::{CheckMenuItem, Menu, MenuItem, PredefinedMenuItem, Submenu};
    let loft = Submenu::with_items(
        app,
        "loft",
        true,
        &[
            &PredefinedMenuItem::about(app, None, None)?,
            &PredefinedMenuItem::separator(app)?,
            &PredefinedMenuItem::hide(app, None)?,
            &PredefinedMenuItem::hide_others(app, None)?,
            &PredefinedMenuItem::separator(app)?,
            &PredefinedMenuItem::quit(app, None)?,
        ],
    )?;
    if updates::PUBKEY.is_some() {
        let beta = updates::Channel::load(&updates::channel_path()) == updates::Channel::Beta;
        loft.insert_items(
            &[
                &MenuItem::with_id(
                    app,
                    "check-updates",
                    "Check for Updates…",
                    true,
                    None::<&str>,
                )?,
                &CheckMenuItem::with_id(
                    app,
                    "beta-channel",
                    "Beta Channel",
                    true,
                    beta,
                    None::<&str>,
                )?,
                &PredefinedMenuItem::separator(app)?,
            ],
            1,
        )?;
    }
    let edit = Submenu::with_items(
        app,
        "Edit",
        true,
        &[
            &PredefinedMenuItem::undo(app, None)?,
            &PredefinedMenuItem::redo(app, None)?,
            &PredefinedMenuItem::separator(app)?,
            &PredefinedMenuItem::cut(app, None)?,
            &PredefinedMenuItem::copy(app, None)?,
            &PredefinedMenuItem::paste(app, None)?,
            &PredefinedMenuItem::select_all(app, None)?,
        ],
    )?;
    Menu::with_items(app, &[&loft, &edit])
}
