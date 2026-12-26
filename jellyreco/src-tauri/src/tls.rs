//! HTTPS servers. As in Jellyfin's own apps, a server's certificate has to be one this computer trusts:
//! from a public authority (Let's Encrypt…), or your own once it's among the system's trusted
//! certificates. The app's requests, the page's pictures and the player all go by that list.

use std::error::Error;

/// Why an https:// address can't be reached, when it's because of its certificate: "expired", "name"
/// (it's for another address) or "untrusted". None: something else, or nothing is wrong.
#[tauri::command]
pub async fn certificate_problem(url: String) -> Option<&'static str> {
    let client = tauri_plugin_http::reqwest::Client::builder().timeout(std::time::Duration::from_secs(10)).build().ok()?;
    kind(&client.get(url).send().await.err()?)
}

/// Goes by the whole chain of causes: the outer error only says "error sending request".
pub fn kind(error: &(dyn Error + 'static)) -> Option<&'static str> {
    let mut text = String::new();
    let mut next = Some(error);
    while let Some(e) = next {
        text.push_str(&format!("{e:?} {e} "));
        next = e.source();
    }
    let text = text.to_lowercase();
    if !text.contains("certificate") {
        return None;
    }
    Some(if text.contains("expired") {
        "expired"
    } else if text.contains("notvalidforname") || text.contains("not valid for name") {
        "name"
    } else {
        "untrusted"
    })
}
