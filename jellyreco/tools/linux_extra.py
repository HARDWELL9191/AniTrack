#!/usr/bin/env python3
"""linux_extra.py <base folder> [name...]: builds the parts in linux_extra.json from their projects' sources into the
Linux base, over conda-forge's older ones. Each keeps the interface everything else was built for: a library that
comes out under another name ("library") stops the build."""
import hashlib, json, os, pathlib, re, shutil, subprocess, sys, tarfile, urllib.request

here = pathlib.Path(__file__).resolve().parent
base = pathlib.Path(sys.argv[1]).resolve()
only = set(sys.argv[2:])
work = pathlib.Path(os.environ.get("WORK", "/tmp")) / "extra"
env = dict(os.environ, PKG_CONFIG_LIBDIR=f"{base}/lib/pkgconfig:{base}/share/pkgconfig", PKG_CONFIG_PATH="", CMAKE_PREFIX_PATH=str(base),
           CPPFLAGS=f"-I{base}/include", LDFLAGS=f"-L{base}/lib -Wl,-rpath,{base}/lib -Wl,-rpath-link,{base}/lib",
           # GLib's code generators; compilers and everything else are the machine's.
           PATH=f"{os.environ['PATH']}:{base}/bin")


def run(*cmd, cwd):
    r = subprocess.run(cmd, cwd=cwd, env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, errors="replace")
    if r.returncode:
        print("\n".join(r.stdout.splitlines()[-50:]))
        sys.exit(f"{cwd.name}: {' '.join(map(str, cmd))[:200]} failed")


def source(p):
    src = work / p["name"]
    shutil.rmtree(src, ignore_errors=True)
    if "url" not in p:
        ref = p.get("ref") or p["tag"].format(v=p["version"])
        run("git", "-c", "advice.detachedHead=false", "-c", "url.https://github.com/GNOME/.insteadOf=https://gitlab.gnome.org/GNOME/", "clone", "-q", "--depth", "1", "--recurse-submodules", "-b", ref, f"https://github.com/{p['git']}", str(src), cwd=work)
        return src
    for url in p["url"]:
        try: data = urllib.request.urlopen(url, timeout=120).read()
        except OSError as e: print(f"{url}: {e}"); continue
        if hashlib.sha256(data).hexdigest() == p["sha256"]: break
        print(f"{url}: another checksum")
    else: sys.exit(f"{p['name']}: no source")
    file = work / "source"
    file.write_bytes(data)
    with tarfile.open(file) as t:
        top = t.getnames()[0].split("/")[0]
        t.extractall(work / "unpack", filter="data")
    (work / "unpack" / top).rename(src)
    return src


def trust_store(src):
    """The system's certificates are in different places: Debian/Ubuntu/Arch, Fedora/Bazzite, openSUSE."""
    f = src / "lib/system/certs.c"
    s, use, start = f.read_text(), "list, DEFAULT_TRUST_STORE_FILE, crl_file", "#if defined(DEFAULT_TRUST_STORE_FILE) ||"
    assert s.count(use) == 1 and s.count(start) == 1
    s = s.replace(use, "list, jr_trust_store_file(), crl_file").replace(start, '''#include <unistd.h>
static const char *jr_trust_store_file(void)
{
	static const char *const files[] = {
		"/etc/ssl/certs/ca-certificates.crt",
		"/etc/pki/ca-trust/extracted/pem/tls-ca-bundle.pem",
		"/etc/pki/tls/certs/ca-bundle.crt",
		"/etc/ssl/ca-bundle.pem",
		"/etc/ssl/cert.pem",
	};
	for (unsigned i = 0; i < sizeof(files) / sizeof(files[0]); i++)
		if (access(files[i], R_OK) == 0)
			return files[i];
	return DEFAULT_TRUST_STORE_FILE;
}

''' + start)
    f.write_text(s)


