// Which sound track and subtitle a video starts with.
//
// Jellyfin picks both from the account's settings (languages, "Play default audio track", subtitle
// mode, remembered choices), and that's what plays. Three things come on top:
//  - what you changed by hand goes on through the same show (sound and subtitles),
//  - when your language isn't in the file, English sound is next, and only without English the file's default, and
//  - the full dialogue instead of a subtitle that only has the signs and songs (many anime mark that one as default).
// The iPhone app has the same rules (JellyReco/Player/TrackChoice.swift); tools/track_cases.json
// checks both.
import type { MediaStream, UserConfiguration } from "./types";

/** A track you picked by hand. "off": subtitles turned off. */
export interface HandPick { language: string | null; title?: string | null; forced?: boolean; off?: boolean }
export interface HandPicks { audio?: HandPick; sub?: HandPick }
type Config = Partial<UserConfiguration> | null | undefined;

// ISO 639: two letters and the older three-letter codes ("ger") to the three letters Jellyfin uses.
const CODES = new Map("aa:aar ab:abk ae:ave af:afr ak:aka am:amh an:arg ar:ara as:asm av:ava ay:aym az:aze ba:bak be:bel bg:bul bi:bis bm:bam bn:ben bo:bod br:bre bs:bos ca:cat ce:che ch:cha co:cos cr:cre cs:ces cu:chu cv:chv cy:cym da:dan de:deu dv:div dz:dzo ee:ewe el:ell en:eng eo:epo es:spa et:est eu:eus fa:fas ff:ful fi:fin fj:fij fo:fao fr:fra fy:fry ga:gle gd:gla gl:glg gn:grn gu:guj gv:glv ha:hau he:heb hi:hin ho:hmo hr:hrv ht:hat hu:hun hy:hye hz:her ia:ina id:ind ie:ile ig:ibo ii:iii ik:ipk io:ido is:isl it:ita iu:iku ja:jpn jv:jav ka:kat kg:kon ki:kik kj:kua kk:kaz kl:kal km:khm kn:kan ko:kor kr:kau ks:kas ku:kur kv:kom kw:cor ky:kir la:lat lb:ltz lg:lug li:lim ln:lin lo:lao lt:lit lu:lub lv:lav mg:mlg mh:mah mi:mri mk:mkd ml:mal mn:mon mr:mar ms:msa mt:mlt my:mya na:nau nb:nob nd:nde ne:nep ng:ndo nl:nld nn:nno no:nor nr:nbl nv:nav ny:nya oc:oci oj:oji om:orm or:ori os:oss pa:pan pi:pli pl:pol ps:pus pt:por qu:que rm:roh rn:run ro:ron ru:rus rw:kin sa:san sc:srd sd:snd se:sme sg:sag sh:hbs si:sin sk:slk sl:slv sm:smo sn:sna so:som sq:sqi sr:srp ss:ssw st:sot su:sun sv:swe sw:swa ta:tam te:tel tg:tgk th:tha ti:tir tk:tuk tl:tgl tn:tsn to:ton tr:tur ts:tso tt:tat tw:twi ty:tah ug:uig uk:ukr ur:urd uz:uzb ve:ven vi:vie vo:vol wa:wln wo:wol xh:xho yi:yid yo:yor za:zha zh:zho zu:zul alb:sqi arm:hye baq:eus bur:mya chi:zho cze:ces dut:nld fre:fra geo:kat ger:deu gre:ell ice:isl mac:mkd mao:mri may:msa per:fas rum:ron slo:slk tib:bod wel:cym".split(" ").map((x) => x.split(":") as [string, string]));
function code(language: string | null | undefined): string {
  const l = (language ?? "").trim().toLowerCase().split(/[-_]/)[0];
  if (!l || ["und", "unknown", "undetermined", "mul", "zxx"].includes(l)) return "";
  return CODES.get(l) ?? l;
}
const same = (a: string | null | undefined, b: string | null | undefined) => code(a) === code(b);

