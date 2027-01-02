//! JellyReco for Windows and Linux: the native side. The app (screens, Jellyfin, picks) is the web
//! front end; this part runs mpv (playback), the on-device AI (For You), and keeps sign-ins encrypted.

/// For the whole app instead of Rust's own: that one panics when whatever started JellyReco (an app manager, a
/// terminal, the version before an update) has closed the other end.
macro_rules! eprintln {
    ($($arg:tt)*) => {{
        use std::io::Write as _;
        let _ = writeln!(std::io::stderr(), $($arg)*);
    }};
}

pub mod ai;
mod moved;
pub mod mpv;
mod airplay;
mod applog;
#[doc(hidden)]
pub mod display;
#[cfg(target_os = "linux")]
mod desktop;
mod keep_awake;
mod recovery;
mod secure;
pub mod tls;

use raw_window_handle::{HasWindowHandle, RawWindowHandle};
use serde::Deserialize;
use std::collections::HashMap;
use std::sync::Arc;
use tauri::{Emitter, Manager};

struct AppState {
    ai: Arc<ai::Engine>,
    mpv: Arc<mpv::Engine>,
}

#[derive(Deserialize)]
struct EmbedItem {
    id: i64,
    text: String,
}

fn keyed(map: HashMap<i64, Vec<f32>>) -> HashMap<String, Vec<f32>> {
    map.into_iter().map(|(k, v)| (k.to_string(), v)).collect()
}

/// Runs work that can take a while (disk, the desktop's keyring, big answers) away from the main
/// thread, which draws the window and hands over the mouse and keyboard.
async fn away<T: Send + 'static>(work: impl FnOnce() -> T + Send + 'static) -> Result<T, String> {
    tauri::async_runtime::spawn_blocking(work).await.map_err(|e| e.to_string())
}

// MARK: Playback

/// Settings › About › Licences: what tools/licences/make_licences.py put next to the app.
#[tauri::command]
async fn licences(app: tauri::AppHandle) -> Result<String, String> {
    let file = app.path().resource_dir().map_err(|e| e.to_string())?.join("licenses").join("parts.json");
    away(move || std::fs::read_to_string(file).map_err(|e| e.to_string())).await?
}

#[tauri::command]
async fn mpv_info(state: tauri::State<'_, AppState>) -> Result<mpv::Info, String> {
    let engine = state.mpv.clone();
    away(move || engine.info()).await
}

/// Creates mpv inside the main window (video behind the transparent WebView).
#[tauri::command]
async fn mpv_start(app: tauri::AppHandle, window: tauri::WebviewWindow, options: HashMap<String, String>, observe: Vec<String>, state: tauri::State<'_, AppState>) -> Result<(), String> {
    let wid = match window.window_handle().map(|h| h.as_raw()) {
        Ok(RawWindowHandle::Win32(h)) => Some(h.hwnd.get() as i64),
        _ => None,
    };
    let engine = state.mpv.clone();
    tauri::async_runtime::spawn_blocking(move || engine.start(app, wid, options, observe)).await.map_err(|e| e.to_string())?
}

// Commands, properties and reads run on a worker thread, never on the main thread. A plain
// (non-async) Tauri command runs on the main thread, and on Linux that's also the thread mpv draws
// video on (gl.rs): mpv forbids calling it from its render thread, because a command that needs the
// video output (loadfile for the next / previous episode, seeking, track changes) then waits for a
// frame that thread can't draw until the command returns. mpv breaks that with timeouts, which is
// what made the player on Linux slow to react and skip or stall on next / previous.
#[tauri::command]
async fn mpv_command(args: Vec<String>, state: tauri::State<'_, AppState>) -> Result<(), String> {
    let engine = state.mpv.clone();
    tauri::async_runtime::spawn_blocking(move || engine.command(&args)).await.map_err(|e| e.to_string())?
}

