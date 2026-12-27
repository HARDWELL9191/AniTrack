//! Refresh rates: the page and the player run at the rate of the monitor the window is on.

// MARK: Linux

/// WebKitGTK caps page updates near 60 per second ("Prefer Page Rendering Updates near 60fps", on by
/// default), so on a 120/144/165 Hz screen scrolling and animations run at 60 to 82. This turns that
/// off (from there WebKitGTK follows the monitor itself; to 60 where the driver doesn't report refreshes, Nvidia's, until
/// the release after 2.54). Through WebKitGTK's feature API (2.42+), looked up at run time.
#[cfg(target_os = "linux")]
pub fn page_at_display_rate(view: &webkit2gtk::WebView) {
    use gtk::glib::object::ObjectType;
    use std::ffi::{c_char, c_int, c_void, CStr};
    // SAFETY: WebKitGTK's documented C API, on the main thread, with a live WebView.
    unsafe {
        let this = libloading::os::unix::Library::this();
        let (Ok(get_settings), Ok(all), Ok(len), Ok(get), Ok(ident), Ok(set), Ok(unref)) = (
            this.get::<unsafe extern "C" fn(*mut c_void) -> *mut c_void>(b"webkit_web_view_get_settings\0"),
            this.get::<unsafe extern "C" fn() -> *mut c_void>(b"webkit_settings_get_all_features\0"),
            this.get::<unsafe extern "C" fn(*mut c_void) -> usize>(b"webkit_feature_list_get_length\0"),
            this.get::<unsafe extern "C" fn(*mut c_void, usize) -> *mut c_void>(b"webkit_feature_list_get\0"),
            this.get::<unsafe extern "C" fn(*mut c_void) -> *const c_char>(b"webkit_feature_get_identifier\0"),
            this.get::<unsafe extern "C" fn(*mut c_void, *mut c_void, c_int)>(b"webkit_settings_set_feature_enabled\0"),
            this.get::<unsafe extern "C" fn(*mut c_void)>(b"webkit_feature_list_unref\0"),
        ) else {
            return;
        };
        let (settings, list) = (get_settings(view.as_ptr() as *mut c_void), all());
        if settings.is_null() || list.is_null() {
            return;
        }
        for i in 0..len(list) {
            let f = get(list, i);
            let id = ident(f);
            if !id.is_null() && CStr::from_ptr(id).to_bytes() == b"PreferPageRenderingUpdatesNear60FPS" {
                set(settings, f, 0);
            }
        }
        unref(list);
    }
}

/// Linux: pictures that reach the screen without detours.
#[cfg(target_os = "linux")]
pub mod pace {
    use gtk::prelude::*;
    use std::cell::Cell;
    use std::sync::atomic::{AtomicU32, Ordering::Relaxed};

    /// The monitor's rate, in thousandths of a hertz; 0 if it isn't known.
    static RATE: AtomicU32 = AtomicU32::new(0);

    /// Main thread. The rate of the monitor this is on, from now on.
    pub fn follow(widget: &impl IsA<gtk::Widget>) {
        let Some(window) = widget.window() else { return };
        let monitor = window.display().monitor_at_window(&window);
        let rate = monitor.as_ref().map_or(0, |m| m.refresh_rate());
        // Anything odd leaves WebKit's own.
        RATE.store(if (30_000..=1_000_000).contains(&rate) { rate as u32 } else { 0 }, Relaxed);
        thread_local!(static ON: std::cell::RefCell<Option<gtk::gdk::Monitor>> = const { std::cell::RefCell::new(None) });
        if let Some(before) = ON.replace(monitor.clone()) {
            if monitor.is_some_and(|m| m != before) {
                if let Some(top) = widget.toplevel() {
                    gtk::glib::idle_add_local_once(move || say_it_moved(&top));
                }
            }
        }
    }

    /// The window is on another monitor. WebKit looks which one, and takes its rate, when the window reports that it
    /// moved; Wayland never says so, and the page kept the last monitor's rate until the window was resized.
    fn say_it_moved(top: &gtk::Widget) {
        use gtk::gdk::ffi::*;
        use gtk::glib::translate::ToGlibPtr;
        let Some(window) = top.window() else { return };
        // SAFETY: GTK's documented way to send a widget an event, on its own thread: where the window is and how big,
        // as they are. The event holds its own reference to the window and frees it.
        unsafe {
            let event = gdk_event_new(GDK_CONFIGURE);
            let e = event as *mut GdkEventConfigure;
            let (x, y) = window.position();
            (*e).window = window.to_glib_full();
            (*e).send_event = 1;
            ((*e).x, (*e).y, (*e).width, (*e).height) = (x, y, window.width(), window.height());
            gtk::ffi::gtk_widget_event(top.to_glib_none().0, event);
            gdk_event_free(event);
        }
    }

