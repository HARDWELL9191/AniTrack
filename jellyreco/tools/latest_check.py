"""Is every part of JellyReco (Windows, Linux, iPhone) at its project's own latest stable release? Compared with the
projects' tags, never with what somebody else has packaged: ready-made builds can be months behind.
Every older part becomes a warning on the build. latest_check.py [--strict: exit 1 when something is older]"""
import json, pathlib, re, subprocess, sys, urllib.request

here = pathlib.Path(__file__).parent
linux = (here / "prepare_deps_linux.sh").read_text()
windows = (here / "prepare_deps.ps1").read_text()


def git(*args):
    return subprocess.run(["git", *args], capture_output=True, text=True, timeout=120)


def ios(path):   # the iPhone player's recipe, on its own branch
    git("fetch", "-q", "--depth", "1", "origin", "libmpv-build")
    return json.loads(git("show", f"FETCH_HEAD:{path}").stdout or "{}")


numbers = lambda v: tuple(int(x) for x in re.findall(r"\d+", v))
found = {}


def newest(repo, pattern):
    """The highest stable tag: (version, its names: the commit, and the tag object of a signed tag)."""
    if (repo, pattern) not in found:
        best = {}
        for line in git("ls-remote", "--tags", repo if "://" in repo else f"https://github.com/{repo}").stdout.splitlines():
            commit, tag = line.split("\trefs/tags/")
            m = re.fullmatch(pattern, tag.removesuffix("^{}"))
            if m: best.setdefault(m[1], set()).add(commit)
        top = max(best, key=numbers, default=None)
        found[repo, pattern] = (top, best.get(top, set()))
    return found[repo, pattern]


V = r"v?(\d+(?:\.\d+)+)"
WHERE = {
    "mpv": ("mpv-player/mpv", V), "ffmpeg": ("FFmpeg/FFmpeg", r"n(\d+(?:\.\d+)+)"), "libass": ("libass/libass", V), "libplacebo": ("haasn/libplacebo", V),
    "libharfbuzz": ("harfbuzz/harfbuzz", V), "libfreetype": ("freetype/freetype", r"VER-(\d+-\d+-\d+)"), "libfribidi": ("fribidi/fribidi", V),
    "libunibreak": ("adah1972/libunibreak", r"libunibreak_(\d+(?:_\d+)+)"), "libdav1d": ("videolan/dav1d", V), "libdovi": ("quietvoid/dovi_tool", r"libdovi-(\d+(?:\.\d+)+)"),
    "lcms2": ("mm2/Little-CMS", r"lcms(2\.\d+(?:\.\d+)?)"), "libshaderc": ("google/shaderc", V), "libbluray": ("https://code.videolan.org/videolan/libbluray.git", V),
    "nettle": ("gnutls/nettle", r"nettle_(\d+\.\d+(?:\.\d+)?)_release_\d+"), "gnutls": ("gnutls/gnutls", V), "moltenvk": ("KhronosGroup/MoltenVK", V),
    "zimg": ("sekrit-twc/zimg", r"release-(\d+(?:\.\d+)+)"), "rubberband": ("breakfastquay/rubberband", V), "libarchive": ("libarchive/libarchive", V),
    "libjpeg-turbo": ("libjpeg-turbo/libjpeg-turbo", V), "webkitgtk": ("WebKit/WebKit", r"webkitgtk-(\d+\.\d*[02468]\.\d+)"),   # (odd middle numbers are development releases)
    "mpvui": ("LePips/MPVUI", V),
}
parts = []      # where, name, what's in it (a version or a commit)
for name, variable in {"mpv": "MPV", "libplacebo": "PLACEBO", "libass": "LIBASS", "libunibreak": "UNIBREAK", "lcms2": "LCMS", "libshaderc": "SHADERC", "zimg": "ZIMG",
                       "rubberband": "RUBBERBAND", "libarchive": "LIBARCHIVE", "libjpeg-turbo": "JPEG"}.items():
    m = re.search(rf'^{variable}_COMMIT="(\w+)"', linux, re.M)
    if m: parts.append(("Linux", name, m[1]))
