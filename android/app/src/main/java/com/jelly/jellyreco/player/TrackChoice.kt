package com.jelly.jellyreco.player

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** A track, under Jellyfin's own names. */
@Serializable
data class MediaStream(
    @SerialName("Type") val type: String? = null,
    @SerialName("Index") val index: Int = 0,
    @SerialName("Codec") val codec: String? = null,
    @SerialName("Language") val language: String? = null,
    @SerialName("Title") val title: String? = null,
    @SerialName("DisplayTitle") val displayTitle: String? = null,
    @SerialName("IsDefault") val isDefault: Boolean? = null,
    @SerialName("IsForced") val isForced: Boolean? = null,
    @SerialName("IsHearingImpaired") val isHearingImpaired: Boolean? = null,
    @SerialName("IsExternal") val isExternal: Boolean? = null,
    @SerialName("IsTextSubtitleStream") val isTextSubtitleStream: Boolean? = null,
    @SerialName("SupportsExternalStream") val supportsExternalStream: Boolean? = null,
    @SerialName("VideoRangeType") val videoRangeType: String? = null,
    @SerialName("Width") val width: Int? = null,
    @SerialName("Height") val height: Int? = null,
    @SerialName("Profile") val profile: String? = null,
    @SerialName("BitDepth") val bitDepth: Int? = null,
    @SerialName("RealFrameRate") val realFrameRate: Float? = null,
    @SerialName("AverageFrameRate") val averageFrameRate: Float? = null,
    @SerialName("Channels") val channels: Int? = null,
    @SerialName("ChannelLayout") val channelLayout: String? = null,
    @SerialName("SampleRate") val sampleRate: Int? = null,
    @SerialName("BitRate") val bitRate: Long? = null,
    @SerialName("DeliveryMethod") val deliveryMethod: String? = null,
    @SerialName("DeliveryUrl") val deliveryUrl: String? = null,
) {
    val isAudio get() = type == "Audio"
    val isSubtitle get() = type == "Subtitle"
}

@Serializable
data class UserConfiguration(
    @SerialName("AudioLanguagePreference") val audioLanguagePreference: String? = null,
    @SerialName("PlayDefaultAudioTrack") val playDefaultAudioTrack: Boolean? = null,
    @SerialName("SubtitleLanguagePreference") val subtitleLanguagePreference: String? = null,
    @SerialName("SubtitleMode") val subtitleMode: String? = null,
    @SerialName("RememberAudioSelections") val rememberAudioSelections: Boolean? = null,
    @SerialName("RememberSubtitleSelections") val rememberSubtitleSelections: Boolean? = null,
    @SerialName("DisplayMissingEpisodes") val displayMissingEpisodes: Boolean? = null,
    @SerialName("EnableNextEpisodeAutoPlay") val autoPlayNext: Boolean? = null,
    @SerialName("HidePlayedInLatest") val hidePlayedInLatest: Boolean? = null,
    @SerialName("DisplayCollectionsView") val displayCollections: Boolean? = null,
    @SerialName("LatestItemsExcludes") val latestItemsExcludes: List<String>? = null,
    @SerialName("MyMediaExcludes") val myMediaExcludes: List<String>? = null,
    @SerialName("OrderedViews") val orderedViews: List<String>? = null,
)

/**
 * Which sound track and subtitle a video starts with: the same rules as the iPhone app's TrackChoice.swift
 * and the PC app's tracks.ts. track_cases.json, taken from the iPhone app at every build, checks all three.
 */
object TrackChoice {
    /** subtitle null or -1: off. */
    data class Tracks(val audio: Int? = null, val subtitle: Int? = null)

    /** A track picked by hand. `off`: subtitles turned off. */
    @Serializable
    data class Pick(val language: String? = null, val title: String? = null, val forced: Boolean = false, val off: Boolean = false) {
        constructor(s: MediaStream) : this(s.language, s.title, s.isForced ?: false)
    }

    data class Picks(val audio: Pick? = null, val subtitle: Pick? = null)

