//! Refresh rates: the page and the player run at the rate of the monitor the window is on.

// MARK: Linux

/// WebKitGTK caps page updates near 60 per second ("Prefer Page Rendering Updates near 60fps", on by
/// default), so on a 120/144/165 Hz screen scrolling and animations run at 60 to 82. This turns that
/// off. Through WebKitGTK's feature API (2.42+), looked up at run time.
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

/// WebKitGTK times the page by the monitor's own refreshes (libdrm's vblank), but up to 2.54 it finds
/// the monitor among the kernel's connectors by its size in millimetres, which has to match exactly.
/// KDE reports another size than the kernel (both are in the monitor's EDID), so on KDE nothing
/// matched and WebKit fell back to a 60 Hz timer; and of two monitors of one size it took the first.
/// Newer WebKit compares the connector's name (WebKit pull request 78602). These functions, which
/// WebKit finds before GDK's and libdrm's own, do the same for the version the app comes with:
/// - `gdk_monitor_get_width_mm`: GDK's answer; remembers which monitor WebKit is looking for,
/// - `drmModeGetConnector`: libdrm's answer, with that monitor's size on the connector of its name
///   (and on no other),
/// - `drmWaitVBlank`: libdrm's; where the driver has no vblank events (NVIDIA), it waits on a clock
///   with that monitor's rate instead of WebKit's fixed 60.
#[cfg(target_os = "linux")]
pub mod vblank {
    use gtk::gdk::ffi as gdk;
    use std::cell::RefCell;
    use std::collections::HashMap;
    use std::ffi::{c_char, c_int, c_long, c_ulong, c_void, CStr};
    use std::sync::{Mutex, OnceLock};
    use std::time::{Duration, Instant};

    extern "C" {
        fn dlsym(handle: *mut c_void, name: *const c_char) -> *mut c_void;
    }
    /// The next library's function of this name (RTLD_NEXT).
    fn next(name: &'static CStr) -> *mut c_void {
        // SAFETY: a null-terminated name; RTLD_NEXT is -1 on Linux.
        unsafe { dlsym(-1isize as *mut c_void, name.as_ptr()) }
    }

    /// The start of libdrm's drmModeConnector (its layout is part of libdrm's fixed ABI).
    #[repr(C)]
    pub struct Connector {
        connector_id: u32,
        encoder_id: u32,
        connector_type: u32,
        connector_type_id: u32,
        connection: c_int,
        mm_width: u32,
        mm_height: u32,
    }

    /// drmVBlank: the request (kind, sequence, signal) and the reply (kind, sequence, time) share memory.
    #[repr(C)]
    pub struct VBlank {
        kind: u32,
        sequence: u32,
        signal_or_seconds: c_ulong,
        microseconds: c_long,
    }

    #[derive(Clone, Debug, PartialEq)]
    struct Wanted {
        name: String,
        mm: (u32, u32),
        /// Thousandths of a hertz.
        rate: i32,
    }

    /// A vblank clock for a driver without vblank events.
    struct Clock {
        period: Duration,
        /// None while the driver's own events work.
        due: Option<Instant>,
    }

    thread_local! {
        static WANTED: RefCell<Option<Wanted>> = const { RefCell::new(None) };
    }
    static CLOCKS: Mutex<Option<HashMap<c_int, Clock>>> = Mutex::new(None);

    /// Watches whether the refreshes WebKit waits for are those of the monitor the window is on. WebKit
    /// picks a monitor when the window opens, and on Wayland it can be another one: with a 60 Hz monitor
    /// next to a 165 Hz one the page ran at 60 on the fast one. Then its own clock takes over, at the rate
    /// of the window's monitor.
    #[derive(Default)]
    struct Check {
        /// The window's monitor when this began (thousandths of a hertz).
        rate: u32,
        last: Option<Instant>,
        /// Time between refreshes, added up, and how many.
        total: Duration,
        count: u32,
        /// Some: the refreshes are another monitor's, and the next one of our own is due then.
        own: Option<Instant>,
    }

    impl Check {
        /// The rate is this now: what was found out about another one doesn't count.
        fn begin(&mut self, rate: u32) {
            if self.rate != rate {
                *self = Self { rate, ..Self::default() };
            }
        }
        /// A refresh came. True: these can't be this monitor's.
        fn came(&mut self, now: Instant) -> bool {
            if let Some(last) = self.last.replace(now) {
                let gap = now - last;
                // (Longer: WebKit had stopped listening, or the screen was off.)
                if gap < Duration::from_millis(60) {
                    self.total += gap;
                    self.count += 1;
                }
            }
            if self.count < 24 {
                return false;
            }
            let hz = self.count as f64 / self.total.as_secs_f64().max(1e-6);
            (self.total, self.count) = (Duration::ZERO, 0);
            let wanted = self.rate as f64 / 1000.0;
            let wrong = !(wanted * 0.93..=wanted * 1.07).contains(&hz);
            if wrong {
                eprintln!("[display] WebKit follows a {hz:.0} Hz clock, the window's monitor has {wanted:.0} Hz: following the monitor");
            }
            wrong
        }
    }
    thread_local! {
        /// One for each of WebKit's clocks: each waits on a thread of its own, and for a while after the window
        /// moved to another monitor there are two.
        static CHECK: RefCell<Check> = RefCell::default();
    }