#[tauri::command]
async fn mpv_set(name: String, value: String, state: tauri::State<'_, AppState>) -> Result<(), String> {
    let engine = state.mpv.clone();
    tauri::async_runtime::spawn_blocking(move || engine.set(&name, &value)).await.map_err(|e| e.to_string())?
}

#[tauri::command]
async fn mpv_get(name: String, state: tauri::State<'_, AppState>) -> Result<Option<String>, String> {
    let engine = state.mpv.clone();
    tauri::async_runtime::spawn_blocking(move || engine.get(&name)).await.map_err(|e| e.to_string())?
}

#[tauri::command]
async fn mpv_destroy(state: tauri::State<'_, AppState>) -> Result<(), String> {
    let engine = state.mpv.clone();
    tauri::async_runtime::spawn_blocking(move || engine.destroy()).await.map_err(|e| e.to_string())
}

// MARK: On-device AI (For You)

#[tauri::command]
fn ai_status(state: tauri::State<'_, AppState>) -> ai::Status {
    state.ai.status()
}

/// The NPU and GPU this PC has for the model (Settings only offers what's there).
#[tauri::command]
async fn ai_available(state: tauri::State<'_, AppState>) -> Result<ai::Available, String> {
    let engine = state.ai.clone();
    tauri::async_runtime::spawn_blocking(move || engine.available()).await.map_err(|e| e.to_string())
}

/// Settings › For You › AI hardware. A change takes effect the next time the model runs.
#[tauri::command]
async fn ai_set_hardware(hardware: ai::Hardware, state: tauri::State<'_, AppState>) -> Result<(), String> {
    let engine = state.ai.clone();
    tauri::async_runtime::spawn_blocking(move || engine.set_hardware(hardware)).await.map_err(|e| e.to_string())
}

/// Starts the model now, so Settings can show which hardware it's on.
#[tauri::command]
async fn ai_start(state: tauri::State<'_, AppState>) -> Result<ai::Status, String> {
    let engine = state.ai.clone();
    tauri::async_runtime::spawn_blocking(move || engine.start()).await.map_err(|e| e.to_string())
}

#[tauri::command]
async fn ai_cached(ids: Vec<i64>, state: tauri::State<'_, AppState>) -> Result<HashMap<String, Vec<f32>>, String> {
    let engine = state.ai.clone();
    away(move || keyed(engine.cached(&ids))).await
}

/// Runs off the UI thread: model start-up and embedding never block the window.
#[tauri::command]
async fn ai_vectors(items: Vec<EmbedItem>, state: tauri::State<'_, AppState>) -> Result<HashMap<String, Vec<f32>>, String> {
    let engine = state.ai.clone();
    let items: Vec<(i64, String)> = items.into_iter().map(|i| (i.id, i.text)).collect();
    tauri::async_runtime::spawn_blocking(move || engine.vectors(&items))
        .await
        .map_err(|e| e.to_string())?
        .map(keyed)
}

// MARK: Accounts and system

/// Saved servers and sign-in tokens, encrypted (see secure.rs). Away from the main thread: a locked
/// keyring asks for its password, and the window stood still until that was answered.
#[tauri::command]
async fn accounts_load(app: tauri::AppHandle) -> Result<Option<String>, String> {
    let path = accounts_path(&app);
    away(move || secure::load(&path, secure::Kind::SignIns)).await
}

/// (The page sends one at a time, in order.)
#[tauri::command]
async fn accounts_save(app: tauri::AppHandle, data: Option<String>) -> Result<(), String> {
    let path = accounts_path(&app);
    away(move || secure::store(&path, secure::Kind::SignIns, data.as_deref())).await?
}

fn accounts_path(app: &tauri::AppHandle) -> std::path::PathBuf {
    app.path().app_data_dir().unwrap_or_default().join("accounts.bin")
}

// MARK: AniList login (For You on the Anime libraries)

const ANILIST_WINDOW: &str = "anilist-login";

