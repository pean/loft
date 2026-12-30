//! Snooze. loft has no server, so a snoozed conversation is kept in Gmail
//! itself: it loses INBOX and gets a label of your own that says when it
//! comes back, `loft/snoozed/2027-01-02T08:00` (local time). Every loft
//! client, on every poll, brings back what is due, so the phone and the Mac
//! agree without talking to each other. Bringing back is idempotent: a second
//! client that gets there later finds nothing to do.

use chrono::{Local, NaiveDateTime};
use tauri::State;

use crate::gmail::{self, ApiError, Label, Snoozed, Thread, ThreadSummary};
use crate::state::{AppState, api_problem, token, token_for};
use crate::store;

/// Every snooze label starts with this, so that they sort together in Gmail.
pub(crate) const PREFIX: &str = "loft/snoozed/";
const FORMAT: &str = "%Y-%m-%dT%H:%M";

/// Is this one of loft's snooze labels? They stay out of loft's own label lists.
pub(crate) fn is_snooze(name: &str) -> bool {
    name.starts_with(PREFIX)
}

/// The moment a snooze label says, in local time.
pub(crate) fn until(name: &str) -> Option<NaiveDateTime> {
    NaiveDateTime::parse_from_str(name.strip_prefix(PREFIX)?, FORMAT).ok()
}

/// The label name for a moment given as `YYYY-MM-DDTHH:MM`. Anything else is
/// refused, so a label can't be made up of whatever the window sends.
pub(crate) fn label_name(moment: &str) -> Result<String, String> {
    let at = NaiveDateTime::parse_from_str(moment, FORMAT)
        .map_err(|_| "a snooze time looks like 2027-01-02T08:00".to_string())?;
    Ok(format!("{PREFIX}{}", at.format(FORMAT)))
}

fn now() -> NaiveDateTime {
    Local::now().naive_local()
}

/// The label that snoozes to `moment`, made when it isn't there yet.
#[tauri::command]
pub(crate) async fn snooze_label(
    state: State<'_, AppState>,
    account: String,
    moment: String,
) -> Result<Label, String> {
    let name = label_name(&moment)?;
    let token = token(&state, &account).await?;
    let found = async {
        let all = gmail::labels(&state.http, &token).await?;
        match all.into_iter().find(|l| l.name == name) {
            Some(l) => Ok(l),
            None => gmail::create_label(&state.http, &token, &name).await,
        }
    };
    found.await.map_err(|e| state.api_error(&account, e))
}

/// The snooze labels among an account's labels, soonest first.
fn snooze_labels(all: Vec<Label>) -> Vec<(Label, NaiveDateTime)> {
    let mut out: Vec<_> = all
        .into_iter()
        .filter_map(|l| until(&l.name).map(|at| (l, at)))
        .collect();
    out.sort_by_key(|(_, at)| *at);
    out
}

/// Everything snoozed in one account, soonest first.
async fn snoozed_rows(
    state: &AppState,
    account: &str,
    token: &str,
) -> Result<Vec<ThreadSummary>, ApiError> {
    let labels = snooze_labels(gmail::labels(&state.http, token).await?);
    let acct = state.account(account);
    let mut st = acct.lock().await;
    let mut rows = Vec::new();
    for (label, at) in labels {
        for t in store::labeled(&state.http, token, &mut st, &label.id).await? {
            // in the trash, or already back in the inbox: nothing to see here
            if t.messages.iter().any(|m| m.has("TRASH") || m.has("SPAM")) {
                continue;
            }
            if let Some(mut row) = gmail::summarize(account, &t) {
                row.snoozed = Some(Snoozed {
                    label: label.id.clone(),
                    until: at.format(FORMAT).to_string(),
                });
                rows.push(row);
            }
        }
    }
    rows.sort_by(|a, b| {
        let at = |r: &ThreadSummary| r.snoozed.as_ref().map(|s| s.until.clone());
        at(a).cmp(&at(b)).then(b.date.cmp(&a.date))
    });
    Ok(rows)
}

#[derive(serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct SnoozedBox {
    threads: Vec<ThreadSummary>,
    problems: Vec<crate::state::Problem>,
}

