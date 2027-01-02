#!/usr/bin/env python3
"""Writes a real Blu-ray PGS (.sup) subtitle stream: one white caption bar shown from
0.5 s to 5 s, bottom centre of a 1280x720 picture. Used to test picture subtitles.
make_pgs.py <file> [white] [end]: how bright the white is stored (235 = full; HDR discs use about 127 to 143);
until when the caption is shown (seconds).
make_pgs.py <file> <white> <end> <every>: it's shown for 1.2 s at a time, every so many seconds, until the end."""
import struct, sys

WHITE = int(sys.argv[2]) if len(sys.argv) > 2 else 235
END = float(sys.argv[3]) if len(sys.argv) > 3 else 5.0

W, H = 1280, 720
BW, BH = 480, 64            # caption bitmap
X, Y = (W - BW) // 2, H - BH - 60

def seg(pts, kind, payload):
    ticks = int(pts * 90000)
    return b"PG" + struct.pack(">IIBH", ticks, ticks, kind, len(payload)) + payload

def pcs(number, state, objects):
    p = struct.pack(">HHBHBBBB", W, H, 0x10, number, state, 0, 0, len(objects))
    for oid, x, y in objects:
        p += struct.pack(">HBBHH", oid, 0, 0, x, y)
    return p

def wds():
    return struct.pack(">BBHHHH", 1, 0, X, Y, BW, BH)

def pds():
    # id, Y, Cr, Cb, alpha: 0 transparent, 1 white, 2 black outline
    return struct.pack(">BB", 0, 0) + bytes([0, 16, 128, 128, 0, 1, WHITE, 128, 128, 255, 2, 16, 128, 128, 255])

def rle_line(row):
    out, i = bytearray(), 0
    while i < len(row):
        c = row[i]; n = 1
        while i + n < len(row) and row[i + n] == c and n < 16383: n += 1
        if c == 0:
            out += bytes([0, n]) if n < 64 else bytes([0, 0x40 | (n >> 8), n & 0xFF])
        elif n < 3:
            out += bytes([c]) * n
        else:
            out += bytes([0, 0x80 | n, c]) if n < 64 else bytes([0, 0xC0 | (n >> 8), n & 0xFF, c])
        i += n
    return bytes(out) + b"\x00\x00"

def ods():
    rows = []
    for y in range(BH):
        if y < 4 or y >= BH - 4:
            rows.append([2] * BW)
        else:
            rows.append([2] * 4 + [1] * (BW - 8) + [2] * 4)
    data = b"".join(rle_line(r) for r in rows)
    length = len(data) + 4
    return struct.pack(">HBB", 0, 0, 0xC0) + length.to_bytes(3, "big") + struct.pack(">HH", BW, BH) + data

out = open(sys.argv[1], "wb")
EVERY = float(sys.argv[4]) if len(sys.argv) > 4 else 0
times, t = [(0.5, END)], 0.5
if EVERY:
    times = []
    while t + 1.2 < END: times.append((t, t + 1.2)); t += EVERY
for n, (start, end) in enumerate(times):
    out.write(seg(start, 0x16, pcs(2 * n, 0x80, [(0, X, Y)])))
    out.write(seg(start, 0x17, wds()))
    out.write(seg(start, 0x14, pds()))
    out.write(seg(start, 0x15, ods()))
    out.write(seg(start, 0x80, b""))
    out.write(seg(end, 0x16, pcs(2 * n + 1, 0x00, [])))
    out.write(seg(end, 0x17, wds()))
    out.write(seg(end, 0x80, b""))
out.close()
