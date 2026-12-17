mod auth;
mod config;
mod gmail;

use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::{Mutex, RwLock};

use serde::Serialize;
use tauri::State;
use tauri_plugin_opener::OpenerExt;

use auth::{Client, TokenError, Tokens};
use config::Config;
use gmail::{ApiError, ThreadSummary};

struct Loaded {
    config: Config,
    client: Client,
}

struct AppState {
    path: PathBuf,
    loaded: RwLock<Result<Loaded, String>>,
    tokens: Tokens,
    http: reqwest::Client,
    /// Inbox rows per account, so a poll fetches only changed threads.
    cache: Mutex<HashMap<String, gmail::Cache>>,
}

impl AppState {
    /// Reads the config file. An account removed from it since the last load
    /// is signed out: its refresh token leaves the Keychain.
    fn load(&self) {
        let loaded = config::load(&self.path).and_then(|config| {
            Client::load(&config.client_secret).map(|client| Loaded { config, client })
        });
        let mut current = self.loaded.write().unwrap();
        if let (Ok(old), Ok(new)) = (&*current, &loaded) {
            for a in &old.config.accounts {
                if new.config.account(&a.email).is_none() {
                    self.tokens.forget(&a.email);
                    self.cache.lock().unwrap().remove(&a.email);
                }
            }
        }
        *current = loaded;
    }

    fn cached(&self, email: &str) -> gmail::Cache {
        self.cache
            .lock()
            .unwrap()
            .get(email)
            .cloned()
            .unwrap_or_default()
    }

    /// A copy of what the commands need, so no lock is held across an await.
    fn snapshot(&self) -> Result<(Config, Client), String> {
        match &*self.loaded.read().unwrap() {
            Ok(l) => Ok((l.config.clone(), l.client.clone())),
            Err(e) => Err(e.clone()),
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct AccountView {
    email: String,
    group: String,
    name: String,
    signed_in: bool,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct AppView {
    config_path: String,
    /// Set when the config or the OAuth client file can't be used.
    error: Option<String>,
    accounts: Vec<AccountView>,
    poll_seconds: u64,
}

fn view(s: &AppState) -> AppView {
    let config_path = s.path.display().to_string();
    match s.snapshot() {
        Err(e) => AppView {
            config_path,
            error: Some(e),
            accounts: vec![],
            poll_seconds: 60,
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
        },
    }
}

#[tauri::command]
fn app_state(state: State<'_, AppState>) -> AppView {
    view(&state)
}

#[tauri::command]
fn reload_config(state: State<'_, AppState>) -> AppView {
    state.load();
    view(&state)
}

#[tauri::command]
async fn sign_in(
    app: tauri::AppHandle,
    state: State<'_, AppState>,
    email: String,
) -> Result<AppView, String> {
    let (config, client) = state.snapshot()?;
    config
        .account(&email)
        .ok_or_else(|| format!("{email} is not in the config"))?;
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

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct Problem {
    account: String,
    message: String,
    /// The fix is signing in again.
    sign_in: bool,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct Inbox {
    threads: Vec<ThreadSummary>,
    problems: Vec<Problem>,
}

async fn token_for(state: &AppState, client: &Client, email: &str) -> Result<String, Problem> {
    state
        .tokens
        .access_token(&state.http, client, email)
        .await
        .map_err(|e| Problem {
            account: email.to_string(),
            sign_in: e == TokenError::SignInNeeded,
            message: e.to_string(),
        })
}

fn api_problem(state: &AppState, email: &str, e: ApiError) -> Problem {
    let sign_in = matches!(e, ApiError::Unauthorized);
    if sign_in {
        state.tokens.invalidate(email);
    }
    Problem {
        account: email.to_string(),
        message: e.to_string(),
        sign_in,
    }
}

/// The unified inbox: every signed-in account, fetched in parallel, merged by date.
/// One account failing doesn't hide the others.
#[tauri::command]
async fn inbox(state: State<'_, AppState>) -> Result<Inbox, String> {
    let (config, client) = state.snapshot()?;
    let state = &*state;
    let fetches = config
        .accounts
        .iter()
        .filter(|a| state.tokens.has_refresh_token(&a.email))
        .map(|a| {
            let client = &client;
            async move {
                let token = token_for(state, client, &a.email).await?;
                let cache = state.cached(&a.email);
                let (rows, cache) = gmail::inbox(&state.http, &token, &a.email, &cache)
                    .await
                    .map_err(|e| api_problem(state, &a.email, e))?;
                state.cache.lock().unwrap().insert(a.email.clone(), cache);
                Ok(rows)
            }
        });
    let mut threads = Vec::new();
    let mut problems = Vec::new();
    for r in futures::future::join_all(fetches).await {
        match r {
            Ok(t) => threads.extend(t),
            Err(p) => problems.push(p),
        }
    }
    Ok(Inbox {
        threads: gmail::merge(threads),
        problems,
    })
}

async fn modify(
    state: &AppState,
    account: &str,
    thread: &str,
    add: &[&str],
    remove: &[&str],
) -> Result<(), String> {
    let (config, client) = state.snapshot()?;
    config
        .account(account)
        .ok_or_else(|| format!("{account} is not in the config"))?;
    let token = token_for(state, &client, account)
        .await
        .map_err(|p| p.message)?;
    gmail::modify(&state.http, &token, thread, add, remove)
        .await
        .map_err(|e| api_problem(state, account, e).message)
}

#[tauri::command]
async fn archive(
    state: State<'_, AppState>,
    account: String,
    thread: String,
) -> Result<(), String> {
    modify(&state, &account, &thread, &[], &["INBOX"]).await
}

#[tauri::command]
async fn unarchive(
    state: State<'_, AppState>,
    account: String,
    thread: String,
) -> Result<(), String> {
    modify(&state, &account, &thread, &["INBOX"], &[]).await
}

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    let state = AppState {
        path: config::default_path(),
        loaded: RwLock::new(Err("not loaded".into())),
        tokens: Tokens::new(Box::new(auth::Keychain)),
        http: reqwest::Client::builder()
            .user_agent(concat!("loft/", env!("CARGO_PKG_VERSION")))
            .https_only(true)
            .build()
            .expect("http client"),
        cache: Mutex::new(HashMap::new()),
    };
    state.load();
    tauri::Builder::default()
        .plugin(tauri_plugin_opener::init())
        .manage(state)
        .invoke_handler(tauri::generate_handler![
            app_state,
            reload_config,
            sign_in,
            inbox,
            archive,
            unarchive
        ])
        .run(tauri::generate_context!())
        .expect("error while running loft");
}
