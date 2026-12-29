"""fetch_texts.py: the licence texts of the parts in native.json, from their projects, into texts/ (kept in the repo).
Run it after changing native.json; [--all] gets every text again."""
import concurrent.futures, io, json, pathlib, re, subprocess, sys, tarfile, tempfile, urllib.request, zipfile

here = pathlib.Path(__file__).parent
parts = json.loads((here / "native.json").read_text())["parts"]
LOOKS = re.compile(r"^(LICEN[CS]E|COPYING|COPYRIGHT|NOTICE|UNLICENSE)([._-](?!checker|template|.*PLEASE_READ).*)?$", re.I)
GPL_ONLY = re.compile(r"COPYING\.?(GPL|v?[23]$)|LICENSE\.GPL", re.I)     # (the choice of a licence the apps don't use)


def slug(name):
    return re.sub(r"[^a-z0-9]+", "-", name.lower()).strip("-")


def git(repo, files):
    with tempfile.TemporaryDirectory() as tmp:
        def run(*a): return subprocess.run(["git", "-C", tmp, *a], check=True, capture_output=True, timeout=300).stdout
        subprocess.run(["git", "clone", "-q", "--depth", "1", "--filter=blob:none", "--no-checkout", f"https://github.com/{repo}", tmp], check=True, capture_output=True, timeout=300)
        if not files:
            files = [f for f in run("ls-tree", "--name-only", "HEAD").decode().splitlines() if LOOKS.match(f) and not GPL_ONLY.search(f)]
            folders = [f for f in run("ls-tree", "-d", "--name-only", "HEAD").decode().splitlines() if LOOKS.match(f)]
            files = [f for f in files if f not in folders]
            for d in folders: files += [f"{d}/{x.rsplit('/', 1)[-1]}" for x in run("ls-tree", "--name-only", "HEAD", f"{d}/").decode().splitlines()]
        out = []
        for f in files:
            f, _, lines = f.partition("#")
            text = run("show", f"HEAD:{f}").decode("utf-8", "replace")
            if lines: a, b = map(int, lines.split("-")); text = "\n".join(text.splitlines()[a - 1:b])
            out.append((f, text))
        return out


channel = None


def conda(name):
    global channel
    if channel is None:
        import bz2
        channel = {}
        data = json.loads(bz2.decompress(urllib.request.urlopen("https://conda.anaconda.org/conda-forge/linux-64/current_repodata.json.bz2", timeout=300).read()))
        for part in ("packages", "packages.conda"):
            for file, p in data[part].items():
                if p["name"] not in channel or p.get("timestamp", 0) > channel[p["name"]][0]: channel[p["name"]] = (p.get("timestamp", 0), file)
    import zstandard
    data = urllib.request.urlopen(f"https://conda.anaconda.org/conda-forge/linux-64/{channel[name][1]}", timeout=300).read()
    if channel[name][1].endswith(".conda"):
        z = zipfile.ZipFile(io.BytesIO(data))
        info = next(n for n in z.namelist() if n.startswith("info-"))
        data = zstandard.ZstdDecompressor().stream_reader(io.BytesIO(z.read(info))).read()     # (pip install zstandard)
    with tarfile.open(fileobj=io.BytesIO(data)) as t:
        return [(m.name.split("licenses/", 1)[1], t.extractfile(m).read().decode("utf-8", "replace")) for m in t.getmembers() if "info/licenses/" in m.name and m.isfile()]


def one(part):
    name, _, _, where, _ = part
    dest = here / "texts" / f"{slug(name)}.txt"
    if dest.exists() and "--all" not in sys.argv: return
    kind, _, rest = where.partition(":")
    repo, _, files = rest.partition(":")
    if kind == "d": raise ValueError("copy it by hand")
    found = git(repo, [f for f in files.split(",") if f]) if kind == "g" else conda(repo)
    assert found, f"{name}: no licence file in {where}"
    dest.write_text("\n\n".join((f"===== {f} =====\n\n" if len(found) > 1 else "") + t.replace("\r\n", "\n").strip("\n") for f, t in found) + "\n")
    print("ok ", name, [f for f, _ in found])


if any(p[3].startswith("c:") for p in parts) :
    try: conda("bzip2")     # (the list, once, before the threads)
    except Exception as e: print("conda:", e)
bad = 0
with concurrent.futures.ThreadPoolExecutor(8) as pool:
    for part, job in [(p, pool.submit(one, p)) for p in parts]:
        try: job.result()
        except Exception as e: bad += 1; print("BAD", part[0], getattr(e, "stderr", b"") or e)
sys.exit(1 if bad else 0)
