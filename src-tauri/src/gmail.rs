//! The few Gmail API calls loft needs, and the mapping from Gmail's thread
//! JSON to the rows the list shows.

use futures::stream::{self, StreamExt};
use serde::{Deserialize, Serialize};

const API: &str = "https://gmail.googleapis.com/gmail/v1/users/me";
/// Conversations fetched per account for the inbox.
pub const PAGE: usize = 50;
/// Parallel thread fetches per account. Kept low: Gmail allows each account
/// 6,000 quota units a minute, and threads.get costs 40.
const CONCURRENCY: usize = 4;

#[derive(Debug, Clone, Serialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct ThreadSummary {
    pub id: String,
    pub account: String,
    pub from: String,
    /// Who started the conversation, lowercased; empty when it was me.
    pub from_email: String,
    pub subject: String,
    pub snippet: String,
    /// Newest message, milliseconds since the epoch.
    pub date: i64,
    pub count: usize,
    pub unread: bool,
    pub starred: bool,
    pub draft: bool,
    /// Some message is still in the inbox.
    pub inbox: bool,
}

/// A thread's metadata: what the list needs, never bodies. Kept on disk by
/// the store.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Thread {
    pub id: String,
    /// Empty once loft has changed the thread from history: unknown.
    #[serde(default)]
    pub history_id: String,
    #[serde(default)]
    pub messages: Vec<Message>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Message {
    #[serde(default)]
    pub id: String,
    #[serde(default)]
    pub label_ids: Vec<String>,
    #[serde(default)]
    pub snippet: String,
    #[serde(default)]
    pub internal_date: Option<String>,
    pub payload: Option<Payload>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Payload {
    #[serde(default)]
    pub headers: Vec<Header>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Header {
    pub name: String,
    pub value: String,
}

impl Message {
    fn header(&self, name: &str) -> Option<&str> {
        self.payload
            .as_ref()?
            .headers
            .iter()
            .find(|h| h.name.eq_ignore_ascii_case(name))
            .map(|h| h.value.as_str())
    }
    pub fn has(&self, label: &str) -> bool {
        self.label_ids.iter().any(|l| l == label)
    }
    pub fn date(&self) -> i64 {
        self.internal_date
            .as_deref()
            .and_then(|d| d.parse().ok())
            .unwrap_or(0)
    }
}

/// `"Anna Lind" <anna@x.se>` → `Anna Lind`; a bare address stays as is.
pub fn display_name(from: &str) -> String {
    let from = from.trim();
    if let Some((name, _)) = from.split_once('<') {
        let name = name.trim().trim_matches('"').trim();
        if !name.is_empty() {
            return name.to_string();
        }
    }
    from.trim_matches(|c| c == '<' || c == '>').to_string()
}

pub fn summarize(account: &str, t: &Thread) -> Option<ThreadSummary> {
    // Drafts are part of the thread but not of the conversation you read.
    let sent: Vec<&Message> = t.messages.iter().filter(|m| !m.has("DRAFT")).collect();
    let last = sent.last().copied().or(t.messages.last())?;
    let mut senders: Vec<String> = Vec::new();
    for m in &sent {
        let name = if m.has("SENT") {
            "me".to_string()
        } else {
            display_name(m.header("From").unwrap_or(""))
        };
        if !name.is_empty() && !senders.contains(&name) {
            senders.push(name);
        }
    }
    let first = sent.first().copied().unwrap_or(last);
    let from_email = sent
        .iter()
        .find(|m| !m.has("SENT"))
        .and_then(|m| m.header("From"))
        .map(crate::message::address)
        .unwrap_or_default();
    Some(ThreadSummary {
        id: t.id.clone(),
        account: account.to_string(),
        from: senders.join(", "),
        from_email,
        subject: first
            .header("Subject")
            .unwrap_or("(no subject)")
            .to_string(),
        snippet: decode_entities(&last.snippet),
        date: last.date(),
        count: sent.len().max(1),
        unread: sent.iter().any(|m| m.has("UNREAD")),
        starred: sent.iter().any(|m| m.has("STARRED")),
        draft: t.messages.iter().any(|m| m.has("DRAFT")),
        inbox: t.messages.iter().any(|m| m.has("INBOX")),
    })
}

/// Gmail snippets are HTML-escaped.
pub(crate) fn decode_entities(s: &str) -> String {
    s.replace("&#39;", "'")
        .replace("&quot;", "\"")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&amp;", "&")
}

/// Newest first across accounts.
pub fn merge(mut threads: Vec<ThreadSummary>) -> Vec<ThreadSummary> {
    threads.sort_by(|a, b| b.date.cmp(&a.date).then_with(|| a.id.cmp(&b.id)));
    threads
}

#[derive(Debug)]
pub enum ApiError {
    /// 401: the access token was refused.
    Unauthorized,
    /// 429, or 403 over quota: Gmail wants fewer calls for a while.
    RateLimited,
    /// 404: gone, or a history id too old to continue from.
    NotFound,
    Other(String),
}

impl std::fmt::Display for ApiError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            ApiError::Unauthorized => write!(f, "Gmail refused the sign-in"),
            ApiError::NotFound => write!(f, "Gmail doesn't have that any more"),
            ApiError::RateLimited => write!(
                f,
                "Gmail asked loft to slow down. It tries again at the next poll."
            ),
            ApiError::Other(e) => write!(f, "{e}"),
        }
    }
}

