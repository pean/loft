//! The accounts in the config, and signing in to them.

use serde::Serialize;
use tauri::State;
use tauri_plugin_opener::OpenerExt;

use crate::state::AppState;
use crate::{auth, gmail};

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct AccountView {
    email: String,
    group: String,
    name: String,
    signed_in: bool,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct AppView {
    config_path: String,
    /// Set when the config or the OAuth client file can't be used.
    error: Option<String>,
    accounts: Vec<AccountView>,
    poll_seconds: u64,
    /// Key after `M` → label name.
    label_keys: std::collections::BTreeMap<String, String>,
}

pub(crate) fn view(s: &AppState) -> AppView {
    let config_path = s.path.display().to_string();
    match s.snapshot() {
        Err(e) => AppView {
            config_path,
            error: Some(e),
            accounts: vec![],
            poll_seconds: 60,
            label_keys: Default::default(),
        },
        Ok((c, _)) => AppView {
            config_path,
            error: None,
            accounts: c
                .accounts
                .iter()
                .map(|a| AccountView {
                    email: a.email.clone(),
                    group: a.group.clone(),
                    name: a.name.clone(),
                    signed_in: s.tokens.has_refresh_token(&a.email),
                })
                .collect(),
            poll_seconds: c.poll_seconds,
            label_keys: c.label_keys.clone(),
        },
    }
}

#[tauri::command]
pub(crate) fn app_state(state: State<'_, AppState>) -> AppView {
    view(&state)
}

#[tauri::command]
pub(crate) fn reload_config(state: State<'_, AppState>) -> AppView {
    state.load();
    view(&state)
}

#[tauri::command]
pub(crate) async fn sign_in(
    app: tauri::AppHandle,
    state: State<'_, AppState>,
    email: String,
) -> Result<AppView, String> {
    let (config, client) = state.snapshot()?;
    config.require(&email)?;
    let signed = auth::sign_in(&state.http, &client, &email, |url| {
        app.opener()
            .open_url(url, None::<&str>)
            .map_err(|e| format!("can't open the browser: {e}"))
    })
    .await?;
    let profile = gmail::profile(&state.http, &signed.access_token)
        .await
        .map_err(|e| e.to_string())?;
    if !profile.email_address.eq_ignore_ascii_case(&email) {
        return Err(format!(
            "signed in as {}, but the config says {email}. Sign in again and pick that account.",
            profile.email_address
        ));
    }
    state.tokens.remember(&email, &signed).await?;
    Ok(view(&state))
}
