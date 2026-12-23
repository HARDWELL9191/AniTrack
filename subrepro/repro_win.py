"""Subtitle check after ±10 s seeks, with the mpv the Windows app ships (zhongfly nightly).

Usage: python repro_win.py <mpv.exe> <video url> <label> [extra mpv options...]
The file is served over HTTP by serve.py (like Jellyfin direct play). After each
"seek ±10 relative+exact" (what JellyReco's arrow keys send) it reads which subtitle mpv shows
(sub-start / sub-end, for image subtitles) and compares with the line that should be up.
"""
import json, os, queue, re, subprocess, sys, threading, time

MPV, URL, LABEL, EXTRA = sys.argv[1], sys.argv[2], sys.argv[3], sys.argv[4:]
HERE = os.path.dirname(os.path.abspath(__file__))
LINES = [(float(a), float(b), f"LINE{n}") for n, a, b in re.findall(r"LINE(\d+) ([\d.]+)-([\d.]+)", open(os.path.join(HERE, "lines.txt")).read())]

def expected(t):
    for a, b, x in LINES:
        if a <= t < b: return x
    return ""

pipe = rf"\\.\pipe\mpv-repro-{os.getpid()}"
opts = ["--no-config", "--idle=no", "--ao=null", "--msg-level=all=warn", f"--input-ipc-server={pipe}",
        "--cache=yes", "--cache-secs=300", "--demuxer-max-bytes=400MiB", "--demuxer-max-back-bytes=150MiB",
        "--demuxer-readahead-secs=30", "--network-timeout=60", "--stream-buffer-size=4MiB", "--force-seekable=yes",
        "--hr-seek=no", "--embeddedfonts=yes", "--sub-auto=no", "--sub-fix-timing=no", "--sid=1"] + EXTRA
proc = subprocess.Popen([MPV, *opts, URL])
for _ in range(200):
    try:
        f = open(pipe, "r+b", buffering=0); break
    except OSError: time.sleep(0.05)
else:
    sys.exit(f"{LABEL}: mpv IPC never came up")

replies, events = {}, queue.Queue()
def reader():
    buf = b""
    while True:
        try: chunk = f.read(4096)
        except OSError: return
        if not chunk: return
        buf += chunk
        while b"\n" in buf:
            line, buf = buf.split(b"\n", 1)
            try: m = json.loads(line)
            except Exception: continue
            if "request_id" in m: replies[m["request_id"]] = m
            elif "event" in m: events.put(m["event"])
threading.Thread(target=reader, daemon=True).start()
lock = threading.Lock(); rid = [0]
def cmd(*c):
    with lock:
        rid[0] += 1; i = rid[0]
        f.write((json.dumps({"command": list(c), "request_id": i}) + "\n").encode())
    for _ in range(400):
        if i in replies: return replies.pop(i).get("data")
        time.sleep(0.01)
    return None
def wait_event(name, timeout=15):
    end = time.time() + timeout
    while time.time() < end:
        try:
            if events.get(timeout=0.2) == name: return True
        except queue.Empty: pass
    return False

def shown(t):
    st = cmd("get_property", "sub-start"); en = cmd("get_property", "sub-end")
    if st is None or (en is not None and t >= en + 0.05): return ""
    return next((x for a, b, x in LINES if abs(a - OFFSET - st) < 0.1), f"?start={st}")

wait_event("playback-restart", 30); time.sleep(1.5)
# Calibrate: the container's start offset (sub-start vs the line's own start) during normal play.
cmd("seek", "9", "absolute+exact"); wait_event("playback-restart"); time.sleep(1.5)
st = cmd("get_property", "sub-start")
OFFSET = round(9.9 - st, 3) if st is not None else 0.0
print(f"{LABEL}: mpv {cmd('get_property', 'mpv-version')}, offset {OFFSET}")

plan = [+30, -10, +30, +10, -10, +30, +10, -10, +10, +10, -10, +10, -10, -10, +10, +10, +10, -10, +10, -10, -10, +10, +10, -10, -10, +10, +10, +10, -10, -10]
cmd("seek", "20", "absolute+exact"); wait_event("playback-restart"); time.sleep(1.3)
bad = total = 0
for delta in plan:
    before = cmd("get_property", "time-pos") or 0
    cmd("seek", str(delta), "relative+exact"); wait_event("playback-restart")
    t0 = time.time()
    for at in (0.05, 0.3, 0.8):
        time.sleep(max(0, at - (time.time() - t0)))
        t = cmd("get_property", "time-pos") or 0
        tt = t + OFFSET
        got, want = shown(t), expected(tt)
        near = [x for a, b, x in LINES if abs(tt - a) < 0.15 or abs(tt - b) < 0.15]
        total += 1
        if not (got == want or got in near or (got == "" and want in near)):
            bad += 1
            print(f"  WRONG seek {delta:+d} from {before:6.2f} -> t={t:6.2f} (+{at:.2f}s): showing {got or 'nothing'}, should be {want or 'nothing'}")
    time.sleep(1.0)
print(f"RESULT {LABEL}: {bad} wrong of {total}")
cmd("quit")
try: proc.wait(10)
except Exception: proc.kill()
