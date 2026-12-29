#!/bin/bash
# A real Jellyfin server with one film and a show with three episodes, for the emulator. server.sh <folder with plain.mkv>
set -euo pipefail
mkdir -p "$1/lib/Test Film (2026)"; cp "$1/server.mkv" "$1/lib/Test Film (2026)/Test Film (2026).mkv"
S="$1/shows/Test Show (2025)/Season 01"; mkdir -p "$S"; for e in 1 2 3; do cp "$1/plain.mkv" "$S/Test Show S01E0$e.mkv"; done
# Their names are fixed: the server once found a real show called nearly the same and renamed ours.
echo '<tvshow><title>Test Show</title><year>2025</year><lockdata>true</lockdata></tvshow>' > "$1/shows/Test Show (2025)/tvshow.nfo"
echo '<movie><title>Test Film</title><year>2026</year><lockdata>true</lockdata></movie>' > "$1/lib/Test Film (2026)/movie.nfo"
docker run -d --name jf -p 8096:8096 -v "$1/lib:/media:ro" -v "$1/shows:/anime:ro" jellyfin/jellyfin:latest > /dev/null
U=http://127.0.0.1:8096; H='Authorization: MediaBrowser Client="ci", Device="ci", DeviceId="ci", Version="1"'; J='Content-Type: application/json'
for i in $(seq 60); do curl -sf $U/Startup/Configuration > /dev/null && break; sleep 2; done
c() { curl -sf -H "$H" -H "$J" "$@"; }
c -X POST $U/Startup/Configuration -d '{"UICulture":"en-US","MetadataCountryCode":"US","PreferredMetadataLanguage":"en"}'
c $U/Startup/User > /dev/null; c -X POST $U/Startup/User -d '{"Name":"tester","Password":"test1234"}'; c -X POST $U/Startup/Complete
T=$(c -X POST $U/Users/AuthenticateByName -d '{"Username":"tester","Pw":"test1234"}' | python3 -c 'import json,sys;print(json.load(sys.stdin)["AccessToken"])')
H="${H}, Token=\"$T\""
# New users are hidden from the sign-in page; the first start is tested with one that isn't.
I=$(c $U/Users/Me | python3 -c 'import json,sys;print(json.load(sys.stdin)["Id"])'); c -X POST $U/Users/$I/Policy -d "$(c $U/Users/Me | python3 -c 'import json,sys;p=json.load(sys.stdin)["Policy"];p["IsHidden"]=False;print(json.dumps(p))')"
c -X POST "$U/Library/VirtualFolders?name=Movies&collectionType=movies&paths=/media&refreshLibrary=true" -d '{"LibraryOptions":{"EnableInternetProviders":false}}'
c -X POST "$U/Library/VirtualFolders?name=Anime&collectionType=tvshows&paths=/anime&refreshLibrary=true" -d '{"LibraryOptions":{"EnableInternetProviders":false}}'   # For You runs on AniList for it
n=0
for i in $(seq 60); do
  # The film counts once its tracks have been read.
  n=$(c "$U/Items?recursive=true&includeItemTypes=Movie,Episode&fields=MediaStreams" | python3 -c 'import json,sys;print(sum(1 for i in json.load(sys.stdin)["Items"] if i.get("MediaStreams")))')
  [ "$n" -gt 3 ] && break
  # (A new server is often still at its first scan when the library is added, and then leaves it out.)
  [ $((i % 5)) = 0 ] && c -X POST $U/Library/Refresh
  sleep 3
done
echo "server ready with $n videos"; [ "$n" -gt 3 ]
