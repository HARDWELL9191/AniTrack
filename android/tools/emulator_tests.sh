#!/bin/bash
# Runs on the emulator (see the workflow). Screenshots end up in shots/.
set -uo pipefail
mkdir -p shots; P=com.jelly.jellyreco; R="$P.test/androidx.test.runner.AndroidJUnitRunner"
# Installed only once Android has really started (its own services were still crashing on Android 17 otherwise).
for i in $(seq 90); do [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && adb shell dumpsys user 2>/dev/null | grep -q RUNNING_UNLOCKED && adb shell pm path android > /dev/null 2>&1 && break; sleep 2; done; sleep 10
adb install -r -g "$1"; adb install -r "$2"
adb shell settings put system screen_off_timeout 1800000
adb shell settings put secure immersive_mode_confirmations confirmed   # Android's own "Viewing full screen" note
adb logcat -c; fail=0
run() { echo "== $*"; adb shell am instrument -w -r "$@" "$R" | tee /tmp/run.txt | grep -E '^INSTRUMENTATION_STATUS: (test|stack)=|AssertionError|Error|Exception|^OK|^FAILURES|^Tests run|at com.jelly' | awk '!s[$0]++'; grep -qE '^OK \(' /tmp/run.txt || fail=1; }
wm() { adb shell wm size "$1"; adb shell wm density "$2"; sleep 2; }
if [ "${ONLY_LOOK:-}" = "" ]; then wm 1080x2400 420; run -e notClass "$P.AppTest#g1_forYou"; fi
# The For You card on a small, a normal (Pixel 6) and a large phone, and with very large text.
for s in small:720x1280:320 normal:1080x2400:420 large:1440x3120:480; do IFS=: read n z d <<< "$s"; wm $z $d; run -e class "$P.AppTest#g1_forYou" -e look $n; done
wm 1080x2400 420; adb shell settings put system font_scale 1.8; sleep 2; run -e class "$P.AppTest#g1_forYou" -e look bigtext; adb shell settings put system font_scale 1.0
adb logcat -d -s JellyReco | tail -60
adb pull "/sdcard/Android/data/$P/files/." shots/ > /dev/null
adb logcat -d > shots/log.txt; grep -E 'FATAL EXCEPTION|Fatal signal|ANR in com.jelly' -A12 shots/log.txt | head -60
exit $fail