    /// GTK's own limit of 60 pictures a second. GTK lets the next one wait for a refresh interval, and learns
    /// that interval only from windows it draws with the processor; for one drawn with OpenGL, as the page is,
    /// it stays at a fixed 16.667 ms whatever the monitor does. Here it's told, for every picture. Half the
    /// monitor's interval: WebKit already makes one picture per refresh, and GTK's share is to hand it over at
    /// once, not to wait for a clock of its own that isn't in step with the monitor.
    pub fn no_gtk_limit(view: &impl IsA<gtk::Widget>) {
        let done = Cell::new(false);
        view.connect_draw(move |v, _| {
            if !done.get() {
                if let Some(clock) = v.frame_clock() {
                    done.set(true);
                    clock.connect_after_paint(|clock| {
                        if RATE.load(Relaxed) > 0 {
                            if let Some(timings) = clock.current_timings() {
                                tell_interval(&timings, picture() / 2);
                            }
                        }
                    });
                }
            }
            gtk::glib::Propagation::Proceed
        });
    }

    /// How long the monitor shows a picture, in microseconds.
    fn picture() -> i64 {
        match RATE.load(Relaxed) {
            0 => 16_667,
            rate => 1_000_000_000 / rate as i64,
        }
    }

    /// The start of GTK 3's GdkFrameTimings (gdkframeclockprivate.h; the same in all of 3.24).
    #[repr(C)]
    struct Timings {
        ref_count: u32,
        frame_counter: i64,
        cookie: u64,
        frame_time: i64,
        smoothed_frame_time: i64,
        drawn_time: i64,
        presentation_time: i64,
        refresh_interval: i64,
    }

    /// Fills in the interval GTK left at 0. Only where the fields are where they're expected: GTK's own
    /// functions have to say the same as what's read here, before and after.
    fn tell_interval(timings: &gtk::gdk::FrameTimings, interval: i64) -> bool {
        use gtk::glib::translate::ToGlibPtr;
        let raw: *mut gtk::gdk::ffi::GdkFrameTimings = timings.to_glib_none().0;
        // SAFETY: GTK's live timings, on its own thread; at least this long in GTK 3.24, and checked below.
        unsafe {
            use gtk::gdk::ffi::*;
            let t = raw as *mut Timings;
            let known = (*t).frame_counter == gdk_frame_timings_get_frame_counter(raw)
                && (*t).frame_time == gdk_frame_timings_get_frame_time(raw)
                && (*t).presentation_time == gdk_frame_timings_get_presentation_time(raw)
                && (*t).refresh_interval == gdk_frame_timings_get_refresh_interval(raw)
                && (*t).frame_time != 0;
            if !known || (*t).refresh_interval != 0 {
                return false; // (or GTK knows it itself)
            }
            (*t).refresh_interval = interval;
            if gdk_frame_timings_get_refresh_interval(raw) != interval {
                (*t).refresh_interval = 0;
                return false;
            }
            true
        }
    }

    /// Keeps `follow` up to date while the page draws: Wayland doesn't say so when a window moves to another
    /// monitor. Looked up once a second at most.
    pub fn keep_following(view: &impl IsA<gtk::Widget>) {
        let last = Cell::new(None::<std::time::Instant>);
        view.connect_draw(move |v, _| {
            if last.get().is_none_or(|t| t.elapsed().as_millis() >= 1000) {
                last.set(Some(std::time::Instant::now()));
                follow(v);
            }
            gtk::glib::Propagation::Proceed
        });
    }

