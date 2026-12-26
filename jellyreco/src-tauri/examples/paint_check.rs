//! How long does GTK need to put the page's picture on the screen? paint_check <width> <height> <scale> [old]
//! Draws a picture the way WebKit does (half of it see-through) and prints the time per picture and what came out.
#[cfg(target_os = "linux")]
fn main() {
    use gtk::prelude::*;
    use std::{cell::RefCell, rc::Rc, time::Instant};
    let a: Vec<String> = std::env::args().collect();
    let (w, h, k): (i32, i32, i32) = (a[1].parse().unwrap(), a[2].parse().unwrap(), a[3].parse().unwrap());
    gtk::init().unwrap();
    let win = gtk::Window::new(gtk::WindowType::Toplevel);
    win.set_decorated(false);
    win.set_visual(GtkWindowExt::screen(&win).and_then(|s| s.rgba_visual()).as_ref());
    win.set_app_paintable(true);
    win.set_default_size(w, h);
    let area = gtk::DrawingArea::new();
    win.add(&area);
    let (tw, th) = (w * k, h * k);
    let made: Rc<RefCell<Option<(gtk::gdk::GLContext, u32)>>> = Rc::default();
    let times = Rc::new(RefCell::new(vec![]));
    if a.get(4).is_none() {
        jellyreco_lib::display::pace::nothing_under(&area);
    }
    let (m, t) = (made.clone(), times.clone());
    area.connect_draw(move |v, cr| {
        use gtk::glib::translate::ToGlibPtr;
        let window = v.window().unwrap();
        let start = Instant::now();
        let mut m = m.borrow_mut();
        // SAFETY: plain GL calls with GDK's context current.
        unsafe {
            let gl = libloading::os::unix::Library::new("libGL.so.1").unwrap();
            if m.is_none() {
                let ctx = window.create_gl_context().unwrap();
                ctx.realize().unwrap();
                ctx.make_current();
                let gen: libloading::os::unix::Symbol<unsafe extern "C" fn(i32, *mut u32)> = gl.get(b"glGenTextures\0").unwrap();
                let bind: libloading::os::unix::Symbol<unsafe extern "C" fn(u32, u32)> = gl.get(b"glBindTexture\0").unwrap();
                let param: libloading::os::unix::Symbol<unsafe extern "C" fn(u32, u32, i32)> = gl.get(b"glTexParameteri\0").unwrap();
                let image: libloading::os::unix::Symbol<unsafe extern "C" fn(u32, i32, i32, i32, i32, i32, u32, u32, *const std::ffi::c_void)> = gl.get(b"glTexImage2D\0").unwrap();
                let mut id = 0;
                gen(1, &mut id);
                bind(0xDE1, id);
                param(0xDE1, 0x2801, 0x2601);
                param(0xDE1, 0x2800, 0x2601);
                let px: Vec<u32> = (0..tw * th).map(|i| if (i % tw) < tw / 2 { 0xFF20_80E0 } else { 0x4010_2030 }).collect();
                image(0xDE1, 0, 0x8058, tw, th, 0, 0x1908, 0x1401, px.as_ptr().cast());
                *m = Some((ctx, id));
            }
            let id = m.as_ref().unwrap().1;
            gtk::gdk::ffi::gdk_cairo_draw_from_gl(cr.to_raw_none(), window.to_glib_none().0, id as i32, 0x1702, k, 0, 0, tw, th);
        }
        let t = t.clone();
        gtk::glib::idle_add_local_full(gtk::glib::Priority::HIGH, move || {
            t.borrow_mut().push(start.elapsed().as_secs_f64() * 1000.0);
            gtk::glib::ControlFlow::Break
        });
        gtk::glib::Propagation::Proceed
    });
    area.add_tick_callback(|v, _| {
        v.queue_draw();
        gtk::glib::ControlFlow::Continue
    });
    win.show_all();
    gtk::glib::timeout_add_seconds_local_once(9, move || {
        let mut t = times.borrow().clone();
        t.drain(..3.min(t.len()));
        t.sort_by(f64::total_cmp);
        println!("PAINT {:.1} ms a picture ({} of them, {}x{})", t[t.len() / 2], t.len(), tw, th);
        gtk::main_quit();
    });
    gtk::main();
}
#[cfg(not(target_os = "linux"))]
fn main() {}
