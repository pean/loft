//! A full Gmail thread (`format=full`) turned into what the reader shows:
//! one body per message, its attachments, and the inline images its HTML
//! refers to by `cid:`.

use base64::Engine;
use base64::engine::general_purpose::{URL_SAFE, URL_SAFE_NO_PAD};
use serde::{Deserialize, Serialize};

use crate::address::{self, display_name};
use crate::gmail::Header;

#[derive(Debug, Deserialize)]
pub struct FullThread {
    pub id: String,
    #[serde(default)]
    pub messages: Vec<FullMessage>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct FullMessage {
    pub id: String,
    #[serde(default)]
    pub label_ids: Vec<String>,
    #[serde(default)]
    pub snippet: String,
    #[serde(default)]
    pub internal_date: Option<String>,
    pub payload: Option<Part>,
}

#[derive(Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Part {
    #[serde(default)]
    pub mime_type: String,
    #[serde(default)]
    pub filename: String,
    #[serde(default)]
    pub headers: Vec<Header>,
    #[serde(default)]
    pub body: Body,
    #[serde(default)]
    pub parts: Vec<Part>,
}

#[derive(Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Body {
    #[serde(default)]
    pub size: u64,
    pub data: Option<String>,
    pub attachment_id: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct Attachment {
    pub message_id: String,
    pub attachment_id: String,
    pub filename: String,
    pub mime_type: String,
    pub size: u64,
}

/// An image the HTML shows through `cid:`. Gmail sends small ones inline
/// (`data`); bigger ones must be fetched by `attachment_id`.
#[derive(Debug, Clone, PartialEq)]
pub struct InlineImage {
    pub cid: String,
    pub mime_type: String,
    pub data: Option<Vec<u8>>,
    pub attachment_id: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct MessageView {
    pub id: String,
    /// Display name, or "me" for mail you sent.
    pub from: String,
    /// Lowercased address: what the images choice is remembered by.
    pub from_email: String,
    pub to: String,
    pub cc: String,
    pub date: i64,
    pub snippet: String,
    pub unread: bool,
    pub text: Option<String>,
    pub html: Option<String>,
    pub attachments: Vec<Attachment>,
    /// Why the sender may not be who they say, from Gmail's own checks.
    #[serde(default)]
    pub auth_warning: Option<String>,
    /// Raw headers, for replying.
    #[serde(default)]
    pub reply: ReplyHeaders,
    #[serde(skip)]
    pub inline: Vec<InlineImage>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct ReplyHeaders {
    pub from: String,
    pub to: String,
    pub cc: String,
    pub reply_to: String,
    pub message_id: String,
    pub references: String,
    pub subject: String,
}

#[derive(Debug, Clone, Serialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct ThreadView {
    pub id: String,
    pub account: String,
    pub subject: String,
    pub messages: Vec<MessageView>,
}

impl Part {
    fn header(&self, name: &str) -> Option<&str> {
        self.headers
            .iter()
            .find(|h| h.name.eq_ignore_ascii_case(name))
            .map(|h| h.value.as_str())
    }

    fn charset(&self) -> Option<String> {
        let ct = self.header("Content-Type")?;
        ct.split(';').map(str::trim).find_map(|p| {
            let (k, v) = p.split_once('=')?;
            k.trim()
                .eq_ignore_ascii_case("charset")
                .then(|| v.trim().trim_matches('"').to_string())
        })
    }

    fn is_attachment(&self) -> bool {
        !self.filename.is_empty()
            || self.header("Content-Disposition").is_some_and(|d| {
                d.trim_start()
                    .to_ascii_lowercase()
                    .starts_with("attachment")
            })
    }

