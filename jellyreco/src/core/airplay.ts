// AirPlay from the desktop app: the whole video on an Apple TV. The TV gets a stream straight from the server
// (repacked, or converted where it has to be) and this PC only controls it (native part: src-tauri/airplay).
// For the player the TV stands in for mpv: the same commands go in, the same events come out.

import type { Engine, EngineEvent } from "./engine";
import type { MediaStream } from "./types";

export interface TvDevice { id: string; name: string; model: string; paired: boolean }
/** loading, playing, paused or stopped; `session` says which start it belongs to. */
export interface TvStatus { session: number; state: string; position: number | null; duration: number | null; error: string | null }

export interface TvBridge {
  devices(): Promise<TvDevice[]>;
  /** Makes the TV show a PIN. */
  pairStart(id: string): Promise<void>;
  pairFinish(pin: string): Promise<void>;
  play(id: string, url: string, position: number, session: number): Promise<void>;
  pause(paused: boolean): Promise<void>;
  seek(seconds: number): Promise<void>;
  stop(): Promise<void>;
  onStatus(fn: (s: TvStatus) => void): () => void;
}

let bridge: TvBridge | null = null;
export const setTvBridge = (b: TvBridge | null) => (bridge = b);
export const getTvBridge = () => bridge;

/** What `play` fails with when this TV wants a PIN first. */
export const NEEDS_PAIRING = "PAIR";

/** What mpv says about its own (paused) picture while the TV plays. */
const OWN = new Set(["pause", "time-pos", "duration", "paused-for-cache", "cache-buffering-state", "demuxer-cache-time"]);

export class TvEngine implements Engine {
  /** The TV plays; mpv holds the file, paused. */
  on = false;
  private paused = false;
  private position = 0;
  private handlers = new Set<(e: EngineEvent) => void>();
  private mpv: Engine;
  constructor(mpv: Engine) {
    this.mpv = mpv;
    mpv.onEvent((e) => { if (!(this.on && e.type === "property" && OWN.has(e.name))) this.emit(e); });
  }
  emit(e: EngineEvent) { for (const h of this.handlers) h(e); }
  onEvent(fn: (e: EngineEvent) => void) { this.handlers.add(fn); return () => void this.handlers.delete(fn); }

  /** From here on the TV plays. */
  async handOver(position: number) {
    this.on = true;
    this.paused = false;
    this.position = position;
    await this.mpv.set("pause", "yes").catch(() => {});
  }
  /** Back to mpv, from where the TV was. */
  async takeBack(play: boolean) {
    if (!this.on) return;
    this.on = false;
    await this.mpv.command(["seek", String(this.position), "absolute+exact"]).catch(() => {});
    await this.mpv.set("pause", play ? "no" : "yes").catch(() => {});
    this.emit({ type: "property", name: "pause", value: play ? "no" : "yes" });
  }
  /** What the TV says. */
  follow(s: TvStatus) {
    if (s.state === "playing" || s.state === "paused") this.tell("pause", (this.paused = s.state === "paused") ? "yes" : "no");
    if (s.duration) this.tell("duration", String(s.duration));
    if (s.position !== null) this.tell("time-pos", String((this.position = s.position)));
  }
  private tell(name: string, value: string) { this.emit({ type: "property", name, value }); }

  info() { return this.mpv.info(); }
  start(options: Record<string, string>, observe: string[]) { return this.mpv.start(options, observe); }
  destroy() { this.on = false; return this.mpv.destroy(); }
  get(name: string) { return this.mpv.get(name); }

  async command(args: string[]) {
    if (!this.on) return this.mpv.command(args);
    const [what, a, b] = args;
    if (what === "cycle" && a === "pause") return this.set("pause", this.paused ? "no" : "yes");
    if (what === "seek") {
      this.position = Math.max(0, (b ?? "").startsWith("absolute") ? Number(a) : this.position + Number(a));
      this.tell("time-pos", String(this.position));
      return bridge?.seek(this.position);
    }
    if (what === "frame-step" || what === "frame-back-step") return;
    if (what === "loadfile" || what === "stop") { this.on = false; await bridge?.stop().catch(() => {}); }
    return this.mpv.command(args);
  }
  async set(name: string, value: string) {
    if (this.on && name === "pause") {
      this.paused = value === "yes";
      this.tell("pause", value);
      return bridge?.pause(this.paused);
    }
    if (this.on && name === "speed") return; // the TV plays at its own speed
    return this.mpv.set(name, value);
  }
}

/** What an Apple TV plays, as HLS from the server (the same as on the iPhone: DeviceProfile.airPlay). The picture is only
 *  repacked, unless it's a format it doesn't play or subtitles have to be drawn into it (`textSubtitles` false). */
export function airPlayProfile(textSubtitles: boolean) {
  const rule = (Condition: string, Property: string, Value: string) => ({ Condition, Property, Value, IsRequired: false });
  return {
    Name: "JellyReco (AirPlay)", MaxStreamingBitrate: 400_000_000, MaxStaticBitrate: 400_000_000, DirectPlayProfiles: [], ContainerProfiles: [],
    TranscodingProfiles: [{ Container: "mp4", Type: "Video", VideoCodec: "hevc,h264", AudioCodec: "eac3,ac3,aac", Protocol: "hls", Context: "Streaming", MaxAudioChannels: "8", MinSegments: 2, BreakOnNonKeyFrames: false }],
    CodecProfiles: [
      { Type: "Video", Codec: "h264", Conditions: [rule("EqualsAny", "VideoProfile", "high|main|baseline|constrained baseline"), rule("LessThanEqual", "VideoBitDepth", "8"), rule("LessThanEqual", "VideoLevel", "52")] },
      { Type: "Video", Codec: "hevc", Conditions: [rule("EqualsAny", "VideoProfile", "main|main 10"), rule("EqualsAny", "VideoRangeType", "SDR|HDR10|HDR10Plus|HLG|DOVI|DOVIWithHDR10|DOVIWithHLG|DOVIWithSDR"), rule("LessThanEqual", "VideoLevel", "183")] },
    ],
    SubtitleProfiles: textSubtitles ? [{ Format: "vtt", Method: "Hls" }] : [],
  };
}

/** How the chosen subtitle gets to the TV. A PC can't turn a subtitle track on over there, so it's drawn into the
 *  picture; only HDR films keep their picture, and get it as a track the TV shows by itself or from its own menu. */
export function tvSubtitle(streams: MediaStream[], index: number): { index: number; drawnIn: boolean } {
  const sub = streams.find((s) => s.Type === "Subtitle" && s.Index === index);
  if (!sub) return { index: -1, drawnIn: false };
  if (streams.find((s) => s.Type === "Video")?.VideoRange !== "HDR") return { index, drawnIn: true };
  if (sub.IsTextSubtitleStream) return { index, drawnIn: false };
  const text = streams.find((s) => s.Type === "Subtitle" && s.IsTextSubtitleStream && (s.Language ?? "") === (sub.Language ?? "") && !!s.IsForced === !!sub.IsForced);
  return text ? { index: text.Index, drawnIn: false } : { index, drawnIn: true };
}
