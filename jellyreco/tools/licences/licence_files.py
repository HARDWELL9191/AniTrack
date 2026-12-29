"""The files the licences page reads, shared by make_licences.py and appimage_finish.py."""
import json, re


def gpl_only(licence):
    """GPL without another choice, and not GCC's runtime (its exception allows any program)."""
    choices = re.split(r"\s+OR\s+|/", licence.strip("() "), flags=re.I)
    return all(re.search(r"(?<!L)(?<!Lesser )A?GPL", c) and not re.search(r"exception", c, re.I) for c in choices)


def write(folder, parts, texts):
    """Only the texts that are used, and the readable file."""
    keep = sorted({t for p in parts for t in p["t"]})
    parts = [{**p, "t": [keep.index(t) for t in p["t"]]} for p in parts]
    texts = [texts[t] for t in keep]
    (folder / "parts.json").write_text(json.dumps({"parts": parts, "texts": texts}, ensure_ascii=False), encoding="utf-8")
    lines = ["JellyReco uses the parts below, made by others. Their licences follow, numbered.",
             "Player: mpv and FFmpeg, under the LGPL. Their source, as used here: https://github.com/HARDWELL9191/AniTrack/tree/third-party-sources", ""]
    lines += [f"{p['n']}{' ' + p['v'] if p['v'] else ''} - {p['l']} - {p['u']} - text {', '.join(str(t + 1) for t in p['t'])}" for p in parts]
    for i, t in enumerate(texts): lines += ["", "=" * 100, f"TEXT {i + 1}", "=" * 100, "", t]
    (folder / "THIRD-PARTY-NOTICES.txt").write_text("\n".join(lines) + "\n", encoding="utf-8")
