//! The app's ID changed with 1.1.9, and the ID names the folders with your sign-ins, settings and saved picks. At the
//! first start with the new one, the folders of the old one get the new name.

use std::path::{Path, PathBuf};

pub const ID: &str = "com.jelly.jellyreco";

/// The folders that hold the app's folders (what Tauri uses for data, settings and logs).
fn places() -> Vec<PathBuf> {
    let var = |name: &str| std::env::var_os(name).map(PathBuf::from).filter(|p| p.is_absolute());
    #[cfg(windows)]
    let found = [var("APPDATA"), var("LOCALAPPDATA")];
    #[cfg(not(windows))]
    let found = {
        let home = |sub: &str| var("HOME").map(|h| h.join(sub));
        [var("XDG_DATA_HOME").or_else(|| home(".local/share")), var("XDG_CONFIG_HOME").or_else(|| home(".config")), var("XDG_CACHE_HOME").or_else(|| home(".cache"))]
    };
    found.into_iter().flatten().collect()
}

/// The folder of an earlier ID in here: com.<something>.jellyreco.
fn earlier(place: &Path) -> Option<PathBuf> {
    let mut found: Vec<PathBuf> = std::fs::read_dir(place)
        .ok()?
        .flatten()
        .filter(|e| {
            let name = e.file_name().to_string_lossy().into_owned();
            name != ID && name.starts_with("com.") && name.ends_with(".jellyreco") && name.split('.').count() == 3 && e.path().is_dir()
        })
        .map(|e| e.path())
        .collect();
    found.sort();
    found.pop()
}

fn copy(from: &Path, to: &Path) {
    let _ = std::fs::create_dir_all(to);
    for e in std::fs::read_dir(from).into_iter().flatten().flatten() {
        let (a, b) = (e.path(), to.join(e.file_name()));
        if a.is_dir() {
            copy(&a, &b);
        } else {
            let _ = std::fs::copy(&a, &b);
        }
    }
}

fn bring(place: &Path, tries: u32) {
    let new = place.join(ID);
    if new.exists() {
        return;
    }
    let Some(old) = earlier(place) else { return };
    // Right after an update, Windows may still be closing the last version's web view.
    for i in 0..tries {
        if std::fs::rename(&old, &new).is_ok() {
            return;
        }
        if i + 1 < tries {
            std::thread::sleep(std::time::Duration::from_millis(400));
        }
    }
    copy(&old, &new);
}

/// Before anything of the app opens its folders.
pub fn run() {
    for place in places() {
        bring(&place, 8);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn folder(name: &str) -> PathBuf {
        let d = std::env::temp_dir().join(format!("jr-moved-{}-{name}", std::process::id()));
        let _ = std::fs::remove_dir_all(&d);
        std::fs::create_dir_all(&d).unwrap();
        d
    }

    #[test]
    fn sign_ins_come_along() {
        let d = folder("along");
        std::fs::create_dir_all(d.join("com.old.jellyreco/deep")).unwrap();
        std::fs::write(d.join("com.old.jellyreco/accounts.bin"), "me").unwrap();
        std::fs::write(d.join("com.old.jellyreco/deep/x"), "1").unwrap();
        bring(&d, 1);
        assert_eq!(std::fs::read_to_string(d.join(ID).join("accounts.bin")).unwrap(), "me");
        assert!(d.join(ID).join("deep/x").exists() && !d.join("com.old.jellyreco").exists());
        // The next start leaves everything as it is.
        std::fs::create_dir_all(d.join("com.old.jellyreco")).unwrap();
        bring(&d, 1);
        assert_eq!(std::fs::read_to_string(d.join(ID).join("accounts.bin")).unwrap(), "me");
        let _ = std::fs::remove_dir_all(&d);
    }

    #[test]
    fn a_new_pc_and_other_apps_are_left_alone() {
        let d = folder("alone");
        std::fs::create_dir_all(d.join("com.someone.other")).unwrap();
        bring(&d, 1);
        assert!(!d.join(ID).exists() && d.join("com.someone.other").exists());
        let _ = std::fs::remove_dir_all(&d);
    }

    #[test]
    fn copied_when_it_cannot_be_renamed() {
        let d = folder("copy");
        std::fs::create_dir_all(d.join("a/b")).unwrap();
        std::fs::write(d.join("a/b/c"), "x").unwrap();
        copy(&d.join("a"), &d.join("z"));
        assert_eq!(std::fs::read_to_string(d.join("z/b/c")).unwrap(), "x");
        let _ = std::fs::remove_dir_all(&d);
    }

    #[test]
    fn same_id_as_the_app() {
        assert!(include_str!("../tauri.conf.json").contains(&format!("\"identifier\": \"{ID}\"")));
    }
}
