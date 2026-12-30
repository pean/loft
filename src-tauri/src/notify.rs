//! New mail notifications. loft has no server to push to it, so while it
//! runs, even with its window closed, it asks Gmail what changed on the same
//! minute as the list does, and tells you about inbox mail that arrived since.

use std::collections::{HashMap, HashSet};
use std::time::Duration;

use tauri::{AppHandle, Manager};
use tauri_plugin_notification::{
    Action, ActionPerformed, ActionType, NotificationExt, PermissionState,
};

use crate::config::Account;
use crate::gmail::ThreadSummary;
use crate::mail;
use crate::snooze;
use crate::state::{AppState, api_problem, token_for};

/// More than this many new conversations in one go become one notification.
const MAX_SEPARATE: usize = 3;

/// A mail's date may differ a little from the clock of the poll that saw it.
const SLACK_MS: i64 = 2 * 60 * 1000;

/// The buttons of a notification about one conversation. The first is what a
/// stray click on the "Options" menu reports on macOS, so it only opens loft.
const ACTIONS: &str = "mail";
const OPEN: &str = "open";
const ARCHIVE: &str = "archive";
const DELETE: &str = "delete";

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

/// Up to [MAX_SEPARATE] conversations get a notification each, with buttons
/// to archive or delete it; more become one.
fn show(app: &AppHandle, fresh: &[&ThreadSummary], accounts: &[Account], back: bool) {
    let single = fresh.len() <= MAX_SEPARATE;
    for (t, (title, body)) in fresh.iter().zip(notes(fresh, accounts, back)) {
        let mut note = app.notification().builder().title(title);
        if !body.is_empty() {
            note = note.body(body);
        }
        if single {
            note = note
                .action_type_id(ACTIONS)
                .extra("account", &t.account)
                .extra("thread", &t.id);
        }
        let _ = note.show();
    }
}

/// What to tell you, as (title, body) pairs. With more than one account, it
/// says which ones the mail came to. `back`: they are snoozed mail whose time
/// has come.
fn notes(fresh: &[&ThreadSummary], accounts: &[Account], back: bool) -> Vec<(String, String)> {
    let name = |t: &ThreadSummary| {
        accounts
            .iter()
            .find(|a| a.email == t.account)
            .map_or(t.account.clone(), |a| a.name.clone())
    };
    let several = accounts.len() > 1;
    if fresh.len() > MAX_SEPARATE {
        let mut names: Vec<String> = Vec::new();
        for n in fresh.iter().map(|t| name(t)).filter(|_| several) {
            if !names.contains(&n) {
                names.push(n);
            }
        }
        let what = if back {
            "back from snooze"
        } else {
            "new mails"
        };
        vec![(format!("{} {what}", fresh.len()), names.join(", "))]
    } else {
        fresh
            .iter()
            .map(|t| {
                let from = if back {
                    format!("Snoozed: {}", t.from)
                } else {
                    t.from.clone()
                };
                let title = if several {
                    format!("{from} · {}", name(t))
                } else {
                    from
                };
                (title, t.subject.clone())
            })
            .collect()
    }
}

/// The conversation a notification was about, from what it carries.
fn target(performed: &ActionPerformed) -> Option<(String, String)> {
    let extra = performed.notification()?.extra();
    let get = |key: &str| extra.get(key)?.as_str().map(str::to_owned);
    Some((get("account")?, get("thread")?))
}

/// A click on a notification or on one of its buttons.
fn performed(app: &AppHandle, performed: &ActionPerformed) {
    let (kind, target) = match performed.action_id() {
        ARCHIVE => (Some(true), target(performed)),
        DELETE => (Some(false), target(performed)),
        _ => (None, None),
    };
    let (Some(archive), Some((account, thread))) = (kind, target) else {
        // Open, or a click on the notification itself.
        if let Some(w) = app.get_webview_window("main") {
            let _ = w.show();
            let _ = w.set_focus();
        }
        return;
    };
    let app = app.clone();
    tauri::async_runtime::spawn(async move {
        let state = app.state::<AppState>();
        // The list shows it gone on its next check; a failure leaves it there.
        let _ = if archive {
            mail::modify(&state, &account, &thread, &[], &["INBOX"]).await
        } else {
            mail::trashed(&state, &account, &thread, false).await
        };
    });
}

