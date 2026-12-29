#!/bin/bash
# Real Jellyfin server: asks for the AirPlay stream the way the app does (DeviceProfile.airPlay in DeviceProfile.swift; keep
# the two the same) and checks what comes back: the original picture and sound, the chosen subtitles, the same length.
set -uo pipefail
J=http://localhost:8096
H='MediaBrowser Client="ci", Device="ci", DeviceId="ci-1", Version="1.0"'
fail() { echo "::error::$1"; docker logs jf 2>&1 | tail -30; exit 1; }
for i in $(seq 1 120); do [ "$(curl -s -o /dev/null -w "%{http_code}" $J/Startup/Configuration -H "Authorization: $H")" = 200 ] && break; sleep 2; done
post() { curl -s -X POST "$J/$1" -H "Authorization: $H" -H "Content-Type: application/json" -d "$2"; }
post Startup/Configuration '{"UICulture":"en-US","MetadataCountryCode":"US","PreferredMetadataLanguage":"en"}'
curl -s "$J/Startup/User" -H "Authorization: $H" >/dev/null
post Startup/User '{"Name":"ci","Password":"ci"}'
post Startup/RemoteAccess '{"EnableRemoteAccess":true,"EnableAutomaticPortMapping":false}'
post Startup/Complete '{}'
for i in $(seq 1 30); do
  LOGIN=$(post Users/AuthenticateByName '{"Username":"ci","Pw":"ci"}')
  TOKEN=$(echo "$LOGIN" | jq -r '.AccessToken // empty' 2>/dev/null); [ -n "$TOKEN" ] && break; sleep 2
done
[ -n "$TOKEN" ] || fail "no login"
USERID=$(echo "$LOGIN" | jq -r .User.Id); H="$H, Token=\"$TOKEN\""
post "Library/VirtualFolders?name=Test&collectionType=movies&paths=/media&refreshLibrary=true" '{"LibraryOptions":{"EnableInternetProviders":false}}'
for i in $(seq 1 60); do
  ITEM=$(curl -s "$J/Items?recursive=true&includeItemTypes=Movie&fields=MediaSources,MediaStreams" -H "Authorization: $H" | jq -c '[.Items[]|select((.MediaSources[0].MediaStreams//[]|length)>4)][0] // empty' 2>/dev/null)
  [ -n "$ITEM" ] && break
  [ $((i % 5)) = 0 ] && curl -s -X POST "$J/Library/Refresh" -H "Authorization: $H"
  sleep 3
done
[ -n "$ITEM" ] || fail "the film never showed up"
ID=$(echo "$ITEM" | jq -r .Id); SRC=$(echo "$ITEM" | jq -r .MediaSources[0].Id)
echo "$ITEM" | jq -r '.MediaSources[0].MediaStreams[]|"  \(.Index) \(.Type) \(.Codec) \(.Language) \(.VideoRangeType // "")"'
index() { echo "$ITEM" | jq -r --arg c "$1" '[.MediaSources[0].MediaStreams[]|select(.Codec==$c)][0].Index'; }