    /// Kernel connector types for the names compositors use ("DP-1", "HDMI-A-1"; GNOME: "HDMI-1").
    fn connector_type(name: &str) -> Option<u32> {
        Some(match name {
            "VGA" => 1,
            "DVI-I" => 2,
            "DVI-D" => 3,
            "DVI-A" => 4,
            "LVDS" => 7,
            "DP" => 10,
            "HDMI-A" | "HDMI" => 11,
            "HDMI-B" => 12,
            "eDP" => 14,
            "Virtual" => 15,
            "DSI" => 16,
            "DPI" => 17,
            "USB" => 20,
            _ => return None,
        })
    }

    /// Is this connector the one called `name`? None: not a name the kernel uses.
    fn is_named(name: &str, kind: u32, number: u32) -> Option<bool> {
        let (prefix, n) = name.rsplit_once('-')?;
        Some(connector_type(prefix)? == kind && n.parse::<u32>().ok()? == number)
    }

    /// The size WebKit should see on a connector while it looks for `wanted`.
    fn size_for(wanted: &Wanted, kind: u32, number: u32, own: (u32, u32)) -> (u32, u32) {
        match is_named(&wanted.name, kind, number) {
            Some(true) => wanted.mm,
            // Another monitor, perhaps of the same size: it mustn't match.
            Some(false) if own == wanted.mm => (0, 0),
            _ => own,
        }
    }

    /// The monitor's connector name ("DP-1").
    ///
    /// # Safety
    /// A valid monitor, on the GTK main thread.
    unsafe fn monitor_name(monitor: *mut gdk::GdkMonitor) -> Option<String> {
        let display = gdk::gdk_monitor_get_display(monitor);
        let screen = gdk::gdk_display_get_default_screen(display);
        let i = (0..gdk::gdk_display_get_n_monitors(display)).find(|&i| gdk::gdk_display_get_monitor(display, i) == monitor)?;
        let name = gdk::gdk_screen_get_monitor_plug_name(screen, i);
        if name.is_null() {
            return None;
        }
        let s = CStr::from_ptr(name).to_string_lossy().into_owned();
        gtk::glib::ffi::g_free(name as *mut c_void);
        Some(s)
    }

    type MonitorSize = unsafe extern "C" fn(*mut gdk::GdkMonitor) -> c_int;
    type GetConnector = unsafe extern "C" fn(c_int, u32) -> *mut Connector;
    type WaitVBlank = unsafe extern "C" fn(c_int, *mut VBlank) -> c_int;

    /// # Safety
    /// As GDK's.
    #[no_mangle]
    pub unsafe extern "C" fn gdk_monitor_get_width_mm(monitor: *mut gdk::GdkMonitor) -> c_int {
        static REAL: OnceLock<Option<MonitorSize>> = OnceLock::new();
        let real = REAL.get_or_init(|| std::mem::transmute(next(c"gdk_monitor_get_width_mm")));
        let width = real.map(|f| f(monitor)).unwrap_or(0);
        if !monitor.is_null() {
            let wanted = monitor_name(monitor).map(|name| Wanted {
                name,
                mm: (width as u32, gdk::gdk_monitor_get_height_mm(monitor) as u32),
                rate: gdk::gdk_monitor_get_refresh_rate(monitor),
            });
            WANTED.with(|w| *w.borrow_mut() = wanted);
        }
        width
    }

    /// # Safety
    /// As libdrm's.
    #[no_mangle]
    pub unsafe extern "C" fn drmModeGetConnector(fd: c_int, id: u32) -> *mut Connector {
        static REAL: OnceLock<Option<GetConnector>> = OnceLock::new();
        let real = REAL.get_or_init(|| std::mem::transmute(next(c"drmModeGetConnector")));
        let connector = real.map(|f| f(fd, id)).unwrap_or(std::ptr::null_mut());
        if let Some(c) = connector.as_mut() {
            WANTED.with(|w| {
                if let Some(wanted) = w.borrow().as_ref() {
                    (c.mm_width, c.mm_height) = size_for(wanted, c.connector_type, c.connector_type_id, (c.mm_width, c.mm_height));
                    if is_named(&wanted.name, c.connector_type, c.connector_type_id) == Some(true) && wanted.rate > 1000 {
                        let period = Duration::from_nanos(1_000_000_000_000 / wanted.rate as u64);
                        if let Ok(mut clocks) = CLOCKS.lock() {
                            clocks.get_or_insert_with(HashMap::new).insert(fd, Clock { period, due: None });
                        }
                    }
                }
            });
        }
        connector
    }

