"""Builds the player's libraries (components.json) for iPhone and the simulator with mpvkit's scripts.
build.py <group> <work folder> <output folder>
Every library ends up in the output as mpvkit publishes it: <id>-all.zip and <Name>.xcframework.zip."""
import hashlib, json, pathlib, shutil, subprocess, sys, tarfile, urllib.request, zipfile

group, work, out = sys.argv[1], pathlib.Path(sys.argv[2]).resolve(), pathlib.Path(sys.argv[3]).resolve()
want = json.loads((pathlib.Path(__file__).parent / "components.json").read_text())
work.mkdir(parents=True, exist_ok=True); out.mkdir(parents=True, exist_ok=True)
run = lambda *a, cwd=None: subprocess.run(a, cwd=cwd, check=True)
failed = []
for name in want["groups"][group]:
    c = want["scripts"][name]
    folder = work / c["repo"]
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
        for place, src in c.get("source", {}).items():     # sources without a Git tag
            data = urllib.request.urlopen(urllib.request.Request(src["url"], headers={"User-Agent": "curl/8"}), timeout=120).read()
            got = hashlib.sha256(data).hexdigest()
            if got != src["sha256"]: raise SystemExit(f"{src['url']}: sha256 {got}")
            (dist / "src.tar").write_bytes(data)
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
        print("::endgroup::", flush=True)
        print(f"::notice::Built {', '.join(f'{k} {v}' for k, v in c['makes'].items())}", flush=True)
    except (Exception, SystemExit) as e:
        print("::endgroup::", flush=True)
        print(f"::error::{name}: {e}", flush=True)
        failed.append(name)
    shutil.rmtree(folder, ignore_errors=True) if name not in failed else None
print("\n".join(f"{p.name} {p.stat().st_size // 1024} KB" for p in sorted(out.iterdir())))
sys.exit(1 if failed else 0)
