#!/bin/bash
# Generates 6-second test files covering the hard formats (needs ffmpeg).
set -uo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
out="$1"; mkdir -p "$out"; cd "$out"
# Every input has its own fixed length (duration=6), so no encode can run forever.
V="-f lavfi -i testsrc2=size=640x360:rate=24:duration=6"
A="-f lavfi -i sine=frequency=440:sample_rate=48000:duration=6"
A6="-f lavfi -i sine=frequency=440:sample_rate=48000:duration=6,aformat=channel_layouts=5.1"
printf '1\n00:00:00,500 --> 00:00:05,000\nHello from JellyReco\n' > subs.srt
ffmpeg -nostdin -loglevel error -y -i subs.srt subs.ass
ffmpeg -nostdin -loglevel error -y -i subs.srt subs.vtt
make() { name="$1"; shift; if timeout 120 ffmpeg -nostdin -loglevel error -y "$@" -shortest "$name"; then echo "made $name"; else echo "SKIPPED $name (encoder missing)"; rm -f "$name"; fi; }

make hevc10_truehd_ass.mkv $V $A6 -i subs.ass -map 0 -map 1 -map 2 -c:v libx265 -preset ultrafast -pix_fmt yuv420p10le -x265-params log-level=error -c:a truehd -strict -2 -c:s ass
make av1_opus_srt.mkv $V $A -i subs.srt -map 0 -map 1 -map 2 -c:v libsvtav1 -preset 12 -c:a libopus -c:s srt
make h264_dts_srt.mkv $V $A6 -i subs.srt -map 0 -map 1 -map 2 -c:v libx264 -preset ultrafast -c:a dca -strict -2 -c:s srt
make hevc_eac3_movtext.mp4 $V $A6 -i subs.srt -map 0 -map 1 -map 2 -c:v libx265 -preset ultrafast -x265-params log-level=error -tag:v hvc1 -c:a eac3 -c:s mov_text
make vp9_flac_webvtt.mkv $V $A -i subs.srt -map 0 -map 1 -map 2 -c:v libvpx-vp9 -deadline realtime -cpu-used 8 -c:a flac -c:s webvtt
make h264_ac3_aac_two_audio.mkv $V $A6 $A -map 0 -map 1 -map 2 -c:v libx264 -preset ultrafast -c:a:0 ac3 -c:a:1 aac
make mpeg4_mp3.avi $V $A -c:v mpeg4 -c:a libmp3lame
make wmv2_wma.wmv $V $A -c:v wmv2 -c:a wmav2
make mpeg2_ac3.ts $V $A6 -c:v mpeg2video -c:a ac3
make vp8_vorbis.webm $V $A -c:v libvpx -deadline realtime -c:a libvorbis
make h264_alac.mov $V $A -c:v libx264 -preset ultrafast -c:a alac
make hevc_dts_m2ts.m2ts $V $A6 -c:v libx265 -preset ultrafast -x265-params log-level=error -c:a dca -strict -2 -f mpegts
# Dolby Vision 8.1 (as on 4K discs and web releases): HDR10 video with Dolby's per-frame data added.
dovi=2.3.5
if curl -fsSL --retry 3 -o dovi.tgz "https://github.com/quietvoid/dovi_tool/releases/download/$dovi/dovi_tool-$dovi-x86_64-unknown-linux-musl.tar.gz" \
    && echo "4b4aec111b84c2784a39468d5c23261a54c3acd33dd6a46bcc1572bc46318f87  dovi.tgz" | sha256sum -c - && tar xzf dovi.tgz; then
  echo '{"cm_version":"V40","profile":"8.1","length":144,"level6":{"max_display_mastering_luminance":1000,"min_display_mastering_luminance":1,"max_content_light_level":1000,"max_frame_average_light_level":400}}' > dovi.json
  ./dovi_tool generate -j dovi.json -o rpu.bin
  ffmpeg -nostdin -loglevel error -y $V -c:v libx265 -preset ultrafast -pix_fmt yuv420p10le -x265-params "log-level=error:colorprim=bt2020:transfer=smpte2084:colormatrix=bt2020nc:hdr10=1:repeat-headers=1:master-display=G(13250,34500)B(7500,3000)R(34000,16000)WP(15635,16450)L(10000000,1):max-cll=1000,400:aud=1" -f hevc hdr.hevc
  ./dovi_tool inject-rpu -i hdr.hevc --rpu-in rpu.bin -o dv.hevc
  ffmpeg -nostdin -loglevel error -y $A6 -c:a eac3 dv.eac3
  mkvmerge -q --default-duration 0:24p -o hevc_dolbyvision81_eac3.mkv dv.hevc dv.eac3 && echo "made hevc_dolbyvision81_eac3.mkv"