    fun choose(
        streams: List<MediaStream>, server: Tracks, picked: Tracks, config: UserConfiguration?, hand: Picks = Picks(),
    ): Tracks {
        val sounds = streams.filter { it.isAudio }
        val subtitles = streams.filter { it.isSubtitle }
        fun language(index: Int?) = sounds.firstOrNull { it.index == index }?.language

        var audio = server.audio
        val wanted = config?.audioLanguagePreference ?: ""
        val handAudio = hand.audio?.let { like(sounds, it, server.audio) }
        if (picked.audio != null) {
            audio = picked.audio
        } else if (handAudio != null) {
            audio = handAudio.index
        } else if (wanted.isNotEmpty() && wanted.lowercase() != "originallanguage" && sounds.none { same(it.language, wanted) } &&
            // (Another track than the file's default: the server remembers it as your choice for this title.)
            (server.audio == null || server.audio == fileDefault(sounds, config))
        ) {
            val english = sounds.filter { same(it.language, "eng") }
            audio = ranked(english, { !isCommentary(it) }, { it.isDefault ?: false }).firstOrNull()?.index ?: audio
        }

        var subtitle = server.subtitle
        val handSubtitle = hand.subtitle?.let { like(subtitles, it, server.subtitle) }
        val preferred = config?.subtitleLanguagePreference ?: ""
        if (picked.subtitle != null) {
            subtitle = picked.subtitle
        } else if (hand.subtitle?.off == true) {
            subtitle = -1
        } else if (handSubtitle != null) {
            subtitle = handSubtitle.index
        } else if (config?.subtitleMode == "Smart" && preferred.isNotEmpty() && picked.audio == null && audio != server.audio &&
            (server.subtitle ?: -1) == smartSubtitle(subtitles, preferred, language(server.audio))
        ) {
            subtitle = smartSubtitle(subtitles, preferred, language(audio))
        }
        // Signs only are what's asked for with "Only forced", and with Smart when the sound is in your own language.
        val asked = config?.subtitleMode == "OnlyForced" ||
            (config?.subtitleMode == "Smart" && preferred.isNotEmpty() && same(language(audio), preferred))
        val byHand = hand.subtitle?.off == true || handSubtitle != null
        if (picked.subtitle == null && !byHand && !asked) subtitle = withDialogue(subtitles, subtitle)
        return Tracks(audio, subtitle)
    }

    // Rules

    /** ISO 639: two letters and the older three-letter codes ("ger") to the three letters Jellyfin uses. */
    private val codes: Map<String, String> =
        (
            "aa:aar ab:abk ae:ave af:afr ak:aka am:amh an:arg ar:ara as:asm av:ava ay:aym az:aze ba:bak be:bel " +
                "bg:bul bi:bis bm:bam bn:ben bo:bod br:bre bs:bos ca:cat ce:che ch:cha co:cos cr:cre cs:ces cu:chu " +
                "cv:chv cy:cym da:dan de:deu dv:div dz:dzo ee:ewe el:ell en:eng eo:epo es:spa et:est eu:eus fa:fas " +
                "ff:ful fi:fin fj:fij fo:fao fr:fra fy:fry ga:gle gd:gla gl:glg gn:grn gu:guj gv:glv ha:hau he:heb " +
                "hi:hin ho:hmo hr:hrv ht:hat hu:hun hy:hye hz:her ia:ina id:ind ie:ile ig:ibo ii:iii ik:ipk io:ido " +
                "is:isl it:ita iu:iku ja:jpn jv:jav ka:kat kg:kon ki:kik kj:kua kk:kaz kl:kal km:khm kn:kan ko:kor " +
                "kr:kau ks:kas ku:kur kv:kom kw:cor ky:kir la:lat lb:ltz lg:lug li:lim ln:lin lo:lao lt:lit lu:lub " +
                "lv:lav mg:mlg mh:mah mi:mri mk:mkd ml:mal mn:mon mr:mar ms:msa mt:mlt my:mya na:nau nb:nob nd:nde " +
                "ne:nep ng:ndo nl:nld nn:nno no:nor nr:nbl nv:nav ny:nya oc:oci oj:oji om:orm or:ori os:oss pa:pan " +
                "pi:pli pl:pol ps:pus pt:por qu:que rm:roh rn:run ro:ron ru:rus rw:kin sa:san sc:srd sd:snd se:sme " +
                "sg:sag sh:hbs si:sin sk:slk sl:slv sm:smo sn:sna so:som sq:sqi sr:srp ss:ssw st:sot su:sun sv:swe " +
                "sw:swa ta:tam te:tel tg:tgk th:tha ti:tir tk:tuk tl:tgl tn:tsn to:ton tr:tur ts:tso tt:tat tw:twi " +
                "ty:tah ug:uig uk:ukr ur:urd uz:uzb ve:ven vi:vie vo:vol wa:wln wo:wol xh:xho yi:yid yo:yor za:zha " +
                "zh:zho zu:zul alb:sqi arm:hye baq:eus bur:mya chi:zho cze:ces dut:nld fre:fra geo:kat ger:deu gre:ell ice:isl " +
                "mac:mkd mao:mri may:msa per:fas rum:ron slo:slk tib:bod wel:cym"
            )
            .split(" ").associate { it.substringBefore(":") to it.substringAfter(":") }

