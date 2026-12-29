//! Wayland: the video on a surface of its own, under the app's window.
//!
//! The window's page is see-through while a video plays; beneath it the compositor shows the video's
//! own surface (a subsurface of the window), drawn by mpv's OpenGL renderer on a thread of its own and
//! paced by that surface's frame callbacks, as mpv's own Wayland window does. So a video frame costs
//! nothing but itself: GTK doesn't put the window and the page together again for it (the GL area in
//! gl.rs needs that, on the main thread, for every frame: too slow for smooth motion on a 165 Hz
//! display), and mpv sees the display's real refreshes.
//!
//! Under the video is a black surface exactly as large as the window's content (it changes size in the
//! same moment as the window), so the desktop never shines through while the video follows a resize.

use super::ffi::{self, Api, OpenGlFbo, OpenGlInitParams, RenderParam};
use super::gl;
use gtk::glib;
use gtk::prelude::*;
use std::cell::RefCell;
use std::ffi::{c_int, c_ulong, c_void};
use std::os::fd::{AsFd, AsRawFd, FromRawFd, OwnedFd};
use std::sync::{mpsc, Arc, Condvar, Mutex};
use std::time::{Duration, Instant};
use wayland_client::globals::{registry_queue_init, GlobalListContents};
use wayland_client::protocol::{
    wl_buffer::WlBuffer, wl_callback, wl_callback::WlCallback, wl_compositor::WlCompositor, wl_region::WlRegion, wl_registry, wl_shm, wl_shm::WlShm,
    wl_shm_pool::WlShmPool, wl_subcompositor::WlSubcompositor, wl_subsurface::WlSubsurface, wl_surface, wl_surface::WlSurface,
};
use wayland_client::{delegate_noop, Connection, Dispatch, EventQueue, Proxy, QueueHandle};
use wayland_protocols::wp::fractional_scale::v1::client::{
    wp_fractional_scale_manager_v1::WpFractionalScaleManagerV1,
    wp_fractional_scale_v1::{self, WpFractionalScaleV1},
};
use wayland_protocols::wp::viewporter::client::{wp_viewport::WpViewport, wp_viewporter::WpViewporter};

/// Where the video goes in the window (in the window's own units) and the display's scale.
#[derive(Clone, Copy, PartialEq, Debug)]
struct Place {
    x: i32,
    y: i32,
    w: i32,
    h: i32,
    scale: i32,
}

/// What the drawing thread is told.
struct Todo {
    /// mpv has something to draw.
    frame: bool,
    place: Place,
    /// Something plays: otherwise the video's surface is taken away (its last picture would stay there).
    show: bool,
    stop: bool,
}

struct Shared {
    todo: Mutex<Todo>,
    changed: Condvar,
}

struct State {
    /// The compositor is ready for the next frame.
    ready: bool,
    /// The display's exact scale in 120ths (GTK only knows whole ones: at 120 % it draws at 200 %).
    scale: Option<u32>,
}

impl Dispatch<wl_registry::WlRegistry, GlobalListContents> for State {
    fn event(_: &mut Self, _: &wl_registry::WlRegistry, _: wl_registry::Event, _: &GlobalListContents, _: &Connection, _: &QueueHandle<Self>) {}
}
impl Dispatch<WlCallback, ()> for State {
    fn event(s: &mut Self, _: &WlCallback, _: wl_callback::Event, _: &(), _: &Connection, _: &QueueHandle<Self>) {
        s.ready = true;
    }
}
impl Dispatch<WpFractionalScaleV1, ()> for State {
    fn event(s: &mut Self, _: &WpFractionalScaleV1, e: wp_fractional_scale_v1::Event, _: &(), _: &Connection, _: &QueueHandle<Self>) {
        if let wp_fractional_scale_v1::Event::PreferredScale { scale } = e {
            s.scale = Some(scale);
        }
    }
}
impl Dispatch<WlSurface, ()> for State {
    fn event(_: &mut Self, _: &WlSurface, _: wl_surface::Event, _: &(), _: &Connection, _: &QueueHandle<Self>) {}
}
impl Dispatch<WlShm, ()> for State {
    fn event(_: &mut Self, _: &WlShm, _: wl_shm::Event, _: &(), _: &Connection, _: &QueueHandle<Self>) {}
}
delegate_noop!(State: ignore WlBuffer);
delegate_noop!(State: WlCompositor);
delegate_noop!(State: WlSubcompositor);
delegate_noop!(State: WlSubsurface);
delegate_noop!(State: WlRegion);
delegate_noop!(State: WlShmPool);
delegate_noop!(State: WpFractionalScaleManagerV1);
delegate_noop!(State: WpViewporter);
delegate_noop!(State: WpViewport);

