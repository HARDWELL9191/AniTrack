#!/bin/bash
# A real Jellyfin server (Docker) with a small library, then tools/player_check.ts against it.
set -euo pipefail
cd "$(dirname "$0")/.."
out="$1"; media="$out/media"; J=http://localhost:8096
mkdir -p "$media/movies/Ramp (2020)" "$media/shows/Counting (2021)/Season 01" "$media/music/Tone/Tones" "$out/log"
srt() { python3 - "$1" "$2" "$3" <<'P'
import sys
path, length, name = sys.argv[1], int(sys.argv[2]), sys.argv[3]
t = lambda s: f"{s//3600:02}:{s//60%60:02}:{s%60:02},000"
open(path, "w").write("\n".join(f"{i+1}\n{t(s)} --> {t(s+10)}\n{name} {s}\n" for i, s in enumerate(range(0, length, 10))))
P
}
F="$media/movies/Ramp (2020)/Ramp (2020)"
srt "$out/en.srt" 300 English; srt "$F.de.srt" 300 Deutsch
# Second n has brightness n/300, from black to white, so a picture read back gives the second, at 3 Mbps.
ffmpeg -v error -y -f lavfi -i "color=black:s=640x360:r=24:d=300,format=yuv420p,geq=lum='16+219*T/300':cb=128:cr=128" \
  -f lavfi -i "sine=440:d=300" -f lavfi -i "sine=880:d=300" -i "$out/en.srt" -map 0 -map 1 -map 2 -map 3 \
  -c:v libx264 -preset ultrafast -g 48 -b:v 3M -minrate 3M -maxrate 3M -bufsize 3M -x264-params nal-hrd=cbr -color_range tv -c:a aac -ac 2 -c:s srt \
  -metadata:s:a:0 language=eng -metadata:s:a:1 language=jpn -metadata:s:s:0 language=eng -disposition:s:0 0 "$F.mkv"
S="$media/shows/Counting (2021)"
for n in 1 2 3; do ffmpeg -v error -y -f lavfi -i "testsrc=s=320x180:r=24:d=60" -f lavfi -i "sine=330:d=60" -c:v libx264 -preset ultrafast -pix_fmt yuv420p -c:a aac "$S/Season 01/Counting S01E0$n.mkv"; done
ffmpeg -v error -y -f lavfi -i "sine=550:d=30" "$S/theme.mp3"
# A show whose episodes have different sound tracks (* = marked default) and one English subtitle.
D="$media/shows/Voices (2022)/Season 01"; mkdir -p "$D"
episode() { local n="$1" i=0 args=() maps=() meta=(); shift
  for l in "$@"; do args+=(-f lavfi -i "sine=$((300 + 100 * i)):d=60"); maps+=(-map "$((i + 1))"); local d=0; [[ "$l" == *\* ]] && d=default
    meta+=("-metadata:s:a:$i" "language=${l%\*}" "-disposition:a:$i" "$d"); i=$((i + 1)); done
  ffmpeg -v error -y -f lavfi -i "testsrc=s=320x180:r=24:d=60" "${args[@]}" -i "$out/en.srt" -map 0 "${maps[@]}" -map "$((i + 1))" -t 60 -c:v libx264 -preset ultrafast -pix_fmt yuv420p \
    -c:a aac -c:s srt "${meta[@]}" -metadata:s:s:0 language=eng -disposition:s:0 0 "$D/Voices S01E0$n.mkv"; }
