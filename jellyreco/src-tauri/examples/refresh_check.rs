//! What refresh rate does WebKit give a page on each monitor? Prints frames per second.
#[cfg(target_os = "linux")]
fn main() {
    use gtk::prelude::*;
    use webkit2gtk::{WebViewExt, SettingsExt};
    if std::env::var_os("NO_FIX").is_none() { jellyreco_lib::display::vblank::install(); }
    gtk::init().unwrap();
    let w = gtk::Window::new(gtk::WindowType::Toplevel);
    w.set_default_size(300, 200);
    let v = webkit2gtk::WebView::new();
    if let Some(s) = WebViewExt::settings(&v) { s.set_enable_write_console_messages_to_stdout(true); }
    jellyreco_lib::display::page_at_display_rate(&v);
    v.load_html("<body><script>let n=0,t=performance.now();function f(){n++;const d=performance.now()-t;if(d>2000){console.log('PAGE '+Math.round(n*1000/d)+' frames a second');n=0;t=performance.now()}requestAnimationFrame(f)}f()</script>", None);
    w.add(&v);
    w.show_all();
    gtk::main();
}
#[cfg(not(target_os = "linux"))]
fn main() {}
