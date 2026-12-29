package com.jelly.jellyreco.admin

import com.jelly.jellyreco.R
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

// Made from the iPhone app's own list (ServerSettingsViews.swift): the pages of jellyfin-web's dashboard, with the same names and explanations.

private typealias F = ConfigField
private typealias S = ConfigSection

object ServerSettings {

    val general = ConfigPage(title = "General", icon = R.drawable.ic_settings, context = listOf("languages"), sections = listOf(
        S("Settings", fields = listOf(
            F(Store.system, "ServerName", "Server name", Text, "Identifies this server. Defaults to the server's hostname."),
            F(Store.system, "UICulture", "Preferred display language", Select(options = fromContext("languages"), emptyAs = null),
              "The language of the server's own pages and messages."),
        )),
        S("Paths", fields = listOf(
            F(Store.system, "CachePath", "Cache path", Path(files = false), "Where cache files like images go. Leave blank for the server default."),
            F(Store.system, "MetadataPath", "Metadata path", Path(files = false), "Where downloaded artwork and metadata go."),
        )),
        S("Quick Connect", fields = listOf(
            F(Store.system, "QuickConnectAvailable", "Enable Quick Connect on this server", Toggle,
              "Sign in on a new device with a code from one that's already signed in."),
        )),
        S("Performance", fields = listOf(
            F(Store.system, "LibraryScanFanoutConcurrency", "Parallel library scan tasks limit", Number(min = 0.0),
              "The most tasks a library scan runs at once. 0 picks a limit from the CPU core count. Too high can cause problems with network drives."),
            F(Store.system, "ParallelImageEncodingLimit", "Parallel image encoding limit", Number(min = 0.0),
              "The most image encodings at once. 0 picks a limit from the CPU core count."),
        )),
        S("More server options", footer = "Options jellyfin-web doesn't show (they're normally only in the server's config file).", fields = listOf(
            F(Store.system, "LibraryMetadataRefreshConcurrency", "Parallel metadata refreshes", Number(min = 0.0),
              "0 picks a limit from the CPU core count.", show = has(Store.system, "LibraryMetadataRefreshConcurrency")),
            F(Store.system, "ActivityLogRetentionDays", "Keep activity for (days)", Number(min = 0.0, nullable = true, placeholder = "Forever"),
              show = has(Store.system, "ActivityLogRetentionDays")),
            F(Store.system, "LogFileRetentionDays", "Keep log files for (days)", Number(min = 1.0), show = has(Store.system, "LogFileRetentionDays")),
            F(Store.system, "EnableMetrics", "Prometheus metrics", Toggle, "Serve server metrics at /metrics.", show = has(Store.system, "EnableMetrics")),
            F(Store.system, "EnableSlowResponseWarning", "Log slow responses", Toggle, show = has(Store.system, "EnableSlowResponseWarning")),
            F(Store.system, "SlowResponseThresholdMs", "Slow response threshold (ms)", Number(min = 0.0),
              show = { it.value(Store.system, "SlowResponseThresholdMs") != null && ((it.value(Store.system, "EnableSlowResponseWarning")).truth()) }),
            F(Store.system, "InactiveSessionThreshold", "Stop inactive sessions after (minutes)", Number(min = 0.0), "0 never stops them.",
              show = has(Store.system, "InactiveSessionThreshold")),
            F(Store.system, "EnableLegacyAuthorization", "Accept old clients' authorization", Toggle,
              "Lets old apps sign requests with api_key or X-Emby-Token.", show = has(Store.system, "EnableLegacyAuthorization")),
        )),
    ))

    val branding = ConfigPage(title = "Branding", icon = R.drawable.ic_palette, sections = listOf(
        S("Splash screen", fields = listOf(
            F(Store.branding, "SplashscreenEnabled", "Enable the splash screen image", Toggle),
            F(Store.branding, "splash", "Splash image", Splash),
        )),
        S("Text and style", fields = listOf(
            F(Store.branding, "LoginDisclaimer", "Login disclaimer", Multiline, "Shown at the bottom of the sign-in page."),
            F(Store.branding, "CustomCss", "Custom CSS code", Multiline, "Your own CSS for theming the web interface."),
        )),
    ))

