//! Linux: the video under the page. On Wayland it has a surface of its own (wl.rs); this GL area is for
//! X11, and for a Wayland compositor that can't do that.
//!
//! mpv can't draw into a child window under the WebView here
//! (there is no such window on Wayland, and on X11 GTK draws the WebView into the same window), so
//! the app's GTK window gets an overlay: a GL area at the bottom, where mpv draws every frame with
//! its OpenGL render API, and the (transparent) WebView on top with the controls. Works on Wayland
//! and X11 (the approach Celluloid, the GTK mpv player, uses). Everything GTK runs on the main thread.

use super::ffi::{self, Api, OpenGlFbo, OpenGlInitParams, RenderParam};
use gtk::glib;
use gtk::prelude::*;
use libloading::Library;
use std::cell::RefCell;
use std::ffi::{c_char, c_int, c_void, CStr};
use std::sync::{mpsc, Arc, OnceLock};

thread_local! {
    /// The empty box as large as the window's content (wl.rs puts the video where it is).
    static BASE: RefCell<Option<gtk::Box>> = const { RefCell::new(None) };
    static AREA: RefCell<Option<gtk::GLArea>> = const { RefCell::new(None) };
    static RENDER: RefCell<Option<(Arc<Api>, usize)>> = const { RefCell::new(None) };
    /// The player and the display rate it was told (thousandths of a hertz).
    static PLAYER: std::cell::Cell<(usize, i32)> = const { std::cell::Cell::new((0, 0)) };
    /// The video is shown, and how often `playing` was called.
    static SHOWN: std::cell::Cell<bool> = const { std::cell::Cell::new(false) };
    static TURN: std::cell::Cell<u32> = const { std::cell::Cell::new(0) };
    /// Whether the page is see-through (None: not said yet).
    static SEE_THROUGH: std::cell::Cell<Option<bool>> = const { std::cell::Cell::new(None) };
    static TICK: RefCell<Option<gtk::TickCallbackId>> = const { RefCell::new(None) };
}

/// mpv has a new frame waiting (set on mpv's thread, taken on the next display refresh).
static PENDING: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);

/// The app's window, to switch the WebView between see-through (video playing) and opaque.
static WINDOW: OnceLock<tauri::WebviewWindow> = OnceLock::new();

/// See-through only while mpv draws under the page. An opaque WebView (the rest of the time) lets
/// WebKit skip blending the page with what's beneath it on every repaint.
fn see_through(on: bool) {
    if let Some(w) = WINDOW.get() {
        if SEE_THROUGH.with(|s| s.replace(Some(on))) == Some(on) {
            return; // (saying it again repaints the whole page)
        }
        let color = if on { tauri::window::Color(0, 0, 0, 0) } else { tauri::window::Color(0, 0, 0, 255) };
        if let Err(e) = w.set_background_color(Some(color)) {
            if debug() {
                eprintln!("[video] WebView background: {e}");
            }
        }
    }
}

/// Puts a GL area under the WebView (once, at start-up, on the main thread).
pub fn install(window: &tauri::WebviewWindow) -> Result<(), String> {
    let win = window.gtk_window().map_err(|e| e.to_string())?;
    let vbox = window.default_vbox().map_err(|e| e.to_string())?;
    let area = gtk::GLArea::new();
    area.set_hexpand(true);
    area.set_vexpand(true);
    area.set_auto_render(false); // drawn when mpv has a frame (and on resize)
    area.connect_render(|area, _| {
        draw(area);
        glib::Propagation::Stop
    });
    area.connect_resize(|area, _, _| area.queue_render());
    // The overlay's base is an empty box, and the GL area and the WebView both sit on it filling
    // the window (GL area beneath). That way the GL area can be hidden while no video plays: a GL
    // area in the window makes GTK composite the whole window through OpenGL on every repaint
    // (and on X11 read the picture back from the GPU), which slowed down the app even with no video.
    let overlay = gtk::Overlay::new();
    let base = gtk::Box::new(gtk::Orientation::Vertical, 0);
    base.set_hexpand(true);
    base.set_vexpand(true);
    win.remove(&vbox);
    overlay.add(&base);
    overlay.add_overlay(&area);
    overlay.add_overlay(&vbox);
    win.add(&overlay);
    overlay.show_all();
    area.hide();
    AREA.with(|a| *a.borrow_mut() = Some(area));
    base.connect_size_allocate(|b, _| super::wl::moved(b.upcast_ref()));
    base.connect_scale_factor_notify(|b| super::wl::moved(b.upcast_ref()));
    BASE.with(|b| *b.borrow_mut() = Some(base));
    let _ = WINDOW.set(window.clone());
    see_through(false);
    Ok(())
}

