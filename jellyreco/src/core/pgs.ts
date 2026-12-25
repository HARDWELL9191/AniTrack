/**
 * External PGS subtitles (.sup) as Matroska, for mpv.
 *
 * Why: FFmpeg's .sup reader hands every PGS segment to mpv as its own packet, all marked as keyframes,
 * and only seeks through a generic index. A seek therefore lands on the last segment before the
 * target (the END of a display set), not on the start of the subtitle that is up, and the PGS
 * decoder keeps whatever it decoded before the seek. After an arrow-key skip the wrong line shows
 * until the next one starts. The same subtitles in Matroska (one block per display set, with an
 * index) seek right: in testing 0 of 129 screenshots wrong, against 81 of 129 for the plain .sup.
 */

const enc = new TextEncoder();

function concat(parts: Uint8Array[]): Uint8Array {
  let n = 0;
  for (const p of parts) n += p.length;
  const out = new Uint8Array(n);
  let o = 0;
  for (const p of parts) { out.set(p, o); o += p.length; }
  return out;
}

/** EBML element size as an 8-byte vint (simple, and fixed-width so offsets can be worked out up front). */
function size8(n: number): Uint8Array {
  const b = new Uint8Array(8);
  b[0] = 0x01;
  let v = n;
  for (let i = 7; i >= 1; i--) { b[i] = v % 256; v = Math.floor(v / 256); }
  return b;
}

function id(v: number): Uint8Array {
  const bytes: number[] = [];
  let x = v;
  while (x > 0) { bytes.unshift(x & 0xff); x = Math.floor(x / 256); }
  return new Uint8Array(bytes);
}

function el(elementId: number, ...body: Uint8Array[]): Uint8Array {
  const data = concat(body);
  return concat([id(elementId), size8(data.length), data]);
}

/** Unsigned integer, always 8 bytes (fixed width keeps the cue offsets predictable). */
function uint(elementId: number, v: number): Uint8Array {
  const b = new Uint8Array(8);
  let x = Math.max(0, Math.round(v));
  for (let i = 7; i >= 0; i--) { b[i] = x % 256; x = Math.floor(x / 256); }
  return el(elementId, b);
}

function str(elementId: number, s: string): Uint8Array { return el(elementId, enc.encode(s)); }

function float(elementId: number, v: number): Uint8Array {
  const b = new Uint8Array(8);
  new DataView(b.buffer).setFloat64(0, v);
  return el(elementId, b);
}

/** One PGS display set: its time and its segments without the "PG" + timestamps header. */
interface DisplaySet { ms: number; data: Uint8Array }

/** Splits a .sup into display sets (PCS … END). Null if it isn't a PGS .sup. */
export function parseSup(sup: Uint8Array): DisplaySet[] | null {
  const sets: DisplaySet[] = [];
  let parts: Uint8Array[] = [];
  let start: number | null = null;
  let o = 0;
  while (o + 13 <= sup.length) {
    if (sup[o] !== 0x50 || sup[o + 1] !== 0x47) return sets.length ? sets : null; // "PG"
    const pts = ((sup[o + 2] << 24) >>> 0) + (sup[o + 3] << 16) + (sup[o + 4] << 8) + sup[o + 5];
    const type = sup[o + 10];
    const len = (sup[o + 11] << 8) | sup[o + 12];
    const end = o + 13 + len;
    if (end > sup.length) break;
    if (start === null) start = pts;
    parts.push(sup.subarray(o + 10, end));
    o = end;
    if (type === 0x80) { // END of display set
      sets.push({ ms: Math.round(start / 90), data: concat(parts) });
      parts = [];
      start = null;
    }
  }
  return sets.length ? sets : null;
}

/** A Matroska file with one PGS track (S_HDMV/PGS), one cluster per display set and an index. */
export function supToMatroska(sup: Uint8Array): Uint8Array | null {
  const sets = parseSup(sup);
  if (!sets) return null;
  sets.sort((a, b) => a.ms - b.ms);

  const ebml = el(0x1a45dfa3,
    uint(0x4286, 1), uint(0x42f7, 1), uint(0x42f2, 4), uint(0x42f3, 8),
    str(0x4282, "matroska"), uint(0x4287, 4), uint(0x4285, 2));
  const last = sets[sets.length - 1].ms;
  const info = el(0x1549a966, uint(0x2ad7b1, 1_000_000), str(0x4d80, "JellyReco"), str(0x5741, "JellyReco"), float(0x4489, last + 1000));
  const tracks = el(0x1654ae6b, el(0xae,
    uint(0xd7, 1), uint(0x73c5, 1), uint(0x83, 0x11), uint(0x9c, 0), str(0x86, "S_HDMV/PGS")));

  // Clusters: timestamp + one SimpleBlock (track 1, relative time 0, keyframe).
  const clusters = sets.map((s) => el(0x1f43b675, uint(0xe7, s.ms), el(0xa3, new Uint8Array([0x81, 0, 0, 0x80]), s.data)));

  // Cues before the clusters; every element has a fixed size, so the cue block's size doesn't depend
  // on the offsets it holds.
  const cueFor = (ms: number, pos: number) => el(0xbb, uint(0xb3, ms), el(0xb7, uint(0xf7, 1), uint(0xf1, pos)));
  const cuesSize = el(0x1c53bb6b, ...sets.map((s) => cueFor(s.ms, 0))).length;
  let pos = info.length + tracks.length + cuesSize;
  const cuePoints: Uint8Array[] = [];
  sets.forEach((s, i) => { cuePoints.push(cueFor(s.ms, pos)); pos += clusters[i].length; });
  const cues = el(0x1c53bb6b, ...cuePoints);

  return concat([ebml, el(0x18538067, info, tracks, cues, ...clusters)]);
}