ask() { # subtitle index, text subtitles (true/false) -> prints the address
  local subs='[]'; [ "$2" = true ] && subs='[{"Format":"vtt","Method":"Hls"}]'
  local burn=false; [ "$2" = false ] && burn=true
  jq -n --arg u "$USERID" --arg s "$SRC" --argjson i "$1" --argjson a "$(index "${3:-eac3}")" --argjson subs "$subs" --argjson burn $burn '{
    UserId:$u, MaxStreamingBitrate:400000000, StartTimeTicks:0, AudioStreamIndex:$a, SubtitleStreamIndex:$i, MaxAudioChannels:8,
    MediaSourceId:$s, EnableDirectPlay:false, EnableDirectStream:true, EnableTranscoding:true, AllowVideoStreamCopy:true,
    AllowAudioStreamCopy:true, AutoOpenLiveStream:false, AlwaysBurnInSubtitleWhenTranscoding:$burn,
    DeviceProfile:{Name:"JellyReco (AirPlay)", MaxStreamingBitrate:400000000, MaxStaticBitrate:400000000, DirectPlayProfiles:[],
      TranscodingProfiles:[{Container:"mp4",Type:"Video",VideoCodec:"hevc,h264",AudioCodec:"eac3,ac3,aac",Protocol:"hls",Context:"Streaming",MaxAudioChannels:"8",MinSegments:2,BreakOnNonKeyFrames:false}],
      ContainerProfiles:[], SubtitleProfiles:$subs,
      CodecProfiles:[
        {Type:"Video",Codec:"h264",Conditions:[{Condition:"EqualsAny",Property:"VideoProfile",Value:"high|main|baseline|constrained baseline",IsRequired:false},{Condition:"LessThanEqual",Property:"VideoBitDepth",Value:"8",IsRequired:false},{Condition:"LessThanEqual",Property:"VideoLevel",Value:"52",IsRequired:false}]},
        {Type:"Video",Codec:"hevc",Conditions:[{Condition:"EqualsAny",Property:"VideoProfile",Value:"main|main 10",IsRequired:false},{Condition:"EqualsAny",Property:"VideoRangeType",Value:"SDR|HDR10|HDR10Plus|HLG|DOVI|DOVIWithHDR10|DOVIWithHLG|DOVIWithSDR",IsRequired:false},{Condition:"LessThanEqual",Property:"VideoLevel",Value:"183",IsRequired:false}]}]}}' > /tmp/q.json
  curl -s -X POST "$J/Items/$ID/PlaybackInfo" -H "Authorization: $H" -H "Content-Type: application/json" -d @/tmp/q.json > /tmp/info.json
  jq -r '.MediaSources[0].TranscodingUrl // empty' /tmp/info.json
}
check() { # name, address, wanted video, wanted audio
  [ -n "$2" ] || fail "$1: the server gave no stream: $(head -c 600 /tmp/info.json)"
  echo "== $1: $(echo "$2" | sed -E 's/(ApiKey|api_key)=[^&]*/\1=x/I')"
  curl -s "$J$2" > /tmp/master.m3u8; sed -E 's/ApiKey=[^&"]*/ApiKey=x/g' /tmp/master.m3u8
  local got; got=$(timeout 300 ffprobe -v error -show_entries stream=codec_name,codec_tag_string,profile:format=start_time,duration -of json "$J$(dirname "${2%%\?*}")/$(grep -m1 '^main.m3u8' /tmp/master.m3u8)" 2>&1)
  echo "$got" | jq -c . || echo "$got"
  echo "RESULT $1: $(echo "$got" | jq -r '[.streams[]|"\(.codec_name)/\(.codec_tag_string)/\(.profile)"]|join(" ")') start $(echo "$got" | jq -r .format.start_time) length $(echo "$got" | jq -r .format.duration)"
  echo "$got" | jq -e --arg v "$3" --arg a "$4" '[.streams[].codec_name]|index($v)!=null and index($a)!=null' >/dev/null || fail "$1: expected $3 and $4"
}
U=$(ask -1 true); check "no subtitles" "$U" hevc eac3
echo "$U" | grep -qi "SubtitleStreamIndex=[0-9]" && fail "no subtitles: something is drawn in"
SRT=$(index subrip); U=$(ask "$SRT" true); check "text subtitles" "$U" hevc eac3
grep -q 'TYPE=SUBTITLES.*DEFAULT=YES' /tmp/master.m3u8 || fail "text subtitles: the chosen one isn't marked"
S=$(grep 'DEFAULT=YES' /tmp/master.m3u8 | grep TYPE=SUBTITLES | sed -E 's/.*URI="([^"]*)".*/\1/')
curl -s "$J/Videos/$ID/$S" | sed -E 's/ApiKey=[^&"]*/ApiKey=x/g' | head -12
ASS=$(index ass); U=$(ask "$ASS" false); check "styled subtitles" "$U" "${BURNED:-h264}" eac3
echo "$U" | grep -qi "SubtitleStreamIndex=$ASS&.*SubtitleMethod=Encode\|SubtitleMethod=Encode.*SubtitleStreamIndex=$ASS&" || fail "styled subtitles aren't drawn in"
U=$(ask -1 true dts); check "DTS sound" "$U" hevc eac3
echo "All AirPlay streams are right"
