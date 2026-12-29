#!/bin/bash
# One-minute test films for the emulator, in the formats that go wrong (needs ffmpeg and mkvtoolnix).
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"; mkdir -p "$1"; cd "$1"
S=${SECONDS_LONG:-60}
V="-f lavfi -i testsrc2=size=640x360:rate=24:duration=$S"
G="-f lavfi -i color=c=0x404040:size=1280x720:rate=24:duration=$S"
A="-f lavfi -i sine=frequency=440:sample_rate=48000:duration=$S"
A6="-f lavfi -i sine=frequency=440:sample_rate=48000:duration=$S,aformat=channel_layouts=5.1"
f() { ffmpeg -nostdin -loglevel error -y "$@"; }
X264="-c:v libx264 -preset ultrafast -g 48 -pix_fmt yuv420p"
printf '1\n00:00:00,500 --> 00:00:58,000\nThis is the full dialogue\n' > full.srt
printf '1\n00:00:00,500 --> 00:00:58,000\n[ SHOP SIGN ]\n' > signs.srt
cat > styled.ass <<'A'
[Script Info]
ScriptType: v4.00+
PlayResX: 1280
PlayResY: 720
[V4+ Styles]
Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
Style: Sign,sans-serif,90,&H0000FF00,&H000000FF,&H00000000,&H00000000,-1,0,0,0,100,100,0,0,1,3,0,8,20,20,60,1
Style: Talk,sans-serif,54,&H00FFFFFF,&H000000FF,&H00000000,&H00000000,-1,0,0,0,100,100,0,0,1,3,1,2,20,20,40,1
[Events]
Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
Dialogue: 0,0:00:00.50,0:00:58.00,Sign,,0,0,0,,{\frz4\t(0,58000,\frz-4)}GREEN SIGN
Dialogue: 0,0:00:00.50,0:00:58.00,Talk,,0,0,0,,{\i1}Styled{\i0} words at the {\c&H00D7FF&}bottom
A
f $V $A $A -i signs.srt -i full.srt -map 0 -map 1 -map 2 -map 3 -map 4 $X264 -c:a aac -c:s srt \
  -metadata:s:a:0 language=eng -metadata:s:a:1 language=jpn -disposition:a:0 default -disposition:a:1 0 \
  -metadata:s:s:0 language=eng -metadata:s:s:0 title="Signs & Songs" -metadata:s:s:1 language=eng -metadata:s:s:1 title="Full dialogue" -disposition:s:0 default -disposition:s:1 0 plain.mkv
# Jellyfin only remembers positions in films of 5 minutes and longer.
f -stream_loop 7 -i plain.mkv -map 0 -c copy server.mkv
f $G $A -i styled.ass -map 0 -map 1 -map 2 $X264 -c:a aac -c:s ass -disposition:s:0 default styled.mkv
python3 "$here/make_pgs.py" sdr.sup 235; python3 "$here/make_pgs.py" hdr.sup 143
f $G $A -map 0 -map 1 $X264 -c:a aac g.mkv; mkvmerge -q -o pgs.mkv g.mkv --default-track-flag 0:yes sdr.sup
HDR="colorprim=bt2020:transfer=smpte2084:colormatrix=bt2020nc:hdr10=1:repeat-headers=1:master-display=G(13250,34500)B(7500,3000)R(34000,16000)WP(15635,16450)L(10000000,1):max-cll=1000,400:aud=1:keyint=48:log-level=error"
f $G -c:v libx265 -preset ultrafast -pix_fmt yuv420p10le -x265-params "$HDR" -f hevc hdr.hevc
f $A6 -c:a eac3 s.eac3
mkvmerge -q -o hdr10_pgs.mkv --default-duration 0:24p hdr.hevc s.eac3 --default-track-flag 0:yes hdr.sup
f $V $A6 $X264 -c:a truehd -strict -2 truehd.mkv
f $V $A6 $X264 -c:a dca -strict -2 dts.mkv
f $V $A -i styled.ass -map 0 -map 1 -map 2 -c:v libx264 -preset ultrafast -pix_fmt yuv420p10le -c:a flac -c:s ass -disposition:s:0 default hi10p_ass.mkv
f $V $A -c:v mpeg4 -vtag XVID -c:a libmp3lame old.avi
# Everything else: only has to play, whichever player gets it.
mkdir -p more
f $V $A6 -c:v libx265 -preset ultrafast -x265-params log-level=error -tag:v hvc1 -c:a eac3 more/hevc_eac3.mp4
f $V $A -c:v libvpx-vp9 -deadline realtime -cpu-used 8 -c:a libopus more/vp9_opus.webm
f $V $A -c:v libsvtav1 -preset 12 -c:a libopus more/av1_opus.mkv 2>/dev/null
f $V $A6 -c:v mpeg2video -c:a ac3 more/mpeg2_ac3.ts
f $V $A $X264 -c:a alac more/h264_alac.mov
f $V $A -c:v wmv2 -c:a wmav2 more/wmv.wmv
f $V $A -c:v libvpx -deadline realtime -c:a libvorbis more/vp8_vorbis.webm
f $V $A6 $X264 -c:a dca -strict -2 -f mpegts more/h264_dts.m2ts
D=2.3.5
curl -fsSL --retry 3 -o d.tgz "https://github.com/quietvoid/dovi_tool/releases/download/$D/dovi_tool-$D-x86_64-unknown-linux-musl.tar.gz"
echo "4b4aec111b84c2784a39468d5c23261a54c3acd33dd6a46bcc1572bc46318f87  d.tgz" | sha256sum -c - && tar xzf d.tgz
for p in 5 8.1; do
  echo '{"cm_version":"V40","profile":"'$p'","length":'$((S * 24))',"level6":{"max_display_mastering_luminance":1000,"min_display_mastering_luminance":1,"max_content_light_level":1000,"max_frame_average_light_level":400}}' > d.json
  ./dovi_tool generate -j d.json -o rpu.bin > /dev/null; ./dovi_tool inject-rpu -i hdr.hevc --rpu-in rpu.bin -o dv.hevc > /dev/null
  mkvmerge -q -o more/dolbyvision_$p.mkv --default-duration 0:24p dv.hevc s.eac3
done
rm -f d.tgz dovi_tool d.json rpu.bin *.hevc s.eac3 g.mkv *.sup
(cd more && ls) > list.txt; ls -l . more