    val display = ConfigPage(title = "Display", icon = R.drawable.ic_display, sections = listOf(
        S("Display", fields = listOf(
            F(Store.metadata, "UseFileCreationTimeForDateAdded", "Date added behavior for new content",
              Select(options = fixed(o((JsonPrimitive(false), "Use date scanned into the library"), (JsonPrimitive(true), "Use file creation date"))), emptyAs = null),
              "A date from the metadata is always used first."),
            F(Store.system, "EnableFolderView", "Display a folder view to show plain media folders", Toggle, "Shows your folders next to your libraries."),
            F(Store.system, "DisplaySpecialsWithinSeasons", "Display specials within the seasons they aired in", Toggle),
            F(Store.system, "EnableGroupingMoviesIntoCollections", "Group movies into collections", Toggle, "Movies in a collection show as one item in movie lists."),
            F(Store.system, "EnableGroupingShowsIntoCollections", "Group shows into collections", Toggle, "Shows in a collection show as one item in show lists.",
              show = has(Store.system, "EnableGroupingShowsIntoCollections")),
            F(Store.system, "EnableExternalContentInSuggestions", "Enable external content in suggestions", Toggle,
              "Lets internet trailers and live TV programs appear in suggestions."),
        )),
    ))

    val metadata = ConfigPage(title = "Metadata", icon = R.drawable.ic_image, context = listOf("cultures", "countries"), sections = listOf(
        S("Preferred metadata language", footer = "Defaults for new libraries; each library can have its own.", fields = listOf(
            F(Store.system, "PreferredMetadataLanguage", "Language", Select(options = fromContext("cultures", leading = listOf(ConfigOption(JsonNull, "Default"))), emptyAs = null)),
            F(Store.system, "MetadataCountryCode", "Country/Region", Select(options = fromContext("countries", leading = listOf(ConfigOption(JsonNull, "Default"))), emptyAs = null)),
        )),
        S("Chapter images", fields = listOf(
            F(Store.system, "DummyChapterDuration", "Interval (seconds)", Number(min = 0.0),
              "Time between generated chapters for videos without any. 0 turns this off. Doesn't change existing chapters."),
            F(Store.system, "ChapterImageResolution", "Resolution", Select(options = fixed(resolutions), emptyAs = null),
              "The size of extracted chapter images. Doesn't change existing ones."),
        )),
    ))

    val nfo = ConfigPage(title = "NFO settings", icon = R.drawable.ic_doc,
                                intro = "Changes apply to content added from now on. To turn NFO files on or off, edit a library and find Metadata savers.",
                                context = listOf("users"), sections = listOf(
        S("NFO", fields = listOf(
            F(Store.xbmcmetadata, "UserId", "Save user watch data to NFO files for",
              Select(options = fromContext("users", leading = listOf(ConfigOption(JsonNull, "None"))), emptyAs = null),
              "Saves watch data into NFO files for other apps (like Kodi) to use."),
            F(Store.xbmcmetadata, "SaveImagePathsInNfo", "Save image paths within NFO files", Toggle,
              "Recommended if your image file names don't follow Kodi's naming."),
            F(Store.xbmcmetadata, "EnablePathSubstitution", "Enable path substitution", Toggle, "Rewrites image paths with the server's path substitutions."),
            F(Store.xbmcmetadata, "EnableExtraThumbsDuplication", "Copy extrafanart to extrathumbs", Toggle, "Saves images to both, for the most Kodi skins."),
        )),
    ))

