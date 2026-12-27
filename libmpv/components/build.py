"""Builds the player's libraries (components.json) for iPhone and the simulator with mpvkit's scripts.
build.py <group> <work folder> <output folder>
Every library ends up in the output as mpvkit publishes it: <id>-all.zip and <Name>.xcframework.zip."""
import hashlib, json, pathlib, shutil, subprocess, sys, tarfile, time, urllib.request, zipfile

group, work, out = sys.argv[1], pathlib.Path(sys.argv[2]).resolve(), pathlib.Path(sys.argv[3]).resolve()
want = json.loads((pathlib.Path(__file__).parent / "components.json").read_text())
work.mkdir(parents=True, exist_ok=True); out.mkdir(parents=True, exist_ok=True)
run = lambda *a, cwd=None: subprocess.run(a, cwd=cwd, check=True)


def download(src):
    """The file, checked against its sha256. GitHub's file server has moments without an answer."""
    for attempt in range(5):
        try:
            data = urllib.request.urlopen(urllib.request.Request(src["url"], headers={"User-Agent": "curl/8"}), timeout=120).read()
            break
        except OSError as e:
            print(f"{src['url']}: {e}", flush=True)
            if attempt == 4: raise
            time.sleep(15 * (attempt + 1))
    got = hashlib.sha256(data).hexdigest()
    if got != src["sha256"]: raise SystemExit(f"{src['url']}: sha256 {got}")
    return data


failed, stamps = [], {}
xcode = subprocess.run(["xcodebuild", "-version"], capture_output=True, text=True).stdout
print(xcode, flush=True)
for name in want["groups"][group]:
    c = want["scripts"][name]
    folder = work / c["repo"]
    # Kept from an earlier run (the workflow's cache) while neither it nor what it's built with changed.
    stamps[name] = hashlib.sha256(json.dumps([c, want["buildShared"], xcode, [stamps.get(n) for n in stamps]]).encode()).hexdigest()
    stamp = out / f"{name}.built"
    if stamp.exists() and stamp.read_text() == stamps[name] and all((out / f"{lib}-all.zip").exists() for lib in c["makes"]):
        print(f"{name}: kept from an earlier build", flush=True)
        continue
    print(f"::group::{name}: {c['makes']}", flush=True)
    try:
        run("git", "clone", "-q", f"https://github.com/mpvkit/{c['repo']}", str(folder))
        run("git", "checkout", "-q", c["commit"], cwd=folder)
        script = folder / "Sources/BuildScripts/XCFrameworkBuild/main.swift"
        text = script.read_text()
        for old, new in c["set"].items():
            if old not in text: raise SystemExit(f"{name}: not in the script any more: {old!r}")
            text = text.replace(old, new)
        script.write_text(text)
        package = folder / "Sources/BuildScripts/Package.swift"
        package.write_text(package.read_text().replace('branch: "main"', f'revision: "{want["buildShared"]}"'))
        dist = folder / "dist"; dist.mkdir(exist_ok=True)
        for lib, place in c.get("needs", {}).items():      # what we just built, where the script would download it
            (dist / place).mkdir()
            shutil.copy(out / f"{lib}-all.zip", dist / place / f"{lib}.zip")
            run("/usr/bin/unzip", "-qo", f"{lib}.zip", cwd=dist / place)
        for place, src in c.get("zips", {}).items():       # ready-made ones the script would download
            (dist / place).parent.mkdir()
            (dist / place).write_bytes(download(src))
            run("/usr/bin/unzip", "-qo", pathlib.Path(place).name, cwd=(dist / place).parent)
        for place, src in c.get("source", {}).items():     # sources without a Git tag
            (dist / "src.tar").write_bytes(download(src))
            with tarfile.open(dist / "src.tar") as t: t.extractall(dist, filter="data")
            assert (dist / place / "configure").exists()
        run("make", "build", "platform=ios", "version=0.0.0", cwd=folder)
        for lib in c["makes"]:
            all_zip = dist / "release" / f"{lib}-all.zip"
            with zipfile.ZipFile(all_zip) as z:
                names = z.namelist()
                for part in ("lib/ios/thin/arm64/lib/", "lib/isimulator/thin/arm64/lib/", "lib/isimulator/thin/x86_64/lib/"):
                    assert any(n.startswith(part) and n.endswith(".a") for n in names), f"{lib}: nothing in {part}"
            shutil.copy(all_zip, out)
        for z in (dist / "release").glob("*.xcframework.zip"): shutil.copy(z, out)
        stamp.write_text(stamps[name])
        print("::endgroup::", flush=True)
        print(f"::notice::Built {', '.join(f'{k} {v}' for k, v in c['makes'].items())}", flush=True)
    except (Exception, SystemExit) as e:
        print("::endgroup::", flush=True)
        print(f"::error::{name}: {e}", flush=True)
        failed.append(name)
    shutil.rmtree(folder, ignore_errors=True) if name not in failed else None
print("\n".join(f"{p.name} {p.stat().st_size // 1024} KB" for p in sorted(out.iterdir())))
sys.exit(1 if failed else 0)
