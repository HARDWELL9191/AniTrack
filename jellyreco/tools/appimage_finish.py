#!/usr/bin/env python3
"""appimage_finish.py <AppImage> <base> [more library folders]: finishes what Tauri's packer (linuxdeploy) made.

The packer leaves out libraries it expects on every PC (HarfBuzz, FreeType, Fontconfig, zlib...), but the web view needs
them as new as the ones it was built with. This adds them, points the folders conda-forge bakes into its libraries at
the PC's own ones, and packs the AppImage again. Only the graphics driver's side stays the PC's (KEEP)."""
import json, os, pathlib, re, shutil, subprocess, sys, tempfile

appimage = pathlib.Path(sys.argv[1]).resolve()
base, folders = sys.argv[2], [pathlib.Path(f) / "lib" for f in sys.argv[2:]]
# From the PC, always: the C library, what its graphics driver is made of, and sound (it talks to the PC's sound server).
KEEP = re.compile(r"^(ld-linux.*|linux-vdso|lib(c|m|dl|rt|pthread|resolv|util|anl|nsl|mvec|nss_\w+|BrokenLocale|thread_db|crypt)|libGL|libEGL|libGLX\w*|libOpenGL|libGLdispatch|"
                  r"libGLES\w*|libdrm\w*|libgbm|libglapi|libxcb|libX11|libX11-xcb|libXau|libXdmcp|libwayland-client|libasound|libpipewire-0\.3|libjack|libICE|libSM)\.so")
# From the PC unless it's older than what the libraries here need (checked at every start).
RUNTIME = ["libstdc++.so.6", "libgcc_s.so.1"]


def out(*cmd):
    return subprocess.run(cmd, check=True, capture_output=True, text=True).stdout


def elf(f):
    if f.is_symlink() or not f.is_file(): return False
    with open(f, "rb") as h: return h.read(4) == b"\x7fELF"


tmp = pathlib.Path(tempfile.mkdtemp(dir=appimage.parent))
subprocess.run([appimage, "--appimage-extract"], cwd=tmp, check=True, stdout=subprocess.DEVNULL)
app = tmp / "squashfs-root"
lib = app / "usr/lib"

# 0. All of the web view's helper programs (the packer knows two by name; WebKitGTK 2.54 has a third for graphics).
webkit = next(app.glob("usr/lib/**/webkit2gtk-4.1"), None)
installed = pathlib.Path("/") / webkit.relative_to(app) if webkit else None
if installed and installed.is_dir():
    for f in installed.glob("WebKit*Process"):
        if not (webkit / f.name).exists():
            shutil.copy2(f, webkit / f.name)
            print("added:", f.name)

# 0b. Without GTK's printer support: JellyReco never prints, and it alone brings CUPS, Kerberos and OpenSSL.
for f in [f for f in app.rglob("libprintbackend-cups.so")]: f.unlink()
PRINTING = re.compile(r"^lib(cups|gssapi_krb5|krb5|krb5support|k5crypto|com_err|keyutils|ssl|crypto)\.so")
for f in [f for f in lib.iterdir() if PRINTING.match(f.name)]: f.unlink()   # (2. brings back what something else needs)

# 1. Every library exactly as it was built: the packer may have taken one from the machine it ran on.
for f in lib.iterdir():
    src = next((d / f.name for d in folders if (d / f.name).exists()), None)
    if f.name in RUNTIME: f.unlink()
    elif src and elf(f):
        shutil.copy2(src.resolve(), f)
        f.chmod(0o755)

# 2. Every library something in here needs, until nothing's missing.
added = []
while True:
    files = [f for f in app.rglob("*") if elf(f)]
    have = {f.name for f in lib.iterdir()}
    needed = {n for f in files for n in out("patchelf", "--print-needed", f).split()}
    # (The AI's libraries find each other in their own folder.)
    missing = {n for n in needed if n not in have and not KEEP.match(n) and n not in RUNTIME and not any(n == f.name for f in files)}
    if not missing: break
    for n in sorted(missing):
        src = next((d / n for d in folders if (d / n).exists()), None) or next((f for d in folders for f in d.glob(f"*/{n}")), None)
        if not src: sys.exit(f"::error::{n} is needed but isn't in {[str(d) for d in folders]}")
        shutil.copy2(src.resolve(), lib / n)
        (lib / n).chmod(0o755)
        added.append(n)
print("added:", " ".join(added))
if back := [n for n in added if PRINTING.match(n)]: sys.exit(f"::error::Something other than printing needs {back}: tools/latest_check.py has to watch their versions")
for n in [f.name for f in lib.iterdir() if KEEP.match(f.name)]:
    (lib / n).unlink()
    print("left to the PC:", n)
runtime = lib / "runtime"
runtime.mkdir(exist_ok=True)
for n in RUNTIME: shutil.copy2((pathlib.Path(base) / "lib" / n).resolve(), runtime / n)

# 3. The PC's own settings, keyboard layouts, cursors, fonts and certificates, not folders that only exist on the
# build machine. Same length, so the libraries stay as they are otherwise. (/opt/jr/lib stays: nothing's there, and
# nothing of the PC's must be loaded into these versions; the start script names the folders in the AppImage.)
SWAP = [(f"{base}/{d}".encode(), new.encode()) for d, new in (("etc", "/etc"), ("var", "/var"), ("share", "/usr/share"))]
for old, new in SWAP:
    assert len(old) >= len(new)