/// The video that's open (GTK's main thread).
struct Video {
    conn: Connection,
    shared: Arc<Shared>,
    thread: Option<std::thread::JoinHandle<()>>,
    api: Arc<Api>,
    player: usize,
    /// The display rate mpv was told (thousandths of a hertz).
    rate: i32,
    rate_timer: Option<glib::SourceId>,
    window: gtk::Window,
    video: WlSurface,
    video_sub: WlSubsurface,
    video_view: WpViewport,
    black: WlSurface,
    black_sub: WlSubsurface,
    black_view: WpViewport,
    buffer: WlBuffer,
    // Kept for the objects above (their events are never needed).
    _queue: EventQueue<State>,
}

thread_local! {
    static VIDEO: RefCell<Option<Video>> = const { RefCell::new(None) };
}

fn debug() -> bool {
    gl::debug()
}

/// Whether the window is on Wayland (JELLYRECO_VIDEO=gtk: the GL area in the window, as on X11).
pub fn wanted(area: &gtk::Widget) -> bool {
    std::env::var("JELLYRECO_VIDEO").as_deref() != Ok("gtk") && area.display().type_().name().contains("Wayland")
}

fn place_of(widget: &gtk::Widget, window: &gtk::Window) -> Place {
    let (x, y) = widget.translate_coordinates(window, 0, 0).unwrap_or((0, 0));
    Place { x, y, w: widget.allocated_width().max(1), h: widget.allocated_height().max(1), scale: widget.scale_factor().max(1) }
}

/// The window's content changed its size, place or scale.
pub fn moved(widget: &gtk::Widget) {
    VIDEO.with(|v| {
        let v = v.borrow();
        let Some(v) = v.as_ref() else { return };
        let place = place_of(widget, &v.window);
        v.arrange(place);
    });
}

impl Video {
    /// Puts both surfaces where the window's content is. The places and the black one's size count from
    /// the window's next frame on; the video is drawn at its new size by its thread.
    fn arrange(&self, p: Place) {
        self.video_sub.set_position(p.x, p.y);
        self.black_sub.set_position(p.x, p.y);
        self.black_view.set_destination(p.w, p.h);
        self.black.commit();
        let _ = self.conn.flush();
        self.window.queue_draw();
        let mut todo = self.shared.todo.lock().unwrap();
        if todo.place != p {
            todo.place = p;
            self.shared.changed.notify_all();
        }
    }

    /// Tells mpv the refresh rate of the monitor the window is on (its render API can't ask).
    fn follow_display(&mut self) {
        let rate = self.window.window().and_then(|w| w.display().monitor_at_window(&w)).map(|m| m.refresh_rate()).unwrap_or(0);
        if rate <= 0 || rate == self.rate {
            return;
        }
        self.rate = rate;
        gl::tell_rate(&self.api, self.player, rate);
    }
}

/// Playback starts (true) or stopped (main thread).
pub fn show(on: bool) {
    VIDEO.with(|v| {
        if let Some(v) = v.borrow().as_ref() {
            v.shared.todo.lock().unwrap().show = on;
            v.shared.changed.notify_all();
        }
    });
}

