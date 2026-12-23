"""Write subs.sup: PGS (Blu-ray image) subtitles with the same lines/timings as subs.ass.

Each line is a rendered text bitmap shown at its start and cleared at its end, as on a Blu-ray:
display set = PCS + WDS + PDS + ODS + END, clear = PCS (no objects) + WDS + END.
"""
import re, struct
from PIL import Image, ImageDraw, ImageFont

W, H = 1920, 1080
events = [(float(a), float(b), f"LINE{n} {a}-{b}") for n, a, b in re.findall(r"LINE(\d+) ([\d.]+)-([\d.]+)", open("subs.ass").read())]
font = ImageFont.truetype("/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf", 44)


def seg(kind, pts, payload):
    t = int(round(pts * 90000))
    return b"PG" + struct.pack(">IIBH", t, t, kind, len(payload)) + payload


def rle(img):
    px = img.load(); w, h = img.size; out = bytearray()
    for y in range(h):
        x = 0
        while x < w:
            c = px[x, y]; n = 1
            while x + n < w and px[x + n, y] == c and n < 16383: n += 1
            if c == 0:
                out += bytes([0, n]) if n < 64 else bytes([0, 0x40 | (n >> 8), n & 0xFF])
            elif n < 3:
                out += bytes([c]) * n
            elif n < 64:
                out += bytes([0, 0x80 | n, c])
            else:
                out += bytes([0, 0xC0 | (n >> 8), n & 0xFF, c])
            x += n
        out += b"\x00\x00"
    return bytes(out)


out = bytearray(); comp = 0
for start, end, text in events:
    n = int(text.split()[0][4:])
    ow, oh = 60, 60
    img = Image.new("P", (ow, oh), 1)
    x, y = 30 + (n % 20) * 90, 900
    data = rle(img)
    pcs = struct.pack(">HHBHBBBB", W, H, 0x10, comp, 0x80, 0, 0, 1) + struct.pack(">HBBHH", 0, 0, 0, x, y)
    wds = struct.pack(">BBHHHH", 1, 0, x, y, ow, oh)
    pds = struct.pack(">BB", 0, 0) + bytes([0, 16, 128, 128, 0]) + bytes([1, 235, 128, 128, 255])
    ods = struct.pack(">HBB", 0, 0, 0xC0) + (len(data) + 4).to_bytes(3, "big") + struct.pack(">HH", ow, oh) + data
    out += seg(0x16, start, pcs) + seg(0x17, start, wds) + seg(0x14, start, pds) + seg(0x15, start, ods) + seg(0x80, start, b"")
    comp += 1
    nxt = next((a for a, _, _ in events if a > start), None)
    if nxt is not None and abs(nxt - end) < 0.001:
        continue
    clear = struct.pack(">HHBHBBBB", W, H, 0x10, comp, 0x00, 0, 0, 0)
    out += seg(0x16, end, clear) + seg(0x17, end, wds) + seg(0x80, end, b"")
    comp += 1
open("subs_pos.sup", "wb").write(out)
print(len(events), "PGS lines,", len(out), "bytes")
