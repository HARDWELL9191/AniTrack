"""Points an MPVUI checkout's input lock at JellyReco's mpv / FFmpeg versions (libmpv/sources.json) and
patches (libmpv/patches/<source>, in file-name order: MPVUI's Apple patches moved to these versions,
then JellyReco's own, 01xx). Android's patches stay in the lock as they are; it isn't built here."""
import hashlib, json, pathlib, shutil, sys

here, root = pathlib.Path(__file__).parent, pathlib.Path(sys.argv[1])
want = json.loads((here / "sources.json").read_text())
lock_path = root / "Build/Inputs.lock.json"
lock = json.loads(lock_path.read_text())
for source in lock["sources"]:
    source.update(want[source["id"]])
    folder = root / "Build/Patches" / source["id"]
    android = [dict(p, platforms=["android"]) for p in source["patches"] if "android" in p["platforms"]]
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
for dep in lock["apple"]["dependencies"]:
    new = want["dependencies"].get(dep["id"])
    if new:
        old = dep["version"]
        dep.update(version=new["version"], url=f"{new['base']}/{dep['url'].rsplit('/', 1)[1]}", sha256=new["sha256"])
        for r in dep["runtime"]:
            r.update(url=f"{new['base']}/{r['url'].rsplit('/', 1)[1]}", sha256=new["runtime"][r["framework"]])
        print(dep["id"], old, "->", new["version"])
lock["apple"]["toolchain"].update(want["toolchain"])   # the Xcode on GitHub's image
lock_path.write_text(json.dumps(lock, indent=2) + "\n")