/// Polls for the life of the app. The first poll only learns what is there.
pub(crate) async fn watch(app: AppHandle) {
    let register = app.notification().register_action_types(vec![
        ActionType::builder(ACTIONS)
            .actions(vec![
                Action::builder(OPEN, "Open").build(),
                Action::builder(ARCHIVE, "Archive").build(),
                Action::builder(DELETE, "Delete").destructive(true).build(),
            ])
            .build(),
    ]);
    let handler = app.clone();
    let _ = register.and_then(|()| {
        app.notification()
            .on_action(move |p| performed(&handler, p))
    });
    let mut seen: Option<Seen> = None;
    let mut last_poll = now_ms();
    let mut asked = false;
    loop {
        let state = app.state::<AppState>();
        let every = state.snapshot().map_or(60, |(c, _)| c.poll_seconds);
        tokio::time::sleep(Duration::from_secs(every)).await;
        let started = now_ms();
        let back = wake_all(&state).await;
        if !back.is_empty() && !focused(&app) {
            ask_once(&app, &mut asked);
            let accounts = state.snapshot().map_or(vec![], |(c, _)| c.accounts);
            show(&app, &back.iter().collect::<Vec<_>>(), &accounts, true);
        }
        let Ok(inbox) = mail::unified(&state, "INBOX").await else {
            continue;
        };
        let failed: HashSet<String> = inbox.problems().map(|p| p.account.clone()).collect();
        let rows = inbox.threads();
        if let Some(old) = &seen {
            // Asked once, when there is something to be told about.
            let fresh = fresh(old, rows, last_poll);
            if !fresh.is_empty() && !focused(&app) {
                ask_once(&app, &mut asked);
                let accounts = state.snapshot().map_or(vec![], |(c, _)| c.accounts);
                show(&app, &fresh, &accounts, false);
            }
            seen = Some(after_poll(old, rows, &failed));
        } else {
            seen = Some(seen_in(rows));
        }
        last_poll = started;
    }
}

/// Brings back what is snoozed and due, in every signed-in account. One
/// account failing leaves the others to go on, and the next poll tries again.
async fn wake_all(state: &AppState) -> Vec<ThreadSummary> {
    let Ok((config, client)) = state.snapshot() else {
        return vec![];
    };
    let mut back = Vec::new();
    for a in state.signed_in(&config) {
        let Ok(token) = token_for(state, &client, &a.email).await else {
            continue;
        };
        match snooze::wake(state, &a.email, &token).await {
            Ok(rows) => back.extend(rows),
            Err(e) => {
                api_problem(state, &a.email, e);
            }
        }
    }
    back
}

/// Asked once, when there is something to be told about.
fn ask_once(app: &AppHandle, asked: &mut bool) {
    if *asked {
        return;
    }
    *asked = true;
    if matches!(
        app.notification().permission_state(),
        Ok(PermissionState::Prompt)
    ) {
        let _ = app.notification().request_permission();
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
            snoozed: None,
        }
    }

    const NOW: i64 = 10_000_000;

    fn account(email: &str, name: &str) -> Account {
        Account {
            email: email.into(),
            group: "g".into(),
            name: name.into(),
        }
    }

    #[test]
    fn with_several_accounts_a_notification_names_the_one_it_came_to() {
        let mut other = row("t2", NOW, true);
        other.account = "b@x.se".into();
        let mine = row("t1", NOW, true);
        let accounts = [account("a@x.se", "Home"), account("b@x.se", "Work")];
        assert_eq!(
            notes(&[&mine, &other], &accounts, false),
            [
                ("Ann · Home".to_string(), "Hi".to_string()),
                ("Ann · Work".to_string(), "Hi".to_string())
            ]
        );
        assert_eq!(
            notes(&[&mine, &mine, &other, &mine], &accounts, false),
            [("4 new mails".to_string(), "Home, Work".to_string())]
        );
        assert_eq!(notes(&[&mine], &accounts[..1], false)[0].0, "Ann");
    }

    #[test]
    fn an_action_knows_its_conversation() {
        let p: ActionPerformed = serde_json::from_value(serde_json::json!({
            "actionId": "archive",
            "notification": {"id": 1, "extra": {"account": "a@x.se", "thread": "t1"}}
        }))
        .unwrap();
        assert_eq!(target(&p), Some(("a@x.se".into(), "t1".into())));
        let bare: ActionPerformed =
            serde_json::from_value(serde_json::json!({"actionId": "tap"})).unwrap();
        assert_eq!(target(&bare), None);
    }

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
        assert_eq!(notes(&some, &[], false).len(), MAX_SEPARATE);
        let many: Vec<_> = rows.iter().collect();
        assert_eq!(
            notes(&many, &[], false),
            [("5 new mails".to_string(), String::new())]
        );
        assert_eq!(
            notes(&many, &[], true),
            [("5 back from snooze".to_string(), String::new())]
        );
        assert_eq!(notes(&some, &[], true)[0].0, "Snoozed: Ann");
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
