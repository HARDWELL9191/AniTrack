//! Brings the app back when the web view's process dies.
//!
//! The window is transparent (the video is behind the page), so without its page it's an empty frame
//! with the desktop showing through. Neither Tauri nor wry handles that on Windows or Linux. Seen for
//! real: RivaTuner's hook (RTSSHooks64.dll) crashed WebView2's browser process six seconds after
//! start-up. WebView2 closes every web view when that process ends and the app has to make new ones,
//! so JellyReco restarts itself: that also puts back the player, fullscreen and picture-in-picture.
//! If it keeps happening, it stops and says so instead of restarting forever.

use crate::applog;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::Duration;
use tauri::{AppHandle, Manager, WebviewWindow};
use tauri_plugin_dialog::{DialogExt, MessageDialogKind};

/// At most this many restarts within WINDOW_SECS.
const MAX_RESTARTS: usize = 3;
const WINDOW_SECS: u64 = 10 * 60;

/// The restarts to remember if one more is allowed now; None when there were too many lately.
fn allow_restart(earlier: &[u64], now: u64) -> Option<Vec<u64>> {
    let mut recent: Vec<u64> = earlier.iter().copied().filter(|t| *t <= now && now - t < WINDOW_SECS).collect();
    if recent.len() >= MAX_RESTARTS {
        return None;
    }
    recent.push(now);
    Some(recent)
}

fn restarts_file(app: &AppHandle) -> Option<PathBuf> {
    app.path().app_log_dir().ok().map(|d| d.join("web-view-restarts.txt"))
}

/// Counts this restart. Not allowed either when it can't be written down: an uncounted restart could
/// repeat forever.
fn count_restart(file: &Path) -> bool {
    let earlier: Vec<u64> = std::fs::read_to_string(file).unwrap_or_default().lines().filter_map(|l| l.trim().parse().ok()).collect();
    let Some(times) = allow_restart(&earlier, applog::now()) else { return false };
    let text: String = times.iter().map(|t| format!("{t}\n")).collect();
    std::fs::write(file, text).is_ok()
}

/// Windows is signing out or shutting down: it ends the web view itself.
#[cfg(windows)]
fn shutting_down() -> bool {
    use windows_sys::Win32::UI::WindowsAndMessaging::{GetSystemMetrics, SM_SHUTTINGDOWN};
    // SAFETY: plain call without pointers.
    unsafe { GetSystemMetrics(SM_SHUTTINGDOWN) != 0 }
}

#[cfg(not(windows))]
fn shutting_down() -> bool {
    false
}

/// The page is gone for good: restart the app, or explain when that didn't help.
fn page_lost(app: &AppHandle) {
    // One crash can be reported more than once.
    static HANDLING: AtomicBool = AtomicBool::new(false);
    if HANDLING.swap(true, Ordering::SeqCst) {
        return;
    }
    if shutting_down() {
        applog::line("the system is shutting down: not restarting");
        return;
    }
    let app = app.clone();
    // Off the main thread: this is called from inside the web view's own event.
    std::thread::spawn(move || {
        // mpv stops first, as when the window closes (but a stuck player can't hold up the restart).
        if let Some(mpv) = app.try_state::<crate::AppState>().map(|s| s.mpv.clone()) {
            let (tx, rx) = std::sync::mpsc::channel();
            std::thread::spawn(move || {
                mpv.destroy();
                let _ = tx.send(());
            });
            let _ = rx.recv_timeout(Duration::from_secs(3));
        }
        if restarts_file(&app).is_some_and(|f| count_restart(&f)) {
            applog::line("restarting JellyReco: its web view is gone");
            app.request_restart();
            return;
        }
        applog::line("the web view keeps crashing: not restarting again");
        let hint = if cfg!(windows) {
            "Overlay and tuning tools can cause this. In RivaTuner, add msedgewebview2.exe and set its Application detection level to None."
        } else {
            "Restarting the computer or updating WebKitGTK may help."
        };
        let log = app.path().app_log_dir().map(|d| d.join("jellyreco.log").display().to_string()).unwrap_or_default();
        app.dialog()
            .message(format!("The part of JellyReco that draws its screens keeps crashing, so it has to close.\n\n{hint}\n\nLog: {log}"))
            .title("JellyReco")
            .kind(MessageDialogKind::Error)
            .blocking_show();
        app.exit(1);
    });
}

