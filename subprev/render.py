import json, os, subprocess, sys
from PIL import Image, ImageDraw
mpv = os.environ["MPV"]
cases = json.load(open("cases.json"))
os.makedirs("out", exist_ok=True)
open("shot.lua", "w").write('mp.add_timeout(1.5, function() mp.commandv("screenshot-to-file", mp.get_opt("out"), "subtitles"); mp.command("quit") end)\n')
for c in cases:
    args = [mpv, "--no-config", "--vo=null", "--ao=null", "--start=1", "--script=shot.lua", f"--script-opts=out=out/{c['name']}.png",
            f"--sub-file={'t.srt' if c['file'] == 'srt' else 't.ass'}"] + [f"--{k}={v}" for k, v in c["opts"].items()] + ["frame.mp4"]
    r = subprocess.run(args, capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=60)
    bad = [l for l in (r.stdout + r.stderr).splitlines() if "rror" in l or "nknown" in l or "nvalid" in l]
    print(c["name"], "ok" if os.path.exists(f"out/{c['name']}.png") else "MISSING", bad[:3])