    val transcoding = ConfigPage(title = "Transcoding", icon = R.drawable.ic_chip, sections = listOf(
        S("Hardware acceleration", fields = listOf(
            F(Store.encoding, "warn", "Enabling hardware acceleration may cause instability in some environments. Make sure the server's operating system and video drivers are fully up to date. If video doesn't play after enabling this, change it back to None.", Note(warn = true)),
            F(Store.encoding, "HardwareAccelerationType", "Hardware acceleration", Select(options = fixed(HW.types), emptyAs = JsonPrimitive("none")),
              "Hardware acceleration requires additional configuration on the server (see jellyfin.org/docs → Hardware Acceleration)."),
            F(Store.encoding, "VaapiDevice", "VA-API device", Text, "The render node used for hardware acceleration, e.g. /dev/dri/renderD128.", show = HW::only("vaapi")),
            F(Store.encoding, "QsvDevice", "QSV device", Text,
              "The device for Intel QSV on a multi-GPU system. On Linux, the render node (e.g. /dev/dri/renderD128); on Windows, the device index starting from 0. Leave blank unless you know what you're doing.",
              show = HW::only("qsv")),
        )),
        S("Enable hardware decoding for", show = HW::on, fields = listOf(
            F(Store.encoding, "HardwareDecodingCodecs", "Hardware decoding", Switches(HW::decodeSwitches)),
            F(Store.encoding, "EnableEnhancedNvdecDecoder", "Enable enhanced NVDEC decoder", Toggle, "Turn this off to use CUVID if you get decoding errors.", show = HW::only("nvenc")),
            F(Store.encoding, "PreferSystemNativeHwDecoder", "Prefer OS native DXVA or VA-API hardware decoders", Toggle, show = HW::only("qsv")),
        )),
        S("Hardware encoding options", show = HW::on, fields = listOf(
            F(Store.encoding, "EnableHardwareEncoding", "Enable hardware encoding", Toggle),
            F(Store.encoding, "EnableIntelLowPowerH264HwEncoder", "Enable Intel Low-Power H.264 hardware encoder", Toggle, show = HW::only("qsv", "vaapi")),
            F(Store.encoding, "EnableIntelLowPowerHevcHwEncoder", "Enable Intel Low-Power HEVC hardware encoder", Toggle,
              "Low-power encoding avoids unnecessary CPU-GPU sync. On Linux, turn these off if the i915 HuC firmware isn't configured.", show = HW::only("qsv", "vaapi")),
        )),
        S("Encoding format options", footer = "The video formats Jellyfin may transcode to. It uses software encoding when hardware acceleration for a format isn't available. H.264 is always allowed.", fields = listOf(
            F(Store.encoding, "AllowHevcEncoding", "Allow encoding in HEVC format", Toggle),
            F(Store.encoding, "AllowAv1Encoding", "Allow encoding in AV1 format", Toggle, show = has(Store.encoding, "AllowAv1Encoding")),
        )),
        S("VPP tone mapping", show = HW::only("qsv", "vaapi"), fields = listOf(
            F(Store.encoding, "EnableVppTonemapping", "Enable VPP tone mapping", Toggle,
              "Intel driver tone mapping. Works only on certain hardware with HDR10 video; takes priority over the OpenCL tone mapping."),
            F(Store.encoding, "VppTonemappingBrightness", "VPP tone mapping brightness gain", Number(min = 0.0, max = 100.0, integer = false), "Recommended: 16."),
            F(Store.encoding, "VppTonemappingContrast", "VPP tone mapping contrast gain", Number(min = 1.0, max = 2.0, integer = false), "Recommended: 1."),
        )),
        S("VideoToolbox tone mapping", show = HW::only("videotoolbox"), fields = listOf(
            F(Store.encoding, "EnableVideoToolboxTonemapping", "Enable VideoToolbox tone mapping", Toggle,
              "Works with HDR10, HDR10+ and HLG, not Dolby Vision profile 5. Takes priority over the Metal tone mapping."),
        )),
        S("Tone mapping", show = { HW.current(it) == "none" || HW.accel(it) }, fields = listOf(
            F(Store.encoding, "EnableTonemapping", "Enable tone mapping", Toggle,
              "Converts HDR video to SDR while keeping detail and color. Works with 10-bit HDR10, HLG and Dolby Vision, and needs the matching GPU compute runtime.",
              show = HW::accel),
            F(Store.encoding, "TonemappingAlgorithm", "Tone mapping algorithm", Select(options = fixed(s(listOf(("none", "None"), ("clip", "Clip"), ("linear", "Linear"),
                ("gamma", "Gamma"), ("reinhard", "Reinhard"), ("hable", "Hable"), ("mobius", "Mobius"), ("bt2390", "BT.2390")))), emptyAs = null),
              "If you're not sure, keep the default. Recommended: BT.2390."),
            F(Store.encoding, "TonemappingMode", "Tone mapping mode", Select(options = fixed(s(listOf(("auto", "Auto"), ("max", "MAX"), ("rgb", "RGB"), ("lum", "LUM"), ("itp", "ITP")))), emptyAs = null),
              "If highlights look blown out, try RGB.", show = HW::accel),
            F(Store.encoding, "TonemappingRange", "Tone mapping range", Select(options = fixed(s(listOf(("auto", "Auto"), ("tv", "TV"), ("pc", "PC")))), emptyAs = null),
              "The output color range. Auto is the same as the input."),
            F(Store.encoding, "TonemappingDesat", "Tone mapping desat", Number(min = 0.0, integer = false), "Desaturates highlights brighter than this. Recommended: 0 (off)."),
            F(Store.encoding, "TonemappingPeak", "Tone mapping peak", Number(min = 0.0, integer = false), "Overrides the video's own peak value. Default: 100 (1000 nits)."),
            F(Store.encoding, "TonemappingParam", "Tone mapping param", Number(min = 0.0, nullable = true, integer = false), "Tunes the algorithm. Usually leave it blank."),
        )),
        S("Transcoding", fields = listOf(
            F(Store.encoding, "EncodingThreadCount", "Transcoding thread count",
              Select(options = fixed(listOf(ConfigOption(JsonPrimitive(-1), "Auto")) + (1..16).map { ConfigOption(JsonPrimitive(it), "$it") } + listOf(ConfigOption(JsonPrimitive(0), "Max"))), emptyAs = null),
              "The most threads a transcode may use. Fewer threads lower CPU use but may not keep up with playback."),
            F(Store.encoding, "EncoderAppPathDisplay", "FFmpeg path", ReadOnly, "Set on the server (in its config or with --ffmpeg)."),
            F(Store.encoding, "TranscodingTempPath", "Transcode path", Path(files = false), "Where transcoded files for clients go. Leave blank for the server default."),
            F(Store.encoding, "FallbackFontPath", "Fallback font folder", Path(files = false), "Fonts some clients use to render subtitles."),
            F(Store.encoding, "EnableFallbackFont", "Enable fallback fonts", Toggle, "Custom fonts that can fix wrongly rendered subtitles."),
            F(Store.encoding, "EnableAudioVbr", "Enable VBR audio encoding", Toggle,
              "Better quality for the bitrate, but in rare cases can cause buffering or compatibility problems.", show = has(Store.encoding, "EnableAudioVbr")),
            F(Store.encoding, "DownMixAudioBoost", "Audio boost when downmixing", Number(min = 0.5, max = 3.0, integer = false), "1 keeps the original volume."),
            F(Store.encoding, "DownMixStereoAlgorithm", "Stereo downmix algorithm", Select(options = fixed(s(listOf(("None", "None"), ("Dave750", "Dave750"),
                ("NightmodeDialogue", "NightmodeDialogue"), ("Rfc7845", "RFC7845"), ("Ac4", "AC-4")))), emptyAs = null),
              "How multi-channel audio is mixed down to stereo.", show = has(Store.encoding, "DownMixStereoAlgorithm")),
            F(Store.encoding, "HlsAudioSeekStrategy", "Audio seek strategy", Select(options = fixed(s(listOf(("TrimCopiedAudio", "TrimCopiedAudio"), ("TranscodeAudio", "TranscodeAudio")))), emptyAs = null),
              "How audio is handled when seeking in HLS streams.", show = has(Store.encoding, "HlsAudioSeekStrategy")),
            F(Store.encoding, "MaxMuxingQueueSize", "Max muxing queue size", Number(min = 0.0),
              "Packets buffered while waiting for all streams to start. Raise it if FFmpeg logs \"Too many packets buffered for output stream\". Recommended: 2048."),
            F(Store.encoding, "EncoderPreset", "Encoding preset", Select(options = fixed(s(listOf(("auto", "Auto"), ("veryslow", "veryslow"), ("slower", "slower"), ("slow", "slow"),
                ("medium", "medium"), ("fast", "fast"), ("faster", "faster"), ("veryfast", "veryfast"), ("superfast", "superfast"), ("ultrafast", "ultrafast")))), emptyAs = JsonPrimitive("auto")),
              "Faster improves performance, slower improves quality."),
            F(Store.encoding, "H265Crf", "H.265 encoding CRF", Number(min = 0.0, max = 51.0)),
            F(Store.encoding, "H264Crf", "H.264 encoding CRF", Number(min = 0.0, max = 51.0),
              "Quality for the x264/x265 software encoders, 0–51: lower is better quality and bigger files. 18–28 is sensible; x264's default is 23, x265's 28. Hardware encoders don't use this."),
            F(Store.encoding, "DeinterlaceMethod", "Deinterlacing method", Select(options = fixed(s(listOf(("yadif", "Yet Another DeInterlacing Filter (YADIF)"),
                ("bwdif", "Bob Weaver DeInterlacing Filter (BWDIF)")))), emptyAs = null),
              "For software transcoding of interlaced video. With hardware deinterlacing available, that's used instead."),
            F(Store.encoding, "DeinterlaceDoubleRate", "Double the frame rate when deinterlacing", Toggle, "\"Bob\" deinterlacing: full motion like interlaced video on a TV."),
            F(Store.encoding, "EnableSubtitleExtraction", "Allow subtitle extraction on the fly", Toggle,
              "Embedded subtitles are extracted and sent as text to avoid transcoding video. Can stall playback while extracting on some systems; turn off to burn them in instead."),
            F(Store.encoding, "EnableThrottling", "Throttle transcodes", Toggle,
              "Pause a transcode once it's far enough ahead of playback, to use fewer resources. Turn off if you get playback problems."),
            F(Store.encoding, "EnableSegmentDeletion", "Delete segments", Toggle,
              "Delete old segments once the client has them, so the whole transcode isn't stored on disk. Turn off if you get playback problems."),
            F(Store.encoding, "ThrottleDelaySeconds", "Throttle after (seconds)", Number(min = 10.0, max = 3600.0),
              "Must be long enough for the client to keep a healthy buffer. Only with throttling on."),
            F(Store.encoding, "SegmentKeepSeconds", "Time to keep segments (seconds)", Number(min = 10.0, max = 3600.0),
              "How long segments are kept after the client downloads them. Only with segment deletion on."),
        )),
    ))

