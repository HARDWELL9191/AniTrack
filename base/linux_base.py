#!/usr/bin/env python3
"""The Linux base (linux_base.yml): GTK, GLib and everything under them.

  linux_base.py update            solve for the newest versions and write linux_base.lock
  linux_base.py install <folder>  put exactly the files in linux_base.lock there
  linux_base.py check             what is newer by now, one line each: name, locked version, newest version
  linux_base.py fits <folder> <file...>  does the base there have every library these files (the web view) need?

conda-forge pins a few packages to an older one than it has itself. Those in REPLACE keep their interface (same soname,
nothing removed), so the lock takes the newest anyway; DROP are packages whose files the newest at-spi2-core brings itself.
"""
import json, os, re, subprocess, sys, tempfile, urllib.request, bz2

HERE = os.path.dirname(os.path.abspath(__file__))
YML, LOCK = os.path.join(HERE, 'linux_base.yml'), os.path.join(HERE, 'linux_base.lock')
CHANNEL = 'https://conda.anaconda.org/conda-forge/'
REPLACE = ['at-spi2-core', 'pcre2', 'lame']
DROP = ['atk-1.0', 'at-spi2-atk']
MAMBA = os.environ.get('MICROMAMBA', 'micromamba')


def key(version):
    return [int(x) for x in re.findall(r'\d+', version)]


def newest():
    """name -> newest stable package of conda-forge."""
    best = {}
    for sub in ('linux-64', 'noarch'):
        with urllib.request.urlopen(CHANNEL + sub + '/current_repodata.json.bz2', timeout=300) as r:
            data = json.loads(bz2.decompress(r.read()))
        for part in ('packages', 'packages.conda'):
            for file, p in data[part].items():
                if re.search(r'(a|b|rc|dev|alpha|beta)\d*$', p['version']):
                    continue
                p = dict(p, url=f'{CHANNEL}{sub}/{file}')
                old = best.get(p['name'])
                if not old or (key(p['version']), p['build_number']) > (key(old['version']), old['build_number']):
                    best[p['name']] = p
    return best


def split(url):
    name, version, build = re.sub(r'\.(conda|tar\.bz2)$', '', url.split('#')[0].rsplit('/', 1)[1]).rsplit('-', 2)
    return name, version


def locked():
    return [l.strip() for l in open(LOCK) if l.startswith('http')]


def update():
    with tempfile.TemporaryDirectory() as root:
        out = subprocess.run([MAMBA, '-r', root, 'create', '-n', 'x', '-f', YML, '--dry-run', '--json', '-y'],
                             check=True, capture_output=True, text=True).stdout
    best, lines = newest(), []
    for p in json.loads(out)['actions']['LINK']:
        if p['name'] in DROP:
            continue
        if p['name'] in REPLACE:
            p = best[p['name']]
        lines.append(f"{p['url']}#sha256:{p['sha256']}")
    with open(LOCK, 'w') as f:
        f.write('# Written by linux_base.py update\n@EXPLICIT\n' + '\n'.join(sorted(lines)) + '\n')
    print(len(lines), 'packages')


def install(folder):
    subprocess.run([MAMBA, '-r', os.environ.get('MAMBA_ROOT_PREFIX', os.path.expanduser('~/mamba')), 'create', '-y',
                    '-p', folder, '-f', LOCK], check=True)


def outdated():
    best = newest()
    for url in locked():
        name, version = split(url)
        if name in best and key(best[name]['version']) > key(version):
            yield name, version, best[name]['version']


if __name__ == '__main__':
    what = sys.argv[1] if len(sys.argv) > 1 else ''
    if what == 'update':
        update()
    elif what == 'install':
        install(sys.argv[2])
    elif what == 'fits':
        folder, files = sys.argv[2], sys.argv[3:]
        needed = {n for f in files for n in subprocess.run(['patchelf', '--print-needed', f], check=True, capture_output=True, text=True).stdout.split()}
        # (From the PC: the C library and the graphics driver's. Each other: next to each other.)
        missing = [n for n in sorted(needed) if not os.path.exists(f'{folder}/lib/{n}') and not re.match(r'(ld-linux|lib(c|m|dl|rt|pthread|gbm|drm|javascriptcoregtk-4\.1|webkit2gtk-4\.1)\.so)', n)]
        if missing:
            sys.exit('needs libraries the base does not have: ' + ', '.join(missing))
        print(len(needed), 'libraries needed, all there')
    elif what == 'check':
        for row in outdated():
            print(*row)
    else:
        sys.exit(__doc__)
