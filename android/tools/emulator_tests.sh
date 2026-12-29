#!/bin/bash
# Runs on the emulator (see the workflow). Screenshots end up in shots/.
set -uo pipefail
mkdir -p shots; P=com.jelly.jellyreco; R="$P.test/androidx.test.runner.AndroidJUnitRunner"
# Android 17's emulator doesn't let its own video decoder read what apps send it (a fault of its security rules, not of apps, and
# not on real phones): those rules only warn here, or no app could play a video on it.
adb root; sleep 3; adb wait-for-device
if [ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" -ge 37 ]; then adb shell setenforce 0; adb shell getenforce; fi
# Installed only once Android has really started (its own services were still crashing on Android 17 otherwise).
# "Booted" can come before a restart of its system: ready is only when its services answer five times in a row.
ready() { local ok=0 i; for i in $(seq 150); do
  if [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && adb shell pm path android 2>/dev/null | grep -q package: && adb shell service check activity 2>/dev/null | grep -q ': found' && adb shell dumpsys user 2>/dev/null | grep -q RUNNING_UNLOCKED; then ok=$((ok+1)); else ok=0; fi
  [ $ok -ge 5 ] && break; sleep 3
done; echo "Android ready after $i checks"; }; ready
adb install -r -g "$1"; adb install -r "$2"
adb shell settings put system screen_off_timeout 1800000
adb shell settings put secure immersive_mode_confirmations confirmed   # Android's own "Viewing full screen" note
adb logcat -G 16M; adb logcat -c; fail=0
# Everything that matters, from the start: Android itself only keeps the end.
(adb logcat -v time JellyReco:V System.out:I AndroidRuntime:E ActivityManager:E ExoPlayerImpl:V ExoPlayerImplInternal:V MediaCodecRenderer:V MediaCodecVideoRenderer:V MediaCodec:W CCodec:W Codec2Client:W libc:F DEBUG:F '*:S' > shots/app-log.txt &)
# A test that waits too long leaves a note: what every thread of the app is doing at that moment, and how busy it is.
F=/sdcard/Android/data/$P/files/stuck.txt
(n=0; while sleep 3; do if adb shell "ls $F" 2>/dev/null | grep -q stuck; then n=$((n+1)); I=$(adb shell pidof $P | tr -d '\r'); adb shell top -H -b -n 1 -p "$I" 2>/dev/null | head -25 > shots/stuck-$n.txt; adb shell debuggerd -b "$I" >> shots/stuck-$n.txt 2>&1; adb shell rm "$F"; fi; done) &
WATCH=$!
# When Android itself crashes, that run says nothing about the app: it's started once more, and said out loud.
run() { one "$@"; if grep -q "System has crashed" /tmp/run.txt; then echo "::warning::Android itself crashed, once more: $*"; ready; one "$@"; fi; grep -qE '^OK \(' /tmp/run.txt || fail=1; }
one() { echo "== $*"; adb shell am instrument -w -r "$@" "$R" | tee /tmp/run.txt | grep -E '^INSTRUMENTATION_STATUS: (test|stack)=|AssertionError|Error|Exception|^OK|^FAILURES|^Tests run|at com.jelly' | awk '!s[$0]++'; }
wm() { adb shell wm size "$1"; adb shell wm density "$2"; sleep 2; }
if [ "${ONLY_LOOK:-}" = "" ]; then wm 1080x2400 420; run -e notClass "$P.AppTest#g1_forYou"; fi
# A cold start, five times: how long it takes.
for n in 1 2 3 4 5; do adb shell am force-stop $P; sleep 2; adb shell am start -W -n $P/com.jelly.jellyreco.MainActivity | grep TotalTime; sleep 3; done | tee shots/start-time.txt
# The iPhone 17 Pro's screen (402 x 874 points), dark: its pages can be laid over the iPhone app's own screenshots.
wm 1206x2622 480; adb shell cmd uimode night yes; sleep 2; run -e class "$P.AppTest#g1_forYou,$P.AppTest#g2_lists,$P.AppTest#g3_ratingAndPosterMenu,$P.AppTest#h5_identify,$P.AppTest#h1_settingsPages" -e look iphone; adb shell cmd uimode night no
# The For You card on a small, a normal (Pixel 6) and a large phone, and with very large text.
for s in small:720x1280:320 normal:1080x2400:420 large:1440x3120:480; do IFS=: read n z d <<< "$s"; wm $z $d; run -e class "$P.AppTest#g1_forYou" -e look $n; done
# A tablet, and a phone on its side.
wm 1600x2560 320; run -e class "$P.AppTest#g2_lists" -e look tablet
wm 2400x1080 420; run -e class "$P.AppTest#g1_forYou" -e look side
wm 1080x2400 420; adb shell settings put system font_scale 1.8; sleep 2; run -e class "$P.AppTest#g1_forYou" -e look bigtext; adb shell settings put system font_scale 1.0
adb logcat -d -s JellyReco | tail -400
# The build people install: shrunk, without any test code in it.
adb pull "/sdcard/Android/data/$P/files/." shots/ > /dev/null
wm 1080x2400 420; adb shell pm clear $P > /dev/null; adb uninstall $P > /dev/null; adb install -g "$3" && python3 "$(dirname "$0")/release_test.py" shots || { fail=1; echo "Error: the release build"; }
# "JellyReco isn't responding" fails the run, and what the app was doing then is kept.
if grep -q "ANR in $P" shots/app-log.txt; then fail=1; echo "Error: the app stopped responding"; grep -A6 "ANR in $P" shots/app-log.txt | head -20; for t in $(adb shell ls /data/anr | tr -d '\r' | head -3); do adb shell cat "/data/anr/$t" > "shots/$t.txt"; done; fi
for t in $(adb shell ls /data/tombstones 2>/dev/null | tr -d '\r' | grep -v pb | head -4); do echo "-- $t"; adb shell cat /data/tombstones/$t | grep -E 'Cmdline|^Abort message|^ +#0[0-9]' | head -14; done
adb logcat -d > shots/log.txt; grep -E 'FATAL EXCEPTION|Fatal signal|ANR in com.jelly' -A12 shots/log.txt | head -60
kill $WATCH; exit $fail