    val resume = ConfigPage(title = "Resume", icon = R.drawable.ic_resume, sections = listOf(
        S("Resume", fields = listOf(
            F(Store.system, "MinResumePct", "Minimum resume percentage", Number(min = 0.0, max = 100.0), "Titles stopped before this count as unplayed."),
            F(Store.system, "MaxResumePct", "Maximum resume percentage", Number(min = 1.0, max = 100.0), "Titles stopped after this count as fully played."),
            F(Store.system, "MinAudiobookResume", "Minimum audiobook resume (minutes)", Number(min = 0.0, max = 100.0), "Audiobooks stopped before this count as unplayed."),
            F(Store.system, "MaxAudiobookResume", "Audiobook remaining minutes to resume", Number(min = 1.0, max = 100.0),
              "Audiobooks stopped with less than this left count as fully played."),
            F(Store.system, "MinResumeDurationSeconds", "Minimum resume duration (seconds)", Number(min = 0.0), "The shortest video that saves where you stopped."),
        )),
    ))

    val streaming = ConfigPage(title = "Streaming", icon = R.drawable.ic_stream, sections = listOf(
        S("Streaming", fields = listOf(
            F(Store.system, "RemoteClientBitrateLimit", "Internet streaming bitrate limit (Mbps)",
              Number(min = 0.0, max = 2147.25, scale = 1000000.0, integer = false, placeholder = "No limit"),
              "An optional per-stream limit for devices outside your network, so they don't ask for more than your upload can handle. May make the server transcode more. Blank or 0 = no limit."),
        )),
    ))