    /// When the next refresh is due (a stall doesn't cause a burst afterwards).
    fn next_due(due: Instant, now: Instant, period: Duration) -> Instant {
        if due + period <= now { now + period } else { due + period }
    }

    /// # Safety
    /// As libdrm's.
    #[no_mangle]
    pub unsafe extern "C" fn drmWaitVBlank(fd: c_int, vblank: *mut VBlank) -> c_int {
        static REAL: OnceLock<Option<WaitVBlank>> = OnceLock::new();
        let sequence = vblank.as_ref().map(|v| v.sequence).unwrap_or(0);
        let rate = super::pace::rate();
        if sequence == 1 && rate > 0 {
            let wait = CHECK.with(|check| {
                let mut check = check.borrow_mut();
                check.begin(rate);
                let due = next_due(check.own?, Instant::now(), Duration::from_nanos(1_000_000_000_000 / rate as u64));
                check.own = Some(due);
                Some(due)
            });
            if let Some(due) = wait {
                std::thread::sleep(due.saturating_duration_since(Instant::now()));
                return 0;
            }
        }
        if sequence == 1 {
            let wait = CLOCKS.lock().ok().and_then(|mut clocks| {
                let clock = clocks.as_mut()?.get_mut(&fd)?;
                let due = next_due(clock.due?, Instant::now(), clock.period);
                clock.due = Some(due);
                Some(due)
            });
            if let Some(due) = wait {
                std::thread::sleep(due.saturating_duration_since(Instant::now()));
                return 0;
            }
        }
        let real = REAL.get_or_init(|| std::mem::transmute(next(c"drmWaitVBlank")));
        let result = real.map(|f| f(fd, vblank)).unwrap_or(-1);
        if sequence == 1 && rate > 0 && result == 0 {
            CHECK.with(|check| {
                let (mut check, now) = (check.borrow_mut(), Instant::now());
                if check.came(now) {
                    check.own = Some(now);
                }
            });
        }
        // WebKit's first question (which refresh is this?): a driver that can't answer gets the clock.
        if result != 0 && sequence == 0 {
            if let Ok(mut clocks) = CLOCKS.lock() {
                if let Some(clock) = clocks.as_mut().and_then(|c| c.get_mut(&fd)) {
                    clock.due = Some(Instant::now());
                    return 0;
                }
            }
        }
        result
    }

    /// Keeps the functions above in the program (nothing in it calls them) and says so in the debug log.
    pub fn install() {
        let all = [gdk_monitor_get_width_mm as *const (), drmModeGetConnector as *const (), drmWaitVBlank as *const ()];
        std::hint::black_box(all);
    }

    #[cfg(test)]
    mod tests {
        use super::*;

        fn wanted(name: &str) -> Wanted {
            Wanted { name: name.into(), mm: (597, 336), rate: 143_973 }
        }

        #[test]
        fn the_named_connector_gets_the_size_webkit_looks_for() {
            // KDE says 597 x 336, the kernel 600 x 340.
            assert_eq!(size_for(&wanted("DP-2"), 10, 2, (600, 340)), (597, 336));
            assert_eq!(size_for(&wanted("HDMI-A-1"), 11, 1, (600, 340)), (597, 336));
            assert_eq!(size_for(&wanted("HDMI-1"), 11, 1, (600, 340)), (597, 336)); // GNOME
            assert_eq!(size_for(&wanted("eDP-1"), 14, 1, (600, 340)), (597, 336));
        }

        #[test]
        fn a_twin_monitor_never_matches() {
            assert_eq!(size_for(&wanted("DP-2"), 10, 1, (597, 336)), (0, 0));
            assert_eq!(size_for(&wanted("DP-2"), 11, 2, (597, 336)), (0, 0));
            assert_eq!(size_for(&wanted("DP-2"), 10, 1, (500, 300)), (500, 300));
        }

        #[test]
        fn unknown_names_keep_what_the_kernel_says() {
            assert_eq!(size_for(&wanted("DisplayPort-0"), 10, 1, (597, 336)), (597, 336));
            assert_eq!(size_for(&wanted("HEADLESS"), 10, 1, (600, 340)), (600, 340));
        }