/// Before the window's drawing (`invoke` alone waits for a moment with nothing to draw), and not before GTK's own
/// events, which have this priority too: anything higher can run while GTK is about to read from the Wayland
/// connection, and asking the compositor something then (wl.rs, attach) waits forever.
const SOON: glib::Priority = glib::Priority::DEFAULT;

/// Runs `f` on the GTK main thread and waits for it (directly if this is the main thread).
pub fn on_main<T: Send + 'static>(f: impl FnOnce() -> T + Send + 'static) -> T {
    let ctx = glib::MainContext::default();
    if ctx.is_owner() {
        return f();
    }
    let (tx, rx) = mpsc::channel();
    ctx.invoke_with_priority(SOON, move || {
        let _ = tx.send(f());
    });
    rx.recv().expect("the main thread is gone")
}

/// Connects mpv's renderer to the window (main thread). True: on a surface of its own (wl.rs).
pub fn attach(api: Arc<Api>, handle: ffi::Handle) -> Result<bool, String> {
    let h = handle as usize;
    on_main(move || {
        SHOWN.with(|p| p.set(true)); // (shown from the start, as something is about to play)
        if let Some(base) = BASE.with(|b| b.borrow().clone()).filter(|b| super::wl::wanted(b.upcast_ref())) {
            see_through(true);
            match super::wl::attach(api.clone(), h as ffi::Handle, base.upcast_ref()) {
                Ok(()) => return Ok(true),
                Err(e) => eprintln!("[video] no surface of its own ({e}): drawn in the window"),
            }
        }
        attach_here(api, h as ffi::Handle).map(|()| false)
    })
}

/// JELLYRECO_DEBUG_VIDEO=1 prints what the video surface does (for bug reports).
pub fn debug() -> bool {
    static ON: OnceLock<bool> = OnceLock::new();
    *ON.get_or_init(|| std::env::var_os("JELLYRECO_DEBUG_VIDEO").is_some())
}

fn attach_here(api: Arc<Api>, handle: ffi::Handle) -> Result<(), String> {
    let (Some(create), Some(set_update)) = (api.render_context_create, api.render_context_set_update_callback) else {
        return Err("This libmpv has no render API.".into());
    };
    let area = AREA.with(|a| a.borrow().clone()).ok_or("The video surface isn't ready.")?;
    // Shown (and so given its GL context) only while a video is open.
    area.show();
    area.realize();
    see_through(true);
    area.make_current();
    if let Some(e) = area.error() {
        return Err(format!("OpenGL isn't available: {e}"));
    }
    let mut init = OpenGlInitParams { get_proc_address: Some(get_proc_address), get_proc_address_ctx: std::ptr::null_mut() };
    let api_type = ffi::cstring("opengl");
    let mut params = vec![
        RenderParam { kind: ffi::RENDER_PARAM_API_TYPE, data: api_type.as_ptr() as *mut c_void },
        RenderParam { kind: ffi::RENDER_PARAM_OPENGL_INIT_PARAMS, data: &mut init as *mut _ as *mut c_void },
    ];
    // The display lets mpv share hardware-decoded frames with OpenGL (VA-API, VDPAU).
    let (kind, display) = native_display();
    if !display.is_null() {
        params.push(RenderParam { kind, data: display });
    }
    params.push(RenderParam { kind: ffi::RENDER_PARAM_INVALID, data: std::ptr::null_mut() });
    let mut ctx: ffi::RenderContext = std::ptr::null_mut();
    // SAFETY: documented render API call with a null-terminated parameter list; the GL context is current.
    let rc = unsafe { create(&mut ctx, handle, params.as_mut_ptr()) };
    if rc < 0 || ctx.is_null() {
        return Err(format!("mpv's renderer didn't start: {}", api.error(rc)));
    }
    // A frame that was still waiting when the last video closed mustn't hold back this one's.
    PENDING.store(false, std::sync::atomic::Ordering::Release);
    // SAFETY: the callback only schedules a redraw on the main thread.
    unsafe { set_update(ctx, Some(on_update), std::ptr::null_mut()) };
    RENDER.with(|r| *r.borrow_mut() = Some((api, ctx as usize)));
    PLAYER.with(|p| p.set((handle as usize, 0)));
    follow_display(&area);
    // New frames are drawn on the display's own refresh (GTK's frame clock), so video keeps moving
    // at the screen's rate without waiting for something else in the window to redraw (that made
    // playback look stuck until you paused and played again), and high refresh rates are kept.
    // (`next_frame` below: a tick callback that's there only while a frame is waiting.)
    if debug() {
        eprintln!("[video] renderer attached (display param {kind}, {}x{})", area.allocated_width(), area.allocated_height());
    }
    area.queue_render();
    Ok(())
}

