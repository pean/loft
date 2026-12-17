//! Builds the RFC 5322 message Gmail drafts and sends: the Markdown you wrote
//! as text/plain, its rendering as text/html, and attachments.

use base64::Engine;
use base64::engine::general_purpose::STANDARD;

pub struct Outgoing<'a> {
    pub from: &'a str,
    /// Your name as Gmail sends it; empty sends the bare address.
    pub from_name: &'a str,
    /// RFC 5322 date, from `date_header`.
    pub date: &'a str,
    pub to: &'a str,
    pub cc: &'a str,
    pub subject: &'a str,
    pub in_reply_to: &'a str,
    pub references: &'a str,
    pub text: &'a str,
    pub html: &'a str,
    pub attachments: Vec<File>,
}

pub struct File {
    pub name: String,
    pub mime_type: String,
    pub bytes: Vec<u8>,
}

/// A header value, as an RFC 2047 encoded-word when it isn't plain ASCII.
fn word(s: &str) -> String {
    if s.is_ascii() && !s.contains("=?") {
        s.to_string()
    } else {
        format!("=?UTF-8?B?{}?=", STANDARD.encode(s.as_bytes()))
    }
}

/// An address list as typed ("Anna Lind <a@x.se>, b@y.se"), with
/// non-ASCII names encoded and the addresses left alone.
pub fn addresses(list: &str) -> String {
    split(list)
        .iter()
        .map(|a| match (a.rfind('<'), a.rfind('>')) {
            (Some(s), Some(e)) if s < e => {
                let name = a[..s].trim().trim_matches('"').trim();
                let addr = a[s + 1..e].trim();
                if name.is_empty() {
                    addr.to_string()
                } else if name.is_ascii() {
                    format!("\"{}\" <{addr}>", name.replace('"', ""))
                } else {
                    format!("{} <{addr}>", word(name))
                }
            }
            _ => a.trim().to_string(),
        })
        .collect::<Vec<_>>()
        .join(", ")
}

/// Splits on commas and semicolons outside quotes and angle brackets.
fn split(list: &str) -> Vec<String> {
    let (mut out, mut cur) = (Vec::new(), String::new());
    let (mut quoted, mut angle) = (false, false);
    for c in list.chars() {
        match c {
            '"' => quoted = !quoted,
            '<' => angle = true,
            '>' => angle = false,
            ',' | ';' if !quoted && !angle => {
                out.push(std::mem::take(&mut cur));
                continue;
            }
            _ => {}
        }
        cur.push(c);
    }
    out.push(cur);
    out.into_iter()
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
        .collect()
}

/// The bare addresses in a list, lowercased.
pub fn emails(list: &str) -> Vec<String> {
    split(list)
        .iter()
        .map(|a| match (a.rfind('<'), a.rfind('>')) {
            (Some(s), Some(e)) if s < e => a[s + 1..e].trim().to_ascii_lowercase(),
            _ => a.trim().to_ascii_lowercase(),
        })
        .collect()
}

fn base64_lines(bytes: &[u8]) -> String {
    let b = STANDARD.encode(bytes);
    let mut out = String::with_capacity(b.len() + b.len() / 76 * 2);
    for chunk in b.as_bytes().chunks(76) {
        out.push_str(std::str::from_utf8(chunk).unwrap_or(""));
        out.push_str("\r\n");
    }
    out
}

/// `Name <address>`, with the name quoted or encoded as it needs.
fn mailbox(name: &str, email: &str) -> String {
    let name = clean(name);
    let name = name.trim();
    let email = clean(email);
    if name.is_empty() {
        email
    } else if !name.is_ascii() {
        format!("{} <{email}>", word(name))
    } else if name
        .chars()
        .all(|c| c.is_ascii_alphanumeric() || " !#$%&'*+-/=?^_`{|}~".contains(c))
    {
        format!("{name} <{email}>")
    } else {
        format!(
            "\"{}\" <{email}>",
            name.replace('\\', "\\\\").replace('"', "\\\"")
        )
    }
}

/// RFC 2045 quoted-printable, CRLF line ends, lines at most 76 long.
fn quoted_printable(text: &str) -> String {
    let mut out = String::with_capacity(text.len() + text.len() / 8);
    let text = text.replace("\r\n", "\n");
    for line in text.split('\n') {
        let bytes = line.as_bytes();
        let mut len = 0;
        for (i, &b) in bytes.iter().enumerate() {
            let last = i + 1 == bytes.len();
            let plain = (b == b'\t' || (32..=126).contains(&b))
                && b != b'='
                && !(last && (b == b' ' || b == b'\t'));
            let piece = if plain {
                (b as char).to_string()
            } else {
                format!("={b:02X}")
            };
            // leave room for the soft break "="
            if len + piece.len() > 75 {
                out.push_str("=\r\n");
                len = 0;
            }
            len += piece.len();
            out.push_str(&piece);
        }
        out.push_str("\r\n");
    }
    out
}

