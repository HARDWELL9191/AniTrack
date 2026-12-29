"""make_licences.py <windows-x64|windows-arm64|linux> <out folder> [--base <Linux base>] [--pkgs <micromamba's pkgs folder>] [--extra <linux_extra.py's folder>]
Everything the app ships that others made, with its licence text: parts.json (Settings > About > Licences and credits)
and THIRD-PARTY-NOTICES.txt (the same to read, next to the app). Stops when a part is GPL-only or has no text."""
import glob, json, os, pathlib, re, subprocess, sys

here = pathlib.Path(__file__).resolve().parent
app = here.parents[1]
target, out = sys.argv[1], pathlib.Path(sys.argv[2])
option = lambda name: sys.argv[sys.argv.index(name) + 1] if name in sys.argv else None
sys.path[:0] = [str(here), str(here.parent)]
from licence_files import gpl_only, write
LICENCE_FILE = re.compile(r"^(licen[cs]e|copying|copyright|notice|unlicense)", re.I)
texts, parts, owned = [], [], {}


def slug(name):
    return re.sub(r"[^a-z0-9]+", "-", name.lower()).strip("-")


def add(group, name, version, licence, url, bodies, base=None, source=None):
    numbers = []
    for body in bodies:
        body = body.replace("\r\n", "\n").strip("\n")
        if not body.strip(): continue
        if body not in texts: texts.append(body)
        if texts.index(body) not in numbers: numbers.append(texts.index(body))
    if not numbers: sys.exit(f"::error::{name}: no licence text")
    parts.append({"g": group, "n": name, "v": version, "l": licence, "u": url, "t": numbers, **({"b": base} if base else {}), **({"s": source} if source else {})})


# 1. In the player and the AI (native.json).
where = "l" if target == "linux" else "w"
ffmpeg = json.loads((here / "native.json").read_text())["parts"]
for name, licence, url, _, platforms in ffmpeg:
    if where in platforms: add("player" if name not in ("ONNX Runtime", "ONNX Runtime WebGPU plugin", "OpenVINO", "oneTBB", "hwloc", "ocl-icd (OpenCL loader)", "DirectX Shader Compiler") and not name.startswith("BGE") else "ai",
                               name, "", licence, url, [(here / "texts" / f"{slug(name)}.txt").read_text()])
if target == "windows-arm64":
    parts[:] = [p for p in parts if p["n"] not in ("OpenVINO", "oneTBB", "hwloc")]
    add("ai", "Qualcomm AI Engine Direct (QNN)", "", "Qualcomm AI Stack License", "https://www.qualcomm.com/developer/software/qualcomm-ai-engine-direct-sdk",
        ["Qualcomm's own libraries for the Snapdragon NPU, unchanged, in object code. Their licence is the file ai/Qualcomm_LICENSE.pdf in JellyReco's folder.\n\nCopyright (c) Qualcomm Technologies, Inc. and/or its subsidiaries."])
for name, file, licence, url in (("Inter", "Inter-LICENSE.txt", "OFL-1.1", "https://rsms.me/inter/"),
                                 *((("DejaVu Fonts", "DejaVu-LICENSE.txt", "Bitstream-Vera", "https://dejavu-fonts.github.io"), ("Liberation Fonts", "Liberation-LICENSE.txt", "OFL-1.1", "https://github.com/liberationfonts/liberation-fonts")) if target == "linux" else ())):
    add("app", name, "", licence, url, [(app / "src-tauri/resources/licenses" / file).read_text(errors="replace")])

# 2. The page: npm packages it's built from.
lock = json.loads((app / "package-lock.json").read_text())["packages"]
for path, p in lock.items():
    if not path or p.get("dev") or p.get("optional"): continue
    name = path.split("node_modules/")[-1]
    if name.startswith("@fontsource"): continue     # (Inter, above)
    folder = app / path
    add("app", name, p["version"], p.get("license", ""), f"https://www.npmjs.com/package/{name}", [f.read_text(errors="replace") for f in sorted(folder.iterdir()) if f.is_file() and LICENCE_FILE.match(f.name)])

# 3. The app: every crate in it (not what only builds it).
triple = {"linux": "x86_64-unknown-linux-gnu", "windows-x64": "x86_64-pc-windows-msvc", "windows-arm64": "aarch64-pc-windows-msvc"}[target]
meta = json.loads(subprocess.run(["cargo", "metadata", "--format-version", "1", "--filter-platform", triple], cwd=app / "src-tauri", check=True, capture_output=True, text=True, encoding="utf-8").stdout)
nodes, todo, used = {n["id"]: n for n in meta["resolve"]["nodes"]}, [meta["resolve"]["root"]], set()
while todo:
    id = todo.pop()
    if id in used: continue
    used.add(id)
    todo += [d["pkg"] for d in nodes[id]["deps"] if any(k["kind"] is None for k in d["dep_kinds"])]
crates, standard = [p for p in meta["packages"] if p["id"] in used and p["id"] != meta["resolve"]["root"]], {}


