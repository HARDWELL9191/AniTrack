import Foundation

/// Which sound track and subtitle a video starts with.
///
/// Jellyfin picks both from the account's settings (languages, "Play default audio track", subtitle
/// mode, remembered choices), and that's what plays. Three things come on top: what you changed by hand goes on
/// through the same show (sound and subtitles); when your language isn't in the file, English sound is next, and only
/// without English the file's default; and the full dialogue plays instead of a subtitle that only has the signs and
/// songs (many anime mark that one as default).
/// The PC app has the same rules (src/core/tracks.ts); tools/track_cases.json checks both.
enum TrackChoice {
    struct Tracks: Equatable {
        var audio: Int?
        /// nil or -1: off.
        var subtitle: Int?
    }

    /// A track picked by hand. `off`: subtitles turned off.
    struct Pick: Codable, Equatable {
        var language: String?
        var title: String?
        var forced = false
        var off = false

        init(_ stream: MediaStream) {
            language = stream.language; title = stream.title; forced = stream.isForced ?? false
        }
        init(language: String?, title: String? = nil, forced: Bool = false, off: Bool = false) {
            self.language = language; self.title = title; self.forced = forced; self.off = off
        }
    }

    struct Picks: Equatable {
        var audio: Pick?
        var subtitle: Pick?
    }

    static func choose(streams: [MediaStream], server: Tracks, picked: Tracks, config: UserConfiguration?,
                       hand: Picks = Picks()) -> Tracks {
        let sounds = streams.filter(\.isAudio), subtitles = streams.filter(\.isSubtitle)
        func language(_ index: Int?) -> String? { sounds.first { $0.index == index }?.language }

        var audio = server.audio
        let wanted = config?.audioLanguagePreference ?? ""
        if let index = picked.audio {
            audio = index
        } else if let match = hand.audio.flatMap({ like(sounds, $0, server.audio) }) {
            audio = match.index
        } else if !wanted.isEmpty, wanted.lowercased() != "originallanguage", !sounds.contains(where: { same($0.language, wanted) }),
                  // (Another track than the file's default: the server remembers it as your choice for this title.)
                  server.audio == nil || server.audio == fileDefault(sounds, config) {
            let english = sounds.filter { same($0.language, "eng") }
            audio = ranked(english, [{ !isCommentary($0) }, { $0.isDefault ?? false }]).first?.index ?? audio
        }

        var subtitle = server.subtitle
        if let index = picked.subtitle {
            subtitle = index
        } else if hand.subtitle?.off == true {
            subtitle = -1
        } else if let match = hand.subtitle.flatMap({ like(subtitles, $0, server.subtitle) }) {
            subtitle = match.index
        } else if config?.subtitleMode == "Smart", let preferred = config?.subtitleLanguagePreference, !preferred.isEmpty,
                  picked.audio == nil, audio != server.audio,
                  (server.subtitle ?? -1) == smartSubtitle(subtitles, preferred, audio: language(server.audio)) {
            subtitle = smartSubtitle(subtitles, preferred, audio: language(audio))
        }
        // Signs only are what's asked for with "Only forced", and with Smart when the sound is in your own language.
        let own = config?.subtitleLanguagePreference ?? ""
        let asked = config?.subtitleMode == "OnlyForced" || (config?.subtitleMode == "Smart" && !own.isEmpty && same(language(audio), own))
        let byHand = hand.subtitle?.off == true || hand.subtitle.flatMap({ like(subtitles, $0, server.subtitle) }) != nil
        if picked.subtitle == nil, !byHand, !asked { subtitle = withDialogue(subtitles, subtitle) }
        return Tracks(audio: audio, subtitle: subtitle)
    }

    // MARK: Rules

