"""A stand-in Jellyfin server for the UI test of the sound track and subtitle each episode starts with
(TrackChoiceUITests). It answers what a real one would for an account with Japanese sound, "Play default audio
track" off and English subtitles set to Always, and keeps what the app reports.
tracks_server.py <folder with e1.mkv…> <port>"""
import http.server, json, os, socketserver, sys, urllib.parse

folder, port = os.path.abspath(sys.argv[1]), int(sys.argv[2])
# Sound tracks in file order (* = marked default), then one English subtitle; what the server picks.
EPISODES = {"e1": (["eng*", "jpn"], 2), "e2": (["jpn", "fre", "eng*"], 1), "e3": (["fre*", "eng"], 1), "e4": (["ger*", "fre"], 1)}
CONFIG = {"AudioLanguagePreference": "jpn", "PlayDefaultAudioTrack": False, "SubtitleLanguagePreference": "eng", "SubtitleMode": "Always",
          "RememberAudioSelections": True, "RememberSubtitleSelections": True}
# A show's last two episodes, then a special (VideoEndUITests): all play e1's file.
ENDS = {"x1": (1, 1), "x2": (1, 2), "x9": (0, 1)}
for id in ENDS: EPISODES[id] = EPISODES["e1"]
started = []


def source(id):
    sounds, audio = EPISODES[id]
    streams = [{"Type": "Video", "Index": 0, "Codec": "h264", "Width": 640, "Height": 360}]
    streams += [{"Type": "Audio", "Index": i + 1, "Codec": "aac", "Language": s.strip("*"), "IsDefault": s.endswith("*"), "IsForced": False, "IsExternal": False} for i, s in enumerate(sounds)]
    sub = len(streams)
    streams.append({"Type": "Subtitle", "Index": sub, "Codec": "subrip", "Language": "eng", "IsDefault": False, "IsForced": False, "IsExternal": False, "IsTextSubtitleStream": True})
    return {"Id": id, "Protocol": "File", "Container": "mkv", "SupportsDirectPlay": True, "RunTimeTicks": 300000000, "MediaStreams": streams,
            "DefaultAudioStreamIndex": audio, "DefaultSubtitleStreamIndex": sub}


def episode(id):
    return {"Id": id, "Name": id, "Type": "Episode", "SeriesId": "ends", "ParentIndexNumber": ENDS[id][0], "IndexNumber": ENDS[id][1], "RunTimeTicks": 300000000}


class Handler(http.server.BaseHTTPRequestHandler):
    def log_message(self, *a): pass

    def answer(self, data):
        body = json.dumps(data).encode()
        self.send_response(200); self.send_header("Content-Type", "application/json"); self.send_header("Content-Length", str(len(body))); self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        parts = self.path.split("?")[0].strip("/").split("/")
        if parts[0] == "started": return self.answer(started)
        if parts == ["Users", "Me"]: return self.answer({"Id": "u", "Name": "test", "Configuration": CONFIG})
        if parts[:2] == ["Shows", "ends"] and parts[2] == "Episodes":
            ids = list(ENDS)
            asked = urllib.parse.parse_qs(urllib.parse.urlparse(self.path).query)
            for name, value in asked.items():
                if name.lower() == "startitemid" and value[0] in ids: ids = ids[ids.index(value[0]):]
            return self.answer({"Items": [episode(i) for i in ids], "TotalRecordCount": len(ids), "StartIndex": 0})
        if parts[0] == "Items" and len(parts) == 2 and parts[1] in ENDS:
            return self.answer({**episode(parts[1]), "MediaType": "Video", "Chapters": [], "MediaSources": [source(parts[1])]})
        if parts[0] == "Items" and len(parts) == 2 and parts[1] in EPISODES:
            return self.answer({"Id": parts[1], "Name": parts[1], "Type": "Episode", "MediaType": "Video", "SeriesId": "show", "Chapters": [], "MediaSources": [source(parts[1])]})
        if parts[0] == "Videos" and parts[1] in EPISODES:
            data = open(f"{folder}/{'e1' if parts[1] in ENDS else parts[1]}.mkv", "rb").read()
            asked = self.headers.get("Range")
            first = int(asked.split("=")[1].split("-")[0]) if asked else 0
            last = (asked.split("-")[1] if asked else "") or len(data) - 1
            data_part = data[first:int(last) + 1]
            self.send_response(206 if asked else 200)
            if asked: self.send_header("Content-Range", f"bytes {first}-{first + len(data_part) - 1}/{len(data)}")
            self.send_header("Accept-Ranges", "bytes"); self.send_header("Content-Type", "video/x-matroska"); self.send_header("Content-Length", str(len(data_part))); self.end_headers()
            try: self.wfile.write(data_part)
            except OSError: pass
            return
        self.answer({"Items": [], "TotalRecordCount": 0, "StartIndex": 0})

    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers.get("Content-Length") or 0)) or b"{}")
        parts = self.path.split("?")[0].strip("/").split("/")
        if parts[-1] == "PlaybackInfo": return self.answer({"MediaSources": [source(parts[1])], "PlaySessionId": "s"})
        if parts == ["Sessions", "Playing"]: started.append([body.get("ItemId"), body.get("AudioStreamIndex"), body.get("SubtitleStreamIndex")])
        self.send_response(204); self.end_headers()

    do_DELETE = do_POST


class Server(http.server.ThreadingHTTPServer):
    def server_bind(self):
        # Without http.server's look-up of the machine's own name: it took 35 s on GitHub's Mac.
        socketserver.TCPServer.server_bind(self)
        self.server_name, self.server_port = "localhost", self.server_address[1]


Server(("127.0.0.1", port), Handler).serve_forever()
