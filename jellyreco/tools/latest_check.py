"""Is every part of JellyReco (Windows, Linux, iPhone) at its project's own latest stable release? Compared with the
projects' tags, never with what somebody else has packaged: ready-made builds can be months behind.
Every older part becomes a warning on the build. latest_check.py [--strict: exit 1 when something is older]"""
import json, pathlib, re, subprocess, sys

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

old = []
for where, name, have in parts:
    version, commit = newest(*WHERE[name])
    if not version:
        print(f"::notice::{where}: {name}: its project didn't answer"); continue
    current = have in commit if re.fullmatch(r"[0-9a-f]{40}", have) else numbers(have) == numbers(version)
    # ("4.0" and "4.0.0" are the same release.)
    if not current and not re.fullmatch(r"[0-9a-f]{40}", have):
        a, b = numbers(have), numbers(version); n = max(len(a), len(b)); current = a + (0,) * (n - len(a)) >= b + (0,) * (n - len(b))
    print("ok  " if current else "OLD ", where, name, have[:10], "" if current else f"-> {version}")
    if not current: old.append(f"{where}: {name} {have[:10]} -> {version}")

# The AI files come from PyPI, on Windows and Linux.
import urllib.request
for name, variables in {"onnxruntime": ("ORT_VERSION", "OrtVersion"), "onnxruntime-ep-webgpu": ("WEBGPU_EP_VERSION", "WebGpuVersion"),
                        "onnxruntime-ep-openvino": ("OPENVINO_EP_VERSION", "OpenVinoVersion"), "onnxruntime-qnn": (None, "QnnVersion")}.items():
    try: version = json.load(urllib.request.urlopen(f"https://pypi.org/pypi/{name}/json", timeout=30))["info"]["version"]
    except OSError as e: print(f"::notice::{name}: {e}"); continue
    for where, text, variable in (("Linux", linux, variables[0]), ("Windows", windows, variables[1])):
        if variable and (m := re.search(rf'^\$?{variable}\s*=\s*"([\d.]+)"', text, re.M)):
            print("ok  " if m[1] == version else "OLD ", where, name, m[1], "" if m[1] == version else f"-> {version}")
            if m[1] != version: old.append(f"{where}: {name} {m[1]} -> {version}")
for x in old: print(f"::warning::Outdated: {x}")
print(f"{len(parts)} parts checked, {len(old)} outdated")
sys.exit(1 if old and "--strict" in sys.argv else 0)