/// Opens the video's surface and connects mpv to it (main thread).
pub fn attach(api: Arc<Api>, handle: ffi::Handle, widget: &gtk::Widget) -> Result<(), String> {
    let window: gtk::Window = widget.toplevel().and_then(|t| t.downcast().ok()).ok_or("no window")?;
    let gdk_window = window.window().ok_or("window not shown")?;
    let (display, parent_ptr) = gdk_pointers(&gdk_window)?;
    // SAFETY: GTK's own connection, which lives as long as the app.
    let conn = Connection::from_backend(unsafe { wayland_backend::client::Backend::from_foreign_display(display.cast()) });
    let (globals, queue) = registry_queue_init::<State>(&conn).map_err(|e| e.to_string())?;
    let qh = queue.handle();
    let compositor: WlCompositor = globals.bind(&qh, 3..=4, ()).map_err(|e| format!("wl_compositor: {e}"))?;
    let subcompositor: WlSubcompositor = globals.bind(&qh, 1..=1, ()).map_err(|e| format!("wl_subcompositor: {e}"))?;
    let shm: WlShm = globals.bind(&qh, 1..=1, ()).map_err(|e| format!("wl_shm: {e}"))?;
    let viewporter: WpViewporter = globals.bind(&qh, 1..=1, ()).map_err(|e| format!("wp_viewporter: {e}"))?;
    let scales: Option<WpFractionalScaleManagerV1> = globals.bind(&qh, 1..=1, ()).ok();
    // SAFETY: the window's live surface.
    let parent = unsafe { wayland_backend::client::ObjectId::from_ptr(WlSurface::interface(), parent_ptr.cast()) }
        .map_err(|e| e.to_string())
        .and_then(|id| WlSurface::from_id(&conn, id).map_err(|e| e.to_string()))?;

    let nothing = compositor.create_region(&qh, ());
    let under = || {
        let s = compositor.create_surface(&qh, ());
        s.set_input_region(Some(&nothing)); // the pointer belongs to the page
        let sub = subcompositor.get_subsurface(&s, &parent, &qh, ());
        sub.place_below(&parent);
        let view = viewporter.get_viewport(&s, &qh, ());
        (s, sub, view)
    };
    let (black, black_sub, black_view) = under();
    let (video, video_sub, video_view) = under(); // (directly under the window, so above the black one)
    video_sub.set_desync();
    let all = compositor.create_region(&qh, ());
    all.add(0, 0, i32::MAX, i32::MAX);
    video.set_opaque_region(Some(&all));
    black.set_opaque_region(Some(&all));
    all.destroy();
    nothing.destroy();
    let buffer = black_pixel(&shm, &qh)?;
    black.attach(Some(&buffer), 0, 0);
    black.damage(0, 0, i32::MAX, i32::MAX);

    let place = place_of(widget, &window);
    let shared = Arc::new(Shared { todo: Mutex::new(Todo { frame: false, place, show: true, stop: false }), changed: Condvar::new() });
    let (tell, told) = mpsc::channel();
    let thread = {
        let (conn, shared, api, player) = (conn.clone(), shared.clone(), api.clone(), handle as usize);
        let (surface, view, display) = (video.clone(), video_view.clone(), display as usize);
        std::thread::Builder::new()
            .name("video".into())
            .spawn(move || draw_thread(conn, shared, api, player, surface, view, scales, display, tell))
            .map_err(|e| e.to_string())?
    };
    let mut v = Video {
        conn, shared, thread: Some(thread), api, player: handle as usize, rate: 0, rate_timer: None, window, video, video_sub, video_view, black, black_sub, black_view,
        buffer, _queue: queue,
    };
    if let Err(e) = told.recv().unwrap_or_else(|_| Err("the video thread stopped".into())) {
        v.close(true);
        return Err(e);
    }
    v.arrange(place);
    v.follow_display();
    // (Wayland doesn't say so when a window moves to another monitor.)
    v.rate_timer = Some(glib::timeout_add_seconds_local(2, || {
        VIDEO.with(|v| if let Some(v) = v.borrow_mut().as_mut() { v.follow_display() });
        glib::ControlFlow::Continue
    }));
    VIDEO.with(|slot| *slot.borrow_mut() = Some(v));
    Ok(())
}

/// A video is open on its own surface (main thread).
pub fn open() -> bool {
    VIDEO.with(|v| v.borrow().is_some())
}

/// Frees mpv's renderer and takes the surfaces away (main thread). False: none was open.
pub fn detach() -> bool {
    let Some(mut v) = VIDEO.with(|v| v.borrow_mut().take()) else { return false };
    v.close(false);
    true
}

