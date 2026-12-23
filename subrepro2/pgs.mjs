const enc = new TextEncoder();
function concat(parts) {
  let n = 0;
  for (const p of parts) n += p.length;
  const out = new Uint8Array(n);
  let o = 0;
  for (const p of parts) {
    out.set(p, o);
    o += p.length;
  }
  return out;
}
function size8(n) {
  const b = new Uint8Array(8);
  b[0] = 1;
  let v = n;
  for (let i = 7; i >= 1; i--) {
    b[i] = v % 256;
    v = Math.floor(v / 256);
  }
  return b;
}
function id(v) {
  const bytes = [];
  let x = v;
  while (x > 0) {
    bytes.unshift(x & 255);
    x = Math.floor(x / 256);
  }
  return new Uint8Array(bytes);
}
function el(elementId, ...body) {
  const data = concat(body);
  return concat([id(elementId), size8(data.length), data]);
}
function uint(elementId, v) {
  const b = new Uint8Array(8);
  let x = Math.max(0, Math.round(v));
  for (let i = 7; i >= 0; i--) {
    b[i] = x % 256;
    x = Math.floor(x / 256);
  }
  return el(elementId, b);
}
function str(elementId, s) {
  return el(elementId, enc.encode(s));
}
function float(elementId, v) {
  const b = new Uint8Array(8);
  new DataView(b.buffer).setFloat64(0, v);
  return el(elementId, b);
}
function parseSup(sup) {
  const sets = [];
  let parts = [];
  let start = null;
  let o = 0;
  while (o + 13 <= sup.length) {
    if (sup[o] !== 80 || sup[o + 1] !== 71) return sets.length ? sets : null;
    const pts = (sup[o + 2] << 24 >>> 0) + (sup[o + 3] << 16) + (sup[o + 4] << 8) + sup[o + 5];
    const type = sup[o + 10];
    const len = sup[o + 11] << 8 | sup[o + 12];
    const end = o + 13 + len;
    if (end > sup.length) break;
    if (start === null) start = pts;
    parts.push(sup.subarray(o + 10, end));
    o = end;
    if (type === 128) {
      sets.push({ ms: Math.round(start / 90), data: concat(parts) });
      parts = [];
      start = null;
    }
  }
  return sets.length ? sets : null;
}
function supToMatroska(sup) {
  const sets = parseSup(sup);
  if (!sets) return null;
  sets.sort((a, b) => a.ms - b.ms);
  const ebml = el(
    440786851,
    uint(17030, 1),
    uint(17143, 1),
    uint(17138, 4),
    uint(17139, 8),
    str(17026, "matroska"),
    uint(17031, 4),
    uint(17029, 2)
  );
  const last = sets[sets.length - 1].ms;
  const info = el(357149030, uint(2807729, 1e6), str(19840, "JellyReco"), str(22337, "JellyReco"), float(17545, last + 1e3));
  const tracks = el(374648427, el(
    174,
    uint(215, 1),
    uint(29637, 1),
    uint(131, 17),
    uint(156, 0),
    str(134, "S_HDMV/PGS")
  ));
  const clusters = sets.map((s) => el(524531317, uint(231, s.ms), el(163, new Uint8Array([129, 0, 0, 128]), s.data)));
  const cueFor = (ms, pos2) => el(187, uint(179, ms), el(183, uint(247, 1), uint(241, pos2)));
  const cuesSize = el(475249515, ...sets.map((s) => cueFor(s.ms, 0))).length;
  let pos = info.length + tracks.length + cuesSize;
  const cuePoints = [];
  sets.forEach((s, i) => {
    cuePoints.push(cueFor(s.ms, pos));
    pos += clusters[i].length;
  });
  const cues = el(475249515, ...cuePoints);
  return concat([ebml, el(408125543, info, tracks, cues, ...clusters)]);
}
export {
  parseSup,
  supToMatroska
};
