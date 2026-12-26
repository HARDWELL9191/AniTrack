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
        fn the_clock_keeps_its_rhythm_and_skips_after_a_stall() {
            let (t, p) = (Instant::now(), Duration::from_millis(7));
            assert_eq!(next_due(t, t + Duration::from_millis(2), p), t + p);
            assert_eq!(next_due(t, t + Duration::from_millis(100), p), t + Duration::from_millis(107));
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
