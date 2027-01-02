#!/bin/bash
# run.sh <app> <out> <steps file>: the app in a window manager without a screen (sway), signed in to a pretend server.
# In the steps: p <mouse lines>, k <wtype arguments>, s <name> (screenshot), rec <name> <seconds>, m <note>.
APP=$1 OUT=$2 STEPS=$3; HERE="$(cd "$(dirname "$0")" && pwd)"; mkdir -p "$OUT"; W=${W:-1280} H=${H:-800} SC=${SC:-1.5} PORT=${PORT:-8123}
export HOME=$(mktemp -d) XDG_RUNTIME_DIR=$(mktemp -d) no_proxy=127.0.0.1 NO_PROXY=127.0.0.1 LANG=C.UTF-8; chmod 700 "$XDG_RUNTIME_DIR"; unset DISPLAY WAYLAND_DISPLAY
PW=$(python3 -c "print(int($W*$SC))") PH=$(python3 -c "print(int($H*$SC))")
export WLR_BACKENDS=headless WLR_LIBINPUT_NO_DEVICES=1 WLR_RENDERER_ALLOW_SOFTWARE=1
if [ -e /dev/dri/renderD128 ]; then export WLR_RENDER_DRM_DEVICE=/dev/dri/renderD128; else export WLR_RENDERER=pixman LIBGL_ALWAYS_SOFTWARE=1; fi
[ -f "$OUT/film.mkv" ] || ffmpeg -v error -y -f lavfi -i "color=0x303030:s=320x180:r=10:d=75" -f lavfi -i "sine=330:d=75" -c:v libx264 -preset ultrafast -pix_fmt yuv420p -c:a aac "$OUT/film.mkv"
FILM="$OUT/film.mkv" POS=${POS:-52} python3 -I "$HERE/server.py" $PORT > "$OUT/server.log" 2>&1 & SRV=$!
printf 'output HEADLESS-1 mode %sx%s@60Hz scale %s\ndefault_border none\nworkspace_layout tabbed\n' $PW $PH $SC > "$OUT/sway.conf"
sway -d -c "$OUT/sway.conf" > "$OUT/sway.log" 2>&1 & SWAY=$!
sleep 4; export WAYLAND_DISPLAY=$(ls "$XDG_RUNTIME_DIR" | grep -E '^wayland-[0-9]+$' | head -1) SWAYSOCK=$(ls "$XDG_RUNTIME_DIR"/sway-ipc.* | head -1)
mkfifo "$OUT/mouse"; "$POINTER" $W $H < "$OUT/mouse" & exec 9> "$OUT/mouse"
p(){ printf '%s\n' "$@" >&9; }; k(){ wtype -s 400 "$@" -s 150; }; s(){ grim "$OUT/$1.png"; }; m(){ echo "======== $(date +%T.%N | cut -c1-12) $1" | tee -a "$OUT/app.log" >> "$OUT/server.log"; }
rec(){ wf-recorder -y -c libx264 -p preset=ultrafast -p qp=0 -r ${FR:-60} -f "$OUT/$1.mkv" > "$OUT/rec.log" 2>&1 & local r=$!; (sleep $2; kill -INT $r) & }
export GDK_BACKEND=wayland JELLYRECO_DEBUG_VIDEO=1 WEBKIT_DISABLE_SANDBOX_THIS_IS_DANGEROUS=1
"$APP" >> "$OUT/app.log" 2>&1 & A=$!
sleep ${START:-12}; s 00start
p "move $((W/2)) ${FIELD:-$((H/2+73))}" click; sleep 1; k "http://127.0.0.1:$PORT"; sleep .6; k -k Return; sleep 4; k tester; k -k Tab; k pw; k -k Return; sleep 7; s 0home
source "$STEPS"
kill $A; sleep 1; exec 9>&-; kill $SWAY $SRV
