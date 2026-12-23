class Range(http.server.SimpleHTTPRequestHandler):
    def __init__(self, *a, **k): super().__init__(*a, directory=HERE, **k)
    def log_message(self, *a): pass
    def send_head(self):
        path = self.translate_path(self.path); size = os.path.getsize(path); rng = self.headers.get("Range"); f = open(path, "rb")
        if rng:
            m = re.match(r"bytes=(\d+)-(\d*)", rng); start = int(m.group(1)); end = int(m.group(2)) if m.group(2) else size - 1
            self.send_response(206); self.send_header("Content-Range", f"bytes {start}-{end}/{size}")
            self.send_header("Content-Length", str(end - start + 1)); self.send_header("Accept-Ranges", "bytes")
            self.send_header("Content-Type", "video/x-matroska"); self.end_headers(); f.seek(start); self._left = end - start + 1; return f
        self.send_response(200); self.send_header("Content-Length", str(size)); self.send_header("Accept-Ranges", "bytes")
        self.send_header("Content-Type", "video/x-matroska"); self.end_headers(); self._left = size; return f
    def copyfile(self, src, dst):
        left = self._left
        while left > 0:
            b = src.read(min(65536, left))
            if not b: break
            try: dst.write(b)
            except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError): break
            left -= len(b)
srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Range)
threading.Thread(target=srv.serve_forever, daemon=True).start()
URL = f"http://127.0.0.1:{srv.server_address[1]}/{os.environ.get('FILE', 'pos-pgs.mkv')}"