    /// JELLYRECO_DEBUG_SMOOTH=1: while the page moves, how many of its pictures reach the window a second, how
    /// evenly, and how long the main thread needs for each. Printed every two seconds.
    pub fn measure(view: &impl IsA<gtk::Widget>) {
        use std::time::Instant;
        if std::env::var_os("JELLYRECO_DEBUG_SMOOTH").is_none() {
            return;
        }
        struct Seen {
            since: Instant,
            last: Option<Instant>,
            gaps: Vec<f64>,
            work: f64,
        }
        let seen = std::rc::Rc::new(std::cell::RefCell::new(Seen { since: Instant::now(), last: None, gaps: vec![], work: 0.0 }));
        view.connect_draw(move |v, _| {
            let Some(clock) = v.frame_clock() else { return gtk::glib::Propagation::Proceed };
            let start = Instant::now();
            let seen = seen.clone();
            let (scale, w, h) = (v.scale_factor(), v.allocated_width(), v.allocated_height());
            // After the whole window has been painted and handed over.
            let id = std::rc::Rc::new(Cell::new(None));
            let own = id.clone();
            id.set(Some(clock.connect_after_paint(move |clock| {
                if let Some(id) = own.take() {
                    clock.disconnect(id);
                }
                let mut s = seen.borrow_mut();
                let now = Instant::now();
                if let Some(last) = s.last.replace(start) {
                    let gap = (start - last).as_secs_f64() * 1000.0;
                    if gap < 100.0 {
                        s.gaps.push(gap);
                        s.work += (now - start).as_secs_f64() * 1000.0;
                    }
                }
                if s.since.elapsed().as_secs() >= 2 {
                    if s.gaps.len() > 20 {
                        s.gaps.sort_by(f64::total_cmp);
                        let n = s.gaps.len();
                        let mean = s.gaps.iter().sum::<f64>() / n as f64;
                        eprintln!(
                            "[smooth] {:.0} pictures a second (monitor {:.0} Hz), usual gap {:.1} ms, slowest 5 % {:.1} ms, {:.1} ms of work each, {}x{} at {scale}x",
                            1000.0 / mean, RATE.load(Relaxed) as f64 / 1000.0, s.gaps[n / 2], s.gaps[n * 95 / 100], s.work / n as f64, w * scale, h * scale
                        );
                    }
                    s.gaps.clear();
                    s.work = 0.0;
                    s.since = now;
                }
            })));
            gtk::glib::Propagation::Proceed
        });
    }

    type TexParameter = unsafe extern "C" fn(u32, i32, u32, *mut i32);

    /// GTK's way of asking the graphics card about a picture, and what's there while the layer isn't being drawn.
    static ASK: std::sync::OnceLock<Option<usize>> = std::sync::OnceLock::new();
    static ASKED: std::sync::atomic::AtomicUsize = std::sync::atomic::AtomicUsize::new(0);

    unsafe extern "C" fn no_alpha(target: u32, level: i32, name: u32, value: *mut i32) {
        const GL_TEXTURE_ALPHA_SIZE: u32 = 0x805F;
        // SAFETY: what was there, called as it was going to be.
        // It has to be back in its place meanwhile: the first one ever looks up the real one, puts that there, and
        // calls whatever is there.
        let Some(place) = ASK.get().copied().flatten().map(|p| p as *mut usize) else { return };
        let ours = *place;
        *place = ASKED.load(Relaxed);
        let ask: TexParameter = std::mem::transmute(*place);
        ask(target, level, name, value);
        ASKED.store(*place, Relaxed);
        *place = ours;
        if name == GL_TEXTURE_ALPHA_SIZE && !value.is_null() {
            *value = 0;
        }
    }

    /// Main thread. The page's picture goes on the screen as it is, while nothing of the window's own is under it (a
    /// video on a surface of its own isn't in the window; one in the GL area is, and then this stands back).
    /// GTK sees the picture could be see-through and, every time, first sends the graphics card a blank one of the
    /// window's size to put under it, from ordinary memory: 92 MB each for a full screen at 4K, too slow for smooth
    /// motion. Told that it isn't, GTK copies the picture alone, and its see-through parts still are.
    pub fn nothing_under(view: &impl IsA<gtk::Widget>) {
        let place = *ASK.get_or_init(|| {
            // SAFETY: GTK has it loaded for as long as the program runs; it holds a function's address.
            unsafe {
                let lib = libloading::os::unix::Library::this();
                let place = *lib.get::<*mut usize>(b"epoxy_glGetTexLevelParameteriv\0").ok()? as usize;
                Some(place)
            }
        });
        let Some(place) = place else { return };
        let ours = no_alpha as TexParameter as usize;
        // SAFETY: only GTK's drawing uses it, on this thread; it's put back as soon as the page is drawn.
        view.connect_draw(move |_, _| {
            let place = place as *mut usize;
            unsafe {
                if *place != ours && !crate::mpv::gl::in_window() {
                    ASKED.store(*place, Relaxed);
                    *place = ours;
                }
            }
            gtk::glib::Propagation::Proceed
        });
        view.connect_local("draw", true, move |_| {
            let place = place as *mut usize;
            unsafe {
                if *place == ours {
                    *place = ASKED.load(Relaxed);
                }
            }
            Some(false.into())
        });
    }
}

// MARK: Windows