/// The access token from AniList's redirect: jellyreco://auth#access_token=…&token_type=Bearer&…
fn anilist_token_from_redirect(url: &tauri::Url) -> Option<String> {
    if url.scheme() != "jellyreco" {
        return None;
    }
    let raw = url.fragment().or(url.query())?;
    raw.split('&').find_map(|pair| pair.strip_prefix("access_token=")).filter(|t| !t.is_empty()).map(str::to_string)
}

/// AniList's own login page in a small window of the app (its implicit grant, the iPhone's way and
/// with the same AniList client). When AniList sends the browser to jellyreco://auth#access_token=…
/// the window catches it before anything opens, closes, and the token comes back. The page gets no
/// access to the app (that window isn't in any capability).
#[tauri::command]
async fn anilist_login(app: tauri::AppHandle, client_id: String) -> Result<String, String> {
    use std::sync::mpsc;
    use std::sync::Mutex;
    let id: u64 = client_id.trim().parse().map_err(|_| "That isn't an AniList client ID (it's a number).".to_string())?;
    let url: tauri::Url = format!("https://anilist.co/api/v2/oauth/authorize?client_id={id}&response_type=token")
        .parse()
        .map_err(|e| format!("{e}"))?;
    if let Some(old) = app.get_webview_window(ANILIST_WINDOW) {
        let _ = old.destroy();
    }
    let (tx, rx) = mpsc::channel::<Result<String, String>>();
    // One answer only: the token, an error, or "closed".
    let sender = Arc::new(Mutex::new(Some(tx)));
    let answer = {
        let sender = sender.clone();
        move |result: Result<String, String>| {
            if let Some(tx) = sender.lock().ok().and_then(|mut s| s.take()) {
                let _ = tx.send(result);
            }
        }
    };
    let on_redirect = answer.clone();
    let closer = app.clone();
    let window = tauri::WebviewWindowBuilder::new(&app, ANILIST_WINDOW, tauri::WebviewUrl::External(url))
        .title("Log in with AniList")
        .inner_size(560.0, 780.0)
        .min_inner_size(420.0, 520.0)
        .center()
        .focused(true)
        .on_navigation(move |next| {
            if next.scheme() != "jellyreco" {
                return true;
            }
            on_redirect(anilist_token_from_redirect(next).ok_or_else(|| "AniList didn't send an access token back.".to_string()));
            let app = closer.clone();
            tauri::async_runtime::spawn(async move {
                if let Some(w) = app.get_webview_window(ANILIST_WINDOW) {
                    let _ = w.destroy();
                }
            });
            false
        })
        .build()
        .map_err(|e| format!("Couldn't open AniList's login page: {e}"))?;
    #[cfg(target_os = "linux")]
    tune_webkit(&window);
    let on_close = answer.clone();
    window.on_window_event(move |event| {
        if let tauri::WindowEvent::Destroyed = event {
            on_close(Err("cancelled".into()));
        }
    });
    tauri::async_runtime::spawn_blocking(move || rx.recv().unwrap_or_else(|_| Err("cancelled".into())))
        .await
        .map_err(|e| format!("{e}"))?
}

/// Battery saver on: the AI part pauses.
#[tauri::command]
async fn power_saver() -> Result<bool, String> {
    away(secure::battery_saver_on).await
}

/// The computer's name, shown to the server as this device.
#[tauri::command]
fn device_name() -> String {
    #[cfg(windows)]
    return std::env::var("COMPUTERNAME").unwrap_or_else(|_| "Windows".into());
    #[cfg(not(windows))]
    return std::fs::read_to_string("/proc/sys/kernel/hostname").map(|h| h.trim().to_string()).ok().filter(|h| !h.is_empty()).unwrap_or_else(|| "Linux".into());
}