/// Watches the window's web view from now on.
#[cfg(windows)]
pub fn watch(window: &WebviewWindow) {
    let app = window.app_handle().clone();
    let result = window.with_webview(move |wv| {
        use webview2_com::Microsoft::Web::WebView2::Win32::*;
        use webview2_com::ProcessFailedEventHandler;
        let handler = ProcessFailedEventHandler::create(Box::new(move |_, args| {
            let Some(args) = args else { return Ok(()) };
            let mut kind = COREWEBVIEW2_PROCESS_FAILED_KIND::default();
            // SAFETY: the event's own arguments, read during the event.
            unsafe { args.ProcessFailedKind(&mut kind)? };
            let name = match kind {
                COREWEBVIEW2_PROCESS_FAILED_KIND_BROWSER_PROCESS_EXITED => "browser process ended",
                COREWEBVIEW2_PROCESS_FAILED_KIND_RENDER_PROCESS_EXITED => "page process ended",
                COREWEBVIEW2_PROCESS_FAILED_KIND_RENDER_PROCESS_UNRESPONSIVE => "page not responding",
                COREWEBVIEW2_PROCESS_FAILED_KIND_GPU_PROCESS_EXITED => "GPU process ended",
                COREWEBVIEW2_PROCESS_FAILED_KIND_UTILITY_PROCESS_EXITED => "utility process ended",
                _ => "another process ended",
            };
            applog::line(&format!("WebView2: {name} (kind {}{})", kind.0, failure_details(&args)));
            // WebView2 brings its other processes back by itself.
            if matches!(kind, COREWEBVIEW2_PROCESS_FAILED_KIND_BROWSER_PROCESS_EXITED | COREWEBVIEW2_PROCESS_FAILED_KIND_RENDER_PROCESS_EXITED) {
                page_lost(&app);
            }
            Ok(())
        }));
        let mut token = 0i64;
        // SAFETY: the app's own web view, on the main thread.
        let added = unsafe { wv.controller().CoreWebView2().and_then(|core| core.add_ProcessFailed(&handler, &mut token)) };
        if let Err(e) = added {
            applog::line(&format!("can't watch the web view: {e}"));
        }
    });
    if let Err(e) = result {
        applog::line(&format!("can't watch the web view: {e}"));
    }
}

/// ", reason 3, exit code 0xc0000005, Network Service" as far as this WebView2 tells.
#[cfg(windows)]
fn failure_details(args: &webview2_com::Microsoft::Web::WebView2::Win32::ICoreWebView2ProcessFailedEventArgs) -> String {
    use webview2_com::Microsoft::Web::WebView2::Win32::*;
    use windows_core::{Interface, PWSTR};
    let Ok(args) = args.cast::<ICoreWebView2ProcessFailedEventArgs2>() else { return String::new() };
    let (mut reason, mut code, mut description) = (COREWEBVIEW2_PROCESS_FAILED_REASON::default(), 0i32, PWSTR::null());
    // SAFETY: out-parameters that live for the calls; take_pwstr frees the string.
    unsafe {
        let _ = args.Reason(&mut reason);
        let _ = args.ExitCode(&mut code);
        let _ = args.ProcessDescription(&mut description);
    }
    let mut text = format!(", reason {}, exit code {code:#x}", reason.0);
    if !description.is_null() {
        let description = webview2_com::take_pwstr(description);
        if !description.is_empty() {
            text.push_str(&format!(", {description}"));
        }
    }
    text
}

/// Watches the window's web view from now on.
#[cfg(target_os = "linux")]
pub fn watch(window: &WebviewWindow) {
    let app = window.app_handle().clone();
    let result = window.with_webview(move |wv| {
        use webkit2gtk::WebViewExt;
        wv.inner().connect_web_process_terminated(move |_, reason| {
            applog::line(&format!("WebKit: page process ended ({reason:?})"));
            page_lost(&app);
        });
    });
    if let Err(e) = result {
        applog::line(&format!("can't watch the web view: {e}"));
    }
}

#[cfg(not(any(windows, target_os = "linux")))]
pub fn watch(_window: &WebviewWindow) {}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn three_restarts_then_no_more() {
        let mut times = Vec::new();
        for now in [1_000, 1_010, 1_020] {
            times = allow_restart(&times, now).expect("allowed");
        }
        assert_eq!(times, [1_000, 1_010, 1_020]);
        assert_eq!(allow_restart(&times, 1_030), None);
    }

    #[test]
    fn old_restarts_are_forgotten() {
        assert_eq!(allow_restart(&[1_000, 1_010, 1_020], 1_000 + WINDOW_SECS), Some(vec![1_010, 1_020, 1_000 + WINDOW_SECS]));
    }

    #[test]
    fn times_after_now_dont_count() {
        // The clock was set back since.
        assert_eq!(allow_restart(&[9_000, 9_001, 9_002], 1_000), Some(vec![1_000]));
    }
}
