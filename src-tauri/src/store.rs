//! What loft keeps on disk, per account, in
//! `~/Library/Caches/io.github.pean.loft/<account>/`:
//!
//! - `state.json`: thread metadata (senders, subjects, labels, never
//!   bodies) and the Gmail historyId it is current to. Polling asks Gmail
//!   only what changed since then.
//! - `bodies/v2/<message id>.json`: messages as the reader shows them. A sent
//!   message never changes, so each is fetched once. Drafts aren't kept.
//!
//! Folders are created private to you (0700). Removing an account from the
//! config deletes its folder.

use std::collections::{HashMap, HashSet};
use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};

use crate::gmail::{self, ApiError, HistoryRecord, Message, Thread, ThreadSummary};
use crate::message::MessageView;

#[derive(Debug, Default, Serialize, Deserialize)]
pub struct AccountState {
    /// Where history continues from; None until the first full load.
    pub history_id: Option<String>,
    pub threads: HashMap<String, Thread>,
    /// Labels listed in full this session (the inbox always is).
    #[serde(skip)]
    pub listed: HashSet<String>,
    /// Threads found by search this session. Kept apart from `threads`,
    /// which history keeps current only for the labels loft lists.
    #[serde(skip)]
    pub found: HashMap<String, Thread>,
}

/// What history says loft must fetch.
#[derive(Debug, Default, PartialEq)]
pub struct Needs {
    /// New messages in threads loft knows: (thread, message).
    pub messages: Vec<(String, String)>,
    /// Threads loft doesn't know that now matter.
    pub threads: HashSet<String>,
}

impl AccountState {
    /// The labels whose threads loft follows.
    pub fn wanted(&self) -> HashSet<String> {
        let mut w = self.listed.clone();
        w.insert("INBOX".into());
        w
    }

    /// Rows of the threads with `label`, newest first. Trashed messages keep
    /// their labels but show only in the trash.
    pub fn rows(&self, account: &str, label: &str) -> Vec<ThreadSummary> {
        let rows = self
            .threads
            .values()
            .filter(|t| {
                t.messages
                    .iter()
                    .any(|m| m.has(label) && (label == "TRASH" || !m.has("TRASH")))
            })
            .filter_map(|t| gmail::summarize(account, t))
            .collect();
        gmail::merge(rows)
    }

    fn message_mut(&mut self, thread: &str, id: &str) -> Option<&mut Message> {
        self.threads
            .get_mut(thread)?
            .messages
            .iter_mut()
            .find(|m| m.id == id)
    }

    /// Applies history to the known threads; returns what must be fetched.
    pub fn apply(&mut self, records: &[HistoryRecord]) -> Needs {
        let wanted = self.wanted();
        let matters = |labels: &[String]| labels.iter().any(|l| wanted.contains(l));
        let mut needs = Needs::default();
        for r in records {
            for c in &r.messages_added {
                let m = &c.message;
                let known_thread = self.threads.contains_key(&m.thread_id);
                if let Some(msg) = self.message_mut(&m.thread_id, &m.id) {
                    msg.label_ids = m.label_ids.clone();
                } else if known_thread {
                    needs.messages.push((m.thread_id.clone(), m.id.clone()));
                } else if matters(&m.label_ids) {
                    needs.threads.insert(m.thread_id.clone());
                }
                self.touch(&m.thread_id);
            }
            for c in &r.messages_deleted {
                let m = &c.message;
                if let Some(t) = self.threads.get_mut(&m.thread_id) {
                    t.messages.retain(|x| x.id != m.id);
                    if t.messages.is_empty() {
                        self.threads.remove(&m.thread_id);
                    }
                }
                needs.messages.retain(|(_, id)| id != &m.id);
                self.touch(&m.thread_id);
            }
            for (changes, add) in [(&r.labels_added, true), (&r.labels_removed, false)] {
                for c in changes {
                    let m = &c.message;
                    if let Some(msg) = self.message_mut(&m.thread_id, &m.id) {
                        if add {
                            for l in &c.label_ids {
                                if !msg.label_ids.contains(l) {
                                    msg.label_ids.push(l.clone());
                                }
                            }
                        } else {
                            msg.label_ids.retain(|l| !c.label_ids.contains(l));
                        }
                    } else if add
                        && !self.threads.contains_key(&m.thread_id)
                        && matters(&c.label_ids)
                    {
                        // an old conversation back in the inbox, say
                        needs.threads.insert(m.thread_id.clone());
                    }
                    self.touch(&m.thread_id);
                }
            }
        }
        needs
    }

    /// Marks a thread as changed since its historyId.
    fn touch(&mut self, thread: &str) {
        if let Some(t) = self.threads.get_mut(thread) {
            t.history_id.clear();
        }
    }