impl Video {
    fn close(&mut self, now: bool) {
        if let Some(t) = self.rate_timer.take() {
            t.remove();
        }
        self.shared.todo.lock().unwrap().stop = true;
        self.shared.changed.notify_all();
        if let Some(t) = self.thread.take() {
            let _ = t.join();
        }
        self.video_view.destroy();
        self.video_sub.destroy();
        self.video.destroy();
        // The black one stays until the page has had time to cover it, or the desktop would flash through.
        let (view, sub, surface, buffer, conn) = (self.black_view.clone(), self.black_sub.clone(), self.black.clone(), self.buffer.clone(), self.conn.clone());
        let end = move || {
            view.destroy();
            sub.destroy();
            surface.destroy();
            buffer.destroy();
            let _ = conn.flush();
        };
        if now {
            end();
        } else {
            let _ = self.conn.flush();
            glib::timeout_add_local_once(Duration::from_millis(400), end);
        }
    }
}

/// GTK's wl_display and the window's wl_surface.
fn gdk_pointers(window: &gtk::gdk::Window) -> Result<(*mut c_void, *mut c_void), String> {
    use glib::translate::ToGlibPtr;
    // SAFETY: GDK's Wayland accessors, resolved from the loaded GDK.
    unsafe {
        let this = libloading::os::unix::Library::this();
        let get_display = this
            .get::<unsafe extern "C" fn(*mut gtk::gdk::ffi::GdkDisplay) -> *mut c_void>(b"gdk_wayland_display_get_wl_display\0")
            .map_err(|e| e.to_string())?;
        let get_surface = this
            .get::<unsafe extern "C" fn(*mut gtk::gdk::ffi::GdkWindow) -> *mut c_void>(b"gdk_wayland_window_get_wl_surface\0")
            .map_err(|e| e.to_string())?;
        let (display, surface) = (get_display(window.display().to_glib_none().0), get_surface(window.to_glib_none().0));
        if display.is_null() || surface.is_null() {
            return Err("no Wayland display/surface".into());
        }
        Ok((display, surface))
    }
}

/// One black pixel, stretched over the window's content by the compositor.
fn black_pixel(shm: &WlShm, qh: &QueueHandle<State>) -> Result<WlBuffer, String> {
    extern "C" {
        fn memfd_create(name: *const std::ffi::c_char, flags: std::ffi::c_uint) -> c_int;
    }
    // SAFETY: a new descriptor (or -1).
    let fd = unsafe { memfd_create(c"jellyreco-black".as_ptr(), 1) };
    if fd < 0 {
        return Err("memfd_create failed".into());
    }
    // SAFETY: just made, nobody else has it.
    let file = std::fs::File::from(unsafe { OwnedFd::from_raw_fd(fd) });
    file.set_len(4).map_err(|e| e.to_string())?; // zeros: black
    let pool = shm.create_pool(file.as_fd(), 4, qh, ());
    let buffer = pool.create_buffer(0, 1, 1, 4, wl_shm::Format::Xrgb8888, qh, ());
    pool.destroy();
    Ok(buffer)
}

// MARK: The drawing thread

type EglDisplay = *mut c_void;
type EglConfig = *mut c_void;
type EglContext = *mut c_void;
type EglSurface = *mut c_void;