for name, variable in {"libbluray": "BLURAY_TAG", "webkitgtk": "WEBKIT_VERSION"}.items():
    m = re.search(rf'^{variable}="([\w.]+)"', linux, re.M)
    parts.append(("Linux", name, m[1] if m else "Ubuntu's"))
components, sources = ios("libmpv/components/components.json"), ios("libmpv/sources.json")
for script in components.get("scripts", {}).values():
    parts += [("iPhone", name, version) for name, version in script["makes"].items() if name in WHERE]
if sources: parts += [("iPhone", "mpv", sources["mpv"]["commit"]), ("iPhone", "ffmpeg", sources["ffmpeg"]["version"])]
recipe = git("show", "FETCH_HEAD:.github/workflows/libmpv-build.yml").stdout
if m := re.search(r'MPVUI_REF: "([\d.]+)"', recipe): parts.append(("iPhone", "mpvui", m[1]))
# MPVUI is in the app three times: how the library is built (above), the changes to mpv and FFmpeg, and the Swift code.
if "mpvui" in sources: parts.append(("iPhone, player changes", "mpvui", sources["mpvui"]["version"]))
ios_branch = "jellyfin" if "--strict" in sys.argv else "ios-preview"
git("fetch", "-q", "--depth", "1", "origin", ios_branch)
if m := re.search(r"MPVUI ([\d.]+) \(LePips", git("show", "FETCH_HEAD:Vendor/MPVUI/Package.swift").stdout): parts.append(("iPhone, player code", "mpvui", m[1]))
else: print("::warning::The iPhone app's MPVUI version couldn't be read")

old = []
ahead = re.search(r'^MPV_AHEAD_OF="([\d.]+)"', linux, re.M)
for where, name, have in parts:
    version, commit = newest(*WHERE[name])
    if where == "Linux" and name == "mpv" and ahead and version == ahead[1]:
        print("AHEAD", where, name, have[:10], f"(of {version}, on purpose: prepare_deps_linux.sh)"); continue
    if not version:
        print(f"::notice::{where}: {name}: its project didn't answer"); continue
    current = have in commit if re.fullmatch(r"[0-9a-f]{40}", have) else numbers(have) == numbers(version)
    # ("4.0" and "4.0.0" are the same release.)
    if not current and not re.fullmatch(r"[0-9a-f]{40}", have):
        a, b = numbers(have), numbers(version); n = max(len(a), len(b)); current = a + (0,) * (n - len(a)) >= b + (0,) * (n - len(b))
    print("ok  " if current else "OLD ", where, name, have[:10], "" if current else f"-> {version}")
    if not current: old.append(f"{where}: {name} {have[:10]} -> {version}")

# The AI files come from PyPI, on Windows and Linux.
for name, variables in {"onnxruntime": ("ORT_VERSION", "OrtVersion"), "onnxruntime-ep-webgpu": ("WEBGPU_EP_VERSION", "WebGpuVersion"),
                        "onnxruntime-ep-openvino": ("OPENVINO_EP_VERSION", "OpenVinoVersion"), "onnxruntime-qnn": (None, "QnnVersion")}.items():
    try: version = json.load(urllib.request.urlopen(f"https://pypi.org/pypi/{name}/json", timeout=30))["info"]["version"]
    except OSError as e: print(f"::notice::{name}: {e}"); continue
    for where, text, variable in (("Linux", linux, variables[0]), ("Windows", windows, variables[1])):
        if variable and (m := re.search(rf'^\$?{variable}\s*=\s*"([\d.]+)"', text, re.M)):
            print("ok  " if m[1] == version else "OLD ", where, name, m[1], "" if m[1] == version else f"-> {version}")
            if m[1] != version: old.append(f"{where}: {name} {m[1]} -> {version}")

# The app's own packages: every crate and npm package it names, and the copies in vendor/.
STAYS = {   # why something is older on purpose; it's printed on every build, and goes when the reason does
    "windows-core": "the types webview2-com (Tauri's window on Windows) hands out come from this version",
}
app = here.parent


