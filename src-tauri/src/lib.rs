mod auth;
mod compose;
mod config;
mod gmail;
mod message;
mod mime;
mod prefs;
mod store;
mod updates;

use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::{Arc, Mutex, RwLock};

use serde::Serialize;
use tauri::{Manager, State};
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
    /// Each account's threads, loaded from disk once, then kept current
    /// through Gmail's history. Locked while one sync runs.
    accounts: Mutex<HashMap<String, Arc<tokio::sync::Mutex<store::AccountState>>>>,
    disk: store::Disk,
    images_path: PathBuf,
    images: Mutex<prefs::Images>,
    /// Files you picked in the attach dialog: the only files loft will read.
    picked: Mutex<std::collections::HashSet<PathBuf>>,
    /// Each account's name from Gmail's Send mail as setting.
    names: Mutex<HashMap<String, String>>,
}

impl AppState {
    /// Reads the config file. An account removed from it since the last load
    /// is signed out: its refresh token leaves the Keychain.
    fn load(&self) {
        let loaded = config::load(&self.path).and_then(|config| {
            Client::pick(config.client_secret.as_deref()).map(|client| Loaded { config, client })
        });
        let mut current = self.loaded.write().unwrap();
        if let (Ok(old), Ok(new)) = (&*current, &loaded) {
            for a in &old.config.accounts {
                if new.config.account(&a.email).is_none() {
                    self.tokens.forget(&a.email);
                    self.accounts.lock().unwrap().remove(&a.email);
                    self.disk.forget(&a.email);
                }
            }
        }
        *current = loaded;
    }