    fn content_id(&self) -> Option<String> {
        let id = self
            .header("Content-ID")
            .or(self.header("X-Attachment-Id"))?;
        Some(id.trim().trim_matches(|c| c == '<' || c == '>').to_string())
    }
}

/// An image type that is safe to put in a `data:` URL: it comes from the
/// sender, so nothing that could end the attribute it lands in.
fn is_image_type(mime: &str) -> bool {
    mime.strip_prefix("image/").is_some_and(|sub| {
        !sub.is_empty()
            && sub
                .bytes()
                .all(|b| b.is_ascii_alphanumeric() || b"+-.".contains(&b))
    })
}

pub fn decode_data(data: &str) -> Vec<u8> {
    let trimmed = data.trim_end_matches('=');
    URL_SAFE_NO_PAD
        .decode(trimmed)
        .or_else(|_| URL_SAFE.decode(data))
        .unwrap_or_default()
}

/// Text in its charset. Bytes that are valid UTF-8 are taken as UTF-8 first:
/// Gmail often has converted them already, whatever the header says.
fn text(bytes: &[u8], charset: Option<&str>) -> String {
    if let Ok(s) = std::str::from_utf8(bytes) {
        return s.to_string();
    }
    let enc = charset
        .and_then(|c| encoding_rs::Encoding::for_label(c.as_bytes()))
        .unwrap_or(encoding_rs::WINDOWS_1252);
    enc.decode(bytes).0.into_owned()
}

#[derive(Default)]
struct Walk {
    text: Option<String>,
    html: Option<String>,
    attachments: Vec<Attachment>,
    inline: Vec<InlineImage>,
}

fn walk(message_id: &str, p: &Part, out: &mut Walk) {
    if p.mime_type.starts_with("multipart/") {
        for c in &p.parts {
            walk(message_id, c, out);
        }
        return;
    }
    let cid = p.content_id();
    if is_image_type(&p.mime_type)
        && let Some(cid) = &cid
    {
        out.inline.push(InlineImage {
            cid: cid.clone(),
            mime_type: p.mime_type.clone(),
            data: p.body.data.as_deref().map(decode_data),
            attachment_id: p.body.attachment_id.clone(),
        });
    }
    if p.is_attachment() {
        if let Some(id) = &p.body.attachment_id {
            out.attachments.push(Attachment {
                message_id: message_id.to_string(),
                attachment_id: id.clone(),
                filename: if p.filename.is_empty() {
                    "attachment".into()
                } else {
                    p.filename.clone()
                },
                mime_type: p.mime_type.clone(),
                size: p.body.size,
            });
        }
        return;
    }
    let Some(data) = &p.body.data else { return };
    let body = text(&decode_data(data), p.charset().as_deref());
    match p.mime_type.as_str() {
        "text/html" if out.html.is_none() => out.html = Some(body),
        "text/plain" if out.text.is_none() => out.text = Some(body),
        _ => {}
    }
}

/// A draft's headers, text and attachments, to keep editing it.
pub struct DraftParts {
    pub to: String,
    pub cc: String,
    pub subject: String,
    pub in_reply_to: String,
    pub references: String,
    pub text: String,
    pub attachments: Vec<Attachment>,
}

pub fn draft_parts(m: &FullMessage) -> DraftParts {
    let mut w = Walk::default();
    let p = m.payload.as_ref();
    if let Some(p) = p {
        walk(&m.id, p, &mut w);
    }
    let h = |n: &str| p.and_then(|p| p.header(n)).unwrap_or("").to_string();
    DraftParts {
        to: h("To"),
        cc: h("Cc"),
        subject: h("Subject"),
        in_reply_to: h("In-Reply-To"),
        references: h("References"),
        text: w.text.unwrap_or_default(),
        attachments: w.attachments,
    }
}

fn has(m: &FullMessage, label: &str) -> bool {
    m.label_ids.iter().any(|l| l == label)
}

/// Names from an address list header, for the "to …" line.
fn names(list: &str) -> String {
    address::split(list, &[])
        .iter()
        .map(|a| display_name(a))
        .filter(|n| !n.is_empty())
        .collect::<Vec<_>>()
        .join(", ")
}

/// A warning when Gmail's sender checks failed. Only the topmost
/// Authentication-Results counts, and only Gmail's: a sender can write any
/// header they like below it.
fn auth_warning(p: &Part) -> Option<String> {
    let ar = p
        .headers
        .iter()
        .find(|h| h.name.eq_ignore_ascii_case("Authentication-Results"))?;
    let mut parts = ar.value.split(';');
    if !parts.next()?.trim().eq_ignore_ascii_case("mx.google.com") {
        return None;
    }
    let result = |method: &str| {
        parts.clone().find_map(|r| {
            let (k, v) = r.trim().split_once('=')?;
            k.trim().eq_ignore_ascii_case(method).then(|| {
                v.split_whitespace()
                    .next()
                    .unwrap_or("")
                    .to_ascii_lowercase()
            })
        })
    };
    let (spf, dkim, dmarc) = (result("spf"), result("dkim"), result("dmarc"));
    if dmarc.as_deref() == Some("fail") {
        return Some(
            "This sender failed DMARC: their domain says it didn't send this mail.".into(),
        );
    }
    let spf_failed = matches!(spf.as_deref(), Some("fail" | "softfail"));
    if spf_failed && dkim.as_deref() != Some("pass") {
        return Some(
            "This sender failed Gmail's checks (SPF and DKIM): it may not be who it says.".into(),
        );
    }
    None
}

pub fn view(account: &str, t: &FullThread) -> ThreadView {
    let messages: Vec<MessageView> = t
        .messages
        .iter()
        .filter(|m| !has(m, "DRAFT"))
        .map(|m| {
            let p = m.payload.as_ref();
            let h = |n: &str| p.and_then(|p| p.header(n)).unwrap_or("").to_string();
            let mut w = Walk::default();
            if let Some(p) = p {
                walk(&m.id, p, &mut w);
            }
            let from = h("From");
            MessageView {
                id: m.id.clone(),
                from: if has(m, "SENT") {
                    "me".into()
                } else {
                    display_name(&from)
                },
                from_email: address::email(&from),
                to: names(&h("To")),
                cc: names(&h("Cc")),
                date: m
                    .internal_date
                    .as_deref()
                    .and_then(|d| d.parse().ok())
                    .unwrap_or(0),
                snippet: crate::gmail::decode_entities(&m.snippet),
                unread: has(m, "UNREAD"),
                text: w.text,
                html: w.html,
                attachments: w.attachments,
                auth_warning: p.and_then(auth_warning),
                reply: ReplyHeaders {
                    from: from.clone(),
                    to: h("To"),
                    cc: h("Cc"),
                    reply_to: h("Reply-To"),
                    message_id: h("Message-ID"),
                    references: h("References"),
                    subject: h("Subject"),
                },
                inline: w.inline,
            }
        })
        .collect();
    let subject = t
        .messages
        .iter()
        .find_map(|m| m.payload.as_ref()?.header("Subject"))
        .unwrap_or("(no subject)")
        .to_string();
    ThreadView {
        id: t.id.clone(),
        account: account.to_string(),
        subject,
        messages,
    }
}

/// Puts the inline images into the HTML as data: URLs. `fetched` holds the
/// bytes of the images that had to be fetched, by attachment id.
pub fn embed_inline(
    html: &str,
    images: &[InlineImage],
    fetched: &dyn Fn(&str) -> Option<Vec<u8>>,
) -> String {
    let mut out = html.to_string();
    // longest first: `cid:a` must not eat the start of `cid:ab`
    let mut images: Vec<&InlineImage> = images.iter().collect();
    images.sort_by_key(|i| std::cmp::Reverse(i.cid.len()));
    for img in images {
        let needle = format!("cid:{}", img.cid);
        if !out.contains(&needle) {
            continue;
        }
        let bytes = img
            .data
            .clone()
            .or_else(|| img.attachment_id.as_deref().and_then(fetched));
        if let Some(b) = bytes {
            let url = format!(
                "data:{};base64,{}",
                img.mime_type,
                base64::engine::general_purpose::STANDARD.encode(b)
            );
            out = out.replace(&needle, &url);
        }
    }
    out
}

/// A file name safe to write: no folders, no hidden files.
pub fn safe_filename(name: &str) -> String {
    let base = name.rsplit(['/', '\\']).next().unwrap_or("");
    let clean: String = base
        .chars()
        .map(|c| if c.is_control() || c == ':' { '_' } else { c })
        .collect();
    let clean = clean.trim().trim_start_matches('.').to_string();
    if clean.is_empty() {
        "attachment".into()
    } else {
        clean
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn b64(s: &[u8]) -> String {
        URL_SAFE_NO_PAD.encode(s)
    }

    fn thread(json: serde_json::Value) -> FullThread {
        serde_json::from_value(json).unwrap()
    }

    #[test]
    fn picks_html_and_text_and_lists_attachments() {
        let t = thread(serde_json::json!({
          "id": "t1",
          "messages": [{
            "id": "m1", "labelIds": ["INBOX", "UNREAD"], "snippet": "Hi &amp; bye", "internalDate": "1000",
            "payload": {
              "mimeType": "multipart/mixed",
              "headers": [
                {"name": "From", "value": "\"Anna Lind\" <Anna@X.se>"},
                {"name": "To", "value": "\"Ek, Bo\" <bo@x.se>, me@acme.example"},
                {"name": "Subject", "value": "Q1"}
              ],
              "parts": [
                {"mimeType": "multipart/alternative", "parts": [
                  {"mimeType": "text/plain", "body": {"size": 2, "data": b64(b"hi")}},
                  {"mimeType": "text/html", "body": {"size": 9, "data": b64(b"<b>hi</b>")}}
                ]},
                {"mimeType": "application/pdf", "filename": "agenda.pdf",
                 "headers": [{"name": "Content-Disposition", "value": "attachment; filename=agenda.pdf"}],
                 "body": {"size": 2400, "attachmentId": "att1"}}
              ]
            }
          }]
        }));
        let v = view("me@acme.example", &t);
        assert_eq!(v.subject, "Q1");
        let m = &v.messages[0];
        assert_eq!(m.from, "Anna Lind");
        assert_eq!(m.from_email, "anna@x.se");
        assert_eq!(m.to, "Ek, Bo, me@acme.example");
        assert_eq!(m.snippet, "Hi & bye");
        assert!(m.unread);
        assert_eq!(m.text.as_deref(), Some("hi"));
        assert_eq!(m.html.as_deref(), Some("<b>hi</b>"));
        assert_eq!(m.attachments.len(), 1);
        assert_eq!(m.attachments[0].filename, "agenda.pdf");
        assert_eq!(m.attachments[0].attachment_id, "att1");
    }

    /// The made-up mail in fixtures/, which the Android tests read too.
    #[test]
    fn reads_the_shared_fixtures() {
        let t: FullThread =
            serde_json::from_str(include_str!("../../fixtures/threads/planning.json")).unwrap();
        let v = view("me@acme.example", &t);
        let ids: Vec<_> = v.messages.iter().map(|m| m.id.as_str()).collect();
        assert_eq!(ids, ["p1", "p2", "p3"]);
        assert!(
            v.messages[1]
                .text
                .as_deref()
                .unwrap()
                .ends_with("räksmörgåskontoret")
        );
        assert_eq!(v.messages[2].attachments.len(), 2);
        let t: FullThread =
            serde_json::from_str(include_str!("../../fixtures/threads/newsletter.json")).unwrap();
        let m = &view("me@acme.example", &t).messages[0];
        assert!(m.auth_warning.is_some());
        assert_eq!(m.inline[0].cid, "logo@rail.example");
    }

    #[test]
    fn leaves_out_drafts() {
        let t = thread(serde_json::json!({"id": "t", "messages": [
            {"id": "a", "labelIds": ["INBOX"], "payload": {"mimeType": "text/plain", "body": {"data": b64(b"x")}}},
            {"id": "b", "labelIds": ["DRAFT"], "payload": {"mimeType": "text/plain", "body": {"data": b64(b"y")}}}
        ]}));
        assert_eq!(view("me", &t).messages.len(), 1);
    }

    #[test]
    fn decodes_latin1_when_not_utf8() {
        let t = thread(
            serde_json::json!({"id": "t", "messages": [{"id": "a", "payload": {
                "mimeType": "text/plain",
                "headers": [{"name": "Content-Type", "value": "text/plain; charset=\"iso-8859-1\""}],
                "body": {"data": b64(b"r\xe4ksm\xf6rg\xe5s")}
            }}]}),
        );
        assert_eq!(
            view("me", &t).messages[0].text.as_deref(),
            Some("räksmörgås")
        );
    }

    #[test]
    fn embeds_cid_images() {
        let imgs = vec![
            InlineImage {
                cid: "logo@x".into(),
                mime_type: "image/png".into(),
                data: Some(vec![1, 2, 3]),
                attachment_id: None,
            },
            InlineImage {
                cid: "big@x".into(),
                mime_type: "image/jpeg".into(),
                data: None,
                attachment_id: Some("att9".into()),
            },
        ];
        let html = r#"<img src="cid:logo@x"><img src="cid:big@x">"#;
        let out = embed_inline(html, &imgs, &|id| (id == "att9").then(|| vec![9]));
        assert_eq!(
            out,
            r#"<img src="data:image/png;base64,AQID"><img src="data:image/jpeg;base64,CQ==">"#
        );
    }

    #[test]
    fn a_short_cid_does_not_eat_a_longer_one() {
        let img = |cid: &str, byte: u8| InlineImage {
            cid: cid.into(),
            mime_type: "image/png".into(),
            data: Some(vec![byte]),
            attachment_id: None,
        };
        let imgs = vec![img("a", 1), img("ab", 2)];
        let out = embed_inline(r#"<img src="cid:a"><img src="cid:ab">"#, &imgs, &|_| None);
        assert_eq!(
            out,
            r#"<img src="data:image/png;base64,AQ=="><img src="data:image/png;base64,Ag==">"#
        );
    }

    #[test]
    fn only_plain_image_types_become_inline_images() {
        assert!(is_image_type("image/svg+xml"));
        assert!(is_image_type("image/png"));
        assert!(!is_image_type("image/"));
        assert!(!is_image_type("image/png\"onerror=\"x"));
        assert!(!is_image_type("text/html"));
    }

    #[test]
    fn filenames_cannot_escape_the_folder() {
        assert_eq!(safe_filename("../../.ssh/config"), "config");
        assert_eq!(safe_filename(".hidden"), "hidden");
        assert_eq!(safe_filename("a:b.pdf"), "a_b.pdf");
        assert_eq!(safe_filename(""), "attachment");
    }

    fn checks(results: &[&str]) -> Option<String> {
        let headers = results
            .iter()
            .map(|v| serde_json::json!({"name": "Authentication-Results", "value": v}))
            .collect::<Vec<_>>();
        let p: Part = serde_json::from_value(serde_json::json!({"headers": headers})).unwrap();
        auth_warning(&p)
    }

    #[test]
    fn warns_only_on_gmails_own_failed_checks() {
        let ok = "mx.google.com; dkim=pass header.i=@x.se; spf=pass smtp.mailfrom=x.se; dmarc=pass (p=REJECT) header.from=x.se";
        assert_eq!(checks(&[ok]), None);
        let dmarc = "mx.google.com;\r\n       dkim=fail header.i=@bank.se; spf=pass; dmarc=fail (p=QUARANTINE) header.from=bank.se";
        assert!(checks(&[dmarc]).unwrap().contains("DMARC"));
        let both = "mx.google.com; spf=softfail smtp.mailfrom=x.se";
        assert!(checks(&[both]).unwrap().contains("SPF and DKIM"));
        // DKIM passing makes up for SPF failing, as it does for forwarded mail
        assert_eq!(checks(&["mx.google.com; dkim=pass; spf=fail"]), None);
        // a sender can't add a passing or failing result below Gmail's
        assert_eq!(checks(&[ok, "mx.google.com; dmarc=fail"]), None);
        assert_eq!(checks(&["evil.example; dmarc=fail"]), None);
    }
}
