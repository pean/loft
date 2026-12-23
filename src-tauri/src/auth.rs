//! Google sign-in for a desktop app: OAuth 2.0 authorization code flow with
//! PKCE and a loopback redirect to a temporary port on 127.0.0.1.
//! Refresh tokens are kept in the macOS Keychain; access tokens only in memory.

use std::collections::HashMap;
use std::path::Path;
use std::time::{Duration, Instant};

use base64::Engine;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use serde::Deserialize;
use sha2::{Digest, Sha256};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpListener;
use tokio::sync::Mutex;

pub const SCOPE: &str = "https://www.googleapis.com/auth/gmail.modify";
const AUTH_URL: &str = "https://accounts.google.com/o/oauth2/v2/auth";
const TOKEN_URL: &str = "https://oauth2.googleapis.com/token";
const KEYCHAIN_SERVICE: &str = "loft";
const SIGN_IN_TIMEOUT: Duration = Duration::from_secs(300);

#[derive(Debug, Clone)]
pub struct Client {
    pub id: String,
    pub secret: String,
}

#[derive(Deserialize)]
struct ClientFile {
    installed: Option<ClientFileInner>,
    web: Option<ClientFileInner>,
}

#[derive(Deserialize)]
struct ClientFileInner {
    client_id: String,
    client_secret: String,
}

/// The contents of a `client_secret.json`, put into release builds by CI
/// (`LOFT_GOOGLE_CLIENT`). Other builds have none and read `[google]` instead.
const EMBEDDED: Option<&str> = option_env!("LOFT_GOOGLE_CLIENT");

impl Client {
    /// The client from `path` if the config names one, else the built-in one.
    pub fn pick(path: Option<&Path>) -> Result<Client, String> {
        match (path, EMBEDDED.filter(|t| !t.trim().is_empty())) {
            (Some(path), _) => Self::load(path),
            (None, Some(text)) => Self::parse(text),
            (None, None) => Err("this build has no Google client: add a [google] section with client_secret = \"…/client_secret.json\" to the config".into()),
        }
    }

    pub fn load(path: &Path) -> Result<Client, String> {
        let text = std::fs::read_to_string(path)
            .map_err(|e| format!("can't read OAuth client {}: {e}", path.display()))?;
        Self::parse(&text).map_err(|e| format!("{}: {e}", path.display()))
    }

    pub fn parse(text: &str) -> Result<Client, String> {
        let f: ClientFile = serde_json::from_str(text).map_err(|e| e.to_string())?;
        let inner = f
            .installed
            .or(f.web)
            .ok_or("expected an \"installed\" (Desktop app) client")?;
        Ok(Client {
            id: inner.client_id,
            secret: inner.client_secret,
        })
    }
}

/// The PKCE verifier and its S256 challenge.
pub struct Pkce {
    pub verifier: String,
    pub challenge: String,
}

impl Pkce {
    pub fn new() -> Pkce {
        let verifier = URL_SAFE_NO_PAD.encode(random_bytes::<32>());
        let challenge = URL_SAFE_NO_PAD.encode(Sha256::digest(verifier.as_bytes()));
        Pkce {
            verifier,
            challenge,
        }
    }
}

fn random_bytes<const N: usize>() -> [u8; N] {
    rand::random()
}

pub fn auth_url(
    client: &Client,
    redirect: &str,
    challenge: &str,
    state: &str,
    email: &str,
) -> String {
    let q = [
        ("client_id", client.id.as_str()),
        ("redirect_uri", redirect),
        ("response_type", "code"),
        ("scope", SCOPE),
        ("code_challenge", challenge),
        ("code_challenge_method", "S256"),
        ("state", state),
        ("access_type", "offline"),
        ("prompt", "consent"),
        ("login_hint", email),
    ];
    let query: Vec<String> = q
        .iter()
        .map(|(k, v)| format!("{k}={}", encode(v)))
        .collect();
    format!("{AUTH_URL}?{}", query.join("&"))
}

fn encode(s: &str) -> String {
    let mut out = String::new();
    for b in s.bytes() {
        match b {
            b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'-' | b'_' | b'.' | b'~' => {
                out.push(b as char)
            }
            _ => out.push_str(&format!("%{b:02X}")),
        }
    }
    out
}