async fn check(resp: reqwest::Response) -> Result<reqwest::Response, ApiError> {
    let status = resp.status();
    if status == reqwest::StatusCode::UNAUTHORIZED {
        return Err(ApiError::Unauthorized);
    }
    if status == reqwest::StatusCode::NOT_FOUND {
        return Err(ApiError::NotFound);
    }
    if status == reqwest::StatusCode::TOO_MANY_REQUESTS {
        return Err(ApiError::RateLimited);
    }
    if !status.is_success() {
        let body = resp.text().await.unwrap_or_default();
        if status == reqwest::StatusCode::FORBIDDEN && is_rate_limit(&body) {
            return Err(ApiError::RateLimited);
        }
        return Err(ApiError::Other(format!(
            "Gmail API {status}: {}",
            body.chars().take(200).collect::<String>()
        )));
    }
    Ok(resp)
}

fn is_rate_limit(body: &str) -> bool {
    [
        "rateLimitExceeded",
        "userRateLimitExceeded",
        "RATE_LIMIT_EXCEEDED",
        "Quota exceeded",
    ]
    .iter()
    .any(|m| body.contains(m))
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Profile {
    pub email_address: String,
    #[serde(default)]
    pub history_id: String,
}

pub async fn profile(http: &reqwest::Client, token: &str) -> Result<Profile, ApiError> {
    let r = http
        .get(format!("{API}/profile"))
        .bearer_auth(token)
        .send()
        .await
        .map_err(|e| ApiError::Other(e.to_string()))?;
    check(r)
        .await?
        .json()
        .await
        .map_err(|e| ApiError::Other(e.to_string()))
}

#[derive(Deserialize)]
struct ThreadList {
    #[serde(default)]
    threads: Vec<ThreadRef>,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ThreadRef {
    pub id: String,
    pub history_id: String,
}

/// The newest conversations with a label (INBOX for the inbox): ids and
/// historyIds only. 10 quota units.
pub async fn thread_refs(
    http: &reqwest::Client,
    token: &str,
    label: &str,
) -> Result<Vec<ThreadRef>, ApiError> {
    if !is_label_id(label) {
        return Err(ApiError::Other(format!("not a Gmail label id: {label:?}")));
    }
    let r = http
        .get(format!("{API}/threads"))
        .query(&[
            ("labelIds", label),
            ("maxResults", &PAGE.to_string()),
            // Gmail leaves the trash out of lists unless asked
            ("includeSpamTrash", &(label == "TRASH").to_string()),
        ])
        .bearer_auth(token)
        .send()
        .await
        .map_err(|e| ApiError::Other(e.to_string()))?;
    let list: ThreadList = check(r)
        .await?
        .json()
        .await
        .map_err(|e| ApiError::Other(e.to_string()))?;
    Ok(list.threads)
}

/// Results per account for a search. Each new one costs a 40-unit fetch.
pub const SEARCH_PAGE: usize = 25;

/// What loft calls Archive: received mail that is not in the inbox. Gmail has
/// no label for it. Searches leave out trash and spam by themselves.
pub const ARCHIVE_QUERY: &str = "-in:inbox -in:sent -in:drafts -in:chats";

/// Threads matching a Gmail search, newest first. 10 quota units.
pub async fn search_refs(
    http: &reqwest::Client,
    token: &str,
    query: &str,
    limit: usize,
) -> Result<Vec<ThreadRef>, ApiError> {
    let r = http
        .get(format!("{API}/threads"))
        .query(&[("q", query), ("maxResults", &limit.to_string())])
        .bearer_auth(token)
        .send()
        .await
        .map_err(|e| ApiError::Other(e.to_string()))?;
    let list: ThreadList = check(r)
        .await?
        .json()
        .await
        .map_err(|e| ApiError::Other(e.to_string()))?;
    Ok(list.threads)
}

const META_FIELDS: &str = "id,labelIds,snippet,internalDate,payload/headers";

/// One thread's metadata. 40 quota units.
pub async fn thread_meta(
    http: &reqwest::Client,
    token: &str,
    id: &str,
) -> Result<Thread, ApiError> {
    if !is_id(id) {
        return Err(ApiError::Other(format!("not a Gmail thread id: {id:?}")));
    }
    let r = http
        .get(format!("{API}/threads/{id}"))
        .query(&[
            ("format", "metadata"),
            ("metadataHeaders", "From"),
            ("metadataHeaders", "Subject"),
            ("fields", &format!("id,historyId,messages({META_FIELDS})")),
        ])
        .bearer_auth(token)
        .send()
        .await
        .map_err(|e| ApiError::Other(e.to_string()))?;
    check(r)
        .await?
        .json()
        .await
        .map_err(|e| ApiError::Other(e.to_string()))
}

/// Several threads' metadata, a few at a time. A thread that's gone is
/// left out.
pub async fn threads_meta(
    http: &reqwest::Client,
    token: &str,
    ids: Vec<String>,
) -> Result<Vec<Thread>, ApiError> {
    let results: Vec<Result<Thread, ApiError>> = stream::iter(ids)
        .map(|id| async move { thread_meta(http, token, &id).await })
        .buffer_unordered(CONCURRENCY)
        .collect()
        .await;
    let mut out = Vec::new();
    for r in results {
        match r {
            Ok(t) => out.push(t),
            Err(ApiError::NotFound) => {}
            Err(e) => return Err(e),
        }
    }
    Ok(out)
}

/// One message's metadata. 20 quota units.
pub async fn message_meta(
    http: &reqwest::Client,
    token: &str,
    id: &str,
) -> Result<Message, ApiError> {
    if !is_id(id) {
        return Err(ApiError::Other(format!("not a Gmail message id: {id:?}")));
    }
    let r = http
        .get(format!("{API}/messages/{id}"))
        .query(&[
            ("format", "metadata"),
            ("metadataHeaders", "From"),
            ("metadataHeaders", "Subject"),
            ("fields", META_FIELDS),
        ])
        .bearer_auth(token)
        .send()
        .await
        .map_err(|e| ApiError::Other(e.to_string()))?;
    check(r)
        .await?
        .json()
        .await
        .map_err(|e| ApiError::Other(e.to_string()))
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HistoryMessage {
    pub id: String,
    pub thread_id: String,
    #[serde(default)]
    pub label_ids: Vec<String>,
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HistoryChange {
    pub message: HistoryMessage,
    /// For label changes: the labels added or removed.
    #[serde(default)]
    pub label_ids: Vec<String>,
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HistoryRecord {
    #[serde(default)]
    pub messages_added: Vec<HistoryChange>,
    #[serde(default)]
    pub messages_deleted: Vec<HistoryChange>,
    #[serde(default)]
    pub labels_added: Vec<HistoryChange>,
    #[serde(default)]
    pub labels_removed: Vec<HistoryChange>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct HistoryPage {
    #[serde(default)]
    history: Vec<HistoryRecord>,
    next_page_token: Option<String>,
    history_id: String,
}

/// Everything that changed in the mailbox since `start`, and the historyId
/// to continue from. 2 quota units a page. `NotFound` when `start` is too
/// old for Gmail to remember.
pub async fn history(
    http: &reqwest::Client,
    token: &str,
    start: &str,
) -> Result<(Vec<HistoryRecord>, String), ApiError> {
    if !start.bytes().all(|b| b.is_ascii_digit()) {
        return Err(ApiError::Other("not a Gmail history id".into()));
    }
    let mut records = Vec::new();
    let mut page: Option<String> = None;
    loop {
        let mut q: Vec<(&str, &str)> = vec![
            ("startHistoryId", start),
            ("historyTypes", "messageAdded"),
            ("historyTypes", "messageDeleted"),
            ("historyTypes", "labelAdded"),
            ("historyTypes", "labelRemoved"),
            ("maxResults", "500"),
        ];
        if let Some(p) = &page {
            q.push(("pageToken", p));
        }
        let r = http
            .get(format!("{API}/history"))
            .query(&q)
            .bearer_auth(token)
            .send()
            .await
            .map_err(|e| ApiError::Other(e.to_string()))?;
        let p: HistoryPage = check(r)
            .await?
            .json()
            .await
            .map_err(|e| ApiError::Other(e.to_string()))?;
        records.extend(p.history);
        match p.next_page_token {
            Some(t) => page = Some(t),
            None => return Ok((records, p.history_id)),
        }
    }
}

/// A whole conversation with bodies. Costs 120 quota units, so the window
/// asks for it only when a conversation is shown.
pub async fn thread_full(
    http: &reqwest::Client,
    token: &str,
    thread: &str,
) -> Result<crate::message::FullThread, ApiError> {
    if !is_id(thread) {
        return Err(ApiError::Other(format!(
            "not a Gmail thread id: {thread:?}"
        )));
    }
    let r = http
        .get(format!("{API}/threads/{thread}"))
        .query(&[("format", "full")])
        .bearer_auth(token)
        .send()
        .await
        .map_err(|e| ApiError::Other(e.to_string()))?;
    check(r)
        .await?
        .json()
        .await
        .map_err(|e| ApiError::Other(e.to_string()))
}

#[derive(Deserialize)]
struct AttachmentBody {
    #[serde(default)]
    data: String,
}

/// An attachment's bytes.
pub async fn attachment(
    http: &reqwest::Client,
    token: &str,
    message: &str,
    attachment: &str,
) -> Result<Vec<u8>, ApiError> {
    // attachment ids are long base64url strings, not hex
    let ok = |s: &str| {
        !s.is_empty()
            && s.bytes()
                .all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_')
    };
    if !is_id(message) || !ok(attachment) {
        return Err(ApiError::Other("not a Gmail attachment id".into()));
    }
    let r = http
        .get(format!("{API}/messages/{message}/attachments/{attachment}"))
        .bearer_auth(token)
        .send()
        .await
        .map_err(|e| ApiError::Other(e.to_string()))?;
    let b: AttachmentBody = check(r)
        .await?
        .json()
        .await
        .map_err(|e| ApiError::Other(e.to_string()))?;
    Ok(crate::message::decode_data(&b.data))
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DraftMessageRef {
    #[serde(default)]
    pub thread_id: String,
}

#[derive(Debug, Clone, Deserialize)]
pub struct DraftRef {
    pub id: String,
    pub message: DraftMessageRef,
}

#[derive(Deserialize)]
struct DraftList {
    #[serde(default)]
    drafts: Vec<DraftRef>,
}

#[derive(Deserialize)]
pub struct FullDraft {
    pub id: String,
    pub message: crate::message::FullMessage,
}

fn draft_body(raw: &[u8], thread: Option<&str>) -> serde_json::Value {
    let raw = base64::Engine::encode(&base64::engine::general_purpose::URL_SAFE, raw);
    match thread {
        Some(t) => serde_json::json!({ "message": { "raw": raw, "threadId": t } }),
        None => serde_json::json!({ "message": { "raw": raw } }),
    }
}

/// Creates a draft, or replaces draft `id`.
pub async fn save_draft(
    http: &reqwest::Client,
    token: &str,
    id: Option<&str>,
    raw: &[u8],
    thread: Option<&str>,
) -> Result<DraftRef, ApiError> {
    if let Some(t) = thread
        && !is_id(t)
    {
        return Err(ApiError::Other("not a Gmail thread id".into()));
    }
    let req = match id {
        Some(id) if is_draft_id(id) => http.put(format!("{API}/drafts/{id}")),
        Some(_) => return Err(ApiError::Other("not a Gmail draft id".into())),
        None => http.post(format!("{API}/drafts")),
    };
    let r = req
        .bearer_auth(token)
        .json(&draft_body(raw, thread))
        .send()
        .await
        .map_err(|e| ApiError::Other(e.to_string()))?;
    check(r)
        .await?
        .json()
        .await
        .map_err(|e| ApiError::Other(e.to_string()))
}

pub async fn send_draft(http: &reqwest::Client, token: &str, id: &str) -> Result<(), ApiError> {
    if !is_draft_id(id) {
        return Err(ApiError::Other("not a Gmail draft id".into()));
    }
    let r = http
        .post(format!("{API}/drafts/send"))
        .bearer_auth(token)
        .json(&serde_json::json!({ "id": id }))
        .send()
        .await
        .map_err(|e| ApiError::Other(e.to_string()))?;
    check(r).await.map(|_| ())
}

/// The draft in a conversation, if there is one. 5 quota units.
pub async fn draft_in_thread(
    http: &reqwest::Client,
    token: &str,
    thread: &str,
) -> Result<Option<FullDraft>, ApiError> {
    let r = http
        .get(format!("{API}/drafts"))
        .query(&[("maxResults", "500")])
        .bearer_auth(token)
        .send()
        .await
        .map_err(|e| ApiError::Other(e.to_string()))?;
    let list: DraftList = check(r)
        .await?
        .json()
        .await
        .map_err(|e| ApiError::Other(e.to_string()))?;
    let Some(d) = list
        .drafts
        .into_iter()
        .find(|d| d.message.thread_id == thread)
    else {
        return Ok(None);
    };
    if !is_draft_id(&d.id) {
        return Ok(None);
    }
    let r = http
        .get(format!("{API}/drafts/{}", d.id))
        .query(&[("format", "full")])
        .bearer_auth(token)
        .send()
        .await
        .map_err(|e| ApiError::Other(e.to_string()))?;
    check(r)
        .await?
        .json()
        .await
        .map(Some)
        .map_err(|e| ApiError::Other(e.to_string()))
}

/// Draft ids look like r-123456789.
pub fn is_draft_id(id: &str) -> bool {
    !id.is_empty()
        && id.len() <= 64
        && id
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_')
}

/// Gmail ids are short hex strings. Anything else from the window is refused
/// before it can become part of an API path.
pub fn is_id(id: &str) -> bool {
    !id.is_empty() && id.len() <= 64 && id.bytes().all(|b| b.is_ascii_alphanumeric())
}

/// Label ids: INBOX, STARRED, … or Label_123 for your own.
pub fn is_label_id(id: &str) -> bool {
    !id.is_empty() && id.len() <= 64 && id.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'_')
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct Label {
    pub id: String,
    pub name: String,
}

#[derive(Deserialize)]
struct RawLabel {
    id: String,
    name: String,
    #[serde(rename = "type", default)]
    kind: String,
}

#[derive(Deserialize)]
struct LabelList {
    #[serde(default)]
    labels: Vec<RawLabel>,
}

/// Your own labels, sorted by name. One quota unit.
#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct SendAs {
    send_as_email: String,
    #[serde(default)]
    display_name: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct SendAsList {
    #[serde(default)]
    send_as: Vec<SendAs>,
}

/// The name Gmail puts on mail from this address, as set in Gmail's
/// settings. Empty when there is none. 1 quota unit.
pub async fn send_as_name(
    http: &reqwest::Client,
    token: &str,
    email: &str,
) -> Result<String, ApiError> {
    let r = http
        .get(format!("{API}/settings/sendAs"))
        .bearer_auth(token)
        .send()
        .await
        .map_err(|e| ApiError::Other(e.to_string()))?;
    let list: SendAsList = check(r)
        .await?
        .json()
        .await
        .map_err(|e| ApiError::Other(e.to_string()))?;
    Ok(list
        .send_as
        .into_iter()
        .find(|s| s.send_as_email.eq_ignore_ascii_case(email))
        .map(|s| s.display_name)
        .unwrap_or_default())
}

pub async fn labels(http: &reqwest::Client, token: &str) -> Result<Vec<Label>, ApiError> {
    let r = http
        .get(format!("{API}/labels"))
        .bearer_auth(token)
        .send()
        .await
        .map_err(|e| ApiError::Other(e.to_string()))?;
    let list: LabelList = check(r)
        .await?
        .json()
        .await
        .map_err(|e| ApiError::Other(e.to_string()))?;
    let mut out: Vec<Label> = list
        .labels
        .into_iter()
        .filter(|l| l.kind == "user")
        .map(|l| Label {
            id: l.id,
            name: l.name,
        })
        .collect();
    out.sort_by_key(|l| l.name.to_lowercase());
    Ok(out)
}

pub async fn create_label(
    http: &reqwest::Client,
    token: &str,
    name: &str,
) -> Result<Label, ApiError> {
    let r = http
        .post(format!("{API}/labels"))
        .bearer_auth(token)
        .json(&serde_json::json!({
            "name": name,
            "labelListVisibility": "labelShow",
            "messageListVisibility": "show"
        }))
        .send()
        .await
        .map_err(|e| ApiError::Other(e.to_string()))?;
    let l: RawLabel = check(r)
        .await?
        .json()
        .await
        .map_err(|e| ApiError::Other(e.to_string()))?;
    Ok(Label {
        id: l.id,
        name: l.name,
    })
}

/// Moves a thread to the trash, or back out of it.
pub async fn trash(
    http: &reqwest::Client,
    token: &str,
    thread: &str,
    back: bool,
) -> Result<(), ApiError> {
    if !is_id(thread) {
        return Err(ApiError::Other(format!(
            "not a Gmail thread id: {thread:?}"
        )));
    }
    let action = if back { "untrash" } else { "trash" };
    let r = http
        .post(format!("{API}/threads/{thread}/{action}"))
        .bearer_auth(token)
        .send()
        .await
        .map_err(|e| ApiError::Other(e.to_string()))?;
    check(r).await.map(|_| ())
}

/// Adds and removes labels on every message of a thread.
pub async fn modify(
    http: &reqwest::Client,
    token: &str,
    thread: &str,
    add: &[&str],
    remove: &[&str],
) -> Result<(), ApiError> {
    if !is_id(thread) {
        return Err(ApiError::Other(format!(
            "not a Gmail thread id: {thread:?}"
        )));
    }
    let r = http
        .post(format!("{API}/threads/{thread}/modify"))
        .bearer_auth(token)
        .json(&serde_json::json!({ "addLabelIds": add, "removeLabelIds": remove }))
        .send()
        .await
        .map_err(|e| ApiError::Other(e.to_string()))?;
    check(r).await.map(|_| ())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn accepts_only_plain_ids() {
        assert!(is_id("18c2f1a9b3e4d5f6"));
        assert!(!is_id(""));
        assert!(!is_id("../../messages/1/trash"));
        assert!(!is_id("abc?x=1"));
        assert!(is_label_id("Label_123"));
        assert!(is_label_id("INBOX"));
        assert!(!is_label_id("Label/../x"));
    }

    fn thread(json: &str) -> Thread {
        serde_json::from_str(json).unwrap()
    }

    const T: &str = r#"{
      "id": "t1",
      "messages": [
        {"labelIds":["INBOX"],"snippet":"first","internalDate":"1000",
         "payload":{"headers":[{"name":"From","value":"\"Anna Lind\" <anna@x.se>"},{"name":"Subject","value":"Q1 planning"}]}},
        {"labelIds":["SENT"],"snippet":"mine","internalDate":"2000",
         "payload":{"headers":[{"name":"From","value":"me@acme.example"},{"name":"Subject","value":"Re: Q1 planning"}]}},
        {"labelIds":["INBOX","UNREAD"],"snippet":"Sounds good &amp; let&#39;s go","internalDate":"3000",
         "payload":{"headers":[{"name":"from","value":"Bo Ek <bo@x.se>"},{"name":"Subject","value":"Re: Q1 planning"}]}},
        {"labelIds":["DRAFT"],"snippet":"draft","internalDate":"4000",
         "payload":{"headers":[{"name":"From","value":"me@acme.example"}]}}
      ]}"#;

    #[test]
    fn summarizes_a_conversation() {
        let s = summarize("me@acme.example", &thread(T)).unwrap();
        assert_eq!(s.from, "Anna Lind, me, Bo Ek");
        assert_eq!(s.from_email, "anna@x.se", "who started it");
        assert_eq!(s.subject, "Q1 planning");
        assert_eq!(s.snippet, "Sounds good & let's go");
        assert_eq!(s.date, 3000, "drafts don't move the conversation");
        assert_eq!(s.count, 3);
        assert!(s.unread);
        assert!(!s.starred);
        assert!(s.draft);
        assert!(s.inbox);
    }

    #[test]
    fn empty_thread_is_skipped() {
        assert!(summarize("a@b", &thread(r#"{"id":"x"}"#)).is_none());
    }

    #[test]
    fn display_names() {
        assert_eq!(display_name("\"Anna Lind\" <anna@x.se>"), "Anna Lind");
        assert_eq!(display_name("Bo Ek <bo@x.se>"), "Bo Ek");
        assert_eq!(display_name("<bo@x.se>"), "bo@x.se");
        assert_eq!(display_name("bo@x.se"), "bo@x.se");
    }

    #[test]
    fn merges_newest_first() {
        let mk = |id: &str, date| ThreadSummary {
            id: id.into(),
            account: "a".into(),
            from: String::new(),
            from_email: String::new(),
            subject: String::new(),
            snippet: String::new(),
            date,
            count: 1,
            unread: false,
            starred: false,
            draft: false,
            inbox: true,
        };
        let m = merge(vec![mk("a", 1), mk("b", 3), mk("c", 2)]);
        assert_eq!(
            m.iter().map(|t| t.id.as_str()).collect::<Vec<_>>(),
            ["b", "c", "a"]
        );
    }
}