/// Playback starts (true) or has stopped. mpv stays ready between two videos: without this the last one's final
/// picture stayed under the page, and the page see-through, until the app was closed. From any thread.
pub fn playing(on: bool) {
    let (told, done) = mpsc::channel();
    glib::MainContext::default().invoke_with_priority(SOON, move || {
        let turn = TURN.with(|t| { t.set(t.get() + 1); t.get() });
        if !open() {
            return;
        }
        see_through(on);
        let _ = told.send(());
        if on {
            return picture(true);
        }
        // Under the solid page nobody sees the video any more: its surface goes a moment later, and not at all
        // between two videos.
        glib::timeout_add_local_once(std::time::Duration::from_millis(400), move || {
            if TURN.with(|t| t.get()) == turn {
                picture(false);
            }
        });
    });
    // The page is solid before it's told that the video has stopped, and only then draws the app again: drawn while
    // it was see-through, some of it was missing for a moment. (Not forever: the app may be closing.)
    if !on {
        let _ = done.recv_timeout(std::time::Duration::from_millis(300));
    }
}

/// Shows the video's surface under the page, or takes it away (main thread).
fn picture(on: bool) {
    if !open() || SHOWN.with(|p| p.replace(on)) == on {
        return;
    }
    super::wl::show(on);
    if let Some(area) = AREA.with(|a| a.borrow().clone()).filter(|_| in_window()) {
        PENDING.store(false, std::sync::atomic::Ordering::Release);
        if on {
            area.show();
            area.queue_render();
        } else {
            area.hide();
        }
    }
}

/// A video is open (main thread).
pub fn open() -> bool {
    in_window() || super::wl::open()
}

/// A video is drawn in the window itself, under the page (main thread).
pub fn in_window() -> bool {
    RENDER.with(|r| r.borrow().is_some())
}

/// Frees mpv's renderer (main thread; before mpv itself is destroyed).
pub fn detach() {
    if on_main(super::wl::detach) {
        on_main(|| see_through(false));
        return;
    }
    on_main(|| {
        if let Some(id) = TICK.with(|t| t.borrow_mut().take()) {
            id.remove();
        }
        PLAYER.with(|p| p.set((0, 0)));
        let Some((api, ctx)) = RENDER.with(|r| r.borrow_mut().take()) else { return };
        if let Some(area) = AREA.with(|a| a.borrow().clone()) {
            area.make_current();
            if let Some(free) = api.render_context_free {
                // SAFETY: the context belongs to this GL area and isn't used after this.
                unsafe { free(ctx as ffi::RenderContext) };
            }
            area.queue_render();
        }
    });
    on_main(|| {
        if let Some(area) = AREA.with(|a| a.borrow().clone()) {
            area.hide();
        }
        see_through(false);
    })
}

/// mpv has a new frame (called on one of mpv's threads): redraw on the main thread.
unsafe extern "C" fn on_update(_: *mut c_void) {
    if !PENDING.swap(true, std::sync::atomic::Ordering::AcqRel) {
        glib::MainContext::default().invoke_with_priority(glib::Priority::HIGH, next_frame);
    }
}