fi
# A black HDR10 and a black Dolby Vision film, for the subtitles in picture in picture (ZoomUITests).
mkdir -p dark
ffmpeg -nostdin -loglevel error -y -f lavfi -i color=c=black:size=1280x720:rate=10:duration=120 -c:v libx265 -preset ultrafast -pix_fmt yuv420p10le -x265-params "log-level=error:colorprim=bt2020:transfer=smpte2084:colormatrix=bt2020nc:hdr10=1:repeat-headers=1:keyint=20:master-display=G(13250,34500)B(7500,3000)R(34000,16000)WP(15635,16450)L(10000000,1):max-cll=1000,400:aud=1" -f hevc dark/hdr.hevc
if [ -x dovi_tool ]; then sed 's/"length":144/"length":1200/' dovi.json > dark.json && ./dovi_tool generate -j dark.json -o dark.bin && ./dovi_tool inject-rpu -i dark/hdr.hevc --rpu-in dark.bin -o dark/dv.hevc; rm -f dark.json dark.bin; fi
rm -f dovi.tgz dovi_tool dovi.json rpu.bin hdr.hevc dv.hevc dv.eac3
# What the app's own player goes through in the simulator (EveryFormatUITests).
ls *.mkv *.mp4 *.avi *.wmv *.ts *.webm *.mov *.m2ts > list.txt
ls -la

# Subtitle rendering samples (black 1280x720 picture, so any bright pixel is subtitle).
mkdir -p render && cd render
VB="-f lavfi -i color=c=black:size=1280x720:rate=24:duration=6"
python3 "$here/make_pgs.py" subs.sup
cp ../subs.srt ../subs.ass . 2>/dev/null
printf '[Script Info]\nScriptType: v4.00+\nPlayResX: 1280\nPlayResY: 720\n\n[V4+ Styles]\nFormat: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding\nStyle: Default,Arial,48,&H0000FFFF,&H000000FF,&H00000000,&H00000000,0,0,0,0,100,100,0,0,1,2,0,2,10,10,40,1\n\n[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\nDialogue: 0,0:00:00.50,0:00:05.00,Default,,0,0,0,,{\\c&H00FF00&}Coloured {\\c&HFF00FF&}subtitle test\n' > colored.ass
make render_pgs.mkv $VB -i subs.sup -map 0 -map 1 -c:v libx264 -preset ultrafast -c:s copy
# White stored as on HDR discs (dimmer): white on an HDR video, left as it is on an SDR one (SubtitleRenderUITests).
python3 "$here/make_pgs.py" dim.sup 127
make render_pgs_hdr.mkv $VB -i dim.sup -map 0 -map 1 -c:v libx265 -preset ultrafast -pix_fmt yuv420p10le -x265-params "log-level=error:colorprim=bt2020:transfer=smpte2084:colormatrix=bt2020nc:hdr10=1:repeat-headers=1:master-display=G(13250,34500)B(7500,3000)R(34000,16000)WP(15635,16450)L(10000000,1):max-cll=1000,400" -c:s copy
make render_pgs_dim.mkv $VB -i dim.sup -map 0 -map 1 -c:v libx264 -preset ultrafast -c:s copy
mkdir -p ../render_hdr && mv render_pgs_hdr.mkv render_pgs_dim.mkv ../render_hdr/; rm -f dim.sup
# Ten minutes long, 16:9 and 21:9: subtitles stay in place in Fill (ZoomUITests).
python3 "$here/make_pgs.py" long.sup 235 598
printf '1\n00:00:00,500 --> 00:09:58,000\nStays where it is\n' > long.srt
for v in 169:1280x720 219:1280x536; do
  Z="-f lavfi -i color=c=black:size=${v#*:}:rate=10:duration=600"
  make zoom_pgs_${v%%:*}.mkv $Z -i long.sup -map 0 -map 1 -c:v libx264 -preset ultrafast -c:s copy
  # (not with make: its -shortest puts the line at the end of the file, where it's never read in time)
  ffmpeg -nostdin -loglevel error -y $Z -i long.srt -map 0 -map 1 -c:v libx264 -preset ultrafast -c:s srt zoom_text_${v%%:*}.mkv