    fn account(&self, email: &str) -> Arc<tokio::sync::Mutex<store::AccountState>> {
        self.accounts
            .lock()
            .unwrap()
            .entry(email.to_string())
            .or_insert_with(|| Arc::new(tokio::sync::Mutex::new(self.disk.load_state(email))))
            .clone()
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
    unified(&state, "INBOX").await
}

/// Starred conversations of every signed-in account.
#[tauri::command]
async fn starred(state: State<'_, AppState>) -> Result<Inbox, String> {
    unified(&state, "STARRED").await
}

async fn unified(state: &AppState, label: &str) -> Result<Inbox, String> {
    let (config, client) = state.snapshot()?;
    let fetches = config
        .accounts
        .iter()
        .filter(|a| state.tokens.has_refresh_token(&a.email))
        .map(|a| {
            let client = &client;
            async move {
                let token = token_for(state, client, &a.email).await?;
                rows(state, &a.email, &token, label)
                    .await
                    .map_err(|e| api_problem(state, &a.email, e))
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

/// Syncs an account, then gives the rows of one label.
async fn rows(
    state: &AppState,
    account: &str,
    token: &str,
    label: &str,
) -> Result<Vec<ThreadSummary>, ApiError> {
    let acct = state.account(account);
    let mut st = acct.lock().await;
    store::sync(&state.http, token, &mut st).await?;
    if !st.wanted().contains(label) {
        store::list_label(&state.http, token, &mut st, label).await?;
    }
    // a cache that can't be written only costs quota next launch
    let _ = state.disk.save_state(account, &st);
    Ok(st.rows(account, label))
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

/// Longest search loft sends to Gmail.
const MAX_QUERY: usize = 500;

/// Gmail search, in one account or in all signed-in ones.
#[tauri::command]
async fn search(
    state: State<'_, AppState>,
    query: String,
    account: Option<String>,
) -> Result<Inbox, String> {
    let query = query.trim();
    if query.is_empty() || query.len() > MAX_QUERY {
        return Err("search must be 1 to 500 characters".into());
    }
    let (config, client) = state.snapshot()?;
    let state = &*state;
    let fetches = config
        .accounts
        .iter()
        .filter(|a| account.as_deref().is_none_or(|x| x == a.email))
        .filter(|a| state.tokens.has_refresh_token(&a.email))
        .map(|a| {
            let client = &client;
            async move {
                let token = token_for(state, client, &a.email).await?;
                let acct = state.account(&a.email);
                let mut st = acct.lock().await;
                store::search(&state.http, &token, &mut st, &a.email, query)
                    .await
                    .map_err(|e| api_problem(state, &a.email, e))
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

/// loft's name for archived mail, which has no label in Gmail.
const ARCHIVE: &str = "ARCHIVE";

/// One account's conversations with a label, or its archive.
#[tauri::command]
async fn label_threads(
    state: State<'_, AppState>,
    account: String,
    label: String,
) -> Result<Vec<ThreadSummary>, String> {
    if !gmail::is_label_id(&label) {
        return Err("not a Gmail label id".into());
    }
    let token = token(&state, &account).await?;
    let found = if label == ARCHIVE {
        let acct = state.account(&account);
        let mut st = acct.lock().await;
        store::archive(&state.http, &token, &mut st, &account).await
    } else {
        rows(&state, &account, &token, &label).await
    };
    found.map_err(|e| api_problem(&state, &account, e).message)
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
    if let Some(view) = cached_thread(&state, &account, &thread).await {
        return Ok(view);
    }
    let token = token(&state, &account).await?;
    load_thread(&state, &account, &token, &thread)
        .await
        .map_err(|e| api_problem(&state, &account, e).message)
}

/// Fetches a conversation with bodies and keeps its messages on disk.
async fn load_thread(
    state: &AppState,
    account: &str,
    token: &str,
    thread: &str,
) -> Result<message::ThreadView, ApiError> {
    let full = gmail::thread_full(&state.http, token, thread).await?;
    let mut view = message::view(account, &full);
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
            if let Ok(bytes) = gmail::attachment(&state.http, token, &m.id, &id).await {
                fetched.insert(id, bytes);
            }
        }
        m.html = Some(message::embed_inline(html, &m.inline, &|id| {
            fetched.get(id).cloned()
        }));
    }
    // Sent messages never change: keep them. Drafts are already left out.
    for m in &view.messages {
        let _ = state.disk.save_body(account, m);
    }
    Ok(view)
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct PickedFile {
    path: String,
    name: String,
    size: u64,
}

/// The macOS file dialog, for attaching. Only files picked here can be sent.
#[tauri::command]
async fn pick_files(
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
async fn save_draft(state: State<'_, AppState>, draft: compose::Draft) -> Result<String, String> {
    let token = token(&state, &draft.account).await?;
    let name = from_name(&state, &draft.account, &token).await;
    let picked = state.picked.lock().unwrap().clone();
    compose::save(&state.http, &token, &draft, &name, &picked).await
}

/// Your name as Gmail shows it, asked once per launch. Mail without a
/// name still goes, so a failure here only leaves it off.
async fn from_name(state: &AppState, account: &str, token: &str) -> String {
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
async fn send_draft(state: State<'_, AppState>, draft: compose::Draft) -> Result<(), String> {
    if mime::emails(&draft.to).is_empty() && mime::emails(&draft.cc).is_empty() {
        return Err("add someone to send it to".into());
    }
    let token = token(&state, &draft.account).await?;
    let name = from_name(&state, &draft.account, &token).await;
    let picked = state.picked.lock().unwrap().clone();
    let id = compose::save(&state.http, &token, &draft, &name, &picked).await?;
    gmail::send_draft(&state.http, &token, &id)
        .await
        .map_err(|e| api_problem(&state, &draft.account, e).message)
}

/// The draft in a conversation, if any.
#[tauri::command]
async fn open_draft(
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
        .map_err(|e| api_problem(&state, &account, e).message)
}

/// The inbox as last saved on disk, with no Gmail calls: shown at launch
/// while the first sync runs.
#[tauri::command]
async fn inbox_cached(state: State<'_, AppState>) -> Result<Inbox, String> {
    let (config, _) = state.snapshot()?;
    let mut threads = Vec::new();
    for a in &config.accounts {
        if state.tokens.has_refresh_token(&a.email) {
            // Never wait for a sync that holds the account: that is the
            // network, and this exists to be instant. Read the file instead.
            let acct = state.account(&a.email);
            let rows = match acct.try_lock() {
                Ok(st) => st.rows(&a.email, "INBOX"),
                Err(_) => state.disk.load_state(&a.email).rows(&a.email, "INBOX"),
            };
            threads.extend(rows);
        }
    }
    Ok(Inbox {
        threads: gmail::merge(threads),
        problems: vec![],
    })
}

/// One inbox conversation fetched every few seconds at most: 120 quota
/// units each, which keeps an account well under Gmail's 6,000 a minute.
const PREFETCH_EVERY: std::time::Duration = std::time::Duration::from_secs(3);
/// How long to rest after Gmail asks loft to slow down.
const PREFETCH_BACKOFF: std::time::Duration = std::time::Duration::from_secs(120);

/// Fills the body cache for inbox conversations in the background, newest
/// first, so opening them is instant.
async fn prefetch(app: tauri::AppHandle) {
    let mut failed: std::collections::HashSet<String> = Default::default();
    loop {
        tokio::time::sleep(PREFETCH_EVERY).await;
        let state = app.state::<AppState>();
        let Some((account, thread)) = next_uncached(&state, &failed).await else {
            continue;
        };
        let Ok(token) = token(&state, &account).await else {
            continue;
        };
        match load_thread(&state, &account, &token, &thread).await {
            Ok(_) => {}
            Err(ApiError::RateLimited) => tokio::time::sleep(PREFETCH_BACKOFF).await,
            Err(_) => {
                failed.insert(format!("{account}/{thread}"));
            }
        }
    }
}

/// The newest inbox conversation, in any signed-in account, whose messages
/// aren't all on disk yet.
async fn next_uncached(
    state: &AppState,
    failed: &std::collections::HashSet<String>,
) -> Option<(String, String)> {
    let (config, _) = state.snapshot().ok()?;
    let mut best: Option<(i64, String, String)> = None;
    for a in &config.accounts {
        if !state.tokens.has_refresh_token(&a.email) {
            continue;
        }
        let acct = state.account(&a.email);
        let st = acct.lock().await;
        for t in st.threads.values() {
            let msgs: Vec<_> = t.messages.iter().filter(|m| !m.has("DRAFT")).collect();
            if !t.messages.iter().any(|m| m.has("INBOX"))
                || failed.contains(&format!("{}/{}", a.email, t.id))
                || msgs.iter().all(|m| state.disk.has_body(&a.email, &m.id))
            {
                continue;
            }
            let date = msgs.iter().map(|m| m.date()).max().unwrap_or(0);
            if best.as_ref().is_none_or(|(d, _, _)| date > *d) {
                best = Some((date, a.email.clone(), t.id.clone()));
            }
        }
    }
    best.map(|(_, a, t)| (a, t))
}

/// A conversation built from bodies on disk, when loft has every message.
/// Read state and the message list come from the synced thread metadata.
async fn cached_thread(
    state: &AppState,
    account: &str,
    thread: &str,
) -> Option<message::ThreadView> {
    let acct = state.account(account);
    let st = acct.lock().await;
    let t = st.threads.get(thread)?;
    let summary = gmail::summarize(account, t)?;
    let mut messages = Vec::new();
    for m in t.messages.iter().filter(|m| !m.has("DRAFT")) {
        let mut body = state.disk.body(account, &m.id)?;
        body.unread = m.has("UNREAD");
        messages.push(body);
    }
    Some(message::ThreadView {
        id: thread.to_string(),
        account: account.to_string(),
        subject: summary.subject,
        messages,
    })
}

/// Senders whose remote images are allowed.
#[tauri::command]
fn images_allowed(state: State<'_, AppState>) -> Vec<String> {
    state
        .images
        .lock()
        .unwrap()
        .allowed
        .iter()
        .cloned()
        .collect()
}

#[tauri::command]
fn folded(state: State<'_, AppState>) -> Vec<String> {
    prefs::load_folded(&prefs::folded_path(&state.images_path))
}

#[tauri::command]
fn set_folded(state: State<'_, AppState>, keys: Vec<String>) -> Result<(), String> {
    if keys.len() > 200 || keys.iter().any(|k| k.len() > 300) {
        return Err("too many folded sections".into());
    }
    prefs::save_folded(&prefs::folded_path(&state.images_path), &keys)
}

#[tauri::command]
fn set_images(state: State<'_, AppState>, sender: String, on: bool) -> Result<Vec<String>, String> {
    let mut images = state.images.lock().unwrap();
    images.set(&sender, on);
    images.save(&state.images_path)?;
    Ok(images.allowed.iter().cloned().collect())
}

/// Whether a navigation leaves loft: a web or mail link, not the app's own
/// page (tauri://localhost, http://tauri.localhost or the dev server).
fn leaves_app(url: &tauri::Url) -> bool {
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
fn links_to_browser<R: tauri::Runtime>() -> tauri::plugin::TauriPlugin<R> {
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
/// The macOS menu: loft, and Edit (copy and paste need it in a webview).
/// No Window menu, so Cmd-w reaches the composer instead of closing loft.
fn menu(app: &tauri::AppHandle) -> tauri::Result<tauri::menu::Menu<tauri::Wry>> {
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

pub fn run() {
    let state = AppState {
        path: config::default_path(),
        loaded: RwLock::new(Err("not loaded".into())),
        tokens: Tokens::new(Box::new(auth::Keychain::default())),
        http: reqwest::Client::builder()
            .user_agent(concat!("loft/", env!("CARGO_PKG_VERSION")))
            .https_only(true)
            .build()
            .expect("http client"),
        accounts: Mutex::new(HashMap::new()),
        disk: store::Disk::new(store::Disk::default_root()),
        images: Mutex::new(prefs::Images::load(&prefs::default_path())),
        images_path: prefs::default_path(),
        picked: Mutex::new(Default::default()),
        names: Mutex::new(Default::default()),
    };
    state.load();
    let mut builder = tauri::Builder::default()
        .plugin(tauri_plugin_opener::init())
        .plugin(tauri_plugin_dialog::init())
        .plugin(links_to_browser());
    if let Some(key) = updates::PUBKEY {
        builder = builder
            .plugin(tauri_plugin_updater::Builder::new().pubkey(key).build())
            .on_menu_event(|app, event| {
                let channel = updates::Channel::load(&updates::channel_path());
                let channel = match event.id().as_ref() {
                    "check-updates" => channel,
                    // the menu item has already flipped its tick
                    "beta-channel" => {
                        let new = channel.other();
                        if new.save(&updates::channel_path()).is_err() {
                            return;
                        }
                        new
                    }
                    _ => return,
                };
                tauri::async_runtime::spawn(updates::check(app.clone(), channel, true));
            });
    }
    builder
        .menu(menu)
        .manage(state)
        .setup(|app| {
            tauri::async_runtime::spawn(prefetch(app.handle().clone()));
            if updates::PUBKEY.is_some() {
                let app = app.handle().clone();
                tauri::async_runtime::spawn(async move {
                    tokio::time::sleep(std::time::Duration::from_secs(10)).await;
                    let channel = updates::Channel::load(&updates::channel_path());
                    updates::check(app, channel, false).await;
                });
            }
            Ok(())
        })
        .invoke_handler(tauri::generate_handler![
            app_state,
            reload_config,
            sign_in,
            inbox,
            starred,
            inbox_cached,
            search,
            folded,
            set_folded,
            pick_files,
            save_draft,
            send_draft,
            open_draft,
            modify_labels,
            trash,
            labels,
            create_label,
            label_threads,
            thread,
            images_allowed,
            set_images,
            open_link,
            open_in_gmail,
            open_attachment,
            download_attachments
        ])
        .run(tauri::generate_context!())
        .expect("error while running loft");
}