fn decode(s: &str) -> String {
    let bytes = s.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        match bytes[i] {
            b'%' if i + 2 < bytes.len() => {
                let hex = std::str::from_utf8(&bytes[i + 1..i + 3]).ok();
                match hex.and_then(|h| u8::from_str_radix(h, 16).ok()) {
                    Some(b) => {
                        out.push(b);
                        i += 3;
                        continue;
                    }
                    None => out.push(b'%'),
                }
            }
            b'+' => out.push(b' '),
            b => out.push(b),
        }
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

/// Parses the query of the redirect's request line: `GET /?code=…&state=… HTTP/1.1`.
pub fn parse_redirect(request_line: &str) -> HashMap<String, String> {
    let target = request_line.split_whitespace().nth(1).unwrap_or("");
    let query = target.split_once('?').map(|(_, q)| q).unwrap_or("");
    query
        .split('&')
        .filter_map(|kv| kv.split_once('='))
        .map(|(k, v)| (decode(k), decode(v)))
        .collect()
}

#[derive(Debug, Deserialize)]
struct TokenResponse {
    access_token: String,
    expires_in: u64,
    refresh_token: Option<String>,
}

#[derive(Clone)]
struct AccessToken {
    token: String,
    expires: Instant,
}

/// What a finished browser sign-in returns, before loft checks the address.
pub struct SignIn {
    pub refresh_token: String,
    pub access_token: String,
    pub expires_in: u64,
}

/// Opens Google's consent page through `open` and waits for the redirect.
pub async fn sign_in(
    http: &reqwest::Client,
    client: &Client,
    email: &str,
    open: impl FnOnce(&str) -> Result<(), String>,
) -> Result<SignIn, String> {
    let listener = TcpListener::bind("127.0.0.1:0")
        .await
        .map_err(|e| e.to_string())?;
    let port = listener.local_addr().map_err(|e| e.to_string())?.port();
    let redirect = format!("http://127.0.0.1:{port}");
    let pkce = Pkce::new();
    let state = URL_SAFE_NO_PAD.encode(random_bytes::<16>());
    open(&auth_url(client, &redirect, &pkce.challenge, &state, email))?;

    let params = tokio::time::timeout(SIGN_IN_TIMEOUT, async {
        loop {
            let (mut sock, _) = listener.accept().await.map_err(|e| e.to_string())?;
            let mut buf = vec![0u8; 8192];
            let n = sock.read(&mut buf).await.map_err(|e| e.to_string())?;
            let req = String::from_utf8_lossy(&buf[..n]).to_string();
            let line = req.lines().next().unwrap_or("").to_string();
            let params = parse_redirect(&line);
            if params.get("state") != Some(&state) {
                // a favicon request, or anything that isn't Google's reply to
                // this sign-in: refuse it and keep waiting
                let _ = sock
                    .write_all(b"HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n")
                    .await;
                continue;
            }
            let body = if params.contains_key("code") {
                "<!doctype html><title>loft</title><body style=\"font-family:system-ui;background:#1e1e2e;color:#cdd6f4;display:grid;place-items:center;height:90vh\">Signed in. You can close this tab and return to loft.</body>"
            } else {
                "<!doctype html><title>loft</title><body style=\"font-family:system-ui;background:#1e1e2e;color:#f38ba8;display:grid;place-items:center;height:90vh\">Sign-in was cancelled. Return to loft to try again.</body>"
            };
            let resp = format!(
                "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",
                body.len()
            );
            let _ = sock.write_all(resp.as_bytes()).await;
            return Ok::<_, String>(params);
        }
    })
    .await
    .map_err(|_| "sign-in timed out after 5 minutes".to_string())??;

    if let Some(err) = params.get("error") {
        return Err(format!("Google refused sign-in: {err}"));
    }
    let code = params.get("code").ok_or("no code in sign-in reply")?;

    let resp: TokenResponse = http
        .post(TOKEN_URL)
        .form(&[
            ("code", code.as_str()),
            ("client_id", &client.id),
            ("client_secret", &client.secret),
            ("redirect_uri", &redirect),
            ("grant_type", "authorization_code"),
            ("code_verifier", &pkce.verifier),
        ])
        .send()
        .await
        .map_err(|e| e.to_string())?
        .error_for_status()
        .map_err(|e| format!("token exchange failed: {e}"))?
        .json()
        .await
        .map_err(|e| e.to_string())?;
    let refresh_token = resp
        .refresh_token
        .ok_or("Google returned no refresh token")?;
    Ok(SignIn {
        refresh_token,
        access_token: resp.access_token,
        expires_in: resp.expires_in,
    })
}

/// Where refresh tokens are kept. The Keychain in the app; a map in tests.
pub trait TokenStore: Send + Sync {
    fn get(&self, email: &str) -> Option<String>;
    fn set(&self, email: &str, token: &str) -> Result<(), String>;
    fn delete(&self, email: &str);
}

/// All refresh tokens in one Keychain item (service `loft`, account
/// `tokens`), read once per launch and then kept in memory. macOS asks
/// about Keychain access per item and per read by a new build, so one item
/// read once means at most one prompt.
#[derive(Default)]
pub struct Keychain {
    tokens: std::sync::Mutex<Option<HashMap<String, String>>>,
    /// Accounts already looked up in the per-account items of older loft builds.
    legacy_checked: std::sync::Mutex<std::collections::HashSet<String>>,
}

const KEYCHAIN_ITEM: &str = "tokens";

impl Keychain {
    fn entry(name: &str) -> Option<keyring::Entry> {
        keyring::Entry::new(KEYCHAIN_SERVICE, name).ok()
    }

    fn with<T>(&self, f: impl FnOnce(&mut HashMap<String, String>) -> T) -> T {
        let mut guard = self.tokens.lock().unwrap();
        let map = guard.get_or_insert_with(|| {
            Self::entry(KEYCHAIN_ITEM)
                .and_then(|e| e.get_password().ok())
                .and_then(|j| serde_json::from_str(&j).ok())
                .unwrap_or_default()
        });
        f(map)
    }

    fn save(map: &HashMap<String, String>) -> Result<(), String> {
        let json = serde_json::to_string(map).map_err(|e| e.to_string())?;
        Self::entry(KEYCHAIN_ITEM)
            .ok_or("no Keychain")?
            .set_password(&json)
            .map_err(|e| format!("can't save to Keychain: {e}"))
    }

    /// A token kept by an older loft in its own item: moved into the one item.
    fn migrate(&self, email: &str) -> Option<String> {
        if !self
            .legacy_checked
            .lock()
            .unwrap()
            .insert(email.to_string())
        {
            return None;
        }
        let old = Self::entry(email)?;
        let token = old.get_password().ok()?;
        self.with(|m| {
            m.insert(email.to_string(), token.clone());
            Self::save(m)
        })
        .ok()?;
        let _ = old.delete_credential();
        Some(token)
    }
}

impl TokenStore for Keychain {
    fn get(&self, email: &str) -> Option<String> {
        self.with(|m| m.get(email).cloned())
            .or_else(|| self.migrate(email))
    }
    fn set(&self, email: &str, token: &str) -> Result<(), String> {
        self.with(|m| {
            m.insert(email.to_string(), token.to_string());
            Self::save(m)
        })
    }
    fn delete(&self, email: &str) {
        self.with(|m| {
            if m.remove(email).is_some() {
                let _ = Self::save(m);
            }
        });
        if let Some(old) = Self::entry(email) {
            let _ = old.delete_credential();
        }
    }
}

#[derive(Debug, Clone, PartialEq)]
pub enum TokenError {
    /// No refresh token, or Google revoked it: the account must sign in again.
    SignInNeeded,
    Other(String),
}

impl std::fmt::Display for TokenError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            TokenError::SignInNeeded => write!(f, "Google sign-in needed"),
            TokenError::Other(e) => write!(f, "{e}"),
        }
    }
}