    pub fn insert_message(&mut self, thread: &str, m: Message) {
        if let Some(t) = self.threads.get_mut(thread) {
            t.messages.retain(|x| x.id != m.id);
            t.messages.push(m);
            t.messages.sort_by_key(|x| x.date());
        }
    }
}

/// Brings an account's state up to date: history when it can, a fresh load
/// of the followed labels when it must.
pub async fn sync(
    http: &reqwest::Client,
    token: &str,
    st: &mut AccountState,
) -> Result<(), ApiError> {
    if let Some(start) = st.history_id.clone() {
        match gmail::history(http, token, &start).await {
            Ok((records, next)) => {
                let needs = st.apply(&records);
                fetch(http, token, st, needs).await?;
                st.history_id = Some(next);
                return Ok(());
            }
            Err(ApiError::NotFound) => {} // too old: load afresh
            Err(e) => return Err(e),
        }
    }
    // Take the historyId first, so nothing between it and the lists is missed.
    let profile = gmail::profile(http, token).await?;
    let mut fresh: HashMap<String, Thread> = HashMap::new();
    for label in st.wanted() {
        load_label(http, token, st, &label, &mut fresh).await?;
    }
    st.threads = fresh;
    st.history_id = Some(profile.history_id);
    Ok(())
}

/// The first view of a label this session: learn its newest threads.
pub async fn list_label(
    http: &reqwest::Client,
    token: &str,
    st: &mut AccountState,
    label: &str,
) -> Result<(), ApiError> {
    let mut fresh = HashMap::new();
    load_label(http, token, st, label, &mut fresh).await?;
    st.threads.extend(fresh);
    st.listed.insert(label.to_string());
    Ok(())
}

/// Threads matching a Gmail search. Known threads that haven't changed
/// cost nothing beyond the search itself.
pub async fn search(
    http: &reqwest::Client,
    token: &str,
    st: &mut AccountState,
    account: &str,
    query: &str,
) -> Result<Vec<ThreadSummary>, ApiError> {
    let found = find(http, token, st, query, gmail::SEARCH_PAGE).await?;
    let rows = found
        .iter()
        .filter_map(|t| gmail::summarize(account, t))
        .collect();
    Ok(gmail::merge(rows))
}

/// The newest conversations with a label, whether or not loft follows it.
/// Known threads that haven't changed cost nothing beyond the list.
pub async fn labeled(
    http: &reqwest::Client,
    token: &str,
    st: &mut AccountState,
    label: &str,
) -> Result<Vec<Thread>, ApiError> {
    let refs = gmail::thread_refs(http, token, label).await?;
    track(http, token, st, refs).await
}

/// The newest archived conversations. The search matches single messages, so
/// one that came back to the inbox with a new message is left out here.
pub async fn archive(
    http: &reqwest::Client,
    token: &str,
    st: &mut AccountState,
    account: &str,
) -> Result<Vec<ThreadSummary>, ApiError> {
    let found = find(http, token, st, gmail::ARCHIVE_QUERY, gmail::PAGE).await?;
    Ok(archived_rows(account, &found))
}

fn archived_rows(account: &str, threads: &[Thread]) -> Vec<ThreadSummary> {
    let rows = threads
        .iter()
        .filter(|t| !t.messages.iter().any(|m| m.has("INBOX")))
        .filter_map(|t| gmail::summarize(account, t))
        .collect();
    gmail::merge(rows)
}

async fn find(
    http: &reqwest::Client,
    token: &str,
    st: &mut AccountState,
    query: &str,
    limit: usize,
) -> Result<Vec<Thread>, ApiError> {
    let refs = gmail::search_refs(http, token, query, limit).await?;
    track(http, token, st, refs).await
}

/// The threads of `refs`, fetching those whose historyId loft doesn't have.
async fn track(
    http: &reqwest::Client,
    token: &str,
    st: &mut AccountState,
    refs: Vec<gmail::ThreadRef>,
) -> Result<Vec<Thread>, ApiError> {
    let mut missing = Vec::new();
    for r in &refs {
        let known = st.threads.get(&r.id).or_else(|| st.found.get(&r.id));
        if known.is_none_or(|t| t.history_id != r.history_id) {
            missing.push(r.id.clone());
        }
    }
    for t in gmail::threads_meta(http, token, missing).await? {
        st.found.insert(t.id.clone(), t);
    }
    Ok(refs
        .iter()
        .filter_map(|r| match st.found.get(&r.id) {
            Some(t) if t.history_id == r.history_id => Some(t),
            _ => st.threads.get(&r.id).or_else(|| st.found.get(&r.id)),
        })
        .cloned()
        .collect())
}

