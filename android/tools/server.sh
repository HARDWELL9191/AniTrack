#!/bin/bash
# A real Jellyfin server with one film, for the emulator. server.sh <folder with plain.mkv>
set -euo pipefail
mkdir -p "$1/lib/Test Film (2026)"; cp "$1/server.mkv" "$1/lib/Test Film (2026)/Test Film (2026).mkv"
docker run -d --name jf -p 8096:8096 -v "$1/lib:/media:ro" jellyfin/jellyfin:latest > /dev/null
U=http://127.0.0.1:8096; H='Authorization: MediaBrowser Client="ci", Device="ci", DeviceId="ci", Version="1"'; J='Content-Type: application/json'
for i in $(seq 60); do curl -sf $U/Startup/Configuration > /dev/null && break; sleep 2; done
c() { curl -sf -H "$H" -H "$J" "$@"; }
c -X POST $U/Startup/Configuration -d '{"UICulture":"en-US","MetadataCountryCode":"US","PreferredMetadataLanguage":"en"}'
c $U/Startup/User > /dev/null; c -X POST $U/Startup/User -d '{"Name":"tester","Password":"test1234"}'; c -X POST $U/Startup/Complete
T=$(c -X POST $U/Users/AuthenticateByName -d '{"Username":"tester","Pw":"test1234"}' | python3 -c 'import json,sys;print(json.load(sys.stdin)["AccessToken"])')
H="${H}, Token=\"$T\""
c -X POST "$U/Library/VirtualFolders?name=Movies&collectionType=movies&paths=/media&refreshLibrary=true" -d '{"LibraryOptions":{"EnableInternetProviders":false}}'
docker exec jf mkdir -p /anime
c -X POST "$U/Library/VirtualFolders?name=Anime&collectionType=tvshows&paths=/anime&refreshLibrary=false" -d '{"LibraryOptions":{"EnableInternetProviders":false}}'   # For You runs on AniList for it
n=0
for i in $(seq 60); do
  # The film counts once its tracks have been read.
  n=$(c "$U/Items?recursive=true&includeItemTypes=Movie&fields=MediaStreams" | python3 -c 'import json,sys;print(sum(1 for i in json.load(sys.stdin)["Items"] if i.get("MediaStreams")))')
  [ "$n" -gt 0 ] && break
  # (A new server is often still at its first scan when the library is added, and then leaves it out.)
  [ $((i % 5)) = 0 ] && c -X POST $U/Library/Refresh
  sleep 3
done
echo "server ready with $n film"; [ "$n" -gt 0 ]