/// The few EGL and wayland-egl calls needed (loaded at run time, as GTK does).
struct Egl {
    _egl: libloading::Library,
    _wl: libloading::Library,
    get_display: unsafe extern "C" fn(*mut c_void) -> EglDisplay,
    platform_display: Option<unsafe extern "C" fn(c_int, *mut c_void, *const isize) -> EglDisplay>,
    initialize: unsafe extern "C" fn(EglDisplay, *mut c_int, *mut c_int) -> u32,
    bind_api: unsafe extern "C" fn(u32) -> u32,
    choose_config: unsafe extern "C" fn(EglDisplay, *const c_int, *mut EglConfig, c_int, *mut c_int) -> u32,
    config_attrib: unsafe extern "C" fn(EglDisplay, EglConfig, c_int, *mut c_int) -> u32,
    create_context: unsafe extern "C" fn(EglDisplay, EglConfig, EglContext, *const c_int) -> EglContext,
    create_surface: unsafe extern "C" fn(EglDisplay, EglConfig, *mut c_void, *const c_int) -> EglSurface,
    make_current: unsafe extern "C" fn(EglDisplay, EglSurface, EglSurface, EglContext) -> u32,
    swap_interval: unsafe extern "C" fn(EglDisplay, c_int) -> u32,
    swap_buffers: unsafe extern "C" fn(EglDisplay, EglSurface) -> u32,
    destroy_surface: unsafe extern "C" fn(EglDisplay, EglSurface) -> u32,
    destroy_context: unsafe extern "C" fn(EglDisplay, EglContext) -> u32,
    release_thread: unsafe extern "C" fn() -> u32,
    error: unsafe extern "C" fn() -> c_int,
    window_create: unsafe extern "C" fn(*mut c_void, c_int, c_int) -> *mut c_void,
    window_resize: unsafe extern "C" fn(*mut c_void, c_int, c_int, c_int, c_int),
    window_destroy: unsafe extern "C" fn(*mut c_void),
}

impl Egl {
    fn load() -> Result<Self, String> {
        // SAFETY: standard entry points with their documented signatures.
        unsafe {
            let egl = libloading::Library::new("libEGL.so.1").map_err(|e| e.to_string())?;
            let wl = libloading::Library::new("libwayland-egl.so.1").map_err(|e| e.to_string())?;
            macro_rules! f {
                ($l:ident, $n:literal) => {
                    *$l.get(concat!($n, "\0").as_bytes()).map_err(|e| format!("{}: {e}", $n))?
                };
            }
            Ok(Self {
                get_display: f!(egl, "eglGetDisplay"),
                platform_display: egl.get(b"eglGetPlatformDisplay\0").ok().map(|f| *f),
                initialize: f!(egl, "eglInitialize"),
                bind_api: f!(egl, "eglBindAPI"),
                choose_config: f!(egl, "eglChooseConfig"),
                config_attrib: f!(egl, "eglGetConfigAttrib"),
                create_context: f!(egl, "eglCreateContext"),
                create_surface: f!(egl, "eglCreateWindowSurface"),
                make_current: f!(egl, "eglMakeCurrent"),
                swap_interval: f!(egl, "eglSwapInterval"),
                swap_buffers: f!(egl, "eglSwapBuffers"),
                destroy_surface: f!(egl, "eglDestroySurface"),
                destroy_context: f!(egl, "eglDestroyContext"),
                release_thread: f!(egl, "eglReleaseThread"),
                error: f!(egl, "eglGetError"),
                window_create: f!(wl, "wl_egl_window_create"),
                window_resize: f!(wl, "wl_egl_window_resize"),
                window_destroy: f!(wl, "wl_egl_window_destroy"),
                _egl: egl,
                _wl: wl,
            })
        }
    }
}

/// The surface with its GL context, current on the drawing thread.
struct Screen {
    egl: Egl,
    display: EglDisplay,
    context: EglContext,
    surface: EglSurface,
    window: *mut c_void,
}