/// Puts the label's newest threads into `into`, fetching only those whose
/// historyId differs from what loft has.
async fn load_label(
    http: &reqwest::Client,
    token: &str,
    st: &AccountState,
    label: &str,
    into: &mut HashMap<String, Thread>,
) -> Result<(), ApiError> {
    let refs = gmail::thread_refs(http, token, label).await?;
    let mut missing = Vec::new();
    for r in refs {
        match st.threads.get(&r.id) {
            Some(t) if t.history_id == r.history_id => {
                into.insert(r.id.clone(), t.clone());
            }
            _ if into.contains_key(&r.id) => {}
            _ => missing.push(r.id),
        }
    }
    for t in gmail::threads_meta(http, token, missing).await? {
        into.insert(t.id.clone(), t);
    }
    Ok(())
}

async fn fetch(
    http: &reqwest::Client,
    token: &str,
    st: &mut AccountState,
    needs: Needs,
) -> Result<(), ApiError> {
    for t in gmail::threads_meta(http, token, needs.threads.into_iter().collect()).await? {
        st.threads.insert(t.id.clone(), t);
    }
    for (thread, id) in needs.messages {
        match gmail::message_meta(http, token, &id).await {
            Ok(m) => st.insert_message(&thread, m),
            Err(ApiError::NotFound) => {}
            Err(e) => return Err(e),
        }
    }
    Ok(())
}

/// Bodies, by format: a new version leaves old files to be fetched afresh.
/// v3: messages carry Gmail's sender check.
const BODIES: &str = "bodies/v3";

/// The cache folders.
#[derive(Clone)]
pub struct Disk {
    root: PathBuf,
}

impl Disk {
    pub fn new(root: PathBuf) -> Disk {
        Disk { root }
    }

    pub fn default_root() -> PathBuf {
        dirs::cache_dir()
            .unwrap_or_else(std::env::temp_dir)
            .join("io.github.pean.loft")
    }

    fn account_dir(&self, account: &str) -> PathBuf {
        // config emails only reach here; keep the name a plain folder anyway
        self.root.join(crate::message::safe_filename(account))
    }

    pub fn load_state(&self, account: &str) -> AccountState {
        std::fs::read_to_string(self.account_dir(account).join("state.json"))
            .ok()
            .and_then(|t| serde_json::from_str(&t).ok())
            .unwrap_or_default()
    }

    pub fn save_state(&self, account: &str, st: &AccountState) -> Result<(), String> {
        let text = serde_json::to_string(st).map_err(|e| e.to_string())?;
        let dir = self.account_dir(account);
        write_private(&dir, &dir.join("state.json"), text.as_bytes())
    }

    pub fn body(&self, account: &str, message: &str) -> Option<MessageView> {
        if !gmail::is_id(message) {
            return None;
        }
        let path = self
            .account_dir(account)
            .join(BODIES)
            .join(format!("{message}.json"));
        serde_json::from_str(&std::fs::read_to_string(path).ok()?).ok()
    }

    pub fn has_body(&self, account: &str, message: &str) -> bool {
        gmail::is_id(message)
            && self
                .account_dir(account)
                .join(BODIES)
                .join(format!("{message}.json"))
                .exists()
    }

    pub fn save_body(&self, account: &str, m: &MessageView) -> Result<(), String> {
        if !gmail::is_id(&m.id) {
            return Err("not a Gmail message id".into());
        }
        let dir = self.account_dir(account);
        let path = dir.join(BODIES).join(format!("{}.json", m.id));
        let text = serde_json::to_string(m).map_err(|e| e.to_string())?;
        write_private(&dir, &path, text.as_bytes())
    }

    /// Deletes everything kept for an account.
    pub fn forget(&self, account: &str) {
        let _ = std::fs::remove_dir_all(self.account_dir(account));
    }
}