    private val unknownCodes = setOf("", "und", "unknown", "undetermined", "mul", "zxx")

    private fun code(language: String?): String {
        val l = (language ?: "").trim().lowercase().takeWhile { it != '-' && it != '_' }
        return if (l in unknownCodes) "" else codes[l] ?: l
    }

    fun same(a: String?, b: String?) = code(a) == code(b)

    private fun isCommentary(s: MediaStream): Boolean {
        val title = (s.title ?: "").lowercase()
        return "comment" in title || "descri" in title
    }

    private fun says(title: String?, words: Regex) = words.containsMatchIn(title ?: "")
    private fun words(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)
    private val fullWords = words("""dialog|\bfull\b""")
    private val partWords = words("""\b(signs?|songs?|karaoke|lyrics|forced|s\s?&\s?s)\b""")
    private val commentWord = words("comment")
    private val sdhWords = words("""\b(sdh|cc)\b""")

    /** A subtitle with only a part of what's said: signs, songs, or the forced lines. */
    private fun partial(title: String?, forced: Boolean) = !says(title, fullWords) && (forced || says(title, partWords))
    private fun partial(s: MediaStream) = partial(s.title, s.isForced ?: false)

    /** The dialogue in the same language, when `index` only has signs and songs and the file has both. */
    private fun withDialogue(subtitles: List<MediaStream>, index: Int?): Int? {
        val now = subtitles.firstOrNull { it.index == index }?.takeIf { partial(it) } ?: return index
        val full = subtitles.filter { same(it.language, now.language) && !partial(it) && !says(it.title, commentWord) }
        return ranked(
            full,
            { !(it.isHearingImpaired ?: false) && !says(it.title, sdhWords) },
            { says(it.title, fullWords) },
            { it.isDefault ?: false },
        ).firstOrNull()?.index ?: index
    }

    /** Sorts by several yes/no questions, the first one that differs decides; otherwise the file's order. */
    private fun ranked(list: List<MediaStream>, vararg by: (MediaStream) -> Boolean): List<MediaStream> =
        list.sortedWith { a, b -> by.firstNotNullOfOrNull { q -> q(b).compareTo(q(a)).takeIf { it != 0 } } ?: 0 }

    /** The track that's most like the one picked by hand; the server's own pick when that fits as well. */
    private fun like(list: List<MediaStream>, pick: Pick, server: Int?): MediaStream? = ranked(
        list.filter { same(it.language, pick.language) },
        { !pick.title.isNullOrEmpty() && it.title == pick.title },
        { partial(it) == partial(pick.title, pick.forced) },
        { (it.isForced ?: false) == pick.forced },
        { it.index == server },
        { it.isDefault ?: false },
    ).firstOrNull()

    /** What Jellyfin picks when no sound track is in the preferred language (MediaStreamSelector.cs). */
    fun fileDefault(audio: List<MediaStream>, config: UserConfiguration?): Int? {
        val sorted = ranked(
            audio, { it.isForced ?: false }, { it.isDefault ?: false }, { it.supportsExternalStream ?: false },
            { it.isTextSubtitleStream ?: false }, { it.isExternal ?: false },
        )
        if (config?.playDefaultAudioTrack != false) sorted.firstOrNull { it.isDefault ?: false }?.let { return it.index }
        return sorted.firstOrNull()?.index
    }

    /** Jellyfin's "Smart" subtitles, the only mode that depends on the sound's language (MediaStreamSelector.cs). */
    private fun smartSubtitle(subtitles: List<MediaStream>, preferred: String, audio: String?): Int {
        val match = { s: MediaStream -> same(s.language, preferred) }
        val unknown = { s: MediaStream -> code(s.language).isEmpty() }
        val forced = { s: MediaStream -> s.isForced ?: false }
        val sorted = ranked(
            subtitles, { it.isExternal ?: false }, { it.isDefault ?: false }, { !forced(it) && match(it) },
            { forced(it) && match(it) }, { forced(it) && unknown(it) }, forced,
        )
        val pick = if (same(audio, preferred)) ranked(sorted.filter { forced(it) && (match(it) || unknown(it)) }, match).firstOrNull()
        else sorted.firstOrNull(match)
        return pick?.index ?: -1
    }
}