/// Linux: settings that make video and the page work on every distribution, set before anything
/// starts (only where the person hasn't set them).
#[cfg(target_os = "linux")]
fn linux_environment() {
    let unset = |k: &str| std::env::var_os(k).is_none();
    // VA-API drivers (Intel, AMD) are in different folders on Debian/Ubuntu, Fedora/openSUSE and
    // Arch; the libva inside the AppImage has to be told where this system keeps them.
    if unset("LIBVA_DRIVERS_PATH") {
        let dirs: Vec<&str> = ["/usr/lib/x86_64-linux-gnu/dri", "/usr/lib64/dri", "/usr/lib/dri", "/run/opengl-driver/lib/dri", "/usr/local/lib/dri"]
            .into_iter()
            .filter(|d| std::path::Path::new(d).is_dir())
            .collect();
        if !dirs.is_empty() {
            std::env::set_var("LIBVA_DRIVERS_PATH", dirs.join(":"));
        }
    }
    // WebKitGTK 2.54's new way of putting the page's layers together (Skia) leaves out the blur and colour of glass that
    // lies in other glass. Its other way (TextureMapper), which every version before used, draws both right.
    if unset("WEBKIT_USE_SKIA_FOR_COMPOSITION") {
        std::env::set_var("WEBKIT_USE_SKIA_FOR_COMPOSITION", "0");
    }
    // Nvidia's driver and WebKitGTK's DMA-BUF renderer can leave the window blank.
    if unset("WEBKIT_DISABLE_DMABUF_RENDERER") && std::path::Path::new("/proc/driver/nvidia/version").exists() {
        std::env::set_var("WEBKIT_DISABLE_DMABUF_RENDERER", "1");
    }
}

/// Linux: the page is drawn on the GPU and follows the display's refresh rate. WebKitGTK's API is looked up at run time, so an older one keeps its defaults.
#[cfg(target_os = "linux")]
fn tune_webkit(w: &tauri::WebviewWindow) {
    use std::ffi::{c_int, c_void};

    let _ = w.with_webview(move |wv| {
        use gtk::glib::object::ObjectType;
        let view = wv.inner().as_ptr() as *mut c_void;
        type GetSettings = unsafe extern "C" fn(*mut c_void) -> *mut c_void;
        type SetPolicy = unsafe extern "C" fn(*mut c_void, c_int);
        type GetPolicy = unsafe extern "C" fn(*mut c_void) -> c_int;
        // SAFETY: WebKitGTK's documented C API, on the main thread, with the app's own WebView.
        unsafe {
            let this = libloading::os::unix::Library::this();
            let Ok(get_settings) = this.get::<GetSettings>(b"webkit_web_view_get_settings\0") else { return };
            let settings = get_settings(view);
            // The page is drawn and composited on the GPU (WEBKIT_HARDWARE_ACCELERATION_POLICY_ALWAYS),
            // unless the person turned it off with WebKit's own environment variable.
            if !settings.is_null() && std::env::var_os("WEBKIT_DISABLE_COMPOSITING_MODE").is_none() {
                if let (Ok(set_policy), Ok(get_policy)) = (
                    this.get::<SetPolicy>(b"webkit_settings_set_hardware_acceleration_policy\0"),
                    this.get::<GetPolicy>(b"webkit_settings_get_hardware_acceleration_policy\0"),
                ) {
                    set_policy(settings, 1);
                    eprintln!("[webkit] hardware acceleration policy: {}", ["on demand", "always", "never"].get(get_policy(settings) as usize).unwrap_or(&"?"));
                }
            }
            display::page_at_display_rate(&wv.inner());
            // Letters as the font has them, like on Windows: since FreeType 2.14, hinting (nudging them onto whole pixels)
            // spaces the app's font (Inter) up to 4 % wider.
            if let Some(gtk) = gtk::Settings::default() {
                gtk.set_property("gtk-xft-hinting", 0i32);
            }
            use gtk::prelude::*;
            let view = wv.inner();
            display::pace::nothing_under(&view);
            // (Wayland doesn't say so when a window moves to another monitor: looked up when the pointer comes in.)
            display::pace::keep_following(&view);
            display::pace::no_gtk_limit(&view);
            view.connect_map(display::pace::follow);
            view.connect_enter_notify_event(|v, _| {
                display::pace::follow(v);
                gtk::glib::Propagation::Proceed
            });
            if view.is_mapped() {
                display::pace::follow(&view);
            }
        }
    });
}