    val trickplay = ConfigPage(title = "Trickplay", icon = R.drawable.ic_photos, sections = listOf(
        S("Trickplay", fields = listOf(
            F(Store.system, "TrickplayOptions.EnableHwAcceleration", "Enable hardware decoding", Toggle),
            F(Store.system, "TrickplayOptions.EnableHwEncoding", "Enable hardware accelerated MJPEG encoding", Toggle,
              "Only with QSV, VA-API, VideoToolbox and RKMPP.", show = has(Store.system, "TrickplayOptions.EnableHwEncoding")),
            F(Store.system, "TrickplayOptions.EnableKeyFrameOnlyExtraction", "Only generate images from key frames", Toggle,
              "Much faster, with less exact timing. Falls back to software decoding if the hardware decoder can't do this.",
              show = has(Store.system, "TrickplayOptions.EnableKeyFrameOnlyExtraction")),
            F(Store.system, "TrickplayOptions.ScanBehavior", "Scan behavior", Select(options = fixed(s(listOf(("NonBlocking", "Non blocking: queue generation, then return"),
                ("Blocking", "Blocking: wait for generation before finishing the scan")))), emptyAs = null),
              "Non-blocking adds media before its trickplay images are done. Blocking waits for them, which makes scans much longer."),
            F(Store.system, "TrickplayOptions.ProcessPriority", "Process priority", Select(options = fixed(s(listOf(("High", "High"), ("AboveNormal", "Above normal"),
                ("Normal", "Normal"), ("BelowNormal", "Below normal"), ("Idle", "Idle")))), emptyAs = null),
              "Lower it if the server slows down while generating images."),
            F(Store.system, "TrickplayOptions.Interval", "Image interval (ms)", Number(min = 1.0), "Time between trickplay images."),
            F(Store.system, "TrickplayOptions.WidthResolutions", "Width resolutions (px)", Tags(numeric = true, placeholder = "e.g. 320"),
              "Widths to generate images at. A width of 320 on a 16:9 video gives about 320×180."),
            F(Store.system, "TrickplayOptions.TileWidth", "Tile width", Number(min = 1.0), "Most images per tile across."),
            F(Store.system, "TrickplayOptions.TileHeight", "Tile height", Number(min = 1.0), "Most images per tile down."),
            F(Store.system, "TrickplayOptions.JpegQuality", "JPEG quality", Number(min = 1.0, max = 100.0)),
            F(Store.system, "TrickplayOptions.Qscale", "Qscale", Number(min = 2.0, max = 31.0), "FFmpeg's image quality scale: 2 is best, 31 worst."),
            F(Store.system, "TrickplayOptions.ProcessThreads", "FFmpeg threads", Number(min = 0.0), "Passed to FFmpeg's -threads. 0 = automatic."),
        )),
    ))