def crate(name):
    """Its newest stable version, from crates.io's index."""
    n = name.lower()
    folder = {1: "1", 2: "2", 3: f"3/{n[:1]}"}.get(len(n), f"{n[:2]}/{n[2:4]}")
    lines = urllib.request.urlopen(f"https://index.crates.io/{folder}/{n}", timeout=30).read().decode().splitlines()
    known = [x["vers"].split("+")[0] for x in map(json.loads, lines) if not x["yanked"]]
    # (Some have never had a stable release: then the newest of all.)
    return max([v for v in known if "-" not in v] or known, key=numbers)


import tomllib
toml = tomllib.loads((app / "src-tauri/Cargo.toml").read_text())
lock = {}
for x in tomllib.loads((app / "src-tauri/Cargo.lock").read_text())["package"]: lock.setdefault(x["name"], []).append(x["version"])
tables = [toml, *toml.get("target", {}).values()]
crates = {d.get("package", n) if isinstance(d, dict) else n for t in tables for k in ("dependencies", "build-dependencies", "dev-dependencies") for n, d in t.get(k, {}).items()}
crates |= {x.name for x in (app / "src-tauri/vendor").iterdir() if x.is_dir()}
for name in sorted(crates):
    try: version = crate(name)
    except OSError as e: print(f"::notice::{name}: {e}"); continue
    have = max(lock[name], key=numbers).split("+")[0]
    stays = have != version and STAYS.get(name)
    print("ok  " if have == version else "STAY" if stays else "OLD ", "PC", name, have, "" if have == version else f"-> {version}" + (f" ({stays})" if stays else ""))
    if have != version and not stays: old.append(f"PC: {name} {have} -> {version}")
for name, x in json.loads(subprocess.run(["npm", "outdated", "--json"], capture_output=True, text=True, cwd=app).stdout or "{}").items():
    # (Before npm ci, npm doesn't know what's installed: package-lock.json does.)
    have = json.loads((app / "package-lock.json").read_text())["packages"][f"node_modules/{name}"]["version"]
    if have != x["latest"]: old.append(f"PC: {name} {have} -> {x['latest']}")