    /// ISO 639: two letters and the older three-letter codes ("ger") to the three letters Jellyfin uses.
    private static let codes: [String: String] = Dictionary(uniqueKeysWithValues:
        "aa:aar ab:abk ae:ave af:afr ak:aka am:amh an:arg ar:ara as:asm av:ava ay:aym az:aze ba:bak be:bel bg:bul bi:bis bm:bam bn:ben bo:bod br:bre bs:bos ca:cat ce:che ch:cha co:cos cr:cre cs:ces cu:chu cv:chv cy:cym da:dan de:deu dv:div dz:dzo ee:ewe el:ell en:eng eo:epo es:spa et:est eu:eus fa:fas ff:ful fi:fin fj:fij fo:fao fr:fra fy:fry ga:gle gd:gla gl:glg gn:grn gu:guj gv:glv ha:hau he:heb hi:hin ho:hmo hr:hrv ht:hat hu:hun hy:hye hz:her ia:ina id:ind ie:ile ig:ibo ii:iii ik:ipk io:ido is:isl it:ita iu:iku ja:jpn jv:jav ka:kat kg:kon ki:kik kj:kua kk:kaz kl:kal km:khm kn:kan ko:kor kr:kau ks:kas ku:kur kv:kom kw:cor ky:kir la:lat lb:ltz lg:lug li:lim ln:lin lo:lao lt:lit lu:lub lv:lav mg:mlg mh:mah mi:mri mk:mkd ml:mal mn:mon mr:mar ms:msa mt:mlt my:mya na:nau nb:nob nd:nde ne:nep ng:ndo nl:nld nn:nno no:nor nr:nbl nv:nav ny:nya oc:oci oj:oji om:orm or:ori os:oss pa:pan pi:pli pl:pol ps:pus pt:por qu:que rm:roh rn:run ro:ron ru:rus rw:kin sa:san sc:srd sd:snd se:sme sg:sag sh:hbs si:sin sk:slk sl:slv sm:smo sn:sna so:som sq:sqi sr:srp ss:ssw st:sot su:sun sv:swe sw:swa ta:tam te:tel tg:tgk th:tha ti:tir tk:tuk tl:tgl tn:tsn to:ton tr:tur ts:tso tt:tat tw:twi ty:tah ug:uig uk:ukr ur:urd uz:uzb ve:ven vi:vie vo:vol wa:wln wo:wol xh:xho yi:yid yo:yor za:zha zh:zho zu:zul alb:sqi arm:hye baq:eus bur:mya chi:zho cze:ces dut:nld fre:fra geo:kat ger:deu gre:ell ice:isl mac:mkd mao:mri may:msa per:fas rum:ron slo:slk tib:bod wel:cym"
        .split(separator: " ").map { pair in
            let p = pair.split(separator: ":")
            return (String(p[0]), String(p[1]))
        })

    private static func code(_ language: String?) -> String {
        let l = String((language ?? "").trimmingCharacters(in: .whitespaces).lowercased().prefix { $0 != "-" && $0 != "_" })
        if ["", "und", "unknown", "undetermined", "mul", "zxx"].contains(l) { return "" }
        return codes[l] ?? l
    }

    private static func same(_ a: String?, _ b: String?) -> Bool { code(a) == code(b) }

    private static func isCommentary(_ s: MediaStream) -> Bool {
        let title = (s.title ?? "").lowercased()
        return title.contains("comment") || title.contains("descri")
    }

    private static func says(_ title: String?, _ words: String) -> Bool {
        (title ?? "").range(of: words, options: [.regularExpression, .caseInsensitive]) != nil
    }
    private static let fullWords = #"dialog|\bfull\b"#