/// Draws the waiting frame on the display's next refresh: one redraw per refresh at most, however
/// often mpv calls, and none while nothing moves. (The tick callback used to stay for as long as a
/// video was open, which kept GTK's frame clock running at the screen's full rate, 144 times a second
/// for a 24 fps film, and just the same while paused.)
fn next_frame() {
    let Some(area) = AREA.with(|a| a.borrow().clone()) else { return };
    if RENDER.with(|r| r.borrow().is_none()) {
        PENDING.store(false, std::sync::atomic::Ordering::Release); // opening or closing: drawn there
        return;
    }
    if TICK.with(|t| t.borrow().is_some()) {
        return;
    }
    let id = area.add_tick_callback(|area, _| {
        TICK.with(|t| t.borrow_mut().take());
        follow_display(area);
        if PENDING.swap(false, std::sync::atomic::Ordering::AcqRel) {
            area.queue_render();
        }
        glib::ControlFlow::Break
    });
    TICK.with(|t| *t.borrow_mut() = Some(id));
}

/// Tells mpv the refresh rate of the monitor the window is on (its render API can't ask), at the start
/// and whenever the window is on another monitor or the monitor changes its rate. Smooth motion and
/// the player's info need it.
fn follow_display(area: &gtk::GLArea) {
    let (player, told) = PLAYER.with(|p| p.get());
    let rate = area.window().and_then(|w| w.display().monitor_at_window(&w)).map(|m| m.refresh_rate()).unwrap_or(0);
    if player == 0 || rate <= 0 || rate == told {
        return;
    }
    PLAYER.with(|p| p.set((player, rate)));
    let Some(api) = RENDER.with(|r| r.borrow().as_ref().map(|(api, _)| api.clone())) else { return };
    tell_rate(&api, player, rate);
}

/// The display's refresh rate, in thousandths of a hertz.
pub fn tell_rate(api: &Api, player: usize, rate: i32) {
    const FORMAT_DOUBLE: c_int = 5;
    let mut hz = f64::from(rate) / 1000.0;
    // SAFETY: a live player (cleared before mpv goes); mpv copies the value; asynchronous, so the
    // main thread never waits for the player.
    unsafe { (api.set_property_async)(player as ffi::Handle, 0, c"display-fps-override".as_ptr(), FORMAT_DOUBLE, &mut hz as *mut f64 as *mut c_void) };
    if debug() {
        eprintln!("[video] display: {hz} Hz");
    }
}

const GL_COLOR_BUFFER_BIT: u32 = 0x4000;
const GL_DRAW_FRAMEBUFFER_BINDING: u32 = 0x8CA6;

fn draw(area: &gtk::GLArea) {
    let gl = loader();
    let drawn = RENDER.with(|r| {
        let r = r.borrow();
        let Some((api, ctx)) = r.as_ref() else { return false };
        let (Some(render), Some(update)) = (api.render_context_render, api.render_context_update) else { return false };
        let scale = area.scale_factor();
        let (w, h) = (area.allocated_width() * scale, area.allocated_height() * scale);
        let mut fbo_id: c_int = 0;
        if let Some(get) = gl.get_integerv {
            // SAFETY: GTK made the area's context current for this render signal.
            unsafe { get(GL_DRAW_FRAMEBUFFER_BINDING, &mut fbo_id) };
        }
        if debug() {
            static FRAMES: std::sync::atomic::AtomicU32 = std::sync::atomic::AtomicU32::new(0);
            let n = FRAMES.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
            if n < 5 || n % 120 == 0 {
                static LAST: std::sync::Mutex<Option<std::time::Instant>> = std::sync::Mutex::new(None);
                let since = LAST.lock().ok().and_then(|mut l| l.replace(std::time::Instant::now())).map(|t| t.elapsed().as_secs_f64()).unwrap_or(0.0);
                let rate = if n >= 120 && since > 0.0 { format!(", {:.1} a second", 120.0 / since) } else { String::new() };
                eprintln!("[video] frame {n}: fbo {fbo_id}, {w}x{h}{rate}");
            }
        }
        let mut fbo = OpenGlFbo { fbo: fbo_id, w, h, internal_format: 0 };
        let mut flip: c_int = 1;
        // Never wait for the frame's display time here: this runs on GTK's main thread, which also
        // delivers the mouse, window changes (full screen, maximize) and the page's own updates.
        // Waiting (mpv's default, up to video-timing-offset per frame) held all of that up while a
        // video played. The frame is drawn at the display refresh it's due on instead.
        let mut block: c_int = 0;
        let mut params = [
            RenderParam { kind: ffi::RENDER_PARAM_OPENGL_FBO, data: &mut fbo as *mut _ as *mut c_void },
            RenderParam { kind: ffi::RENDER_PARAM_FLIP_Y, data: &mut flip as *mut _ as *mut c_void },
            RenderParam { kind: ffi::RENDER_PARAM_BLOCK_FOR_TARGET_TIME, data: &mut block as *mut _ as *mut c_void },
            RenderParam { kind: ffi::RENDER_PARAM_INVALID, data: std::ptr::null_mut() },
        ];
        // SAFETY: valid context and parameters; mpv draws into the bound framebuffer.
        unsafe {
            update(*ctx as ffi::RenderContext);
            render(*ctx as ffi::RenderContext, params.as_mut_ptr());
            if let Some(swap) = api.render_context_report_swap {
                swap(*ctx as ffi::RenderContext);
            }
        }
        true
    });
    if !drawn {
        // Nothing playing: black (the page covers it unless a video is open).
        if let (Some(color), Some(clear)) = (gl.clear_color, gl.clear) {
            unsafe {
                color(0.0, 0.0, 0.0, 1.0);
                clear(GL_COLOR_BUFFER_BIT);
            }
        }
    }
}

