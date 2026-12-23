"""Ground truth check: after each seek, pause, screenshot (with subtitles) and see which line is DRAWN.
Each line's block sits at x = 30 + (n % 20) * 90 on the 1920 canvas -> n % 20 from the screenshot."""
import json, os, re, select, socket, subprocess, sys, threading, time, http.server
from PIL import Image
HERE = os.path.dirname(os.path.abspath(__file__))
MPV = os.environ.get("MPV", "mpv")
exec(open(os.path.join(HERE, "serve_inline.py")).read())
LINES = [(int(n), float(a), float(b)) for n, a, b in re.findall(r"LINE(\d+) ([\d.]+)-([\d.]+)", open(os.path.join(HERE, "subs.ass")).read())]
OFFSET = float(os.environ.get("OFFSET", "0"))
def expected(t):
    for n, a, b in LINES:
        if a <= t < b: return n
    return None
def near(t):
    return {n for n, a, b in LINES if abs(t - a) < 0.1 or abs(t - b) < 0.1}
def expected_near(t):
    return min(LINES, key=lambda l: min(abs(t - l[1]), abs(t - l[2])))[0]
def drawn(png):
    im = Image.open(png).convert("L"); w, h = im.size
    px = im.load(); y0, y1 = int(h * 900 / 1080), int(h * 960 / 1080)
    xs = [x for x in range(w) if px[x, (y0 + y1) // 2] > 128]
    if not xs: return None
    return round((xs[0] * 1920 / w - 30) / 90) % 20
LABEL = sys.argv[1] if len(sys.argv) > 1 else "local"
EXTRA = [e.replace("PORT", str(srv.server_address[1])) for e in sys.argv[2:]]
pipe = rf"\\.\pipe\mpv-shot-{os.getpid()}" if os.name == "nt" else f"/tmp/mpv-shot-{os.getpid()}.sock"
opts = ["--idle=no", "--ao=null", "--no-config", f"--input-ipc-server={pipe}",
        "--cache=yes", "--cache-secs=300", "--demuxer-max-bytes=400MiB", "--demuxer-max-back-bytes=150MiB",
        "--demuxer-readahead-secs=30", "--network-timeout=60", "--stream-buffer-size=4MiB", "--force-seekable=yes",
        "--hr-seek=no", "--embeddedfonts=yes", "--sub-auto=no", "--sub-fix-timing=no", "--sid=1", "--msg-level=all=warn"] + (EXTRA or ["--vo=null"])
proc = subprocess.Popen([MPV, *opts, URL])
exec(open(os.path.join(HERE, "ipc_win.py" if os.name == "nt" else "ipc_inline.py")).read())
wait_event("playback-restart", 20); time.sleep(1)
plan = [10] * 25 + [-10, -10, 10, 10, 10, -10, 30, 10, 10, -10, 10, 10, 10, -10, -10, 10, 10, 10]
cmd("seek", "20", "absolute+exact"); wait_event("playback-restart"); time.sleep(1.5)
bad = total = 0; k = 0
for delta in plan:
    before = cmd("get_property", "time-pos")
    cmd("seek", str(delta), "relative+exact"); wait_event("playback-restart")
    for delay in (0.05, 0.4, 1.0):
        time.sleep(delay if delay == 0.05 else (0.35 if delay == 0.4 else 0.6))
        cmd("set_property", "pause", True)
        t = cmd("get_property", "time-pos") or 0
        k += 1; png = os.path.join(HERE, f"s{k}.png")
        cmd("screenshot-to-file", png, os.environ.get("SHOT", "subtitles"))
        got = drawn(png); cmd("set_property", "pause", False)
        want = expected(t + OFFSET); tt = t + OFFSET
        ok = (got == (want % 20 if want else None)) or any(got == (m % 20) for m in near(tt)) or (got is None and near(tt))
        total += 1
        if not ok:
            bad += 1
            lab = lambda m: "nothing" if m is None else f"LINE{m}"
            # which real line could the drawn one be (closest by number)?
            cand = [n for n, a, b in LINES if got is not None and n % 20 == got]
            close = min(cand, key=lambda n: abs(n - (want or expected_near(tt)))) if cand else None
            print(f"WRONG seek {delta:+d} from {before:6.1f} -> t={t:6.2f} (+{delay:.2f}s): drawn {lab(close)} should be {lab(want)}"); sys.stdout.flush()
        else:
            os.remove(png)
    time.sleep(0.5)
print(f"RESULT [{LABEL}] {bad} wrong of {total} screenshots"); sys.stdout.flush()
cmd("quit"); proc.wait(10)
