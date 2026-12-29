"""Points an MPVUI checkout's input lock at JellyReco's mpv / FFmpeg versions (libmpv/sources.json) and
patches (libmpv/patches/<source>, in file-name order: MPVUI's Apple patches moved to these versions,
then JellyReco's own, 01xx), and its libraries at the ones built here (libmpv/components). Android's
patches stay in the lock as they are; it isn't built here.
use_sources.py <MPVUI checkout> <folder with the built components>"""
import hashlib, json, pathlib, shutil, sys

here, root, built = pathlib.Path(__file__).parent, pathlib.Path(sys.argv[1]), pathlib.Path(sys.argv[2])
want = json.loads((here / "sources.json").read_text())
lock_path = root / "Build/Inputs.lock.json"
lock = json.loads(lock_path.read_text())
for source in lock["sources"]:
    source.update(want[source["id"]])
    folder = root / "Build/Patches" / source["id"]
    android = [p for p in source["patches"] if p["platforms"] == ["android"]]
    ours = []
    for src in sorted((here / "patches" / source["id"]).glob("*.patch")):
        dest = folder / f"jr-{src.name}"
        shutil.copyfile(src, dest)
        ours.append({"id": f"jr-{src.stem}", "path": str(dest.relative_to(root)), "platforms": ["apple"],
                     "sha256": hashlib.sha256(dest.read_bytes()).hexdigest()})
    source["patches"] = ours + android
    listed = {root / p["path"] for p in source["patches"]}
    for old in folder.glob("*.patch"):   # the build refuses patches that aren't in its list
        if old not in listed:
            old.unlink()
    print(source["id"], source["version"], source["commit"][:10], len(ours), "patches")
components = json.loads((here / "components/components.json").read_text())
versions = {k: v for c in components["scripts"].values() for k, v in c["makes"].items()}


def locked(name):
    """The build only takes https addresses with a checksum, and looks for that checksum among its
    downloads first: the file is put there, so the address (where it was built) is never opened."""
    data = (built / name).read_bytes()
    sha = hashlib.sha256(data).hexdigest()
    place = root / ".build/mpvbuild/downloads" / sha / sha
    place.mkdir(parents=True, exist_ok=True)
    (root / ".build/mpvbuild/.mpvbuild-owner").write_text("MPVBuild native store v1\n")   # (else it refuses the folder)
    (place / "archive.zip").write_bytes(data)
    return {"url": f"https://github.com/HARDWELL9191/AniTrack/blob/libmpv-build/libmpv/components/{name}", "sha256": sha}


dependencies = lock["apple"]["dependencies"]
for id in components["drop"]:
    assert any(d["id"] == id for d in dependencies), id
    print(id, "left out:", components["drop"][id])
lock["apple"]["dependencies"] = dependencies = [d for d in dependencies if d["id"] not in components["drop"]]
unused = set(versions)
for dep in dependencies:
    if dep["id"] in versions:
        unused.discard(dep["id"])
        print(dep["id"], dep["version"], "->", versions[dep["id"]])
        dep.update(version=versions[dep["id"]], slices=["ios", "isimulator"], **locked(f"{dep['id']}-all.zip"))
        for r in dep["runtime"]:
            r.update(locked(f"{r['framework']}.xcframework.zip"))
    else:
        print(dep["id"], dep["version"], "(as MPVUI has it)")
assert not unused, unused
# FFmpeg without what's left out, and both without their GPL parts: that makes the library LGPL
# (version 3 or later, for GMP and Nettle). Upstream's own switches. It takes away FFmpeg's delogo filter
# (never used) and, in mpv, nothing an iPhone has.
code = root / "Build/Sources/MPVBuildCore"


def change(file, *changes):
    text = (code / file).read_text()
    for old, new in changes:
        assert text.count(old) == 1, (file, old)
        text = text.replace(old, new)
    (code / file).write_text(text)


change("Recipes/NativeRecipe.swift", ('''            "libuavs3d",
            "libsmbclient"
''', '''            "libuavs3d"
'''), ('''            "--enable-protocol=libsmbclient",
''', ""), ('''            "--enable-gpl",
''', ""))
change("Recipes/FFmpegFlags.swift", ('''        "--enable-filter=delogo",
''', ""))
change("Recipes/MPVRecipe.swift", ('"-Dgpl=true"', '"-Dgpl=false"'))
change("Model.swift", ("apple.features.gpl &&", "!apple.features.gpl &&"))
lock["apple"]["features"]["gpl"] = False
lock["apple"]["toolchain"].update(want["toolchain"])   # the Xcode on GitHub's image
lock_path.write_text(json.dumps(lock, indent=2) + "\n")
