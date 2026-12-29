#!/usr/bin/env python3
"""Stops a build when something in the app isn't credited, or has a GPL part.
check_licenses.py <parts.txt from gradle> <the apk>"""
import json, os, re, sys, zipfile
here = os.path.join(os.path.dirname(__file__), "../app/src/main/assets/licenses")
parts = json.load(open(os.path.join(here, "parts.json")))
bad = []
for p in parts:
    f = os.path.join(here, p["file"])
    if not os.path.exists(f) or os.path.getsize(f) < 60: bad.append(f"{p['name']}: its licence text is missing")
    if re.search(r"(?<!L)GPL", p["licence"]): bad.append(f"{p['name']}: {p['licence']}")
    if "LGPL" in p["licence"] and not (p.get("source") and p.get("note")): bad.append(f"{p['name']}: LGPL without source or build steps")
match = [m for p in parts for m in p.get("match", [])]
modules = [l.strip() for l in open(sys.argv[1]) if l.strip()]
for m in modules:
    if not any(m.startswith(x) for x in match): bad.append(f"not credited: {m}")
    if re.search(r"org\.jellyfin", m): bad.append(f"GPL: {m}")
known = {l for p in parts for l in p.get("libs", [])}
apk = zipfile.ZipFile(sys.argv[2])
seen = set()
for n in apk.namelist():
    if not n.endswith(".so"): continue
    name = os.path.basename(n); seen.add(name); data = apk.read(n)
    if name not in known: bad.append(f"not credited: {name}")
    for w in (b"--enable-gpl", b"--enable-nonfree", b"libx264", b"libx265", b"GPL version 2 or later", b"license: GPL"):
        i = data.find(w)
        while i >= 0:
            if data[i-1:i] != b"L": bad.append(f"GPL part in {n}: {w.decode()}"); break
            i = data.find(w, i + 1)
for a in ("libmpv.so", "libavcodec.so", "libffmpegJNI.so", "libass.so"):
    if a not in seen: bad.append(f"missing in the app: {a}")
if "assets/licenses/parts.json" not in apk.namelist(): bad.append("the licences page has no texts")
print(f"{len(modules)} modules, {len(seen)} libraries, {len(parts)} credits")
for b in sorted(set(bad)): print(f"::error::licences: {b}")
sys.exit(1 if bad else 0)
