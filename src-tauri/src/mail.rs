//! The lists: inbox, starred, labels, search, and changing conversations.

use serde::Serialize;
use tauri::State;

use crate::gmail::{self, ApiError, ThreadSummary};
use crate::snooze;
use crate::state::{AppState, Problem, api_problem, token, token_for};
use crate::store;

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct Inbox {
    threads: Vec<ThreadSummary>,
    problems: Vec<Problem>,
}

impl Inbox {
    pub(crate) fn threads(&self) -> &[ThreadSummary] {
        &self.threads
    }

    pub(crate) fn problems(&self) -> impl Iterator<Item = &Problem> {
        self.problems.iter()
    }

    /// What each account answered, newest first. One failing account
    /// leaves a problem beside the others' rows.
    fn merged(results: Vec<Result<Vec<ThreadSummary>, Problem>>) -> Inbox {
        let mut threads = Vec::new();
        let mut problems = Vec::new();
        for r in results {
            match r {
                Ok(t) => threads.extend(t),
                Err(p) => problems.push(p),
            }
        }
        Inbox {
            threads: gmail::merge(threads),
            problems,
        }
    }
}

/// The unified inbox: every signed-in account, fetched in parallel, merged by date.
/// One account failing doesn't hide the others.
#[tauri::command]
pub(crate) async fn inbox(state: State<'_, AppState>) -> Result<Inbox, String> {
    unified(&state, "INBOX").await
}

/// Starred conversations of every signed-in account.
#[tauri::command]
pub(crate) async fn starred(state: State<'_, AppState>) -> Result<Inbox, String> {
    unified(&state, "STARRED").await
}

pub(crate) async fn unified(state: &AppState, label: &str) -> Result<Inbox, String> {
    let (config, client) = state.snapshot()?;
    let fetches = state.signed_in(&config).map(|a| {
        let client = &client;
        async move {
            let token = token_for(state, client, &a.email).await?;
            rows(state, &a.email, &token, label)
                .await
                .map_err(|e| api_problem(state, &a.email, e))
        }
    });
    Ok(Inbox::merged(futures::future::join_all(fetches).await))
}

/// Syncs an account, then gives the rows of one label.
pub(crate) async fn rows(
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

pub(crate) async fn modify(
    state: &AppState,
    account: &str,
    thread: &str,
    add: &[&str],
    remove: &[&str],
) -> Result<(), String> {
    let token = token(state, account).await?;
    gmail::modify(&state.http, &token, thread, add, remove)
        .await
        .map_err(|e| state.api_error(account, e))
}

/// Adds and removes labels on a thread: archive, star, unread, move.
#[tauri::command]
pub(crate) async fn modify_labels(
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
pub(crate) async fn trash(
    state: State<'_, AppState>,
    account: String,
    thread: String,
    back: bool,
) -> Result<(), String> {
    trashed(&state, &account, &thread, back).await
}

pub(crate) async fn trashed(
    state: &AppState,
    account: &str,
    thread: &str,
    back: bool,
) -> Result<(), String> {
    let token = token(state, account).await?;
    gmail::trash(&state.http, &token, thread, back)
        .await
        .map_err(|e| state.api_error(account, e))
}

#[tauri::command]
pub(crate) async fn labels(
    state: State<'_, AppState>,
    account: String,
) -> Result<Vec<gmail::Label>, String> {
    let token = token(&state, &account).await?;
    gmail::labels(&state.http, &token)
        .await
        // snooze labels are loft's own: they never show as places to go or move to
        .map(|all| {
            all.into_iter()
                .filter(|l| !snooze::is_snooze(&l.name))
                .collect()
        })
        .map_err(|e| state.api_error(&account, e))
}

#[tauri::command]
pub(crate) async fn create_label(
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
        .map_err(|e| state.api_error(&account, e))
}

/// Longest search loft sends to Gmail.
pub(crate) const MAX_QUERY: usize = 500;

/// Gmail search, in one account or in all signed-in ones.
#[tauri::command]
pub(crate) async fn search(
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
    let fetches = state
        .signed_in(&config)
        .filter(|a| account.as_deref().is_none_or(|x| x == a.email))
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
    Ok(Inbox::merged(futures::future::join_all(fetches).await))
}

/// loft's name for archived mail, which has no label in Gmail.
pub(crate) const ARCHIVE: &str = "ARCHIVE";

/// One account's conversations with a label, or its archive.
#[tauri::command]
pub(crate) async fn label_threads(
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
    found.map_err(|e| state.api_error(&account, e))
}

/// The inbox as last saved on disk, with no Gmail calls: shown at launch
/// while the first sync runs.
#[tauri::command]
pub(crate) async fn inbox_cached(state: State<'_, AppState>) -> Result<Inbox, String> {
    let (config, _) = state.snapshot()?;
    let mut threads = Vec::new();
    for a in state.signed_in(&config) {
        // Never wait for a sync that holds the account: that is the
        // network, and this exists to be instant. Read the file instead.
        let acct = state.account(&a.email);
        let rows = match acct.try_lock() {
            Ok(st) => st.rows(&a.email, "INBOX"),
            Err(_) => state.disk.load_state(&a.email).rows(&a.email, "INBOX"),
        };
        threads.extend(rows);
    }
    Ok(Inbox {
        threads: gmail::merge(threads),
        problems: vec![],
    })
}
