//! A small log file of what the native side does: start-up, the page loading, and the web view
//! crashing. Windows: %LOCALAPPDATA%\com.jelly.jellyreco\logs\jellyreco.log, Linux:
//! ~/.local/share/com.jelly.jellyreco/logs/jellyreco.log. It never holds servers, sign-ins or titles.

use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::Mutex;
use std::time::{SystemTime, UNIX_EPOCH};

const MAX_BYTES: u64 = 512 * 1024;

static FILE: Mutex<Option<PathBuf>> = Mutex::new(None);

/// Starts the log in `dir`; a log that has grown too big becomes jellyreco.old.log.
pub fn init(dir: &Path) {
    let _ = std::fs::create_dir_all(dir);
    let path = dir.join("jellyreco.log");
    if std::fs::metadata(&path).is_ok_and(|m| m.len() > MAX_BYTES) {
        let _ = std::fs::rename(&path, dir.join("jellyreco.old.log"));
    }
    if let Ok(mut file) = FILE.lock() {
        *file = Some(path);
    }
    // A panic on any thread also ends up in the file (a Windows release has no console).
    let before = std::panic::take_hook();
    std::panic::set_hook(Box::new(move |info| {
        line(&format!("panic: {info}"));
        before(info);
    }));
}

/// Adds a line, with the time (UTC) and this process's number. Never fails the caller.
pub fn line(text: &str) {
    let _ = writeln!(std::io::stderr(), "[jellyreco] {text}");
    let Ok(file) = FILE.lock() else { return };
    let Some(path) = file.as_ref() else { return };
    if let Ok(mut f) = std::fs::OpenOptions::new().create(true).append(true).open(path) {
        let _ = writeln!(f, "{} [{}] {text}", timestamp(now()), std::process::id());
    }
}

/// Seconds since 1970 (UTC).
pub fn now() -> u64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_secs()).unwrap_or(0)
}

/// 2026-12-18T14:25:26Z (days to a date: Howard Hinnant's civil_from_days).
fn timestamp(secs: u64) -> String {
    let (days, s) = (secs / 86_400, secs % 86_400);
    let z = days + 719_468;
    let (era, doe) = (z / 146_097, z % 146_097);
    let yoe = (doe - doe / 1_460 + doe / 36_524 - doe / 146_096) / 365;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let day = doy - (153 * mp + 2) / 5 + 1;
    let month = if mp < 10 { mp + 3 } else { mp - 9 };
    let year = yoe + era * 400 + u64::from(month <= 2);
    format!("{year:04}-{month:02}-{day:02}T{:02}:{:02}:{:02}Z", s / 3_600, s / 60 % 60, s % 60)
}

#[cfg(test)]
mod tests {
    use super::timestamp;

    /// Nobody reads what the app prints any more: it carries on. (In a process of its own, with that pipe closed.)
    #[test]
    fn printing_to_nobody() {
        const INSIDE: &str = "JELLYRECO_TEST_PRINTING_TO_NOBODY";
        if std::env::var_os(INSIDE).is_some() {
            for n in 0..3 {
                eprintln!("[video] frame {n}");
            }
            return;
        }
        let (reader, writer) = std::io::pipe().unwrap();
        drop(reader);
        let ended = std::process::Command::new(std::env::current_exe().unwrap())
            .args(["applog::tests::printing_to_nobody", "--exact", "--nocapture"])
            .env(INSIDE, "1")
            .stdout(std::process::Stdio::null())
            .stderr(writer)
            .status()
            .unwrap();
        assert!(ended.success(), "the app stops when nobody reads what it prints");
    }

    #[test]
    fn timestamps() {
        assert_eq!(timestamp(0), "1970-01-01T00:00:00Z");
        assert_eq!(timestamp(951_782_400), "2000-02-29T00:00:00Z");
        assert_eq!(timestamp(1_798_761_599), "2026-12-31T23:59:59Z");
    }
}