    /// A subtitle with only a part of what's said: signs, songs, or the forced lines.
    private static func partial(_ title: String?, forced: Bool) -> Bool {
        if says(title, fullWords) { return false }
        return forced || says(title, #"\b(signs?|songs?|karaoke|lyrics|forced|s\s?&\s?s)\b"#)
    }
    private static func partial(_ s: MediaStream) -> Bool { partial(s.title, forced: s.isForced ?? false) }

    /// The dialogue in the same language, when `index` only has signs and songs and the file has both.
    private static func withDialogue(_ subtitles: [MediaStream], _ index: Int?) -> Int? {
        guard let now = subtitles.first(where: { $0.index == index }), partial(now) else { return index }
        let full = subtitles.filter { same($0.language, now.language) && !partial($0) && !says($0.title, "comment") }
        return ranked(full, [
            { !($0.isHearingImpaired ?? false) && !says($0.title, #"\b(sdh|cc)\b"#) },
            { says($0.title, fullWords) }, { $0.isDefault ?? false },
        ]).first?.index ?? index
    }

    /// Sorts by several yes/no questions, the first one that differs decides; otherwise the file's order.
    private static func ranked(_ list: [MediaStream], _ by: [(MediaStream) -> Bool]) -> [MediaStream] {
        list.enumerated().sorted { a, b in
            for question in by {
                let x = question(a.element), y = question(b.element)
                if x != y { return x }
            }
            return a.offset < b.offset
        }.map(\.element)
    }

    /// The track that's most like the one picked by hand; the server's own pick when that fits as well.
    private static func like(_ list: [MediaStream], _ pick: Pick, _ server: Int?) -> MediaStream? {
        ranked(list.filter { same($0.language, pick.language) }, [
            { pick.title?.isEmpty == false && $0.title == pick.title },
            { partial($0) == partial(pick.title, forced: pick.forced) },
            { ($0.isForced ?? false) == pick.forced },
            { $0.index == server },
            { $0.isDefault ?? false },
        ]).first
    }

    /// What Jellyfin picks when no sound track is in the preferred language (MediaStreamSelector.cs).
    private static func fileDefault(_ audio: [MediaStream], _ config: UserConfiguration?) -> Int? {
        let sorted = ranked(audio, [
            { $0.isForced ?? false }, { $0.isDefault ?? false }, { $0.supportsExternalStream ?? false },
            { $0.isTextSubtitleStream ?? false }, { $0.isExternal ?? false },
        ])
        if config?.playDefaultAudioTrack ?? true, let marked = sorted.first(where: { $0.isDefault ?? false }) { return marked.index }
        return sorted.first?.index
    }

    /// Jellyfin's "Smart" subtitles, the only mode that depends on the sound's language (MediaStreamSelector.cs).
    private static func smartSubtitle(_ subtitles: [MediaStream], _ preferred: String, audio: String?) -> Int {
        let match = { (s: MediaStream) in same(s.language, preferred) }
        let unknown = { (s: MediaStream) in code(s.language).isEmpty }
        let forced = { (s: MediaStream) in s.isForced ?? false }
        let sorted = ranked(subtitles, [
            { $0.isExternal ?? false }, { $0.isDefault ?? false }, { !forced($0) && match($0) },
            { forced($0) && match($0) }, { forced($0) && unknown($0) }, forced,
        ])
        let pick = same(audio, preferred)
            ? ranked(sorted.filter { forced($0) && (match($0) || unknown($0)) }, [match]).first
            : sorted.first(where: match)
        return pick?.index ?? -1
    }
}

/// What you picked by hand, per account and show (or film), kept on this device. A pick stops
/// counting once you change the language settings it was made under.
enum TrackMemory {
    private struct Entry: Codable {
        var title: String
        var audio: TrackChoice.Pick?
        var audioUnder: String?
        var subtitle: TrackChoice.Pick?
        var subtitleUnder: String?
    }

    private static let limit = 300
    private static func key(_ user: String) -> String { "trackPicks.\(user)" }

    private static func read(_ user: String) -> [Entry] {
        UserDefaults.standard.data(forKey: key(user)).flatMap { try? JSONDecoder().decode([Entry].self, from: $0) } ?? []
    }

    private static func audioUnder(_ c: UserConfiguration?) -> String {
        "\(c?.audioLanguagePreference ?? "")|\(c?.playDefaultAudioTrack ?? true)"
    }
    private static func subtitleUnder(_ c: UserConfiguration?) -> String {
        "\(c?.subtitleLanguagePreference ?? "")|\(c?.subtitleMode ?? "")"
    }

    static func picks(user: String?, title: String, config: UserConfiguration?) -> TrackChoice.Picks {
        guard let user, let entry = read(user).first(where: { $0.title == title }) else { return .init() }
        return .init(
            audio: (config?.rememberAudioSelections ?? true) && entry.audioUnder == audioUnder(config) ? entry.audio : nil,
            subtitle: (config?.rememberSubtitleSelections ?? true) && entry.subtitleUnder == subtitleUnder(config) ? entry.subtitle : nil)
    }

    static func remember(user: String?, title: String, config: UserConfiguration?, _ picks: TrackChoice.Picks) {
        guard let user, picks != .init() else { return }
        var all = read(user)
        var entry = all.first { $0.title == title } ?? Entry(title: title)
        if let audio = picks.audio { entry.audio = audio; entry.audioUnder = audioUnder(config) }
        if let subtitle = picks.subtitle { entry.subtitle = subtitle; entry.subtitleUnder = subtitleUnder(config) }
        all.removeAll { $0.title == title }
        all.insert(entry, at: 0)
        if let data = try? JSONEncoder().encode(Array(all.prefix(limit))) { UserDefaults.standard.set(data, forKey: key(user)) }
    }
}