/// The window's icon (taskbar, Alt+Tab): the dark (default) or light app icon from Settings.
/// The installed shortcut / AppImage keeps the dark icon; on Linux under Wayland the dock shows that one.
#[tauri::command]
fn set_app_icon(window: tauri::WebviewWindow, variant: String) -> Result<(), String> {
    let bytes: &[u8] = if variant == "light" { include_bytes!("../icons/window-light.png") } else { include_bytes!("../icons/window-dark.png") };
    let image = tauri::image::Image::from_bytes(bytes).map_err(|e| e.to_string())?;
    window.set_icon(image).map_err(|e| e.to_string())
}

/// The video file the app was started with, once (the page asks when it's ready).
#[tauri::command]
fn launch_file() -> Option<String> {
    static TAKEN: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);
    if TAKEN.swap(true, std::sync::atomic::Ordering::SeqCst) {
        return None;
    }
    std::env::args().skip(1).find(|a| !a.starts_with('-') && std::path::Path::new(a).is_file())
}

/// Hides the mouse pointer (and an open tooltip) with the player's controls. Only Linux needs it: on
/// Wayland WebKitGTK applies the page's `cursor: none` only when the mouse next moves, so a pointer
/// that lies still stayed over the video.
#[tauri::command]
fn hide_pointer(window: tauri::WebviewWindow, hidden: bool) {
    #[cfg(target_os = "linux")]
    let _ = window.with_webview(move |wv| {
        use gtk::prelude::*;
        let view = wv.inner();
        let Some(surface) = view.window() else { return };
        let display = view.display();
        let none = gtk::gdk::Cursor::from_name(&display, "none");
        if hidden {
            surface.set_cursor(none.as_ref());
            view.set_has_tooltip(false);
            view.trigger_tooltip_query();
        } else if none.is_some() && surface.cursor() == none {
            // Only while it's hidden: a hand or arrow the page has set since stays.
            surface.set_cursor(gtk::gdk::Cursor::from_name(&display, "default").as_ref());
        }
        display.flush();
    });
    #[cfg(not(target_os = "linux"))]
    let _ = (window, hidden);
}

/// Only Linux has this setting.
#[cfg(not(target_os = "linux"))]
mod desktop {
    #[tauri::command]
    pub async fn kde_adaptive_sync_off(on: Option<bool>) -> Result<Option<bool>, String> {
        let _ = on;
        Ok(None)
    }
}

/// "windows" or "linux" (the page adapts a few platform details).
#[tauri::command]
fn platform() -> &'static str {
    if cfg!(windows) { "windows" } else if cfg!(target_os = "linux") { "linux" } else { "other" }
}

/// Writes a file the person picked in a Save dialog (logs, backups).
#[tauri::command(async)]
fn write_text_file(path: String, contents: String) -> Result<(), String> {
    std::fs::write(&path, contents).map_err(|e| e.to_string())
}

/// Reads a file the person picked in an Open dialog (image uploads), as base64. Size-capped.
#[tauri::command(async)]
fn read_file_base64(path: String) -> Result<String, String> {
    use base64::Engine as _;
    let meta = std::fs::metadata(&path).map_err(|e| e.to_string())?;
    if meta.len() > 40 * 1024 * 1024 {
        return Err("That file is too big (40 MB at most).".into());
    }
    let bytes = std::fs::read(&path).map_err(|e| e.to_string())?;
    Ok(base64::engine::general_purpose::STANDARD.encode(bytes))
}

