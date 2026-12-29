"""Uses the shrunk release build on the emulator the way a person does: only taps and what's on the screen. release_test.py <folder for pictures>"""
import re, subprocess, sys, time, xml.etree.ElementTree as X

P = "com.jelly.jellyreco"; out = sys.argv[1]


def sh(*a):
    return subprocess.run(["adb", "shell", *a], capture_output=True, text=True).stdout


def shot(name):
    open(f"{out}/release-{name}.png", "wb").write(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True).stdout)


def nodes():
    for _ in range(4):
        sh("uiautomator", "dump", "/sdcard/ui.xml"); t = sh("cat", "/sdcard/ui.xml")
        try:
            return [(n.get("text") or n.get("content-desc") or "", n.get("class"), [int(v) for v in re.findall(r"\d+", n.get("bounds"))]) for n in X.fromstring(t).iter("node")]
        except X.ParseError:
            time.sleep(1)
    return []


def alive():
    log = subprocess.run(["adb", "logcat", "-d", "-s", "AndroidRuntime:E", "ActivityManager:E", "libc:F"], capture_output=True, text=True).stdout
    if "FATAL" in log or f"ANR in {P}" in log or "Fatal signal" in log:
        shot("crashed"); print(log[-6000:]); sys.exit("the release build crashed")


def find(text, seconds=25, kind=None, last=False):
    end = time.time() + seconds
    while time.time() < end:
        alive()
        f = [b for t, c, b in nodes() if (text is None or text in t) and (kind is None or kind in c) and b[3] > b[1]]
        if f:
            return f[-1 if last else 0]
        time.sleep(0.5)
    shot("missing"); print([t for t, _, _ in nodes() if t]); sys.exit(f"not on the screen: {text or kind}")


def tap(text, **k):
    b = find(text, **k); sh("input", "tap", str((b[0] + b[2]) // 2), str((b[1] + b[3]) // 2)); time.sleep(1.5)


def position():
    m = re.search(r"state=PlaybackState \{state=(?:PLAYING\()?3\)?, position=(\d+).*?updated=(\d+)", sh("dumpsys", "media_session"))
    return m and (int(m[1]), int(m[2]))


def plays(name, file=None, backup=False):
    if file:
        sh("am", "start", "-n", f"{P}/.player.PlayerActivity", "-d", f"http://10.0.2.2:8100/{file}", "--ez", "backup", "true" if backup else "false")
    end = time.time() + 60
    while time.time() < end:
        alive(); at = position()
        if at and at[0] + int(float(sh("cat", "/proc/uptime").split()[0]) * 1000) - at[1] > 2500:
            time.sleep(2); alive(); shot(name); print("plays:", name); sh("input", "keyevent", "4"); time.sleep(1); sh("input", "keyevent", "4") if "PlayerActivity" in sh("dumpsys", "activity", "activities") .split("topResumedActivity")[-1][:200] else None; time.sleep(1); return
        time.sleep(1)
    shot("not-playing"); print(sh("dumpsys", "media_session")[-3000:]); sys.exit(f"doesn't play: {name}")


subprocess.run(["adb", "logcat", "-c"]); sh("am", "start", "-W", "-n", f"{P}/.MainActivity")
find("Server address"); tap(None, kind="EditText"); sh("input", "text", "10.0.2.2:8096"); sh("input", "keyevent", "66")
tap("tester"); sh("input", "text", "test1234"); sh("input", "keyevent", "66"); find("My Media", 40); time.sleep(2); shot("home")
for tab, inside in (("For You", "Search"), ("Library", "Anime lists"), ("Search", "Search your server"), ("Settings", "Playback")):
    tap(tab, last=True); find(inside); shot("tab-" + tab.replace(" ", "-")); print("opens:", tab)
sh("input", "swipe", "540", "1600", "540", "900", "300"); time.sleep(1); tap("Dashboard"); tap("General"); find("Server name"); shot("dashboard"); print("opens: Dashboard")
tap("Home", last=True); sh("input", "swipe", "540", "1700", "540", "700", "300"); time.sleep(1); tap("Test Film", last=True); find("Information"); shot("details"); tap("Play"); plays("film")
plays("media3-styled", "styled.mkv"); plays("mpv", "pgs.mkv", True); plays("mpv-styled", "styled.mkv", True); plays("hdr", "hdr10_pgs.mkv")
alive(); print("The release build works.")
