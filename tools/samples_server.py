#!/usr/bin/env python3
"""samples_server.py <folder> <port>: serves files like Jellyfin does, parts of a file included (Python's own server
doesn't: an MP4 with its index at the end can't be played from it)."""
import functools, http.server, os, re, sys


class Files(http.server.SimpleHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    left = None

    def send_head(self):
        self.left = None
        path = self.translate_path(self.path)
        m = re.fullmatch(r"bytes=(\d+)-(\d*)", self.headers.get("Range", ""))
        if not m or not os.path.isfile(path): return super().send_head()
        size = os.path.getsize(path)
        start, end = int(m[1]), min(int(m[2] or size - 1), size - 1)
        if start >= size:
            self.send_response(416)
            self.send_header("Content-Range", f"bytes */{size}")
            self.send_header("Content-Length", "0")
            self.end_headers()
            return None
        f = open(path, "rb")
        f.seek(start)
        self.left = end - start + 1
        self.send_response(206)
        self.send_header("Content-Type", self.guess_type(path))
        self.send_header("Content-Range", f"bytes {start}-{end}/{size}")
        self.send_header("Content-Length", str(self.left))
        self.end_headers()
        return f

    def end_headers(self):
        self.send_header("Accept-Ranges", "bytes")
        super().end_headers()

    def copyfile(self, source, outputfile):
        if self.left is None: return super().copyfile(source, outputfile)
        while self.left > 0 and (data := source.read(min(65536, self.left))):
            outputfile.write(data)
            self.left -= len(data)

    def log_message(self, *a): pass


http.server.ThreadingHTTPServer(("0.0.0.0", int(sys.argv[2])), functools.partial(Files, directory=sys.argv[1])).serve_forever()