episode 1 'eng*' jpn; episode 2 jpn fre 'eng*'; episode 3 'fre*' eng; episode 4 'ger*' fre; episode 5 'eng*' jpn
ffmpeg -v error -y -f lavfi -i "sine=300:d=20,volume=-20dB" -metadata title=Quiet -metadata artist=Tone -metadata album=Tones "$media/music/Tone/Tones/01 Quiet.mp3"
chmod -R a+rwX "$media"
docker run -d --name jf -p 8096:8096 -v "$media:/media" jellyfin/jellyfin:latest >/dev/null
H='MediaBrowser Client="ci", Device="ci", DeviceId="ci-1", Version="1.0"'
post() { curl -fsS -X POST "$J$1" -H "Authorization: $H${T:+, Token=\"$T\"}" -H "Content-Type: application/json" ${2:+-d "$2"}; }
# It answers before the setup wizard is ready: wait for the wizard.
for i in $(seq 1 120); do [ "$(curl -s -o /dev/null -w '%{http_code}' $J/Startup/Configuration -H "Authorization: $H")" = 200 ] && break; sleep 2; done
curl -s $J/System/Info/Public; echo
post /Startup/Configuration '{"UICulture":"en-US","MetadataCountryCode":"US","PreferredMetadataLanguage":"en"}'
curl -fsS $J/Startup/User -H "Authorization: $H" >/dev/null
post /Startup/User '{"Name":"ci","Password":"ci"}'
post /Startup/RemoteAccess '{"EnableRemoteAccess":true,"EnableAutomaticPortMapping":false}'
post /Startup/Complete
T=""; for i in $(seq 1 30); do T=$(post /Users/AuthenticateByName '{"Username":"ci","Pw":"ci"}' | python3 -c "import json,sys; print(json.load(sys.stdin)['AccessToken'])") && break; sleep 2; done
O='{"LibraryOptions":{"EnableInternetProviders":false,"EnableLUFSScan":true}}'
post "/Library/VirtualFolders?name=Movies&collectionType=movies&paths=/media/movies&refreshLibrary=false" "$O"
post "/Library/VirtualFolders?name=Shows&collectionType=tvshows&paths=/media/shows&refreshLibrary=false" "$O"
post "/Library/VirtualFolders?name=Music&collectionType=music&paths=/media/music&refreshLibrary=true" "$O"
A="Authorization: $H, Token=\"$T\""
for i in $(seq 1 60); do
  curl -fsS "$J/Items?recursive=true&includeItemTypes=Movie,Episode,Audio&fields=MediaStreams" -H "$A" | python3 -c "
import json,sys; items=json.load(sys.stdin)['Items']; print(len(items),'items'); sys.exit(0 if len(items)>=10 and all(i.get('MediaStreams') for i in items) else 1)" && break
  sleep 3
done
# Loudness of the songs, as an administrator would let it run.
TASK=$(curl -fsS $J/ScheduledTasks -H "$A" | python3 -c "import json,sys; print(next((t['Id'] for t in json.load(sys.stdin) if 'Normalization' in t['Key'] or 'Normalization' in t['Name']),''))")
[ -n "$TASK" ] && { post "/ScheduledTasks/Running/$TASK"; sleep 25; }
# mpv and FFmpeg as new as the app's own (this runner's are years older): Arch has the current ones.
code=0
timeout 1200 docker run --rm --network host -e ONLY="${ONLY:-}" -v "$PWD:/app" -v "$out:/out" -w /app archlinux:latest sh -c \
  'pacman -Syu --noconfirm --needed mpv ffmpeg nodejs >/tmp/pacman.log 2>&1 || { tail -20 /tmp/pacman.log; exit 1; }; mpv --version | head -1; ffmpeg -version | head -1; node .check/player_check.js http://localhost:8096 ci ci "/out/media/movies/Ramp (2020)/Ramp (2020).mkv" /out/log/mpv.txt' \
  | tee "$out/log/player_check.txt" || code=1
docker logs jf > "$out/log/server.txt" 2>&1 || true
docker cp jf:/config/log "$out/log/ffmpeg" 2>/dev/null || true
if [ $code != 0 ]; then
  echo "::group::What the server's converter said last"
  for f in $(ls -t "$out"/log/ffmpeg/*Transcode* 2>/dev/null | head -4); do echo "== $f"; grep -m1 "ffmpeg" "$f" | cut -c1-1800; tail -4 "$f" | cut -c1-300; done
  echo "::endgroup::"
  echo "::group::What mpv said"; grep -iE "error|fail|warn|\[(ffmpeg|lavf|cplayer|hls)" "$out/log/mpv.txt" | tail -60 | cut -c1-300
  echo "== seeks"; grep -E "refresh|execute seek|Run command: loadfile|Set property: [as]id|playback restart|Run command: seek|select track" "$out/log/mpv.txt" | tail -140 | cut -c1-200; echo "::endgroup::"
fi
exit $code