    val networking = ConfigPage(title = "Networking", icon = R.drawable.ic_network,
                                       intro = "Wrong network settings can make the server unreachable. Most changes need a server restart.", sections = listOf(
        S("Server address settings", fields = listOf(
            F(Store.network, "InternalHttpPort", "Local HTTP port number", Number(min = 1.0, max = 65535.0)),
            F(Store.network, "EnableHttps", "Enable HTTPS", Toggle, "Listen on the HTTPS port. Needs a valid certificate too."),
            F(Store.network, "InternalHttpsPort", "Local HTTPS port number", Number(min = 1.0, max = 65535.0)),
            F(Store.network, "BaseUrl", "Base URL", Text, "A subfolder for the server's address, e.g. https://example.com/<base url>.", show = has(Store.network, "BaseUrl")),
            F(Store.network, "LocalNetworkAddresses", "Bind to local network address", Tags(numeric = false, placeholder = "e.g. 192.168.1.10"),
              "Addresses the server listens on. Empty = all of them."),
            F(Store.network, "LocalNetworkSubnets", "LAN networks", Tags(numeric = false, placeholder = "e.g. 192.168.1.0/24"),
              "IP addresses or IP/mask ranges that count as your local network. Empty = the usual private ranges (RFC 1918)."),
            F(Store.network, "KnownProxies", "Known proxies", Tags(numeric = false, placeholder = "e.g. 127.0.0.1"),
              "Reverse proxies in front of the server (IPs or hostnames), so X-Forwarded-For is trusted."),
        )),
        S("HTTPS settings", fields = listOf(
            F(Store.network, "RequireHttps", "Require HTTPS", Toggle, "Redirect every HTTP request to HTTPS. Only works while HTTPS is on."),
            F(Store.network, "CertificatePath", "Custom SSL certificate path", Path(files = true), "A PKCS #12 (.pfx) file with the certificate and private key."),
            F(Store.network, "CertificatePassword", "Certificate password", Secure),
        )),
        S("Remote access settings", fields = listOf(
            F(Store.network, "EnableRemoteAccess", "Allow remote connections to this server", Toggle, "Off blocks every connection from outside your network."),
            F(Store.network, "RemoteIPFilter", "Remote IP address filter", Tags(numeric = false, placeholder = "e.g. 203.0.113.0/24"),
              "IP addresses or IP/mask ranges. Empty = every remote address may connect."),
            F(Store.network, "IsRemoteIPFilterBlacklist", "Remote IP address filter mode",
              Select(options = fixed(o((JsonPrimitive(false), "Whitelist (only these may connect)"), (JsonPrimitive(true), "Blacklist (these are blocked)"))), emptyAs = null)),
            F(Store.network, "PublicHttpPort", "Public HTTP port number", Number(min = 1.0, max = 65535.0), "The public port mapped to the local HTTP port."),
            F(Store.network, "PublicHttpsPort", "Public HTTPS port number", Number(min = 1.0, max = 65535.0), "The public port mapped to the local HTTPS port."),
        )),
        S("IP protocols", fields = listOf(
            F(Store.network, "EnableIPv4", "Enable IPv4", Toggle),
            F(Store.network, "EnableIPv6", "Enable IPv6", Toggle),
        )),
        S("Network discovery", fields = listOf(
            F(Store.network, "AutoDiscovery", "Enable auto discovery", Toggle, "Lets apps find the server on UDP port 7359."),
        )),
        S("Firewall and proxy settings", fields = listOf(
            F(Store.network, "PublishedServerUriBySubnet", "Published server URI", PublishedUris),
        )),
    ))