def unhinted_fonts(src):
    """Since 2.14, FreeType hints fonts whose only instructions say "not hinted", like the app's (Inter). Its letters
    then get whole-pixel widths, and text is up to 5% wider than on Windows and than the font says. As before 2.14."""
    f = src / "src/base/ftobjs.c"
    s, rule = f.read_text(), "ttface->cvt_program_size <= 7 "
    assert s.count(rule) == 1
    f.write_text(s.replace(rule, "ttface->cvt_program_size == 0 "))
    # Also since 2.14, a variable font at its default weight is scaled like any other font: a few points of its letters
    # land 1/64 of a pixel elsewhere. As it was, so text is drawn exactly as before.
    f = src / "src/truetype/ttgload.c"
    s, plain = f.read_text(), """          for ( ; vec < limit; vec++ )
          {
            vec->x = FT_MulFix( vec->x, x_scale );
            vec->y = FT_MulFix( vec->y, y_scale );
          }
"""
    assert s.count(plain) == 1
    f.write_text(s.replace(plain, """          if ( FT_HAS_MULTIPLE_MASTERS( FT_FACE( loader->face ) ) )
            for ( ; vec < limit; vec++ )
            {
              vec->x = ADD_LONG( FT_MulFix( INT_TO_F26DOT6( vec->x ), x_scale ), 32 ) >> 6;
              vec->y = ADD_LONG( FT_MulFix( INT_TO_F26DOT6( vec->y ), y_scale ), 32 ) >> 6;
            }
          else
""" + plain))


def build(p):
    src, options, jobs = source(p), p.get("options", []), f"-j{os.cpu_count()}"
    if "patch" in p: globals()[p["patch"]](src)
    if p.get("cargo-c") and not shutil.which("cargo-cbuild", path=env["PATH"]):
        tool = work / "cargo-c"
        run(os.environ.get("MICROMAMBA", "micromamba"), "-r", str(work / "mamba"), "create", "-y", "-p", str(tool), "-c", "conda-forge", "--override-channels", "cargo-c", cwd=work)
        (work / "bin").mkdir(exist_ok=True)
        for t in tool.glob("bin/cargo-c*"):   # (started from their own folder, where their libraries are)
            shim = work / "bin" / t.name
            shim.write_text(f'#!/bin/sh\nexec "{t}" "$@"\n')
            shim.chmod(0o755)
        env["PATH"] = f"{work}/bin:{env['PATH']}"
    before = {f.name for f in (base / "lib").glob("*.so*")}
    if p["build"] == "meson":
        run("meson", "setup", "build", f"--prefix={base}", "--libdir=lib", "--buildtype=release", "-Ddefault_library=shared", "--wrap-mode=nofallback", *options, cwd=src)
        run("meson", "compile", "-C", "build", cwd=src)
        run("meson", "install", "-C", "build", "--quiet", cwd=src)
    elif p["build"] == "cmake":
        run("cmake", "-S", p.get("folder", "."), "-B", "build", "-G", "Ninja", "-DCMAKE_BUILD_TYPE=Release", f"-DCMAKE_INSTALL_PREFIX={base}", "-DCMAKE_INSTALL_LIBDIR=lib", "-DBUILD_SHARED_LIBS=ON", *options, cwd=src)
        run("cmake", "--build", "build", cwd=src)
        run("cmake", "--install", "build", cwd=src)
    else:
        if "bootstrap" in p: run("sh", "-c", p["bootstrap"], cwd=src)
        flags = [f"--prefix={base}", f"--libdir={base}/lib"] + (["--disable-static"] if p["build"] == "autotools" else [])
        run("./configure", *flags, *options, cwd=src)
        run("make", jobs, cwd=src)
        if "test" in p: run("sh", "-c", p["test"], cwd=src)
        run("make", "install", cwd=src)
    if "library" in p:
        lib = base / "lib" / p["library"]
        built = max((f.stat().st_mtime for f in [lib.resolve()] if f.exists()), default=0)
        if built < (work / "started").stat().st_mtime: sys.exit(f"{p['name']} {p['version']}: {p['library']} wasn't built (its interface may have changed)")
    print(p["name"], p["version"], "new files:", sorted({f.name for f in (base / "lib").glob("*.so*")} - before) or "-", flush=True)
    shutil.rmtree(src)


shutil.rmtree(work, ignore_errors=True)
work.mkdir(parents=True)
(work / "started").touch()
for part in json.loads((here / "linux_extra.json").read_text())["parts"]:
    if not only or part["name"] in only: build(part)
(base / "lib/gio/modules/libgioopenssl.so").unlink(missing_ok=True)
subprocess.run([base / "bin/glib-compile-schemas", base / "share/glib-2.0/schemas"], check=True, env=env)
subprocess.run([base / "bin/gio-querymodules", base / "lib/gio/modules"], check=True, env=env)
shutil.rmtree(work)