impl Screen {
    fn open(wl_display: *mut c_void, wl_surface: *mut c_void, w: i32, h: i32) -> Result<Self, String> {
        const NONE: c_int = 0x3038;
        let egl = Egl::load()?;
        // SAFETY: documented EGL calls in the documented order; every result is checked. The display is
        // the one GTK uses too (EGL returns the same for the same wl_display), so it's never terminated.
        unsafe {
            let fail = |what: &str| format!("{what}: EGL error {:#x}", (egl.error)());
            let mut display = egl.platform_display.map_or(std::ptr::null_mut(), |f| f(0x31D8, wl_display, std::ptr::null()));
            if display.is_null() {
                display = (egl.get_display)(wl_display);
            }
            if display.is_null() || (egl.initialize)(display, std::ptr::null_mut(), std::ptr::null_mut()) == 0 {
                return Err(fail("display"));
            }
            if (egl.bind_api)(0x30A2) == 0 {
                return Err(fail("OpenGL"));
            }
            // Window surface, OpenGL, 8 bits a colour; without alpha if there is one.
            let wanted = [0x3033, 0x0004, 0x3040, 0x0008, 0x3024, 8, 0x3023, 8, 0x3022, 8, NONE];
            let mut configs = [std::ptr::null_mut(); 64];
            let mut n = 0;
            if (egl.choose_config)(display, wanted.as_ptr(), configs.as_mut_ptr(), 64, &mut n) == 0 || n < 1 {
                return Err(fail("config"));
            }
            let bits = |c: EglConfig, a: c_int| {
                let mut v = 0;
                (egl.config_attrib)(display, c, a, &mut v);
                v
            };
            let configs = &configs[..n as usize];
            let eight = |c: &&EglConfig| bits(**c, 0x3024) == 8 && bits(**c, 0x3023) == 8 && bits(**c, 0x3022) == 8;
            let config = *configs.iter().find(|c| eight(c) && bits(**c, 0x3021) == 0).or_else(|| configs.iter().find(eight)).unwrap_or(&configs[0]);
            // OpenGL 3.3 core, else whatever the driver gives.
            let core = [0x3098, 3, 0x30FB, 3, 0x30FD, 1, NONE];
            let mut context = (egl.create_context)(display, config, std::ptr::null_mut(), core.as_ptr());
            if context.is_null() {
                context = (egl.create_context)(display, config, std::ptr::null_mut(), [NONE].as_ptr());
            }
            if context.is_null() {
                return Err(fail("context"));
            }
            let window = (egl.window_create)(wl_surface, w, h);
            let surface = if window.is_null() { std::ptr::null_mut() } else { (egl.create_surface)(display, config, window, std::ptr::null()) };
            let s = Self { egl, display, context, surface, window };
            if s.surface.is_null() || (s.egl.make_current)(display, s.surface, s.surface, s.context) == 0 {
                return Err(format!("surface: EGL error {:#x}", (s.egl.error)())); // (dropped: cleaned up)
            }
            // The thread waits for the compositor itself; EGL's own wait never ends for a hidden window.
            (s.egl.swap_interval)(display, 0);
            Ok(s)
        }
    }
}

impl Drop for Screen {
    fn drop(&mut self) {
        // SAFETY: only this thread uses them.
        unsafe {
            let none = std::ptr::null_mut();
            (self.egl.make_current)(self.display, none, none, none);
            if !self.surface.is_null() {
                (self.egl.destroy_surface)(self.display, self.surface);
            }
            if !self.window.is_null() {
                (self.egl.window_destroy)(self.window);
            }
            (self.egl.destroy_context)(self.display, self.context);
            (self.egl.release_thread)();
        }
    }
}

/// mpv has something to draw (called on one of mpv's threads).
unsafe extern "C" fn on_update(shared: *mut c_void) {
    let shared = &*(shared as *const Shared);
    shared.todo.lock().unwrap().frame = true;
    shared.changed.notify_all();
}