# The Linux base: everything under the window and the player (linux_base.lock). Some of it is only there for the build.
if (here / "linux_base.lock").exists():
    sys.path.insert(0, str(here))
    import linux_base
    BUILD_ONLY = {"openssl", "tk", "python"}
    for name, have, version in linux_base.outdated():
        if name not in BUILD_ONLY: old.append(f"Linux base: {name} {have} -> {version}")
    print(len(linux_base.locked()), "packages in the Linux base")

    # What's built from source over it (linux_extra.json), against each project.
    extra = json.loads((here / "linux_extra.json").read_text())["parts"]
    for p in extra:
        tag = p.get("tag", "")
        if "git" in p:
            pattern = re.sub(r"\{v\}", lambda _: r"(\d+(?:[.-]\d+)+)", tag)
            tags = git("ls-remote", "--tags", f"https://github.com/{p['git']}").stdout
            versions = [m[1] for line in tags.splitlines() if (m := re.fullmatch(pattern, line.split("refs/tags/")[1].removesuffix("^{}")))]
        elif "check" in p:   # the project's download page
            try: page = urllib.request.urlopen(p["check"], timeout=60).read().decode(errors="replace")
            except OSError as e: print(f"::notice::Linux base: {p['name']}: {e}"); continue
            versions = re.findall(rf"{re.escape(p['url'][0].rsplit('/', 1)[1].split(p['version'])[0])}(\d+(?:\.\d+)+)\.tar", page)
        else: print(f"::notice::Linux base: {p['name']} {p['version']}: checked by hand"); continue
        if "below" in p: versions = [v for v in versions if numbers(v) < numbers(p["below"])]
        if p.get("even"): versions = [v for v in versions if numbers(v)[1] % 2 == 0]
        # (….90 and up are GNOME's previews of the next version.)
        versions = [v for v in versions if not any(90 <= n < 100 for n in numbers(v)[2:3])]
        version = max(versions, key=numbers, default=p["version"])
        ok = numbers(version) <= numbers(p["version"])
        print("ok  " if ok else "OLD ", "Linux base, from source:", p["name"], p["version"], "" if ok else f"-> {version}")
        if not ok: old.append(f"Linux base: {p['name']} {p['version']} -> {version}")

    # conda-forge itself can be behind: compared with what Homebrew has, another set of maintainers.
    ELSEWHERE = {"libglib": "glib", "gtk3": "gtk+3", "libsqlite": "sqlite", "lcms2": "little-cms2", "libwebp-base": "webp", "epoxy": "libepoxy", "libvulkan-loader": "vulkan-loader",
                 "liblzma": "xz", "libopus": "opus", "libjpeg-turbo": "jpeg-turbo", "pulseaudio-client": "pulseaudio", "harfbuzz": "harfbuzz", "cairo": "cairo", "libsoup": "libsoup",
                 "libxslt": "libxslt", "libxml2-16": "libxml2", "gdk-pixbuf": "gdk-pixbuf", "pcre2": "pcre2", "zstd": "zstd", "lz4-c": "lz4", "libtiff": "libtiff", "libpng": "libpng",
                 "libgcrypt-lib": "libgcrypt", "enchant": "enchant", "libseccomp": "libseccomp", "libxkbcommon": "libxkbcommon", "wayland": "wayland", "pixman": "pixman", "fribidi": "fribidi",
                 "fontconfig": "fontconfig", "libsndfile": "libsndfile", "libflac": "flac", "libva": "libva", "libidn2": "libidn2", "gmp": "gmp", "libtasn1": "libtasn1", "libexpat": "expat"}
    done = {p["name"] for p in extra}
    for name, have in (linux_base.split(u) for u in linux_base.locked()):
        f = ELSEWHERE.get(name)
        if not f or name in done or f in done: continue
        try: text = urllib.request.urlopen(f"https://raw.githubusercontent.com/Homebrew/homebrew-core/HEAD/Formula/{'lib' if f.startswith('lib') else f[0]}/{f}.rb", timeout=30).read().decode()
        except OSError: print(f"::notice::Linux base: {name}: not compared"); continue
        url = re.search(r'^  url "([^"]+)"(?:,\s+tag:\s+"([^"]+)")?', text, re.M)
        m = re.search(r'^  version "([\d.]+)"', text, re.M) or re.search(r"(\d+(?:[._]\d+)+)", (url[2] or url[1].rsplit("/", 1)[1]) if url else "")
        if m and numbers(m[1]) > numbers(have) and len(numbers(m[1])) == len(numbers(have)): old.append(f"Linux base: {name} {have} -> {m[1]}")

# Known security holes in any crate (all of Cargo.lock) or npm package, from osv.dev.
ask = [("crates.io", n, v) for n, vs in lock.items() for v in vs]
ask += [("npm", k.rsplit("node_modules/", 1)[1], x["version"]) for k, x in json.loads((app / "package-lock.json").read_text())["packages"].items() if "node_modules/" in k and "version" in x]
holes = 0
try:
    for i in range(0, len(ask), 500):
        body = json.dumps({"queries": [{"package": {"ecosystem": e, "name": n}, "version": v} for e, n, v in ask[i:i + 500]]}).encode()
        answer = json.load(urllib.request.urlopen(urllib.request.Request("https://api.osv.dev/v1/querybatch", body, {"Content-Type": "application/json"}), timeout=60))
        for (e, n, v), r in zip(ask[i:], answer["results"]):
            for hole in r.get("vulns", []):
                holes += 1; old.append(f"Security: {n} {v}: https://osv.dev/{hole['id']}")
    print(f"{len(ask)} packages checked for known security holes: {holes} found")
except OSError as e: print(f"::warning::Security holes couldn't be checked: {e}")
for x in old: print(f"::warning::Outdated: {x}")
print(f"{len(parts)} parts checked, {len(old)} outdated")
sys.exit(1 if old and "--strict" in sys.argv else 0)