/// Saves a subtitle the player made (an external PGS .sup rewritten as Matroska, see pgs.ts) in the
/// app's cache and returns its path for mpv. Copies older than a day are cleared out.
#[tauri::command(async)]
fn save_subtitle(app: tauri::AppHandle, name: String, data: String) -> Result<String, String> {
    use base64::Engine as _;
    let name: String = name.chars().filter(|c| c.is_ascii_alphanumeric() || *c == '-' || *c == '.').collect();
    if name.is_empty() || name.starts_with('.') {
        return Err("bad name".into());
    }
    let bytes = base64::engine::general_purpose::STANDARD.decode(data).map_err(|e| e.to_string())?;
    let dir = app.path().app_cache_dir().map_err(|e| e.to_string())?.join("subtitles");
    std::fs::create_dir_all(&dir).map_err(|e| e.to_string())?;
    if let Ok(entries) = std::fs::read_dir(&dir) {
        for e in entries.flatten() {
            let old = e.metadata().and_then(|m| m.modified()).ok().and_then(|t| t.elapsed().ok()).is_some_and(|age| age.as_secs() > 86_400);
            if old {
                let _ = std::fs::remove_file(e.path());
            }
        }
    }
    let path = dir.join(&name);
    std::fs::write(&path, bytes).map_err(|e| e.to_string())?;
    Ok(path.to_string_lossy().into_owned())
}

