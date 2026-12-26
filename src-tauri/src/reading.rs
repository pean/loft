//! Reading a conversation: bodies, the background prefetch, remote images.

use std::collections::HashMap;
use std::time::Instant;

use tauri::{Manager, State};

use crate::gmail::{self, ApiError};
use crate::state::{AppState, token};
use crate::{message, prefs};

/// Inline images fetched per conversation, at most: each is a Gmail call.
pub(crate) const MAX_INLINE_FETCHES: usize = 12;

/// One conversation with its bodies, for the reader.
#[tauri::command]
pub(crate) async fn thread(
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
        .map_err(|e| state.api_error(&account, e))
}

/// Fetches a conversation with bodies and keeps its messages on disk.
pub(crate) async fn load_thread(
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

/// One inbox conversation fetched every few seconds at most: 120 quota
/// units each, which keeps an account well under Gmail's 6,000 a minute.
pub(crate) const PREFETCH_EVERY: std::time::Duration = std::time::Duration::from_secs(3);
/// How long to rest after Gmail asks loft to slow down.
pub(crate) const PREFETCH_BACKOFF: std::time::Duration = std::time::Duration::from_secs(120);
/// A conversation that failed to load is left alone this long, then tried
/// again: a dropped connection must not leave it uncached until the next launch.
pub(crate) const PREFETCH_RETRY: std::time::Duration = std::time::Duration::from_secs(600);

/// Fills the body cache for inbox conversations in the background, newest
/// first, so opening them is instant.
pub(crate) async fn prefetch(app: tauri::AppHandle) {
    let mut failed: HashMap<String, Instant> = HashMap::new();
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
                failed.insert(format!("{account}/{thread}"), Instant::now());
            }
        }
    }
}

/// The newest inbox conversation, in any signed-in account, whose messages
/// aren't all on disk yet.
pub(crate) async fn next_uncached(
    state: &AppState,
    failed: &HashMap<String, Instant>,
) -> Option<(String, String)> {
    let (config, _) = state.snapshot().ok()?;
    let mut best: Option<(i64, String, String)> = None;
    for a in state.signed_in(&config) {
        let acct = state.account(&a.email);
        let st = acct.lock().await;
        for t in st.threads.values() {
            let msgs: Vec<_> = t.messages.iter().filter(|m| !m.has("DRAFT")).collect();
            if !t.messages.iter().any(|m| m.has("INBOX"))
                || failed
                    .get(&format!("{}/{}", a.email, t.id))
                    .is_some_and(|at| at.elapsed() < PREFETCH_RETRY)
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
pub(crate) async fn cached_thread(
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
pub(crate) fn images_allowed(state: State<'_, AppState>) -> Vec<String> {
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
pub(crate) fn folded(state: State<'_, AppState>) -> Vec<String> {
    prefs::load_folded(&prefs::folded_path(&state.images_path))
}

#[tauri::command]
pub(crate) fn set_folded(state: State<'_, AppState>, keys: Vec<String>) -> Result<(), String> {
    if keys.len() > 200 || keys.iter().any(|k| k.len() > 300) {
        return Err("too many folded sections".into());
    }
    prefs::save_folded(&prefs::folded_path(&state.images_path), &keys)
}

#[tauri::command]
pub(crate) fn set_images(
    state: State<'_, AppState>,
    sender: String,
    on: bool,
) -> Result<Vec<String>, String> {
    let mut images = state.images.lock().unwrap();
    images.set(&sender, on);
    images.save(&state.images_path)?;
    Ok(images.allowed.iter().cloned().collect())
}
