//! Links and attachments that leave loft for another app.

use std::path::PathBuf;

use tauri::{Manager, State};
use tauri_plugin_opener::OpenerExt;

use crate::state::{AppState, token};
use crate::{gmail, message};

/// Whether a navigation leaves loft: a web or mail link, not the app's own
/// page (tauri://localhost, http://tauri.localhost or the dev server).
pub(crate) fn leaves_app(url: &tauri::Url) -> bool {
    match url.scheme() {
        "mailto" => true,
        "http" | "https" => !matches!(
            url.host_str(),
            Some("localhost" | "tauri.localhost" | "127.0.0.1")
        ),
        _ => false,
    }
}

/// A link clicked in a mail must never navigate loft's own frames: hand it
/// to the browser instead, whatever the page script did or didn't catch.
pub(crate) fn links_to_browser<R: tauri::Runtime>() -> tauri::plugin::TauriPlugin<R> {
    tauri::plugin::Builder::new("links-to-browser")
        .on_navigation(|webview, url| {
            if !leaves_app(url) {
                return true;
            }
            let _ = webview
                .app_handle()
                .opener()
                .open_url(url.as_str(), None::<&str>);
            false
        })
        .build()
}

/// Opens a link from a mail in the default browser or mail handler.
#[tauri::command]
pub(crate) fn open_link(app: tauri::AppHandle, url: String) -> Result<(), String> {
    let lower = url.to_ascii_lowercase();
    if !["https://", "http://", "mailto:"]
        .iter()
        .any(|s| lower.starts_with(s))
    {
        return Err(format!("loft only opens web and mail links, not {url}"));
    }
    app.opener()
        .open_url(url, None::<&str>)
        .map_err(|e| e.to_string())
}

/// Gmail on the web, signed in as the conversation's account.
#[tauri::command]
pub(crate) fn open_in_gmail(
    app: tauri::AppHandle,
    state: State<'_, AppState>,
    account: String,
    thread: String,
) -> Result<(), String> {
    let (config, _) = state.snapshot()?;
    config.require(&account)?;
    if !gmail::is_id(&thread) {
        return Err("not a Gmail thread id".into());
    }
    let url = format!(
        "https://mail.google.com/mail/?authuser={}#all/{thread}",
        account.replace('@', "%40")
    );
    app.opener()
        .open_url(url, None::<&str>)
        .map_err(|e| e.to_string())
}

/// A file named `name` in `dir` that doesn't exist yet: `a.pdf`, `a (1).pdf`, …
pub(crate) fn free_path(dir: &std::path::Path, name: &str) -> PathBuf {
    let first = dir.join(name);
    if !first.exists() {
        return first;
    }
    let (stem, ext) = match name.rsplit_once('.') {
        Some((s, e)) if !s.is_empty() => (s.to_string(), format!(".{e}")),
        _ => (name.to_string(), String::new()),
    };
    (1..)
        .map(|n| dir.join(format!("{stem} ({n}){ext}")))
        .find(|p| !p.exists())
        .unwrap()
}

pub(crate) async fn fetch_attachment(
    state: &AppState,
    account: &str,
    a: &message::Attachment,
) -> Result<Vec<u8>, String> {
    let token = token(state, account).await?;
    gmail::attachment(&state.http, &token, &a.message_id, &a.attachment_id)
        .await
        .map_err(|e| state.api_error(account, e))
}

/// Saves an attachment to loft's cache folder and opens it in its app.
#[tauri::command]
pub(crate) async fn open_attachment(
    app: tauri::AppHandle,
    state: State<'_, AppState>,
    account: String,
    attachment: message::Attachment,
) -> Result<(), String> {
    // the id becomes a folder name below: check it before anything is fetched
    if !gmail::is_id(&attachment.message_id) {
        return Err("not a Gmail message id".into());
    }
    let bytes = fetch_attachment(&state, &account, &attachment).await?;
    let dir = dirs::cache_dir()
        .ok_or("no cache folder")?
        .join("io.github.pean.loft/attachments")
        .join(&attachment.message_id);
    std::fs::create_dir_all(&dir).map_err(|e| e.to_string())?;
    let path = dir.join(message::safe_filename(&attachment.filename));
    std::fs::write(&path, bytes).map_err(|e| e.to_string())?;
    app.opener()
        .open_path(path.to_string_lossy(), None::<&str>)
        .map_err(|e| e.to_string())
}

/// Saves attachments to ~/Downloads; returns the file names used.
#[tauri::command]
pub(crate) async fn download_attachments(
    state: State<'_, AppState>,
    account: String,
    attachments: Vec<message::Attachment>,
) -> Result<Vec<String>, String> {
    let dir = dirs::download_dir().ok_or("no Downloads folder")?;
    let mut saved = Vec::new();
    for a in &attachments {
        let bytes = fetch_attachment(&state, &account, a).await?;
        let path = free_path(&dir, &message::safe_filename(&a.filename));
        std::fs::write(&path, bytes).map_err(|e| format!("can't save {}: {e}", path.display()))?;
        saved.push(
            path.file_name()
                .map(|n| n.to_string_lossy().into_owned())
                .unwrap_or_default(),
        );
    }
    Ok(saved)
}