// MARK: OpenGL entry points (EGL on Wayland, GLX on X11; libglvnd provides both)

type GetProc = unsafe extern "C" fn(*const c_char) -> *mut c_void;
type CurrentContext = unsafe extern "C" fn() -> *mut c_void;

struct Loader {
    _egl: Option<Library>,
    _glx: Option<Library>,
    egl_get_proc: Option<GetProc>,
    egl_current: Option<CurrentContext>,
    glx_get_proc: Option<GetProc>,
    get_integerv: Option<unsafe extern "C" fn(u32, *mut c_int)>,
    clear_color: Option<unsafe extern "C" fn(f32, f32, f32, f32)>,
    clear: Option<unsafe extern "C" fn(u32)>,
}
// The library handles and plain function pointers are fine to share between threads.
unsafe impl Send for Loader {}
unsafe impl Sync for Loader {}

static LOADER: OnceLock<Loader> = OnceLock::new();

fn loader() -> &'static Loader {
    LOADER.get_or_init(|| unsafe {
        let egl = Library::new("libEGL.so.1").ok();
        let glx = Library::new("libGL.so.1").ok();
        let egl_get_proc = egl.as_ref().and_then(|l| l.get::<GetProc>(b"eglGetProcAddress\0").ok().map(|f| *f));
        let egl_current = egl.as_ref().and_then(|l| l.get::<CurrentContext>(b"eglGetCurrentContext\0").ok().map(|f| *f));
        let glx_get_proc = glx.as_ref().and_then(|l| l.get::<GetProc>(b"glXGetProcAddressARB\0").ok().map(|f| *f));
        let mut l = Loader { _egl: egl, _glx: glx, egl_get_proc, egl_current, glx_get_proc, get_integerv: None, clear_color: None, clear: None };
        let find = |l: &Loader, name: &[u8]| lookup(l, CStr::from_bytes_with_nul(name).unwrap().as_ptr());
        l.get_integerv = std::mem::transmute::<*mut c_void, Option<unsafe extern "C" fn(u32, *mut c_int)>>(find(&l, b"glGetIntegerv\0"));
        l.clear_color = std::mem::transmute::<*mut c_void, Option<unsafe extern "C" fn(f32, f32, f32, f32)>>(find(&l, b"glClearColor\0"));
        l.clear = std::mem::transmute::<*mut c_void, Option<unsafe extern "C" fn(u32)>>(find(&l, b"glClear\0"));
        l
    })
}