done
# The other kinds of subtitles, on a 16:9 picture: all have to sit at the same height (ZoomUITests).
printf '[Script Info]\nScriptType: v4.00+\nPlayResX: 1920\nPlayResY: 1080\n\n[V4+ Styles]\nFormat: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding\nStyle: Default,Arial,78,&H00FFFFFF,&H000000FF,&H00000000,&H00000000,1,0,0,0,100,100,0,0,1,2,0,2,10,10,130,1\n\n[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\nDialogue: 0,0:00:00.50,0:09:58.00,Default,,0,0,0,,Stays where it is\n' > long.ass
Z="-f lavfi -i color=c=black:size=1280x720:rate=10:duration=600"
ffmpeg -nostdin -loglevel error -y $Z -i long.ass -map 0 -map 1 -c:v libx264 -preset ultrafast -c:s copy zoom_ass_169.mkv
ffmpeg -nostdin -loglevel error -y $Z -canvas_size 1280x720 -i long.sup -map 0 -map 1 -c:v libx264 -preset ultrafast -s:s 1280x720 -c:s dvdsub zoom_dvd_169.mkv
for k in hdr dv; do
  [ -f ../dark/$k.hevc ] || { echo "SKIPPED zoom_*_$k.mkv"; continue; }
  mkvmerge -q --default-duration 0:10p -o zoom_text_$k.mkv ../dark/$k.hevc long.srt && mkvmerge -q --default-duration 0:10p -o zoom_pgs_$k.mkv ../dark/$k.hevc long.sup && echo "made zoom_text_$k.mkv zoom_pgs_$k.mkv"
