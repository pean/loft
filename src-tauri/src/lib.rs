mod accounts;
mod address;
mod auth;
mod compose;
mod config;
mod gmail;
mod links;
mod mail;
mod menu;
mod message;
mod mime;
mod notify;
mod prefs;
mod reading;
mod snooze;
mod state;
mod store;
mod updates;
mod writing;

use std::collections::HashMap;
use std::sync::{Mutex, RwLock};

use auth::Tokens;
use state::AppState;

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    let state = AppState {
        path: config::default_path(),
        loaded: RwLock::new(Err("not loaded".into())),
        tokens: Tokens::new(Box::new(auth::Keychain::default())),
        http: reqwest::Client::builder()
            .user_agent(concat!("loft/", env!("CARGO_PKG_VERSION")))
            .https_only(true)
            .build()
            .expect("http client"),
        accounts: Mutex::new(HashMap::new()),
        disk: store::Disk::new(store::Disk::default_root()),
        images: Mutex::new(prefs::Images::load(&prefs::default_path())),
        images_path: prefs::default_path(),
        picked: Mutex::new(Default::default()),
        names: Mutex::new(Default::default()),
    };
    state.load();
    let mut builder = tauri::Builder::default()
        .plugin(tauri_plugin_opener::init())
        .plugin(tauri_plugin_dialog::init())
        .plugin(tauri_plugin_notification::init())
        .plugin(links::links_to_browser());
    if let Some(key) = updates::PUBKEY {
        builder = builder
            .plugin(tauri_plugin_updater::Builder::new().pubkey(key).build())
            .on_menu_event(|app, event| {
                let channel = updates::Channel::load(&updates::channel_path());
                let channel = match event.id().as_ref() {
                    "check-updates" => channel,
                    // the menu item has already flipped its tick
                    "dev-channel" => {
                        let new = channel.other();
                        if new.save(&updates::channel_path()).is_err() {
                            return;
                        }
                        new
                    }
                    _ => return,
                };
                tauri::async_runtime::spawn(updates::check(app.clone(), channel, true));
            });
    }
    builder
        .menu(menu::menu)
        .manage(state)
        .setup(|app| {
            tauri::async_runtime::spawn(reading::prefetch(app.handle().clone()));
            tauri::async_runtime::spawn(notify::watch(app.handle().clone()));
            if updates::PUBKEY.is_some() {
                let app = app.handle().clone();
                tauri::async_runtime::spawn(async move {
                    tokio::time::sleep(std::time::Duration::from_secs(10)).await;
                    let channel = updates::Channel::load(&updates::channel_path());
                    updates::check(app, channel, false).await;
                });
            }
            Ok(())
        })
        .invoke_handler(tauri::generate_handler![
            accounts::app_state,
            accounts::reload_config,
            accounts::sign_in,
            mail::inbox,
            mail::starred,
            mail::inbox_cached,
            mail::search,
            reading::folded,
            reading::set_folded,
            writing::pick_files,
            writing::save_draft,
            writing::send_draft,
            writing::open_draft,
            mail::modify_labels,
            mail::trash,
            mail::labels,
            mail::create_label,
            snooze::snooze_label,
            snooze::snoozed,
            mail::label_threads,
            reading::thread,
            reading::images_allowed,
            reading::set_images,
            links::open_link,
            links::open_in_gmail,
            links::open_attachment,
            links::download_attachments
        ])
        .build(tauri::generate_context!())
        .expect("error while building loft")
        .run(|app, event| keep_running(app, &event));
}

/// Closing the window leaves loft running, so that it can tell you about new
/// mail; a click on the Dock icon brings the window back and Cmd-Q quits.
#[cfg(target_os = "macos")]
fn keep_running(app: &tauri::AppHandle, event: &tauri::RunEvent) {
    use tauri::{Manager, RunEvent, WindowEvent};
    match event {
        RunEvent::WindowEvent {
            label,
            event: WindowEvent::CloseRequested { api, .. },
            ..
        } if label == "main" => {
            api.prevent_close();
            if let Some(w) = app.get_webview_window("main") {
                let _ = w.hide();
            }
        }
        RunEvent::Reopen { .. } => {
            if let Some(w) = app.get_webview_window("main") {
                let _ = w.show();
                let _ = w.set_focus();
            }
        }
        _ => {}
    }
}

#[cfg(not(target_os = "macos"))]
fn keep_running(_: &tauri::AppHandle, _: &tauri::RunEvent) {}
