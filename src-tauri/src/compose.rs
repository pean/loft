//! Drafts and sending: what the composer hands over, turned into Gmail
//! drafts. Every save replaces the draft; sending sends the saved draft.

use std::collections::HashSet;
use std::path::PathBuf;

use serde::{Deserialize, Serialize};

use crate::gmail::{self, ApiError};
use crate::message::{self, Attachment};
use crate::mime;

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(tag = "kind", rename_all = "camelCase")]
pub enum AttachmentInput {
    /// A file you picked on disk.
    #[serde(rename_all = "camelCase")]
    File {
        path: String,
        name: String,
        size: u64,
    },
    /// An attachment already in Gmail: forwarded, or in the draft.
    Gmail(Attachment),
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Draft {
    pub account: String,
    pub draft_id: Option<String>,
    pub thread_id: Option<String>,
    pub to: String,
    pub cc: String,
    pub subject: String,
    /// The Markdown you wrote.
    pub text: String,
    /// Its rendering.
    pub html: String,
    #[serde(default)]
    pub in_reply_to: String,
    #[serde(default)]
    pub references: String,
    #[serde(default)]
    pub attachments: Vec<AttachmentInput>,
}

/// Biggest message Gmail sends.
const MAX_BYTES: u64 = 25 * 1024 * 1024;

/// The raw message for a draft. Files are read only if you picked them in
/// loft's file dialog this session.
pub async fn raw(
    http: &reqwest::Client,
    token: &str,
    d: &Draft,
    from_name: &str,
    picked: &HashSet<PathBuf>,
) -> Result<Vec<u8>, String> {
    let mut files = Vec::new();
    let mut total = 0u64;
    for a in &d.attachments {
        let f = match a {
            AttachmentInput::File { path, name, .. } => {
                let path = PathBuf::from(path);
                if !picked.contains(&path) {
                    return Err(format!("{name} wasn't picked in loft; attach it again"));
                }
                let bytes = std::fs::read(&path).map_err(|e| format!("can't read {name}: {e}"))?;
                mime::File {
                    name: name.clone(),
                    mime_type: mime::guess_type(name).to_string(),
                    bytes,
                }
            }
            AttachmentInput::Gmail(g) => mime::File {
                name: g.filename.clone(),
                mime_type: g.mime_type.clone(),
                bytes: gmail::attachment(http, token, &g.message_id, &g.attachment_id)
                    .await
                    .map_err(|e| format!("can't get {}: {e}", g.filename))?,
            },
        };
        total += f.bytes.len() as u64;
        if total > MAX_BYTES {
            return Err("attachments are over Gmail's 25 MB".into());
        }
        files.push(f);
    }
    let now = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0);
    let date = mime::date_header(now);
    let boundary = format!("loft{:016x}", rand::random::<u64>());
    Ok(mime::build(
        &mime::Outgoing {
            from: &d.account,
            from_name,
            date: &date,
            to: &d.to,
            cc: &d.cc,
            subject: &d.subject,
            in_reply_to: &d.in_reply_to,
            references: &d.references,
            text: &d.text,
            html: &d.html,
            attachments: files,
        },
        &boundary,
    ))
}

/// Saves the draft in Gmail; returns its id.
pub async fn save(
    http: &reqwest::Client,
    token: &str,
    d: &Draft,
    from_name: &str,
    picked: &HashSet<PathBuf>,
) -> Result<String, String> {
    let raw = raw(http, token, d, from_name, picked).await?;
    let saved = gmail::save_draft(
        http,
        token,
        d.draft_id.as_deref(),
        &raw,
        d.thread_id.as_deref(),
    )
    .await
    .map_err(|e| e.to_string())?;
    Ok(saved.id)
}

/// The draft in a conversation, ready for the composer.
pub async fn open(
    http: &reqwest::Client,
    token: &str,
    account: &str,
    thread: &str,
) -> Result<Option<Draft>, ApiError> {
    let Some(d) = gmail::draft_in_thread(http, token, thread).await? else {
        return Ok(None);
    };
    let p = message::draft_parts(&d.message);
    Ok(Some(Draft {
        account: account.to_string(),
        draft_id: Some(d.id),
        thread_id: Some(thread.to_string()),
        to: p.to,
        cc: p.cc,
        subject: p.subject,
        text: p.text,
        html: String::new(),
        in_reply_to: p.in_reply_to,
        references: p.references,
        attachments: p
            .attachments
            .into_iter()
            .map(AttachmentInput::Gmail)
            .collect(),
    }))
}
