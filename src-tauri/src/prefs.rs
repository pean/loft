//! Choices loft remembers for you that aren't config: which senders may
//! show remote images. Kept in `~/.local/state/loft/images.json`.

use std::collections::BTreeSet;
use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};

#[derive(Debug, Default, Serialize, Deserialize, PartialEq)]
pub struct Images {
    /// Lowercased sender addresses. Remote images are off for everyone else.
    /// Files from before images were off by default only have `off`, which
    /// is ignored on purpose: nobody starts out allowed.
    #[serde(default)]
    pub allowed: BTreeSet<String>,
}

pub fn default_path() -> PathBuf {
    let state = std::env::var_os("XDG_STATE_HOME")
        .map(PathBuf::from)
        .unwrap_or_else(|| {
            dirs::home_dir()
                .unwrap_or_else(|| PathBuf::from("/"))
                .join(".local/state")
        });
    state.join("loft/images.json")
}

/// Folded sidebar sections, kept in `folded.json` beside the images file.
/// A file, not the web view's storage: WebKit can drop that on a hard quit.
pub fn folded_path(images: &Path) -> PathBuf {
    images.with_file_name("folded.json")
}

pub fn load_folded(path: &Path) -> Vec<String> {
    std::fs::read_to_string(path)
        .ok()
        .and_then(|t| serde_json::from_str(&t).ok())
        .unwrap_or_default()
}

pub fn save_folded(path: &Path, keys: &[String]) -> Result<(), String> {
    if let Some(dir) = path.parent() {
        std::fs::create_dir_all(dir).map_err(|e| e.to_string())?;
    }
    let tmp = path.with_extension("json.tmp");
    let text = serde_json::to_string(keys).map_err(|e| e.to_string())?;
    std::fs::write(&tmp, text).map_err(|e| e.to_string())?;
    std::fs::rename(&tmp, path).map_err(|e| format!("can't save {}: {e}", path.display()))
}

impl Images {
    /// A missing or unreadable file means images off for everyone.
    pub fn load(path: &Path) -> Images {
        std::fs::read_to_string(path)
            .ok()
            .and_then(|t| serde_json::from_str(&t).ok())
            .unwrap_or_default()
    }

    pub fn set(&mut self, sender: &str, on: bool) {
        let s = sender.trim().to_ascii_lowercase();
        if on {
            self.allowed.insert(s);
        } else {
            self.allowed.remove(&s);
        }
    }

    pub fn save(&self, path: &Path) -> Result<(), String> {
        if let Some(dir) = path.parent() {
            std::fs::create_dir_all(dir).map_err(|e| e.to_string())?;
        }
        let tmp = path.with_extension("json.tmp");
        let text = serde_json::to_string_pretty(self).map_err(|e| e.to_string())?;
        std::fs::write(&tmp, text).map_err(|e| e.to_string())?;
        std::fs::rename(&tmp, path).map_err(|e| format!("can't save {}: {e}", path.display()))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn remembers_senders_with_images_allowed() {
        let dir = std::env::temp_dir().join(format!("loft-prefs-{}", std::process::id()));
        let path = dir.join("loft/images.json");
        assert_eq!(Images::load(&path), Images::default());
        let mut p = Images::default();
        p.set("News@Shop.example", true);
        p.set("anna@x.se", true);
        p.set("anna@x.se", false);
        p.save(&path).unwrap();
        let back = Images::load(&path);
        assert_eq!(
            back.allowed.iter().collect::<Vec<_>>(),
            ["news@shop.example"]
        );
        std::fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn old_images_off_choices_are_dropped() {
        let dir = std::env::temp_dir().join(format!("loft-prefs-old-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let path = dir.join("images.json");
        std::fs::write(&path, r#"{"off":["news@shop.example"]}"#).unwrap();
        assert_eq!(Images::load(&path), Images::default());
        std::fs::remove_dir_all(dir).unwrap();
    }
}
