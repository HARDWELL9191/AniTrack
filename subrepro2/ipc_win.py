for _ in range(400):
    try:
        f = open(pipe, "r+b", buffering=0); break
    except OSError: time.sleep(0.05)
else:
    sys.exit("mpv IPC never came up")
buf = [b""]
def readline():
    while b"\n" not in buf[0]:
        chunk = f.read(4096)
        if not chunk: raise SystemExit("mpv closed the pipe")
        buf[0] += chunk
    line, buf[0] = buf[0].split(b"\n", 1)
    return json.loads(line)
pending = []; rid = [0]
def cmd(*c):
    rid[0] += 1; i = rid[0]
    f.write((json.dumps({"command": list(c), "request_id": i}) + "\n").encode())
    while True:
        m = readline()
        if m.get("request_id") == i: return m.get("data")
        if "event" in m: pending.append(m["event"])
def wait_event(name, timeout=15):
    if name in pending: pending.clear(); return True
    while True:
        m = readline()
        if m.get("event") == name: pending.clear(); return True
