//! AirPlay for the page: finding Apple TVs, pairing with the PIN they show, and playing on one (src-tauri/airplay).
//! Pairings are kept like the sign-ins: encrypted for your account, or in the desktop's keyring.

use crate::{away, secure};
use jellyreco_airplay::{discover, Credentials, Device, Pairing, Session, Status};
use serde::Serialize;
use std::collections::BTreeMap;
use std::path::PathBuf;
use std::sync::{Mutex, MutexGuard};
use std::time::Duration;
use tauri::{AppHandle, Emitter, Manager};

/// The page asks for the PIN when `airplay_play` fails with this.
const NEEDS_PAIRING: &str = "PAIR";

static FOUND: Mutex<BTreeMap<String, Device>> = Mutex::new(BTreeMap::new());
static PAIRING: Mutex<Option<(String, Pairing)>> = Mutex::new(None);
static SESSION: Mutex<Option<Session>> = Mutex::new(None);
/// The newest start asked for: one that took longer than the next doesn't play over it.
static NEWEST: Mutex<u32> = Mutex::new(0);

fn lock<T>(m: &'static Mutex<T>) -> MutexGuard<'static, T> { m.lock().unwrap_or_else(|e| e.into_inner()) }
fn path(app: &AppHandle) -> PathBuf { app.path().app_data_dir().unwrap_or_default().join("apple-tvs.bin") }
fn paired(path: &std::path::Path) -> BTreeMap<String, Credentials> {
    secure::load(path, secure::Kind::AppleTvs).and_then(|t| serde_json::from_str(&t).ok()).unwrap_or_default()
}
fn keep(path: &std::path::Path, all: &BTreeMap<String, Credentials>) -> Result<(), String> {
    secure::store(path, secure::Kind::AppleTvs, Some(&serde_json::to_string(all).map_err(|e| e.to_string())?))
}
fn device(id: &str) -> Result<Device, String> { lock(&FOUND).get(id).cloned().ok_or_else(|| "That Apple TV isn't on the network any more. Search again.".into()) }

#[derive(Serialize)]
pub struct Found { id: String, name: String, model: String, paired: bool }

#[derive(Serialize, Clone)]
struct Event { session: u32, #[serde(flatten)] status: Status }

#[tauri::command]
pub async fn airplay_devices(app: AppHandle) -> Result<Vec<Found>, String> {
    let path = path(&app);
    away(move || {
        let all = discover(Duration::from_secs(4))?;
        *lock(&FOUND) = all.iter().map(|d| (d.id.clone(), d.clone())).collect();
        let known = paired(&path);
        Ok(all.into_iter().map(|d| Found { paired: known.contains_key(&d.id), id: d.id, name: d.name, model: d.model }).collect())
    }).await?
}

#[tauri::command]
pub async fn airplay_pair_start(id: String) -> Result<(), String> {
    away(move || {
        *lock(&PAIRING) = None;
        let pairing = Pairing::start(device(&id)?.address)?;
        *lock(&PAIRING) = Some((id, pairing));
        Ok(())
    }).await?
}

#[tauri::command]
pub async fn airplay_pair_finish(app: AppHandle, pin: String) -> Result<(), String> {
    let path = path(&app);
    away(move || {
        let (id, pairing) = lock(&PAIRING).take().ok_or("Choose the Apple TV again.")?;
        let credentials = pairing.finish(&pin)?;
        let mut all = paired(&path);
        all.insert(id, credentials);
        keep(&path, &all)
    }).await?
}

#[tauri::command]
pub async fn airplay_play(app: AppHandle, id: String, url: String, position: f64, session: u32) -> Result<(), String> {
    *lock(&NEWEST) = session;
    let path = path(&app);
    away(move || {
        drop(lock(&SESSION).take());
        let tv = device(&id)?;
        let mut all = paired(&path);
        let Some(credentials) = all.get(&id) else { return Err(NEEDS_PAIRING.into()) };
        let started = Session::play(tv.address, credentials, &url, position, "JellyReco", move |status| { let _ = app.emit("airplay", Event { session, status }); });
        let started = match started {
            // The TV forgot this PC (or was reset): ask for a new PIN.
            Err(e) if e == jellyreco_airplay::PAIR_AGAIN => { all.remove(&id); let _ = keep(&path, &all); return Err(NEEDS_PAIRING.into()); }
            other => other?,
        };
        if *lock(&NEWEST) == session { *lock(&SESSION) = Some(started); }
        Ok(())
    }).await?
}

fn with(act: impl FnOnce(&Session) -> Result<(), String>) -> Result<(), String> { lock(&SESSION).as_ref().map_or(Ok(()), act) }

#[tauri::command]
pub async fn airplay_pause(paused: bool) -> Result<(), String> { away(move || with(|s| s.set_paused(paused))).await? }

#[tauri::command]
pub async fn airplay_seek(seconds: f64) -> Result<(), String> { away(move || with(|s| s.seek(seconds))).await? }

#[tauri::command]
pub async fn airplay_stop() -> Result<(), String> {
    *lock(&NEWEST) = 0;
    away(|| drop(lock(&SESSION).take())).await
}