#[allow(clippy::too_many_arguments)]
fn draw_thread(
    conn: Connection, shared: Arc<Shared>, api: Arc<Api>, player: usize, surface: WlSurface, view: WpViewport, scales: Option<WpFractionalScaleManagerV1>, wl_display: usize, tell: mpsc::Sender<Result<(), String>>,
) {
    let mut place = shared.todo.lock().unwrap().place;
    let screen = match Screen::open(wl_display as *mut c_void, surface.id().as_ptr().cast(), place.w * place.scale, place.h * place.scale) {
        Ok(s) => s,
        Err(e) => {
            let _ = tell.send(Err(e));
            return;
        }
    };
    let (Some(create), Some(set_update), Some(update), Some(render), Some(free)) =
        (api.render_context_create, api.render_context_set_update_callback, api.render_context_update, api.render_context_render, api.render_context_free)
    else {
        let _ = tell.send(Err("This libmpv has no render API.".into()));
        return;
    };
    let mut init = OpenGlInitParams { get_proc_address: Some(gl::get_proc_address), get_proc_address_ctx: std::ptr::null_mut() };
    let kind = ffi::cstring("opengl");
    let mut params = vec![
        RenderParam { kind: ffi::RENDER_PARAM_API_TYPE, data: kind.as_ptr() as *mut c_void },
        RenderParam { kind: ffi::RENDER_PARAM_OPENGL_INIT_PARAMS, data: &mut init as *mut _ as *mut c_void },
    ];
    // Lets mpv share hardware-decoded frames with OpenGL (VA-API).
    if gl::has_render_node() {
        params.push(RenderParam { kind: ffi::RENDER_PARAM_WL_DISPLAY, data: wl_display as *mut c_void });
    }
    params.push(RenderParam { kind: ffi::RENDER_PARAM_INVALID, data: std::ptr::null_mut() });
    let mut ctx: ffi::RenderContext = std::ptr::null_mut();
    // SAFETY: documented render API call with a terminated list; the GL context is current here.
    let rc = unsafe { create(&mut ctx, player as ffi::Handle, params.as_mut_ptr()) };
    if rc < 0 || ctx.is_null() {
        let _ = tell.send(Err(format!("mpv's renderer didn't start: {}", api.error(rc))));
        return;
    }
    // SAFETY: `shared` outlives the context (freed below, before this thread's Arc goes).
    unsafe { set_update(ctx, Some(on_update), Arc::as_ptr(&shared) as *mut c_void) };
    let _ = tell.send(Ok(()));

    let mut queue = conn.new_event_queue::<State>();
    let qh = queue.handle();
    let mut state = State { ready: true, scale: None };
    let exact = scales.map(|m| m.get_fractional_scale(&surface, &qh, ()));
    // What the surface was last drawn for (nothing is drawn before the first frame).
    let mut sized: Option<(Place, i32, i32)> = None;
    let mut stats = Stats::new();
    let mut shown = true;
    loop {
        let (stop, show) = {
            let mut todo = shared.todo.lock().unwrap();
            while !todo.frame && !todo.stop && todo.show == shown && sized.is_none_or(|(p, ..)| p == todo.place) {
                todo = shared.changed.wait(todo).unwrap();
            }
            place = todo.place;
            todo.frame = false;
            (todo.stop, todo.show)
        };
        if stop {
            break;
        }
        if show != shown {
            shown = show;
            if !show {
                surface.attach(None, 0, 0);
                surface.commit();
                let _ = conn.flush();
            }
            // The next picture starts anew. (A surface that was taken away is never asked for one.)
            state.ready = true;
            sized = None;
            if debug() {
                eprintln!("[video] surface {}", if show { "shown" } else { "taken away" });
            }
        }
        // SAFETY: a live context, only used on this thread.
        let new = unsafe { update(ctx) } & 1 != 0;
        let _ = queue.dispatch_pending(&mut state);
        let size = |v: i32| match state.scale {
            Some(s) => ((v as i64 * s as i64 + 60) / 120) as i32,
            None => v * place.scale,
        };
        let (w, h) = (size(place.w).max(1), size(place.h).max(1));
        let resized = sized != Some((place, w, h));
        if !new && (!shown || !resized || sized.is_none()) {
            continue;
        }
        // A hidden or minimized window gets no frame callbacks: mpv goes on (sound, position) without drawing.
        let hidden = !shown || !state.ready;
        if hidden && !new {
            // Resized while the compositor hasn't asked for a frame yet: drawn once it has.
            wait_ready(&conn, &mut queue, &mut state, Duration::from_millis(50));
            if !state.ready {
                shared.todo.lock().unwrap().frame = true;
                if shared.todo.lock().unwrap().stop {
                    break;
                }
                continue;
            }
        }
        let hidden = !shown || !state.ready;
        if resized && !hidden {
            // SAFETY: this thread's window.
            unsafe { (screen.egl.window_resize)(screen.window, w, h, 0, 0) };
            view.set_destination(place.w, place.h);
            sized = Some((place, w, h));
        }
        let mut fbo = OpenGlFbo { fbo: 0, w, h, internal_format: 0 };
        let mut flip: c_int = 1;
        // A new frame waits for its own time (this thread has nothing else to do); a redraw doesn't.
        let mut block = c_int::from(new);
        let mut skip = c_int::from(hidden);
        let mut params = [
            RenderParam { kind: ffi::RENDER_PARAM_OPENGL_FBO, data: &mut fbo as *mut _ as *mut c_void },
            RenderParam { kind: ffi::RENDER_PARAM_FLIP_Y, data: &mut flip as *mut _ as *mut c_void },
            RenderParam { kind: ffi::RENDER_PARAM_BLOCK_FOR_TARGET_TIME, data: &mut block as *mut _ as *mut c_void },
            RenderParam { kind: ffi::RENDER_PARAM_SKIP_RENDERING, data: &mut skip as *mut _ as *mut c_void },
            RenderParam { kind: ffi::RENDER_PARAM_INVALID, data: std::ptr::null_mut() },
        ];
        // SAFETY: valid context and parameters; the window's framebuffer (0) is current.
        unsafe { render(ctx, params.as_mut_ptr()) };
        if hidden {
            // About one display refresh, so smooth motion doesn't run away without a display to follow.
            wait_ready(&conn, &mut queue, &mut state, Duration::from_millis(16));
        } else {
            state.ready = false;
            surface.frame(&qh, ());
            // SAFETY: this thread's surface; commits the frame with the callback request above.
            if unsafe { (screen.egl.swap_buffers)(screen.display, screen.surface) } == 0 && debug() {
                eprintln!("[video] swap: EGL error {:#x}", unsafe { (screen.egl.error)() });
            }
            wait_ready(&conn, &mut queue, &mut state, Duration::from_millis(100));
            stats.frame(w, h);
        }
        if let Some(swapped) = api.render_context_report_swap {
            // SAFETY: as above.
            unsafe { swapped(ctx) };
        }
    }
    // SAFETY: nothing else uses the context; its GL context is still current.
    unsafe { free(ctx) };
    drop(screen);
    if let Some(e) = exact {
        e.destroy();
    }
}

