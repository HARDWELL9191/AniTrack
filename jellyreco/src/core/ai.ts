// On-device overview similarity (AniReco's engine): bge-small-en-v1.5 in the app's Rust side with
// ONNX Runtime, on the best hardware the PC has: an NPU (Snapdragon or Intel Core Ultra), then any
// GPU, then the CPU. This file is the TypeScript side: what to embed and the vector math.

import { } from "./api";
import type { AiHardware } from "./settings";
import type { Item } from "./types";

export interface EngineStatus {
  /** "npu" (every layer on the NPU), "npu+cpu" (NPU with CPU help), "gpu", "cpu", or "off". */
  backend: "npu" | "npu+cpu" | "gpu" | "cpu" | "off";
  detail: string;
}

export interface Embedder {
  status(): Promise<EngineStatus>;
  /** Vectors already saved (no model work). Ids are numericId() of Jellyfin ids. */
  cached(ids: number[]): Promise<Map<number, Float32Array>>;
  /** Vectors for these shows, embedding the missing ones. */
  vectors(items: { id: number; text: string }[]): Promise<Map<number, Float32Array>>;
  /** The NPU and graphics card this PC has for the model (the app only offers what's there). */
  available?(): Promise<AiAvailable>;
  /** Settings › For You › AI hardware; takes effect the next time the model runs. */
  setHardware?(hardware: AiHardware): Promise<void>;
  /** Starts the model now and says which hardware it's on. */
  start?(): Promise<EngineStatus>;
}

export interface AiAvailable {
  /** "Intel NPU" or "Snapdragon NPU". */
  npu: string | null;
  /** The graphics card, e.g. "AMD Radeon". */
  gpu: string | null;
  error: string | null;
}

class NoEmbedder implements Embedder {
  async status(): Promise<EngineStatus> {
    return { backend: "off", detail: "Not available" };
  }
  async cached() {
    return new Map<number, Float32Array>();
  }
  async vectors() {
    return new Map<number, Float32Array>();
  }
}

let embedder: Embedder = new NoEmbedder();
export const setEmbedder = (e: Embedder) => (embedder = e);
export const getEmbedder = () => embedder;

/** What gets embedded: title, genres, tags and ~500 characters of overview. */
export function embeddingText(i: Item): string {
  const genres = (i.Genres ?? []).join(", ");
  const tags = (i.Tags ?? []).slice(0, 8).join(", ");
  const overview = (i.Overview ?? "").replace(/<[^>]+>/g, " ").replace(/\s+/g, " ").trim().slice(0, 500);
  return `${i.Name ?? ""}. ${genres}. ${tags}. ${overview}`;
}

export function normalized(v: Float32Array): Float32Array {
  let sum = 0;
  for (const x of v) sum += x * x;
  const norm = Math.sqrt(sum);
  if (!(norm > 0)) return v;
  const out = new Float32Array(v.length);
  for (let i = 0; i < v.length; i++) out[i] = v[i] / norm;
  return out;
}

/** Both are unit length: the dot product. */
export function cosine(a: Float32Array, b: Float32Array): number {
  if (a.length !== b.length || !a.length) return 0;
  let dot = 0;
  for (let i = 0; i < a.length; i++) dot += a[i] * b[i];
  return dot;
}

export function accumulate(v: Float32Array, scale: number, acc: Float32Array) {
  if (v.length !== acc.length) return;
  for (let i = 0; i < v.length; i++) acc[i] += v[i] * scale;
}