/// Snoozed conversations of every signed-in account, soonest first.
#[tauri::command]
pub(crate) async fn snoozed(state: State<'_, AppState>) -> Result<SnoozedBox, String> {
    let (config, client) = state.snapshot()?;
    let state = &*state;
    let fetches = state.signed_in(&config).map(|a| {
        let client = &client;
        async move {
            let token = token_for(state, client, &a.email).await?;
            snoozed_rows(state, &a.email, &token)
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
    threads.sort_by(|a, b| {
        let at = |r: &ThreadSummary| r.snoozed.as_ref().map(|s| s.until.clone());
        at(a).cmp(&at(b)).then(b.date.cmp(&a.date))
    });
    Ok(SnoozedBox { threads, problems })
}

/// Whether to bring a snoozed conversation back: not when it is in the trash
/// or spam, nor when it is in the inbox already (you moved it yourself).
fn comes_back(t: &Thread) -> bool {
    !t.messages
        .iter()
        .any(|m| m.has("TRASH") || m.has("SPAM") || m.has("INBOX"))
}

/// Brings back an account's conversations whose time has come: they get the
/// inbox and unread again, and lose the label. Returns what came back, for a
/// notification. A label with nothing left on it is deleted.
pub(crate) async fn wake(
    state: &AppState,
    account: &str,
    token: &str,
) -> Result<Vec<ThreadSummary>, ApiError> {
    wake_at(state, account, token, now()).await
}

async fn wake_at(
    state: &AppState,
    account: &str,
    token: &str,
    at: NaiveDateTime,
) -> Result<Vec<ThreadSummary>, ApiError> {
    let due: Vec<Label> = snooze_labels(gmail::labels(&state.http, token).await?)
        .into_iter()
        .filter(|(_, when)| *when <= at)
        .map(|(l, _)| l)
        .collect();
    let mut back = Vec::new();
    for label in due {
        let refs = gmail::thread_refs(&state.http, token, &label.id).await?;
        for r in &refs {
            let t = match gmail::thread_meta(&state.http, token, &r.id).await {
                Ok(t) => t,
                Err(ApiError::NotFound) => continue,
                Err(e) => return Err(e),
            };
            if comes_back(&t) {
                gmail::modify(
                    &state.http,
                    token,
                    &t.id,
                    &["INBOX", "UNREAD"],
                    &[&label.id],
                )
                .await?;
                if let Some(mut row) = gmail::summarize(account, &t) {
                    row.inbox = true;
                    row.unread = true;
                    back.push(row);
                }
            } else {
                gmail::modify(&state.http, token, &t.id, &[], &[&label.id]).await?;
            }
        }
        // a full page may have more behind it: the label stays for the next poll
        if refs.len() < gmail::PAGE {
            match gmail::delete_label(&state.http, token, &label.id).await {
                Ok(()) | Err(ApiError::NotFound) => {}
                Err(e) => return Err(e),
            }
        }
    }
    Ok(back)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn thread(labels: &[&[&str]]) -> Thread {
        Thread {
            id: "t".into(),
            history_id: String::new(),
            messages: labels
                .iter()
                .map(|l| gmail::Message {
                    id: "m".into(),
                    label_ids: l.iter().map(|s| s.to_string()).collect(),
                    snippet: String::new(),
                    internal_date: None,
                    payload: None,
                })
                .collect(),
        }
    }

    #[test]
    fn a_label_name_holds_the_time() {
        let name = label_name("2027-01-02T08:00").unwrap();
        assert_eq!(name, "loft/snoozed/2027-01-02T08:00");
        assert!(is_snooze(&name));
        let at = until(&name).unwrap();
        assert_eq!(at.format(FORMAT).to_string(), "2027-01-02T08:00");
    }

    #[test]
    fn anything_else_is_not_a_snooze_time() {
        assert!(label_name("tomorrow").is_err());
        assert!(label_name("2027-01-02T08:00/../x").is_err());
        assert!(label_name("2027-13-02T08:00").is_err());
        assert!(until("loft/snoozed/soon").is_none());
        assert!(until("Receipts").is_none());
    }

    #[test]
    fn snooze_labels_come_soonest_first_and_others_are_left_out() {
        let l = |id: &str, name: &str| Label {
            id: id.into(),
            name: name.into(),
        };
        let got = snooze_labels(vec![
            l("L1", "loft/snoozed/2027-01-09T08:00"),
            l("L2", "Receipts"),
            l("L3", "loft/snoozed/2027-01-02T08:00"),
        ]);
        let ids: Vec<_> = got.iter().map(|(l, _)| l.id.as_str()).collect();
        assert_eq!(ids, ["L3", "L1"]);
    }

    #[test]
    fn only_mail_that_is_out_of_the_way_comes_back() {
        assert!(comes_back(&thread(&[&["Label_1"], &["Label_1", "UNREAD"]])));
        assert!(!comes_back(&thread(&[&["Label_1", "INBOX"]])));
        assert!(!comes_back(&thread(&[&["Label_1", "TRASH"]])));
        assert!(!comes_back(&thread(&[&["Label_1", "SPAM"]])));
    }
}
