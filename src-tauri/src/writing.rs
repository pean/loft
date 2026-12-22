//! Writing: attaching files, saving drafts, sending.

use serde::Serialize;
use tauri::State;

use crate::gmail;
use crate::state::{AppState, token};
use crate::{address, compose};

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct PickedFile {
    path: String,
    name: String,
    size: u64,
}

/// The macOS file dialog, for attaching. Only files picked here can be sent.
#[tauri::command]
pub(crate) async fn pick_files(
    app: tauri::AppHandle,
    state: State<'_, AppState>,
) -> Result<Vec<PickedFile>, String> {
    use tauri_plugin_dialog::DialogExt;
    let (tx, rx) = tokio::sync::oneshot::channel();
    app.dialog()
        .file()
        .set_title("Attach files")
        .pick_files(move |f| {
            let _ = tx.send(f);
        });
    let files = rx.await.map_err(|e| e.to_string())?.unwrap_or_default();
    let mut out = Vec::new();
    for f in files {
        let Ok(path) = f.into_path() else { continue };
        let size = std::fs::metadata(&path).map(|m| m.len()).unwrap_or(0);
        let name = path
            .file_name()
            .map(|n| n.to_string_lossy().into_owned())
            .unwrap_or_else(|| "attachment".into());
        state.picked.lock().unwrap().insert(path.clone());
        out.push(PickedFile {
            path: path.to_string_lossy().into_owned(),
            name,
            size,
        });
    }
    Ok(out)
}

/// Saves the composer to Gmail Drafts; returns the draft id.
#[tauri::command]
pub(crate) async fn save_draft(
    state: State<'_, AppState>,
    draft: compose::Draft,
) -> Result<String, String> {
    let token = token(&state, &draft.account).await?;
    let name = from_name(&state, &draft.account, &token).await;
    let picked = state.picked.lock().unwrap().clone();
    compose::save(&state.http, &token, &draft, &name, &picked).await
}

/// Your name as Gmail shows it, asked once per launch. Mail without a
/// name still goes, so a failure here only leaves it off.
pub(crate) async fn from_name(state: &AppState, account: &str, token: &str) -> String {
    if let Some(n) = state.names.lock().unwrap().get(account) {
        return n.clone();
    }
    match gmail::send_as_name(&state.http, token, account).await {
        Ok(n) => {
            state
                .names
                .lock()
                .unwrap()
                .insert(account.to_string(), n.clone());
            n
        }
        Err(_) => String::new(),
    }
}

/// Saves, then sends the draft.
#[tauri::command]
pub(crate) async fn send_draft(
    state: State<'_, AppState>,
    draft: compose::Draft,
) -> Result<(), String> {
    if address::emails(&draft.to).is_empty() && address::emails(&draft.cc).is_empty() {
        return Err("add someone to send it to".into());
    }
    let token = token(&state, &draft.account).await?;
    let name = from_name(&state, &draft.account, &token).await;
    let picked = state.picked.lock().unwrap().clone();
    let id = compose::save(&state.http, &token, &draft, &name, &picked).await?;
    gmail::send_draft(&state.http, &token, &id)
        .await
        .map_err(|e| state.api_error(&draft.account, e))
}

/// The draft in a conversation, if any.
#[tauri::command]
pub(crate) async fn open_draft(
    state: State<'_, AppState>,
    account: String,
    thread: String,
) -> Result<Option<compose::Draft>, String> {
    if !gmail::is_id(&thread) {
        return Err("not a Gmail thread id".into());
    }
    let token = token(&state, &account).await?;
    compose::open(&state.http, &token, &account, &thread)
        .await
        .map_err(|e| state.api_error(&account, e))
}