/// Waits until the compositor is ready for the next frame, `most` at the longest.
fn wait_ready(conn: &Connection, queue: &mut EventQueue<State>, state: &mut State, most: Duration) {
    #[repr(C)]
    struct PollFd {
        fd: c_int,
        events: i16,
        revents: i16,
    }
    extern "C" {
        fn poll(fds: *mut PollFd, n: c_ulong, timeout: c_int) -> c_int;
    }
    let end = Instant::now() + most;
    loop {
        if queue.dispatch_pending(state).is_err() || state.ready {
            return;
        }
        let _ = conn.flush();
        let Some(guard) = queue.prepare_read() else { continue };
        let left = end.saturating_duration_since(Instant::now());
        if left.is_zero() {
            return;
        }
        let mut fd = PollFd { fd: guard.connection_fd().as_raw_fd(), events: 1, revents: 0 };
        // SAFETY: one valid descriptor.
        let n = unsafe { poll(&mut fd, 1, left.as_millis().max(1) as c_int) };
        if n > 0 {
            let _ = guard.read();
        } // (else dropped: the read is cancelled)
    }
}

/// JELLYRECO_DEBUG_VIDEO=1: how many frames a second reach the display, and how evenly.
struct Stats {
    n: u32,
    since: Instant,
    last: Instant,
    longest: Duration,
}

impl Stats {
    fn new() -> Self {
        Self { n: 0, since: Instant::now(), last: Instant::now(), longest: Duration::ZERO }
    }
    fn frame(&mut self, w: i32, h: i32) {
        if !debug() {
            return;
        }
        let now = Instant::now();
        self.longest = self.longest.max(now - self.last);
        self.last = now;
        self.n += 1;
        if self.n <= 5 {
            eprintln!("[video] frame {}: own surface, {w}x{h}", self.n - 1);
        }
        if self.n % 240 == 0 {
            eprintln!("[video] frame {}: own surface, {w}x{h}, {:.1} a second, longest gap {:.1} ms", self.n, 240.0 / (now - self.since).as_secs_f64(), self.longest.as_secs_f64() * 1000.0);
            self.since = now;
            self.longest = Duration::ZERO;
        }
    }
}