/** Sorts by several yes/no questions, the first one that differs decides; otherwise the file's order. */
const ranked = (list: MediaStream[], ...by: ((s: MediaStream) => boolean | undefined)[]) =>
  [...list].sort((a, b) => { for (const f of by) { const d = Number(!!f(b)) - Number(!!f(a)); if (d) return d; } return 0; });

/** A subtitle with only a part of what's said: signs, songs, or the forced lines. */
function partial(s: MediaStream): boolean {
  const title = s.Title ?? "";
  if (/dialog|\bfull\b/i.test(title)) return false;
  return !!s.IsForced || /\b(signs?|songs?|karaoke|lyrics|forced|s\s?&\s?s)\b/i.test(title);
}

/** The dialogue in the same language, when `index` only has signs and songs and the file has both. */
function withDialogue(subs: MediaStream[], index: number | undefined): number | undefined {
  const now = subs.find((s) => s.Index === index);
  if (!now || !partial(now)) return index;
  const full = subs.filter((s) => same(s.Language, now.Language) && !partial(s) && !/comment/i.test(s.Title ?? ""));
  return ranked(full, (s) => !s.IsHearingImpaired && !/\b(sdh|cc)\b/i.test(s.Title ?? ""), (s) => /dialog|\bfull\b/i.test(s.Title ?? ""), (s) => s.IsDefault)[0]?.Index ?? index;
}

/** The track of `list` that's most like the one picked by hand; the server's own pick when that fits as well. */
function like(list: MediaStream[], pick: HandPick, server: number | undefined): MediaStream | undefined {
  return ranked(list.filter((s) => same(s.Language, pick.language)),
    (s) => !!pick.title && s.Title === pick.title, (s) => partial(s) === partial({ Title: pick.title, IsForced: pick.forced } as MediaStream), (s) => !!s.IsForced === !!pick.forced, (s) => s.Index === server, (s) => s.IsDefault)[0];
}

/** What Jellyfin picks when no sound track is in the preferred language (MediaStreamSelector.cs). */
function fileDefault(audio: MediaStream[], config: Config): number | undefined {
  const sorted = ranked(audio, (s) => s.IsForced, (s) => s.IsDefault, (s) => s.SupportsExternalStream, (s) => s.IsTextSubtitleStream, (s) => s.IsExternal);
  return ((config?.PlayDefaultAudioTrack ?? true) && sorted.find((s) => s.IsDefault) || sorted[0])?.Index;
}

/** Jellyfin's "Smart" subtitles, the only mode that depends on the sound's language (MediaStreamSelector.cs). */
function smartSubtitle(subs: MediaStream[], preferred: string, audio: string | null | undefined): number {
  const match = (s: MediaStream) => same(s.Language, preferred), unknown = (s: MediaStream) => !code(s.Language);
  const sorted = ranked(subs, (s) => s.IsExternal, (s) => s.IsDefault, (s) => !s.IsForced && match(s), (s) => s.IsForced && match(s), (s) => s.IsForced && unknown(s), (s) => s.IsForced);
  const pick = same(audio, preferred) ? ranked(sorted.filter((s) => s.IsForced && (match(s) || unknown(s))), match)[0] : sorted.find(match);
  return pick?.Index ?? -1;
}