/// Hands out access tokens, refreshing them from the stored refresh token.
pub struct Tokens {
    store: Box<dyn TokenStore>,
    cache: Mutex<HashMap<String, AccessToken>>,
}

impl Tokens {
    pub fn new(store: Box<dyn TokenStore>) -> Tokens {
        Tokens {
            store,
            cache: Mutex::new(HashMap::new()),
        }
    }

    pub fn has_refresh_token(&self, email: &str) -> bool {
        self.store.get(email).is_some()
    }

    pub async fn remember(&self, email: &str, s: &SignIn) -> Result<(), String> {
        self.store.set(email, &s.refresh_token)?;
        self.cache.lock().await.insert(
            email.to_string(),
            AccessToken {
                token: s.access_token.clone(),
                expires: Instant::now() + Duration::from_secs(s.expires_in),
            },
        );
        Ok(())
    }

    /// Removes the account's tokens, from the Keychain too.
    pub fn forget(&self, email: &str) {
        self.store.delete(email);
        self.invalidate(email);
    }

    /// Drops the cached access token, so the next call refreshes it.
    pub fn invalidate(&self, email: &str) {
        if let Ok(mut c) = self.cache.try_lock() {
            c.remove(email);
        }
    }

    pub async fn access_token(
        &self,
        http: &reqwest::Client,
        client: &Client,
        email: &str,
    ) -> Result<String, TokenError> {
        if let Some(t) = self.cache.lock().await.get(email)
            && t.expires > Instant::now() + Duration::from_secs(60)
        {
            return Ok(t.token.clone());
        }
        let refresh = self.store.get(email).ok_or(TokenError::SignInNeeded)?;
        let resp = http
            .post(TOKEN_URL)
            .form(&[
                ("client_id", client.id.as_str()),
                ("client_secret", &client.secret),
                ("refresh_token", &refresh),
                ("grant_type", "refresh_token"),
            ])
            .send()
            .await
            .map_err(|e| TokenError::Other(e.to_string()))?;
        if resp.status() == reqwest::StatusCode::BAD_REQUEST
            || resp.status() == reqwest::StatusCode::UNAUTHORIZED
        {
            // invalid_grant: revoked or expired refresh token
            return Err(TokenError::SignInNeeded);
        }
        let resp: TokenResponse = resp
            .error_for_status()
            .map_err(|e| TokenError::Other(e.to_string()))?
            .json()
            .await
            .map_err(|e| TokenError::Other(e.to_string()))?;
        let token = AccessToken {
            token: resp.access_token,
            expires: Instant::now() + Duration::from_secs(resp.expires_in),
        };
        self.cache
            .lock()
            .await
            .insert(email.to_string(), token.clone());
        Ok(token.token)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_desktop_client() {
        let c = Client::parse(r#"{"installed":{"client_id":"id.apps","client_secret":"s3","redirect_uris":["http://localhost"]}}"#).unwrap();
        assert_eq!(c.id, "id.apps");
        assert_eq!(c.secret, "s3");
    }

    #[test]
    fn rejects_unknown_client_file() {
        assert!(Client::parse(r#"{"other":{}}"#).is_err());
    }

    #[test]
    fn pkce_challenge_is_s256_of_verifier() {
        let p = Pkce::new();
        assert_eq!(
            p.challenge,
            URL_SAFE_NO_PAD.encode(Sha256::digest(p.verifier.as_bytes()))
        );
        assert!(p.verifier.len() >= 43);
    }

    #[test]
    fn auth_url_carries_pkce_and_hint() {
        let c = Client {
            id: "id".into(),
            secret: "s".into(),
        };
        let u = auth_url(&c, "http://127.0.0.1:5000", "chal", "st", "me@acme.example");
        assert!(u.starts_with(AUTH_URL));
        assert!(u.contains("redirect_uri=http%3A%2F%2F127.0.0.1%3A5000"));
        assert!(u.contains("code_challenge=chal&code_challenge_method=S256"));
        assert!(u.contains("login_hint=me%40acme.example"));
        assert!(u.contains("scope=https%3A%2F%2Fwww.googleapis.com%2Fauth%2Fgmail.modify"));
    }

    #[test]
    fn parses_redirect_line() {
        let p = parse_redirect("GET /?state=a%2Bb&code=4%2F0Ab HTTP/1.1");
        assert_eq!(p.get("code").map(String::as_str), Some("4/0Ab"));
        assert_eq!(p.get("state").map(String::as_str), Some("a+b"));
        assert!(parse_redirect("GET /favicon.ico HTTP/1.1").is_empty());
    }
}