/// WebView2 times pages by the main monitor. With monitors of different rates, a window on a faster
/// second one ran at the main one's rate; Windows' compositor clock follows the fastest monitor in
/// use instead. Only then, and only on Windows versions where that clock is reliable (Chromium's own
/// condition: 11 24H2 with update 9818). Before the first web view is made.
#[cfg(windows)]
pub fn follow_fastest_monitor() {
    use windows_sys::Win32::Graphics::Gdi::{EnumDisplayDevicesW, EnumDisplaySettingsW, DEVMODEW, DISPLAY_DEVICEW, DISPLAY_DEVICE_ATTACHED_TO_DESKTOP, ENUM_CURRENT_SETTINGS};
    let mut rates = Vec::new();
    for i in 0..32 {
        // SAFETY: zeroed structs with their size set, as Windows asks for.
        unsafe {
            let mut device: DISPLAY_DEVICEW = std::mem::zeroed();
            device.cb = std::mem::size_of::<DISPLAY_DEVICEW>() as u32;
            if EnumDisplayDevicesW(std::ptr::null(), i, &mut device, 0) == 0 {
                break;
            }
            if device.StateFlags & DISPLAY_DEVICE_ATTACHED_TO_DESKTOP == 0 {
                continue;
            }
            let mut mode: DEVMODEW = std::mem::zeroed();
            mode.dmSize = std::mem::size_of::<DEVMODEW>() as u16;
            if EnumDisplaySettingsW(device.DeviceName.as_ptr(), ENUM_CURRENT_SETTINGS, &mut mode) != 0 {
                rates.push(mode.dmDisplayFrequency);
            }
        }
    }
    let mixed = rates.iter().any(|r| r.abs_diff(rates[0]) > 1);
    if !mixed || !compositor_clock_is_reliable() {
        return;
    }
    const NAME: &str = "WEBVIEW2_ADDITIONAL_BROWSER_ARGUMENTS";
    let set = std::env::var(NAME).unwrap_or_default();
    if !set.contains("--enable-features") {
        std::env::set_var(NAME, format!("{set} --enable-features=UseCompositorClockVSyncInterval").trim());
    }
}

#[cfg(windows)]
fn compositor_clock_is_reliable() -> bool {
    use windows_sys::Win32::System::Registry::{RegGetValueW, HKEY_LOCAL_MACHINE, RRF_RT_REG_DWORD, RRF_RT_REG_SZ};
    let wide = |s: &str| s.encode_utf16().chain([0]).collect::<Vec<u16>>();
    let key = wide("SOFTWARE\\Microsoft\\Windows NT\\CurrentVersion");
    // SAFETY: null-terminated names and buffers of the sizes given.
    unsafe {
        let mut text = [0u16; 16];
        let mut size = std::mem::size_of_val(&text) as u32;
        if RegGetValueW(HKEY_LOCAL_MACHINE, key.as_ptr(), wide("CurrentBuildNumber").as_ptr(), RRF_RT_REG_SZ, std::ptr::null_mut(), text.as_mut_ptr().cast(), &mut size) != 0 {
            return false;
        }
        let build = String::from_utf16_lossy(&text).trim_end_matches('\0').parse::<u32>().unwrap_or(0);
        let (mut update, mut size) = (0u32, 4u32);
        if RegGetValueW(HKEY_LOCAL_MACHINE, key.as_ptr(), wide("UBR").as_ptr(), RRF_RT_REG_DWORD, std::ptr::null_mut(), (&mut update as *mut u32).cast(), &mut size) != 0 {
            return false;
        }
        build >= 26100 && update >= 9818
    }
}

/// The window moved: on another monitor, mpv's window (a child of the app's) reads the display's rate
/// again. By itself it only does that when its size changes, so after dragging the window to another
/// monitor it kept the old one's rate.
#[cfg(windows)]
pub fn window_moved(window: &tauri::Window) {
    use std::sync::atomic::{AtomicIsize, Ordering};
    use windows_sys::Win32::Graphics::Gdi::{MonitorFromWindow, MONITOR_DEFAULTTONEAREST};
    use windows_sys::Win32::UI::WindowsAndMessaging::{FindWindowExW, PostMessageW, WM_DISPLAYCHANGE};
    static LAST: AtomicIsize = AtomicIsize::new(0);
    let Ok(hwnd) = window.hwnd() else { return };
    // SAFETY: the app's own window; the message carries no pointers.
    unsafe {
        let monitor = MonitorFromWindow(hwnd.0 as _, MONITOR_DEFAULTTONEAREST) as isize;
        if LAST.swap(monitor, Ordering::Relaxed) == monitor {
            return;
        }
        let class: Vec<u16> = "mpv\0".encode_utf16().collect();
        let mpv = FindWindowExW(hwnd.0 as _, std::ptr::null_mut(), class.as_ptr(), std::ptr::null());
        if !mpv.is_null() {
            PostMessageW(mpv, WM_DISPLAYCHANGE, 0, 0);
        }
    }
}
