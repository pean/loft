//! New mail notifications. loft has no server to push to it, so while it
//! runs, even with its window closed, it asks Gmail what changed on the same
//! minute as the list does, and tells you about inbox mail that arrived since.

use std::collections::{HashMap, HashSet};
use std::time::Duration;

use tauri::{AppHandle, Manager};
use tauri_plugin_notification::{NotificationExt, PermissionState};

use crate::gmail::ThreadSummary;
use crate::mail;
use crate::state::AppState;

/// More than this many new conversations in one go become one notification.
const MAX_SEPARATE: usize = 3;

/// A mail's date may differ a little from the clock of the poll that saw it.
const SLACK_MS: i64 = 2 * 60 * 1000;

/// What the last poll saw: the date of each conversation in the inbox, by account and id.
pub(crate) type Seen = HashMap<(String, String), i64>;

pub(crate) fn seen_in(rows: &[ThreadSummary]) -> Seen {
    rows.iter()
        .filter(|t| t.inbox)
        .map(|t| ((t.account.clone(), t.id.clone()), t.date))
        .collect()
}

/// The conversations in [rows] to tell you about: unread and in the inbox,
/// with a message that came after the last poll. One you read elsewhere, or
/// archived and brought back, doesn't count.
pub(crate) fn fresh<'a>(
    seen: &Seen,
    rows: &'a [ThreadSummary],
    last_poll_ms: i64,
) -> Vec<&'a ThreadSummary> {
    rows.iter()
        .filter(|t| t.inbox && t.unread && !t.draft)
        .filter(|t| t.date >= last_poll_ms - SLACK_MS)
        .filter(|t| {
            seen.get(&(t.account.clone(), t.id.clone()))
                .is_none_or(|was| t.date > *was)
        })
        .collect()
}

/// Seen, with the rows of accounts that failed this time kept as they were.
fn after_poll(old: &Seen, rows: &[ThreadSummary], failed: &HashSet<String>) -> Seen {
    let mut seen = seen_in(rows);
    for (key, date) in old {
        if failed.contains(&key.0) {
            seen.insert(key.clone(), *date);
        }
    }
    seen
}

fn now_ms() -> i64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map_or(0, |d| d.as_millis() as i64)
}

/// Up to [MAX_SEPARATE] conversations get a notification each; more become one.
fn show(app: &AppHandle, fresh: &[&ThreadSummary]) {
    for (title, body) in notes(fresh) {
        let mut note = app.notification().builder().title(title);
        if !body.is_empty() {
            note = note.body(body);
        }
        let _ = note.show();
    }
}

/// What to tell you, as (title, body) pairs.
fn notes(fresh: &[&ThreadSummary]) -> Vec<(String, String)> {
    if fresh.len() > MAX_SEPARATE {
        vec![(format!("{} new mails", fresh.len()), String::new())]
    } else {
        fresh
            .iter()
            .map(|t| (t.from.clone(), t.subject.clone()))
            .collect()
    }
}

/// Polls for the life of the app. The first poll only learns what is there.
pub(crate) async fn watch(app: AppHandle) {
    let mut seen: Option<Seen> = None;
    let mut last_poll = now_ms();
    let mut asked = false;
    loop {
        let state = app.state::<AppState>();
        let every = state.snapshot().map_or(60, |(c, _)| c.poll_seconds);
        tokio::time::sleep(Duration::from_secs(every)).await;
        let started = now_ms();
        let Ok(inbox) = mail::unified(&state, "INBOX").await else {
            continue;
        };
        let failed: HashSet<String> = inbox.problems().map(|p| p.account.clone()).collect();
        let rows = inbox.threads();
        if let Some(old) = &seen {
            // Asked once, when there is something to be told about.
            let fresh = fresh(old, rows, last_poll);
            if !fresh.is_empty() && !focused(&app) {
                if !asked {
                    asked = true;
                    if matches!(
                        app.notification().permission_state(),
                        Ok(PermissionState::Prompt)
                    ) {
                        let _ = app.notification().request_permission();
                    }
                }
                show(&app, &fresh);
            }
            seen = Some(after_poll(old, rows, &failed));
        } else {
            seen = Some(seen_in(rows));
        }
        last_poll = started;
    }
}

/// You are looking at loft: a notification would only repeat what is on screen.
fn focused(app: &AppHandle) -> bool {
    app.get_webview_window("main")
        .is_some_and(|w| w.is_focused().unwrap_or(false) && w.is_visible().unwrap_or(false))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn row(id: &str, date: i64, unread: bool) -> ThreadSummary {
        ThreadSummary {
            id: id.into(),
            account: "a@x.se".into(),
            from: "Ann".into(),
            from_email: "ann@x.se".into(),
            subject: "Hi".into(),
            snippet: String::new(),
            date,
            count: 1,
            unread,
            starred: false,
            draft: false,
            inbox: true,
        }
    }

    const NOW: i64 = 10_000_000;

    #[test]
    fn a_new_unread_conversation_is_fresh() {
        let rows = [row("t1", NOW, true)];
        assert_eq!(fresh(&Seen::new(), &rows, NOW - 60_000).len(), 1);
    }

    #[test]
    fn read_ones_and_drafts_and_archived_ones_are_not() {
        let mut draft = row("t2", NOW, true);
        draft.draft = true;
        let mut archived = row("t3", NOW, true);
        archived.inbox = false;
        let rows = [row("t1", NOW, false), draft, archived];
        assert!(fresh(&Seen::new(), &rows, NOW - 60_000).is_empty());
    }

    #[test]
    fn a_conversation_seen_before_is_fresh_only_with_a_newer_message() {
        let rows = [row("t1", NOW, true)];
        let seen = seen_in(&rows);
        assert!(fresh(&seen, &rows, NOW - 60_000).is_empty());
        let reply = [row("t1", NOW + 1000, true)];
        assert_eq!(fresh(&seen, &reply, NOW - 60_000).len(), 1);
    }

    #[test]
    fn old_mail_brought_back_is_not_fresh() {
        let rows = [row("t1", NOW - 3_600_000, true)];
        assert!(fresh(&Seen::new(), &rows, NOW - 60_000).is_empty());
    }

    #[test]
    fn a_few_conversations_get_a_notification_each_and_many_get_one() {
        let rows: Vec<_> = (0..5).map(|i| row(&format!("t{i}"), NOW, true)).collect();
        let some: Vec<_> = rows.iter().take(MAX_SEPARATE).collect();
        assert_eq!(notes(&some).len(), MAX_SEPARATE);
        let many: Vec<_> = rows.iter().collect();
        assert_eq!(notes(&many), [("5 new mails".to_string(), String::new())]);
    }

    #[test]
    fn a_failing_account_keeps_what_it_had() {
        let rows = [row("t1", NOW, true)];
        let old = seen_in(&rows);
        let failed = HashSet::from(["a@x.se".to_string()]);
        assert_eq!(after_poll(&old, &[], &failed), old);
        assert!(after_poll(&old, &[], &HashSet::new()).is_empty());
    }
}