export function chooseTracks(
  streams: MediaStream[],
  /** What the server picked (sub: undefined or -1 is off). */
  server: { audio?: number; sub?: number },
  /** Picked for this very title. */
  picked: { audio?: number; sub?: number },
  config: Config,
  hand: HandPicks = {},
): { audio?: number; sub?: number } {
  const sounds = streams.filter((s) => s.Type === "Audio"), subs = streams.filter((s) => s.Type === "Subtitle");
  const language = (index: number | undefined) => sounds.find((s) => s.Index === index)?.Language;

  let audio = server.audio;
  const wanted = config?.AudioLanguagePreference ?? "";
  const byHand = hand.audio && like(sounds, hand.audio, server.audio);
  if (picked.audio !== undefined) audio = picked.audio;
  else if (byHand) audio = byHand.Index;
  else if (wanted && wanted.toLowerCase() !== "originallanguage" && !sounds.some((s) => same(s.Language, wanted))
    // (Another track than the file's default: the server remembers it as your choice for this title.)
    && (server.audio === undefined || server.audio === fileDefault(sounds, config))) {
    audio = ranked(sounds.filter((s) => same(s.Language, "eng")), (s) => !/comment|descri/i.test(s.Title ?? ""), (s) => s.IsDefault)[0]?.Index ?? audio;
  }

  let sub = server.sub;
  const subByHand = hand.sub && !hand.sub.off ? like(subs, hand.sub, server.sub) : undefined;
  if (picked.sub !== undefined) sub = picked.sub;
  else if (hand.sub?.off) sub = -1;
  else if (subByHand) sub = subByHand.Index;
  else if (config?.SubtitleMode === "Smart" && config.SubtitleLanguagePreference && picked.audio === undefined && audio !== server.audio
    && (server.sub ?? -1) === smartSubtitle(subs, config.SubtitleLanguagePreference, language(server.audio))) {
    sub = smartSubtitle(subs, config.SubtitleLanguagePreference, language(audio));
  }
  // Signs only are what's asked for with "Only forced", and with Smart when the sound is in your own language.
  const asked = config?.SubtitleMode === "OnlyForced" || (config?.SubtitleMode === "Smart" && !!config.SubtitleLanguagePreference && same(language(audio), config.SubtitleLanguagePreference));
  if (picked.sub === undefined && !hand.sub?.off && !subByHand && !asked) sub = withDialogue(subs, sub);
  return { audio, sub };
}

// What you picked by hand, per account and show (or film), kept on this device. A pick stops counting
// once you change the language settings it was made under.
interface Stored extends HandPicks { audioUnder?: string; subUnder?: string }
const under = (config: Config) => ({
  audio: `${config?.AudioLanguagePreference ?? ""}|${config?.PlayDefaultAudioTrack ?? true}`,
  sub: `${config?.SubtitleLanguagePreference ?? ""}|${config?.SubtitleMode ?? ""}`,
});
const KEEP = 300;
const place = (user: string) => `track-picks-${user}`;
const inMemory = new Map<string, string>();
function read(user: string): [string, Stored][] {
  try { return JSON.parse((typeof localStorage === "undefined" ? inMemory.get(place(user)) : localStorage.getItem(place(user))) ?? "[]"); } catch { return []; }
}
export function handPicks(user: string | null | undefined, title: string, config: Config): HandPicks {
  const found = user && read(user).find(([id]) => id === title)?.[1], now = under(config);
  if (!found) return {};
  return {
    audio: (config?.RememberAudioSelections ?? true) && found.audioUnder === now.audio ? found.audio : undefined,
    sub: (config?.RememberSubtitleSelections ?? true) && found.subUnder === now.sub ? found.sub : undefined,
  };
}
export function rememberPick(user: string | null | undefined, title: string, config: Config, pick: HandPicks) {
  if (!user) return;
  const all = read(user), now = under(config);
  const entry: Stored = { ...all.find(([id]) => id === title)?.[1] };
  if (pick.audio) { entry.audio = pick.audio; entry.audioUnder = now.audio; }
  if (pick.sub) { entry.sub = pick.sub; entry.subUnder = now.sub; }
  const text = JSON.stringify([[title, entry], ...all.filter(([id]) => id !== title)].slice(0, KEEP));
  try { if (typeof localStorage === "undefined") inMemory.set(place(user), text); else localStorage.setItem(place(user), text); } catch { /* full: only not remembered */ }
}
export const pickOf = (s: MediaStream | undefined): HandPick => s ? { language: s.Language ?? null, title: s.Title ?? null, forced: !!s.IsForced } : { language: null, off: true };
