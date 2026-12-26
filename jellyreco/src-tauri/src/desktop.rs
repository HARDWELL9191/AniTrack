//! KDE Plasma: keeping adaptive sync (VRR) off for JellyReco.
//!
//! With a display's Adaptive sync on "Automatic", KWin turns it on for whichever window is active and
//! full screen (Window::wantsAdaptiveSync), and an app has no way to say no. A film then drives the
//! display at 24 frames per second, and many displays flicker. What KWin does honour is a window rule,
//! so the setting adds one for JellyReco's window ("Adaptive sync: force, no") and removes it again.
//! Only this one rule is ever touched, and only when the person switches the setting.

const GROUP: &str = "jellyreco-adaptive-sync";
const RULE: &str = "[jellyreco-adaptive-sync]\nDescription=JellyReco: adaptive sync off\nadaptivesync=false\nadaptivesyncrule=2\nwmclass=jellyreco\nwmclassmatch=1\n";

/// kwinrulesrc with or without JellyReco's rule; everything else stays as it is.
///
/// KWin has kept its rules in two ways: a list of groups in [General] (a group that isn't listed gets
/// deleted), and, since then, just the groups. The list is only extended where there is one, or where
/// there are no rules at all yet; writing one next to unlisted rules would make KWin delete those.
fn edit(text: &str, on: bool) -> String {
    let mut sections: Vec<(String, Vec<String>)> = vec![(String::new(), Vec::new())];
    for line in text.lines() {
        if line.starts_with('[') && line.trim_end().ends_with(']') {
            sections.push((line.trim_end().to_string(), Vec::new()));
        } else {
            sections.last_mut().unwrap().1.push(line.to_string());
        }
    }
    let ours = format!("[{GROUP}]");
    sections.retain(|(name, _)| *name != ours);
    let is_rule = |name: &str| !name.is_empty() && name != "[General]" && !name.starts_with("[$");
    let others = sections.iter().filter(|(name, _)| is_rule(name)).count();
    let listed: Vec<String> = sections
        .iter()
        .find(|(name, _)| name == "[General]")
        .and_then(|(_, lines)| lines.iter().find_map(|l| l.strip_prefix("rules=")))
        .map(|l| l.split(',').filter(|r| !r.is_empty() && *r != GROUP).map(String::from).collect())
        .unwrap_or_default();
    if !listed.is_empty() || others == 0 {
        let mut list = listed;
        if on {
            list.push(GROUP.into());
        }
        if !sections.iter().any(|(name, _)| name == "[General]") {
            sections.push(("[General]".into(), Vec::new()));
        }
        let general = &mut sections.iter_mut().find(|(name, _)| name == "[General]").unwrap().1;
        general.retain(|l| !l.starts_with("rules=") && !l.starts_with("count="));
        let blank = general.iter().rposition(|l| !l.trim().is_empty()).map_or(0, |i| i + 1);
        general.insert(blank, format!("rules={}", list.join(",")));
        general.insert(blank, format!("count={}", list.len()));
    }
    let mut out = String::new();
    for (name, lines) in &sections {
        if !name.is_empty() {
            if !out.is_empty() && !out.ends_with("\n\n") {
                out.push('\n');
            }
            out.push_str(name);
            out.push('\n');
        }
        for l in lines {
            out.push_str(l);
            out.push('\n');
        }
    }
    if on {
        if !out.is_empty() && !out.ends_with("\n\n") {
            out.push('\n');
        }
        out.push_str(RULE);
    }
    out
}

fn is_kde() -> bool {
    std::env::var("XDG_CURRENT_DESKTOP").is_ok_and(|d| d.split(':').any(|p| p.eq_ignore_ascii_case("KDE")))
}

fn rules_file() -> Option<std::path::PathBuf> {
    let config = std::env::var_os("XDG_CONFIG_HOME").filter(|v| !v.is_empty()).map(std::path::PathBuf::from);
    config.or_else(|| std::env::var_os("HOME").map(|h| std::path::PathBuf::from(h).join(".config"))).map(|d| d.join("kwinrulesrc"))
}

/// Whether KDE keeps adaptive sync off for JellyReco (null on other desktops); `on` switches it.
#[tauri::command]
pub async fn kde_adaptive_sync_off(on: Option<bool>) -> Result<Option<bool>, String> {
    let Some(file) = rules_file().filter(|_| is_kde()) else { return Ok(None) };
    let text = match std::fs::read_to_string(&file) {
        Ok(t) => t,
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => String::new(),
        Err(e) => return Err(format!("KDE's window rules can't be read: {e}")),
    };
    let has = text.lines().any(|l| l.trim_end() == format!("[{GROUP}]"));
    let Some(on) = on.filter(|on| *on != has) else { return Ok(Some(has)) };
    // The file may be a link (kept home folders): written where it really is, in one step.
    let target = std::fs::canonicalize(&file).unwrap_or(file);
    let part = target.with_extension("jellyreco-part");
    std::fs::write(&part, edit(&text, on)).and_then(|()| std::fs::rename(&part, &target)).map_err(|e| format!("KDE's window rules can't be changed: {e}"))?;
    let bus = zbus::Connection::session().await.map_err(|e| e.to_string())?;
    bus.call_method(Some("org.kde.KWin"), "/KWin", Some("org.kde.KWin"), "reconfigure", &()).await.map_err(|e| format!("Saved. KDE uses it from the next sign-in ({e})."))?;
    Ok(Some(on))
}

#[cfg(test)]
mod tests {
    use super::{edit, GROUP};

    #[test]
    fn no_rules_yet() {
        let on = edit("", true);
        assert!(on.contains(&format!("rules={GROUP}")) && on.contains("count=1") && on.contains("adaptivesyncrule=2"));
        assert!(!edit(&on, false).contains("adaptivesync"));
    }

    #[test]
    fn other_rules_stay_listed() {
        let before = "[General]\ncount=2\nrules=aaa,bbb\n\n[aaa]\nDescription=One\n\n[bbb]\nDescription=Two\n";
        let on = edit(before, true);
        assert!(on.contains(&format!("rules=aaa,bbb,{GROUP}\n")) && on.contains("count=3\n"));
        assert_eq!(edit(&on, true), on);
        assert_eq!(edit(&on, false).trim_end(), before.trim_end());
    }

    #[test]
    fn rules_without_a_list_get_none() {
        let before = "[$Version]\nupdate_info=x\n\n[1b2c]\nDescription=Steam\nwmclass=steam\n";
        let on = edit(before, true);
        assert!(!on.contains("rules=") && on.starts_with(before) && on.contains(&format!("[{GROUP}]")));
        assert_eq!(edit(&on, false).trim_end(), before.trim_end());
    }
}