/// A GL function for the context GTK made current (EGL if that's what's current, else GLX).
unsafe fn lookup(l: &Loader, name: *const c_char) -> *mut c_void {
    let egl_active = l.egl_current.map(|f| !f().is_null()).unwrap_or(false);
    let first = if egl_active { l.egl_get_proc } else { l.glx_get_proc };
    let second = if egl_active { l.glx_get_proc } else { l.egl_get_proc };
    for f in [first, second].into_iter().flatten() {
        let p = f(name);
        if !p.is_null() {
            return p;
        }
    }
    std::ptr::null_mut()
}

pub unsafe extern "C" fn get_proc_address(_: *mut c_void, name: *const c_char) -> *mut c_void {
    lookup(loader(), name)
}

/// A GPU's render node: none in a virtual machine without one.
pub fn has_render_node() -> bool {
    std::fs::read_dir("/dev/dri").map(|d| d.flatten().any(|e| e.file_name().to_string_lossy().starts_with("renderD"))).unwrap_or(false)
}

/// The Wayland wl_display or X11 Display behind GTK (null if neither).
fn native_display() -> (c_int, *mut c_void) {
    use glib::translate::ToGlibPtr;
    let Some(display) = gtk::gdk::Display::default() else { return (0, std::ptr::null_mut()) };
    let kind = display.type_().name().to_string();
    let raw: *mut gtk::gdk::ffi::GdkDisplay = display.to_glib_none().0;
    // SAFETY: GDK's own backend accessors, resolved from the already-loaded GDK library.
    unsafe {
        let this = libloading::os::unix::Library::this();
        // libva's Wayland backend crashes on a compositor without a GPU behind it (no render node,
        // e.g. a virtual machine): there mpv decodes with a copy instead of zero-copy.
        if kind.contains("Wayland") && !has_render_node() {
            return (0, std::ptr::null_mut());
        }
        if kind.contains("Wayland") {
            if let Ok(f) = this.get::<unsafe extern "C" fn(*mut gtk::gdk::ffi::GdkDisplay) -> *mut c_void>(b"gdk_wayland_display_get_wl_display\0") {
                return (ffi::RENDER_PARAM_WL_DISPLAY, f(raw));
            }
        } else if kind.contains("X11") {
            if let Ok(f) = this.get::<unsafe extern "C" fn(*mut gtk::gdk::ffi::GdkDisplay) -> *mut c_void>(b"gdk_x11_display_get_xdisplay\0") {
                return (ffi::RENDER_PARAM_X11_DISPLAY, f(raw));
            }
        }
    }
    (0, std::ptr::null_mut())
}

#[cfg(test)]
mod tests {
    use super::*;
    use glib::translate::IntoGlib;

    /// A big window that never stops drawing (GTK draws at priority 120): what other threads ask of the main thread,
    /// and the answers for the page (wry, vendor/), still have their turn. With `invoke`'s own priority they waited
    /// for a moment without drawing, and a video didn't start in a maximized window at 4K.
    #[test]
    fn answers_go_before_drawing() {
        let ctx = glib::MainContext::default();
        let _mine = ctx.acquire().unwrap();
        let drawing = glib::source::idle_source_new(None, glib::Priority::from(120), || {
            std::thread::sleep(std::time::Duration::from_millis(1));
            glib::ControlFlow::Continue
        });
        drawing.attach(Some(&ctx));
        let asked = std::thread::spawn(|| on_main(|| 7));
        let (idle, late) = mpsc::channel();
        std::thread::spawn(move || glib::MainContext::default().invoke(move || { let _ = idle.send(()); }));
        let end = std::time::Instant::now() + std::time::Duration::from_millis(500);
        while std::time::Instant::now() < end {
            ctx.iteration(false);
        }
        assert!(asked.is_finished(), "a busy window held up the main thread's other work");
        assert_eq!(asked.join().unwrap(), 7);
        assert_eq!(SOON.into_glib(), 0, "GTK's own events (GDK_PRIORITY_EVENTS): never in the middle of a read from Wayland");
        assert!(late.try_recv().is_err(), "(this test's window isn't busy enough to show it)");
        drawing.destroy();
        let wry = include_str!("../../vendor/wry/src/webkitgtk/web_context.rs");
        assert!(wry.contains("invoke_with_priority(glib::Priority::DEFAULT, move || {") && !wry.contains(".invoke(move"), "JellyReco's change to wry is missing");
    }
}
