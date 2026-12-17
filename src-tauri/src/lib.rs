mod auth;
mod config;
mod gmail;
mod message;
mod prefs;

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
    images_path: PathBuf,
    images: Mutex<prefs::Images>,
}

/// The list cache is per account and label.
fn cache_key(account: &str, label: &str) -> String {
    format!("{account}\n{label}")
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
                    let prefix = cache_key(&a.email, "");
                    self.cache
                        .lock()
                        .unwrap()
                        .retain(|k, _| !k.starts_with(&prefix));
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
    /// Key after `M` → label name.
    label_keys: std::collections::BTreeMap<String, String>,
}

fn view(s: &AppState) -> AppView {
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
                let ck = cache_key(&a.email, "INBOX");
                let cache = state.cached(&ck);
                let (rows, cache) = gmail::list(&state.http, &token, &a.email, "INBOX", &cache)
                    .await
                    .map_err(|e| api_problem(state, &a.email, e))?;
                state.cache.lock().unwrap().insert(ck, cache);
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
    let token = token(state, account).await?;
    gmail::modify(&state.http, &token, thread, add, remove)
        .await
        .map_err(|e| api_problem(state, account, e).message)
}

/// Checks the account is in the config and hands out its access token.
async fn token(state: &AppState, account: &str) -> Result<String, String> {
    let (config, client) = state.snapshot()?;
    config
        .account(account)
        .ok_or_else(|| format!("{account} is not in the config"))?;
    token_for(state, &client, account)
        .await
        .map_err(|p| p.message)
}

/// Adds and removes labels on a thread: archive, star, unread, move.
#[tauri::command]
async fn modify_labels(
    state: State<'_, AppState>,
    account: String,
    thread: String,
    add: Vec<String>,
    remove: Vec<String>,
) -> Result<(), String> {
    let add: Vec<&str> = add.iter().map(String::as_str).collect();
    let remove: Vec<&str> = remove.iter().map(String::as_str).collect();
    modify(&state, &account, &thread, &add, &remove).await
}

/// Moves a thread to the trash (`back`: out of it again).
#[tauri::command]
async fn trash(
    state: State<'_, AppState>,
    account: String,
    thread: String,
    back: bool,
) -> Result<(), String> {
    let token = token(&state, &account).await?;
    gmail::trash(&state.http, &token, &thread, back)
        .await
        .map_err(|e| api_problem(&state, &account, e).message)
}

#[tauri::command]
async fn labels(state: State<'_, AppState>, account: String) -> Result<Vec<gmail::Label>, String> {
    let token = token(&state, &account).await?;
    gmail::labels(&state.http, &token)
        .await
        .map_err(|e| api_problem(&state, &account, e).message)
}

#[tauri::command]
async fn create_label(
    state: State<'_, AppState>,
    account: String,
    name: String,
) -> Result<gmail::Label, String> {
    let name = name.trim();
    if name.is_empty() || name.len() > 225 {
        return Err("a label needs a name".into());
    }
    let token = token(&state, &account).await?;
    gmail::create_label(&state.http, &token, name)
        .await
        .map_err(|e| api_problem(&state, &account, e).message)
}

/// One account's conversations with a label.
#[tauri::command]
async fn label_threads(
    state: State<'_, AppState>,
    account: String,
    label: String,
) -> Result<Vec<ThreadSummary>, String> {
    let token = token(&state, &account).await?;
    let ck = cache_key(&account, &label);
    let cache = state.cached(&ck);
    let (rows, cache) = gmail::list(&state.http, &token, &account, &label, &cache)
        .await
        .map_err(|e| api_problem(&state, &account, e).message)?;
    state.cache.lock().unwrap().insert(ck, cache);
    Ok(gmail::merge(rows))
}

/// Inline images fetched per conversation, at most: each is a Gmail call.
const MAX_INLINE_FETCHES: usize = 12;

/// One conversation with its bodies, for the reader.
#[tauri::command]
async fn thread(
    state: State<'_, AppState>,
    account: String,
    thread: String,
) -> Result<message::ThreadView, String> {
    let token = token(&state, &account).await?;
    let full = gmail::thread_full(&state.http, &token, &thread)
        .await
        .map_err(|e| api_problem(&state, &account, e).message)?;
    let mut view = message::view(&account, &full);
    for m in &mut view.messages {
        let Some(html) = &m.html else { continue };
        let mut fetched: HashMap<String, Vec<u8>> = HashMap::new();
        let wanted = m.inline.iter().filter(|i| {
            i.data.is_none()
                && i.attachment_id.is_some()
                && html.contains(&format!("cid:{}", i.cid))
        });
        for img in wanted.take(MAX_INLINE_FETCHES) {
            let id = img.attachment_id.clone().unwrap_or_default();
            if let Ok(bytes) = gmail::attachment(&state.http, &token, &m.id, &id).await {
                fetched.insert(id, bytes);
            }
        }
        m.html = Some(message::embed_inline(html, &m.inline, &|id| {
            fetched.get(id).cloned()
        }));
    }
    Ok(view)
}

/// Senders with images turned off.
#[tauri::command]
fn images_off(state: State<'_, AppState>) -> Vec<String> {
    state.images.lock().unwrap().off.iter().cloned().collect()
}

#[tauri::command]
fn set_images(state: State<'_, AppState>, sender: String, on: bool) -> Result<Vec<String>, String> {
    let mut images = state.images.lock().unwrap();
    images.set(&sender, on);
    images.save(&state.images_path)?;
    Ok(images.off.iter().cloned().collect())
}

/// Opens a link from a mail in the default browser or mail handler.
#[tauri::command]
fn open_link(app: tauri::AppHandle, url: String) -> Result<(), String> {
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
fn open_in_gmail(
    app: tauri::AppHandle,
    state: State<'_, AppState>,
    account: String,
    thread: String,
) -> Result<(), String> {
    let (config, _) = state.snapshot()?;
    config
        .account(&account)
        .ok_or_else(|| format!("{account} is not in the config"))?;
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
fn free_path(dir: &std::path::Path, name: &str) -> PathBuf {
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

async fn fetch_attachment(
    state: &AppState,
    account: &str,
    a: &message::Attachment,
) -> Result<Vec<u8>, String> {
    let token = token(state, account).await?;
    gmail::attachment(&state.http, &token, &a.message_id, &a.attachment_id)
        .await
        .map_err(|e| api_problem(state, account, e).message)
}

/// Saves an attachment to loft's cache folder and opens it in its app.
#[tauri::command]
async fn open_attachment(
    app: tauri::AppHandle,
    state: State<'_, AppState>,
    account: String,
    attachment: message::Attachment,
) -> Result<(), String> {
    let bytes = fetch_attachment(&state, &account, &attachment).await?;
    if !gmail::is_id(&attachment.message_id) {
        return Err("not a Gmail message id".into());
    }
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
async fn download_attachments(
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
        images: Mutex::new(prefs::Images::load(&prefs::default_path())),
        images_path: prefs::default_path(),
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
            modify_labels,
            trash,
            labels,
            create_label,
            label_threads,
            thread,
            images_off,
            set_images,
            open_link,
            open_in_gmail,
            open_attachment,
            download_attachments
        ])
        .run(tauri::generate_context!())
        .expect("error while running loft");
}