/// Now, as an RFC 5322 date in UTC.
pub fn date_header(unix: u64) -> String {
    const DAYS: [&str; 7] = ["Thu", "Fri", "Sat", "Sun", "Mon", "Tue", "Wed"];
    const MONTHS: [&str; 12] = [
        "Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec",
    ];
    let days = (unix / 86_400) as i64;
    let secs = unix % 86_400;
    // civil from days (Howard Hinnant)
    let z = days + 719_468;
    let era = z.div_euclid(146_097);
    let doe = z - era * 146_097;
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let day = doy - (153 * mp + 2) / 5 + 1;
    let month = if mp < 10 { mp + 3 } else { mp - 9 };
    let year = yoe + era * 400 + i64::from(month <= 2);
    format!(
        "{}, {day} {} {year} {:02}:{:02}:{:02} +0000",
        DAYS[(days % 7) as usize],
        MONTHS[(month - 1) as usize],
        secs / 3600,
        secs / 60 % 60,
        secs % 60
    )
}

/// Header-safe: no line breaks a typed value could use to add headers.
fn clean(s: &str) -> String {
    s.replace(['\r', '\n'], " ")
}

fn filename_param(name: &str) -> String {
    let name = clean(name).replace('"', "");
    if name.is_ascii() {
        format!("filename=\"{name}\"")
    } else {
        let enc: String = name
            .bytes()
            .map(|b| match b {
                b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'.' | b'-' | b'_' => {
                    (b as char).to_string()
                }
                _ => format!("%{b:02X}"),
            })
            .collect();
        format!("filename*=UTF-8''{enc}")
    }
}

pub fn build(m: &Outgoing, boundary: &str) -> Vec<u8> {
    let mut h = String::new();
    h += &format!("From: {}\r\n", mailbox(m.from_name, m.from));
    h += &format!("Date: {}\r\n", clean(m.date));
    if !m.to.trim().is_empty() {
        h += &format!("To: {}\r\n", addresses(&clean(m.to)));
    }
    if !m.cc.trim().is_empty() {
        h += &format!("Cc: {}\r\n", addresses(&clean(m.cc)));
    }
    h += &format!("Subject: {}\r\n", word(&clean(m.subject)));
    if !m.in_reply_to.is_empty() {
        h += &format!("In-Reply-To: {}\r\n", clean(m.in_reply_to));
        let refs = format!("{} {}", m.references, m.in_reply_to);
        h += &format!("References: {}\r\n", clean(refs.trim()));
    }
    h += "MIME-Version: 1.0\r\n";

    let alt = format!("alt-{boundary}");
    let mut body = String::new();
    body += &format!(
        "--{alt}\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Transfer-Encoding: quoted-printable\r\n\r\n"
    );
    // Text parts as quoted-printable: spam filters score base64 text as
    // "disguised", and a full HTML document over a bare fragment.
    body += &quoted_printable(m.text);
    body += &format!(
        "--{alt}\r\nContent-Type: text/html; charset=utf-8\r\nContent-Transfer-Encoding: quoted-printable\r\n\r\n"
    );
    body += &quoted_printable(&format!(
        "<!DOCTYPE html>\n<html><head><meta charset=\"utf-8\"></head><body>\n{}\n</body></html>",
        m.html
    ));
    body += &format!("--{alt}--\r\n");

    if m.attachments.is_empty() {
        h += &format!("Content-Type: multipart/alternative; boundary=\"{alt}\"\r\n\r\n");
        return (h + &body).into_bytes();
    }
    let mix = format!("mix-{boundary}");
    h += &format!("Content-Type: multipart/mixed; boundary=\"{mix}\"\r\n\r\n");
    let mut out = h;
    out += &format!(
        "--{mix}\r\nContent-Type: multipart/alternative; boundary=\"{alt}\"\r\n\r\n{body}"
    );
    for f in &m.attachments {
        out += &format!(
            "--{mix}\r\nContent-Type: {}\r\nContent-Disposition: attachment; {}\r\nContent-Transfer-Encoding: base64\r\n\r\n",
            clean(&f.mime_type),
            filename_param(&f.name)
        );
        out += &base64_lines(&f.bytes);
    }
    out += &format!("--{mix}--\r\n");
    out.into_bytes()
}