SWAP = [(old, b"/" * (len(old) - len(new)) + new) for old, new in SWAP]
for f in [f for f in app.rglob("*") if elf(f)]:
    data = f.read_bytes()
    fixed = data
    for old, new in SWAP: fixed = re.sub(re.escape(old) + rb"(?=[/\0:;]|$)", new, fixed)
    if fixed != data:
        mode = f.stat().st_mode
        f.write_bytes(fixed)
        f.chmod(mode)

# (The lists of GTK's input methods and picture loaders name the translations' folder, and in a note where they were made.)
for f in app.rglob("*.cache"):
    text = f.read_text()
    fixed = "".join(l for l in text.splitlines(True) if not (l.startswith("#") and base in l)).replace(f"{base}/share", "/usr/share")
    if fixed != text: f.write_text(fixed)

# 4. Each file finds the libraries next to it.
for f in [f for f in app.rglob("*") if elf(f)]:
    want = "$ORIGIN" if f.parent == lib else "$ORIGIN/" + os.path.relpath(lib, f.parent)
    now = out("patchelf", "--print-rpath", f).strip()
    if f.is_relative_to(lib / "JellyReco"):   # the AI's: their own folder first, as they come
        if base in now: sys.exit(f"::error::{f} looks in {now}")
        continue
    if f.parent == runtime: continue
    if now != want: subprocess.run(["patchelf", "--set-rpath", want, f], check=True)

# 5. At the start.
hook = app / "apprun-hooks/linuxdeploy-plugin-gtk.sh"   # (the only one AppRun reads)
hook.write_text(hook.read_text().rstrip() + '''

# Fonts as the PC is set up.
[ -e /etc/fonts/fonts.conf ] && export FONTCONFIG_PATH="${FONTCONFIG_PATH:-/etc/fonts}"
# The C++ runtime: the PC's (its graphics driver needs it), or this one if it's newer than that.
jr_ours="$(grep -aoE 'GLIBCXX_3\\.4\\.[0-9]+' "$APPDIR/usr/lib/runtime/libstdc++.so.6" | sort -uV | tail -n1)"
jr_theirs="$(PATH="$PATH:/sbin:/usr/sbin" ldconfig -p 2>/dev/null | sed -n 's/.*libstdc++\\.so\\.6 (.*x86-64.*) => //p' | head -n1)"
if [ -z "$jr_theirs" ] || ! grep -aqwF "$jr_ours" "$jr_theirs"; then
    export LD_LIBRARY_PATH="$APPDIR/usr/lib/runtime${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"
fi
unset jr_ours jr_theirs
''')

# 6. Nothing may be left that only works on the build machine.
bad = []
for f in [f for f in app.rglob("*") if f.is_file() and not f.is_symlink()]:
    if elf(f):
        if base in out("patchelf", "--print-rpath", f): bad.append(f"{f.relative_to(app)}: run path")
    elif f.suffix in (".cache", ".sh") and base in f.read_text(errors="replace").replace(f"$APPDIR/{base}", "").replace(f"$APPDIR//{base}", ""):
        bad.append(f"{f.relative_to(app)}: {base}")
if bad: sys.exit("::error::" + "; ".join(bad[:10]))

# 6b. The licences page: only the libraries that really are in here, and nothing GPL-only.
owned_file = pathlib.Path(__file__).resolve().parents[1] / "src-tauri/licences-owned.json"
if owned_file.exists():
    sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent / "licences"))
    from licence_files import gpl_only, write
    owned, folder = json.loads(owned_file.read_text()), next(app.rglob("licenses/parts.json")).parent
    made = json.loads((folder / "parts.json").read_text())
    inside = {f.name for f in app.rglob("*") if f.is_file() or f.is_symlink()}
    libraries = {f.name for f in app.rglob("*.so*")}
    def shipped(name):
        libs = [pathlib.Path(f).name for f in owned[name] if re.search(r"\.so(\.|$)", f)]
        return any(x in libraries for x in libs) if libs else any((app / "usr" / f).exists() for f in owned[name])
    parts = [p for p in made["parts"] if "b" not in p or shipped(p["b"])]
    bad = [f"{p['n']} ({p['l']})" for p in parts if gpl_only(p["l"])]
    if bad: sys.exit("::error::GPL parts in the AppImage: " + ", ".join(bad))
    known = {pathlib.Path(f).name for name in owned for f in owned[name]} | {f.name for d in folders for f in d.glob("*.so*")}
    print("::notice::Libraries of the build machine in the AppImage: " + (", ".join(sorted(n for n in libraries - known if n.startswith("lib"))) or "none"))
    write(folder, [{k: v for k, v in p.items() if k != "b"} for p in parts], made["texts"])
    print(f"::notice::Licences: {len(parts)} parts in the AppImage ({len(made['parts'])} on the build machine)")

# 7. Packed the same way: the start program in front, then the files.
offset = int(out(appimage, "--appimage-offset"))
info = out("unsquashfs", "-s", "-o", str(offset), appimage)
comp = re.search(r"Compression (\w+)", info)[1]
block = re.search(r"Block size (\d+)", info)[1]
squash = tmp / "files.squashfs"
subprocess.run(["mksquashfs", app, squash, "-root-owned", "-noappend", "-comp", comp, "-b", block, "-quiet", "-no-progress", "-mkfs-time", "0"], check=True)
new = tmp / appimage.name
with open(appimage, "rb") as a, open(new, "wb") as b:
    b.write(a.read(offset))
    with open(squash, "rb") as s: shutil.copyfileobj(s, b)
new.chmod(0o755)
print(f"{appimage.stat().st_size / 1e6:.1f} -> {new.stat().st_size / 1e6:.1f} MB")
new.replace(appimage)
shutil.rmtree(tmp)