        #[test]
        fn another_monitors_refreshes_are_noticed() {
            let run = |hz: f64, rate: u32| {
                let (mut c, mut t) = (Check::default(), Instant::now());
                c.begin(rate);
                (0..60).any(|i| {
                    // (a little uneven, and a pause in the middle)
                    t += Duration::from_secs_f64(1.0 / hz + if i % 2 == 0 { 0.0004 } else { -0.0004 } + if i == 30 { 2.0 } else { 0.0 });
                    c.came(t)
                })
            };
            assert!(run(60.0, 165_000)); // the slow monitor's clock on the fast one
            assert!(run(165.0, 60_000)); // and the other way round
            assert!(run(82.5, 165_000));
            assert!(!run(165.0, 164_998));
            assert!(!run(59.94, 60_000));
            assert!(!run(143.973, 143_973));
        }

        #[test]
        fn the_clock_keeps_its_rhythm_and_skips_after_a_stall() {
            let (t, p) = (Instant::now(), Duration::from_millis(7));
            assert_eq!(next_due(t, t + Duration::from_millis(2), p), t + p);
            assert_eq!(next_due(t, t + Duration::from_millis(100), p), t + Duration::from_millis(107));
        }
    }
}

/// Linux: pictures that reach the screen without detours, and a clock for WebKit where it has none.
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
        let rate = window.display().monitor_at_window(&window).map_or(0, |m| m.refresh_rate());
        // Anything odd leaves WebKit's own.
        RATE.store(if (30_000..=1_000_000).contains(&rate) { rate as u32 } else { 0 }, Relaxed);
    }

    pub fn rate() -> u32 {
        RATE.load(Relaxed)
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

    /// Where WebKit can't follow the monitor's own refreshes (no DRM device, or a sandbox around it) it goes by a
    /// clock of its own that knows only 60. That clock waits this long, on a thread of this name.
    const TICK: libc::c_long = 1_000_000_000 / 60 / 1_000_000 * 1_000_000;
    const CLOCK: &std::ffi::CStr = c"VBlankMonitor";

    thread_local! {
        static IS_CLOCK: Cell<Option<bool>> = const { Cell::new(None) };
        static NEXT: Cell<i128> = const { Cell::new(0) };
    }

    fn is_clock() -> bool {
        IS_CLOCK.with(|is| {
            is.get().unwrap_or_else(|| {
                let mut name = [0 as libc::c_char; 16];
                // SAFETY: 16 bytes is what it asks for, and it ends them with a zero.
                let known = unsafe { libc::pthread_getname_np(libc::pthread_self(), name.as_mut_ptr(), name.len()) } == 0;
                let yes = known && unsafe { std::ffi::CStr::from_ptr(name.as_ptr()) } == CLOCK;
                is.set(Some(yes));
                yes
            })
        })
    }

    /// When the next picture's due: one step on from the last, or from now after a pause.
    fn due(last: i128, now: i128, rate: u32) -> i128 {
        let step = 1_000_000_000_000 / rate as i128;
        if last > now + step || now - last > step { now + step } else { last + step }
    }

    /// The program's own `nanosleep`, found by its libraries before the system's. It's the system's in all but one
    /// case: WebKit's clock, which waits as the monitor needs it.
    ///
    /// # Safety
    /// As the system's.
    #[no_mangle]
    pub unsafe extern "C" fn nanosleep(time: *const libc::timespec, left: *mut libc::timespec) -> libc::c_int {
        let rate = RATE.load(Relaxed);
        let failed = if rate != 0 && !time.is_null() && (*time).tv_sec == 0 && (*time).tv_nsec == TICK && is_clock() {
            let mut t: libc::timespec = std::mem::zeroed();
            libc::clock_gettime(libc::CLOCK_MONOTONIC, &mut t);
            let next = due(NEXT.get(), t.tv_sec as i128 * 1_000_000_000 + t.tv_nsec as i128, rate);
            NEXT.set(next);
            t.tv_sec = (next / 1_000_000_000) as _;
            t.tv_nsec = (next % 1_000_000_000) as _;
            libc::clock_nanosleep(libc::CLOCK_MONOTONIC, libc::TIMER_ABSTIME, &t, std::ptr::null_mut())
        } else {
            libc::clock_nanosleep(libc::CLOCK_REALTIME, 0, time, left)
        };
        if failed == 0 {
            return 0;
        }
        *libc::__errno_location() = failed;
        -1
    }

    #[cfg(test)]
    mod tests {
        use super::*;

        #[test]
        fn keeps_the_monitors_step() {
            let step = 6_060_606;
            assert_eq!(due(0, 1_000_000_000, 165_000), 1_000_000_000 + step);
            // A late wake-up doesn't move the ones after it.
            assert_eq!(due(1_000_000_000, 1_000_300_000, 165_000), 1_000_000_000 + step);
            // After a pause it starts over.
            assert_eq!(due(1_000_000_000, 1_100_000_000, 165_000), 1_100_000_000 + step);
            assert_eq!(TICK, 16_000_000);
        }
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