/// A MIME type from a file name, for attachments from disk.
pub fn guess_type(name: &str) -> &'static str {
    let ext = name.rsplit('.').next().unwrap_or("").to_ascii_lowercase();
    match ext.as_str() {
        "pdf" => "application/pdf",
        "png" => "image/png",
        "jpg" | "jpeg" => "image/jpeg",
        "gif" => "image/gif",
        "webp" => "image/webp",
        "heic" => "image/heic",
        "svg" => "image/svg+xml",
        "txt" | "md" => "text/plain",
        "csv" => "text/csv",
        "html" | "htm" => "text/html",
        "zip" => "application/zip",
        "doc" => "application/msword",
        "docx" => "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "xls" => "application/vnd.ms-excel",
        "xlsx" => "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "ppt" => "application/vnd.ms-powerpoint",
        "pptx" => "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "ics" => "text/calendar",
        "mp4" => "video/mp4",
        "mov" => "video/quicktime",
        "mp3" => "audio/mpeg",
        _ => "application/octet-stream",
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn msg(attachments: Vec<File>) -> String {
        let m = Outgoing {
            from: "me@acme.example",
            from_name: "Peter Ek",
            date: "Thu, 17 Dec 2026 10:08:40 +0000",
            to: "Åsa Ek <asa@x.se>, bo@x.se",
            cc: "",
            subject: "Räksmörgås\r\nBcc: evil@x.example",
            in_reply_to: "<a1@mail>",
            references: "<a0@mail>",
            text: "**hi**",
            html: "<p><strong>hi</strong></p>",
            attachments,
        };
        String::from_utf8(build(&m, "b1")).unwrap()
    }

    #[test]
    fn encodes_headers_and_blocks_header_injection() {
        let s = msg(vec![]);
        assert!(s.contains("To: =?UTF-8?B?w4VzYSBFaw==?= <asa@x.se>, bo@x.se\r\n"));
        assert!(s.contains("Subject: =?UTF-8?B?"));
        assert!(!s.contains("\r\nBcc:"));
        assert!(s.contains("In-Reply-To: <a1@mail>\r\nReferences: <a0@mail> <a1@mail>\r\n"));
        assert!(s.contains("Content-Type: multipart/alternative; boundary=\"alt-b1\""));
        assert!(s.contains(
            "From: Peter Ek <me@acme.example>\r\nDate: Thu, 17 Dec 2026 10:08:40 +0000\r\n"
        ));
        assert!(s.contains("quoted-printable\r\n\r\n**hi**\r\n"));
        assert!(s.contains("<html><head>"));
        assert!(!s.contains("Content-Transfer-Encoding: base64\r\n\r\n"));
    }

    #[test]
    fn quotes_names_and_encodes_quoted_printable() {
        assert_eq!(mailbox("Ek, Bo", "b@x.se"), "\"Ek, Bo\" <b@x.se>");
        assert_eq!(mailbox("", "b@x.se"), "b@x.se");
        assert!(mailbox("Åsa", "a@x.se").starts_with("=?UTF-8?B?"));
        assert_eq!(quoted_printable("a=b ö \nx"), "a=3Db =C3=B6=20\r\nx\r\n");
        let long = quoted_printable(&"x".repeat(200));
        assert!(long.split("\r\n").all(|l| l.len() <= 76));
        assert_eq!(long.replace("=\r\n", "").trim_end(), "x".repeat(200));
    }

    #[test]
    fn writes_dates() {
        assert_eq!(date_header(0), "Thu, 1 Jan 1970 00:00:00 +0000");
        assert_eq!(
            date_header(1_797_502_120),
            "Thu, 17 Dec 2026 10:08:40 +0000"
        );
    }

    #[test]
    fn adds_attachments_in_a_mixed_part() {
        let s = msg(vec![File {
            name: "kvitto ö.pdf".into(),
            mime_type: "application/pdf".into(),
            bytes: vec![1, 2, 3],
        }]);
        assert!(s.contains("Content-Type: multipart/mixed; boundary=\"mix-b1\""));
        assert!(s.contains("filename*=UTF-8''kvitto%20%C3%B6.pdf"));
        assert!(s.contains("AQID\r\n--mix-b1--"));
    }

    #[test]
    fn reads_addresses() {
        assert_eq!(
            emails("\"Ek, Bo\" <Bo@X.se>; anna@x.se"),
            ["bo@x.se", "anna@x.se"]
        );
        assert_eq!(guess_type("a.PDF"), "application/pdf");
    }
}