done
# A line for 1.2 s, nothing for 0.8 s, again and again, styled, plain and picture subtitles: they never move (ZoomUITests).
python3 "$here/make_pgs.py" again.sup 235 118 2
python3 - <<'P'
head = open("long.ass").read().split("Dialogue:")[0]
t = lambda s: f"{int(s) // 3600}:{int(s) // 60 % 60:02}:{s % 60:05.2f}"
lines = [(0.5 + 2 * n, 1.7 + 2 * n) for n in range(58)]
open("again.ass", "w").write(head + "".join(f"Dialogue: 0,{t(a)},{t(b)},Default,,0,0,0,,Stays where it is\n" for a, b in lines))
open("again.srt", "w").write("\n".join(f"{n + 1}\n0{t(a).replace('.', ',')}0 --> 0{t(b).replace('.', ',')}0\nStays where it is\n" for n, (a, b) in enumerate(lines)))
P
Z="-f lavfi -i color=c=black:size=1280x720:rate=24:duration=120"
for k in ass:copy srt:srt sup:copy; do
  ffmpeg -nostdin -loglevel error -y $Z -i again.${k%%:*} -map 0 -map 1 -c:v libx264 -preset ultrafast -c:s ${k#*:} zoom_again_${k%%:*}.mkv && echo "made zoom_again_${k%%:*}.mkv"
done
rm -f again.sup again.ass again.srt
rm -f -r ../dark
mkdir -p ../render_zoom && mv zoom_*.mkv ../render_zoom/; rm -f long.sup long.srt long.ass
# HEVC with frames marked "not needed" that others do need, as in some Dolby Vision films (JumpUITests).
make marked_src.mkv -f lavfi -i "testsrc2=size=640x272:rate=24:duration=60" -f lavfi -i "sine=440:duration=60" -map 0 -map 1 -pix_fmt yuv420p10le -c:v libx265 -preset ultrafast -x265-params "log-level=none:keyint=240:min-keyint=24:scenecut=0:open-gop=0" -c:a aac
mkdir -p ../render_jump && python3 "$here/mark_frames.py" marked_src.mkv ../render_jump/marked.mkv 7; rm -f marked_src.mkv
# A film and the stream a Jellyfin server makes of it for a TV, with two subtitle tracks, English chosen (AirPlayUITests).
A=../render_airplay; mkdir -p $A
ffmpeg -nostdin -loglevel error -y -f lavfi -i "testsrc2=size=640x360:rate=24:duration=60" -f lavfi -i "sine=440:duration=60" -map 0 -map 1 -c:v libx264 -preset ultrafast -pix_fmt yuv420p -g 48 -c:a aac $A/film.mkv
ffmpeg -nostdin -loglevel error -y -i $A/film.mkv -c copy -f hls -hls_time 6 -hls_playlist_type vod -hls_segment_type fmp4 -hls_segment_filename "$A/s%d.m4s" $A/main.m3u8
for l in de en; do
  printf 'WEBVTT\nX-TIMESTAMP-MAP=MPEGTS:0,LOCAL:00:00:00.000\n\n00:00:00.000 --> 00:01:00.000\nSubtitle %s\n' $l > $A/$l.vtt
  printf '#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:60\n#EXT-X-PLAYLIST-TYPE:VOD\n#EXTINF:60,\n%s.vtt\n#EXT-X-ENDLIST\n' $l > $A/$l.m3u8
done
printf '#EXTM3U\n#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="subs",NAME="Deutsch",DEFAULT=NO,FORCED=NO,AUTOSELECT=YES,URI="de.m3u8",LANGUAGE="de"\n#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="subs",NAME="English",DEFAULT=YES,FORCED=NO,AUTOSELECT=YES,URI="en.m3u8",LANGUAGE="en"\n#EXT-X-STREAM-INF:BANDWIDTH=3000000,CODECS="avc1.42C01E,mp4a.40.2",RESOLUTION=640x360,SUBTITLES="subs"\nmain.m3u8\n' > $A/master.m3u8
make render_dvb.ts $VB -i subs.sup -map 0 -map 1 -c:v mpeg2video -c:s dvbsub
# DVD VobSub: ffmpeg drops the converted picture when it encodes next to a video stream, so the
# subtitle is converted on its own first (shown from the start; the tests look at 2 s), then muxed.
ffmpeg -nostdin -loglevel error -y -i subs.sup -c:s dvdsub vobsub_only.mkv
# (no -shortest here: it drops that subtitle packet; the 6 s video input ends the file anyway)
ffmpeg -nostdin -loglevel error -y $VB -i vobsub_only.mkv -map 0 -map 1 -c:v libx264 -preset ultrafast -c:s copy render_vobsub.mkv \
  && echo "made render_vobsub.mkv" || echo "SKIPPED render_vobsub.mkv"
rm -f vobsub_only.mkv
make render_srt.mkv $VB -i subs.srt -map 0 -map 1 -c:v libx264 -preset ultrafast -c:s srt
# Like real Blu-ray rips muxed with MKVToolNix: PGS stored zlib-compressed (mkvmerge's default).
if command -v mkvmerge >/dev/null; then
  mkvmerge -q -o render_pgs_zlib.mkv render_pgs.mkv && echo "made render_pgs_zlib.mkv"
  mkvinfo render_pgs_zlib.mkv | grep -i -A2 "compression" | head -4
fi
make render_ass_colored.mkv $VB -i colored.ass -map 0 -map 1 -c:v libx264 -preset ultrafast -c:s ass
ls -la

# Episodes with different sound tracks (TrackChoiceUITests; the same list is in tools/tracks_server.py).
cd .. && mkdir -p tracks && cd tracks
printf '1\n00:00:00,500 --> 00:00:29,000\nEnglish line\n' > en.srt
episode() { name="$1"; shift; n=0; args=(-f lavfi -i testsrc2=size=640x360:rate=24:duration=30); maps=(-map 0:v); meta=()
  for l in "$@"; do args+=(-f lavfi -i "sine=frequency=$((300 + 100 * n)):sample_rate=48000:duration=30"); maps+=(-map "$((n + 1)):a")
    case "$l" in *\*) meta+=("-metadata:s:a:$n" "language=${l%\*}" "-disposition:a:$n" default);; *) meta+=("-metadata:s:a:$n" "language=$l" "-disposition:a:$n" 0);; esac; n=$((n + 1)); done
  ffmpeg -nostdin -loglevel error -y "${args[@]}" -i en.srt "${maps[@]}" -map "$((n + 1)):s" -c:v libx264 -preset ultrafast -pix_fmt yuv420p -c:a aac -c:s srt "${meta[@]}" -metadata:s:s:0 language=eng -disposition:s:0 0 "$name.mkv" && echo "made $name.mkv"; }
episode e1 'eng*' jpn; episode e2 jpn fre 'eng*'; episode e3 'fre*' eng; episode e4 'ger*' fre
ls -la