def crate_files(p):
    folder = pathlib.Path(p["manifest_path"]).parent
    files = [f for f in sorted(folder.iterdir()) if f.is_file() and LICENCE_FILE.match(f.name) and f.suffix.lower() not in (".rs", ".toml", ".spdx")]
    return files or [f for d in ("LICENSES", "licenses") if (folder / d).is_dir() for f in sorted((folder / d).iterdir()) if f.is_file()]


for p in crates:     # (some say their licence only by name: then the usual text of it, with their authors)
    for f in crate_files(p):
        body = f.read_text(errors="replace")
        for id, sign in (("MIT", "Permission is hereby granted, free of charge"), ("Apache-2.0", "TERMS AND CONDITIONS FOR USE, REPRODUCTION"), ("MPL-2.0", "Mozilla Public License Version 2.0"), ("Unicode-3.0", "UNICODE LICENSE V3"), ("Zlib", "This software is provided 'as-is'"), ("BSD-3-Clause", "Neither the name"), ("ISC", "Permission to use, copy, modify, and")):
            if sign in body: standard.setdefault(id, body[body.index("Permission is"):] if id == "MIT" else body)
for p in sorted(crates, key=lambda p: p["name"]):
    licence = p["license"] or ""
    bodies = [f.read_text(errors="replace") for f in crate_files(p)]
    if not bodies:
        id = next((i for i in ("MIT", "Apache-2.0", "MPL-2.0", "Unicode-3.0", "Zlib", "BSD-3-Clause", "ISC") if i in licence and i in standard), None)
        if not id: sys.exit(f"::error::{p['name']}: {licence}, without a text")
        bodies = [f"Copyright (c) {', '.join(re.sub(r' *<.*?>', '', a) for a in p['authors']) or 'the ' + p['name'] + ' authors'}\n\n{standard[id]}"]
    add("app", p["name"], p["version"], licence, p["repository"] or f"https://crates.io/crates/{p['name']}", bodies)

def recipe_source(folder):
    """The source file a conda-forge package was made from."""
    for f in ("rendered_recipe.yaml", "meta.yaml", "recipe.yaml"):
        f = folder / "info/recipe" / f
        m = f.exists() and re.search(r"^\s*-?\s*(?:url|git|git_url):\s*\n?\s*-?\s*[\"']?(https?://[^\s\"']+)", f.read_text(errors="replace"), re.M)
        if m and "{" not in m[1]: return m[1]
    return None


# 4. Linux: the libraries under the window (linux_base.lock, linux_extra.json). appimage_finish.py takes out what the
#    packer didn't need.
if target == "linux" and option("--base"):
    import linux_base
    base, pkgs, extra = pathlib.Path(option("--base")), pathlib.Path(option("--pkgs")), pathlib.Path(option("--extra"))
    built = {p["name"]: p for p in json.loads((here.parent / "linux_extra.json").read_text())["parts"]}
    for url in linux_base.locked():
        name, version = linux_base.split(url)
        file = re.sub(r"\.(conda|tar\.bz2)(#.*)?$", "", url)
        # (micromamba 2.10 keeps them under their address; earlier ones all in one folder)
        folder = next((f for f in (pkgs / file.replace("://", "/"), pkgs / file.rsplit("/", 1)[1]) if f.is_dir()), None)
        if not folder: sys.exit(f"::error::{name}: its package isn't in {pkgs}")
        info = json.loads((folder / "info/index.json").read_text())
        files = json.loads((base / "conda-meta" / f"{folder.name}.json").read_text())["files"]
        found = [f.read_text(errors="replace") for f in sorted((folder / "info/licenses").rglob("*")) if f.is_file()] if (folder / "info/licenses").is_dir() else []
        if not found: found = [f"{name} {version}: {info.get('license')}\n\nIts package has no licence text; see the project."]
        owned[name] = files
        add("system", name, built[name]["version"] if name in built else version, info.get("license") or "", "https://github.com/conda-forge/" + f"{name}-feedstock", found, name, built[name].get("url", [f"https://github.com/{built[name].get('git')}"])[0] if name in built else recipe_source(folder))
    for p in built.values():
        if p["name"] in owned: continue
        src = extra / p["name"]
        found = [f.read_text(errors="replace") for f in sorted(src.iterdir()) if f.is_file() and LICENCE_FILE.match(f.name)]
        found += [f.read_text(errors="replace") for d in ("LICENSES",) if (src / d).is_dir() for f in sorted((src / d).iterdir())]
        owned[p["name"]] = ["lib/" + p["library"]] if "library" in p else ["share/glib-2.0/schemas/gschemas.compiled"]
        add("system", p["name"], p["version"], "LGPL-2.1-or-later" if any("LESSER GENERAL" in t for t in found) else "see the text", f"https://github.com/{p['git']}" if "git" in p else p["url"][0], found, p["name"])

out.mkdir(parents=True, exist_ok=True)
bad = [p["n"] for p in parts if "b" not in p and gpl_only(p["l"])]
if bad: sys.exit(f"::error::GPL parts: {', '.join(bad)}")
if owned: (app / "src-tauri/licences-owned.json").write_text(json.dumps(owned))


write(out, parts, texts)
print(f"::notice::Licences for {target}: {len(parts)} parts, {len(texts)} texts")