/// Deletes a subtitle copy from save_subtitle once its episode is over (only files in that folder).
#[tauri::command]
fn delete_subtitle(app: tauri::AppHandle, path: String) -> Result<(), String> {
    let dir = app.path().app_cache_dir().map_err(|e| e.to_string())?.join("subtitles");
    let path = std::path::PathBuf::from(path);
    if path.parent() != Some(dir.as_path()) || path.extension().is_none_or(|e| e != "mks") {
        return Err("not a subtitle copy".into());
    }
    match std::fs::remove_file(&path) {
        Err(e) if e.kind() != std::io::ErrorKind::NotFound => Err(e.to_string()),
        _ => Ok(()),
    }
}

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    moved::run();
    #[cfg(target_os = "linux")]
    linux_environment();
    #[cfg(windows)]
    display::follow_fastest_monitor();
    let mut builder = tauri::Builder::default();

    // A second launch focuses the running window.
    #[cfg(any(target_os = "windows", target_os = "linux", target_os = "macos"))]
    {
        builder = builder.plugin(tauri_plugin_single_instance::init(|app, argv, cwd| {
            // A file opened with the app (drag onto the exe): play it. ("film.mkv" typed in a terminal
            // is in the folder that terminal is in.)
            let cwd = std::path::Path::new(&cwd);
            if let Some(path) = argv.iter().skip(1).filter(|a| !a.starts_with('-')).map(|a| cwd.join(a)).find(|p| p.is_file()) {
                let _ = app.emit("open-file", path.to_string_lossy().into_owned());
            }
            if let Some(window) = app.get_webview_window("main") {
                let _ = window.unminimize();
                let _ = window.set_focus();
            }
        }));
    }

    builder
        .plugin(tauri_plugin_http::init())
        .plugin(tauri_plugin_opener::init())
        .plugin(tauri_plugin_dialog::init())
        .plugin(tauri_plugin_updater::Builder::new().build())
        .plugin(tauri_plugin_process::init())
        // The log shows whether the page came up (start-up problems were invisible on Windows).
        .on_page_load(|webview, payload| {
            if webview.label() == "main" && matches!(payload.event(), tauri::webview::PageLoadEvent::Finished) {
                let url = payload.url();
                applog::line(&format!("page loaded: {}://{}", url.scheme(), url.host_str().unwrap_or_default()));
            }
        })
        .setup(|app| {
            if let Ok(dir) = app.path().app_log_dir() {
                applog::init(&dir);
            }
            applog::line(&format!(
                "JellyReco {} on {} {}, web view {}",
                app.package_info().version,
                std::env::consts::OS,
                std::env::consts::ARCH,
                tauri::webview_version().unwrap_or_else(|e| format!("unknown ({e})"))
            ));
            // The window is transparent: a web view that dies would leave it empty.
            if let Some(w) = app.get_webview_window("main") {
                recovery::watch(&w);
            }
            // Linux: the GL area for the video goes under the WebView.
            #[cfg(target_os = "linux")]
            if let Some(w) = app.get_webview_window("main") {
                if let Err(e) = mpv::gl::install(&w) {
                    eprintln!("video surface: {e}");
                }
                tune_webkit(&w);
            }
            let root = app.path().resource_dir().unwrap_or_default();
            let data = app.path().app_data_dir().unwrap_or_default();
            let ai = Arc::new(ai::Engine::new(ai::Paths { resources: root.join("ai"), data: data.clone() }));
            #[cfg(windows)]
            let mpv_lib = root.join("mpv").join("libmpv-2.dll");
            // Linux: the AppImage's own libmpv (next to the app), else the system's.
            #[cfg(not(windows))]
            let mpv_lib = [root.join("mpv").join("libmpv.so.2"), root.join("lib").join("libmpv.so.2")]
                .into_iter()
                .find(|p| p.exists())
                .unwrap_or_else(|| std::path::PathBuf::from("libmpv.so.2"));
            let mpv = Arc::new(mpv::Engine::new(mpv_lib, Some(root.join("fonts")).filter(|d| d.is_dir())));
            app.manage(AppState { ai, mpv });
            Ok(())
        })
        .on_window_event(|window, event| {
            #[cfg(windows)]
            if let (tauri::WindowEvent::Moved(_), "main") = (event, window.label()) {
                display::window_moved(window);
            }
            // Closing the app's window stops mpv first, so audio never outlives it. (Not AniList's login window:
            // music may be playing meanwhile.)
            if let (tauri::WindowEvent::CloseRequested { .. }, "main") = (event, window.label()) {
                if let Some(state) = window.app_handle().try_state::<AppState>() {
                    state.mpv.destroy();
                }
            }
        })
        .invoke_handler(tauri::generate_handler![
            licences, mpv_info, mpv_start, mpv_command, mpv_set, mpv_get, mpv_destroy, ai_status, ai_available, ai_set_hardware, ai_start, ai_cached, ai_vectors, accounts_load,
            accounts_save, power_saver, device_name, platform, hide_pointer, launch_file, set_app_icon, write_text_file, read_file_base64, save_subtitle, delete_subtitle, anilist_login, keep_awake::keep_awake, tls::certificate_problem, desktop::kde_adaptive_sync_off,
            airplay::airplay_devices, airplay::airplay_pair_start, airplay::airplay_pair_finish, airplay::airplay_play, airplay::airplay_pause, airplay::airplay_seek, airplay::airplay_stop
        ])
        .run(tauri::generate_context!())
        .expect("error while running JellyReco");
}

#[cfg(test)]
mod anilist_login_tests {
    use super::anilist_token_from_redirect;

    #[test]
    fn token_from_anilist_redirect() {
        let url: tauri::Url = "jellyreco://auth#access_token=eyJ0eXAi.abc-DEF_123&token_type=Bearer&expires_in=31536000".parse().unwrap();
        assert_eq!(anilist_token_from_redirect(&url).as_deref(), Some("eyJ0eXAi.abc-DEF_123"));
    }

    #[test]
    fn no_token_elsewhere() {
        let page: tauri::Url = "https://anilist.co/api/v2/oauth/authorize?client_id=1&response_type=token".parse().unwrap();
        assert_eq!(anilist_token_from_redirect(&page), None);
        let denied: tauri::Url = "jellyreco://auth#error=access_denied".parse().unwrap();
        assert_eq!(anilist_token_from_redirect(&denied), None);
    }
}