    val dvr = ConfigPage(title = "DVR", icon = R.drawable.ic_record, sections = listOf(
        S("Default recording settings", fields = listOf(
            F(Store.livetv, "GuideDays", "Number of days of guide data to download",
              Select(options = fixed(listOf(ConfigOption(JsonNull, "Auto")) + (1..14).map { ConfigOption(JsonPrimitive(it), "$it") }), emptyAs = null),
              "More days let you plan further ahead, but downloads take longer. Auto picks by the number of channels."),
            F(Store.livetv, "RecordingPath", "Default recording path", Path(files = false), "Where recordings go. Leave blank to use the server's data folder."),
            F(Store.livetv, "MovieRecordingPath", "Movie recording path (optional)", Path(files = false)),
            F(Store.livetv, "SeriesRecordingPath", "Series recording path (optional)", Path(files = false)),
            F(Store.livetv, "PrePaddingSeconds", "Start when possible (minutes before)", Number(min = 0.0, scale = 60.0)),
            F(Store.livetv, "PostPaddingSeconds", "Stop when possible (minutes after)", Number(min = 0.0, scale = 60.0)),
        )),
        S("Recording post-processing", fields = listOf(
            F(Store.livetv, "RecordingPostProcessor", "Post-processing application", Path(files = true)),
            F(Store.livetv, "RecordingPostProcessorArguments", "Post-processor command line arguments", Text, "Use {path} for the recording's path."),
        )),
        S("Recording metadata", fields = listOf(
            F(Store.livetv, "SaveRecordingNFO", "Save recording EPG metadata in NFO files", Toggle, "Saves the guide data next to the recording."),
            F(Store.livetv, "SaveRecordingImages", "Save recording EPG images", Toggle, "Saves the guide images next to the recording."),
        )),
    ))
}
