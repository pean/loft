//! What every command shares: the config, tokens, caches and prefs.

use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::{Arc, Mutex, RwLock};

use serde::Serialize;

use crate::auth::{Client, TokenError, Tokens};
use crate::config::{Account, Config};
use crate::gmail::ApiError;
use crate::{config, prefs, store};

pub(crate) struct Loaded {
    config: Config,
    client: Client,
}

pub(crate) struct AppState {
    pub(crate) path: PathBuf,
    pub(crate) loaded: RwLock<Result<Loaded, String>>,
    pub(crate) tokens: Tokens,
    pub(crate) http: reqwest::Client,
    /// Each account's threads, loaded from disk once, then kept current
    /// through Gmail's history. Locked while one sync runs.
    pub(crate) accounts: Mutex<HashMap<String, Arc<tokio::sync::Mutex<store::AccountState>>>>,
    pub(crate) disk: store::Disk,
    pub(crate) images_path: PathBuf,
    pub(crate) images: Mutex<prefs::Images>,
    /// Files you picked in the attach dialog: the only files loft will read.
    pub(crate) picked: Mutex<std::collections::HashSet<PathBuf>>,
    /// Each account's name from Gmail's Send mail as setting.
    pub(crate) names: Mutex<HashMap<String, String>>,
}

impl AppState {
    /// Reads the config file. An account removed from it since the last load
    /// is signed out: its refresh token leaves the Keychain.
    pub(crate) fn load(&self) {
        let loaded = config::load(&self.path).and_then(|config| {
            Client::pick(config.client_secret.as_deref()).map(|client| Loaded { config, client })
        });
        let mut current = self.loaded.write().unwrap();
        if let (Ok(old), Ok(new)) = (&*current, &loaded) {
            for a in &old.config.accounts {
                if new.config.account(&a.email).is_none() {
                    self.tokens.forget(&a.email);
                    self.accounts.lock().unwrap().remove(&a.email);
                    self.disk.forget(&a.email);
                }
            }
        }
        *current = loaded;
    }

    pub(crate) fn account(&self, email: &str) -> Arc<tokio::sync::Mutex<store::AccountState>> {
        self.accounts
            .lock()
            .unwrap()
            .entry(email.to_string())
            .or_insert_with(|| Arc::new(tokio::sync::Mutex::new(self.disk.load_state(email))))
            .clone()
    }

    /// The config's accounts that are signed in.
    pub(crate) fn signed_in<'a>(
        &'a self,
        config: &'a Config,
    ) -> impl Iterator<Item = &'a Account> + 'a {
        config
            .accounts
            .iter()
            .filter(|a| self.tokens.has_refresh_token(&a.email))
    }

    /// A Gmail failure as the message to show; a rejected token is dropped.
    pub(crate) fn api_error(&self, account: &str, e: ApiError) -> String {
        api_problem(self, account, e).message
    }

    /// A copy of what the commands need, so no lock is held across an await.
    pub(crate) fn snapshot(&self) -> Result<(Config, Client), String> {
        match &*self.loaded.read().unwrap() {
            Ok(l) => Ok((l.config.clone(), l.client.clone())),
            Err(e) => Err(e.clone()),
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct Problem {
    pub(crate) account: String,
    pub(crate) message: String,
    /// The fix is signing in again.
    pub(crate) sign_in: bool,
}

pub(crate) async fn token_for(
    state: &AppState,
    client: &Client,
    email: &str,
) -> Result<String, Problem> {
    state
        .tokens
        .access_token(&state.http, client, email)
        .await
        .map_err(|e| Problem {
            account: email.to_string(),
            sign_in: e == TokenError::SignInNeeded,
            message: e.to_string(),
        })
}

pub(crate) fn api_problem(state: &AppState, email: &str, e: ApiError) -> Problem {
    let sign_in = matches!(e, ApiError::Unauthorized);
    if sign_in {
        state.tokens.invalidate(email);
    }
    Problem {
        account: email.to_string(),
        message: e.to_string(),
        sign_in,
    }
}

/// Checks the account is in the config and hands out its access token.
pub(crate) async fn token(state: &AppState, account: &str) -> Result<String, String> {
    let (config, client) = state.snapshot()?;
    config.require(account)?;
    token_for(state, &client, account)
        .await
        .map_err(|p| p.message)
}
