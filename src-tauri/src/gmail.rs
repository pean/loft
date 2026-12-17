//! The few Gmail API calls loft needs, and the mapping from Gmail's thread
//! JSON to the rows the list shows.

use futures::stream::{self, StreamExt};
use serde::{Deserialize, Serialize};

const API: &str = "https://gmail.googleapis.com/gmail/v1/users/me";
/// Conversations fetched per account for the inbox.
pub const PAGE: usize = 50;
/// Parallel thread fetches per account.
const CONCURRENCY: usize = 8;

#[derive(Debug, Clone, Serialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct ThreadSummary {
    pub id: String,
    pub account: String,
    pub from: String,
    pub subject: String,
    pub snippet: String,
    /// Newest message, milliseconds since the epoch.
    pub date: i64,
    pub count: usize,
    pub unread: bool,
    pub starred: bool,
    pub draft: bool,
}

#[derive(Debug, Deserialize)]
pub struct Thread {
    pub id: String,
    #[serde(default)]
    pub messages: Vec<Message>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Message {
    #[serde(default)]
    pub label_ids: Vec<String>,
    #[serde(default)]
    pub snippet: String,
    #[serde(default)]
    pub internal_date: Option<String>,
    pub payload: Option<Payload>,
}

#[derive(Debug, Deserialize)]
pub struct Payload {
    #[serde(default)]
    pub headers: Vec<Header>,
}

#[derive(Debug, Deserialize)]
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
    fn has(&self, label: &str) -> bool {
        self.label_ids.iter().any(|l| l == label)
    }
    fn date(&self) -> i64 {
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
    Some(ThreadSummary {
        id: t.id.clone(),
        account: account.to_string(),
        from: senders.join(", "),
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
    })
}

/// Gmail snippets are HTML-escaped.
fn decode_entities(s: &str) -> String {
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
    Other(String),
}

impl std::fmt::Display for ApiError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            ApiError::Unauthorized => write!(f, "Gmail refused the sign-in"),
            ApiError::Other(e) => write!(f, "{e}"),
        }
    }
}

async fn check(resp: reqwest::Response) -> Result<reqwest::Response, ApiError> {
    let status = resp.status();
    if status == reqwest::StatusCode::UNAUTHORIZED {
        return Err(ApiError::Unauthorized);
    }
    if !status.is_success() {
        let body = resp.text().await.unwrap_or_default();
        return Err(ApiError::Other(format!(
            "Gmail API {status}: {}",
            body.chars().take(200).collect::<String>()
        )));
    }
    Ok(resp)
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Profile {
    pub email_address: String,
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

#[derive(Deserialize)]
struct ThreadRef {
    id: String,
}

/// The newest inbox conversations of one account.
pub async fn inbox(
    http: &reqwest::Client,
    token: &str,
    account: &str,
) -> Result<Vec<ThreadSummary>, ApiError> {
    let r = http
        .get(format!("{API}/threads"))
        .query(&[("labelIds", "INBOX"), ("maxResults", &PAGE.to_string())])
        .bearer_auth(token)
        .send()
        .await
        .map_err(|e| ApiError::Other(e.to_string()))?;
    let list: ThreadList = check(r)
        .await?
        .json()
        .await
        .map_err(|e| ApiError::Other(e.to_string()))?;

    let results: Vec<Result<Option<ThreadSummary>, ApiError>> = stream::iter(list.threads)
        .map(|t| async move {
            let r = http
                .get(format!("{API}/threads/{}", t.id))
                .query(&[
                    ("format", "metadata"),
                    ("metadataHeaders", "From"),
                    ("metadataHeaders", "Subject"),
                    (
                        "fields",
                        "id,messages(labelIds,snippet,internalDate,payload/headers)",
                    ),
                ])
                .bearer_auth(token)
                .send()
                .await
                .map_err(|e| ApiError::Other(e.to_string()))?;
            let thread: Thread = check(r)
                .await?
                .json()
                .await
                .map_err(|e| ApiError::Other(e.to_string()))?;
            Ok(summarize(account, &thread))
        })
        .buffer_unordered(CONCURRENCY)
        .collect()
        .await;

    let mut out = Vec::new();
    for r in results {
        if let Some(s) = r? {
            out.push(s);
        }
    }
    Ok(out)
}

/// Gmail ids are short hex strings. Anything else from the window is refused
/// before it can become part of an API path.
pub fn is_id(id: &str) -> bool {
    !id.is_empty() && id.len() <= 64 && id.bytes().all(|b| b.is_ascii_alphanumeric())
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
        assert_eq!(s.subject, "Q1 planning");
        assert_eq!(s.snippet, "Sounds good & let's go");
        assert_eq!(s.date, 3000, "drafts don't move the conversation");
        assert_eq!(s.count, 3);
        assert!(s.unread);
        assert!(!s.starred);
        assert!(s.draft);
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
            subject: String::new(),
            snippet: String::new(),
            date,
            count: 1,
            unread: false,
            starred: false,
            draft: false,
        };
        let m = merge(vec![mk("a", 1), mk("b", 3), mk("c", 2)]);
        assert_eq!(
            m.iter().map(|t| t.id.as_str()).collect::<Vec<_>>(),
            ["b", "c", "a"]
        );
    }
}
