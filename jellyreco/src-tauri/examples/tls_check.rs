//! Can the app's own requests (and on Linux its web view) open this https:// address?
//! Prints "ok" or what's wrong. Used by tools/own_cert_check.py.
fn main() {
    let url = std::env::args().nth(1).expect("an address");
    let started = std::time::Instant::now();
    let client = tauri_plugin_http::reqwest::Client::new();
    eprintln!("client made in {:?}", started.elapsed());
    match tauri::async_runtime::block_on(async { client.get(&url).send().await }) {
        Ok(r) => println!("requests: ok {}", r.status().as_u16()),
        Err(e) => println!("requests: {}", jellyreco_lib::tls::kind(&e).unwrap_or("other error")),
    }
    #[cfg(target_os = "linux")]
    page(&url);
}

#[cfg(target_os = "linux")]
fn page(url: &str) {
    use gtk::prelude::*;
    use webkit2gtk::{LoadEvent, WebViewExt};
    if gtk::init().is_err() {
        println!("web view: no display");
        return;
    }
    let w = gtk::Window::new(gtk::WindowType::Toplevel);
    let v = webkit2gtk::WebView::new();
    // (A refused page "finishes" as well, after the failure.)
    let failed = std::rc::Rc::new(std::cell::Cell::new(false));
    let refused = failed.clone();
    v.connect_load_failed_with_tls_errors(move |_, _, _, _| {
        refused.set(true);
        println!("web view: untrusted");
        gtk::main_quit();
        true
    });
    // Anything else that stops it isn't "ok" either.
    let stopped = failed.clone();
    v.connect_load_failed(move |_, _, _, e| {
        if !stopped.replace(true) {
            println!("web view: failed ({e})");
            gtk::main_quit();
        }
        true
    });
    let seen = failed.clone();
    v.connect_load_changed(move |_, e| {
        if e == LoadEvent::Finished && !seen.get() {
            println!("web view: ok");
            gtk::main_quit();
        }
    });
    gtk::glib::timeout_add_seconds_local_once(20, || {
        println!("web view: timed out");
        gtk::main_quit();
    });
    v.load_uri(url);
    w.add(&v);
    w.show_all();
    gtk::main();
}
