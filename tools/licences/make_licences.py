"""make_licences.py <checkout of the PC app's branch> <checkout of libmpv-build>: JellyReco/Licences.json (Settings > About > Licences)
and tools/licences/found.json (where the source of the LGPL parts is). Run it when the player library changes; the
texts and the list are the PC app's (jellyreco/tools/licences), the versions the library's own (libmpv/)."""
import json, pathlib, re, sys

here = pathlib.Path(__file__).resolve().parent
pc, lib = pathlib.Path(sys.argv[1]) / "jellyreco/tools/licences", pathlib.Path(sys.argv[2]) / "libmpv"
sources, components = json.loads((lib / "sources.json").read_text()), json.loads((lib / "components/components.json").read_text())
made = {k: v for s in components["scripts"].values() for k, v in s["makes"].items()}
VERSION = {"mpv": sources["mpv"]["version"], "FFmpeg": sources["ffmpeg"]["version"], "MPVUI": sources["mpvui"]["version"], "libass": made["libass"], "libplacebo": made["libplacebo"], "libbluray": made["libbluray"],
           "dav1d": made["libdav1d"], "libdovi": made["libdovi"], "FreeType": made["libfreetype"], "FriBidi": made["libfribidi"], "HarfBuzz": made["libharfbuzz"], "libunibreak": made["libunibreak"],
           "Little CMS": made["lcms2"], "shaderc": made["libshaderc"], "Nettle": made["nettle"], "GMP": made["gmp"], "MoltenVK": "1.4.2",
           "GnuTLS": "3.8.14", "libtasn1": "4.21.0", "uchardet": "0.0.8"}   # (the last four: MPVUI's Inputs.lock.json)
slug = lambda n: re.sub(r"[^a-z0-9]+", "-", n.lower()).strip("-")
parts, texts = [], []
for name, licence, url, _, where in json.loads((pc / "native.json").read_text())["parts"]:
    if "i" not in where: continue
    text = (pc / "texts" / f"{slug(name)}.txt").read_text().strip("\n")
    if text not in texts: texts.append(text)
    parts.append({"name": name, "version": VERSION.get(name, ""), "licence": licence, "url": url, "text": texts.index(text)})
(here.parents[1] / "JellyReco/Licences.json").write_text(json.dumps({"parts": parts, "texts": texts}, ensure_ascii=False, indent=0) + "\n")
mpv, ffmpeg = sources["mpv"]["commit"], sources["ffmpeg"]["commit"]
repo = "https://github.com/HARDWELL9191/AniTrack/tree/libmpv-build/libmpv"
links = {"mpv": f"https://github.com/mpv-player/mpv/tree/{mpv}", "FFmpeg": f"https://github.com/FFmpeg/FFmpeg/tree/{ffmpeg}",
         "Changes made to mpv and FFmpeg, and how the library is built": repo,
         f"MPVUI {VERSION['MPVUI']} (its recipe)": f"https://github.com/LePips/MPVUI/tree/{VERSION['MPVUI']}",
         f"libplacebo {made['libplacebo']}": f"https://github.com/haasn/libplacebo/tree/v{made['libplacebo']}", f"libbluray {made['libbluray']} (with libudfread)": f"https://code.videolan.org/videolan/libbluray/-/tree/{made['libbluray']}",
         f"FriBidi {made['libfribidi']}": f"https://github.com/fribidi/fribidi/tree/v{made['libfribidi']}", f"Nettle {made['nettle']}": "https://github.com/gnutls/nettle/tree/nettle_4.0_release_20260205",
         f"GMP {made['gmp']}": f"https://ftp.gnu.org/gnu/gmp/gmp-{made['gmp']}.tar.xz", "GnuTLS 3.8.14": "https://www.gnupg.org/ftp/gcrypt/gnutls/v3.8/gnutls-3.8.14.tar.xz", "libtasn1 4.21.0": "https://ftp.gnu.org/gnu/libtasn1/libtasn1-4.21.0.tar.gz",
         "uchardet 0.0.8": "https://www.freedesktop.org/software/uchardet/releases/uchardet-0.0.8.tar.xz"}
(here / "found.json").write_text(json.dumps({"target": "iPhone", "mpv": mpv, "ffmpeg": ffmpeg, "links": links}, indent=1) + "\n")
print(len(parts), "parts,", len(texts), "texts")
