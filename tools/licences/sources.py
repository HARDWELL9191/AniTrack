"""Where the source of everything LGPL or MPL in a release is, as used there (branch third-party-sources).
  sources.py found <windows-x64|windows-arm64|linux> <player library> <parts.json> <out.json> [<text with FFmpeg's version>]
  sources.py page <title> <file name> <folder> <found.json...>    writes <file name>.md there, and mpv's and FFmpeg's own source files
mpv and FFmpeg say themselves which commit they are. The libraries built into the Windows player are its maker's newest
of that day: the last commit before the build."""
import datetime, json, os, pathlib, re, sys, time, urllib.parse, urllib.request

here = pathlib.Path(__file__).resolve().parent
COPYLEFT = re.compile(r"LGPL|MPL|EPL|CDDL", re.I)
MPV, FFMPEG = "mpv-player/mpv", "FFmpeg/FFmpeg"
IN_WINDOWS = {   # (native.json's name: where its maker takes it from)
    "libplacebo": "haasn/libplacebo", "libbluray": "code.videolan.org videolan/libbluray", "libudfread": "code.videolan.org videolan/libudfread", "FriBidi": "fribidi/fribidi",
    "uchardet": "gitlab.freedesktop.org uchardet/uchardet", "LAME": "gitlab.com shinchiro/lame", "SoX Resampler": "gitlab.com shinchiro/soxr", "OpenAL Soft": "kcat/openal-soft",
    "libssh": "gitlab.com libssh/libssh-mirror", "VapourSynth": "vapoursynth/vapoursynth", "subrandr": "afishhh/subrandr",
    "GMP": "https://ftp.gnu.org/gnu/gmp/gmp-6.3.0.tar.xz", "libiconv": "https://ftp.gnu.org/pub/gnu/libiconv/",
}


def get(url, tries=4):
    headers = {"User-Agent": "jellyreco-build"}
    if "api.github.com" in url and os.environ.get("GITHUB_TOKEN"): headers["Authorization"] = f"Bearer {os.environ['GITHUB_TOKEN']}"
    for i in range(tries):
        try: return urllib.request.urlopen(urllib.request.Request(url, headers=headers), timeout=180).read()
        except OSError as e:
            if i == tries - 1: raise
            print(f"{url}: {e}"); time.sleep(10 * (i + 1))


def at(where, day):
    """A link to a project's source on that day."""
    if where.startswith("https:"): return where
    host, _, repo = where.rpartition(" ")
    if not host:
        c = json.loads(get(f"https://api.github.com/repos/{repo}/commits?per_page=1&until={day}"))[0]["sha"]
        return f"https://github.com/{repo}/tree/{c}"
    c = json.loads(get(f"https://{host}/api/v4/projects/{urllib.parse.quote(repo, safe='')}/repository/commits?per_page=1&until={day}"))[0]["id"]
    return f"https://{host}/{repo}/-/tree/{c}"


def found(target, library, parts, out, version=None):
    data = pathlib.Path(library).read_bytes()
    text = pathlib.Path(version).read_bytes() if version else data
    mpv = re.search(rb"mpv v?0\.\d+\.\d+(?:-\d+-g([0-9a-f]{7,}))?", data)
    ffmpeg = re.search(rb"(?:N-\d+|n\d+\.\d+(?:\.\d+)?-\d+)-g([0-9a-f]{7,})", text)
    if not ffmpeg: sys.exit("::error::FFmpeg doesn't say which commit it is")
    commit = os.environ.get("MPV_COMMIT") or (mpv and mpv[1] and mpv[1].decode())
    if not commit: sys.exit("::error::mpv doesn't say which commit it is")
    now = datetime.datetime.now(datetime.timezone.utc)
    m = re.search(r"(\d{4})(\d\d)(\d\d)", os.environ.get("PLAYER_BUILD", ""))
    day = f"{m[1]}-{m[2]}-{m[3]}T23:59:59Z" if m else now.strftime("%Y-%m-%dT%H:%M:%SZ")
    links = {"mpv": f"https://github.com/{MPV}/tree/{commit}", "FFmpeg": f"https://github.com/{FFMPEG}/tree/{ffmpeg[1].decode()}"}
    listed = [p for p in json.loads(pathlib.Path(parts).read_text(encoding="utf-8"))["parts"] if COPYLEFT.search(p["l"])]
    if target == "linux":
        recipe = at("BtbN/FFmpeg-Builds", day)
        links["The libraries built into FFmpeg: the exact commit of each is in scripts.d"] = recipe
        built = (here.parent / "prepare_deps_linux.sh").read_text()
        links["libplacebo"] = f"https://github.com/haasn/libplacebo/tree/{re.search(r'PLACEBO_COMMIT=.(\w+)', built)[1]}"
        links["libbluray"] = f"https://code.videolan.org/videolan/libbluray/-/tree/{re.search(r'BLURAY_TAG=.([\w.]+)', built)[1]}"
        v = re.search(r'WEBKIT_VERSION=.([\w.]+)', built)[1]
        links["WebKitGTK"] = f"https://webkitgtk.org/releases/webkitgtk-{v}.tar.xz"
    else:
        links["How the player library is built (the LGPL build)"] = at("zhongfly/mpv-winbuild", day)
        links["Its recipes"] = at("shinchiro/mpv-winbuild-cmake", day)
        for name, where in IN_WINDOWS.items(): links[name] = at(where, day)
    for p in listed:
        if p["g"] in ("system", "app"): links[f"{p['n']} {p['v']}"] = p.get("s") or (f"https://crates.io/api/v1/crates/{p['n']}/{p['v']}/download" if p["g"] == "app" else p["u"])
    json.dump({"target": target, "mpv": commit, "ffmpeg": ffmpeg[1].decode(), "links": links}, open(out, "w"), indent=1)
    print(f"::notice::{target}: mpv {commit[:10]}, FFmpeg {ffmpeg[1].decode()[:10]}, {len(links)} sources")


def page(title, name, folder, *files):
    folder = pathlib.Path(folder); folder.mkdir(parents=True, exist_ok=True)
    lines, wanted = [f"# {title}", "", "The parts under the LGPL or MPL, exactly as used in this version. mpv's and FFmpeg's are kept here too.", ""], {}
    for f in files:
        d = json.load(open(f))
        for repo, commit in ((MPV, d["mpv"]), (FFMPEG, d["ffmpeg"])): wanted[f"{repo.split('/')[1].lower()}-{commit[:10]}.tar.gz"] = (repo, commit)
        lines += [f"## {d['target']}", ""] + [f"- {n}: <{u}>" + (f" ([copy]({k.lower()}-{d[k.lower()][:10]}.tar.gz))" if (k := n) in ("mpv", "FFmpeg") else "") for n, u in d["links"].items()] + [""]
    for file, (repo, commit) in wanted.items():
        if (folder / file).exists(): continue
        data = get(f"https://codeload.github.com/{repo}/tar.gz/{commit}")
        if len(data) < 1_000_000: sys.exit(f"::error::{file}: only {len(data)} bytes")
        (folder / file).write_bytes(data)
    (folder / f"{name}.md").write_text("\n".join(lines), encoding="utf-8")
    print(f"::notice::{name}.md: " + ", ".join(wanted))


if __name__ == "__main__": {"found": found, "page": page}[sys.argv[1]](*sys.argv[2:])