/// Writes through a temporary file, in folders only you can open: the
/// file's own and every one above it up to the account folder, no further.
fn write_private(account_dir: &Path, path: &Path, bytes: &[u8]) -> Result<(), String> {
    let dir = path.parent().ok_or("no folder")?;
    std::fs::create_dir_all(dir).map_err(|e| e.to_string())?;
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        for d in dir.ancestors().take_while(|d| d.starts_with(account_dir)) {
            let _ = std::fs::set_permissions(d, std::fs::Permissions::from_mode(0o700));
        }
    }
    let tmp = path.with_extension("tmp");
    std::fs::write(&tmp, bytes).map_err(|e| e.to_string())?;
    std::fs::rename(&tmp, path).map_err(|e| e.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::gmail::{HistoryChange, HistoryMessage, Payload};

    fn msg(id: &str, labels: &[&str], date: i64) -> Message {
        Message {
            id: id.into(),
            label_ids: labels.iter().map(|s| s.to_string()).collect(),
            snippet: format!("snippet {id}"),
            internal_date: Some(date.to_string()),
            payload: Some(Payload { headers: vec![] }),
        }
    }

    fn state() -> AccountState {
        let mut st = AccountState::default();
        st.threads.insert(
            "t1".into(),
            Thread {
                id: "t1".into(),
                history_id: "100".into(),
                messages: vec![msg("m1", &["INBOX", "UNREAD"], 1)],
            },
        );
        st
    }

    fn change(thread: &str, id: &str, msg_labels: &[&str], labels: &[&str]) -> HistoryChange {
        HistoryChange {
            message: HistoryMessage {
                id: id.into(),
                thread_id: thread.into(),
                label_ids: msg_labels.iter().map(|s| s.to_string()).collect(),
            },
            label_ids: labels.iter().map(|s| s.to_string()).collect(),
        }
    }

    #[test]
    fn label_changes_update_known_messages_without_fetching() {
        let mut st = state();
        let needs = st.apply(&[HistoryRecord {
            labels_removed: vec![change("t1", "m1", &[], &["INBOX", "UNREAD"])],
            ..Default::default()
        }]);
        assert_eq!(needs, Needs::default());
        assert!(st.rows("a", "INBOX").is_empty());
        assert_eq!(st.threads["t1"].history_id, "");
    }

    #[test]
    fn trashed_mail_shows_only_in_the_trash() {
        let mut st = state();
        st.threads.get_mut("t1").unwrap().messages[0].label_ids =
            vec!["STARRED".into(), "TRASH".into()];
        assert!(st.rows("a", "STARRED").is_empty());
        assert_eq!(st.rows("a", "TRASH").len(), 1);
    }

    #[test]
    fn archive_leaves_out_what_is_back_in_the_inbox() {
        let thread = |id: &str, second: &[&str]| Thread {
            id: id.into(),
            history_id: "1".into(),
            messages: vec![msg("m1", &[], 1), msg("m2", second, 2)],
        };
        let rows = archived_rows("a", &[thread("t1", &["INBOX"]), thread("t2", &["SENT"])]);
        assert_eq!(
            rows.iter().map(|r| r.id.as_str()).collect::<Vec<_>>(),
            ["t2"]
        );
    }

    #[test]
    fn new_mail_asks_for_what_loft_lacks() {
        let mut st = state();
        let needs = st.apply(&[HistoryRecord {
            messages_added: vec![
                change("t1", "m2", &["INBOX"], &[]),
                change("t2", "m3", &["INBOX", "UNREAD"], &[]),
                change("t3", "m4", &["SENT"], &[]),
            ],
            ..Default::default()
        }]);
        assert_eq!(needs.messages, vec![("t1".to_string(), "m2".to_string())]);
        assert_eq!(needs.threads, HashSet::from(["t2".to_string()]));
    }

    #[test]
    fn deleted_messages_leave_and_empty_threads_go() {
        let mut st = state();
        st.apply(&[HistoryRecord {
            messages_deleted: vec![change("t1", "m1", &[], &[])],
            ..Default::default()
        }]);
        assert!(st.threads.is_empty());
    }

    #[test]
    fn keeps_state_and_bodies_on_disk() {
        let root = std::env::temp_dir().join(format!("loft-store-{}", std::process::id()));
        let disk = Disk::new(root.clone());
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            std::fs::create_dir_all(&root).unwrap();
            std::fs::set_permissions(&root, std::fs::Permissions::from_mode(0o755)).unwrap();
        }
        let mut st = state();
        st.history_id = Some("123".into());
        disk.save_state("me@x.se", &st).unwrap();
        let back = disk.load_state("me@x.se");
        assert_eq!(back.history_id.as_deref(), Some("123"));
        assert_eq!(back.rows("me@x.se", "INBOX").len(), 1);

        let view = MessageView {
            id: "abc123".into(),
            from: "Anna".into(),
            from_email: "anna@x.se".into(),
            to: "me".into(),
            cc: String::new(),
            date: 1,
            snippet: "hi".into(),
            unread: false,
            text: Some("hi".into()),
            html: None,
            attachments: vec![],
            auth_warning: None,
            reply: Default::default(),
            inline: vec![],
        };
        disk.save_body("me@x.se", &view).unwrap();
        assert_eq!(
            disk.body("me@x.se", "abc123").unwrap().text.as_deref(),
            Some("hi")
        );
        assert!(disk.body("me@x.se", "../state").is_none());
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let mode = std::fs::metadata(root.join("me@x.se"))
                .unwrap()
                .permissions()
                .mode();
            assert_eq!(mode & 0o777, 0o700);
            // only the account's own folders are locked down, never the ones above
            let above = std::fs::metadata(&root).unwrap().permissions().mode();
            assert_eq!(above & 0o777, 0o755);
        }
        disk.forget("me@x.se");
        assert!(disk.body("me@x.se", "abc123").is_none());
        std::fs::remove_dir_all(root).unwrap();
    }
}
