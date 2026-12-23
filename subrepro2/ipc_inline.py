for _ in range(200):
    if os.path.exists(pipe): break
    time.sleep(0.05)
s = socket.socket(socket.AF_UNIX); s.connect(pipe); f = s.makefile("rwb")
rid = 0; events = []
def cmd(*c):
    global rid; rid += 1
    f.write((json.dumps({"command": list(c), "request_id": rid}) + "\n").encode()); f.flush()
    while True:
        msg = json.loads(f.readline())
        if msg.get("request_id") == rid: return msg.get("data")
        if "event" in msg: events.append(msg["event"])
def wait_event(name, timeout=10):
    end = time.time() + timeout
    while time.time() < end:
        while events:
            if events.pop(0) == name: return True
        if select.select([s], [], [], 0.2)[0]:
            msg = json.loads(f.readline())
            if msg.get("event") == name: return True
    return False
