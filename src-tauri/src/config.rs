//! loft's one config file, `~/.config/loft/config.toml`, managed by hand like
//! any dotfile. loft never writes it. Secrets stay out of it: refresh tokens
//! live in the Keychain and the OAuth client JSON is referenced by path.

use std::collections::{BTreeMap, HashSet};
use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Serialize)]
pub struct Config {
    /// The Google client file from `[google]`. Without it, loft uses the
    /// client built into the release build.
    pub client_secret: Option<PathBuf>,
    pub accounts: Vec<Account>,
    pub poll_seconds: u64,
    /// Key pressed after `M` → label name, applied in the conversation's own account.
    pub label_keys: BTreeMap<String, String>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct Account {
    pub email: String,
    pub group: String,
    pub name: String,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct RawConfig {
    google: Option<RawGoogle>,
    #[serde(default, rename = "account")]
    accounts: Vec<RawAccount>,
    #[serde(default)]
    sync: RawSync,
    #[serde(default)]
    label_keys: BTreeMap<String, String>,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct RawGoogle {
    client_secret: String,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct RawAccount {
    email: String,
    group: String,
    name: String,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct RawSync {
    #[serde(default = "default_poll")]
    poll_seconds: u64,
}

impl Default for RawSync {
    fn default() -> Self {
        RawSync {
            poll_seconds: default_poll(),
        }
    }
}

fn default_poll() -> u64 {
    60
}

pub fn default_path() -> PathBuf {
    if let Ok(p) = std::env::var("LOFT_CONFIG") {
        return PathBuf::from(p);
    }
    home().join(".config/loft/config.toml")
}

fn home() -> PathBuf {
    dirs::home_dir().unwrap_or_else(|| PathBuf::from("/"))
}

pub fn load(path: &Path) -> Result<Config, String> {
    let text =
        std::fs::read_to_string(path).map_err(|e| format!("can't read {}: {e}", path.display()))?;
    parse(&text, &home()).map_err(|e| format!("{}: {e}", path.display()))
}

pub fn parse(text: &str, home: &Path) -> Result<Config, String> {
    let raw: RawConfig = toml::from_str(text).map_err(|e| e.to_string())?;

    if raw.accounts.is_empty() {
        return Err("no [[account]] blocks".into());
    }
    let mut emails = HashSet::new();
    let mut names = HashSet::new();
    let mut accounts = Vec::new();
    for a in raw.accounts {
        let email = a.email.trim().to_lowercase();
        if !email.contains('@') {
            return Err(format!("account email {:?} is not an address", a.email));
        }
        if a.group.trim().is_empty() || a.name.trim().is_empty() {
            return Err(format!("account {email} needs both group and name"));
        }
        if !emails.insert(email.clone()) {
            return Err(format!("account {email} is listed twice"));
        }
        if !names.insert(a.name.trim().to_string()) {
            return Err(format!("account name {:?} is used twice", a.name));
        }
        accounts.push(Account {
            email,
            group: a.group.trim().into(),
            name: a.name.trim().into(),
        });
    }

    if raw.sync.poll_seconds < 15 {
        return Err("sync.poll_seconds must be at least 15".into());
    }

    for (key, label) in &raw.label_keys {
        if key.chars().count() != 1 {
            return Err(format!("label key {key:?} must be a single character"));
        }
        if label.trim().is_empty() {
            return Err(format!("label key {key:?} has an empty label"));
        }
    }

    Ok(Config {
        client_secret: raw.google.map(|g| expand_tilde(&g.client_secret, home)),
        accounts,
        poll_seconds: raw.sync.poll_seconds,
        label_keys: raw.label_keys,
    })
}

fn expand_tilde(p: &str, home: &Path) -> PathBuf {
    match p.strip_prefix("~/") {
        Some(rest) => home.join(rest),
        None if p == "~" => home.to_path_buf(),
        None => PathBuf::from(p),
    }
}

impl Config {
    pub fn account(&self, email: &str) -> Option<&Account> {
        self.accounts.iter().find(|a| a.email == email)
    }

    /// The account, or why a command can't use it.
    pub fn require(&self, email: &str) -> Result<&Account, String> {
        self.account(email)
            .ok_or_else(|| format!("{email} is not in the config"))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const OK: &str = r#"
[google]
client_secret = "~/.config/loft/client_secret.json"

[[account]]
email = "Me@Acme.example"
group = "Work"
name = "Acme"

[[account]]
email = "me@gmail.com"
group = "Personal"
name = "Private"

[label_keys]
r = "Receipts"
"#;

    fn home() -> PathBuf {
        PathBuf::from("/Users/p")
    }

    #[test]
    fn parses_accounts_and_defaults() {
        let c = parse(OK, &home()).unwrap();
        assert_eq!(
            c.client_secret,
            Some(PathBuf::from("/Users/p/.config/loft/client_secret.json"))
        );
        assert_eq!(c.accounts.len(), 2);
        assert_eq!(c.accounts[0].email, "me@acme.example");
        assert_eq!(c.accounts[0].group, "Work");
        assert_eq!(c.poll_seconds, 60);
        assert_eq!(c.label_keys.get("r").map(String::as_str), Some("Receipts"));
    }

    #[test]
    fn rejects_duplicate_email() {
        let t = OK.replace("me@gmail.com", "me@acme.example");
        assert!(parse(&t, &home()).unwrap_err().contains("listed twice"));
    }

    #[test]
    fn rejects_duplicate_name() {
        let t = OK.replace("\"Private\"", "\"Acme\"");
        assert!(parse(&t, &home()).unwrap_err().contains("used twice"));
    }

    #[test]
    fn rejects_long_label_key() {
        let t = OK.replace("r = \"Receipts\"", "re = \"Receipts\"");
        assert!(parse(&t, &home()).unwrap_err().contains("single character"));
    }

    #[test]
    fn rejects_unknown_keys() {
        let t = format!("{OK}\n[extra]\nx = 1\n");
        assert!(parse(&t, &home()).is_err());
    }

    #[test]
    fn rejects_fast_polling() {
        let t = format!("{OK}\n[sync]\npoll_seconds = 5\n");
        assert!(parse(&t, &home()).unwrap_err().contains("at least 15"));
    }

    #[test]
    fn google_section_is_optional() {
        let t = "[[account]]\nemail = \"a@b.example\"\ngroup = \"G\"\nname = \"N\"\n";
        assert_eq!(parse(t, &home()).unwrap().client_secret, None);
    }

    #[test]
    fn needs_accounts() {
        let t = "[google]\nclient_secret = \"/x.json\"\n";
        assert!(parse(t, &home()).unwrap_err().contains("no [[account]]"));
    }
}
